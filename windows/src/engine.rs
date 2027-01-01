//! Microphone to text, like Engine.java: one thread records, so no audio is lost while a model loads or a pass runs;
//! one thread recognizes. A new dictation may start while the last words of the one before are still being recognized.

use crate::{audio, roman::Roman, settings::Lang};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tinyasr::{Event, Models, Options, Session, Word};

const SILENCE_MS: u64 = 12_000;
const UNLOAD: Duration = Duration::from_secs(120);

pub enum Report {
    Level(f32),
    /// committed: final words ("" if none); partial: the open words after them (None: unchanged).
    Text { committed: String, partial: Option<String> },
    /// Nothing new was said for a while: stop recording.
    Silence,
    /// The session is over; Some: something went wrong.
    Done(Option<Error>),
}

#[derive(Clone, Copy, Debug)]
pub enum Error {
    Mic,
    Storage,
    Engine,
}

/// Called from the engine's threads with the dictation's number.
pub type Sink = Arc<dyn Fn(u64, Report) + Send + Sync>;

pub struct Control {
    pub recording: AtomicBool,
    pub cancelled: AtomicBool,
    pub mic_failed: AtomicBool,
}

enum Command {
    Warm(Lang),
    Dictate { id: u64, lang: Lang, audio: Receiver<Vec<f32>>, control: Arc<Control> },
}

pub struct Engine {
    commands: Sender<Command>,
    sink: Sink,
}

impl Engine {
    pub fn new(dir: PathBuf, sink: Sink) -> Engine {
        let (commands, inbox) = mpsc::channel();
        let report = sink.clone();
        std::thread::spawn(move || Worker { dir, sink: report, loaded: None, roman: None }.run(inbox));
        Engine { commands, sink }
    }

    /// Loads the model now, so that the first words show sooner.
    pub fn warm(&self, lang: Lang) {
        let _ = self.commands.send(Command::Warm(lang));
    }

    /// Starts recording.
    pub fn start(&self, id: u64, lang: Lang) -> Arc<Control> {
        let control = Arc::new(Control { recording: AtomicBool::new(true), cancelled: AtomicBool::new(false), mic_failed: AtomicBool::new(false) });
        let (out, audio) = mpsc::channel();
        let (c, sink) = (control.clone(), self.sink.clone());
        std::thread::spawn(move || {
            let level = |pcm: &[f32]| {
                let sum: f64 = pcm.iter().map(|&x| f64::from(x) * f64::from(x)).sum();
                // -55 dB .. -15 dB to 0 .. 1
                let l = ((10.0 * (sum / pcm.len().max(1) as f64 + 1e-9).log10() + 55.0) / 40.0).clamp(0.0, 1.0);
                sink(id, Report::Level(l as f32));
            };
            let ok = audio::record(&c.recording, |pcm| {
                level(&pcm);
                let _ = out.send(pcm);
            });
            if !ok {
                c.mic_failed.store(true, Ordering::SeqCst);
            }
        });
        let _ = self.commands.send(Command::Dictate { id, lang, audio, control: control.clone() });
        control
    }
}

struct Worker {
    dir: PathBuf,
    sink: Sink,
    loaded: Option<(&'static str, Models)>,
    roman: Option<Roman>,
}

impl Worker {
    fn run(mut self, inbox: Receiver<Command>) {
        loop {
            match inbox.recv_timeout(UNLOAD) {
                Ok(Command::Warm(lang)) => {
                    let _ = self.load(lang); // a dictation tries again and reports it
                }
                Ok(Command::Dictate { id, lang, audio, control }) => {
                    if control.cancelled.load(Ordering::SeqCst) {
                        continue;
                    }
                    let mut error = self.dictate(id, lang, &audio, &control).err();
                    control.recording.store(false, Ordering::SeqCst);
                    if error.is_none() && control.mic_failed.load(Ordering::SeqCst) {
                        error = Some(Error::Mic);
                    }
                    (self.sink)(id, Report::Done(error));
                }
                Err(RecvTimeoutError::Timeout) => self.loaded = None,
                Err(RecvTimeoutError::Disconnected) => return,
            }
        }
    }

    fn load(&mut self, lang: Lang) -> Result<(), Error> {
        if lang == Lang::Roman && self.roman.is_none() {
            self.roman = Some(Roman::new());
        }
        let file = lang.model();
        if matches!(&self.loaded, Some((f, _)) if *f == file) {
            return Ok(());
        }
        self.loaded = None;
        let asr = unpack(&self.dir, file).map_err(|_| Error::Storage)?;
        let vad = unpack(&self.dir, VAD).map_err(|_| Error::Storage)?;
        let mut models = Models::load_file(&asr, &vad).map_err(|e| {
            crate::log(&format!("load {file}: {e}"));
            let _ = std::fs::remove_file(&asr); // unpack it afresh next time
            Error::Engine
        })?;
        let cores = std::thread::available_parallelism().map_or(2, |n| n.get());
        models.set_threads((cores / 2).clamp(1, 4));
        self.loaded = Some((file, models));
        Ok(())
    }

