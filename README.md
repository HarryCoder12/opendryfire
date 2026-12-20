# OpenDryFire

**Laser dry-fire training on your phone, free and open source (GPL-3.0-or-later).**

Put a printed paper target on the wall and your Android phone on a stand. Dry-fire with a laser trainer cartridge or
a laser training pistol (e.g. YMtech, SIRT-style red or green pulse lasers). OpenDryFire uses the camera to see
every laser hit and draws it on the target. It scores and times each shot and runs timed drills with beeps, the way
a shot timer does. Click confirmation is optional: the microphone listens for the trigger click to confirm each
shot and to catch shots that missed the paper.

There are no accounts and no ads. The app has **no internet permission**, so nothing leaves the phone unless you
share an export yourself.

## What it does

| Area | Features |
|---|---|
| Shot detection | Finds short laser pulses (≥ ~5 ms) at up to 60 fps (240 fps planned). Works on white paper **and on the black aiming area**: thresholds follow the local background and the dot's colour. Uses a fixed exposure plan, filters shadows, lighting changes and blinking lights, and estimates each shot's onset time with sub-frame accuracy. |
| Target registration | **Automatic:** the app finds the 4 black corner dots printed on our targets, or 4 black dots you drew around any target, on the live picture; you only confirm. It works in dim or uneven light and with your shadow on the target. Manual taps (snapping onto dots or sheet corners) remain as a fallback. A homography maps camera pixels to real millimetres. Small shifts of the phone are followed; a large move pauses the drill and asks you to find the target again. |
| Targets | Your own target with 4 drawn dots (enter the dot spacing; the bull is found automatically). Built-in printable targets (bullseye, ISSF 10 m air pistol, practical/IPSC-style, any sheet of paper). Print them from the app through the system print dialog, or share them as a PDF or 300 dpi PNG (e.g. with Signal to a computer) and print there at actual size. They can be scaled down to simulate a longer distance. A 100 mm bar lets you check the print scale. |
| Drills / timer | Free practice with groups, timed strings with a random start, a par drill, the Bill drill, draw to first shot and precision. Beeps use the phone speaker; the app warns about Bluetooth latency. Volume keys start and stop strings. The app shows splits, first-shot time and hit factor. |
| Click confirmation (optional) | An on-device detector for the trigger click (2.5 kHz high-pass, transient shape test). It learns the audio↔camera offset and marks shots as *heard*. With *Count only shots with a click* (on by default) a spot counts only when its click is heard, which removes false shots from hands or sleeves in front of the target; shots then appear about 0.5 s later. A click with no dot is offered as a *possible miss*. It is designed for noisy rooms and longer distances. Audio is analysed in 10 ms blocks in memory and is **never stored**. |
| Analysis | Score, group size (extreme spread in mm and in angle at your distance), group centre, per-string results, and a shot editor (tap a shot to delete or restore it). Sessions are kept in History. You can export a session as CSV through the share sheet. |
| Laser profiler | Measures your laser's colour and pulse length once and checks compatibility with the camera speed. |
| Calibration | 3 test shots (one on the black) before each session tune sensitivity to your laser, paper and light. |
| Battery | Battery saver (30 fps cap). No camera picture while shooting unless you turn it on (the rendered target is shown instead). The screen stays on only during a session. |
| Range layout | A large-text layout to read from a few metres away. Dark and light theme. |
| Debug recording (temporary) | Off by default. Records the camera picture and the microphone to Movies/OpenDryFire (gallery) plus an event log in Download/OpenDryFire, for bug reports. Android 10+, no storage permission. Will be removed after the field tests. |

Simplifications compared with the full spec in [`docs/`](docs/): the preview is rendered in greyscale from the
detection stream (one camera stream saves battery). Video of shots is not stored; only a 10 s debug clip can be
recorded on request. Custom target import is not in the UI yet.

## Requirements

**Phone:** Android 8.0 (API 26) or newer with a back camera. 60 fps capture and the Camera2 manual-sensor capability
are recommended. It was developed and tested on a **Pixel 8a**; for other phones see
[`docs/DEVICE_PORTING.md`](docs/DEVICE_PORTING.md).

