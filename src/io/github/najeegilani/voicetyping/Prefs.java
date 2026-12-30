package io.github.najeegilani.voicetyping;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    private final SharedPreferences p;

    Prefs(Context c) { p = c.getSharedPreferences("voice", Context.MODE_PRIVATE); }

    Lang lang() { return Lang.of(p.getString("lang", "en")); }
    void lang(Lang l) { p.edit().putString("lang", l.code).apply(); }

    boolean autoStart() { return p.getBoolean("auto_start", false); }
    void autoStart(boolean on) { p.edit().putBoolean("auto_start", on).apply(); }

    /** Set once recognition was seen to run close to real time on this phone. */
    boolean lowCpu() { return p.getBoolean("low_cpu", false); }
    void lowCpu(boolean on) { p.edit().putBoolean("low_cpu", on).apply(); }
}
