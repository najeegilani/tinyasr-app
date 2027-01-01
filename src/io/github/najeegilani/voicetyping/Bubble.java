package io.github.najeegilani.voicetyping;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The bubble: a language chip and a microphone, and a caption over them with the words not written yet.
 * Hold the microphone to talk and let go to finish; or tap it, talk hands-free, and tap again. Dragging moves it.
 */
final class Bubble implements View.OnTouchListener {
    /** A press at least this long is "hold to talk", a shorter one a tap. */
    static final long HOLD_MS = 300;
    private static final long NOTE_MS = 4000;

    private final AccessibilityService service;
    private final Prefs prefs;
    private final Engine engine;
    private final Target target;
    private final Learner learner;
    private final WindowManager windows;
    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout pill;
    private TextView chip, caption;
    private MicButton mic;
    private final WindowManager.LayoutParams pillAt = params(0), captionAt = params(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
    private boolean shown, captionShown;
    private int keyboardTop;

    /** The dictation being recorded, then the one whose last words are on their way. */
    private Dictation recording, finishing;
    private AudioFocusRequest focus;
    private boolean pausedMusic;

    // the current press
    private float downX, downY;
    private int startX, startY;
    private boolean down, dragging, holding, stopOnUp;
    private final Runnable becomesHold = new Runnable() {
        @Override public void run() { if (down && !dragging && !stopOnUp) holding = true; }
    };
    private final Runnable clearNote = new Runnable() {
        @Override public void run() { if (recording == null && finishing == null) {
            caption(null);
        } }
    };

    Bubble(AccessibilityService service, Prefs prefs, Engine engine, Target target, Learner learner) {
        this.service = service;
        this.prefs = prefs;
        this.engine = engine;
        this.target = target;
        this.learner = learner;
        learner.told = new Learner.Told() {
            @Override public void learned(Dictionary.Entry e) { tellLearned(e); }
        };
        windows = service.getSystemService(WindowManager.class);
        build();
    }

    private static WindowManager.LayoutParams params(int flags) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | flags, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        if (Build.VERSION.SDK_INT >= 30) p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        return p;
    }

