package io.github.najeegilani.voicetyping;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The user's own words: what the recognizer writes, and what it should have written. Entries come from corrections
 * (see {@link Corrections}) or are added by hand. Plain Java, so that it can be tested without a phone.
 */
final class Dictionary {
    /** The longest phrase on either side, in words. */
    static final int MAX_WORDS = 3;

    static final class Entry {
        final String heard, written;
        /** An entry that would change everyday words waits until the same correction was made twice. */
        boolean active;

        Entry(String heard, String written, boolean active) {
            this.heard = heard;
            this.written = written;
            this.active = active;
        }
    }

    /** By the heard phrase's key, in the order learned. */
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Set<String> common = new HashSet<>(Arrays.asList(("a about after again all also am an and any are as ask at "
            + "back bad be because been before best big but buy by call came can car come could day did do does done down eat "
            + "end even every far few find fine first for from get give go going good got great had has have he hear her here "
            + "him his home hot how i if in into is it its just keep know last late later left let like little long look lot "
            + "made make man many may me mean meet men more most much must my need new next nice night no not now of off ok "
            + "okay old on once one only or other our out over own part pay people place please put read really right run "
            + "said same saw say see send set she should show so some soon still such sure take talk tell than thank thanks "
            + "that the their them then there these they thing think this those time to today told tomorrow too two under up "
            + "us use very want was way we week well went were what when where which while who why will with work would write "
            + "yes yesterday yet you your hi hello bye "
            + "میں ہے ہیں کا کی کے کو سے پر اور یہ وہ ہم تم آپ نہیں کیا تھا تھی تھے بھی تو ہی جو کہ اس ان ایک").split(" ")));

    /** More words that are everyday, such as the Roman Urdu ones. */
    void common(Iterable<String> words) {
        for (String w : words) common.add(key(w));
    }

    // ---- saving ----

    void load(String saved) {
        entries.clear();
        for (String line : saved.split("\n")) {
            String[] f = line.split("\t");
            if (f.length == 3 && !key(f[0]).isEmpty()) entries.put(key(f[0]), new Entry(f[0], f[1], f[2].equals("1")));
        }
    }

    String save() {
        StringBuilder b = new StringBuilder();
        for (Entry e : entries.values()) b.append(e.heard).append('\t').append(e.written).append('\t').append(e.active ? '1' : '0').append('\n');
        return b.toString();
    }

    List<Entry> entries() { return new ArrayList<>(entries.values()); }

    /** An entry typed by hand is used at once. */
    void add(String heard, String written) {
        heard = clean(heard);
        written = clean(written);
        String k = key(heard);
        if (k.isEmpty() || written.isEmpty() || heard.equals(written)) return;
        entries.put(k, new Entry(heard, written, true));
    }

    void remove(String heard) { entries.remove(key(heard)); }

    private static String clean(String s) { return s.replaceAll("\\s+", " ").trim(); }

    // ---- learning ----

    /**
     * The user changed heard to written. Returns the entry if it is in use from now on, or null: nothing to tell yet
     * (everyday words, seen once), or the change took an entry back.
     */
    Entry learn(String heard, String written) {
        String k = key(heard);
        if (k.isEmpty() || key(written).isEmpty()) return null;
        // the app wrote a dictionary word and the user put the old one back: forget that entry
        boolean undone = false;
        for (Entry e : entries()) {
            if (key(e.written).equals(k) && key(e.heard).equals(key(written))) {
                remove(e.heard);
                undone = true;
            }
        }
        if (undone) return null;
        Entry old = entries.get(k);
        if (old != null && old.written.equals(written)) {
            if (old.active) return null;
            old.active = true;
            return old;
        }
        boolean everyday = true;
        for (String w : heard.split(" ")) everyday &= common.contains(key(w));
        Entry e = new Entry(heard, written, !everyday);
        entries.put(k, e);
        return e.active ? e : null;
    }

