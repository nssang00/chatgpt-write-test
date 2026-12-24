#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK required}}"
TOOLS="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-34/android.jar"
mkdir -p build/classes build/dex build/out
"$TOOLS/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -o build/unsigned.apk
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$JAR" -d build/classes $(find src -name '*.java')
"$TOOLS/d8" --lib "$JAR" --min-api 23 --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q ../unsigned.apk classes.dex)
"$TOOLS/zipalign" -f 4 build/unsigned.apk build/aligned.apk
keytool -genkeypair -keystore build/debug.jks -storepass android -keypass android -alias debug -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug' -noprompt
"$TOOLS/apksigner" sign --ks build/debug.jks --ks-pass pass:android --key-pass pass:android --out build/out/ontong-merchant-debug.apk build/aligned.apk
"$TOOLS/apksigner" verify --verbose build/out/ontong-merchant-debug.apk
"$TOOLS/aapt" dump badging build/out/ontong-merchant-debug.apk | head -n 5
