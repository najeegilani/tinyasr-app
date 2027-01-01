//! Install without an installer or administrator rights: the exe copies itself to %LOCALAPPDATA%\VoiceTyping, adds a
//! Start menu entry, starts with Windows and lists itself under Settings > Apps, from where it can be removed.

use crate::{update, wide};
use std::path::{Path, PathBuf};
use std::ptr::{null, null_mut};
use windows_sys::Win32::Foundation::ERROR_SUCCESS;
use windows_sys::Win32::System::Com::{CLSCTX_INPROC_SERVER, CoCreateInstance};
use windows_sys::Win32::System::Registry::*;
use windows_sys::core::GUID;

const RUN: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
const UNINSTALL: &str = r"Software\Microsoft\Windows\CurrentVersion\Uninstall\VoiceTyping";

pub fn home() -> PathBuf {
    let base = std::env::var_os("LOCALAPPDATA").map(PathBuf::from).unwrap_or_else(std::env::temp_dir);
    base.join("VoiceTyping")
}

pub fn installed_exe() -> PathBuf {
    home().join("VoiceTyping.exe")
}

fn shortcut_file() -> Option<PathBuf> {
    std::env::var_os("APPDATA").map(|d| PathBuf::from(d).join(r"Microsoft\Windows\Start Menu\Programs\Voice Typing.lnk"))
}

/// Copies `from` into place and registers it.
pub fn install(from: &Path) -> std::io::Result<()> {
    let exe = installed_exe();
    std::fs::create_dir_all(home())?;
    if exe.exists() {
        update::replace(&exe, &std::fs::read(from)?)?;
    } else {
        std::fs::copy(from, &exe)?;
    }
    if let Some(link) = shortcut_file() {
        if !shortcut(&link, &exe) {
            crate::log("no Start menu entry");
        }
    }
    autostart(true);
    let quoted = format!("\"{}\"", exe.display());
    set(UNINSTALL, "DisplayName", "Voice Typing");
    set(UNINSTALL, "DisplayIcon", &exe.display().to_string());
    set(UNINSTALL, "InstallLocation", &home().display().to_string());
    set(UNINSTALL, "UninstallString", &format!("{quoted} --uninstall"));
    set(UNINSTALL, "Publisher", "najeegilani");
    register_version();
    Ok(())
}

pub fn register_version() {
    set(UNINSTALL, "DisplayVersion", update::VERSION_NAME);
}

pub fn autostart(on: bool) {
    if on {
        set(RUN, "VoiceTyping", &format!("\"{}\" --background", installed_exe().display()));
    } else {
        unsafe { RegDeleteKeyValueW(HKEY_CURRENT_USER, wide(RUN).as_ptr(), wide("VoiceTyping").as_ptr()) };
    }
}

pub fn autostarts() -> bool {
    let (k, v) = (wide(RUN), wide("VoiceTyping"));
    unsafe { RegGetValueW(HKEY_CURRENT_USER, k.as_ptr(), v.as_ptr(), RRF_RT_REG_SZ, null_mut(), null_mut(), null_mut()) == ERROR_SUCCESS }
}

fn set(key: &str, name: &str, value: &str) {
    let (k, n, v) = (wide(key), wide(name), wide(value));
    let r = unsafe { RegSetKeyValueW(HKEY_CURRENT_USER, k.as_ptr(), n.as_ptr(), REG_SZ, v.as_ptr().cast(), (v.len() * 2) as u32) };
    if r != ERROR_SUCCESS {
        crate::log(&format!("registry {key} {name}: {r}"));
    }
}

/// Removes everything but the running exe, which a command line deletes a moment after it has quit.
pub fn uninstall() {
    autostart(false);
    unsafe { RegDeleteKeyW(HKEY_CURRENT_USER, wide(UNINSTALL).as_ptr()) };
    if let Some(link) = shortcut_file() {
        let _ = std::fs::remove_file(link);
    }
    let home = home();
    if let Ok(entries) = std::fs::read_dir(&home) {
        for e in entries.flatten() {
            let path = e.path();
            if path.is_dir() {
                let _ = std::fs::remove_dir_all(path);
            } else {
                let _ = std::fs::remove_file(path); // the running exe stays
            }
        }
    }
    use std::os::windows::process::CommandExt;
    let line = format!("/c ping -n 3 127.0.0.1 >nul & del /q \"{}\" & rmdir \"{}\"", installed_exe().display(), home.display());
    let _ = std::process::Command::new("cmd").raw_arg(line).creation_flags(0x0800_0000 /* no window */).current_dir(std::env::temp_dir()).spawn();
}

/// Writes a .lnk file through the shell's ShellLink object.
fn shortcut(link: &Path, target: &Path) -> bool {
    const CLSID_SHELL_LINK: GUID = GUID::from_u128(0x00021401_0000_0000_c000_000000000046);
    const IID_SHELL_LINK: GUID = GUID::from_u128(0x000214f9_0000_0000_c000_000000000046);
    const IID_PERSIST_FILE: GUID = GUID::from_u128(0x0000010b_0000_0000_c000_000000000046);
    type Object = *mut *const usize;
    // the method at `index` of a COM object's table
    unsafe fn method<F: Copy>(object: Object, index: usize) -> F {
        unsafe { std::mem::transmute_copy(&*(*object).add(index)) }
    }
    unsafe {
        let mut link_object: Object = null_mut();
        if CoCreateInstance(&CLSID_SHELL_LINK, null_mut(), CLSCTX_INPROC_SERVER, &IID_SHELL_LINK, (&raw mut link_object).cast()) < 0 {
            return false;
        }
        type SetText = unsafe extern "system" fn(Object, *const u16) -> i32;
        type Query = unsafe extern "system" fn(Object, *const GUID, *mut Object) -> i32;
        type Save = unsafe extern "system" fn(Object, *const u16, i32) -> i32;
        type Release = unsafe extern "system" fn(Object) -> u32;
        let path = wide(&target.display().to_string());
        let mut ok = method::<SetText>(link_object, 20)(link_object, path.as_ptr()) >= 0; // SetPath
        let mut file: Object = null_mut();
        ok &= method::<Query>(link_object, 0)(link_object, &IID_PERSIST_FILE, &mut file) >= 0;
        if ok {
            let to = wide(&link.display().to_string());
            ok = method::<Save>(file, 6)(file, to.as_ptr(), 1) >= 0;
            method::<Release>(file, 2)(file);
        }
        method::<Release>(link_object, 2)(link_object);
        let _ = null::<u8>();
        ok
    }
}
