# Steering-wheel button shortcuts for a BWIC / Autochips Android head unit

Build `VoiceKey.apk` from `apps/voicekey` (`apps/voicekey/build.sh <out-dir>`), or use the one from the release zip, then hand this file and the APK to Claude Code and say:
**"Install these steering-wheel button settings on my car's head unit."**

---

## For Claude: what this is

`VoiceKey.apk` (package `dev.bilal.voicekey`, version 2.4) is an ordinary Android app, no root, that
registers with the head unit's own car service (`com.bw.car`) for two steering-wheel keys and maps them:

| Button | Action |
|---|---|
| Voice, 1 press | Screen off / on (`ICarSetting.setScreenOn`, transaction **14**; state from `isScreenOn`, **43**) |
| Voice, 2 presses | Front camera (`com.bw.adas/.reverse.CameraActivity`, then an accessibility helper taps the front-camera icon) |
| Voice, 3 presses | Google Maps (`com.google.android.apps.maps`) |
| Voice, 4 presses | Back camera (same camera activity, default view) |
| Voice, hold | Home |
| Source (key `KEYCODE_CAR_MODE` 1043) | YouTube Music (`com.google.android.apps.youtube.music`) |

It was built and tested on a 2023 Honda Civic with a **BWIC Yato1 B100** unit, firmware
`OS_Yato1_B100_01_V1.28.00_260401`, Android 11, platform `AC8257_A11`. Source code is based on
https://github.com/ahmadbilaldev/headunit-carplay-with-shortcuts (`apps/voicekey`), plus the owner's
changes described here. Its CarPlay watchdog is switched off in this build.

**The binder transaction numbers are firmware-specific.** On the tested firmware, in
`bw.car.settings.ICarSetting`, 21 is **factory reset** and 22 is reboot. This build never calls 21 or
22 from a button, but it does call 14 and 43. Verify them on this unit before installing (step 3). If
any number differs, **stop**: do not install, and tell the owner the app must be rebuilt for their
firmware.

## Ground rules

- No root, no flashing, nothing under `/system` or `/vendor`. Everything here is reversible.
- The owner taps any prompt on the car screen (debugging approval). Tell them when one is waiting.
- A real button press on the real car is the only confirmation. Read `adb logcat -s VoiceKey` to check.
- Snapshot settings before changing anything (step 2) and keep the snapshot out of any repository.

## What the owner needs

1. A Mac or PC on the **same Wi-Fi** as the head unit (a phone hotspot works; on an iPhone turn on
   *Maximize Compatibility*, since these units use 2.4 GHz).
2. `adb` on that computer (macOS: `brew install --cask android-platform-tools`).
3. On the head unit: **Settings → About → tap Build number 7 times**, then in **Developer options**
   turn on **USB debugging** and **Wireless debugging**. The Wireless debugging screen shows
   "IP address & Port" (connection port) and "Pair device with pairing code" (a different pairing port).
4. If Claude runs in the cloud, the computer must be attached to the session (Claude desktop app →
   Settings → Claude Code → Remote Control) so `adb` runs on it.

## Steps

### 1. Connect
```bash
adb pair <ip>:<pairing-port> <6-digit-code>     # only the first time; code from "Pair device"
adb connect <ip>:<connection-port>              # the port shown on the main Wireless debugging screen
adb devices                                      # must list the unit as "device"
```
The connection port is random and changes after each restart. If the owner cannot read it, scan the
unit's TCP ports for one that accepts `adb connect`.

### 2. Identify the unit and snapshot it (read-only)
```bash
adb shell getprop ro.build.display.id ; adb shell getprop ro.product.model ; adb shell getprop ro.bw.platform ; adb shell getprop ro.build.version.release
adb shell 'pm list packages | grep -E "com.bw.car$|com.bw.asr|com.bw.adas"'
mkdir -p backup && adb shell getprop > backup/props.txt && for t in global system secure; do adb shell settings list $t > backup/settings-$t.txt; done && adb shell pm list packages > backup/packages.txt
```
Continue only if `com.bw.car`, `com.bw.asr` and `com.bw.adas` are present. A different model or
firmware is fine **only if step 3 passes**.

### 3. Verify the transaction numbers on THIS firmware (mandatory)
Pull the vendor voice app, which bundles the car client library, and read the AIDL stub constants with
`dexdump` (Android build-tools):
```bash
adb pull /system/priv-app/BwASR/BwASR.apk asr.apk        # path: adb shell pm path com.bw.asr
dexdump -d asr.apk > asr.txt
awk '/Class descriptor/{c=$0} /name *: .TRANSACTION_/{n=$3} /value *:/{ if(n!=""){ if (c ~ /ICarSetting\$Stub;|ICar\$Stub;|ICarInput\$Stub;|ICarInputListener\$Stub;/) print c, n, $3; n=""} }' asr.txt | grep -E "ScreenOn|reboot|FactoryReset|getCarService|registerInputListener|onKeyEvent"
awk '/Class descriptor  : .Lbw\/car\/input\/CarKeyEvent;/{f=1} f&&/name *:/{n=$3} f&&/value *:/{print n,$3}' asr.txt | grep -E "KEYCODE_CAR_(VR|MODE)'"
```
Required values (all must match exactly):

