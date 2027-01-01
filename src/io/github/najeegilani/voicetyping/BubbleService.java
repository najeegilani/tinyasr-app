package io.github.najeegilani.voicetyping;

import android.accessibilityservice.AccessibilityService;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;

/** Shows the bubble while a keyboard is open, over any app. It reads the focused text field and nothing else. */
public class BubbleService extends AccessibilityService implements SharedPreferences.OnSharedPreferenceChangeListener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private Engine engine;
    private Target target;
    private Bubble bubble;
    private Learner learner;
    private final Runnable check = new Runnable() {
        @Override public void run() { check(); }
    };

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        if (bubble != null) return;
        prefs = new Prefs(this);
        engine = new Engine(this);
        target = new Target(this);
        learner = new Learner(this, prefs, target);
        bubble = new Bubble(this, prefs, engine, target, learner);
        prefs.listen(this);
        Updater.schedule(this);
        check();
    }

    @Override public void onDestroy() {
        main.removeCallbacks(check);
        if (bubble != null) {
            prefs.unlisten(this);
            bubble.destroy();
            engine.destroy();
            bubble = null;
            Updater.bubbleOpen = false;
        }
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        int type = e.getEventType();
        if (type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            if (learner != null) learner.changed();
        } else {
            soon();
        }
    }

    @Override public void onInterrupt() {}

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (bubble != null) bubble.restyle();
        soon();
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if ("bubble".equals(key)) soon();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (engine != null && level >= TRIM_MEMORY_BACKGROUND) engine.trimMemory();
    }

    /** Windows change in bursts while a keyboard slides in. */
    private void soon() {
        main.removeCallbacks(check);
        main.postDelayed(check, 50);
    }

    private void check() {
        if (bubble == null) return;
        int top = prefs.bubble() ? keyboardTop() : -1;
        if (top >= 0 && !target.password()) bubble.show(top);
        else bubble.hide();
        if (top < 0) learner.finish();
        boolean was = Updater.bubbleOpen;
        Updater.bubbleOpen = top >= 0;
        if (was && top < 0) Updater.closed(this);
    }

    /** The y of the keyboard's upper edge on the screen, or -1 when none is open. */
    private int keyboardTop() {
        Rect r = new Rect();
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            w.getBoundsInScreen(r);
            // some keyboards leave a thin strip open when they are closed or a hardware keyboard is used
            if (r.height() > 100 * getResources().getDisplayMetrics().density) return r.top;
        }
        return -1;
    }
}
