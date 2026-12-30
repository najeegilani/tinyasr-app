package io.github.najeegilani.voicetyping;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    private final SharedPreferences p;

    Prefs(Context c) { p = c.getSharedPreferences("voice", Context.MODE_PRIVATE); }

    Lang lang() { return Lang.of(p.getString("lang", "en")); }
    void lang(Lang l) { p.edit().putString("lang", l.code).apply(); }

    boolean bubble() { return p.getBoolean("bubble", true); }
    void bubble(boolean on) { p.edit().putBoolean("bubble", on).apply(); }

    boolean autoUpdate() { return p.getBoolean("auto_update", true); }
    void autoUpdate(boolean on) { p.edit().putBoolean("auto_update", on).apply(); }

    /** Where the bubble was dragged: from the left (0) to the right (1) edge, and its height over the keyboard in dp. */
    float x() { return p.getFloat("x", 1); }
    float gap() { return p.getFloat("gap", 84); } // clears the message box and send button of a chat
    void place(float x, float gap) { p.edit().putFloat("x", x).putFloat("gap", gap).apply(); }

    /** The caller keeps a reference to l. */
    void listen(SharedPreferences.OnSharedPreferenceChangeListener l) { p.registerOnSharedPreferenceChangeListener(l); }
    void unlisten(SharedPreferences.OnSharedPreferenceChangeListener l) { p.unregisterOnSharedPreferenceChangeListener(l); }

    /** Set once recognition was seen to run close to real time on this phone. */
    boolean lowCpu() { return p.getBoolean("low_cpu", false); }
    void lowCpu(boolean on) { p.edit().putBoolean("low_cpu", on).apply(); }
}
