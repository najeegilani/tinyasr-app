package io.github.najeegilani.voicetyping;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds what the user corrected by hand in dictated text. It is told what was dictated and how the field reads as it
 * changes; when the editing is over, it compares the two and reports the words that were replaced by similar ones.
 * Other changes (new words, deleted words, a different word altogether) are the user's own and are not reported.
 * Nothing here is saved. Plain Java, so that it can be tested without a phone.
 */
final class Corrections {
    static final class Fix {
        final String heard, written;

        Fix(String heard, String written) {
            this.heard = heard;
            this.written = written;
        }
    }

    /** A replacement this much alike, from 0 to 1, is a correction and not a change of mind. */
    private static final double ALIKE = 0.5;
    private static final int MAX_FIELD = 20_000;

    private final Dictionary dictionary;
    /** The field right after the last dictated words, and as it reads now. */
    private String before, now;
    /** Dictated text not seen in the field yet. */
    private String awaited;
    private final Set<String> dictated = new HashSet<>();

    Corrections(Dictionary dictionary) { this.dictionary = dictionary; }

    boolean watching() { return before != null || awaited != null; }

    /** The app is about to write text into the field. */
    List<Fix> writing(String text) {
        List<Fix> found = compare();
        before = now = null;
        awaited = awaited == null ? text : awaited + " " + text;
        for (String w : text.split("\\s+")) if (!Dictionary.key(w).isEmpty()) dictated.add(Dictionary.key(w));
        return found;
    }

    /** The field reads like this. */
    List<Fix> field(String text) {
        List<Fix> none = new ArrayList<>();
        if (!watching() || text.length() > MAX_FIELD) return none;
        if (awaited != null) {
            if (contains(text, awaited)) {
                before = now = text;
                awaited = null;
            }
            return none;
        }
        if (text.trim().isEmpty()) {
            // emptied at once: sent. Erased letter by letter: the user may be typing it again.
            return now.trim().length() * 2 >= before.trim().length() ? finish() : none;
        }
        now = text;
        return none;
    }

    /** The editing is over: the message was sent, the keyboard closed, or another field has the focus. */
    List<Fix> finish() {
        List<Fix> found = compare();
        before = now = awaited = null;
        dictated.clear();
        return found;
    }

    private static boolean contains(String field, String text) {
        return Dictionary.key(field).contains(Dictionary.key(text));
    }

    // ---- comparing ----

    private static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        for (String w : text.split("\\s+")) {
            int a = Dictionary.start(w), b = Dictionary.end(w);
            if (a < b) out.add(w.substring(a, b));
        }
        return out;
    }

    private List<Fix> compare() {
        List<Fix> found = new ArrayList<>();
        if (before == null || now.equals(before)) return found;
        List<String> a = words(before), b = words(now);
        int n = a.size(), m = b.size();
        if (n > 1000 || m > 1000) return found;
        // the longest run of words that stayed; between its words are the replaced stretches
        int[][] same = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--)
            for (int j = m - 1; j >= 0; j--)
                same[i][j] = a.get(i).equals(b.get(j)) ? same[i + 1][j + 1] + 1 : Math.max(same[i + 1][j], same[i][j + 1]);
        int i = 0, j = 0, fromA = 0, fromB = 0;
        while (i <= n && j <= m) {
            boolean kept = i < n && j < m && a.get(i).equals(b.get(j));
            if (kept || i == n && j == m) {
                if (i > fromA && j > fromB) replaced(a, fromA, i, b, fromB, j, found);
                if (!kept) break;
                fromA = ++i;
                fromB = ++j;
            } else if (j == m || i < n && same[i + 1][j] >= same[i][j + 1]) {
                i++;
            } else {
                j++;
            }
        }
        return found;
    }

    /** Takes the most alike pair of phrases in the stretch, then looks on both sides of it. */
    private void replaced(List<String> a, int a0, int a1, List<String> b, int b0, int b1, List<Fix> found) {
        if (a1 - a0 > 40 || b1 - b0 > 40) return;
        double best = 0;
        int x = 0, xn = 0, y = 0, yn = 0;
        for (int i = a0; i < a1; i++) {
            for (int p = 1; p <= Dictionary.MAX_WORDS && i + p <= a1 && dictated.contains(Dictionary.key(a.get(i + p - 1))); p++) {
                String heard = Dictionary.key(String.join("", a.subList(i, i + p)));
                for (int j = b0; j < b1; j++) {
                    for (int q = 1; q <= Dictionary.MAX_WORDS && j + q <= b1; q++) {
                        double s = alike(heard, Dictionary.key(String.join("", b.subList(j, j + q))));
                        // of two equally good pairs, the one with fewer words
                        if (s > best || s == best && p + q < xn + yn) {
                            best = s;
                            x = i;
                            xn = p;
                            y = j;
                            yn = q;
                        }
                    }
                }
            }
        }
        if (best < ALIKE) return;
        replaced(a, a0, x, b, b0, y, found);
        String heard = String.join(" ", a.subList(x, x + xn)), written = String.join(" ", b.subList(y, y + yn));
        // a change of capitals alone counts for a name in the middle of a text, not for the start of a sentence
        boolean capitals = heard.equalsIgnoreCase(written);
        if (!heard.equals(written) && !(capitals && (x == 0 || dictionary.isCommon(heard)))) found.add(new Fix(heard, written));
        replaced(a, x + xn, a1, b, y + yn, b1, found);
    }

    /** 1 for the same letters, 0 for nothing alike: one minus the edit distance over the length. */
    static double alike(String a, String b) {
        int n = a.length(), m = b.length();
        if (n < 2 || m < 2 || n > 60 || m > 60) return 0;
        int[] row = new int[m + 1];
        for (int j = 0; j <= m; j++) row[j] = j;
        for (int i = 1; i <= n; i++) {
            int corner = row[0];
            row[0] = i;
            for (int j = 1; j <= m; j++) {
                int d = Math.min(corner + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1), 1 + Math.min(row[j], row[j - 1]));
                corner = row[j];
                row[j] = d;
            }
        }
        return 1 - row[m] / (double) Math.max(n, m);
    }
}
