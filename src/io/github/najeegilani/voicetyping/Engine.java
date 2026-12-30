package io.github.najeegilani.voicetyping;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;

/**
 * Microphone to text. One thread records, so no audio is lost while a model loads or a pass runs; one thread, pinned
 * to the fast cores, recognizes. Results arrive on the main thread, and none arrives after {@link Session#cancel}.
 * A new dictation may start while the last words of the one before are still being recognized.
 */
final class Engine {
    interface Listener {
        void onLevel(float level);
        /** committed: final words ("" if none); partial: the open words after them (null: unchanged). */
        void onText(String committed, String partial);
        /** Recording ended; the last words follow. */
        void onProcessing();
        /** The session is over; error is null unless something went wrong. */
        void onDone(String error);
    }

    private static final String TAG = "VoiceEngine";
    private static final int RATE = 16000;
    private static final int CHUNK = RATE / 10;
    private static final long SILENCE_MS = 12_000;
    private static final long UNLOAD_MS = 120_000;

    private final Context context;
    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler worker;
    private final HandlerThread thread;

    private volatile boolean destroyed;

    // main thread
    private final ArrayList<Session> sessions = new ArrayList<>();

    // worker thread
    private long model;
    private String modelFile;
    private Roman roman;
    private int threads = 1;
    private final Runnable unload = new Runnable() {
        @Override public void run() { unloadModel(); }
    };

    Engine(Context c) {
        context = c.getApplicationContext();
        prefs = new Prefs(context);
        thread = new HandlerThread("recognizer");
        thread.start();
        worker = new Handler(thread.getLooper());
        worker.post(new Runnable() {
            @Override public void run() { threads = pinToFastCores(); }
        });
    }

    /** Starts recording. The caller holds RECORD_AUDIO. */
    Session start(Lang lang, Listener listener) {
        Session s = new Session(lang, listener);
        sessions.add(s);
        worker.removeCallbacks(unload);
        new Thread(s.recorder, "microphone").start();
        worker.post(s.recognizer);
        return s;
    }

    /** Loads the model now, so that the first words show sooner. */
    void warm(final Lang lang) {
        worker.post(new Runnable() {
            @Override public void run() {
                try {
                    loadModel(lang);
                } catch (Exception e) {
                    Log.w(TAG, "warm", e); // start() tries again and reports it
                }
                worker.removeCallbacks(unload);
                if (destroyed) unloadModel();
                else worker.postDelayed(unload, UNLOAD_MS);
            }
        });
    }

    /** Unpacks the models ahead of the first use. done runs on the main thread with an error or null. */
    void prepare(final Done done) {
        worker.post(new Runnable() {
            @Override public void run() {
                String error = null;
                try {
                    for (Lang l : Lang.values()) unpack(l.model);
                    unpack(VAD);
                } catch (IOException e) {
                    Log.e(TAG, "unpack", e);
                    error = context.getString(R.string.error_storage);
                }
                final String result = error;
                main.post(new Runnable() {
                    @Override public void run() { done.onDone(result); }
                });
            }
        });
    }

    interface Done { void onDone(String error); }

    void trimMemory() {
        if (sessions.isEmpty()) worker.post(unload);
    }

    void destroy() {
        destroyed = true;
        for (Session s : new ArrayList<>(sessions)) s.cancel();
        worker.post(unload);
        thread.quitSafely();
    }

    // ---- one dictation ----

    final class Session {
        final Lang lang;
        final Listener listener;
        private volatile boolean recording = true;
        private volatile boolean cancelled;
        /** Recorded and not recognized yet; guarded by itself. */
        final ArrayDeque<float[]> audio = new ArrayDeque<>();
        boolean ended; // no more audio follows; guarded by audio
        volatile int micError;

        Session(Lang lang, Listener listener) {
            this.lang = lang;
            this.listener = listener;
        }

        /** Stops recording; what was said so far is still recognized, then onDone follows. */
        void stop() {
            if (!recording || cancelled) return;
            recording = false;
            listener.onProcessing();
        }

        /** Stops at once and drops what is not reported yet. */
        void cancel() {
            cancelled = true;
            recording = false;
            sessions.remove(this);
        }

        private final Runnable recorder = new Runnable() {
            @Override public void run() {
                AudioRecord mic = null;
                try {
                    int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                    mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE * 2));
                    if (mic.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("not initialized");
                    mic.startRecording();
                    if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("busy");
                    short[] pcm = new short[CHUNK];
                    while (recording) {
                        int n = mic.read(pcm, 0, CHUNK);
                        if (n < 0) throw new IllegalStateException("read " + n);
                        if (n > 0) add(pcm, n);
                    }
                } catch (RuntimeException e) { // also SecurityException, when the permission was just revoked
                    Log.e(TAG, "microphone", e);
                    micError = R.string.error_mic;
                } finally {
                    if (mic != null) mic.release();
                    synchronized (audio) {
                        ended = true;
                        audio.notifyAll();
                    }
                }
            }
        };

        private void add(short[] pcm, int n) {
            float[] f = new float[n];
            double sum = 0;
            for (int i = 0; i < n; i++) {
                f[i] = pcm[i] / 32768f;
                sum += f[i] * f[i];
            }
            // -55 dB .. -15 dB to 0 .. 1
            final float level = (float) Math.max(0, Math.min(1, (10 * Math.log10(sum / n + 1e-9) + 55) / 40));
            synchronized (audio) {
                audio.add(f);
                audio.notifyAll();
            }
            post(new Runnable() {
                @Override public void run() { listener.onLevel(level); }
            });
        }

