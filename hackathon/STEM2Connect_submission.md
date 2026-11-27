# DuoCap: STEM2Connect AI Hackathon 2026 submission kit

**Deadline: November 29, 2026, 11:59 PM EST** on Devpost:
https://stem2connect-online-hackathon.devpost.com/

Checklist (from the official rules):

- [ ] Public GitHub repository with source code + README (what it does, how to run it, which AI tools were used). The README in this repo already covers all three.
- [ ] Demo video, **6 minutes or less**, on YouTube or Vimeo (public or unlisted), showing the app working, not just slides. A script is in [`demo_video_script.md`](demo_video_script.md).
- [ ] Devpost project form: problem, how it solves it, how AI was used, what you learned, what's next. Text is drafted below.
- [ ] Track: **Education** (put it in the additional-details question or the description).
- [ ] Disclosure of anything built before the hackathon (see "Built during the hackathon" below).
- [ ] Every team member joined the submission on Devpost.
- [ ] Optional: STEM2Connect registration form, live Demo Day on December 1 (EST).

Lines marked **✏️ YOU** must be written in your own words. Judges score "Learning and Growth"
(20%) on what *you* learned, so it can't be ghost-written.

---

## Project name

**DuoCap: screen, face and every voice recorded on separate tracks, from one Android phone**

## Tagline (one line)

Record a phone screen with its sound, the front camera, and two wireless mics, each as its own
synced file, ready to edit. No PC or capture card needed.

## Track

Education

---

## The problem

Making a good tutorial, lesson walkthrough or tutoring recording on a phone is surprisingly
hard. You usually want three things at once:

1. **The screen**, with the app's or game's own sound,
2. **Your face** (people learn better from a presenter they can see), and
3. **Clean voice audio**, ideally a separate track for each person when a tutor and a student,
   or two co-hosts, each wear a mic.

Android's built-in recorder captures the screen only, with mixed audio. "Face-cam" recorder
apps burn the camera bubble into the screen video, so it can't be moved or resized later, and
they mix every microphone into one track, so one person's noise or volume can't be fixed
without affecting the other. Android also normally lets only one app use the microphone or
camera at a time, so you can't just run a camera app next to a screen recorder.

Students and teachers who make study content, tutorials, explainer videos or recorded tutoring
sessions on the phone they already own end up with recordings that are hard to edit, or they
need a PC and a capture setup they don't have.

## What DuoCap does

DuoCap is an Android app (Android 10+). Press **Start**, use any app (DuoCap can open the
lesson website for you), and press **Stop** from the notification. You get one folder per
session:

| File | Contents |
|---|---|
| `screen.mp4` | The screen with the app's own sound (via Android 10 playback capture) |
| `camera.mp4` | The front camera, as a separate video |
| `mic1.wav`, `mic2.wav` | One track per wireless mic (DJI receiver in stereo mode) |
| `session.txt` | Settings, notes and sync offsets |

All files start at the same instant (a shared session clock), so in any editor (DaVinci Resolve,
CapCut, Premiere) you drop them on the timeline and they line up.

Key design choices:

- **Works with 1 or 2 mics with no setup.** When you stop, DuoCap analyses both channels and
  saves the right files: two tracks for two mics, one `mic.wav` if only one mic had sound or
  the receiver is in mono mode, and `mic.wav` + `mic_backup.wav` if the receiver is in
  "safety track" mode (a quieter backup copy). No errors, no empty tracks.
- **Clean screen by default.** Nothing is drawn over the lesson or game, so the screen video
  is clean and the camera can be placed anywhere when editing. (Optional on-screen stop
  button or live camera preview.)
- **Live level meters** before and during recording, so you know each mic works before you start.
- **Adapts to the phone.** Picks screen sizes and frame rates the phone's video encoder actually
  supports; tested on a 2019 mid-range phone (Huawei P30 lite).
- **Fails gracefully.** If a part can't record (no front camera, the receiver is unplugged, an app
  blocks audio capture), the other files are still saved and `session.txt` explains what happened.

## How we used AI

