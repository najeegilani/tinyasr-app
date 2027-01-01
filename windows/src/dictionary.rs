//! The user's own words, with the rules of the Android app (Dictionary.java and Corrections.java): what the recognizer
//! writes and what it should have written. Entries come from corrections made by hand or are added to the file.

use std::collections::{HashSet, VecDeque};

/// The longest phrase on either side, in words.
const MAX_WORDS: usize = 3;
/// A replacement this much alike, from 0 to 1, is a correction and not a change of mind.
const ALIKE: f64 = 0.5;
const MAX_FIELD: usize = 20_000;

const EVERYDAY: &str = "a about after again all also am an and any are as ask at back bad be because been before best big \
    but buy by call came can car come could day did do does done down eat end even every far few find fine first for from \
    get give go going good got great had has have he hear her here him his home hot how i if in into is it its just keep \
    know last late later left let like little long look lot made make man many may me mean meet men more most much must my \
    need new next nice night no not now of off ok okay old on once one only or other our out over own part pay people place \
    please put read really right run said same saw say see send set she should show so some soon still such sure take talk \
    tell than thank thanks that the their them then there these they thing think this those time to today told tomorrow too \
    two under up us use very want was way we week well went were what when where which while who why will with work would \
    write yes yesterday yet you your hi hello bye \
    میں ہے ہیں کا کی کے کو سے پر اور یہ وہ ہم تم آپ نہیں کیا تھا تھی تھے بھی تو ہی جو کہ اس ان ایک";

const HEADER: &str = "# Voice Typing's dictionary: one word or phrase per line, as\n\
    #   what it writes = what it should write\n\
    # for example:  grog pot = grokbot\n\
    # A line starting with ? waits until you make the same correction again. Save the file and it is used.\n";

#[derive(Clone, Debug, PartialEq)]
pub struct Entry {
    pub heard: String,
    pub written: String,
    /// An entry that would change everyday words waits until the same correction was made twice.
    pub active: bool,
}

#[derive(Clone, Default)]
pub struct Dictionary {
    entries: Vec<Entry>,
    common: HashSet<String>,
}

/// Where the word is, past any punctuation.
fn bounds(w: &str) -> (usize, usize) {
    match w.find(is_word) {
        Some(a) => (a, w.char_indices().rev().find(|&(_, c)| is_word(c)).map_or(a, |(i, c)| i + c.len_utf8())),
        None => (w.len(), 0),
    }
}

fn is_word(c: char) -> bool {
    // letters and digits, and the marks written on them
    c.is_alphanumeric()
        || matches!(c, '\u{0300}'..='\u{036f}' | '\u{0610}'..='\u{061a}' | '\u{064b}'..='\u{065f}' | '\u{0670}'
            | '\u{06d6}'..='\u{06dc}' | '\u{06df}'..='\u{06e8}' | '\u{06ea}'..='\u{06ed}' | '\u{0900}'..='\u{0903}'
            | '\u{093a}'..='\u{094f}')
        || c > '\u{ffff}'
}

/// What makes two phrases the same: letters and digits, without case, spaces or punctuation.
pub fn key(phrase: &str) -> String {
    phrase.chars().filter(|&c| is_word(c)).flat_map(char::to_lowercase).collect()
}

