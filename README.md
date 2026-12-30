# Voice Typing

An Android keyboard you talk to. Speak English or Urdu and the words appear in WhatsApp, Notes or any other app. Recognition runs on the phone with [tinyasr](https://github.com/dkaraush/tinyasr): it works offline, and the app has no internet permission.

<p><img src="docs/listening.png" width="270" alt="The keyboard while listening in English"> <img src="docs/urdu.png" width="270" alt="The keyboard set to Urdu"></p>

## Install

Needs Android 8.0 or newer on a 64-bit ARM phone, and about 150 MB of free storage.

1. On the phone, download [VoiceTyping.apk](https://github.com/najeegilani/tinyasr-app/raw/download/VoiceTyping.apk) (68 MB, version 1.0).
2. Open the file. Android asks once to allow installs from your browser or file manager; allow it. If Play Protect warns that it does not know the app, choose to install anyway.
3. Open **Voice Typing** and follow its three steps: allow the microphone, turn the keyboard on, switch to it.

## Use

- Tap a text field in any app, tap the microphone and speak. Tap again to finish, or stop talking: it ends by itself after 12 seconds of silence.
- Choose **English** or **اردو** at the top. One language is recognized at a time.
- The keyboard button at the top right goes back to your usual keyboard. To return, use the keyboard icon in the navigation bar while typing.

## Accuracy

tinyasr publishes a word error rate of 7.8% for English and 13.1% for Urdu on the FLEURS benchmark. Names and rare words are where it slips most.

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

`test/KeyboardTest.java` runs the keyboard under Robolectric with recordings as the microphone. Its paths are those of the machine it was written on.

## Licenses of the parts

tinyasr and its models: Apache License 2.0. Silero VAD: MIT License.
