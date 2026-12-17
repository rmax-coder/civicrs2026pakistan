# CivicPlay: a CarPlay-style Home screen for the Civic's Android head unit

`CivicPlay.apk` (package `pk.civicplay`) replaces the head unit's Home screen with a layout modelled
on Apple CarPlay: a dock on the driver's side, a Dashboard, and pages of app icons. It is an ordinary
Android app. No root, nothing flashed, and the steering-wheel button app (Voice Key) is not changed.

It is **not** Apple CarPlay: there is no iPhone projection. It is the unit's own Android, made to look
and work like CarPlay.

Version 1.1 dashboard (the layout chosen from the concepts): map, speed, trip and compass. The song
card is gone because the steering wheel's Source button already opens YouTube Music.

![Dashboard at night](screenshots/civicplay-dashboard.png)

| By day | App pages | Settings |
|---|---|---|
| ![Day map](screenshots/civicplay-day.png) | ![App pages](screenshots/civicplay-apps.png) | ![Settings](screenshots/civicplay-settings.png) |

These were rendered from the app's own code on a simulated Android 11 at 1280 × 720 (the app icons
in them are placeholders; on the unit you see your real apps). Map: real OpenStreetMap tiles of
Gulberg, Lahore.

## What is on the screen

| Part | What it does |
|---|---|
| **Dock** (right side, next to the driver; can be moved left) | Clock, Wi-Fi and GPS status; **Home** and **Work**, which start Google Maps navigation to the Home and Work places saved in your Google Maps (or to any address you type in settings); **Claude** (listens straight away); **YouTube**; **Netflix** (opens the Play Store if it is not installed); and the button that switches between the Dashboard and the app pages. Recently used apps can be added in settings (off by default) |
| **Live map** (two thirds of the screen) | Follows the car every frame, turned to your direction of travel. Close in town (about 0.8 m per pixel when stopped, 1 m at 60 km/h) so the road you are on is easy to read, wider on the motorway. **Dark from 4 PM until sunrise**, light by day. The road you are on, top left. Compass button: north-up. **+ / −**: zoom (back to automatic after 30 s). Tap the map to open Google Maps |
| **Speed tile** | GPS speed, big, with a bar from green to red; the speed warning as "Limit" if you set one in settings, else your top speed; heading |
| **Trip tile** | Kilometres and driving time of this trip. Long-press to start a new trip |
| **Compass tile** | North-up dial with a red needle pointing where you are heading, and the satellite count |
| **App pages** | Swipe left. Squircle icons in a 5 × 2 grid on a 1280 × 720 screen. Long-press an icon to move it, hide it, or open App Info |
| **Settings** | The **CivicPlay** icon on the app pages, or long-press the clock |

### Hey Claude

Say **"Hey Claude"**, wait for the beep, and ask in **Urdu**. Claude answers out loud in Urdu. It can
search the web (weather, news, cricket scores, prices, opening hours), start Google Maps navigation
("mujhe ghar le chalo" goes to the Home saved in your Google Maps; Work too), and open YouTube,
Netflix, YouTube Music or Maps. A pill at the top of the screen shows what it heard and its answer.

Instead of saying "Hey Claude" you can **press Home twice** (the steering-wheel Home press too) or tap
the orange **Claude** button in the dock: it beeps and listens straight away. This only watches the
Home presses CivicPlay already receives; Voice Key and the wheel buttons are unchanged.