fn clean(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

impl Dictionary {
    /// `more`: further everyday words, such as the Roman Urdu ones.
    pub fn new<'a>(more: impl Iterator<Item = &'a str>) -> Dictionary {
        Dictionary { entries: Vec::new(), common: EVERYDAY.split_whitespace().chain(more).map(key).collect() }
    }

    pub fn load(&mut self, saved: &str) {
        self.entries.clear();
        for line in saved.trim_start_matches('\u{feff}').lines() {
            let line = line.trim();
            if line.starts_with('#') {
                continue;
            }
            let (line, active) = match line.strip_prefix('?') {
                Some(rest) => (rest, false),
                None => (line, true),
            };
            let Some((heard, written)) = line.split_once('=') else { continue };
            self.put(Entry { heard: clean(heard), written: clean(written), active });
        }
    }

    pub fn save(&self) -> String {
        let mut out = String::from(HEADER);
        for e in &self.entries {
            let mark = if e.active { "" } else { "? " };
            out.push_str(&format!("{mark}{} = {}\n", e.heard, e.written));
        }
        out
    }

    fn find(&self, k: &str) -> Option<usize> {
        self.entries.iter().position(|e| key(&e.heard) == k)
    }

    fn put(&mut self, entry: Entry) {
        let k = key(&entry.heard);
        if k.is_empty() || entry.written.is_empty() || entry.heard == entry.written {
            return;
        }
        match self.find(&k) {
            Some(i) => self.entries[i] = entry,
            None => self.entries.push(entry),
        }
    }

    pub fn remove(&mut self, heard: &str) {
        if let Some(i) = self.find(&key(heard)) {
            self.entries.remove(i);
        }
    }

    /// The user changed heard to written. Returns the entry if it is in use from now on, or None: nothing to tell yet
    /// (everyday words, seen once), or the change took an entry back.
    pub fn learn(&mut self, heard: &str, written: &str) -> Option<Entry> {
        let (k, w) = (key(heard), key(written));
        if k.is_empty() || w.is_empty() {
            return None;
        }
        // the app wrote a dictionary word and the user put the old one back: forget that entry
        let before = self.entries.len();
        self.entries.retain(|e| !(key(&e.written) == k && key(&e.heard) == w));
        if self.entries.len() != before {
            return None;
        }
        if let Some(i) = self.find(&k) {
            let old = &mut self.entries[i];
            if old.written == written {
                if old.active {
                    return None;
                }
                old.active = true;
                return Some(old.clone());
            }
        }
        let everyday = heard.split(' ').all(|w| self.common.contains(&key(w)));
        let entry = Entry { heard: heard.to_string(), written: written.to_string(), active: !everyday };
        self.put(entry.clone());
        entry.active.then_some(entry)
    }

    /// `text` with the dictionary's words in place of what was heard.
    pub fn apply(&self, text: &str) -> String {
        if self.entries.is_empty() || text.is_empty() {
            return text.to_string();
        }
        let w: Vec<&str> = text.split(' ').collect();
        let mut out: Vec<String> = Vec::new();
        let mut i = 0;
        while i < w.len() {
            let found = (1..=MAX_WORDS.min(w.len() - i)).rev().find_map(|n| self.matching(&w[i..i + n]).map(|e| (n, e)));
            let Some((n, e)) = found else {
                out.push(w[i].to_string());
                i += 1;
                continue;
            };
            let (first, last) = (w[i], w[i + n - 1]);
            let (start, end) = (bounds(first).0, bounds(last).1);
            let mut spelling = e.written.clone();
            // keep the capital of a sentence's start
            let upper = |s: &str| s.chars().next().is_some_and(char::is_uppercase);
            if upper(&first[start..]) && !upper(&e.heard) {
                let mut c = spelling.chars();
                if let Some(head) = c.next() {
                    spelling = head.to_uppercase().chain(c).collect();
                }
            }
            out.push(format!("{}{spelling}{}", &first[..start], &last[end..]));
            i += n;
        }
        out.join(" ")
    }

    fn matching(&self, words: &[&str]) -> Option<&Entry> {
        let mut k = String::new();
        for (i, w) in words.iter().enumerate() {
            let (a, b) = bounds(w);
            // no match across a comma or a full stop
            if i > 0 && a > 0 || i + 1 < words.len() && b < w.len() {
                return None;
            }
            let part = key(w);
            if part.is_empty() {
                return None;
            }
            k.push_str(&part);
        }
        self.find(&k).map(|i| &self.entries[i]).filter(|e| e.active)
    }

    /// How many words at the end may be the start of a longer entry, whose rest has not arrived yet.
    fn open(&self, w: &[&str]) -> usize {
        (1..=(MAX_WORDS - 1).min(w.len()))
            .rev()
            .find(|&n| {
                self.entries.iter().any(|e| {
                    let h: Vec<&str> = e.heard.split(' ').collect();
                    e.active && h.len() > n && w[w.len() - n..].iter().zip(&h).all(|(s, h)| bounds(s).1 >= s.len() && key(s) == key(h))
                })
            })
            .unwrap_or(0)
    }

    /// One dictation's words arrive a few at a time: the text that can be written now. `held` keeps the rest.
    pub fn feed(&self, held: &mut String, committed: &str) -> String {
        let mut all = std::mem::take(held);
        if !all.is_empty() && !committed.is_empty() {
            all.push(' ');
        }
        all.push_str(committed);
        if self.entries.is_empty() || all.is_empty() {
            return all;
        }
        let done = self.apply(&all);
        let w: Vec<&str> = done.split(' ').collect();
        let n = self.open(&w);
        if n == 0 {
            return done;
        }
        *held = w[w.len() - n..].join(" ");
        w[..w.len() - n].join(" ")
    }

    /// What was held back, at the dictation's end.
    pub fn rest(&self, held: &mut String) -> String {
        self.apply(&std::mem::take(held))
    }

    fn is_common(&self, word: &str) -> bool {
        self.common.contains(&key(word))
    }
}

#[derive(Debug, PartialEq)]
pub struct Fix {
    pub heard: String,
    pub written: String,
}

/// Finds what the user corrected by hand in dictated text. It is told what was dictated and how the field reads as it
/// changes; when the editing is over, it compares the two. Nothing here is saved.
pub struct Corrections {
    common: Dictionary,
    /// The field right after the last dictated words, and as it reads now.
    seen: Option<(String, String)>,
    /// Dictated text not seen in the field yet.
    awaited: Option<String>,
    dictated: HashSet<String>,
}

