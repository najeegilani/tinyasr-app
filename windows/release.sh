#!/bin/bash
# Builds VoiceTyping.exe and the signed update.json the app's updater reads: everything windows/ on the "download" branch holds.
# WINDOWS_KEY: the ed25519 release key (PEM) whose public half is res/update-key.pub. TINYASR: a checkout of tinyasr.
set -euo pipefail
cd "$(dirname "$0")"; : "${WINDOWS_KEY:?}"
export CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER=${CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER:-x86_64-w64-mingw32-gcc}
cargo build --release --target x86_64-pc-windows-gnu
[ "$(openssl pkey -in "$WINDOWS_KEY" -pubout -outform DER | tail -c 32 | sha256sum)" = "$(sha256sum < res/update-key.pub)" ] || { echo "not the release key"; exit 1; }
OUT=${OUT:-../build/windows}; mkdir -p "$OUT"
cp "${CARGO_TARGET_DIR:-target}/x86_64-pc-windows-gnu/release/VoiceTyping.exe" "$OUT/"
V=$(sed -n 's/^pub const VERSION: u64 = \([0-9]*\);/\1/p' src/update.rs); N=$(sed -n 's/^pub const VERSION_NAME: &str = "\(.*\)";/\1/p' src/update.rs)
printf '{"version": %s, "versionName": "%s", "size": %s, "sha256": "%s"}\n' "$V" "$N" "$(stat -c %s "$OUT/VoiceTyping.exe")" "$(sha256sum "$OUT/VoiceTyping.exe" | cut -d' ' -f1)" > "$OUT/update.json"
openssl pkeyutl -sign -inkey "$WINDOWS_KEY" -rawin -in "$OUT/update.json" -out "$OUT/update.json.sig"
(cd "$OUT" && sha256sum VoiceTyping.exe > SHA256.txt && cat update.json)
