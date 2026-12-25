#!/usr/bin/env bash
# Builds build/DepthLauncher.apk with the plain Android SDK tools (no Gradle).
# Needs JDK 17 (JAVA_HOME), and an Android SDK (ANDROID_HOME) with platforms;android-34 and build-tools;34.0.0.
#
# Signing: KEYSTORE and KEYSTORE_PASS (key alias "depthlauncher") sign a release. Without them a key is
# made for this computer in debug.keystore. A TV only accepts updates signed with the key it already has.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK folder}"
[ -z "${JAVA_HOME:-}" ] || export PATH="$JAVA_HOME/bin:$PATH"
BT="$ANDROID_HOME/build-tools/34.0.0"
JAR="$ANDROID_HOME/platforms/android-34/android.jar"
B=build

rm -rf "$B" && mkdir -p "$B/gen" "$B/classes" "$B/dex" "$B/lib"
"$BT/aapt2" compile --dir res -o "$B/res.zip"
"$BT/aapt2" link -o "$B/unsigned.apk" -I "$JAR" --manifest AndroidManifest.xml --java "$B/gen" \
  -A assets --min-sdk-version 30 --target-sdk-version 34 "$B/res.zip"
find src "$B/gen" -name '*.java' > "$B/sources.txt"
javac -nowarn -Xlint:-options --release 11 -classpath "$JAR:libs/onnxruntime.jar" -d "$B/classes" @"$B/sources.txt"
find "$B/classes" -name '*.class' > "$B/classes.txt"
"$BT/d8" --min-api 30 --lib "$JAR" --output "$B/dex" $(cat "$B/classes.txt") libs/onnxruntime.jar
cp -r libs/armeabi-v7a "$B/lib/"
(cd "$B/dex" && zip -q ../unsigned.apk classes.dex)
(cd "$B" && zip -q -r unsigned.apk lib)
"$BT/zipalign" -f 4 "$B/unsigned.apk" "$B/aligned.apk"

if [ -z "${KEYSTORE:-}" ]; then
  KEYSTORE=debug.keystore KEYSTORE_PASS=android
  [ -f "$KEYSTORE" ] || keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KEYSTORE_PASS" \
    -alias depthlauncher -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=DepthLauncher debug" 2>/dev/null
fi
export KEYSTORE_PASS
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias depthlauncher --ks-pass env:KEYSTORE_PASS \
  --out "$B/DepthLauncher.apk" "$B/aligned.apk"
echo "Built $B/DepthLauncher.apk ($(wc -c < "$B/DepthLauncher.apk") bytes)"