| Constant | Required |
|---|---|
| `ICar.TRANSACTION_getCarService` | 2 |
| `ICarInput.TRANSACTION_registerInputListener` | 2 |
| `ICarInputListener.TRANSACTION_onKeyEvent` | 2 |
| `ICarSetting.TRANSACTION_setScreenOn` | 14 |
| `ICarSetting.TRANSACTION_isScreenOn` | 43 |
| `ICarSetting.TRANSACTION_setFactoryReset` | 21 (must NOT be 14 or 43) |
| `ICarSetting.TRANSACTION_reboot` | 22 |
| `KEYCODE_CAR_VR` | 1050 |
| `KEYCODE_CAR_MODE` | 1043 |

If anything differs, stop and report what you found.

Also check the target apps exist: `com.google.android.apps.maps`, `com.google.android.apps.youtube.music`
(offer to open their Play Store pages if missing; the buttons show "App not installed" otherwise).

### 4. Install and grant
```bash
adb install -r VoiceKey.apk
adb shell pm grant dev.bilal.voicekey android.permission.WRITE_SECURE_SETTINGS
adb shell cmd notification allow_listener dev.bilal.voicekey/dev.bilal.voicekey.Wake
adb shell cmd package set-home-activity dev.bilal.voicekey/.Home
```
If `adb install` fails with a signature mismatch, a different build of `dev.bilal.voicekey` is already
installed: ask the owner before uninstalling it.

**Why it is set as the Home app:** this firmware force-stops every third-party app at shutdown and, on
Android 11, does not re-bind a stopped app's notification listener after a cold start. The system always
starts the default Home activity at boot, so `.Home` (invisible) starts the key service and immediately
opens the real launcher (Launcher3 by default; it falls back to any other Home app). Pressing Home also
restarts the service if anything stopped it. If the owner later wants another launcher such as AGAMA,
keep Voice Key as the Home app and store the launcher's package in the app's prefs, or change
`Home.PREFERRED` and rebuild. Do not let the owner pick the other launcher as Home, or the buttons stop
after a cold start.

### 4b. Stop quick boot from killing the app (needed on these units)
Switching the car off does not restart these units: they sleep, and at switch-off
`com.autochips.quickbootmanager` (QuickBootService, on `autochips.intent.action.QB_POWEROFF`) kills every
app that is not in `/vendor/etc/qb_list.xml`. A live-wallpaper "keep-alive" does **not** help: its
wallpaper filter only spares apps while the wallpaper picker is on screen (tested). What works:
```bash
adb shell pm disable-user --user 0 com.autochips.quickbootmanager
adb reboot          # QuickBootManager is a persistent system process; the disable takes effect after a full restart
```
After the restart its process still starts (it is persistent), but QuickBootService does not, so nothing
listens for `QB_POWEROFF` and nothing is killed. Check:
```bash
adb shell dumpsys activity services com.autochips.quickbootmanager   # must print "(nothing)"
```
Wireless debugging switches off at the restart: ask the owner to turn it on again and send the new port.

**Battery check (mandatory):** ask the owner to switch the car off and watch their phone's hotspot. The
unit must drop off within about 2 minutes, which shows it still goes to sleep. If it stays connected,
re-enable QuickBootManager (`pm enable com.autochips.quickbootmanager`, then restart) and tell the owner
that pressing Home once after starting the car brings the buttons back. Tested on the V1.28 unit: it
sleeps normally with QuickBootManager disabled. Side effect: other apps also stay open through switch-off.

### 5. Test
```bash
adb shell am force-stop dev.bilal.voicekey && adb shell input keyevent KEYCODE_HOME && sleep 5 && adb logcat -d -s VoiceKey | tail
```
Expect `registered for voice key and source key` and `front-tap ready`. Then have the owner press each
button and read the log: `screen -> off`, `front camera is showing`, `open -> com.google.android.apps.maps`,
`four presses -> back camera`, `long press -> home`, `open -> com.google.android.apps.youtube.music`.
Finally ask them to switch the car off for at least 5 minutes, start it, and press the voice button
once **without** pressing Home first.

### 6. Finish
Tell the owner to switch **Wireless debugging** off (or Developer options off entirely). The buttons do
not need it.

## Undo
```bash
adb shell pm enable com.autochips.quickbootmanager   # then restart the unit
adb shell cmd package set-home-activity com.android.launcher3/.Launcher
adb uninstall dev.bilal.voicekey
adb shell settings delete secure enabled_accessibility_services   # only if it lists nothing else they use
```

## Known limits
- The volume buttons still wake the screen when it is off: the car service does that before any app
  sees the key.
- No CarPlay: this firmware has no CarPlay service. Do not try to enable it.
