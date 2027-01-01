//! Writing into whatever has the focus: the words are typed as Unicode key strokes, so they work in any app.

use windows_sys::Win32::Foundation::{GlobalFree, HWND};
use windows_sys::Win32::System::DataExchange::{CloseClipboard, EmptyClipboard, OpenClipboard, SetClipboardData};
use windows_sys::Win32::System::Memory::{GMEM_MOVEABLE, GlobalAlloc, GlobalLock, GlobalUnlock};
use windows_sys::Win32::System::Ole::CF_UNICODETEXT;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::*;

/// False if Windows did not take the keys (an app running as administrator refuses them).
pub fn type_text(text: &str) -> bool {
    let key = |unit: u16, flags: u32| INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 { ki: KEYBDINPUT { wVk: 0, wScan: unit, dwFlags: KEYEVENTF_UNICODE | flags, time: 0, dwExtraInfo: 0 } },
    };
    let keys: Vec<INPUT> = text.encode_utf16().flat_map(|u| [key(u, 0), key(u, KEYEVENTF_KEYUP)]).collect();
    // in short runs: some apps drop part of a very long one
    keys.chunks(64).all(|c| unsafe { SendInput(c.len() as u32, c.as_ptr(), size_of::<INPUT>() as i32) } == c.len() as u32)
}

/// A space before `text` unless punctuation starts it.
pub fn needs_space(text: &str) -> bool {
    !text.starts_with(['.', ',', '?', '!', ';', ':', '،', '۔', '؟'])
}

pub fn copy(window: HWND, text: &str) -> bool {
    let w = crate::wide(text);
    unsafe {
        if OpenClipboard(window) == 0 {
            return false;
        }
        EmptyClipboard();
        let mem = GlobalAlloc(GMEM_MOVEABLE, w.len() * 2);
        let mut ok = false;
        if !mem.is_null() {
            let p = GlobalLock(mem) as *mut u16;
            if !p.is_null() {
                std::ptr::copy_nonoverlapping(w.as_ptr(), p, w.len());
                GlobalUnlock(mem);
                ok = !SetClipboardData(CF_UNICODETEXT.into(), mem).is_null();
            }
            if !ok {
                GlobalFree(mem);
            }
        }
        CloseClipboard();
        ok
    }
}
