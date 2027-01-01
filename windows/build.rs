// Embeds the icon, manifest and version (res/app.rc) and points include_bytes! at the model files of the tinyasr checkout.
use std::{env, path::PathBuf, process::Command};

fn main() {
    println!("cargo:rerun-if-changed=res");
    println!("cargo:rerun-if-env-changed=TINYASR");
    let dir = env::var_os("TINYASR").map(PathBuf::from).unwrap_or_else(|| PathBuf::from(env::var("CARGO_MANIFEST_DIR").unwrap()).join("../../tinyasr"));
    assert!(dir.join("models/en-ru-uk.tzf.gz").is_file(), "set TINYASR to a checkout of github.com/dkaraush/tinyasr (see windows/README.md)");
    println!("cargo:rustc-env=MODELS_DIR={}", dir.join("models").canonicalize().unwrap().display());
    if env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        let out = PathBuf::from(env::var("OUT_DIR").unwrap()).join("app.o");
        let ok = Command::new("x86_64-w64-mingw32-windres").args(["res/app.rc", "-O", "coff", "-o"]).arg(&out).status().is_ok_and(|s| s.success());
        assert!(ok, "windres failed");
        println!("cargo:rustc-link-arg-bins={}", out.display());
    }
}
