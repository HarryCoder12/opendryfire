# AGENTS.md: map of OpenDryFire for coding agents (and humans)

Read this first. It tells you where things live, how to build and test, and which rules to keep.

## Toolchain

```bash
export JAVA_HOME=~/odf-toolchain/jdk ANDROID_HOME=~/odf-toolchain/android-sdk   # always, in every shell
./gradlew :core:test                    # fast (~1 min). Run after any :core change.
./gradlew :app:testDebugUnitTest        # Robolectric UI smoke tests (app/src/test/.../AppSmokeTest.kt)
./gradlew :app:lintRelease :app:assembleRelease :app:assembleDebug   # release also runs verifyPermissions
```

- There is no emulator (no KVM). UI behaviour is verified with Robolectric and Compose UI tests. The camera does not exist there, so the "no camera" path is tested.
- Do not use `sudo`. The JDK and SDK live in `~/odf-toolchain/`.
- `corpus/raw/` holds real phone videos. It is git-ignored for privacy; never commit it.

## Modules

| Path | What | Android? |
|---|---|---|
| `core/` | All algorithms. Pure Kotlin, unit-tested with synthetic data. **Put new logic here when it can live here.** | no |
| `app/` | Android shell: Camera2, AudioTrack/AudioRecord, Room, DataStore, Compose UI | yes |
| `tools/detector-cli/` | Runs `:core` on `.odfclip` recordings and photos: `run`, `profile`, `fuse`, `bench`, `track`, `dots`, `dotsbench` | no |
| `tools/video_to_odfclip.py` | mp4 → `.odfclip` (OpenCV). Use `--fps` for slow-motion files. Frame times come from the video's own timestamps (phones skip frames; counting frames shifted vid4's clock by 0.2 s). | – |
| `docs/` | The spec (see below). Decisions are numbered (D*, T*, R*, U*, N*, US-*). Cite them in code comments. | – |

## `core/src/main/kotlin/io/github/opendryfire/core/`

| Package / file | Contents |
|---|---|
| `detect/ShotDetector.kt` | **The laser detector.** It works on a ROI per frame and keeps a slow luma background `bg` and V-chroma background `bgV` (a quarter of the rows is updated per frame; the scan compares each pixel with a precomputed `limit`, so call `updateLimit` whenever `bg`, `noise` or a mask changes). The threshold is local: `T = clamp(tAbs·(bg+10)/70, tAbsDark, tAbs)` and ≥ 6·noise, so dots on black paper count. The colour gate is a V rise over `bgV`. Candidates are clustered into tracks, and fragments of one dot in the same frame merge. It estimates sub-frame onset time with rolling-shutter correction and masks blinkers and static lights. It emits `DetectorEvent`s. Motion guard (D16d): a spot whose surrounding ring changed by > 15 % of its rise is a hand/sleeve, not a laser; > 2 new spots per frame are noise; nothing counts while the ROI is < 25 % of its usual brightness. D16e: the same ring test on colour (hand over black print), and a busy guard (≥ 4 rejected spots in 0.3 s). |
| `detect/Profiles.kt` | `DetectorConfig` (all thresholds; defaults tuned on real Pixel 8a footage), `LaserProfile`, `Calibration`, `DetectorConfig.from(profile, plan, calibration)`, `.sensitive()` |
| `detect/Profiler.kt` | `PulseProfiler` (red and green colour-gated detectors; picks the colour that sees more pulses) and `SensitivityCalibrator` (3 test shots → `Calibration`; shots on black are normalised by background) |
| `detect/ExposurePlanner.kt` | Stream/fps choice, manual exposure/ISO plan, mains-flicker handling, `verdict()` (laser compatibility) |
| `detect/Vision.kt` | `MarkerSnapper` (tap → snap onto a printed corner dot, an old ArUco square or a sheet corner), `MovementMonitor`/`MovementReference`: NCC patch tracking, returns `Stable` / `Drift(points)` (followed, sub-pixel) / `Occluded` (shadow, hand) / `Moved` (only at the search edge or most points lost twice) |
| `detect/DotFinder.kt` | Automatic registration (T12): dark compact blobs via a multi-scale closing ratio `1 − luma/closing` (shadow-invariant), noise-relative thresholds, paper-ring test, then the best convex quad. Real-photo bench: `detector-cli dotsbench corpus/raw/photos2/target2 corpus/raw/photos2/truth.txt` (expect 108/108) |
| `detect/AutoRegistration.kt` | Orders found points TL,TR,BR,BL as the user sees them, turns the dot spacing to match the picture, finds the bull between the dots |
| `detect/FrameSpeed.kt` | `FrameSpeedMeter` (pictures analysed vs taken, work per picture) and `SlowCameraGuard` (warn below 70 % of the planned fps for 3 s; D2) |
| `detect/Frames.kt` | `FrameView` interface (luma rows + V rows), `FrameMeta`, `ArrayFrame` |
| `audio/ClickDetector.kt` | Trigger-click detector (D18): 2.5 kHz high-pass, 1 ms RMS blocks, log noise floor; onset SNR ≥ 6 and a 3× rise; decay ≤ 80 ms; high-band share ≥ 0.35. `ClickEvent.before` = how loud the 0.3 s before it was (slide noise, D18c) |
| `audio/ShotAudioFusion.kt` | Matches clicks to camera shots. It learns the audio↔camera offset (median ± MAD) and emits `AudioVerdict` (Heard / NotHeard / HeardNotSeen). It ignores the app's own beeps (`onSelfSound`). Every shot gets a verdict in onset order (`NotHeard.expected` says whether clicks are reliable yet), so the session can hold shots for D18b. |
| `geometry/Geometry.kt` | `Homography` (DLT), `SetupQuality` (px/mm, view angle), `GroupStats` |
| `target/` | `TargetDefinition` (drawing ops, zones, markers, sheet), `BuiltInTargets` (printed targets carry 4 solid 14 mm corner dots at fixed sheet positions; `RegistrationKind.MARKERS`), `Scoring.kt` (`Scorers.forTarget`), `TargetPlacement` (sheet mm ↔ real mm at print scale), `TargetJson` |
| `drill/` | `DrillDefinition`/`BuiltInDrills`. `DrillReducer` is a pure state machine `(state, event) → (state, effects)`: beeps, ticks, string results, false starts, par. |
| `clip/OdfClip.kt` | `.odfclip` reader/writer (header JSON + zlib luma/V ROI frames) |
| `sim/` | `SyntheticScene` (paper, black discs, shadows, pulses, noise) and `SyntheticAudio` (clicks, speech, beeps, thumps). Tests and `bench` use them. |
| `common/Common.kt` | `Vec2`, `IntRect`, `SeededRandom`, small math |