- **Set up once:** CivicPlay settings (long-press the clock) > Hey Claude > **API key**: create a key
  at console.anthropic.com > API keys and type it on the unit. Allow the microphone, and allow
  "Answers on screen, open apps" (Android's "display over other apps"). `lock-in.sh` grants both.
- **Cost:** well under one US cent per question, about one cent when it searches the web, billed to
  your Anthropic account (model Claude Haiku 5.5, the cheapest, at low effort). A Claude app
  subscription does not cover it.
- **How it works:** the wake phrase is spotted offline on the unit (Vosk, small English model, in its
  own process so it cannot slow the Home screen). Near misses like "hey cloud" or "hey clara" are
  matched to decoy phrases and ignored. Listening pauses in phone calls and while another app uses the
  microphone. After the beep, Google's speech recognition takes the Urdu question; other audio
  pauses while you speak and ducks while Claude answers. A follow-up within five minutes continues the
  same conversation.
- **Voice:** if the unit has no Urdu text-to-speech voice, Claude answers in Devanagari through the
  Hindi voice, which sounds the same when spoken. Install "Speech Services by Google" voice data for
  Urdu to get the Urdu voice.
- **Checked off the car:** the wake phrase was detected in 16 of 18 synthetic recordings with road
  noise, with no false triggers on 84 near-miss phrases; the request format and the navigation tool
  loop were tested against a fake API server. Not yet checked with your voice in the car.

### Safar ki dua

CivicPlay plays your recording of the travel prayer **every time the car is switched on**, however
long it was off: a few seconds or a few days. There is no "once in ten minutes" rule any more.

How it knows the car was switched on (whichever comes first; one start plays once):
- **The ignition itself**, read from the head unit's car service four times a second (the car's
  CAN-bus ACC, vehicle property 0x21400054, and the ACC wire, 0x21400047). This is the only signal
  for a short stop: when the car is off for a few seconds the unit does not sleep or tell Android
  anything, it only darkens the screen. (`CarAcc.java`)
- The unit's own ignition-on broadcast after a longer stop (`autochips.intent.action.QB_POWERON`).
- The screen on after a minute or more of deep sleep, checked every second, which needs no broadcast.
- CivicPlay starting up again after the firmware closed it while the car was off (the last "awake"
  time and the last switch-off are saved, so the start is still seen).
- A full restart of the unit.

Making sure it is heard:
- A private copy of the recording is kept inside the app, because right after a full restart the
  storage where the recording lives is not ready yet (this is why it once stayed silent).
- If the recording or the audio is not ready, it keeps trying for 60 s; if playback does not move,
  it starts it again.
- Music pauses while it plays (and is paused again if it starts by itself). It plays at 30% volume,
  then puts your volume back. If you turn the volume up or down during the dua, your choice stays.
  Switching the car off mid-dua stops it and puts the volume back.

Every decision is written to `/sdcard/Android/data/pk.civicplay/files/dua-log.txt` (and to logcat
as `CivicPlay: dua:`), so a missed start can be traced. Tested in the car on 17 Dec 2026: switched
off for 17 s, the dua started the moment the car came back on.

Over adb, for testing: `am broadcast -a pk.civicplay.CONFIG -p pk.civicplay --ez duaTest true`
plays it as at a start (`--ez noCard true`: from the private copy, as right after a restart);
`--ei duaSleepTest 120` pretends the unit slept 120 s; `--ez duaKillTest true` closes the app as if
the firmware killed it while the car was off; `--es key duaReport --ei ivalue 1` sends the result of
the next start to your phone (ntfy), once.

Choose the recording in settings > Safar ki dua > Recording, or copy it over adb to
`/sdcard/Android/data/pk.civicplay/files/dua.mp3` (any audio extension).

### How the speed is "live"

The GPS chip reports a position a few times a second at most (often once). The speed card and the map
are redrawn 60 times a second: between fixes the app predicts the car's position and speed from the
last fix's speed, acceleration and turn rate, and uses the time the chip measured the fix, which
removes its reporting delay. When the next fix arrives, any difference is faded out over about half
a second. The **GPS** row on the speed card shows how many fixes per second your chip delivers.

Checked off the car (`apps/dash/preview`, test `speedBetweenFixes`): with a GPS giving one fix per
second and the car accelerating at 2 m/s², the number on screen changed on 86% of frames, showed 8
different whole km/h values within one second, and never moved more than 0.22 km/h between two
frames, including at the moment a new fix arrived.

GPS speed is the true road speed; the car's own speedometer usually reads a few km/h high.

## Install

### Without a computer (USB stick)

