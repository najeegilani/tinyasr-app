//! The three choices on the bubble, and what is remembered between runs (settings.json).

use std::path::PathBuf;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Lang {
    En,
    Ur,
    /// Spoken Urdu or Hindi in Roman letters: the model's Hindi output turned into Roman letters.
    Roman,
}

impl Lang {
    pub const ALL: [Lang; 3] = [Lang::En, Lang::Ur, Lang::Roman];

    pub fn id(self) -> &'static str {
        ["en", "ur", "roman"][self as usize]
    }
    /// For the recognizer.
    pub fn code(self) -> &'static str {
        ["en", "ur", "hi"][self as usize]
    }
    pub fn model(self) -> &'static str {
        if self == Lang::En { "en-ru-uk.tzf" } else { "hi-mr-ur.tzf" }
    }
    pub fn label(self) -> &'static str {
        ["EN", "اردو", "Roman"][self as usize]
    }
    pub fn name(self) -> &'static str {
        ["English", "Urdu (اردو)", "Roman Urdu"][self as usize]
    }
    pub fn next(self) -> Lang {
        Lang::ALL[(self as usize + 1) % 3]
    }
    pub fn of(id: &str) -> Lang {
        Lang::ALL.into_iter().find(|l| l.id() == id).unwrap_or(Lang::En)
    }
    // what the caption says before the first words
    pub fn hold(self) -> &'static str {
        ["Listening. Let go to finish", "سن رہا ہے۔ ختم کرنے کے لیے چھوڑ دیں", "Sun raha hai. Khatam karne ke liye chor dein"][self as usize]
    }
    pub fn free(self) -> &'static str {
        ["Listening. Tap to finish", "سن رہا ہے۔ ختم کرنے کے لیے دبائیں", "Sun raha hai. Khatam karne ke liye dabayein"][self as usize]
    }
    pub fn finishing(self) -> &'static str {
        ["Finishing…", "مکمل ہو رہا ہے…", "Mukammal ho raha hai…"][self as usize]
    }
}

/// Stands for Ctrl and Win together, which is no single key.
pub const CHORD: u32 = 0x100;

/// The key that works like the microphone: hold to talk, or tap for hands-free.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum TalkKey {
    CtrlWin,
    RightCtrl,
    F9,
    Off,
}

impl TalkKey {
    pub const ALL: [TalkKey; 4] = [TalkKey::CtrlWin, TalkKey::RightCtrl, TalkKey::F9, TalkKey::Off];
    pub fn id(self) -> &'static str {
        ["ctrlwin", "rctrl", "f9", "off"][self as usize]
    }
    pub fn name(self) -> &'static str {
        ["Ctrl+Win", "Right Ctrl", "F9", "None"][self as usize]
    }
    pub fn vk(self) -> u32 {
        [CHORD, 0xA3, 0x78, 0][self as usize]
    }
}

pub struct Settings {
    file: PathBuf,
    pub lang: Lang,
    pub key: TalkKey,
    pub bubble: bool,
    pub auto_update: bool,
    /// Learn from corrections made by hand.
    pub learn: bool,
    /// The bubble's place, from the left (0) to the right (1) and from the top to the bottom of the screen it is on.
    pub at: (f32, f32),
    /// A point on that screen.
    pub screen: (i32, i32),
}

impl Settings {
    pub fn load(file: PathBuf) -> Settings {
        let v: serde_json::Value = std::fs::read(&file).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        let number = |k: &str, d: f64| v[k].as_f64().unwrap_or(d);
        Settings {
            lang: Lang::of(v["lang"].as_str().unwrap_or("en")),
            key: TalkKey::ALL.into_iter().find(|k| Some(k.id()) == v["talk_key"].as_str()).unwrap_or(TalkKey::CtrlWin),
            bubble: v["bubble"].as_bool().unwrap_or(true),
            auto_update: v["auto_update"].as_bool().unwrap_or(true),
            learn: v["learn"].as_bool().unwrap_or(true),
            at: (number("x", 0.98) as f32, number("y", 0.86) as f32),
            screen: (number("screen_x", 0.0) as i32, number("screen_y", 0.0) as i32),
            file,
        }
    }

    pub fn save(&self) {
        let v = serde_json::json!({
            "lang": self.lang.id(), "talk_key": self.key.id(), "bubble": self.bubble, "auto_update": self.auto_update, "learn": self.learn,
            "x": self.at.0, "y": self.at.1, "screen_x": self.screen.0, "screen_y": self.screen.1,
        });
        if let Err(e) = std::fs::write(&self.file, v.to_string()) {
            crate::log(&format!("settings: {e}"));
        }
    }
}