    // ---- using ----

    /** text with the dictionary's words in place of what was heard. */
    String apply(String text) {
        if (entries.isEmpty() || text.isEmpty()) return text;
        String[] w = text.split(" ", -1);
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < w.length; ) {
            int used = 1;
            String piece = w[i];
            for (int n = Math.min(MAX_WORDS, w.length - i); n > 0; n--) {
                Entry e = match(w, i, n);
                if (e == null) continue;
                String first = w[i], last = w[i + n - 1];
                String spelling = e.written;
                // keep the capital of a sentence's start
                int c = first.codePointAt(start(first));
                if (Character.isUpperCase(c) && !Character.isUpperCase(e.heard.codePointAt(0)))
                    spelling = Character.toString(Character.toUpperCase(spelling.charAt(0))) + spelling.substring(1);
                piece = first.substring(0, start(first)) + spelling + last.substring(end(last));
                used = n;
                break;
            }
            if (i > 0) out.append(' ');
            out.append(piece);
            i += used;
        }
        return out.toString();
    }

    private Entry match(String[] w, int from, int n) {
        StringBuilder k = new StringBuilder();
        for (int i = from; i < from + n; i++) {
            // no match across a comma or a full stop
            if (i > from && start(w[i]) > 0 || i < from + n - 1 && end(w[i]) < w[i].length()) return null;
            String part = key(w[i]);
            if (part.isEmpty()) return null;
            k.append(part);
        }
        Entry e = entries.get(k.toString());
        return e != null && e.active ? e : null;
    }

    /** How many words at the end of text may be the start of a longer entry, whose rest has not arrived yet. */
    private int open(String[] w) {
        for (int n = Math.min(MAX_WORDS - 1, w.length); n > 0; n--) {
            next:
            for (Entry e : entries.values()) {
                String[] h = e.heard.split(" ");
                if (!e.active || h.length <= n) continue;
                for (int i = 0; i < n; i++) {
                    String s = w[w.length - n + i];
                    if (end(s) < s.length() || !key(s).equals(key(h[i]))) continue next;
                }
                return n;
            }
        }
        return 0;
    }

    /** Applies the dictionary to one dictation, whose words arrive a few at a time. */
    final class Stream {
        private String held = "";

        /** The text that can be written now. */
        String feed(String committed) {
            String all = held.isEmpty() ? committed : committed.isEmpty() ? held : held + " " + committed;
            held = "";
            if (entries.isEmpty() || all.isEmpty()) return all;
            String done = apply(all);
            String[] w = done.split(" ");
            int n = open(w);
            if (n == 0) return done;
            held = String.join(" ", Arrays.copyOfRange(w, w.length - n, w.length));
            return String.join(" ", Arrays.copyOfRange(w, 0, w.length - n));
        }

        /** What was held back, at the dictation's end. */
        String rest() {
            String s = held;
            held = "";
            return apply(s);
        }
    }

    // ---- words ----

    /** Where the word begins, past any punctuation. */
    static int start(String w) {
        int i = 0;
        while (i < w.length() && !isWord(w.charAt(i))) i++;
        return i;
    }

    static int end(String w) {
        int i = w.length();
        while (i > 0 && !isWord(w.charAt(i - 1))) i--;
        return i;
    }

    private static boolean isWord(char c) {
        int type = Character.getType(c);
        return Character.isLetterOrDigit(c) || type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                || Character.isSurrogate(c);
    }

    /** What makes two phrases the same: letters and digits, without case, spaces or punctuation. */
    static String key(String phrase) {
        StringBuilder b = new StringBuilder(phrase.length());
        for (int i = 0; i < phrase.length(); i++) {
            char c = phrase.charAt(i);
            if (isWord(c)) b.append(Character.toLowerCase(c));
        }
        return b.toString();
    }

    boolean isCommon(String word) { return common.contains(key(word)); }
}