1. Copy `CivicPlay.apk` to a USB stick, plug it into the unit, open it in the unit's file manager.
2. If Android says installing from this source is blocked, tap **Settings**, allow it, and go back.
3. If Play Protect says the app is unknown or "unsafe", tap **More details → Install anyway**. It is
   blocked only because it is not from the Play Store.

### With adb (Wireless debugging, as in [the button guide](civic-v1.28-button-shortcuts.md))

```bash
adb install -r CivicPlay.apk
adb shell pm grant pk.civicplay android.permission.ACCESS_FINE_LOCATION
adb shell cmd notification allow_listener pk.civicplay/pk.civicplay.MediaListener
adb shell cmd package set-home-activity pk.civicplay/.Launcher
# optional: lets CivicPlay switch its own notification access back on if the firmware ever clears it
adb shell pm grant pk.civicplay android.permission.WRITE_SECURE_SETTINGS
```

On a Mac, if `adb connect` says "No route to host" although the unit answers `ping`, restart the
adb server from the terminal you are using (`adb kill-server && adb start-server`): a server started
earlier by another app may lack macOS Local Network permission.

### Lock it in for good

Run once with the car on (and again after any firmware update or reset; it is safe to repeat):

```bash
apps/dash/lock-in.sh <ip:port> CivicPlay.apk
```

It makes CivicPlay both the Home app and the holder of Android's Home role, grants location and
notification access, exempts CivicPlay from Android 11's removal of permissions from apps it thinks
are unused, puts it on the battery whitelist, disables the old CivicDash launcher if present (undo:
`adb shell pm enable dev.civicdash`), checks that QuickBootManager is still disabled and that Voice
Key's button service runs, and keeps a spare copy of the APK on the unit in `/sdcard/CivicPlay/`.
It ends with an OK / FAIL list.

What survives what:

| Event | CivicPlay as Home |
|---|---|
| Car off and on (the unit sleeps; QuickBootManager disabled) | Stays: nothing is closed |
| Full restart or battery disconnect | Stays: Android starts the Home app at boot, and CivicPlay then starts Voice Key |
| Installing another launcher | Stays: the Home role is not handed over without asking you |
| CivicPlay update signed with the same key | Stays, with its settings and saved map |
| CivicPlay update signed with another key | Refused by Android: keep the signing key (below) |
| Factory reset or firmware update | Wiped: reinstall from the APK and run `lock-in.sh` again |

**Keep the signing key.** Android installs an update over the current app only if it is signed with
the same key. Keep the keystore that signed your copy outside git, and build updates with
`KS=<that keystore> apps/dash/build.sh <out-dir>`.

## First start

Open **CivicPlay** from the app drawer. It walks you through three things:

1. **Location: Allow.** Needed for the map and the speed.
2. **"Make CivicPlay your Home screen" → Set up → CivicPlay.** Android shows its Home-app chooser.
   If your firmware hides it: Android Settings → Apps → Default apps → Home app → CivicPlay.
3. **Now Playing card → Allow → switch on CivicPlay Now Playing.** This is Android's *Notification
   access*. It is the only way a Home screen can see which song is playing. CivicPlay reads media
   sessions only.

