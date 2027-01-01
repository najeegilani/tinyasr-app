//! Reads the focused text field back through UI Automation, only after a dictation, to see what the user corrects by
//! hand. Like Learner.java; it has its own thread because such a read can take a while. Password fields are never read.

use crate::dictionary::{Corrections, Dictionary, Fix};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::time::{Duration, Instant};
use windows::Win32::System::Com::{CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx};
use windows::Win32::UI::Accessibility::*;

pub enum Message {
    /// The app is about to type this.
    Writing(String),
    /// A key or a click: the field may have changed.
    Changed,
    /// Stop watching, and say what was corrected.
    Finish,
}

/// How long after the last hand edit it counts as done, and how long a field is watched at all.
const SETTLED: Duration = Duration::from_secs(20);
const GIVE_UP: Duration = Duration::from_secs(600);

pub fn start(common: Dictionary, found: impl Fn(Vec<Fix>) + Send + 'static) -> Sender<Message> {
    let (send, inbox) = mpsc::channel();
    std::thread::spawn(move || {
        if let Err(e) = run(common, &inbox, &found) {
            crate::log(&format!("learning from corrections is not available: {e}"));
        }
    });
    send
}

fn run(common: Dictionary, inbox: &Receiver<Message>, found: &impl Fn(Vec<Fix>)) -> windows::core::Result<()> {
    let automation: IUIAutomation = unsafe {
        CoInitializeEx(None, COINIT_MULTITHREADED).ok()?;
        CoCreateInstance(&CUIAutomation, None, CLSCTX_INPROC_SERVER)?
    };
    let mut watch = Watch { automation, corrections: Corrections::new(common), element: None, text: String::new(), changed: Instant::now(), found };
    loop {
        let message = if watch.corrections.watching() {
            inbox.recv_timeout(Duration::from_millis(400))
        } else {
            inbox.recv().map_err(|_| RecvTimeoutError::Disconnected)
        };
        match message {
            Ok(Message::Writing(text)) => watch.writing(&text),
            Ok(Message::Changed) => {
                // people type fast: look once things settle for a moment
                let mut next = None;
                while let Ok(more) = inbox.recv_timeout(Duration::from_millis(60)) {
                    if !matches!(more, Message::Changed) {
                        next = Some(more);
                        break;
                    }
                }
                watch.look();
                match next {
                    Some(Message::Writing(text)) => watch.writing(&text),
                    Some(_) => watch.finish(),
                    None => {}
                }
            }
            Ok(Message::Finish) => watch.finish(),
            Err(RecvTimeoutError::Timeout) => {
                watch.look();
                let quiet = watch.changed.elapsed();
                if watch.corrections.edited() && quiet > SETTLED || quiet > GIVE_UP {
                    watch.finish();
                }
            }
            Err(RecvTimeoutError::Disconnected) => return Ok(()),
        }
    }
}

struct Watch<'a, F: Fn(Vec<Fix>)> {
    automation: IUIAutomation,
    corrections: Corrections,
    /// The field the words were typed into.
    element: Option<IUIAutomationElement>,
    text: String,
    changed: Instant,
    found: &'a F,
}

impl<F: Fn(Vec<Fix>)> Watch<'_, F> {
    fn report(&self, fixes: Vec<Fix>) {
        if !fixes.is_empty() {
            (self.found)(fixes);
        }
    }

    fn finish(&mut self) {
        let fixes = self.corrections.finish();
        self.element = None;
        self.report(fixes);
    }

    fn look(&mut self) {
        if !self.corrections.watching() {
            return;
        }
        let Ok(focused) = (unsafe { self.automation.GetFocusedElement() }) else { return };
        // another field has the focus: what it says is not the text that was dictated
        let same = self.element.as_ref().is_some_and(|e| unsafe { self.automation.CompareElements(e, &focused) }.is_ok_and(|b| b.as_bool()));
        if !same {
            self.finish();
            return;
        }
        if let Some(text) = read(&focused) {
            if text != self.text {
                self.text.clone_from(&text);
                self.changed = Instant::now();
            }
            let fixes = self.corrections.field(&text);
            self.report(fixes);
        }
    }

    fn writing(&mut self, text: &str) {
        self.look();
        let Ok(focused) = (unsafe { self.automation.GetFocusedElement() }) else { return self.finish() };
        if unsafe { focused.CurrentIsPassword() }.is_ok_and(|p| p.as_bool()) {
            return self.finish();
        }
        self.element = Some(focused);
        self.changed = Instant::now();
        let fixes = self.corrections.writing(text);
        self.report(fixes);
    }
}

/// The text of the field, if it is one that can be read.
fn read(element: &IUIAutomationElement) -> Option<String> {
    unsafe {
        if element.CurrentIsPassword().ok()?.as_bool() {
            return None;
        }
        if let Ok(p) = element.GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId) {
            if let Ok(text) = p.DocumentRange().and_then(|r| r.GetText(20_001)) {
                return Some(text.to_string());
            }
        }
        let p = element.GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId).ok()?;
        Some(p.CurrentValue().ok()?.to_string())
    }
}
