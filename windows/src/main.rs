//! Voice Typing for Windows: a small bubble over every app (and the keys Ctrl+Win) to talk instead of typing.
//! Hold to talk and let go to finish, or tap, talk hands-free, and tap again. Speech is recognized on the computer by
//! tinyasr. The same behaviour as the Android app in ../src.

#![windows_subsystem = "windows"]

mod audio;
mod dictionary;
mod draw;
mod engine;
mod input;
mod install;
mod reader;
mod roman;
mod settings;
mod update;

use dictionary::{Dictionary, Entry, Fix};
use draw::{Canvas, Font};
use engine::{Control, Engine, Error, Report};
use settings::{CHORD, Lang, Settings, TalkKey};
use std::cell::RefCell;
use std::io::Write as _;
use std::path::{Path, PathBuf};
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicIsize, Ordering};
use std::sync::mpsc::Sender;
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::Com::{COINIT_APARTMENTTHREADED, CoInitializeEx};
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::System::Threading::{CreateMutexW, OpenMutexW, ReleaseMutex, SYNCHRONIZATION_SYNCHRONIZE, WaitForSingleObject};
use windows_sys::Win32::UI::HiDpi::GetDpiForSystem;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::*;
use windows_sys::Win32::UI::Shell::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

/// A press at least this long is "hold to talk", a shorter one a tap.
const HOLD: Duration = Duration::from_millis(300);
const NOTE: Duration = Duration::from_secs(4);

const WM_ENGINE: u32 = WM_APP + 1;
const WM_KEY: u32 = WM_APP + 2;
const WM_TRAY: u32 = WM_APP + 3;
const WM_UPDATE: u32 = WM_APP + 4;
const WM_OTHER_INPUT: u32 = WM_APP + 5;
const WM_SHOW: u32 = WM_APP + 6;
const WM_LEARNED: u32 = WM_APP + 7;
const TIMER_FRAME: usize = 1;
const TIMER_NOTE: usize = 2;
const TIMER_UPDATE: usize = 3;
const TIMER_TOP: usize = 4;
/// Ctrl+Alt shortcuts: hands-free on or off, next language, show or hide the bubble.
const SHORTCUTS: [(i32, u16); 3] = [(1, VK_SPACE), (2, b'L' as u16), (3, b'B' as u16)];

/// Raise when the model files in the exe change, so that they are unpacked again.
const MODELS_VERSION: u32 = 1;
const CLASS: &str = "VoiceTypingMain";
const MUTEX: &str = "VoiceTypingRunning";

static MAIN: AtomicIsize = AtomicIsize::new(0);
static LOG: OnceLock<PathBuf> = OnceLock::new();

pub fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain([0]).collect()
}

/// Problems go to log.txt next to the app (never what was said).
pub fn log(line: &str) {
    if let Some(path) = LOG.get() {
        if std::fs::metadata(path).is_ok_and(|m| m.len() > 200_000) {
            let _ = std::fs::remove_file(path);
        }
        if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
            let t = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs());
            let _ = writeln!(f, "{t} {line}");
        }
    }
}

/// The samples of a 16 kHz mono 16-bit WAV file.
pub fn wav(path: &Path) -> Option<Vec<f32>> {
    let b = std::fs::read(path).ok()?;
    let mut at = 12;
    while at + 8 <= b.len() {
        let size = u32::from_le_bytes(b[at + 4..at + 8].try_into().unwrap()) as usize;
        if &b[at..at + 4] == b"data" {
            let data = &b[at + 8..b.len().min(at + 8 + size)];
            return Some(data.chunks_exact(2).map(|s| f32::from(i16::from_le_bytes([s[0], s[1]])) / 32768.0).collect());
        }
        at += 8 + size + (size & 1);
    }
    None
}

fn post(message: u32, wparam: usize, lparam: isize) -> bool {
    let window = MAIN.load(Ordering::SeqCst) as HWND;
    unsafe { PostMessageW(window, message, wparam, lparam) != 0 }
}

// ---- state ----

struct Dictation {
    id: u64,
    lang: Lang,
    control: Arc<Control>,
    /// Hands-free (a tap), not held.
    free: bool,
    /// The words not final yet.
    open: String,
    /// The window the words are for.
    target: HWND,
    /// Final words that wait for the talk key to be let go (typed now they would act as shortcuts).
    waiting: String,
    /// Final words that could not be typed.
    lost: String,
    /// The recognizer is through with it; Some(error) waits with it for the talk key.
    ended: Option<Option<Error>>,
    /// Words that may be the start of a dictionary phrase, until the rest arrives.
    held: String,
}

/// The press on the bubble.
struct Press {
    at: POINT,
    from: POINT,
    since: Instant,
    on_mic: bool,
    stop_on_up: bool,
    dragging: bool,
}

struct App {
    bubble: HWND,
    caption: HWND,
    settings: Settings,
    engine: Engine,
    scale: f32,
    shown_at: POINT,
    caption_shown: bool,
    recording: Option<Dictation>,
    finishing: Vec<Dictation>,
    next_id: u64,
    press: Option<Press>,
    /// The talk key is down: since when, and whether this press ends a hands-free dictation.
    key: Option<(Instant, bool)>,
    level: f32,
    shown_level: f32,
    note: Option<String>,
    /// Where text was last typed, until the user types or clicks: a space goes before what follows.
    typed_into: HWND,
    update: Option<update::Release>,
    dictionary: Dictionary,
    dictionary_file: PathBuf,
    reader: Sender<reader::Message>,
    /// The entry just learned, while the caption offers to take it back.
    learned: Option<Entry>,
}

thread_local! {
    static APP: RefCell<Option<App>> = const { RefCell::new(None) };
}

/// Runs f on the app, unless it is already running something (a window message sent from within).
fn with<R>(f: impl FnOnce(&mut App) -> R) -> Option<R> {
    APP.with(|a| a.try_borrow_mut().ok()?.as_mut().map(f))
}

