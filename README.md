# DuoCap

An Android app that records, all at the same time:

| File | What's in it |
|---|---|
| `screen.mp4` | Your phone screen (e.g. Rare on cuisigo.ca in Chrome) **with the game's sound** |
| `camera.mp4` | Your front camera |
| `mic1.wav` + `mic2.wav` | Your two DJI mics, one track each (receiver in **Stereo** mode) |
| `mic.wav` | Saved instead when only one mic had sound, or the receiver is in Mono mode |
| `mic.wav` + `mic_backup.wav` | Saved when the receiver is in Mono Safety Track mode (backup is 6 dB quieter) |
| `session.txt` | Settings, notes and sync offsets |

Every recording goes to its own folder: **`Download/DuoCap/<date_time>/`**.
All files start at the same moment, so in DaVinci Resolve / Premiere / CapCut you just drop them
on the timeline at 0 and they line up (`session.txt` lists the tiny offsets, usually under 50 ms,
if you want it frame-perfect).

Built for: Huawei P30 lite (Android 10) + DJI Mic Mini receiver over USB-C. Works on Android 10+.

---

## 1. Build and install (one-time)

### Option A: command line

Needs Java 17 (e.g. Eclipse Temurin, here unzipped into `%USERPROFILE%\.jdks\`) and the
Android SDK (platform 34, build-tools 34, platform-tools) in `%LOCALAPPDATA%\Android\Sdk`,
with `sdk.dir` pointing to it in `local.properties`. From this folder, in PowerShell:

```powershell
$env:JAVA_HOME = (Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -Filter "jdk-17*")[0].FullName
.\gradlew.bat assembleDebug
```

The APK is written to `app\build\outputs\apk\debug\app-debug.apk`. With the phone plugged in and
USB debugging on (step 3 below), install it with:

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r app\build\outputs\apk\debug\app-debug.apk
```

### Option B: Android Studio

1. Install **Android Studio** (free): https://developer.android.com/studio
2. In Android Studio: **File → Open…** and pick this `19_DuoCap` folder. Let it finish
   "Gradle sync" (first time downloads a few hundred MB).
3. On the phone, enable developer mode: **Settings → About phone → tap "Build number" 7 times**.
   Then **Settings → System & updates → Developer options → USB debugging: on**.
4. Plug the phone into the PC, accept the "Allow USB debugging?" prompt on the phone.
5. In Android Studio pick the phone in the device list at the top and press **Run ▶**.

No cable? **Build → Build App Bundle(s) / APK(s) → Build APK(s)**, copy
`app/build/outputs/apk/debug/app-debug.apk` to the phone and open it (allow "install unknown apps").

## 2. Phone setup (one-time)

When DuoCap opens it asks for **Microphone** and **Camera**: allow both. Then:

- **Draw over other apps** (only if you choose an on-screen stop button or preview): tap
  *Allow DuoCap to draw over other apps* and turn it on.
- **Huawei battery manager:** EMUI may kill apps in the background. Go to
  **Settings → Battery → App launch → DuoCap**, turn off *Manage automatically*, and turn on
  *Auto-launch*, *Secondary launch* and *Run in background*.

## 3. DJI Mic Mini setup

- Plug the receiver into the phone's USB-C port. The app shows **"Connected: …"** and the
  meters move when you talk.
- For **two separate tracks**, put the receiver in **Stereo (S)** mode (receiver menu or the
  DJI Mimo app). Transmitter 1 → `mic1.wav`, transmitter 2 → `mic2.wav`.
- **Only one mic?** Nothing to change. With the *Mic tracks* setting on *Automatic*, an empty
  channel is dropped and you get a single `mic.wav`. No errors.
- No receiver plugged in? It records the phone's own mic instead and says so in `session.txt`.

## 4. Recording

1. Turn the phone to the orientation you'll play in (the video keeps that shape).
2. Press **Start recording** → accept Android's "start recording or casting" prompt.
3. Chrome opens on cuisigo.ca (turn this off or change the link under *After pressing Start*).
4. Play. By default **nothing is drawn on screen**, so `screen.mp4` is just the game.
5. To stop: swipe down the notification shade and tap **Stop** on the DuoCap notification.
   Trim the last second of `screen.mp4` if the shade shows up. A notification tells you what
   was saved.

**On screen while recording** lets you pick what DuoCap shows over the game:

| Option | What you see | Shows up in `screen.mp4`? |
|---|---|---|
| Nothing (default) | Nothing | No |
| Small stop button | Draggable timer + ■ button | Yes |
| Stop button + camera preview | Same, plus your camera | Yes |

The second and third options need the "draw over other apps" permission. Android itself
always shows a small cast icon in the status bar while any app records the screen. DuoCap
can't remove it, but it's hidden whenever the game is full screen.

## Tips for the P30 lite

- If the game stutters or the phone gets hot: *Screen quality → 75%* and keep *30 fps*.
  Camera at *720p* is the lightest.
- If `camera.mp4` plays sideways, set *Camera rotation fix* to the angle that fixes it.
- Don't let the screen turn off mid-recording (Android pauses capture when the screen locks).

## Troubleshooting

| Problem | Fix |
|---|---|
| `screen.mp4` has no game sound | The *Game audio* meter must move while recording. If it stays flat, the browser blocks audio capture. Try another browser (Firefox, Huawei Browser), or turn *Game audio* off and let the mics pick up the speaker. |
| Only `mic.wav` but you used two mics | Receiver is in Mono (M) mode. Switch it to Stereo (S). Or set *Mic tracks → Always 2 tracks*. |
| You get `mic.wav` + `mic_backup.wav` | Receiver is in Mono Safety Track (Ms) mode. Use `mic.wav`, and the quieter backup only where `mic.wav` clips. |
| Recording stops by itself | Huawei battery settings (see section 2). |
| No camera video | Another app was using the camera, or permission is off. See notes in `session.txt`. |

## AI tools used (disclosure)

DuoCap was built with **Claude Code** (Anthropic's Claude), an AI coding assistant. The author
described the problem and requirements. Claude wrote the Kotlin source, the Android/Gradle
project setup and this documentation, researched the DJI Mic Mini's recording modes, and set up
the command-line build tools. The author built and installed each version on their own phone
(Huawei P30 lite, Android 10), tested it with their own DJI Mic Mini, and directed changes based
on those tests (for example, making "nothing on screen" the default).

The finished app does **not** run any AI model or call any AI API. Mic detection, encoder
selection and sync are rule-based.

## Credits

- Android SDK and AndroidX libraries (core-ktx, appcompat), Google, Apache License 2.0
- Material Components for Android, Google, Apache License 2.0
- Gradle build tool, Apache License 2.0
- Built for the [STEM2Connect AI Hackathon 2026](https://stem2connect-online-hackathon.devpost.com/), Education track

## How it works (for developers)

- `RecorderService`: foreground service (types mediaProjection | camera | microphone) that owns
  the session while another app is in front.
- `capture/RecordingSession`: starts every stream, waits ~0.8 s for things to settle, then sets a
  shared start time **T0**. Data before T0 is dropped; video starts at the first key frame after
  T0; WAVs are padded or trimmed to start exactly at T0.
- Screen: `MediaProjection` → `VirtualDisplay` → H.264 `VideoEncoder` (repeats frames on static
  screens for a steady frame rate). Game audio: `AudioPlaybackCapture` → `AacEncoder`, same MP4.
- Camera: Camera2 front camera → its own encoder (+ optional `TextureView` preview in the overlay).
- Mics: one stereo `AudioRecord` on the USB device, split into one mono WAV per channel by
  `MicSink`, which also decides at the end whether the second channel is empty, a duplicate
  (Mono mode) or a safety copy.
- Files are written straight into MediaStore (`Download/DuoCap/...`), with no copying at the end.
