#!/bin/sh
# Builds and signs the CivicPlay launcher with plain SDK tools (no Gradle). usage: build.sh <out-dir>
# Needs: JDK 17+, Android build-tools 35+ and platform android-34 under $ANDROID_HOME, curl, unzip.
# Signs with $KS (default ~/.android/debug.keystore, password "android").
#
# "Hey Claude" needs three downloads, fetched once into $CACHE and checked against pinned SHA-256s:
# the Vosk speech library and JNA (Maven Central), and Vosk's small English model (alphacephei.com),
# which spots the wake phrase offline. Set MAVEN to use a Maven Central mirror.
set -e
D=$(cd "$(dirname "$0")" && pwd); OUT=${1:?out dir}
SDK=${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}; AJ=$SDK/platforms/android-34/android.jar
# Newest build-tools installed. 35 or later is needed with JDK 21: older d8 fails on JDK 21 inner classes.
BT=$SDK/build-tools/$(ls "$SDK/build-tools" | sort -t. -k1,1n -k2,2n -k3,3n | tail -1)
[ -d /opt/homebrew/opt/openjdk@21 ] && export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH=$JAVA_HOME/bin:$PATH
KS=${KS:-$HOME/.android/debug.keystore}
CACHE=${CACHE:-$HOME/.cache/civicplay-build}
MAVEN=${MAVEN:-https://repo1.maven.org/maven2}
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
    -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
fi

# fetch <url> <sha256> <file>
fetch() {
  mkdir -p "$CACHE"
  if [ ! -f "$CACHE/$3" ]; then curl -sSfL -o "$CACHE/$3.part" "$1" && mv "$CACHE/$3.part" "$CACHE/$3"; fi
  sum=$( (sha256sum "$CACHE/$3" 2>/dev/null || shasum -a 256 "$CACHE/$3") | cut -d' ' -f1)
  [ "$sum" = "$2" ] || { echo "checksum mismatch for $3"; rm -f "$CACHE/$3"; exit 1; }
}
fetch "$MAVEN/com/alphacephei/vosk-android/0.3.75/vosk-android-0.3.75.aar" \
  ab2f8b91ac8051561aa325546b35fed9a68b36b8121bac5c6fb927525c4adfad vosk-android-0.3.75.aar
fetch "$MAVEN/net/java/dev/jna/jna/5.13.0/jna-5.13.0.aar" \
  3a03daf5a7212201c3a9b44f734dfc9babb3addcb5cbfa639f9f535e887925c0 jna-5.13.0.aar
fetch "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip" \
  30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498 vosk-model-small-en-us-0.15.zip

rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/libs" "$OUT/native/lib/arm64-v8a" "$OUT/assets"
for a in vosk-android-0.3.75 jna-5.13.0; do
  mkdir -p "$OUT/aar/$a" && (cd "$OUT/aar/$a" && unzip -q "$CACHE/$a.aar")
  cp "$OUT/aar/$a/classes.jar" "$OUT/libs/$a.jar"
  cp "$OUT/aar/$a/jni/arm64-v8a/"*.so "$OUT/native/lib/arm64-v8a/"    # the head unit is 64-bit ARM
done
# Assets: fonts plus the wake-word model (StorageService copies it out on first start, keyed by uuid).
cp -R "$D/assets/." "$OUT/assets/"
(cd "$OUT/assets" && unzip -q "$CACHE/vosk-model-small-en-us-0.15.zip" && mv vosk-model-small-en-us-0.15 model-en-us \
  && echo "vosk-model-small-en-us-0.15" > model-en-us/uuid)

"$BT/aapt2" compile --dir "$D/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJ" --manifest "$D/AndroidManifest.xml" -A "$OUT/assets" "$OUT/res.zip" \
  --java "$OUT/gen" --auto-add-overlay
CP="$OUT/libs/vosk-android-0.3.75.jar:$OUT/libs/jna-5.13.0.jar"
javac -source 1.8 -target 1.8 -bootclasspath "$AJ" -cp "$CP" -nowarn -Xlint:-options -encoding UTF-8 -d "$OUT/classes" \
  $(find "$D/src" "$OUT/gen" -name '*.java')
"$BT/d8" --release --lib "$AJ" --min-api 26 --output "$OUT/dex" $(find "$OUT/classes" -name '*.class') "$OUT/libs/"*.jar
(cd "$OUT/dex" && zip -q -u ../unsigned.apk classes*.dex)
(cd "$OUT/native" && zip -q -r -u ../unsigned.apk lib)
"$BT/zipalign" -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:${KS_PASS:-android}" --out "$OUT/CivicPlay.apk" "$OUT/aligned.apk"
ls -la "$OUT/CivicPlay.apk"