fn work_area(near: POINT) -> RECT {
    unsafe {
        let mut info: MONITORINFO = std::mem::zeroed();
        info.cbSize = size_of::<MONITORINFO>() as u32;
        GetMonitorInfoW(MonitorFromPoint(near, MONITOR_DEFAULTTONEAREST), &mut info);
        info.rcWork
    }
}

impl App {
    fn dp(&self, v: f32) -> i32 {
        (v * self.scale).round() as i32
    }

    // 102 x 52 like on Android: the language chip and the microphone
    fn size(&self) -> (i32, i32) {
        (self.dp(106.0), self.dp(56.0))
    }

    fn place(&mut self) {
        let work = work_area(POINT { x: self.settings.screen.0, y: self.settings.screen.1 });
        let (w, h) = self.size();
        self.shown_at = POINT {
            x: work.left + ((work.right - work.left - w).max(0) as f32 * self.settings.at.0.clamp(0.0, 1.0)) as i32,
            y: work.top + ((work.bottom - work.top - h).max(0) as f32 * self.settings.at.1.clamp(0.0, 1.0)) as i32,
        };
    }

    fn remember_place(&mut self) {
        let (w, h) = self.size();
        let centre = POINT { x: self.shown_at.x + w / 2, y: self.shown_at.y + h / 2 };
        let work = work_area(centre);
        let part = |at: i32, free: i32| if free <= 0 { 1.0 } else { (at as f32 / free as f32).clamp(0.0, 1.0) };
        self.settings.at = (part(self.shown_at.x - work.left, work.right - work.left - w), part(self.shown_at.y - work.top, work.bottom - work.top - h));
        self.settings.screen = (centre.x, centre.y);
        self.settings.save();
    }

    /// The dictation the bubble shows.
    fn current(&self) -> Option<&Dictation> {
        self.recording.as_ref().or(self.finishing.last())
    }

    fn draw(&mut self) {
        if !self.settings.bubble && self.current().is_none() {
            unsafe {
                ShowWindow(self.bubble, SW_HIDE);
                ShowWindow(self.caption, SW_HIDE);
            }
            self.caption_shown = false;
            return;
        }
        let s = self.scale;
        let (w, h) = self.size();
        let c = Canvas::new(w, h);
        c.panel(1.0, 1.0, w as f32 - 2.0, h as f32 - 2.0, h as f32 / 2.0 - 1.0);
        let chip = self.settings.lang;
        let font = Font::new(13.0 * s);
        c.text(chip.label(), &font, (3.0 * s, 0.0, 50.0 * s, h as f32), draw::TEXT, true, chip == Lang::Ur);

        let (cx, cy, r) = (78.0 * s, 28.0 * s, 20.0 * s);
        let listening = self.recording.is_some();
        let finishing = !listening && !self.finishing.is_empty();
        let color = if listening { draw::LIVE } else { draw::ACCENT };
        if listening {
            self.shown_level += (self.level - self.shown_level) * 0.35;
            c.circle(cx, cy, r + 6.0 * s * (0.25 + 0.75 * self.shown_level), color & 0x00FF_FFFF | 0x5000_0000);
        }
        c.circle(cx, cy, r, color);
        if finishing {
            static START: OnceLock<Instant> = OnceLock::new();
            let turn = START.get_or_init(Instant::now).elapsed().as_millis() as f32 * 0.36 % 360.0;
            c.arc(cx, cy, r + 3.0 * s, turn, 100.0, color, 2.5 * s);
        }
        if self.recording.as_ref().is_some_and(|d| d.free) {
            c.panel_square(cx, cy, 6.0 * s);
        } else {
            // the microphone of res/drawable/ic_mic.xml, 22 dp
            let u = 22.0 * s / 24.0;
            let (ox, oy) = (cx - 12.0 * u, cy - 12.0 * u);
            c.line(ox + 12.0 * u, oy + 5.7 * u, ox + 12.0 * u, oy + 11.3 * u, draw::WHITE, 6.4 * u);
            c.arc(ox + 12.0 * u, oy + 11.2 * u, 6.2 * u, 0.0, 180.0, draw::WHITE, 1.9 * u);
            c.line(ox + 12.0 * u, oy + 17.4 * u, ox + 12.0 * u, oy + 21.0 * u, draw::WHITE, 1.9 * u);
        }
        c.show(self.bubble, self.shown_at.x, self.shown_at.y);
        unsafe { ShowWindow(self.bubble, SW_SHOWNOACTIVATE) };
        self.draw_caption();
    }

    fn draw_caption(&mut self) {
        let lang = self.current().map_or(self.settings.lang, |d| d.lang);
        let text = match (&self.note, self.current()) {
            (_, Some(d)) if !d.open.is_empty() => Some(tail(&d.open)),
            (_, Some(d)) => {
                Some(if self.recording.is_none() { d.lang.finishing() } else if d.free { d.lang.free() } else { d.lang.hold() }.to_string())
            }
            (Some(note), None) => Some(note.clone()),
            (None, None) => None,
        };
        let Some(text) = text else {
            if self.caption_shown {
                unsafe { ShowWindow(self.caption, SW_HIDE) };
                self.caption_shown = false;
            }
            return;
        };
        let rtl = lang == Lang::Ur && text.chars().any(|c| ('\u{0600}'..='\u{06ff}').contains(&c));
        let s = self.scale;
        let font = Font::new(15.0 * s);
        let (pad_x, pad_y) = (14.0 * s, 9.0 * s);
        let (tw, th) = Canvas::new(1, 1).measure(&text, &font, 280.0 * s, rtl);
        let (w, h) = ((tw + 2.0 * pad_x).ceil() as i32 + 2, (th + 2.0 * pad_y).ceil() as i32 + 2);
        let c = Canvas::new(w, h);
        c.panel(1.0, 1.0, w as f32 - 2.0, h as f32 - 2.0, 16.0 * s);
        c.text(&text, &font, (pad_x, pad_y, w as f32 - 2.0 * pad_x + 1.0, th + 1.0), draw::TEXT, false, rtl);
        let (bw, bh) = self.size();
        let work = work_area(self.shown_at);
        let x = (self.shown_at.x + bw - w).clamp(work.left, (work.right - w).max(work.left));
        let above = self.shown_at.y - h - self.dp(6.0);
        let y = if above >= work.top { above } else { self.shown_at.y + bh + self.dp(6.0) };
        c.show(self.caption, x, y);
        unsafe {
            let style = GetWindowLongW(self.caption, GWL_EXSTYLE) as u32;
            let through = if self.learned.is_some() && self.current().is_none() { style & !WS_EX_TRANSPARENT } else { style | WS_EX_TRANSPARENT };
            if through != style {
                SetWindowLongW(self.caption, GWL_EXSTYLE, through as i32);
            }
        }
        if !self.caption_shown {
            unsafe { ShowWindow(self.caption, SW_SHOWNOACTIVATE) };
            self.caption_shown = true;
        }
    }

