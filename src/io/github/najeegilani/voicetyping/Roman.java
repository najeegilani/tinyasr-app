package io.github.najeegilani.voicetyping;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Writes Hindi or Urdu, given in Devanagari, in Roman letters the way people text: "आप कैसे हैं" is "aap kaise hain".
 * Words with a customary spelling come from lists (assets/roman), the others from their sounds. Anything that is not
 * Devanagari, such as English words, stays as it is.
 */
final class Roman {
    private final Map<String, String> words = new HashMap<>();

    /** Reads a list of "word spelling" lines; a later list wins over an earlier one. */
    void add(InputStream list) throws IOException {
        Map<String, String> plain = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(list, StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                int tab = line.indexOf(' ');
                if (tab <= 0 || line.charAt(0) == '#') continue;
                String word = tidy(line.substring(0, tab)), spelling = line.substring(tab + 1).trim();
                words.put(word, spelling);
                String without = withoutDots(word);
                if (!without.equals(word)) plain.put(without, spelling);
            }
        }
        // the recognizer often leaves the dot of ज़ or क़ out
        words.putAll(plain);
    }

    String of(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); ) {
            char c = text.charAt(i);
            if (isLetter(c)) {
                int end = i + 1;
                while (end < text.length() && (isLetter(text.charAt(end)) || text.charAt(end) == '\u200c' || text.charAt(end) == '\u200d')) end++;
                out.append(word(text.substring(i, end)));
                i = end;
                continue;
            }
            if (c == '।' || c == '॥') out.append('.');
            else if (c >= '०' && c <= '९') out.append((char) ('0' + (c - '०')));
            else out.append(c);
            i++;
        }
        return out.toString();
    }

    private static boolean isLetter(char c) { return c >= '\u0900' && c <= '\u097f' && c != '।' && c != '॥' && !(c >= '०' && c <= '९') && c != '॰'; }

    private String word(String raw) {
        String w = tidy(raw);
        String known = words.get(w);
        if (known == null) known = words.get(withoutDots(w));
        return known != null ? known : sound(w);
    }

    /** One spelling for what Unicode or habit writes in several ways. */
    private static String tidy(String w) {
        StringBuilder b = new StringBuilder(w.length() + 2);
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (c >= '\u0958' && c <= '\u095f') b.append("कखगजडढफय".charAt(c - '\u0958')).append('\u093c');
            else if (c == 'ँ') b.append('ं');
            else if (c != '\u200c' && c != '\u200d') b.append(c);
        }
        return b.toString();
    }

    private static String withoutDots(String w) {
        StringBuilder b = new StringBuilder(w.length());
        for (int i = 0; i < w.length(); i++) {
            if (w.charAt(i) == '\u093c' && i > 0 && "कखगजफ".indexOf(w.charAt(i - 1)) >= 0) continue;
            b.append(w.charAt(i));
        }
        return b.toString();
    }

    // ---- by sound ----

    private static final String CONSONANTS = "कखगघङचछजझञटठडढणतथदधनपफबभमयरलवशषसहळ";
    private static final String[] SOUNDS = {"k", "kh", "g", "gh", "n", "ch", "ch", "j", "jh", "n", "t", "th", "d", "dh", "n",
            "t", "th", "d", "dh", "n", "p", "f", "b", "bh", "m", "y", "r", "l", "w", "sh", "sh", "s", "h", "l"};
    /** Vowels as letters and as signs; the same place is the same vowel. */
    private static final String LETTERS = "अआइईउऊऋएऐओऔऑऍऎऒ", SIGNS = "\0ािीुूृेैोौॉॅॆॊ", VOWELS = "aAiIuURe3o4oeeo";
    private static final char NONE = 0;

    /** Splits the word into consonants with the vowel after each, drops the vowels nobody says, and spells the rest. */
    private static String sound(String w) {
        String[] cons = new String[w.length()];
        char[] vowel = new char[w.length()];
        boolean[] nasal = new boolean[w.length()];
        int n = 0;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            boolean dot = i + 1 < w.length() && w.charAt(i + 1) == '\u093c';
            int at;
            if ((at = CONSONANTS.indexOf(c)) >= 0) {
                String s = SOUNDS[at];
                if (dot) s = c == 'क' ? "q" : c == 'ज' ? "z" : c == 'ड' ? "r" : c == 'ढ' ? "rh" : s;
                else if (c == 'ञ' && n > 0 && vowel[n - 1] == NONE && cons[n - 1].equals("j")) { // ज्ञ
                    cons[n - 1] = "g";
                    s = "y";
                }
                cons[n] = s;
                vowel[n++] = 'a';
            } else if ((at = LETTERS.indexOf(c)) >= 0) {
                cons[n] = "";
                vowel[n++] = VOWELS.charAt(at);
            } else if (n > 0 && (at = SIGNS.indexOf(c)) > 0) {
                vowel[n - 1] = VOWELS.charAt(at);
            } else if (n > 0 && c == '्') {
                vowel[n - 1] = NONE;
            } else if (n > 0 && c == 'ं') {
                nasal[n - 1] = true;
            } else if (c == 'ः') {
                cons[n] = "h";
                vowel[n++] = NONE;
            }
        }
        if (n == 0) return "";
        int last = n - 1;
        if (last > 0 && nasal[last - 1] && vowel[last - 1] == 'A' && cons[last].equals("w") && vowel[last] == 'a') { // gaon
            cons[last] = "";
            vowel[last] = 'o';
            nasal[last] = true;
            nasal[last - 1] = false;
        }
        if (last > 0 && vowel[last] == 'a' && !cons[last].isEmpty() && !nasal[last]
                && !(vowel[last - 1] == NONE && (cons[last].equals("y") || cons[last].equals("w")))) vowel[last] = NONE;
        for (int i = last - 1; i > 0; i--) {
            if (vowel[i] == 'a' && !nasal[i] && !cons[i].isEmpty() && vowel[i - 1] != NONE && !nasal[i - 1]
                    && vowel[i + 1] != NONE && !cons[i + 1].isEmpty()) vowel[i] = NONE;
        }

        int syllables = 0;
        for (int i = 0; i < n; i++) if (vowel[i] != NONE) syllables++;
        StringBuilder b = new StringBuilder();
        for (int i = 0, seen = 0; i < n; i++) {
            char before = i == 0 ? NONE : vowel[i - 1];
            if (i > 0 && before == NONE && cons[i].startsWith("ch") && cons[i - 1].equals("ch")) b.setLength(b.length() - 2); // acha
            else if (i > 0 && before == NONE && cons[i].length() == 2 && cons[i - 1].equals(cons[i]) && cons[i].endsWith("h")) b.setLength(b.length() - 1); // likkha
            b.append(cons[i]);
            if (vowel[i] == NONE) continue;
            seen++;
            boolean end = seen == syllables; // the last syllable
            boolean open = i == last;
            boolean plural = seen == syllables - 1 && seen == 1 && nasal[last] && (vowel[last] == 'e' || vowel[last] == 'o') && vowel[last - 1] != NONE;
            boolean own = cons[i].isEmpty() && i > 0; // a vowel right after a vowel
            switch (vowel[i]) {
                case 'a':
                    boolean h = i < last && cons[i + 1].equals("h") && (vowel[i + 1] == NONE ? i + 1 < last : vowel[i + 1] == 'a');
                    b.append(h ? "e" : "a");
                    break;
                case 'A':
                    b.append(i == 0 && cons[0].isEmpty() || !own && (syllables == 1 && (!open || nasal[i]) || plural && !cons[last].isEmpty()) ? "aa" : "a");
                    break;
                case 'I':
                    if (own && before == 'a') b.append("yi");
                    else if (own || open && !nasal[i]) b.append("i");
                    else if (nasal[i]) b.append(syllables == 1 ? "ee" : "i");
                    else b.append(end || seen == 1 && !cons[i + 1].isEmpty() ? "ee" : "i");
                    break;
                case 'U':
                    if (own || open && !nasal[i] || nasal[i] && syllables > 1) b.append("u");
                    else b.append(i < last && cons[i + 1].isEmpty() ? "u" : "oo");
                    break;
                case 'e':
                    if (own && (before == 'a' || before == 'A' || before == 'i' || before == 'I')) b.append('y');
                    b.append(open && nasal[i] ? "ei" : "e");
                    break;
                case 'R': b.append("ri"); break;
                case '3': b.append("ai"); break;
                case '4': b.append("au"); break;
                default: b.append(vowel[i]);
            }
            // the nasal of maine and unhone is the consonant that follows
            if (nasal[i] && !(i < last && (cons[i + 1].equals("n") || cons[i + 1].equals("m")))) b.append(i < last && !cons[i + 1].isEmpty() && "pbm".indexOf(cons[i + 1].charAt(0)) >= 0 ? "m" : "n");
        }
        return b.toString();
    }
}