**Laser:** a pulse-mode red or green dry-fire laser (one short flash per trigger pull). Continuous lasers are not
supported.

**To build:**

- JDK 21 (17+ works for the Android Gradle Plugin). No system install is needed; any JDK directory works with `JAVA_HOME`.
- Android SDK with `platforms;android-37` and `build-tools` (the Gradle plugin downloads missing build-tools when the
  licences are accepted). Set `ANDROID_HOME` or create `local.properties` with `sdk.dir=/path/to/sdk`.
- Internet access for the first Gradle run (dependencies from Google Maven and Maven Central).
- Linux, macOS or Windows. No emulator is needed; the tests run on the JVM.

Versions: Gradle 9.9 (wrapper), AGP 9.5, Kotlin 2.4, Jetpack Compose (Material 3), Room, DataStore,
compileSdk/targetSdk 37, minSdk 26.

### Setting up the SDK without root (example, Linux)

```bash
mkdir -p ~/odf-toolchain && cd ~/odf-toolchain
# JDK 21 (e.g. Eclipse Temurin), unpacked to ~/odf-toolchain/jdk
# Android command-line tools, unpacked to ~/odf-toolchain/android-sdk/cmdline-tools/latest
export JAVA_HOME=~/odf-toolchain/jdk ANDROID_HOME=~/odf-toolchain/android-sdk
yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses
$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-37" "build-tools;37.0.0" "platform-tools"
```

## Build

```bash
export JAVA_HOME=~/odf-toolchain/jdk ANDROID_HOME=~/odf-toolchain/android-sdk

./gradlew :app:assembleDebug       # app/build/outputs/apk/debug/app-debug.apk     (~14 MB, debuggable)
./gradlew :app:assembleRelease     # app/build/outputs/apk/release/app-release.apk (~1.8 MB, R8-minified)
```

Install with `adb install -r app/build/outputs/apk/release/app-release.apk`, or copy the APK to the phone and open it
(allow "install unknown apps" for your file manager).

### Release signing

Without a keystore, the release APK is signed with the local **debug key**. That is fine for personal use, but
updates must then come from the same machine. For a real release, create a keystore (`keytool -genkeypair …`), add a
`signingConfigs.release` entry to `app/build.gradle.kts` that reads its passwords from environment variables, and keep
`*.jks` out of git (it is in `.gitignore`).

## Tests and checks

```bash
./gradlew :core:test               # detection, audio clicks, geometry, scoring, drills (pure Kotlin, synthetic scenes)
./gradlew :app:testDebugUnitTest   # Robolectric UI smoke tests: every screen renders/navigates, history, shot editor
./gradlew :app:lintRelease         # Android lint (security checks are errors)
./gradlew :app:verifyPermissions   # fails if the merged manifest asks for anything beyond CAMERA, RECORD_AUDIO, VIBRATE
```

`assembleRelease` runs `verifyPermissions` automatically.

### Testing the detector on real recordings

The detector is plain Kotlin (`:core`). A command-line tool runs it on recordings:

```bash
# 1. Convert a phone video to the .odfclip format (Python 3 + OpenCV: pip install opencv-python)
python3 tools/video_to_odfclip.py PXL_….mp4 clip.odfclip --fps 120 --roi 560,560,480,520 --sensor-orientation
# 2. Run the detector / profiler / click fusion / the synthetic benchmark
./gradlew -q :tools:detector-cli:run --args="run $PWD/clip.odfclip"
./gradlew -q :tools:detector-cli:run --args="profile $PWD/clip.odfclip"
./gradlew -q :tools:detector-cli:run --args="fuse $PWD/clip.odfclip $PWD/audio.wav --audio-speed 4"
./gradlew -q :tools:detector-cli:run --args="bench"
# Automatic registration on photos, and the movement monitor on a clip
./gradlew -q :tools:detector-cli:run --args="dots $PWD/photo.jpg"
./gradlew -q :tools:detector-cli:run --args="dotsbench $PWD/photos $PWD/truth.txt"
./gradlew -q :tools:detector-cli:run --args="track $PWD/clip.odfclip x,y x,y x,y x,y"
```