        private final Runnable recognizer = new Runnable() {
            @Override public void run() {
                String error = null;
                long session = 0;
                try {
                    if (cancelled) return;
                    loadModel(lang);
                    session = Native.begin(model, lang.code, prefs.lowCpu());
                    recognize(session);
                } catch (IOException e) {
                    Log.e(TAG, "storage", e);
                    error = context.getString(R.string.error_storage);
                } catch (Exception e) {
                    Log.e(TAG, "recognize", e);
                    error = context.getString(R.string.error_engine);
                } finally {
                    if (session != 0) Native.end(session);
                    recording = false;
                    worker.removeCallbacks(unload);
                    if (destroyed) unloadModel();
                    else worker.postDelayed(unload, UNLOAD_MS);
                }
                if (error == null && micError != 0) error = context.getString(micError);
                final String result = error;
                post(new Runnable() {
                    @Override public void run() {
                        sessions.remove(Session.this);
                        listener.onDone(result);
                    }
                });
            }
        };

        private void recognize(long session) throws Exception {
            long heard = 0, spent = 0, quietSince = 0; // ms of audio; ms of work; the place in the audio of the last new text
            String last = "";
            while (true) {
                float[] pcm = next();
                if (cancelled) return;
                if (pcm == null) break;
                long t = SystemClock.elapsedRealtime();
                Transcript r = Transcript.parse(Native.push(session, pcm, pcm.length));
                spent += SystemClock.elapsedRealtime() - t;
                heard += pcm.length * 1000L / RATE;
                boolean changed = !r.committed.isEmpty() || (r.partial != null && !r.partial.equals(last));
                if (r.partial != null) last = r.partial;
                if (changed) {
                    quietSince = heard;
                    report(r);
                } else if (recording && heard - quietSince > SILENCE_MS) {
                    main.post(new Runnable() {
                        @Override public void run() { stop(); }
                    });
                    quietSince = heard;
                }
            }
            report(Transcript.parse(Native.finish(session)));
            if (heard > 5000 && spent > heard * 7 / 10 && !prefs.lowCpu()) prefs.lowCpu(true);
        }

        private void report(final Transcript r) {
            if (r.committed.isEmpty() && r.partial == null) return;
            final String committed = letters(r.committed), partial = letters(r.partial);
            post(new Runnable() {
                @Override public void run() { listener.onText(committed, partial); }
            });
        }

        private String letters(String text) { return text == null || lang != Lang.ROMAN ? text : roman.of(text); }

        /** All audio waiting, at least one chunk; null at the end. */
        private float[] next() throws InterruptedException {
            synchronized (audio) {
                while (audio.isEmpty() && !ended) audio.wait();
                if (audio.isEmpty()) return null;
                int n = 0;
                for (float[] a : audio) n += a.length;
                float[] all = new float[n];
                int at = 0;
                for (float[] a : audio) {
                    System.arraycopy(a, 0, all, at, a.length);
                    at += a.length;
                }
                audio.clear();
                return all;
            }
        }

        private void post(final Runnable r) {
            main.post(new Runnable() {
                @Override public void run() { if (!cancelled) r.run(); }
            });
        }
    }

    // ---- models (worker thread) ----

    private static final String VAD = "silero_vad.onnx";

    private void loadModel(Lang lang) throws IOException {
        if (lang == Lang.ROMAN && roman == null) {
            Roman r = new Roman();
            for (String list : new String[] {"learned", "common"}) r.add(context.getAssets().open("roman/" + list + ".txt"));
            roman = r;
        }
        if (model != 0 && lang.model.equals(modelFile)) return;
        unloadModel();
        File asr = unpack(lang.model);
        model = Native.load(asr.getPath(), unpack(VAD).getPath(), threads);
        modelFile = lang.model;
    }

    private void unloadModel() {
        if (model != 0) Native.free(model);
        model = 0;
        modelFile = null;
    }

    /** Copies a model out of the APK once; a finished copy has its final name. */
    private File unpack(String name) throws IOException {
        synchronized (Engine.class) { // the setup screen and the keyboard may both get here first
            return unpackLocked(name);
        }
    }

    private File unpackLocked(String name) throws IOException {
        File dir = new File(context.getNoBackupFilesDir(), "models-" + BuildInfo.MODELS);
        File file = new File(dir, name);
        if (file.exists()) return file;
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdir " + dir);
        File part = new File(dir, name + ".part");
        try (InputStream in = context.getAssets().open("models/" + name); FileOutputStream out = new FileOutputStream(part)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            out.getFD().sync();
        }
        if (!part.renameTo(file)) throw new IOException("rename " + part);
        return file;
    }

    /** Pins this thread to the cores with the most capacity; returns how many threads to use there. */
    private static int pinToFastCores() {
        int[] cap = new int[64];
        int n = 0, max = 0;
        for (; n < 64; n++) {
            try (BufferedReader r = new BufferedReader(new FileReader("/sys/devices/system/cpu/cpu" + n + "/cpu_capacity"))) {
                cap[n] = Integer.parseInt(r.readLine().trim());
            } catch (IOException | RuntimeException e) {
                break;
            }
            max = Math.max(max, cap[n]);
        }
        long mask = 0;
        for (int i = 0; i < n; i++) if (max > 0 && cap[i] * 10 >= max * 9) mask |= 1L << i;
        if (mask == 0) return 2;
        Native.pin(mask);
        return Math.min(4, Long.bitCount(mask));
    }
}
