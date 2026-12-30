package io.github.najeegilani.voicetyping;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.inputmethodservice.InputMethodService;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

/** The keyboard: speech goes into whatever text field has the focus, in any app. */
public class VoiceKeyboard extends InputMethodService implements KeyboardView.Actions, Engine.Listener {
    private Prefs prefs;
    private Engine engine;
    private KeyboardView view;
    private AudioFocusRequest focus;

    /** What the field shows as not final yet, with its leading space. */
    private String composing = "";
    private String lead = "";
    /** The field takes plain keys only (a terminal): nothing is shown before it is final. */
    private boolean plain;
    /** Runs when the current dictation has written its last words. */
    private Runnable afterDone;

    @Override public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        engine = new Engine(this);
    }

    @Override public void onDestroy() {
        engine.destroy();
        releaseFocus();
        super.onDestroy();
    }

    @Override public View onCreateInputView() {
        view = new KeyboardView(this, this);
        view.lang(prefs.lang());
        if (engine.active()) view.state(KeyboardView.State.LISTENING);
        return view;
    }

    /** The panel is small: never take the whole screen in landscape. */
    @Override public boolean onEvaluateFullscreenMode() { return false; }

    @Override public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        if (!restarting || !resume(info)) abandon();
        plain = info == null || (info.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_NULL;
    }

    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        view.lang(prefs.lang());
        if (!engine.active()) view.state(KeyboardView.State.IDLE);
        view.enter(enterAction(info) != EditorInfo.IME_ACTION_NONE);
        if (prefs.autoStart() && !restarting && micAllowed()) listen();
    }

    @Override public void onFinishInputView(boolean finishingInput) {
        abandon();
        super.onFinishInputView(finishingInput);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND) engine.trimMemory();
    }

    @Override public void onUpdateSelection(int oldStart, int oldEnd, int start, int end, int compStart, int compEnd) {
        super.onUpdateSelection(oldStart, oldEnd, start, end, compStart, compEnd);
        if (composing.isEmpty()) return;
        boolean moved = compStart >= 0 && (start != compEnd || end != compEnd);
        boolean cleared = compStart < 0 && oldEnd > 0 && end == 0;
        if (moved || cleared) {
            abandon();
            view.state(KeyboardView.State.IDLE);
        }
    }

    // ---- dictation ----

    private boolean micAllowed() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void listen() {
        composing = "";
        afterDone = null;
        requestFocus();
        engine.start(prefs.lang(), this);
        view.state(KeyboardView.State.LISTENING);
    }

    /**
     * The app restarted input in the same field, as web pages do at any time. Dictation goes on if the open words are
     * still before the cursor; they are not when the app replaced the text (a chat message was sent).
     */
    private boolean resume(EditorInfo info) {
        if (!engine.active() || composing.isEmpty()) return true;
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || info == null) return false;
        CharSequence before = ic.getTextBeforeCursor(composing.length(), 0);
        int end = info.initialSelEnd;
        return before != null && composing.contentEquals(before) && end >= composing.length()
                && ic.setComposingRegion(end - composing.length(), end);
    }

    /** Ends dictation at once; the words on screen stay. */
    private void abandon() {
        if (!engine.active()) return;
        engine.cancel();
        afterDone = null;
        if (!composing.isEmpty()) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.finishComposingText();
            composing = "";
        }
        releaseFocus();
    }

    /** Runs a key's action now, or after the last words when dictation is on. */
    private void key(Runnable action) {
        if (engine.active()) {
            afterDone = action;
            engine.stop();
        } else {
            action.run();
        }
    }

    @Override public void onLevel(float level) {
        if (view != null) view.level(level);
    }

    @Override public void onText(String committed, String partial) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        ic.beginBatchEdit();
        if (!committed.isEmpty()) {
            if (composing.isEmpty()) lead = leadFor(ic, committed);
            ic.commitText(lead + committed, 1); // replaces the composing text
            composing = "";
        }
        if (partial != null && !plain) {
            if (partial.isEmpty()) {
                if (!composing.isEmpty()) ic.setComposingText("", 1);
                composing = "";
            } else {
                if (composing.isEmpty()) lead = leadFor(ic, partial);
                String text = lead + partial;
                if (!text.equals(composing)) ic.setComposingText(text, 1);
                composing = text;
            }
        }
        ic.endBatchEdit();
    }

    /** A space, unless the text goes to the start of a line or after a space or an opening bracket. */
    private static String leadFor(InputConnection ic, String text) {
        CharSequence before = ic.getTextBeforeCursor(1, 0);
        if (before == null || before.length() == 0) return "";
        char b = before.charAt(before.length() - 1), t = text.charAt(0);
        if (Character.isWhitespace(b) || "([{\"'«“‘@#/".indexOf(b) >= 0) return "";
        return ".,?!;:،۔؟".indexOf(t) >= 0 ? "" : " ";
    }

    @Override public void onProcessing() {
        if (view != null) view.state(KeyboardView.State.FINISHING);
    }

    @Override public void onDone(String error) {
        if (!composing.isEmpty()) { // only after an error: the end of a dictation commits everything
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.finishComposingText();
            composing = "";
        }
        releaseFocus();
        if (view != null) {
            view.state(KeyboardView.State.IDLE);
            if (error != null) view.message(error);
        }
        Runnable r = afterDone;
        afterDone = null;
        if (r != null) r.run();
    }

    /** Music pauses while listening. */
    private void requestFocus() {
        if (focus != null) return;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .build();
        getSystemService(AudioManager.class).requestAudioFocus(focus);
    }

    private void releaseFocus() {
        if (focus == null) return;
        getSystemService(AudioManager.class).abandonAudioFocusRequest(focus);
        focus = null;
    }

    // ---- keys ----

    @Override public void onMic() {
        if (engine.active()) {
            engine.stop();
        } else if (micAllowed()) {
            listen();
        } else {
            onSettings(); // the setup screen asks for the microphone
        }
    }

    @Override public void onLang(final Lang lang) {
        if (lang == prefs.lang()) return;
        final boolean again = engine.active();
        key(new Runnable() {
            @Override public void run() {
                prefs.lang(lang);
                view.lang(lang);
                if (again) listen();
            }
        });
    }

    @Override public void onType(final String text) {
        key(new Runnable() {
            @Override public void run() {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.commitText(text, 1);
            }
        });
    }

    @Override public void onBackspace() {
        key(new Runnable() {
            @Override public void run() { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL); }
        });
    }

    @Override public void onEnter() {
        key(new Runnable() {
            @Override public void run() {
                InputConnection ic = getCurrentInputConnection();
                if (ic == null) return;
                int action = enterAction(getCurrentInputEditorInfo());
                if (action != EditorInfo.IME_ACTION_NONE) ic.performEditorAction(action);
                else if (plain) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
                else ic.commitText("\n", 1);
            }
        });
    }

    /** The field's own action (search, send, ...), or NONE when Enter is a new line. */
    private static int enterAction(EditorInfo info) {
        if (info == null || (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return EditorInfo.IME_ACTION_NONE;
        int action = info.imeOptions & EditorInfo.IME_MASK_ACTION;
        return action == EditorInfo.IME_ACTION_UNSPECIFIED ? EditorInfo.IME_ACTION_NONE : action;
    }

    @Override public void onKeyboard() {
        key(new Runnable() {
            @Override public void run() {
                boolean done = Build.VERSION.SDK_INT >= 28 && switchToPreviousInputMethod();
                if (!done) getSystemService(InputMethodManager.class).showInputMethodPicker();
            }
        });
    }

    @Override public void onSettings() {
        abandon();
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        requestHideSelf(0);
    }
}