**AI during development (disclosed):** DuoCap was built with **Claude Code (Anthropic's Claude,
an AI coding assistant)**. I described the problem and requirements (record screen + game audio +
front camera + two DJI mics on separate tracks; no error with one mic; nothing on screen), and
Claude wrote the Kotlin code, the Android project setup and the documentation, researched the DJI
Mic Mini's recording modes, and set up the build tools. I installed and tested each build on my
own phone with my own microphones and directed the changes. For example, after the first test
I asked for the floating camera bubble to be removed so the screen recording stays clean, and
that became the default.

✏️ YOU: add 2–3 sentences on what you checked yourself (e.g. "I verified that mic1/mic2 really
were separate by talking into one mic at a time", "I compared the sync in DaVinci") and anything
you asked Claude to change after testing.

**AI in the finished app:** the current version has no AI model running inside it. Its smart
behaviour (detecting one mic vs. two vs. a safety track, choosing encoder settings, keeping
streams in sync) is rule-based signal analysis. The most natural AI feature to add next is
automatic per-speaker subtitles (see "What's next").

## How it works (technical)

- A **foreground service** keeps recording while another app is in front.
- **Screen:** MediaProjection → VirtualDisplay → hardware H.264 encoder. **App/game audio:**
  AudioPlaybackCapture → AAC, muxed into the same MP4.
- **Camera:** Camera2 front camera → its own H.264 encoder → `camera.mp4`.
- **Mics:** one stereo AudioRecord on the USB receiver, split per channel into WAV files. At the
  end, channel energy, peak level and the correlation between channels decide whether there were
  two mics, one mic, mono mode or safety-track mode.
- **Sync:** every stream runs first, then a shared start time "T0" is set. Video starts at the first
  key frame after T0 (camera timestamps are converted to the same clock), and WAVs are padded or
  trimmed to start exactly at T0.
- Files are written straight to `Download/DuoCap/<date_time>/` through MediaStore.

## Built during the hackathon (disclosure)

DuoCap is a **new project**. All code, design and documentation were created during the
STEM2Connect build period (November 27, 2026). Nothing existed before the hackathon. Third-party
pieces: Android SDK and AndroidX / Material Components libraries (credited in the README),
and Claude Code as the AI coding assistant (disclosed above).

## Testing / does it work?

✏️ YOU: fill this table from your own tests (judges score Functionality on what you show).

| Test | Expected | Result |
|---|---|---|
| 2 mics, receiver in Stereo, playing Rare on cuisigo.ca in Chrome | screen.mp4 with game sound, camera.mp4, mic1.wav, mic2.wav, all in sync | ✏️ |
| Only 1 mic connected | single mic.wav, no error | ✏️ |
| No receiver plugged in | records the phone mic, note in session.txt | ✏️ |
| Repeat the first test | same result | ✏️ |
| 10+ minute recording | no stop, files open in the editor | ✏️ |

## What I learned

✏️ YOU: write this yourself. Ideas to reflect on: how Android limits which apps can use the
camera/mic in the background, how audio channels and sync work, what it was like to direct an
AI coding assistant and test its code on real hardware, what surprised you, and what you'd do
differently.

## Challenges

- Android lets only one app hold the microphone, so DuoCap had to own every stream itself
  instead of combining existing apps.
- Keeping four independent streams in sync: the camera and the audio hardware can use different
  clocks, so everything is converted to one clock and started together.
- Handling every receiver mode (stereo, mono, safety track, one transmitter off) without asking
  the user anything.
- ✏️ YOU: anything you ran into while testing.

## What's next

- **AI subtitles per speaker:** because each person has their own mic track, a speech-to-text
  model (e.g. Whisper) can make accurate captions that are already labelled by speaker, which
  helps accessibility and makes lessons searchable.
- Auto-generated "picture-in-picture" export (screen + camera + mixed audio in one file) for
  people who don't edit.
- Support more USB and Bluetooth microphones, and a Quick Settings tile to start or stop.

## Built with

Kotlin · Android SDK (MediaProjection, AudioPlaybackCapture, Camera2, MediaCodec, MediaMuxer,
AudioRecord, MediaStore) · AndroidX · Material Components · Gradle · Claude Code (AI coding assistant)

## Links

- GitHub: ✏️ YOU: paste the public repo URL
- Demo video: ✏️ YOU: paste the YouTube/Vimeo URL
