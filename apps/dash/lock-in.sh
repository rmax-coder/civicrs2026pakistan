#!/bin/sh
# Makes CivicPlay the head unit's Home screen for good, over adb from a computer on the same Wi-Fi.
# usage: lock-in.sh <ip:port> [CivicPlay.apk]
#
# Safe to run again at any time (after a firmware update, a reset, or just to check): every step
# only sets what is missing, and the last part prints what is in place.
#
# What it guards against, and how:
#  - Another app taking over Home       -> Home preferred activity AND the Android 10+ Home role
#  - The old CivicDash launcher         -> disabled (undo: adb shell pm enable dev.civicdash)
#  - Android 11 removing permissions from apps it thinks are unused -> exempted
#  - Notification access being cleared  -> granted, and CivicPlay may restore it itself
#                                          (WRITE_SECURE_SETTINGS)
#  - Battery saver stopping GPS in the background -> CivicPlay is on the battery whitelist
#  - Quick boot killing apps at switch-off -> checks QuickBootManager is still disabled
#  - Needing a computer to reinstall    -> a copy of the APK is kept on the unit (/sdcard/CivicPlay)
#  - Safar ki dua not playing           -> checks the recording is there and the ignition can be read
#                                          (see docs/civicplay-install.md, "Safar ki dua")
# The steering-wheel app (Voice Key) is only checked, never changed.
set -u
DEV=${1:?usage: lock-in.sh <ip:port> [CivicPlay.apk]}
APK=${2:-}
PKG=pk.civicplay
A="adb -s $DEV"

adb connect "$DEV" >/dev/null 2>&1
if [ "$($A get-state 2>/dev/null)" != "device" ]; then
  echo "Cannot reach $DEV. On the unit: Developer options > Wireless debugging on; check the IP and port."
  echo "(On a Mac, if ping works but adb says 'No route to host': adb kill-server && adb start-server)"
  exit 1
fi
echo "Connected: $($A shell getprop ro.build.display.id | tr -d '\r')"

if [ -n "$APK" ]; then
  echo "Installing $APK"
  $A install -r "$APK" || { echo "Install failed (a different signing key needs: adb uninstall $PKG first)"; exit 1; }
  $A shell mkdir -p /sdcard/CivicPlay
  $A push "$APK" /sdcard/CivicPlay/CivicPlay.apk >/dev/null && echo "Spare copy: /sdcard/CivicPlay/CivicPlay.apk"
fi
$A shell pm path $PKG >/dev/null 2>&1 || { echo "CivicPlay is not installed: pass the APK as the second argument"; exit 1; }
# An install leaves the app stopped: nothing (the dua's ignition watch included) runs until it is
# opened once. Opening Home starts it.
$A shell am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1

echo "Permissions"
$A shell pm grant $PKG android.permission.ACCESS_FINE_LOCATION
$A shell pm grant $PKG android.permission.ACCESS_COARSE_LOCATION
$A shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS
$A shell cmd appops set $PKG AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore 2>/dev/null
$A shell cmd notification allow_listener $PKG/$PKG.MediaListener
$A shell cmd deviceidle whitelist +$PKG >/dev/null
$A shell pm grant $PKG android.permission.RECORD_AUDIO                      # "Hey Claude"
$A shell appops set $PKG SYSTEM_ALERT_WINDOW allow                           # Claude's answers on screen, opening Maps
$A shell appops set $PKG GET_USAGE_STATS allow                               # Source button: sees the car's media screens

echo "Home screen"
$A shell cmd package set-home-activity $PKG/.Launcher >/dev/null
$A shell cmd role add-role-holder android.app.role.HOME $PKG 2>/dev/null
if $A shell pm list packages -e | tr -d '\r' | grep -qx 'package:dev.civicdash'; then
  $A shell pm disable-user --user 0 dev.civicdash >/dev/null && echo "Disabled the old CivicDash launcher (undo: adb shell pm enable dev.civicdash)"
fi

echo
echo "---- Check ----"
home=$($A shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -1)
[ "$home" = "$PKG/.Launcher" ] && echo "OK   Home app: CivicPlay" || echo "FAIL Home app is $home"
$A shell dumpsys role | tr -d '\r' | grep -A2 'android.app.role.HOME' | grep -q "$PKG" \
  && echo "OK   Home role: CivicPlay" || echo "--   Home role not reported (older firmware); the Home app setting above is what counts"
$A shell dumpsys package $PKG | tr -d '\r' | grep -q 'ACCESS_FINE_LOCATION: granted=true' && echo "OK   Location" || echo "FAIL Location"
$A shell settings get secure enabled_notification_listeners | tr -d '\r' | grep -q "$PKG/$PKG.MediaListener" \
  && echo "OK   Now Playing access" || echo "FAIL Now Playing access"
$A shell cmd deviceidle whitelist | tr -d '\r' | grep -q "$PKG" && echo "OK   Battery whitelist" || echo "--   Battery whitelist not set"
$A shell pm list packages -d | tr -d '\r' | grep -q 'quickbootmanager' \
  && echo "OK   Quick boot off (apps survive switch-off)" \
  || echo "WARN QuickBootManager is enabled: switch-off may kill apps (see docs/civic-v1.28-button-shortcuts.md, step 4b)"
$A shell appops get $PKG GET_USAGE_STATS | tr -d '\r' | grep -q allow && echo "OK   Usage access (Source button)" || echo "FAIL Usage access"
$A shell ls /sdcard/Android/data/$PKG/files/ 2>/dev/null | tr -d '\r' | grep -q '^dua\.' \
  && echo "OK   Safar ki dua recording" || echo "FAIL No dua recording: settings > Safar ki dua > Recording"
$A shell am broadcast -a $PKG.CONFIG -p $PKG >/dev/null 2>&1   # wakes CivicPlay if it was closed
sleep 3
$A logcat -d | tr -d '\r' | grep -E "CivicPlay: (car acc: reading|dua: car (is|switched) on)" | tail -1 | grep -q . \
  && echo "OK   Ignition readable (dua plays on every switch-on)" \
  || echo "--   Ignition reading not seen in the log yet (normal right after a restart; check again in a minute)"
if $A shell pm path dev.bilal.voicekey >/dev/null 2>&1; then
  $A shell dumpsys activity services dev.bilal.voicekey | tr -d '\r' | grep -q 'KeyService' \
    && echo "OK   Steering-wheel buttons (Voice Key) running" \
    || echo "WARN Voice Key is installed but its button service is not running: press Home once"
fi
echo
echo "Done. Switch the car off and on: the CivicPlay Dashboard should come back by itself."
