package io.github.najeegilani.voicetyping;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Joins the dictionary to the app: watches the field after a dictation for corrections and saves what they teach.
 * The field is read only while dictated words are in it and the keyboard is open.
 */
final class Learner {
    interface Told { void learned(Dictionary.Entry entry); }

    private final Prefs prefs;
    private final Target target;
    private final Dictionary dictionary = new Dictionary();
    private final Corrections corrections = new Corrections(dictionary);
    private final Handler main = new Handler(Looper.getMainLooper());
    private String app;
    Told told;

    private final Runnable look = new Runnable() {
        @Override public void run() { look(); }
    };

    Learner(Context c, Prefs prefs, Target target) {
        this.prefs = prefs;
        this.target = target;
        List<String> roman = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("roman/common.txt"), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                int space = line.indexOf(' ');
                if (space > 0 && line.charAt(0) != '#') roman.add(line.substring(space + 1));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        dictionary.common(roman);
    }

    /** The dictionary for a new dictation, as it is saved now. */
    Dictionary.Stream stream() {
        dictionary.load(prefs.words());
        return dictionary.new Stream();
    }

    /** Takes in what was typed since the last look, before the app writes or listens again. */
    void look() {
        main.removeCallbacks(look);
        if (!corrections.watching()) return;
        // another app has the focus: what it says is not the text that was dictated
        if (app != null && !Objects.equals(app, target.app())) {
            finish();
            return;
        }
        String text = target.read();
        if (text != null) keep(corrections.field(text));
    }

    /** The field's text changed; the user types fast, so look once things settle for a moment. */
    void changed() {
        if (!corrections.watching()) return;
        main.removeCallbacks(look);
        main.postDelayed(look, 60);
    }

    void writing(String text) {
        if (!prefs.learn() || target.password()) {
            corrections.finish();
            return;
        }
        look();
        app = target.app();
        keep(corrections.writing(text));
        main.postDelayed(look, 300); // some fields report no change
    }

    void finish() {
        main.removeCallbacks(look);
        keep(corrections.finish());
    }

    private void keep(List<Corrections.Fix> fixes) {
        if (fixes.isEmpty() || !prefs.learn()) return;
        dictionary.load(prefs.words());
        Dictionary.Entry news = null;
        for (Corrections.Fix f : fixes) {
            Dictionary.Entry e = dictionary.learn(f.heard, f.written);
            if (e != null) news = e;
        }
        prefs.words(dictionary.save());
        if (news != null && told != null) told.learned(news);
    }

    /** The user said no to the entry just learned. */
    void forget(Dictionary.Entry e) {
        dictionary.load(prefs.words());
        dictionary.remove(e.heard);
        prefs.words(dictionary.save());
    }
}
