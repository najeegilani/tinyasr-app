# Voice Typing

Talk instead of typing, in any Android app. Keep your usual keyboard: when it opens in WhatsApp, Notes or any other app, a small bubble appears. Speak English or Urdu into it and the words go where you are typing. Recognition runs on the phone with [tinyasr](https://github.com/dkaraush/tinyasr): your voice never leaves the phone, and dictation works offline.

<p><img src="docs/hold.png" width="380" alt="The bubble over the edge of a keyboard, listening in English"> <img src="docs/hands-free-urdu.png" width="380" alt="The bubble listening hands-free in Urdu"></p>

**On a Windows computer?** There is a [Windows version](windows/README.md).

## Install

Needs Android 8.0 or newer on a 64-bit ARM phone, and about 150 MB of free storage.

1. On the phone, download [VoiceTyping.apk](https://github.com/najeegilani/tinyasr-app/raw/download/VoiceTyping.apk) (68 MB, version 2.2).
2. Open the file. Android asks once to allow installs from your browser or file manager; allow it. If Play Protect warns that it does not know the app, choose to install anyway.
3. Open **Voice Typing** and follow its three steps: allow the microphone, turn on Voice Typing in Accessibility, and let it install its own updates.

**If Android says the setting is restricted** (Android 13 and newer do this for apps that do not come from a store): close the message, open the phone's Settings, Apps, Voice Typing, tap the three dots at the top right, and choose **Allow restricted settings**. Then turn it on in Accessibility again.

## Use

- **Hold** the microphone to talk, and let go to finish.
- **Tap** it to talk hands-free, and tap again to finish. It also ends by itself after 12 seconds of silence.
- **Tap EN** to change what it writes: English, اردو, or **Roman**, which is spoken Urdu or Hindi in Roman letters, the way people text ("aap kaise hain"). One language is recognized at a time.
- **Drag** the bubble to move it. It remembers the place.

Words that are not final yet show above the bubble; each finished sentence is written into the text field. The bubble stays away from password fields.

## Your own words

When the app gets a word wrong, just fix it by typing. Dictate "grog pot", change it to "grokbot", and send the message or close the keyboard: the app says **Learned** (tap to undo) and writes "grokbot" from then on. If the heard words are all everyday ones, it waits for the same correction a second time. Open Voice Typing to see, add or remove entries under **My dictionary**, or to switch learning off.

## Why it needs Accessibility

Only an accessibility service can show a bubble over any app when a keyboard opens and type into that app. Voice Typing uses it to see whether a keyboard is open, which app the focused text field belongs to, whether it is a password field, and the text around the cursor. After you dictate, it reads that field again to see what you corrected. It saves only the corrected words, on the phone, and sends none of this.

## Updates

From version 2.1 the app updates itself. About once an hour it looks at `update.json` on this repository's `download` branch, downloads a newer version on Wi-Fi, and installs it when the app and the bubble are not on screen. From Android 12 this usually needs no confirmation; older versions ask for one tap. On mobile data it waits for Wi-Fi, unless you press **Update now** in the app. You can turn automatic updates off there.

This check is the only thing the app uses the internet for. Android accepts an update only if it is signed with the same key as the installed app.

## Accuracy

tinyasr publishes a word error rate of 7.8% for English and 13.1% for Urdu on the FLEURS benchmark. Names and rare words are where it slips most.

tinyasr has no Roman output, so the app makes it: it takes the Hindi output, which hears Urdu too and spells out the short vowels, and turns that into Roman letters. Everyday words come from `roman/common.txt`, English words and others with a customary spelling from `roman/learned.txt`, the rest from their sounds. Roman Urdu has no fixed spelling; to change how a word is written, edit `roman/common.txt`.

## Build

On Ubuntu 24.04 with JDK 21, clang, lld and Rust (`rustup target add aarch64-linux-android`). No Android SDK or NDK is needed.

```bash
sudo apt install aapt apksigner zipalign dalvik-exchange zip
V=14-robolectric-10818077
curl -O https://repo.maven.apache.org/maven2/org/robolectric/android-all/$V/android-all-$V.jar
export ANDROID_JAR=$PWD/android-all-$V.jar KEYSTORE=my-key.p12 KEYPASS=my-password
./build.sh   # writes build/VoiceTyping.apk
```

An update installs over the app only when it is signed with the same key, so releases must always use the original one. The key is not in this repository.

To release: raise `versionCode` and `versionName` in `AndroidManifest.xml`, build, and commit `build/VoiceTyping.apk` and `build/update.json` together to the `download` branch. Phones pick it up within about an hour.

`test/BubbleTest.java` runs the bubble under Robolectric with recordings as the microphone. Its paths are those of the machine it was written on.

## Licenses of the parts

tinyasr and its models: Apache License 2.0. Silero VAD: MIT License. `roman/learned.txt` is derived from the [Dakshina dataset](https://github.com/google-research-datasets/dakshina) and is under CC BY-SA 4.0, like it.