Tests are in `core/src/test/.../` (`DetectorTest`, `AudioTest`, `GeometryTest`, `TargetTest`, `DrillReducerTest`, `PlannerAndVisionTest`, `DotFinderTest`, `PrintedTargetTest`: the real built-in sheets rasterised and found).

## `app/src/main/kotlin/io/github/opendryfire/`

| File | Contents |
|---|---|
| `AppContainer.kt` | Manual DI: db, settings, sessions, clocks, cameras, hardware-key flow (`captureVolumeKeys`). `Context.container`. |
| `MainActivity.kt` | Volume-key capture, `Routes`, `OdfNavHost` (Compose Navigation), theme from settings |
| `camera/Camera.kt` | `AndroidClocks` (everything is CLOCK_BOOTTIME ns), `CameraRepository` (capabilities), `CameraController`. The controller uses one YUV ImageReader on its own HandlerThread; frames go synchronously to a sink and close right after, so **copy what you keep**. It has two capture modes, `Auto` and `Detection(plan)`. `ImageFrameView` honours row and pixel strides. |
| `audio/Audio.kt` | `TimerAudio` (ramped beeps; `play()` returns the real output BOOTTIME), `Haptics`, `MicClickSource` (AudioRecord UNPROCESSED / VOICE_RECOGNITION → `ClickDetector`) |
| `debug/DebugRecorder.kt` | TEMPORARY (US-41): H.264 from a second camera output + AAC from the app's mic → MediaStore Movies/OpenDryFire, event log → Download/OpenDryFire. Remove this file and its guarded calls to drop the feature. |
| `session/SessionController.kt` | **The live session ViewModel.** FRAMING runs `DotFinder` about once a second on a background core (`autoBusy`) and offers "Use this target"; movement is checked on the camera thread in CHECKS and LIVE, `Drift` updates the homography (`followDrift`). Phases: STARTING → FRAMING → MARKING → CHECKS → LIVE → FINISHED/ERROR. Threads: `onFrame` runs on the camera thread (detection, preview, movement, clip). Every state change runs on the single `odf-session` thread (`scope`). The UI only reads `state`. It handles DB writes, drill dispatch, mic fusion, quick start and lifecycle (camera and mic released in the background). D18b ("Count only shots with a click"): `onShot` parks shots in `held` until the fusion verdict, then `acceptShot` or drop; the drill reducer gets `settleMs = 800` so string ends wait for them. |
| `data/Db.kt` | Room entities (Session, StringRun, Shot, Setup), DAOs, `SessionRepository` |
| `data/Settings.kt` | `AppSettings` and `SettingsRepository` (DataStore). **To add a setting:** add a field + key + read/write here, then a row in `SettingsScreens.kt`. |
| `render/TargetRenderer.kt` | Draws targets and their corner dots with android.graphics (screen, print, export). `TargetPrinter` handles the system print dialog; `TargetExporter` writes an A4 PDF or 300 dpi PNG (with a pHYs chunk) into `cache/exports/` for the share sheet. Robolectric has no PDF backend, so JVM tests cover the PNG only. |
| `ui/theme/` | `OdfIcons` (custom stroke icons; no material-icons-extended, to keep the APK small), `Theme.kt` (colours, Okabe–Ito shot colours) |
| `ui/components/Components.kt` | `TargetView` (rendered target with hits), `StatTile`, `ActionCard`, `TopBar`, `ChecklistRowView` |
| `ui/screens/` | `HomeScreens.kt` (onboarding/safety, home, new session, history, targets, drills, help), `SessionScreen.kt` (framing, marking, checks, live, range layout), `SummaryScreen.kt` (stats, shot editor, CSV export), `SettingsScreens.kt` (settings + diagnostics), `ProfilerScreen.kt` |