    fn animate(&self) {
        let on = self.current().is_some();
        LISTENING.store(isize::from(on), Ordering::SeqCst);
        unsafe {
            if on {
                SetTimer(self.bubble, TIMER_FRAME, 33, None);
            } else {
                KillTimer(self.bubble, TIMER_FRAME);
            }
        }
    }

    fn render(&mut self) {
        self.animate();
        self.draw();
    }

    fn say(&mut self, note: &str) {
        self.learned = None;
        self.note = Some(note.to_string());
        unsafe { SetTimer(self.bubble, TIMER_NOTE, NOTE.as_millis() as u32, None) };
        self.render();
    }

    // ---- the dictionary ----

    /// The file may have been edited by hand, so it is read when it is needed.
    fn load_dictionary(&mut self) {
        self.dictionary.load(&std::fs::read_to_string(&self.dictionary_file).unwrap_or_default());
    }

    fn save_dictionary(&self) {
        if let Err(e) = std::fs::write(&self.dictionary_file, self.dictionary.save()) {
            log(&format!("dictionary: {e}"));
        }
    }

    fn corrected(&mut self, fixes: Vec<Fix>) {
        if !self.settings.learn {
            return;
        }
        self.load_dictionary();
        let mut news = None;
        for f in fixes {
            news = self.dictionary.learn(&f.heard, &f.written).or(news);
        }
        self.save_dictionary();
        if let Some(e) = news {
            self.say(&format!("Learned: {} \u{2192} {}. Click here to undo.", e.heard, e.written));
            self.learned = Some(e);
            self.render();
        }
    }

    fn forget(&mut self) {
        if let Some(e) = self.learned.take() {
            self.load_dictionary();
            self.dictionary.remove(&e.heard);
            self.save_dictionary();
            self.say("Forgotten.");
        }
    }

    // ---- dictation ----

    fn begin(&mut self, free: bool) {
        self.abort();
        self.note = None;
        self.learned = None;
        self.load_dictionary();
        self.level = 0.0;
        self.shown_level = 0.0;
        self.next_id += 1;
        let (id, lang) = (self.next_id, self.settings.lang);
        let control = self.engine.start(id, lang);
        let target = unsafe { GetForegroundWindow() };
        self.recording = Some(Dictation { id, lang, control, free, open: String::new(), target, waiting: String::new(), lost: String::new(), ended: None, held: String::new() });
        self.render();
    }

    /// The press was no dictation after all (a drag, or the start of a shortcut).
    fn abort(&mut self) {
        if let Some(d) = self.recording.take() {
            d.control.cancelled.store(true, Ordering::SeqCst);
            d.control.recording.store(false, Ordering::SeqCst);
            self.render();
        }
    }

    /// Stops recording; what was said so far is still recognized.
    fn stop(&mut self) {
        if let Some(d) = self.recording.take() {
            d.control.recording.store(false, Ordering::SeqCst);
            self.finishing.push(d);
            self.render();
        }
    }

    fn report(&mut self, id: u64, report: Report) {
        let recording = self.recording.as_ref().is_some_and(|d| d.id == id);
        let at = self.finishing.iter().position(|d| d.id == id);
        if !recording && at.is_none() {
            return; // cancelled
        }
        match report {
            Report::Level(l) => {
                if recording {
                    self.level = l;
                }
            }
            Report::Silence => {
                if recording {
                    self.stop();
                }
            }
            Report::Text { committed, partial } => {
                let held = self.key.is_some();
                let d = match at {
                    Some(i) => &mut self.finishing[i],
                    None => self.recording.as_mut().unwrap(),
                };
                if let Some(p) = partial {
                    d.open = p;
                }
                let committed = self.dictionary.feed(&mut d.held, &committed);
                queue(&mut d.waiting, &committed);
                if !held {
                    self.flush();
                }
                self.render();
            }
            Report::Done(error) => {
                if recording {
                    self.stop();
                }
                if let Some(d) = self.finishing.iter_mut().find(|d| d.id == id) {
                    let rest = self.dictionary.rest(&mut d.held);
                    queue(&mut d.waiting, &rest);
                    d.ended = Some(error);
                }
                self.settle();
            }
        }
    }

    /// Closes the dictations that are through, once their words are typed (not while the talk key is down).
    fn settle(&mut self) {
        if self.key.is_none() {
            self.flush();
        }
        while let Some(i) = self.finishing.iter().position(|d| d.ended.is_some() && d.waiting.is_empty()) {
            let d = self.finishing.remove(i);
            let error = d.ended.unwrap();
            self.end(d, error);
        }
        self.render();
    }

    /// Escape: drop what is not written yet.
    fn cancel(&mut self) {
        for d in self.recording.take().into_iter().chain(self.finishing.drain(..)) {
            d.control.cancelled.store(true, Ordering::SeqCst);
            d.control.recording.store(false, Ordering::SeqCst);
        }
        self.note = None;
        self.render();
    }

