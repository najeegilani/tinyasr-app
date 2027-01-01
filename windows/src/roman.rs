//! Writes Hindi or Urdu, given in Devanagari, in Roman letters the way people text: "आप कैसे हैं" is "aap kaise hain".
//! The same rules and word lists as the Android app (src/.../Roman.java). Words with a customary spelling come from the
//! lists (../roman), the others from their sounds. Anything that is not Devanagari stays as it is.

use std::collections::HashMap;

#[derive(Default)]
pub struct Roman {
    words: HashMap<String, String>,
}

impl Roman {
    pub fn new() -> Roman {
        let mut r = Roman::default();
        r.add(include_str!("../../roman/learned.txt"));
        r.add(include_str!("../../roman/common.txt"));
        r
    }

    /// Reads a list of "word spelling" lines; a later list wins over an earlier one.
    fn add(&mut self, list: &str) {
        let mut plain = HashMap::new();
        for line in list.lines() {
            if line.starts_with('#') {
                continue;
            }
            let Some((word, spelling)) = line.split_once(' ') else { continue };
            if word.is_empty() {
                continue;
            }
            let (word, spelling) = (tidy(word), spelling.trim().to_string());
            let without = without_dots(&word);
            if without != word {
                plain.insert(without, spelling.clone());
            }
            self.words.insert(word, spelling);
        }
        // the recognizer often leaves the dot of ज़ or क़ out
        self.words.extend(plain);
    }

    pub fn of(&self, text: &str) -> String {
        let mut out = String::with_capacity(text.len());
        let mut chars = text.chars().peekable();
        while let Some(c) = chars.next() {
            if is_letter(c) {
                let mut word = String::from(c);
                while let Some(&d) = chars.peek() {
                    if !(is_letter(d) || d == '\u{200c}' || d == '\u{200d}') {
                        break;
                    }
                    word.push(d);
                    chars.next();
                }
                out.push_str(&self.word(&word));
            } else if c == '।' || c == '॥' {
                out.push('.');
            } else if ('०'..='९').contains(&c) {
                out.push(char::from(b'0' + (c as u32 - '०' as u32) as u8));
            } else {
                out.push(c);
            }
        }
        out
    }

    fn word(&self, raw: &str) -> String {
        let w = tidy(raw);
        match self.words.get(&w).or_else(|| self.words.get(&without_dots(&w))) {
            Some(known) => known.clone(),
            None => sound(&w),
        }
    }
}

fn is_letter(c: char) -> bool {
    ('\u{0900}'..='\u{097f}').contains(&c) && c != '।' && c != '॥' && !('०'..='९').contains(&c) && c != '॰'
}

/// One spelling for what Unicode or habit writes in several ways.
fn tidy(w: &str) -> String {
    let mut b = String::with_capacity(w.len());
    for c in w.chars() {
        if ('\u{0958}'..='\u{095f}').contains(&c) {
            b.push("कखगजडढफय".chars().nth(c as usize - 0x958).unwrap());
            b.push('\u{093c}');
        } else if c == 'ँ' {
            b.push('ं');
        } else if c != '\u{200c}' && c != '\u{200d}' {
            b.push(c);
        }
    }
    b
}

fn without_dots(w: &str) -> String {
    let mut b = String::with_capacity(w.len());
    let mut before = '\0';
    for c in w.chars() {
        if !(c == '\u{093c}' && "कखगजफ".contains(before)) {
            b.push(c);
        }
        before = c;
    }
    b
}

const CONSONANTS: &str = "कखगघङचछजझञटठडढणतथदधनपफबभमयरलवशषसहळ";
const SOUNDS: [&str; 34] = [
    "k", "kh", "g", "gh", "n", "ch", "ch", "j", "jh", "n", "t", "th", "d", "dh", "n", "t", "th", "d", "dh", "n", "p", "f", "b", "bh",
    "m", "y", "r", "l", "w", "sh", "sh", "s", "h", "l",
];
/// Vowels as letters and as signs; the same place is the same vowel.
const LETTERS: &str = "अआइईउऊऋएऐओऔऑऍऎऒ";
const SIGNS: &str = "\0ािीुूृेैोौॉॅॆॊ";
const VOWELS: &str = "aAiIuURe3o4oeeo";
const NONE: char = '\0';

fn place(list: &str, c: char) -> Option<usize> {
    list.chars().position(|d| d == c)
}