Resources: `res/drawable/ic_launcher_*.xml` (adaptive and monochrome launcher icon), `res/xml/` (FileProvider paths =
`cache/exports/` only, no-backup rules, no-cleartext network config).

## Docs (`docs/`)

| File | Use it for |
|---|---|
| `REQUIREMENTS.md` | What and why: numbered requirements, decisions table, prior art (§10), measured pulse data |
| `USER_SCENARIOS.md` | US-xx user flows; the acceptance view |
| `IMPLEMENTATION_PLAN.md` | Algorithms in detail: detection table §5, exposure §4, timing §3.3, audio §9.4, security §11 |
| `UI_SPEC.md` | Screens SCR-xx, texts, layouts |
| `CODE_STRUCTURE.md` | The intended class structure. The implementation is a simplified subset; when they differ, the code wins. |
| `DEVICE_PORTING.md` | Everything device-specific (audio offset, timestamps, strides, fps, OIS…) and the bring-up procedure for a new phone |

## Rules to keep

1. **Permissions:** only CAMERA, RECORD_AUDIO (opt-in) and VIBRATE. `verifyPermissions` in `app/build.gradle.kts`
   fails the build otherwise. Never add INTERNET; the manifest also strips common ones with `tools:node="remove"`.
2. Audio and frames are processed in memory and never stored, except a user-requested debug clip in `cache/exports/` and the opt-in temporary debug recording (US-41).
3. Do not block the camera thread. Do heavy or async work through `scope.launch` (session thread) and copy frames first.
4. One timebase: CLOCK_BOOTTIME ns everywhere (`AndroidClocks`).
5. Video orientation: phone videos carry a rotation flag; the app sees the unrotated sensor image. Convert with
   `video_to_odfclip.py --sensor-orientation` or ROIs and coordinates will not match (vid3 showed "0 shots" otherwise).
6. Detector changes: run `:core:test` and `detector-cli bench`. If you have the real clips in `corpus/raw`, convert
   and `fuse` them too. Expected: vid1 5/5, vid2 5/5 (`--audio-speed 4`), vid3 6/6 (`--audio-speed 8`), vid4 shots
   4/4 and vid4 no-shot clip 0 (`--fps 120`, `--audio-speed 4`), vid7 4/4 (60 fps, ROI 696,446,440,330 and 500,250,800,700), all heard, 0 false positives.
7. Keep the APK small: no new heavy libraries (CameraX, OpenCV, icon packs) without a strong reason. Release ≈ 1.8 MB.
8. Every source file starts with `// SPDX-License-Identifier: GPL-3.0-or-later`.
9. Write user-facing texts in plain, short English. Each screen offers a way back; there are no dead ends (the smoke tests check this).
