package io.github.najeegilani.voicetyping;

import static org.junit.Assert.*;

import android.Manifest;
import android.app.Activity;
import android.graphics.*;
import android.inputmethodservice.InputMethodService;
import android.os.Looper;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import org.robolectric.util.ReflectionHelpers;

/** The real service, engine and recognizer (built for this computer), with recordings in place of the microphone. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class KeyboardTest {
    static final String S = "/home/claude/work/speech/", OUT = "/home/claude/work/uitest/shots/";
    VoiceKeyboard ime;
    EditText field;
    InputConnection ic;
    View panel;

    /** Plays pcm in real time, then silence. */
    static void mic(String wav) throws Exception {
        final short[] pcm;
        if (wav == null) pcm = new short[0];
        else {
            byte[] w = Files.readAllBytes(Paths.get(S + wav));
            pcm = new short[(w.length - 44) / 2];
            ByteBuffer.wrap(w, 44, w.length - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
        }
        final Map<Object, ShadowAudioRecord.AudioRecordSource> sources = new HashMap<>();
        // asked for again on every read
        ShadowAudioRecord.setSourceProvider(r -> sources.computeIfAbsent(r, x -> new ShadowAudioRecord.AudioRecordSource() {
            int at;
            @Override public int readInShortArray(short[] out, int off, int n, boolean block) {
                try { Thread.sleep(n / 16); } catch (InterruptedException e) { return 0; }
                for (int i = 0; i < n; i++) out[off + i] = at < pcm.length ? pcm[at++] : 0;
                return n;
            }
        }));
    }

    @Before public void setUp() throws Exception {
        new File(OUT).mkdirs();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO);
        new Prefs(RuntimeEnvironment.getApplication()).lang(Lang.EN);
    }

    void start(int type, int options, String text) {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        field = new EditText(a);
        field.setInputType(type);
        field.setImeOptions(options);
        a.setContentView(field);
        field.setText(text);
        field.setSelection(text.length());
        field.requestFocus();
        ime = Robolectric.buildService(VoiceKeyboard.class).create().get();
        EditorInfo info = new EditorInfo();
        ic = field.onCreateInputConnection(info);
        ReflectionHelpers.setField(InputMethodService.class, ime, "mInputConnection", ic);
        ReflectionHelpers.setField(InputMethodService.class, ime, "mStartedInputConnection", ic);
        ReflectionHelpers.setField(InputMethodService.class, ime, "mInputEditorInfo", info);
        panel = ime.onCreateInputView();
        ime.onStartInput(info, false);
        ime.onStartInputView(info, false);
    }

    @After public void tearDown() { if (ime != null) ime.onDestroy(); }

    Engine engine() { return ReflectionHelpers.getField(ime, "engine"); }

    interface Until { boolean ok(); }

    void run(long max, Until u) throws Exception {
        long t = System.currentTimeMillis();
        while (!u.ok()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if (System.currentTimeMillis() - t > max) fail("timeout; field: " + field.getText());
            Thread.sleep(5);
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    void forMs(long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        run(ms + 2000, () -> System.currentTimeMillis() >= end);
    }

    static void shot(View v, String name, int h) throws Exception {
        int w = 1233;
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), h > 0 ? View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY) : 0);
        v.layout(0, 0, w, v.getMeasuredHeight());
        Bitmap b = Bitmap.createBitmap(w, v.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(b));
        try (OutputStream o = new FileOutputStream(OUT + name + ".png")) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
    }

    static final int TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;

    @Test public void englishThenKeys() throws Exception {
        mic("jfk.wav");
        start(TEXT, 0, "Quote:");
        shot(panel, "idle_en", 0);
        ime.onMic();
        run(20000, () -> field.getText().toString().contains("fellow Am"));
        System.out.println("while speaking: " + field.getText());
        shot(panel, "listening_en", 0);
        run(40000, () -> field.getText().toString().contains("for your country."));
        ime.onEnter(); // ends the dictation, then a new line
        assertTrue(engine().active());
        run(20000, () -> !engine().active());
        assertEquals("Quote: And so my fellow Americans. Ask not what your country can do for you. Ask what you can do for your country.\n", field.getText().toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.getText()));
        ime.onType(".");
        assertTrue(field.getText().toString().endsWith("country.\n."));
    }

    @Test public void urduAfterSwitch() throws Exception {
        mic("prus/21100197/21100197_200.wav");
        start(TEXT, 0, "");
        ime.onLang(Lang.UR);
        shot(panel, "idle_ur", 0);
        ime.onMic();
        run(30000, () -> field.getText().toString().contains("بدل"));
        ime.onMic();
        shot(panel, "finishing_ur", 0);
        run(20000, () -> !engine().active());
        assertEquals("سوئیوں کی جڑواں ٹھیس کا جھگڑا لفظوں کی جھڑپ میں بدل گیا۔", field.getText().toString());
        assertEquals(Lang.UR, new Prefs(ime).lang());
    }

    @Test public void silenceStopsByItself() throws Exception {
        mic(null);
        start(TEXT, 0, "a");
        ime.onMic();
        run(25000, () -> !engine().active());
        assertEquals("a", field.getText().toString());
    }

    /** WhatsApp's send button empties the field while words are still open: they must not come back. */
    @Test public void sentWhileSpeaking() throws Exception {
        mic("jfk.wav");
        start(TEXT, 0, "");
        ime.onMic();
        run(20000, () -> field.getText().length() > 8);
        int n = field.getText().length();
        field.setText("");
        ime.onUpdateSelection(n, n, 0, 0, -1, -1);
        assertFalse(engine().active());
        forMs(2500);
        assertEquals("", field.getText().toString());
        ime.onMic(); // and a new dictation works right away
        run(20000, () -> field.getText().length() > 8);
    }

    @Test public void closingKeepsWords() throws Exception {
        mic("jfk.wav");
        start(TEXT, 0, "");
        ime.onMic();
        run(20000, () -> field.getText().length() > 8);
        String seen = field.getText().toString();
        ime.onFinishInputView(false);
        forMs(1500);
        assertEquals(seen, field.getText().toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.getText()));
    }

    @Test public void switchingLanguageWhileListening() throws Exception {
        mic("jfk.wav");
        start(TEXT, 0, "");
        ime.onMic();
        run(20000, () -> field.getText().length() > 8);
        ime.onLang(Lang.UR);
        run(20000, () -> new Prefs(ime).lang() == Lang.UR && engine().active());
        String before = field.getText().toString();
        assertTrue(before, before.startsWith("And so"));
        forMs(3500);
        assertTrue(field.getText().toString(), field.getText().toString().startsWith(before));
    }

    @Test public void realTaps() throws Exception {
        start(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH, "abc");
        shot(panel, "search_en", 0);
        ArrayList<View> all = new ArrayList<>();
        collect(panel, all);
        for (View v : all) if (v instanceof TextView && ((TextView) v).getText().toString().equals("space")) v.performClick();
        assertEquals("abc ", field.getText().toString());
        for (View v : all) if (v instanceof TextView && ((TextView) v).getText().toString().equals("?")) v.performClick();
        assertEquals("abc ?", field.getText().toString());
        for (View v : all) if (v.isClickable()) {
            assertTrue("small target " + v + v.getContentDescription(), v.getWidth() >= 40 * 3 && v.getHeight() >= 38 * 3);
        }
    }

    @Test public void restartKeepsDictating() throws Exception {
        mic("jfk.wav");
        start(TEXT, 0, "Hi");
        ime.onMic();
        run(20000, () -> field.getText().length() > 10);
        EditorInfo info = new EditorInfo();
        InputConnection again = field.onCreateInputConnection(info);
        BaseInputConnection.removeComposingSpans(field.getText());
        ReflectionHelpers.setField(InputMethodService.class, ime, "mInputConnection", again);
        ReflectionHelpers.setField(InputMethodService.class, ime, "mStartedInputConnection", again);
        ime.onStartInput(info, true);
        ime.onStartInputView(info, true);
        assertTrue(engine().active());
        run(20000, () -> field.getText().toString().startsWith("Hi And so my fellow Americans. Ask"));
        field.setText(""); // sent, and the app restarts input
        info = new EditorInfo();
        again = field.onCreateInputConnection(info);
        ReflectionHelpers.setField(InputMethodService.class, ime, "mStartedInputConnection", again);
        ime.onStartInput(info, true);
        ime.onStartInputView(info, true);
        assertFalse(engine().active());
        forMs(1500);
        assertEquals("", field.getText().toString());
    }

    static void collect(View v, List<View> out) {
        out.add(v);
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) collect(((ViewGroup) v).getChildAt(i), out);
    }

    @Test public void setupScreen() throws Exception { setup("setup"); }

    @Test @Config(sdk = 34, qualifiers = "w411dp-h891dp-night-xxhdpi") public void night() throws Exception {
        setup("setup_night");
        start(TEXT, 0, "");
        shot(panel, "idle_night", 0);
        ReflectionHelpers.<MicButton>getField(panel, "mic").state(KeyboardView.State.LISTENING);
        ((KeyboardView) panel).level(.7f);
        shot(panel, "listening_night", 0);
    }

    void setup(String name) throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        long end = System.currentTimeMillis() + 20000;
        TextView st = ReflectionHelpers.getField(a, "status");
        while (!st.getText().toString().contains("ready")) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(st.getText().toString(), System.currentTimeMillis() < end);
            Thread.sleep(20);
        }
        shot(a.findViewById(android.R.id.content), name, 2500);
    }

    @Test public void micBusy() throws Exception {
        ShadowAudioRecord.setSourceProvider(r -> new ShadowAudioRecord.AudioRecordSource() {
            @Override public int readInShortArray(short[] out, int off, int n, boolean block) { return -3; }
        });
        start(TEXT, 0, "x");
        ime.onMic();
        run(20000, () -> !engine().active());
        assertEquals("x", field.getText().toString());
        TextView hint = ReflectionHelpers.getField(panel, "hint");
        assertEquals(ime.getString(R.string.error_mic), hint.getText().toString());
    }
}
