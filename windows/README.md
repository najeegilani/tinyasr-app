# Voice Typing for Windows

Talk instead of typing, in any Windows app. A small bubble stays over your windows: click where you want to write, then talk. English, Urdu, or **Roman** (spoken Urdu or Hindi in Roman letters). Speech is recognized on the computer with [tinyasr](https://github.com/dkaraush/tinyasr): your voice never leaves it, and dictation works offline.

## Install

Needs 64-bit Windows 10 or 11 and about 250 MB of free storage. No administrator rights.

1. Download [VoiceTyping.exe](https://github.com/najeegilani/tinyasr-app/raw/download/windows/VoiceTyping.exe) (66 MB).
2. Open it. The file is not signed with a paid certificate, so Windows may say **Windows protected your PC**: choose **More info**, then **Run anyway**.

It installs itself for you alone, adds a Start menu entry and starts with Windows. To remove it: Settings, Apps, Voice Typing, Uninstall.

## Use

| Do this | To |
|---|---|
| Hold **Ctrl+Win**, or hold the microphone | talk, and let go to finish |
| Press **Ctrl+Win** once, or click the microphone | talk hands-free, and press again to finish |
| **Ctrl+Alt+Space** | start or stop hands-free |
| **Ctrl+Alt+L**, or click the language on the bubble | switch English, Urdu, Roman |
| **Ctrl+Alt+B**, or click the tray icon | show or hide the bubble |
| **Esc** | cancel what is not written yet |
| Drag the bubble | move it |
| Right-click the bubble or the tray icon | language, talk key (Ctrl+Win, Right Ctrl, F9 or none), dictionary, startup, updates, quit |

Words are typed into the window that was in front when you started. If you switch windows before they arrive, they are copied instead, for you to paste. While you hold the talk key the words show above the bubble and are typed when you let go. Windows does not let the app type into programs that run as administrator.

## It learns your words

Say a word it gets wrong, then fix it by typing: "grog pot" to "grokbot". The bubble shows **Learned**, with undo, and writes it your way from then on. If every word it heard is an everyday word, it waits for the same fix twice. Right-click the bubble for **My dictionary** (a text file you can edit) or to turn learning off.

To see your fix, the app reads the text box you dictated into, only until you send, click elsewhere or stop editing, and never a password box. Nothing but the learned words is kept, on your computer. Some apps do not let another program read their text; there, add the word to My dictionary yourself.

## Updates

About once an hour the app looks at `windows/update.json` on this repository's `download` branch and installs a newer version when you are not dictating. It takes one only if it is signed with the release key. That is all it uses the internet for; turn it off in the menu.

## Build

Cross-built on Linux (`apt install mingw-w64`, `rustup target add x86_64-pc-windows-gnu`), with a checkout of [tinyasr](https://github.com/dkaraush/tinyasr) for the models:

```bash
export TINYASR=/path/to/tinyasr
cargo build --release --target x86_64-pc-windows-gnu
WINDOWS_KEY=release-key.pem ./release.sh   # writes ../build/windows/
```

To release, raise `VERSION` and `VERSION_NAME` in `src/update.rs`, run `release.sh`, and commit the four files of `build/windows/` together to `windows/` on the `download` branch. The key is not in this repository.

`VoiceTyping.exe --transcribe en|ur|roman file.wav` prints what a 16 kHz mono WAV file says. `--features testmic` reads the microphone from the WAV file in `VOICETYPING_WAV`.

The licenses of tinyasr, Silero VAD and the Dakshina spellings are in the [main README](../README.md#licenses-of-the-parts).
