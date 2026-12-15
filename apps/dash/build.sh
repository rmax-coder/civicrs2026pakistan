#!/bin/sh
# Builds and signs the CivicPlay launcher with plain SDK tools (no Gradle). usage: build.sh <out-dir>
# Needs: JDK 17+, Android build-tools 35+ and platform android-34 under $ANDROID_HOME.
# Signs with $KS (default ~/.android/debug.keystore, password "android").
set -e
D=$(cd "$(dirname "$0")" && pwd); OUT=${1:?out dir}
SDK=${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}; AJ=$SDK/platforms/android-34/android.jar
# Newest build-tools installed. 35 or later is needed with JDK 21: older d8 fails on JDK 21 inner classes.
BT=$SDK/build-tools/$(ls "$SDK/build-tools" | sort -t. -k1,1n -k2,2n -k3,3n | tail -1)
[ -d /opt/homebrew/opt/openjdk@21 ] && export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH=$JAVA_HOME/bin:$PATH
KS=${KS:-$HOME/.android/debug.keystore}
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
    -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
fi
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex"
"$BT/aapt2" compile --dir "$D/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJ" --manifest "$D/AndroidManifest.xml" -A "$D/assets" "$OUT/res.zip" \
  --java "$OUT/gen" --auto-add-overlay
javac -source 1.8 -target 1.8 -bootclasspath "$AJ" -nowarn -Xlint:-options -encoding UTF-8 -d "$OUT/classes" \
  $(find "$D/src" "$OUT/gen" -name '*.java')
"$BT/d8" --release --lib "$AJ" --min-api 26 --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q -u ../unsigned.apk classes.dex)
"$BT/zipalign" -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:${KS_PASS:-android}" --out "$OUT/CivicPlay.apk" "$OUT/aligned.apk"
ls -la "$OUT/CivicPlay.apk"
