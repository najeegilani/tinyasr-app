//! Keeps the app up to date from the "download" branch on GitHub, like Updater.java. windows/update.json says which
//! version is there and is signed with the release key, so a new exe is taken only if it comes from whoever holds it.
//! These downloads are all the app uses the internet for; nothing is sent.

use crate::wide;
use ed25519_dalek::{Signature, VerifyingKey};
use sha2::{Digest, Sha256};
use std::ptr::{null, null_mut};
use windows_sys::Win32::Networking::WinHttp::*;

/// The version of this build; raise it for every release.
pub const VERSION: u64 = 1;
pub const VERSION_NAME: &str = "1.0";
const HOST: &str = "raw.githubusercontent.com";
const BASE: &str = "/najeegilani/tinyasr-app/download/windows/";
/// The public half of the release key.
const KEY: [u8; 32] = *include_bytes!("../res/update-key.pub");

pub struct Release {
    pub name: String,
    pub exe: Vec<u8>,
}

/// The newer version, downloaded and checked; None if this is the newest.
pub fn fetch() -> Result<Option<Release>, String> {
    let manifest = get("update.json", 1 << 16)?;
    let signature = get("update.json.sig", 64)?;
    let Some((name, size, sha)) = read_manifest(&manifest, &signature, &KEY)? else { return Ok(None) };
    let exe = get("VoiceTyping.exe", size)?;
    // GitHub may still serve the version before for a few minutes
    if exe.len() != size || hex(&Sha256::digest(&exe)) != sha {
        return Err("not the file update.json names".into());
    }
    Ok(Some(Release { name, exe }))
}

/// (name, size, sha256) of a newer version.
fn read_manifest(manifest: &[u8], signature: &[u8], key: &[u8; 32]) -> Result<Option<(String, usize, String)>, String> {
    let key = VerifyingKey::from_bytes(key).map_err(|e| e.to_string())?;
    let signature = Signature::from_slice(signature).map_err(|e| e.to_string())?;
    key.verify_strict(manifest, &signature).map_err(|_| "update.json is not signed with the release key")?;
    let v: serde_json::Value = serde_json::from_slice(manifest).map_err(|e| e.to_string())?;
    let (Some(code), Some(name), Some(size), Some(sha)) = (v["version"].as_u64(), v["versionName"].as_str(), v["size"].as_u64(), v["sha256"].as_str()) else {
        return Err("update.json is missing something".into());
    };
    if size > 300_000_000 {
        return Err("update.json names a file that is too long".into());
    }
    Ok((code > VERSION).then(|| (name.to_string(), size as usize, sha.to_string())))
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

struct Handle(*mut core::ffi::c_void);

impl Drop for Handle {
    fn drop(&mut self) {
        unsafe { WinHttpCloseHandle(self.0) };
    }
}

fn get(name: &str, most: usize) -> Result<Vec<u8>, String> {
    let fail = |what: &str| format!("{name}: {what}: {}", std::io::Error::last_os_error());
    let open = |h, what| if h == null_mut() { Err(fail(what)) } else { Ok(Handle(h)) };
    unsafe {
        let agent = wide("VoiceTyping");
        let session = open(WinHttpOpen(agent.as_ptr(), WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY, null(), null(), 0), "open")?;
        WinHttpSetTimeouts(session.0, 20_000, 20_000, 30_000, 30_000);
        let connection = open(WinHttpConnect(session.0, wide(HOST).as_ptr(), 443, 0), "connect")?;
        let path = wide(&format!("{BASE}{name}"));
        let verb = wide("GET");
        let request = open(WinHttpOpenRequest(connection.0, verb.as_ptr(), path.as_ptr(), null(), null(), null(), WINHTTP_FLAG_SECURE), "request")?;
        if WinHttpSendRequest(request.0, null(), 0, null(), 0, 0, 0) == 0 || WinHttpReceiveResponse(request.0, null_mut()) == 0 {
            return Err(fail("send"));
        }
        let (mut status, mut len) = (0u32, 4u32);
        WinHttpQueryHeaders(request.0, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER, null(), (&raw mut status).cast(), &mut len, null_mut());
        if status != 200 {
            return Err(format!("{name}: HTTP {status}"));
        }
        let mut body = Vec::new();
        let mut buf = vec![0u8; 1 << 16];
        loop {
            let mut n = 0;
            if WinHttpReadData(request.0, buf.as_mut_ptr().cast(), buf.len() as u32, &mut n) == 0 {
                return Err(fail("read"));
            }
            if n == 0 {
                return Ok(body);
            }
            body.extend_from_slice(&buf[..n as usize]);
            if body.len() > most {
                return Err(format!("{name} is too long"));
            }
        }
    }
}

/// Puts the new exe in place of the running one, which Windows lets one rename but not overwrite.
pub fn replace(exe: &std::path::Path, new: &[u8]) -> std::io::Result<()> {
    let (part, old) = (exe.with_extension("new"), exe.with_extension("old"));
    std::fs::write(&part, new)?;
    let _ = std::fs::remove_file(&old);
    std::fs::rename(exe, &old)?;
    if let Err(e) = std::fs::rename(&part, exe) {
        std::fs::rename(&old, exe)?;
        return Err(e);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};

    #[test]
    fn only_a_signed_newer_version_is_taken() {
        let signer = SigningKey::from_bytes(&[7; 32]);
        let key = signer.verifying_key().to_bytes();
        let manifest = |v: u64| format!(r#"{{"version":{v},"versionName":"x","size":3,"sha256":"ab"}}"#).into_bytes();
        let sign = |m: &[u8]| signer.sign(m).to_bytes().to_vec();
        let newer = manifest(VERSION + 1);
        assert_eq!(read_manifest(&newer, &sign(&newer), &key), Ok(Some(("x".into(), 3, "ab".into()))));
        let same = manifest(VERSION);
        assert_eq!(read_manifest(&same, &sign(&same), &key), Ok(None));
        // signed by someone else, or changed after signing
        assert!(read_manifest(&newer, &sign(&newer), &KEY).is_err());
        assert!(read_manifest(&manifest(VERSION + 2), &sign(&newer), &key).is_err());
    }
}