    private void build() {
        Context c = service;
        pill = new LinearLayout(c);
        pill.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackgroundResource(R.drawable.pill);
        chip = new TextView(c);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        chip.setMaxLines(1);
        chip.setGravity(Gravity.CENTER);
        chip.setIncludeFontPadding(false);
        chip.setTextColor(c.getColor(R.color.text));
        chip.setPadding(dp(6), 0, 0, 0);
        chip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                switchLang();
            }
        });
        pill.addView(chip, new LinearLayout.LayoutParams(dp(50), dp(52)));
        mic = new MicButton(c);
        mic.setOnTouchListener(this);
        mic.setOnClickListener(new View.OnClickListener() { // accessibility services click without a touch
            @Override public void onClick(View v) { tap(); }
        });
        pill.addView(mic, new LinearLayout.LayoutParams(dp(52), dp(52)));
        caption = new TextView(c);
        caption.setTextSize(15);
        caption.setTextColor(c.getColor(R.color.text));
        caption.setBackgroundResource(R.drawable.caption);
        caption.setPadding(dp(14), dp(9), dp(14), dp(9));
        caption.setMaxWidth(dp(280));
        caption.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        label();
    }

    /** Dark mode or the font size changed. */
    void restyle() {
        if (recording != null || finishing != null) return;
        boolean was = shown;
        hide();
        build();
        if (was) show(keyboardTop);
    }

    // ---- where it is ----

    void show(int keyboardTop) {
        this.keyboardTop = keyboardTop;
        if (finishing != null && !shown) { // its field was closed: the words must not land in the next one
            finishing.session.cancel();
            finishing = null;
            render();
        }
        if (!down) place();
        if (!shown) {
            windows.addView(pill, pillAt);
            shown = true;
            if (micAllowed()) engine.warm(prefs.lang());
        } else {
            windows.updateViewLayout(pill, pillAt);
        }
        placeCaption();
    }

    void hide() {
        if (!shown) return;
        shown = false;
        main.removeCallbacks(becomesHold);
        down = holding = dragging = false;
        if (recording != null) recording.session.stop();
        caption(null);
        windows.removeView(pill);
    }

    void destroy() {
        if (recording != null) recording.session.cancel();
        if (finishing != null) finishing.session.cancel();
        recording = finishing = null;
        releaseFocus();
        hide();
        main.removeCallbacksAndMessages(null);
    }

    private Point screen() {
        Point p = new Point();
        windows.getDefaultDisplay().getRealSize(p);
        return p;
    }

    private int width() { return dp(102); }
    private int height() { return dp(52); }

    private void place() {
        int free = screen().x - width() - 2 * dp(8);
        pillAt.x = dp(8) + Math.round(free * prefs.x());
        pillAt.y = clampY(keyboardTop - dp(prefs.gap()) - height());
    }

    private int clampY(int y) { return Math.max(dp(32), Math.min(y, keyboardTop - height() - dp(4))); }

    private void placeCaption() {
        if (!captionShown) return;
        int screen = screen().x;
        caption.measure(View.MeasureSpec.makeMeasureSpec(screen - dp(16), View.MeasureSpec.AT_MOST), 0);
        int w = caption.getMeasuredWidth(), h = caption.getMeasuredHeight();
        captionAt.x = Math.max(dp(8), Math.min(pillAt.x + width() - w, screen - w - dp(8)));
        int above = pillAt.y - h - dp(6);
        captionAt.y = above >= dp(24) ? above : pillAt.y + height() + dp(6);
        windows.updateViewLayout(caption, captionAt);
    }

    private void caption(String text) {
        main.removeCallbacks(clearNote);
        touchable(null);
        if (text == null || !shown) {
            if (captionShown) windows.removeView(caption);
            captionShown = false;
            return;
        }
        caption.setText(tail(text));
        if (!captionShown) windows.addView(caption, captionAt);
        captionShown = true;
        placeCaption();
    }

    /** The caption lets touches through, except while it offers to take back a learned word. */
    private void touchable(View.OnClickListener tap) {
        caption.setOnClickListener(tap);
        caption.setClickable(tap != null);
        int flags = tap == null ? captionAt.flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                : captionAt.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        if (flags == captionAt.flags) return;
        captionAt.flags = flags;
        if (captionShown) windows.updateViewLayout(caption, captionAt);
    }

    private void tellLearned(final Dictionary.Entry e) {
        String said = service.getString(R.string.learned, e.heard, e.written);
        // with the bubble away, or busy with a dictation, a short message says it instead
        if (!shown || recording != null || finishing != null) {
            Toast.makeText(service, said, Toast.LENGTH_LONG).show();
            return;
        }
        caption(said + "\n" + service.getString(R.string.undo));
        touchable(new View.OnClickListener() {
            @Override public void onClick(View v) {
                learner.forget(e);
                note(R.string.forgotten);
            }
        });
        main.postDelayed(clearNote, NOTE_MS + 2000);
    }

    private void note(int text) {
        caption(service.getString(text));
        main.postDelayed(clearNote, NOTE_MS);
    }

    /** The end of a long sentence: about three lines. */
    static String tail(String s) {
        if (s.length() <= 110) return s;
        int from = s.indexOf(' ', s.length() - 105);
        return "…" + s.substring(from < 0 ? s.length() - 105 : from + 1);
    }

    // ---- the press ----

    @Override public boolean onTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = true;
                dragging = holding = false;
                downX = e.getRawX();
                downY = e.getRawY();
                startX = pillAt.x;
                startY = pillAt.y;
                stopOnUp = recording != null; // hands-free is on: this tap ends it
                // recording starts with the touch, so holding loses no words
                if (!stopOnUp && micAllowed()) begin();
                main.postDelayed(becomesHold, HOLD_MS);
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                if (down && !dragging && !holding && Math.hypot(dx, dy) > ViewConfiguration.get(service).getScaledTouchSlop()) {
                    dragging = true;
                    if (!stopOnUp) abort();
                }
                if (dragging) {
                    pillAt.x = Math.max(dp(8), Math.min(startX + Math.round(dx), screen().x - width() - dp(8)));
                    pillAt.y = clampY(startY + Math.round(dy));
                    windows.updateViewLayout(pill, pillAt);
                    placeCaption();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!down) return true;
                main.removeCallbacks(becomesHold);
                down = false;
                if (dragging) {
                    int free = screen().x - width() - 2 * dp(8);
                    prefs.place(free <= 0 ? 1 : (pillAt.x - dp(8)) / (float) free,
                            (keyboardTop - height() - pillAt.y) / service.getResources().getDisplayMetrics().density);
                } else if (stopOnUp) {
                    if (recording != null) recording.session.stop();
                } else if (!micAllowed()) {
                    openSetup();
                } else if (recording != null) {
                    if (holding) {
                        recording.session.stop();
                    } else {
                        recording.free = true;
                        render();
                    }
                }
                holding = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                main.removeCallbacks(becomesHold);
                if (down && !stopOnUp && !dragging) {
                    if (holding && recording != null) recording.session.stop();
                    else abort();
                }
                down = holding = dragging = false;
                return true;
            default:
                return true;
        }
    }

    /** A tap that came without a touch. */
    private void tap() {
        if (recording != null) {
            recording.session.stop();
        } else if (!micAllowed()) {
            openSetup();
        } else {
            begin();
            recording.free = true;
            render();
        }
    }

    private void switchLang() {
        if (down) return;
        boolean free = recording != null;
        if (free) recording.session.stop();
        prefs.lang(prefs.lang().next());
        label();
        if (free) {
            begin();
            recording.free = true;
            render();
        } else if (micAllowed()) {
            engine.warm(prefs.lang());
        }
    }

    private void label() {
        chip.setText(prefs.lang().label);
        chip.setContentDescription(service.getString(prefs.lang().says));
    }

    private boolean micAllowed() {
        return service.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void openSetup() {
        service.startActivity(new Intent(service, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    // ---- dictation ----

    private void begin() {
        mic.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        learner.look();
        Dictation d = new Dictation(prefs.lang(), target.app());
        recording = d;
        requestFocus();
        d.session = engine.start(d.lang, d);
        render();
    }

    /** The press was the start of a drag. */
    private void abort() {
        if (recording == null) return;
        recording.session.cancel();
        recording = null;
        releaseFocus();
        render();
    }

    private void render() {
        Dictation d = recording != null ? recording : finishing;
        mic.state(d == null ? MicButton.State.IDLE : d == finishing ? MicButton.State.FINISHING
                : d.free ? MicButton.State.FREE : MicButton.State.HOLD);
        if (d == null) caption(null);
        else if (!d.open.isEmpty()) caption(d.open);
        else caption(service.getString(d == finishing ? d.lang.finishing : d.free ? d.lang.free : d.lang.hold));
    }

    private final class Dictation implements Engine.Listener {
        final Lang lang;
        final String app;
        Engine.Session session;
        boolean free;
        /** The words not final yet. */
        String open = "";
        private boolean lost;
        private final Dictionary.Stream words = learner.stream();

        Dictation(Lang lang, String app) {
            this.lang = lang;
            this.app = app;
        }

        @Override public void onLevel(float level) { if (this == recording) mic.level(level); }

        @Override public void onText(String committed, String partial) {
            if (!committed.isEmpty()) write(words.feed(committed));
            if (partial != null) open = partial;
            if (this == recording || this == finishing && recording == null) render();
        }

        private void write(String text) {
            if (text.isEmpty()) return;
            String now = target.app();
            if (app != null && now != null && !app.equals(now)) {
                lost = true;
                return;
            }
            learner.writing(text);
            lost |= !target.write(text);
        }

        @Override public void onProcessing() {
            finishing = this;
            if (this == recording) {
                recording = null;
                releaseFocus();
            }
            render();
        }

        @Override public void onDone(String error) {
            if (this == recording) {
                recording = null;
                releaseFocus();
            }
            if (this == finishing) finishing = null;
            write(words.rest());
            render();
            if (recording != null) return;
            if (error != null) {
                caption(error);
                main.postDelayed(clearNote, NOTE_MS);
            } else if (lost) {
                note(R.string.no_field);
            }
        }
    }

    /** Music pauses while listening. */
    private void requestFocus() {
        if (focus != null) return;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .build();
        AudioManager audio = service.getSystemService(AudioManager.class);
        // from Android 15 only the app on screen gets the audio focus; the pause key works for everyone
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED && audio.isMusicActive()) {
            pausedMusic = true;
            mediaKey(audio, KeyEvent.KEYCODE_MEDIA_PAUSE);
        }
    }

    private void releaseFocus() {
        if (focus == null) return;
        AudioManager audio = service.getSystemService(AudioManager.class);
        audio.abandonAudioFocusRequest(focus);
        focus = null;
        if (pausedMusic) mediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY);
        pausedMusic = false;
    }

    private static void mediaKey(AudioManager audio, int code) {
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    private int dp(float v) { return Math.round(v * service.getResources().getDisplayMetrics().density); }
}