    fn end(&mut self, d: Dictation, error: Option<Error>) {
        if let Some(e) = error {
            self.say(match e {
                Error::Mic => "The microphone is not available. Check Windows Settings, Privacy, Microphone.",
                Error::Storage => "Not enough free space. Voice Typing needs about 200 MB.",
                Error::Engine => "Speech recognition could not start. Try again.",
            });
        } else if !d.lost.is_empty() {
            if input::copy(self.bubble, &d.lost) {
                self.say("The window changed, so the words were copied. Press Ctrl+V to paste them.");
            } else {
                self.say("The window changed, so some words were not written.");
            }
        }
    }

    /// Types the final words that are waiting, oldest dictation first.
    fn flush(&mut self) {
        let front = unsafe { GetForegroundWindow() };
        let bubble = self.bubble;
        for d in self.finishing.iter_mut().chain(self.recording.as_mut()) {
            if d.waiting.is_empty() {
                continue;
            }
            let text = std::mem::take(&mut d.waiting);
            let space = self.typed_into == d.target && input::needs_space(&text);
            let text = if space { format!(" {text}") } else { text };
            // once some were lost, the rest stays together with them
            let can = d.lost.is_empty() && front == d.target && front != bubble && !front.is_null();
            if can && self.settings.learn {
                let _ = self.reader.send(reader::Message::Writing(text.trim().to_string()));
            }
            if can && input::type_text(&text) {
                self.typed_into = d.target;
                let _ = self.reader.send(reader::Message::Changed);
            } else {
                d.lost.push_str(if d.lost.is_empty() { text.trim_start() } else { &text });
            }
        }
    }

    // ---- the press on the bubble ----

    fn press(&mut self, x: i32) {
        let mut at = POINT { x: 0, y: 0 };
        unsafe {
            GetCursorPos(&mut at);
            SetCapture(self.bubble);
        }
        let on_mic = x >= self.dp(54.0);
        let stop_on_up = on_mic && self.recording.is_some();
        self.press = Some(Press { at, from: self.shown_at, since: Instant::now(), on_mic, stop_on_up, dragging: false });
        // recording starts with the press, so holding loses no words
        if on_mic && !stop_on_up {
            self.begin(false);
        }
    }

    fn drag(&mut self) {
        let mut now = POINT { x: 0, y: 0 };
        unsafe { GetCursorPos(&mut now) };
        let slop = self.dp(6.0);
        let Some(p) = &mut self.press else { return };
        let (dx, dy) = (now.x - p.at.x, now.y - p.at.y);
        let holding = p.on_mic && !p.stop_on_up && p.since.elapsed() >= HOLD;
        let mut abort = false;
        if !p.dragging && !holding && dx * dx + dy * dy > slop * slop {
            p.dragging = true;
            abort = p.on_mic && !p.stop_on_up;
        }
        if p.dragging {
            self.shown_at = POINT { x: p.from.x + dx, y: p.from.y + dy };
            if abort {
                self.abort();
            }
            self.draw();
        }
    }

    fn lift(&mut self) {
        let Some(p) = self.press.take() else { return };
        unsafe { ReleaseCapture() };
        if p.dragging {
            self.remember_place();
            self.place();
            self.draw();
        } else if !p.on_mic {
            self.switch_lang();
        } else if p.stop_on_up {
            self.stop();
        } else if p.since.elapsed() >= HOLD {
            self.stop();
        } else if let Some(d) = &mut self.recording {
            d.free = true;
            self.render();
        }
    }

    fn switch_lang(&mut self) {
        self.set_lang(self.settings.lang.next());
    }

    fn set_lang(&mut self, lang: Lang) {
        let free = self.recording.as_ref().is_some_and(|d| d.free);
        self.stop();
        self.settings.lang = lang;
        self.settings.save();
        if free {
            self.begin(true);
        } else {
            self.engine.warm(lang);
            self.render();
        }
    }

    /// Starts hands-free, or stops whatever is recording.
    fn toggle(&mut self) {
        if self.recording.is_some() {
            self.stop();
        } else {
            self.begin(true);
        }
    }

    fn toggle_bubble(&mut self) {
        self.settings.bubble = !self.settings.bubble;
        self.settings.save();
        self.draw();
    }

    // ---- the talk key ----

    fn key_down(&mut self) {
        if self.key.is_some() {
            return; // the key repeating
        }
        let stop_on_up = self.recording.is_some();
        self.key = Some((Instant::now(), stop_on_up));
        if !stop_on_up {
            self.begin(false);
        }
    }

    fn key_up(&mut self) {
        let Some((since, stop_on_up)) = self.key.take() else { return };
        if stop_on_up || since.elapsed() >= HOLD {
            self.stop();
        } else if let Some(d) = &mut self.recording {
            d.free = true;
        }
        self.settle();
    }

    /// Another key while the talk key is down: it is a shortcut like Ctrl+C, not talk.
    fn shortcut(&mut self) {
        if let Some((_, stop_on_up)) = self.key.take() {
            if !stop_on_up {
                self.abort();
            }
        }
    }
}

impl draw::Canvas {
    /// The stop sign: a white square.
    fn panel_square(&self, cx: f32, cy: f32, r: f32) {
        let mut y = cy - r;
        while y <= cy + r {
            self.line(cx - r, y, cx + r, y, draw::WHITE, 1.5);
            y += 0.75;
        }
    }
}

/// Adds words to those waiting to be typed.
fn queue(waiting: &mut String, words: &str) {
    if !words.is_empty() {
        if !waiting.is_empty() {
            waiting.push(' ');
        }
        waiting.push_str(words);
    }
}

/// The end of a long sentence: about three lines.
fn tail(s: &str) -> String {
    let n = s.chars().count();
    if n <= 110 {
        return s.to_string();
    }
    let rest: String = s.chars().skip(n - 105).collect();
    format!("…{}", rest.split_once(' ').map_or(rest.as_str(), |(_, b)| b))
}

// ---- the keyboard and mouse everywhere ----

/// Shared with the hooks, which run on the main thread between messages.
static TALK_VK: AtomicIsize = AtomicIsize::new(0);
static TALK_DOWN: AtomicIsize = AtomicIsize::new(0);
static LISTENING: AtomicIsize = AtomicIsize::new(0);
static IN_MENU: AtomicIsize = AtomicIsize::new(0);