impl Corrections {
    pub fn new(common: Dictionary) -> Corrections {
        Corrections { common, seen: None, awaited: None, dictated: HashSet::new() }
    }

    pub fn watching(&self) -> bool {
        self.seen.is_some() || self.awaited.is_some()
    }

    /// The field was changed since the dictated words arrived.
    pub fn edited(&self) -> bool {
        self.seen.as_ref().is_some_and(|(a, b)| a != b)
    }

    /// The app is about to write text into the field.
    pub fn writing(&mut self, text: &str) -> Vec<Fix> {
        let found = self.compare();
        self.seen = None;
        match &mut self.awaited {
            Some(a) => {
                a.push(' ');
                a.push_str(text);
            }
            None => self.awaited = Some(text.to_string()),
        }
        self.dictated.extend(text.split_whitespace().map(key).filter(|k| !k.is_empty()));
        found
    }

    /// The field reads like this.
    pub fn field(&mut self, text: &str) -> Vec<Fix> {
        if !self.watching() || text.len() > 4 * MAX_FIELD || text.chars().count() > MAX_FIELD {
            return Vec::new();
        }
        if let Some(a) = &self.awaited {
            if key(text).contains(&key(a)) {
                self.seen = Some((text.to_string(), text.to_string()));
                self.awaited = None;
            }
            return Vec::new();
        }
        let Some((before, now)) = &mut self.seen else { return Vec::new() };
        if text.trim().is_empty() {
            // emptied at once: sent. Erased letter by letter: the user may be typing it again.
            return if now.trim().chars().count() * 2 >= before.trim().chars().count() { self.finish() } else { Vec::new() };
        }
        *now = text.to_string();
        Vec::new()
    }

    /// The editing is over: the message was sent, or another field has the focus.
    pub fn finish(&mut self) -> Vec<Fix> {
        let found = self.compare();
        self.seen = None;
        self.awaited = None;
        self.dictated.clear();
        found
    }

    fn compare(&self) -> Vec<Fix> {
        let mut found = Vec::new();
        let Some((before, now)) = &self.seen else { return found };
        if before == now {
            return found;
        }
        let words = |t: &str| -> Vec<String> {
            t.split_whitespace()
                .filter_map(|w| {
                    let (a, b) = bounds(w);
                    (a < b).then(|| w[a..b].to_string())
                })
                .collect()
        };
        let (a, b) = (words(before), words(now));
        let (n, m) = (a.len(), b.len());
        if n > 1000 || m > 1000 {
            return found;
        }
        // the longest run of words that stayed; between its words are the replaced stretches
        let mut same = vec![vec![0u16; m + 1]; n + 1];
        for i in (0..n).rev() {
            for j in (0..m).rev() {
                same[i][j] = if a[i] == b[j] { same[i + 1][j + 1] + 1 } else { same[i + 1][j].max(same[i][j + 1]) };
            }
        }
        let (mut i, mut j, mut from_a, mut from_b) = (0, 0, 0, 0);
        while i <= n && j <= m {
            let kept = i < n && j < m && a[i] == b[j];
            if kept || i == n && j == m {
                if i > from_a && j > from_b {
                    self.replaced(&a, (from_a, i), &b, (from_b, j), &mut found);
                }
                if !kept {
                    break;
                }
                i += 1;
                j += 1;
                (from_a, from_b) = (i, j);
            } else if j == m || i < n && same[i + 1][j] >= same[i][j + 1] {
                i += 1;
            } else {
                j += 1;
            }
        }
        found
    }

    /// Takes the most alike pair of phrases in the stretch, then looks on both sides of it.
    fn replaced(&self, a: &[String], (a0, a1): (usize, usize), b: &[String], (b0, b1): (usize, usize), found: &mut Vec<Fix>) {
        if a1 - a0 > 40 || b1 - b0 > 40 {
            return;
        }
        let (mut best, mut x, mut xn, mut y, mut yn) = (0.0, 0, 0, 0, 0);
        for i in a0..a1 {
            for p in (1..=MAX_WORDS).take_while(|&p| i + p <= a1 && self.dictated.contains(&key(&a[i + p - 1]))) {
                let heard = key(&a[i..i + p].concat());
                for j in b0..b1 {
                    for q in (1..=MAX_WORDS).take_while(|&q| j + q <= b1) {
                        let s = alike(&heard, &key(&b[j..j + q].concat()));
                        // of two equally good pairs, the one with fewer words
                        if s > best || s == best && p + q < xn + yn {
                            (best, x, xn, y, yn) = (s, i, p, j, q);
                        }
                    }
                }
            }
        }
        if best < ALIKE {
            return;
        }
        self.replaced(a, (a0, x), b, (b0, y), found);
        let (heard, written) = (a[x..x + xn].join(" "), b[y..y + yn].join(" "));
        // a change of capitals alone counts for a name in the middle of a text, not for the start of a sentence
        let capitals = heard.to_lowercase() == written.to_lowercase();
        if heard != written && !(capitals && (x == 0 || self.common.is_common(&heard))) {
            found.push(Fix { heard, written });
        }
        self.replaced(a, (x + xn, a1), b, (y + yn, b1), found);
    }
}

