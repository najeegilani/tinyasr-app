#!/bin/bash
# Builds the signed APK with Ubuntu's aapt, dalvik-exchange, zipalign and apksigner packages.
# ANDROID_JAR: a full framework jar (Maven Central: org.robolectric:android-all). KEYSTORE / KEYPASS: the signing key.
set -euo pipefail
cd "$(dirname "$0")"; export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
: "${ANDROID_JAR:?}" "${KEYSTORE:?}" "${KEYPASS:?}"; TINYASR=${TINYASR:-$PWD/../tinyasr}
./build-native.sh
B=build/apk; rm -rf $B; mkdir -p $B/{gen,classes,assets/models,assets/roman,root/lib/arm64-v8a}
for m in en-ru-uk.tzf hi-mr-ur.tzf silero_vad.onnx; do gunzip -c "$TINYASR/models/$m.gz" > $B/assets/models/$m; done
cp "$TINYASR/LICENSE" $B/assets/tinyasr-LICENSE.txt
cp silero-vad-LICENSE.txt $B/assets/
cp roman/*.txt $B/assets/roman/
cp build/native/libvoice.so $B/root/lib/arm64-v8a/
aapt package -f -m -J $B/gen -M AndroidManifest.xml -S res -A $B/assets -I "$ANDROID_JAR" -F $B/base.apk
javac -nowarn --release 8 -classpath "$ANDROID_JAR" -encoding UTF-8 -d $B/classes $(find src $B/gen -name '*.java')
[ -f $B/classes/io/github/najeegilani/voicetyping/BubbleService.class ]
dalvik-exchange --dex --min-sdk-version=26 --output=$B/root/classes.dex $B/classes
(cd $B/root && zip -q -r -X ../base.apk classes.dex lib)
zipalign -f -p 4 $B/base.apk $B/aligned.apk
KEYPASS="$KEYPASS" apksigner sign --ks "$KEYSTORE" --ks-pass env:KEYPASS --min-sdk-version 26 --out build/VoiceTyping.apk $B/aligned.apk
apksigner verify --min-sdk-version 26 --print-certs build/VoiceTyping.apk | head -3; ls -la build/VoiceTyping.apk
# what the app's updater reads, next to the APK on the "download" branch
V=$(aapt dump badging build/VoiceTyping.apk | sed -n "s/^package:.*versionCode='\([0-9]*\)' versionName='\([^']*\)'.*/\1 \2/p")
printf '{"versionCode": %s, "versionName": "%s", "size": %s, "sha256": "%s"}\n' ${V% *} "${V#* }" "$(stat -c %s build/VoiceTyping.apk)" "$(sha256sum build/VoiceTyping.apk | cut -d' ' -f1)" | tee build/update.json