unsafe extern "system" fn keyboard_hook(code: i32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    unsafe {
        if code >= 0 {
            let k = &*(lparam as *const KBDLLHOOKSTRUCT);
            if k.flags & LLKHF_INJECTED == 0 {
                let down = wparam as u32 == WM_KEYDOWN || wparam as u32 == WM_SYSKEYDOWN;
                let talk = TALK_VK.load(Ordering::SeqCst) as u32;
                let chord_key = [VK_LCONTROL, VK_RCONTROL, VK_CONTROL, VK_LWIN, VK_RWIN].iter().any(|&v| u32::from(v) == k.vkCode);
                if talk == CHORD && chord_key {
                    chord(k.vkCode as u16, down);
                } else if k.vkCode == talk {
                    let was = TALK_DOWN.swap(isize::from(down), Ordering::SeqCst) != 0;
                    let modified = [VK_LCONTROL, VK_SHIFT, VK_MENU, VK_LWIN, VK_RWIN].iter().any(|&v| GetAsyncKeyState(i32::from(v)) < 0);
                    // with another modifier already down it is a shortcut
                    if down && !was && !modified {
                        post(WM_KEY, 1, 0);
                    } else if !down {
                        post(WM_KEY, 0, 0);
                    }
                    // Right Ctrl goes on to the app; F9 would do something there
                    if talk != u32::from(VK_RCONTROL) {
                        return 1;
                    }
                } else if down && k.vkCode == u32::from(VK_ESCAPE) && LISTENING.load(Ordering::SeqCst) != 0 {
                    post(WM_KEY, 3, 0);
                    return 1;
                } else if down {
                    if TALK_DOWN.load(Ordering::SeqCst) != 0 {
                        post(WM_KEY, 2, 0);
                    }
                    post(WM_OTHER_INPUT, 0, 0);
                }
            }
        }
        CallNextHookEx(null_mut(), code, wparam, lparam)
    }
}

/// A Ctrl or Win key went down or up while Ctrl+Win is the talk key. Talking starts when both are down and the key
/// counts as let go when neither is, so that nothing is typed while one of them would still make it a shortcut.
unsafe fn chord(key: u16, down: bool) {
    unsafe {
        // the hook runs before Windows notes this key, so it is left out of the question
        let held = |keys: [u16; 2]| keys.iter().any(|&v| v != key && GetAsyncKeyState(i32::from(v)) < 0);
        let (ctrl, win) = (held([VK_LCONTROL, VK_RCONTROL]), held([VK_LWIN, VK_RWIN]));
        let is_win = key == VK_LWIN || key == VK_RWIN;
        if down {
            let other = if is_win { ctrl } else { win };
            let modified = [VK_SHIFT, VK_MENU].iter().any(|&v| GetAsyncKeyState(i32::from(v)) < 0);
            if other && !modified && TALK_DOWN.swap(1, Ordering::SeqCst) == 0 {
                mask_start_menu();
                post(WM_KEY, 1, 0);
            }
        } else if !ctrl && !win && TALK_DOWN.swap(0, Ordering::SeqCst) != 0 {
            post(WM_KEY, 0, 0);
        }
    }
}