/// Splits the word into consonants with the vowel after each, drops the vowels nobody says, and spells the rest.
fn sound(w: &str) -> String {
    let chars: Vec<char> = w.chars().collect();
    let mut cons: Vec<&str> = Vec::new();
    let mut vowel: Vec<char> = Vec::new();
    let mut nasal: Vec<bool> = Vec::new();
    for (i, &c) in chars.iter().enumerate() {
        let dot = chars.get(i + 1) == Some(&'\u{093c}');
        if let Some(at) = place(CONSONANTS, c) {
            let mut s = SOUNDS[at];
            if dot {
                s = match c {
                    'क' => "q",
                    'ज' => "z",
                    'ड' => "r",
                    'ढ' => "rh",
                    _ => s,
                };
            } else if c == 'ञ' && vowel.last() == Some(&NONE) && cons.last() == Some(&"j") {
                *cons.last_mut().unwrap() = "g"; // ज्ञ
                s = "y";
            }
            cons.push(s);
            vowel.push('a');
            nasal.push(false);
        } else if let Some(at) = place(LETTERS, c) {
            cons.push("");
            vowel.push(VOWELS.chars().nth(at).unwrap());
            nasal.push(false);
        } else if let Some(at) = place(SIGNS, c).filter(|&at| at > 0 && !cons.is_empty()) {
            *vowel.last_mut().unwrap() = VOWELS.chars().nth(at).unwrap();
        } else if c == '्' && !cons.is_empty() {
            *vowel.last_mut().unwrap() = NONE;
        } else if c == 'ं' && !cons.is_empty() {
            *nasal.last_mut().unwrap() = true;
        } else if c == 'ः' {
            cons.push("h");
            vowel.push(NONE);
            nasal.push(false);
        }
    }
    let n = cons.len();
    if n == 0 {
        return String::new();
    }
    let last = n - 1;
    if last > 0 && nasal[last - 1] && vowel[last - 1] == 'A' && cons[last] == "w" && vowel[last] == 'a' {
        cons[last] = ""; // gaon
        vowel[last] = 'o';
        nasal[last] = true;
        nasal[last - 1] = false;
    }
    if last > 0
        && vowel[last] == 'a'
        && !cons[last].is_empty()
        && !nasal[last]
        && !(vowel[last - 1] == NONE && (cons[last] == "y" || cons[last] == "w"))
    {
        vowel[last] = NONE;
    }
    for i in (1..last).rev() {
        if vowel[i] == 'a' && !nasal[i] && !cons[i].is_empty() && vowel[i - 1] != NONE && !nasal[i - 1] && vowel[i + 1] != NONE && !cons[i + 1].is_empty() {
            vowel[i] = NONE;
        }
    }

    let syllables = vowel.iter().filter(|&&v| v != NONE).count();
    let mut b = String::new();
    let mut seen = 0;
    for i in 0..n {
        let before = if i == 0 { NONE } else { vowel[i - 1] };
        if i > 0 && before == NONE && cons[i].starts_with("ch") && cons[i - 1] == "ch" {
            b.truncate(b.len() - 2); // acha
        } else if i > 0 && before == NONE && cons[i].len() == 2 && cons[i - 1] == cons[i] && cons[i].ends_with('h') {
            b.truncate(b.len() - 1); // likkha
        }
        b.push_str(cons[i]);
        if vowel[i] == NONE {
            continue;
        }
        seen += 1;
        let end = seen == syllables; // the last syllable
        let open = i == last;
        let plural = seen + 1 == syllables && seen == 1 && nasal[last] && (vowel[last] == 'e' || vowel[last] == 'o') && vowel[last - 1] != NONE;
        let own = cons[i].is_empty() && i > 0; // a vowel right after a vowel
        let next_empty = i < last && cons[i + 1].is_empty();
        match vowel[i] {
            'a' => {
                let h = i < last && cons[i + 1] == "h" && if vowel[i + 1] == NONE { i + 1 < last } else { vowel[i + 1] == 'a' };
                b.push_str(if h { "e" } else { "a" });
            }
            'A' => {
                let long = i == 0 && cons[0].is_empty() || !own && (syllables == 1 && (!open || nasal[i]) || plural && !cons[last].is_empty());
                b.push_str(if long { "aa" } else { "a" });
            }
            'I' => {
                if own && before == 'a' {
                    b.push_str("yi");
                } else if own || open && !nasal[i] {
                    b.push('i');
                } else if nasal[i] {
                    b.push_str(if syllables == 1 { "ee" } else { "i" });
                } else {
                    b.push_str(if end || seen == 1 && !next_empty { "ee" } else { "i" });
                }
            }
            'U' => {
                if own || open && !nasal[i] || nasal[i] && syllables > 1 {
                    b.push('u');
                } else {
                    b.push_str(if next_empty { "u" } else { "oo" });
                }
            }
            'e' => {
                if own && matches!(before, 'a' | 'A' | 'i' | 'I') {
                    b.push('y');
                }
                b.push_str(if open && nasal[i] { "ei" } else { "e" });
            }
            'R' => b.push_str("ri"),
            '3' => b.push_str("ai"),
            '4' => b.push_str("au"),
            v => b.push(v),
        }
        // the nasal of maine and unhone is the consonant that follows
        if nasal[i] && !(i < last && (cons[i + 1] == "n" || cons[i + 1] == "m")) {
            let m = i < last && cons[i + 1].chars().next().is_some_and(|c| "pbm".contains(c));
            b.push(if m { 'm' } else { 'n' });
        }
    }
    b
}