/// 1 for the same letters, 0 for nothing alike: one minus the edit distance over the length.
fn alike(a: &str, b: &str) -> f64 {
    let (a, b): (Vec<char>, Vec<char>) = (a.chars().collect(), b.chars().collect());
    let (n, m) = (a.len(), b.len());
    if !(2..=60).contains(&n) || !(2..=60).contains(&m) {
        return 0.0;
    }
    let mut row: VecDeque<usize> = (0..=m).collect();
    for i in 1..=n {
        let mut corner = row[0];
        row[0] = i;
        for j in 1..=m {
            let d = (corner + usize::from(a[i - 1] != b[j - 1])).min(1 + row[j].min(row[j - 1]));
            corner = row[j];
            row[j] = d;
        }
    }
    1.0 - row[m] as f64 / n.max(m) as f64
}

/// The cases of test/DictionaryTest.java.
#[cfg(test)]
mod tests {
    use super::*;

    fn fix(dictated: &str, states: &[&str]) -> String {
        let mut c = Corrections::new(Dictionary::new(std::iter::empty()));
        let mut all = c.writing(dictated);
        all.extend(c.field(dictated));
        for s in states {
            all.extend(c.field(s));
        }
        all.extend(c.finish());
        all.iter().map(|f| format!("{}>{};", f.heard, f.written)).collect()
    }

    #[test]
    fn corrections() {
        assert_eq!(fix("ask grog pot about it", &["ask grokbot about it"]), "grog pot>grokbot;");
        assert_eq!(fix("grog pot", &["grokbot is great"]), "grog pot>grokbot;");
        assert_eq!(fix("grog pot", &["grog po", "grog ", "g", "", "g", "grok", "grokbot"]), "grog pot>grokbot;");
        assert_eq!(fix("ask grog pot", &["ask grokbot", ""]), "grog pot>grokbot;");
        assert_eq!(fix("see you tomorrow", &["see you today"]), "");
        assert_eq!(fix("see you tomorrow", &[""]), "");
        assert_eq!(fix("see you", &["see you at five"]), "");
        assert_eq!(fix("call grog pot now", &["call now"]), "");
        assert_eq!(fix("najee", &["Najee"]), "");
        assert_eq!(fix("ask najee", &["ask Najee"]), "najee>Najee;");
        assert_eq!(fix("I met jon and sara", &["I met John and Sarah"]), "jon>John;sara>Sarah;");
        assert_eq!(fix("grog pot.", &["grokbot."]), "grog pot>grokbot;");
        assert_eq!(fix("میرا نام نجی ہے", &["میرا نام ناجی ہے"]), "نجی>ناجی;");
        let mut c = Corrections::new(Dictionary::new(std::iter::empty()));
        c.writing("hello");
        c.field("old grog hello");
        c.field("old grok hello");
        assert_eq!(c.finish(), []);
    }

    #[test]
    fn dictionary() {
        let mut d = Dictionary::new(std::iter::empty());
        assert!(d.learn("grog pot", "grokbot").is_some());
        assert_eq!(d.apply("ask grog pot, and Grog pot. grogpot"), "ask grokbot, and Grokbot. grokbot");
        assert_eq!(d.apply("grog, pot"), "grog, pot");
        let mut held = String::new();
        assert_eq!(d.feed(&mut held, "ask grog"), "ask");
        assert_eq!(d.feed(&mut held, "pot today"), "grokbot today");
        assert_eq!(d.feed(&mut held, "a grog"), "a");
        assert_eq!(d.rest(&mut held), "grog");
        assert!(d.learn("there", "their").is_none());
        assert_eq!(d.apply("there"), "there");
        assert!(d.learn("there", "their").is_some());
        assert_eq!(d.apply("there"), "their");
        assert!(d.learn("their", "there").is_none());
        assert_eq!(d.apply("there their"), "there their");
        let mut e = Dictionary::new(std::iter::empty());
        e.load(&d.save());
        assert_eq!(e.apply("grog pot"), "grokbot");
        e.load("get hub = GitHub\r\n? so = sew\n");
        assert_eq!(e.apply("Get hub so"), "GitHub so");
        e.remove("get hub");
        assert_eq!(e.apply("get hub"), "get hub");
    }
}