/// A key that means nothing, pressed while Win is held, keeps the Start menu from opening when it is let go.
unsafe fn mask_start_menu() {
    let key = |flags| INPUT { r#type: INPUT_KEYBOARD, Anonymous: INPUT_0 { ki: KEYBDINPUT { wVk: 0xE8, wScan: 0, dwFlags: flags, time: 0, dwExtraInfo: 0 } } };
    let keys = [key(0), key(KEYEVENTF_KEYUP)];
    unsafe { SendInput(2, keys.as_ptr(), size_of::<INPUT>() as i32) };
}

unsafe extern "system" fn mouse_hook(code: i32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    unsafe {
        if code >= 0 && (wparam as u32 == WM_LBUTTONDOWN || wparam as u32 == WM_RBUTTONDOWN) {
            let m = &*(lparam as *const MSLLHOOKSTRUCT);
            let window = WindowFromPoint(m.pt);
            let mut process = 0;
            GetWindowThreadProcessId(window, &mut process);
            if process != std::process::id() {
                post(WM_OTHER_INPUT, 0, 0); // the cursor may be somewhere else now
            }
        }
        CallNextHookEx(null_mut(), code, wparam, lparam)
    }
}

// ---- windows and the tray ----

unsafe extern "system" fn bubble_proc(window: HWND, message: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    unsafe {
        match message {
            WM_MOUSEACTIVATE => return MA_NOACTIVATE as LRESULT, // the focus stays in the app being written in
            WM_LBUTTONDOWN => {
                let x = i32::from((lparam & 0xffff) as i16);
                with(|a| a.press(x));
            }
            WM_MOUSEMOVE => {
                with(|a| a.drag());
            }
            WM_LBUTTONUP => {
                with(|a| a.lift());
            }
            WM_RBUTTONUP => menu(),
            WM_CAPTURECHANGED => {
                // something took the mouse away: end the press
                with(|a| {
                    if a.press.take().is_some() {
                        a.stop();
                    }
                });
            }
            WM_TIMER => {
                with(|a| match wparam {
                    TIMER_FRAME => a.draw(),
                    TIMER_NOTE => {
                        KillTimer(a.bubble, TIMER_NOTE);
                        a.note = None;
                        a.draw();
                    }
                    _ => {}
                });
            }
            _ => return DefWindowProcW(window, message, wparam, lparam),
        }
        0
    }
}

unsafe extern "system" fn caption_proc(window: HWND, message: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    unsafe {
        match message {
            WM_MOUSEACTIVATE => MA_NOACTIVATE as LRESULT,
            WM_LBUTTONUP => {
                with(|a| a.forget());
                0
            }
            _ => DefWindowProcW(window, message, wparam, lparam),
        }
    }
}

unsafe extern "system" fn main_proc(window: HWND, message: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    unsafe {
        static TASKBAR: OnceLock<u32> = OnceLock::new();
        let taskbar = *TASKBAR.get_or_init(|| RegisterWindowMessageW(wide("TaskbarCreated").as_ptr()));
        match message {
            WM_ENGINE => {
                let report = Box::from_raw(lparam as *mut Report);
                with(|a| a.report(wparam as u64, *report));
            }
            WM_KEY => {
                with(|a| match wparam {
                    1 => a.key_down(),
                    0 => a.key_up(),
                    3 => a.cancel(),
                    _ => a.shortcut(),
                });
            }
            WM_LEARNED => {
                let fixes = Box::from_raw(lparam as *mut Vec<Fix>);
                with(|a| a.corrected(*fixes));
            }
            WM_HOTKEY => {
                with(|a| match wparam {
                    1 => a.toggle(),
                    2 => a.switch_lang(),
                    _ => a.toggle_bubble(),
                });
            }
            WM_OTHER_INPUT => {
                with(|a| {
                    a.typed_into = null_mut();
                    let _ = a.reader.send(reader::Message::Changed);
                });
            }
            WM_TRAY => match lparam as u32 {
                WM_LBUTTONUP => {
                    with(|a| a.toggle_bubble());
                }
                WM_RBUTTONUP | WM_CONTEXTMENU => menu(),
                _ => {}
            },
            WM_SHOW => {
                with(|a| {
                    a.settings.bubble = true;
                    a.place();
                    let key = if a.settings.key == TalkKey::Off { "the microphone".to_string() } else { format!("{} or the microphone", a.settings.key.name()) };
                    a.say(&format!("Voice Typing is running. Hold {key}, and talk."));
                });
            }
            WM_UPDATE => {
                let result = Box::from_raw(lparam as *mut Result<Option<update::Release>, String>);
                let asked = wparam != 0;
                with(|a| match *result {
                    Ok(Some(release)) => {
                        a.update = Some(release);
                    }
                    Ok(None) => {
                        if asked {
                            a.say("This is the newest version.");
                        }
                    }
                    Err(e) => {
                        log(&format!("update: {e}"));
                        if asked {
                            a.say("The update did not work. Check the connection and try again.");
                        }
                    }
                });
                apply_update();
            }
            WM_TIMER if wparam == TIMER_UPDATE => {
                SetTimer(window, TIMER_UPDATE, 60 * 60 * 1000, None);
                if with(|a| a.settings.auto_update) == Some(true) {
                    check_update(false);
                }
                apply_update();
            }
            WM_TIMER if wparam == TIMER_TOP && IN_MENU.load(Ordering::SeqCst) == 0 => {
                // other always-on-top windows (the taskbar) push the bubble down
                with(|a| SetWindowPos(a.bubble, HWND_TOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE));
            }
            WM_DISPLAYCHANGE | WM_SETTINGCHANGE => {
                with(|a| {
                    a.place();
                    a.draw();
                });
            }
            WM_CLOSE => {
                DestroyWindow(window);
            }
            WM_DESTROY => PostQuitMessage(0),
            m if m == taskbar => tray(window, NIM_ADD, None), // Explorer restarted
            _ => return DefWindowProcW(window, message, wparam, lparam),
        }
        0
    }
}

fn icon() -> HICON {
    unsafe { LoadImageW(GetModuleHandleW(null()), 1 as *const u16, IMAGE_ICON, GetSystemMetrics(SM_CXSMICON), GetSystemMetrics(SM_CYSMICON), 0) as HICON }
}

/// Adds or changes the tray icon; `balloon`: a notification from it.
fn tray(window: HWND, action: u32, balloon: Option<&str>) {
    fn copy(to: &mut [u16], from: &str) {
        let w = wide(from);
        let n = w.len().min(to.len() - 1);
        to[..n].copy_from_slice(&w[..n]);
        to[n] = 0;
    }
    unsafe {
        let mut data: NOTIFYICONDATAW = std::mem::zeroed();
        data.cbSize = size_of::<NOTIFYICONDATAW>() as u32;
        data.hWnd = window;
        data.uID = 1;
        data.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
        data.uCallbackMessage = WM_TRAY;
        data.hIcon = icon();
        copy(&mut data.szTip, "Voice Typing");
        if let Some(text) = balloon {
            data.uFlags |= NIF_INFO;
            copy(&mut data.szInfo, text);
            copy(&mut data.szInfoTitle, "Voice Typing");
        }
        Shell_NotifyIconW(action, &data);
    }
}

fn menu() {
    let Some((bubble, lang, key, auto_update, learn)) = with(|a| (a.settings.bubble, a.settings.lang, a.settings.key, a.settings.auto_update, a.settings.learn)) else { return };
    let autostart = install::autostarts();
    let window = MAIN.load(Ordering::SeqCst) as HWND;
    let chosen = unsafe {
        let add = |menu: HMENU, id: usize, text: &str, checked: bool| {
            AppendMenuW(menu, MF_STRING | if checked { MF_CHECKED } else { 0 }, id, wide(text).as_ptr());
        };
        let line = |menu: HMENU| AppendMenuW(menu, MF_SEPARATOR, 0, null());
        let (menu, langs, keys) = (CreatePopupMenu(), CreatePopupMenu(), CreatePopupMenu());
        for (i, l) in Lang::ALL.into_iter().enumerate() {
            add(langs, 10 + i, l.name(), l == lang);
        }
        for (i, k) in TalkKey::ALL.into_iter().enumerate() {
            add(keys, 20 + i, k.name(), k == key);
        }
        add(menu, 1, "Show the bubble\tCtrl+Alt+B", bubble);
        AppendMenuW(menu, MF_POPUP, langs as usize, wide("Language\tCtrl+Alt+L").as_ptr());
        AppendMenuW(menu, MF_POPUP, keys as usize, wide("Talk key (hold, or tap for hands-free)").as_ptr());
        AppendMenuW(menu, MF_STRING | MF_GRAYED, 0, wide("Hands-free: Ctrl+Alt+Space     Cancel: Esc").as_ptr());
        line(menu);
        add(menu, 6, "Learn from my corrections", learn);
        add(menu, 7, "My dictionary\u{2026}", false);
        line(menu);
        add(menu, 2, "Start with Windows", autostart);
        add(menu, 3, "Update automatically", auto_update);
        add(menu, 4, &format!("Check for updates (this is {})", update::VERSION_NAME), false);
        line(menu);
        add(menu, 5, "Quit", false);
        let mut at = POINT { x: 0, y: 0 };
        GetCursorPos(&mut at);
        let before = GetForegroundWindow();
        SetForegroundWindow(window); // or the menu would not close on a click elsewhere
        IN_MENU.store(1, Ordering::SeqCst);
        let id = TrackPopupMenu(menu, TPM_RETURNCMD | TPM_NONOTIFY | TPM_RIGHTBUTTON, at.x, at.y, 0, window, null());
        IN_MENU.store(0, Ordering::SeqCst);
        PostMessageW(window, WM_NULL, 0, 0);
        SetForegroundWindow(before);
        DestroyMenu(menu);
        id as usize
    };
    match chosen {
        1..=3 | 6 | 10..=12 | 20..=23 => {
            with(|a| {
                match chosen {
                    1 => a.settings.bubble = !a.settings.bubble,
                    2 => install::autostart(!autostart),
                    3 => a.settings.auto_update = !a.settings.auto_update,
                    6 => {
                        a.settings.learn = !a.settings.learn;
                        let _ = a.reader.send(reader::Message::Finish);
                    }
                    10..=12 => a.set_lang(Lang::ALL[chosen - 10]),
                    _ => {
                        a.settings.key = TalkKey::ALL[chosen - 20];
                        TALK_VK.store(a.settings.key.vk() as isize, Ordering::SeqCst);
                    }
                }
                a.settings.save();
                a.draw();
            });
        }
        4 => check_update(true),
        7 => {
            if let Some(file) = with(|a| {
                a.load_dictionary();
                a.save_dictionary(); // with the explanation at the top, if it is new
                a.dictionary_file.clone()
            }) {
                if let Err(e) = std::process::Command::new("notepad").arg(file).spawn() {
                    log(&format!("notepad: {e}"));
                }
            }
        }
        5 => unsafe {
            DestroyWindow(window);
        },
        _ => {}
    }
}

// ---- updates ----

fn check_update(asked: bool) {
    static BUSY: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if BUSY.swap(true, Ordering::SeqCst) {
        return;
    }
    std::thread::spawn(move || {
        let result = Box::into_raw(Box::new(update::fetch()));
        if !post(WM_UPDATE, usize::from(asked), result as isize) {
            drop(unsafe { Box::from_raw(result) });
        }
        BUSY.store(false, Ordering::SeqCst);
    });
}

/// Installs a downloaded update once nothing is being dictated, and starts it.
fn apply_update() {
    let exe = install::installed_exe();
    let ready = with(|a| (a.current().is_none() && a.press.is_none() && a.key.is_none()).then(|| a.update.take()).flatten()).flatten();
    let Some(release) = ready else { return };
    if let Err(e) = update::replace(&exe, &release.exe) {
        log(&format!("update {}: {e}", release.name));
        return;
    }
    if let Err(e) = std::process::Command::new(&exe).arg("--updated").spawn() {
        log(&format!("start the update: {e}"));
        return;
    }
    unsafe { DestroyWindow(MAIN.load(Ordering::SeqCst) as HWND) };
}

// ---- start ----

fn create_window(class: &str, proc: WNDPROC, ex: u32) -> HWND {
    unsafe {
        let name = wide(class);
        let mut c: WNDCLASSW = std::mem::zeroed();
        c.lpfnWndProc = proc;
        c.hInstance = GetModuleHandleW(null());
        c.lpszClassName = name.as_ptr();
        c.hCursor = LoadCursorW(null_mut(), IDC_HAND);
        RegisterClassW(&c);
        CreateWindowExW(ex, name.as_ptr(), wide("Voice Typing").as_ptr(), WS_POPUP, 0, 0, 0, 0, null_mut(), null_mut(), c.hInstance, null())
    }
}

/// Asks a running copy to quit and waits for it.
fn quit_running() {
    unsafe {
        let window = FindWindowW(wide(CLASS).as_ptr(), null());
        if !window.is_null() {
            PostMessageW(window, WM_CLOSE, 0, 0);
        }
        let mutex = OpenMutexW(SYNCHRONIZATION_SYNCHRONIZE, 0, wide(MUTEX).as_ptr());
        if !mutex.is_null() {
            WaitForSingleObject(mutex, 5000);
            ReleaseMutex(mutex);
            CloseHandle(mutex);
        }
    }
}

fn question(text: &str, flags: u32) -> i32 {
    unsafe { MessageBoxW(null_mut(), wide(text).as_ptr(), wide("Voice Typing").as_ptr(), flags | MB_SETFOREGROUND) }
}

/// `--transcribe en|ur|roman file.wav`: prints what the file says (for testing; the file is 16 kHz mono 16-bit).
fn transcribe(lang: &str, file: &str) {
    let (done, wait) = std::sync::mpsc::channel();
    let text = Arc::new(std::sync::Mutex::new(Vec::<String>::new()));
    let words = text.clone();
    let engine = Engine::new(install::home().join(format!("models-{MODELS_VERSION}")), Arc::new(move |_, r| match r {
        Report::Text { committed, .. } if !committed.is_empty() => words.lock().unwrap().push(committed),
        Report::Done(e) => done.send(e).unwrap(),
        _ => {}
    }));
    // SAFETY: before any other thread reads the environment
    unsafe { std::env::set_var("VOICETYPING_WAV", file) };
    let control = engine.start(1, Lang::of(lang));
    let seconds = wav(Path::new(file)).map_or(0.0, |s| s.len() as f32 / 16000.0);
    std::thread::sleep(Duration::from_secs_f32(seconds + 0.5));
    control.recording.store(false, Ordering::SeqCst);
    let error = wait.recv().unwrap();
    println!("{}", text.lock().unwrap().join(" "));
    if let Some(e) = error {
        println!("error: {e:?}");
    }
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let arg = args.first().map_or("", String::as_str);
    if arg == "--transcribe" && args.len() == 3 {
        return transcribe(&args[1], &args[2]);
    }
    let home = install::home();
    let _ = std::fs::create_dir_all(&home);
    let _ = LOG.set(home.join("log.txt"));
    std::panic::set_hook(Box::new(|p| log(&format!("crash: {p}"))));
    unsafe { CoInitializeEx(null(), COINIT_APARTMENTTHREADED as u32) };

    if arg == "--uninstall" {
        if args.get(1).map(String::as_str) == Some("--quiet") || question("Remove Voice Typing from this computer?", MB_YESNO | MB_ICONQUESTION) == IDYES {
            quit_running();
            install::uninstall();
        }
        return;
    }
    let exe = std::env::current_exe().unwrap_or_default();
    let installed = install::installed_exe();
    let same = |a: &Path, b: &Path| a.canonicalize().ok().zip(b.canonicalize().ok()).is_some_and(|(a, b)| a == b);
    let fresh = !same(&exe, &installed);
    if fresh && arg != "--portable" {
        // the downloaded file: install (again) and go on as the installed app
        quit_running();
        match install::install(&exe) {
            Ok(()) => {
                if std::process::Command::new(&installed).arg("--welcome").spawn().is_ok() {
                    return;
                }
            }
            Err(e) => log(&format!("install: {e}")),
        }
        question("Voice Typing could not be installed, so it runs from this file for now.", MB_OK | MB_ICONWARNING);
    }
    if arg == "--updated" {
        quit_running();
        install::register_version();
    }
    unsafe {
        // one at a time
        let mutex = CreateMutexW(null(), 0, wide(MUTEX).as_ptr());
        let waited = WaitForSingleObject(mutex, if arg == "--welcome" || arg == "--updated" { 5000 } else { 0 });
        if waited == WAIT_TIMEOUT {
            let window = FindWindowW(wide(CLASS).as_ptr(), null());
            if arg != "--background" && !window.is_null() {
                PostMessageW(window, WM_SHOW, 0, 0);
            }
            return;
        }
    }
    let _ = std::fs::remove_file(exe.with_extension("old"));
    run(arg);
}

fn run(arg: &str) {
    draw::start();
    let home = install::home();
    let main = create_window(CLASS, Some(main_proc), WS_EX_TOOLWINDOW);
    MAIN.store(main as isize, Ordering::SeqCst);
    let layered = WS_EX_LAYERED | WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE;
    let bubble = create_window("VoiceTypingBubble", Some(bubble_proc), layered);
    let caption = create_window("VoiceTypingCaption", Some(caption_proc), layered | WS_EX_TRANSPARENT);

    // models of an earlier version go
    let models = format!("models-{MODELS_VERSION}");
    for e in std::fs::read_dir(&home).into_iter().flatten().flatten() {
        let name = e.file_name().to_string_lossy().into_owned();
        if name.starts_with("models-") && name != models {
            let _ = std::fs::remove_dir_all(e.path());
        }
    }
    let engine = Engine::new(home.join(models), Arc::new(|id, report| {
        let report = Box::into_raw(Box::new(report));
        if !post(WM_ENGINE, id as usize, report as isize) {
            drop(unsafe { Box::from_raw(report) });
        }
    }));
    let settings = Settings::load(home.join("settings.json"));
    TALK_VK.store(settings.key.vk() as isize, Ordering::SeqCst);
    let scale = unsafe { GetDpiForSystem() } as f32 / 96.0;
    engine.warm(settings.lang);
    // the Roman Urdu words are everyday words too
    let common = Dictionary::new(include_str!("../../roman/common.txt").lines().filter(|l| !l.starts_with('#')).filter_map(|l| l.split_once(' ').map(|w| w.1)));
    let reader = reader::start(common.clone(), |fixes| {
        let fixes = Box::into_raw(Box::new(fixes));
        if !post(WM_LEARNED, 0, fixes as isize) {
            drop(unsafe { Box::from_raw(fixes) });
        }
    });
    let mut app = App {
        bubble,
        caption,
        settings,
        engine,
        scale,
        shown_at: POINT { x: 0, y: 0 },
        caption_shown: false,
        recording: None,
        finishing: Vec::new(),
        next_id: 0,
        press: None,
        key: None,
        level: 0.0,
        shown_level: 0.0,
        note: None,
        typed_into: null_mut(),
        update: None,
        dictionary: common,
        dictionary_file: home.join("dictionary.txt"),
        reader,
        learned: None,
    };
    app.place();
    APP.with(|a| *a.borrow_mut() = Some(app));
    with(|a| a.draw());

    tray(main, NIM_ADD, None);
    if arg == "--welcome" {
        let key = match with(|a| a.settings.key) {
            Some(TalkKey::Off) | None => "the microphone".to_string(),
            Some(k) => format!("{} or the microphone", k.name()),
        };
        tray(main, NIM_MODIFY, Some(&format!("Ready. Click where you want to write, then hold {key} and talk.")));
    }
    unsafe {
        let module = GetModuleHandleW(null());
        SetWindowsHookExW(WH_KEYBOARD_LL, Some(keyboard_hook), module, 0);
        SetWindowsHookExW(WH_MOUSE_LL, Some(mouse_hook), module, 0);
        for (id, key) in SHORTCUTS {
            if RegisterHotKey(main, id, MOD_CONTROL | MOD_ALT | MOD_NOREPEAT, u32::from(key)) == 0 {
                log(&format!("shortcut {id} is taken by another app"));
            }
        }
        SetTimer(main, TIMER_UPDATE, 30_000, None);
        SetTimer(main, TIMER_TOP, 2_000, None);
        let mut m: MSG = std::mem::zeroed();
        while GetMessageW(&mut m, null_mut(), 0, 0) > 0 {
            TranslateMessage(&m);
            DispatchMessageW(&m);
        }
        tray(main, NIM_DELETE, None);
    }
}