The map needs internet (the phone's hotspot is enough) the first time it shows an area. Every map
tile it downloads is kept, up to 300 MB, so roads you drive often show without internet.

## The steering-wheel buttons keep working

Voice Key is not changed or reinstalled. Its button setup stays exactly as it was:

| Button | Action |
|---|---|
| Voice, 1 press | Screen off / on |
| Voice, 2 presses | Front camera |
| Voice, 3 presses | Google Maps |
| Voice, 4 presses | Back camera |
| Voice, hold | Home (now the CivicPlay Dashboard) |
| Source | YouTube Music |

Voice Key used to be the Home app only so that Android would start it at every boot. Once CivicPlay is
the Home app it does that job instead: each time it starts or comes to the front it sends Voice Key's
own start-up receiver a broadcast, and a few seconds later it checks that Voice Key's button service
is running (it always shows a notification). If it is not, CivicPlay starts it through Voice Key's
own start screen. This is in `apps/dash/src/pk/civicplay/Buttons.java`.

**Please test once after installing:** switch the car off for 5 minutes, start it, and press the voice
button once without touching the screen. The screen should switch off. CivicPlay → Settings →
**Steering-wheel buttons** also shows "Working" when Voice Key's service is running.

If the buttons ever stop, tap that row to start them, or put Voice Key back as the Home app
(Settings → Apps → Default apps → Home app → Voice Key, or
`adb shell cmd package set-home-activity dev.bilal.voicekey/.Home`). That brings back the old
behaviour exactly.

## Settings

Map appearance (automatic / dark / light), direction of travel or north up, map text size, km/h or
mph, a speed warning (the number turns red above it), speedometer range, which app the map and music
open, wallpaper (Midnight, Aurora, Sunset, Ocean, Graphite, Black), dock side, 12/24-hour clock, full
screen, hidden apps, reset app order, saved-map size, and shortcuts to the original launcher and
Android settings.

## Safety net

CivicPlay is the Home screen, so it guards against a crash loop: if it stops three times within three
minutes, it starts in a plain **safe mode** with buttons for the original launcher, choosing another
Home app, and Android settings. A crash log is kept in the app's files (`crash.txt`).

## Undo

```bash
adb shell cmd package set-home-activity dev.bilal.voicekey/.Home   # Voice Key back as Home, as before
adb uninstall pk.civicplay
```

Or without a computer: Settings → Apps → Default apps → Home app → Voice Key, then uninstall
CivicPlay from Settings → Apps.

### Unit tweaks for smoothness (December 2026)

Unused background apps were switched off on the unit (not uninstalled), and the system animator speed
set to match the other two animation settings. To undo:

```bash
adb shell pm enable com.google.android.apps.wellbeing        # Digital Wellbeing
adb shell pm enable com.google.android.feedback              # Google Feedback
adb shell pm enable com.estrongs.android.pop                 # ES File Explorer
adb shell pm enable com.google.android.projection.gearhead   # Android Auto
adb shell settings delete global animator_duration_scale
```

The Google app stays on: it turns speech into text for Hey Claude.

## Build it yourself

```bash
apps/dash/build.sh /tmp/civicplay      # JDK 17+, Android build-tools 35+, platform android-34
```

To see the screens without a car: `apps/dash/preview/render.sh /tmp/shots` (Gradle 8 and internet)
draws them with the real code on a simulated Android 11 and runs the speed check.

The APK is signed with whatever keystore `KS` points to (default `~/.android/debug.keystore`). An APK
signed with a different key cannot update an installed one: uninstall first in that case (your
settings and saved map go with it).

## Known limits

- Installed and checked on the car on 15 December 2026 (BWIC Yato1 B100, `V1.28.00_260401`, Android
  11, 1280 × 720 at density 320), over adb from a Mac on the same iPhone hotspot: the Dashboard, the
  live map (GPS at 1 fix per second, 22–25 satellites), Now Playing from YouTube Music with artwork,
  and the app pages all work, and Voice Key's button service kept running after CivicPlay became the
  Home app. Not yet checked: a real button press, a drive, and a cold start.
- On that unit the Home app before CivicPlay was an earlier launcher, `dev.civicdash/.Dash`, not
  Voice Key. To go back to it: `adb shell cmd package set-home-activity dev.civicdash/.Dash`.
- Parked, GPS noise can record a top speed of 1–2 km/h. Long-press the speed card to reset it.
- Song names need the player to publish a media session. If the unit's own Bluetooth-music app does
  not, the card shows "Not Playing", but its play / next / previous buttons still work: they become
  media keys, like the steering wheel's.
- The map is OpenStreetMap, from the OpenStreetMap Foundation's own tile server, which needs no
  account. Its rules ask for light use, an identifying app name, local caching and at most two
  downloads at a time; CivicPlay keeps to all of them. At night the same map is recoloured by the app
  (roads light grey, main roads amber, land dark blue-grey, parks dark green, water dark blue). There
  are no turn-by-turn directions: tap the map to navigate in Google Maps.
- Speed and map need a GPS fix. In tunnels and underground parking the speed shows "—".