Phone videos carry a rotation flag, but the app sees the sensor (unrotated) image. Use `--sensor-orientation` with
`video_to_odfclip.py` so the ROI and coordinates match what the app sees. Debug recordings from the app are already in
sensor orientation with a rotation flag, so the same applies.

Slow-motion files often report their playback fps; pass the real capture rate with `--fps` (Pixel videos store it as
`com.android.capture.fps`). Frame times come from the video itself divided by the slow-motion factor, because phone
videos skip frames now and then. Use the same factor for `fuse --audio-speed`. `run`/`fuse --decimate 4` keep every 4th
frame, so a 120 fps clip moves like the app's 30 fps stream (good for false-shot checks; short pulses are then missed
more often than in the app, which exposes longer). The app can also record a
10 s debug clip of the target area (session menu → *Record 10 s debug clip*) and share it as a `.odfclip` file.
Raw recordings go in `corpus/raw/`, which is git-ignored because videos show your room.

## Privacy and security

- Permissions: **CAMERA**; **RECORD_AUDIO**, asked for only when you turn on click confirmation; **VIBRATE**.
  There is no internet, storage, location or notification permission, and a build check enforces this.
- Camera frames and audio are processed in memory and discarded. Nothing is uploaded, and there is no analytics or crash reporting.
- Backups and device transfer are disabled (`allowBackup=false` plus data-extraction rules). Data is the app's
  private database.
- Exports (CSV, target PDF/PNG, debug clip) are written only to the app's `cache/exports/` folder and deleted after
  24 hours. They are shared through a non-exported FileProvider with a one-time read grant, only when you tap Share.
  CSV cells are guarded against formula injection.
- The camera and microphone are released as soon as the app goes to the background, and the drill is paused.

**Safety:** dry fire only. Check that the firearm is unloaded, keep live ammunition out of the room and use a safe backstop.
The app shows these rules on first start (Help → Safety rules).

## Project layout

```
core/                 pure Kotlin/JVM library: detection, audio, geometry, targets, scoring, drills (no Android)
app/                  Android app: Camera2, audio, Room/DataStore, Compose UI
tools/detector-cli/   JVM CLI that runs :core on recorded clips
tools/video_to_odfclip.py   video → .odfclip converter
docs/                 requirements, scenarios, implementation plan, UI spec, code structure, device porting notes
```

See [`AGENTS.md`](AGENTS.md) for a file-by-file map (also useful for human contributors).

## Prior art and inspiration

OpenDryFire is a new implementation. It does not copy code from these projects, but learned a lot from them:

- **ShootOFF**: <https://github.com/phrack/ShootOFF> (Java, GPL-3.0). The most complete open-source laser trainer
  (desktop + webcam). Its shot detection, perspective handling and exercise plugins were the main reference.
- **HomeLESS**: <https://github.com/laabicz/HomeLESS> (Processing, GPL-2.0+). Home Laser Shooting Simulator,
  a hit analyzer for paper targets (University of Defence, Brno).
- **python-laser-tracker**: <https://github.com/bradmontgomery/python-laser-tracker> (MIT). A minimal OpenCV
  laser-dot tracker.
- **detect-a-laser-pointer**: <https://github.com/msc0v0/detect-a-laser-pointer_winter-hack>
- Paper: *Image Processing for Laser Impact Detection in Shooting Simulators*:
  <https://www.redalyc.org/journal/3442/344281653008/344281653008.pdf>
- Commercial apps that set user expectations: LaserHIT, Mantis Laser Academy, LASR and Strikeman (see
  [`docs/REQUIREMENTS.md`](docs/REQUIREMENTS.md) §1 and §10).

## License

GPL-3.0-or-later, see [LICENSE](LICENSE). Every source file carries an SPDX header.
