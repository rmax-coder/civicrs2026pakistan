#!/bin/sh
# Renders the CivicPlay screens to PNG files without a device. usage: render.sh [out-dir]
# Needs: JDK 17+, Gradle 8, ANDROID_HOME with platforms/android-34, and internet (Maven, map tiles).
set -e
D=$(cd "$(dirname "$0")" && pwd); OUT=$(mkdir -p "${1:-$D/build/shots}" && cd "${1:-$D/build/shots}" && pwd)
mkdir -p "$D/libs"
# Robolectric needs two androidx.test libraries that ship only as .aar; Gradle's plain Java plugin
# cannot use those, so take their classes.jar.
for a in "androidx/test/monitor/1.8.0/monitor-1.8.0" "androidx/test/espresso/espresso-idling-resource/3.7.0/espresso-idling-resource-3.7.0"; do
  j="$D/libs/$(basename $a).jar"
  [ -f "$j" ] && continue
  t=$(mktemp -d); curl -sSfL -o "$t/x.aar" "https://dl.google.com/dl/android/maven2/$a.aar"
  (cd "$t" && unzip -q x.aar classes.jar) && mv "$t/classes.jar" "$j"; rm -rf "$t"
done
# The app's own Vosk and JNA classes (compile-time only here).
mkdir -p "$D/libs/main"
for a in "com/alphacephei/vosk-android/0.3.75/vosk-android-0.3.75" "net/java/dev/jna/jna/5.13.0/jna-5.13.0"; do
  j="$D/libs/main/$(basename $a).jar"
  [ -f "$j" ] && continue
  t=$(mktemp -d); curl -sSfL -o "$t/x.aar" "${MAVEN:-https://repo1.maven.org/maven2}/$a.aar"
  (cd "$t" && unzip -q x.aar classes.jar) && mv "$t/classes.jar" "$j"; rm -rf "$t"
done
cd "$D" && gradle test --no-daemon -Dpreview.out="$OUT"
ls "$OUT"