    fn dictate(&mut self, id: u64, lang: Lang, audio: &Receiver<Vec<f32>>, control: &Control) -> Result<(), Error> {
        self.load(lang)?;
        let models = &self.loaded.as_ref().unwrap().1;
        let started = Instant::now();
        let options = Options { clock: Some(Box::new(move || started.elapsed().as_secs_f64())), ..Options::default() };
        let mut session = Session::new(models, lang.code(), options).map_err(|e| {
            crate::log(&format!("session: {e}"));
            Error::Engine
        })?;
        let roman = (lang == Lang::Roman).then(|| self.roman.as_ref().unwrap());
        let report = |events: Vec<Event>, last: &mut String| -> bool {
            let (mut committed, partial) = words(events);
            let changed = !committed.is_empty() || partial.as_ref().is_some_and(|p| p != last);
            if let Some(p) = &partial {
                last.clone_from(p);
            }
            if !changed {
                return false;
            }
            let mut partial = partial;
            if let Some(r) = roman {
                committed = r.of(&committed);
                partial = partial.map(|p| r.of(&p));
            }
            (self.sink)(id, Report::Text { committed, partial });
            true
        };
        // ms of audio; the place in the audio of the last new text
        let (mut heard, mut quiet_since, mut last) = (0u64, 0u64, String::new());
        while let Ok(mut pcm) = audio.recv() {
            while let Ok(more) = audio.try_recv() {
                pcm.extend(more);
            }
            if control.cancelled.load(Ordering::SeqCst) {
                return Ok(());
            }
            heard += pcm.len() as u64 * 1000 / u64::from(tinyasr::SAMPLE_RATE);
            if report(session.push(&pcm), &mut last) {
                quiet_since = heard;
            } else if control.recording.load(Ordering::SeqCst) && heard - quiet_since > SILENCE_MS {
                (self.sink)(id, Report::Silence);
                quiet_since = heard;
            }
        }
        if !control.cancelled.load(Ordering::SeqCst) {
            report(session.finish(), &mut last);
        }
        Ok(())
    }
}

/// The final words and the open ones in a batch of events, like Transcript.java.
fn words(events: Vec<Event>) -> (String, Option<String>) {
    fn append(b: &mut String, words: &[Word]) {
        for w in words {
            if !b.is_empty() && !w.join {
                b.push(' ');
            }
            b.push_str(&w.text);
        }
    }
    let mut done = String::new();
    let mut open = None;
    for e in events {
        match e {
            Event::Commit(w) => {
                append(&mut done, &w);
                open = Some(String::new());
            }
            Event::Partial { open: a, tail } => {
                let mut b = String::new();
                append(&mut b, &a);
                append(&mut b, &tail);
                open = Some(b);
            }
            _ => {}
        }
    }
    (done, open)
}

const VAD: &str = "silero_vad.onnx";
const MODELS: [(&str, &[u8]); 3] = [
    ("en-ru-uk.tzf", include_bytes!(concat!(env!("MODELS_DIR"), "/en-ru-uk.tzf.gz"))),
    ("hi-mr-ur.tzf", include_bytes!(concat!(env!("MODELS_DIR"), "/hi-mr-ur.tzf.gz"))),
    (VAD, include_bytes!(concat!(env!("MODELS_DIR"), "/silero_vad.onnx.gz"))),
];

/// Writes a model out of the exe once; a finished copy has its final name.
fn unpack(dir: &Path, name: &str) -> std::io::Result<PathBuf> {
    let file = dir.join(name);
    if file.exists() {
        return Ok(file);
    }
    std::fs::create_dir_all(dir)?;
    let packed = MODELS.iter().find(|m| m.0 == name).expect("a model in the exe").1;
    let part = dir.join(format!("{name}.{}.part", std::process::id()));
    let mut out = std::fs::File::create(&part)?;
    let mut input = flate2::read::GzDecoder::new(packed);
    let mut buf = vec![0; 1 << 16];
    loop {
        let n = input.read(&mut buf)?;
        if n == 0 {
            break;
        }
        out.write_all(&buf[..n])?;
    }
    out.sync_all()?;
    drop(out);
    std::fs::rename(&part, &file)?;
    Ok(file)
}
