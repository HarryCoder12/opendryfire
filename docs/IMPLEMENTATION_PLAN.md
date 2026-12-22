# OpenDryFire — Implementation Plan

Status: v1.0 of the plan · 2026-11-09 · covers the **MVP (0.1)** in detail and v1.0 in outline.

| Document | Content |
|---|---|
| [REQUIREMENTS.md](REQUIREMENTS.md) | *What* the app does (IDs: D, T, S, R, A, H, U, N) |
| **IMPLEMENTATION_PLAN.md** (this) | *How*: stack, tools, detection algorithm, security, milestones |
| [CODE_STRUCTURE.md](CODE_STRUCTURE.md) | Modules, packages, classes and interfaces |
| [UI_SPEC.md](UI_SPEC.md) | Every screen and part of the UI (IDs: SCR-xx) |
| [USER_SCENARIOS.md](USER_SCENARIOS.md) | User scenarios incl. unexpected paths (IDs: US-xx) and how the implementation handles them |

---

## 1. Technology decisions

| Area | Decision | Why / rejected alternatives |
|---|---|---|
| Platform | Native Android, **Kotlin** | We need low-level Camera2: manual exposure, per-frame metadata, rolling-shutter skew, high-speed sessions. Flutter and React Native camera plugins don't expose these. |
| Min / target SDK | minSdk **26** (Android 8.0), compile/target = latest stable (36) | API 26 covers about 97 % of active devices and has every Camera2 feature we need. |
| UI | **Jetpack Compose + Material 3**, Navigation Compose (type-safe routes) | Modern, declarative and easy to test. The custom target view uses a Compose `Canvas`. |
| Camera | **Camera2 directly**, behind our own `CameraController` | CameraX hides per-frame `CaptureResult`, can't drive constrained high-speed sessions with our own surfaces, and makes manual exposure awkward. We need full control. |
| Image processing | **Pure Kotlin/JVM module** (`:core`), no OpenCV in the MVP | The same code runs on the phone and on a PC/CI over recorded clips (N8). The MVP algorithm (thresholds, blobs, 4-point homography) is small. NDK/C++ only if profiling shows > 4 ms per frame. OpenCV (or AprilTag) is evaluated in v1.0 for automatic ArUco detection (T3). |
| Async | Kotlin **coroutines + Flow**; a dedicated camera `HandlerThread` and a single-thread detection dispatcher | Frames are processed in order, off the main thread. |
| Persistence | **Room** (SQLite) for sessions and profiles; **DataStore** for settings; **JSON files** (kotlinx.serialization) for targets and drills | Targets and drills are data files (N9), so users can share them. |
| Serialization | **kotlinx.serialization** | No reflection, works with R8, safe parsing of untrusted files. |
| DI | **Manual DI** (`AppContainer`) | Few components; avoids annotation-processing complexity. Easy for contributors to follow. |
| Audio | `AudioTrack` (low-latency mode, generated PCM beeps) + `AudioTrack.getTimestamp()`; Android **TextToSpeech** for voice | No dependencies. The timestamps give us the real beep output time. |
| PDF / print | `android.graphics.pdf.PdfDocument` + `PrintManager` | Built into Android. One `TargetRenderer` draws on both the screen canvas and the PDF canvas. |
| Charts (v1.0) | Our own Compose Canvas charts (or Vico, Apache-2.0, if needed) | MVP has no charts. |
| Build | Gradle (Kotlin DSL), version catalog `gradle/libs.versions.toml`, Gradle wrapper, **dependency verification** (`gradle/verification-metadata.xml`) | Reproducible, supply-chain safe. |
| Quality | Android Lint (warnings as errors for security checks), ktlint, JUnit 5 (JVM modules), JUnit 4 + Compose UI test (instrumented) | |
| License | **GPL-3.0-or-later**, SPDX header in every source file | Decided in REQUIREMENTS §9. |
| Distribution | GitHub Releases (signed APK) → F-Droid (v1.0) | No proprietary dependencies (no Google Play Services, Firebase or ML Kit). |

## 2. Development environment

Everything is installed in user space. **No sudo is needed to build.**

| Tool | Where | Notes |
|---|---|---|
| JDK 21 (Temurin) | `~/odf-toolchain/jdk` | Used by Gradle/AGP. |
| Android SDK: cmdline-tools, platform-tools, platforms;android-36, build-tools | `~/odf-toolchain/android-sdk` | `ANDROID_HOME`. |
| Gradle | Project wrapper (`./gradlew`) | Bootstrap distribution in `~/odf-toolchain`. |
| Android Studio (optional) | User's choice | Recommended for UI work; not required. |
| ffmpeg (optional, sudo apt) | System | Lets `detector-cli` import ordinary phone videos (slow-motion recordings) into the corpus. |
| `android-sdk-platform-tools-common` (optional, sudo apt) | System | udev rules so `adb` can talk to a USB-connected phone. You can also install the APK by copying it to the phone. |

Environment: `export JAVA_HOME=~/odf-toolchain/jdk ANDROID_HOME=~/odf-toolchain/android-sdk`. A `local.properties` file with `sdk.dir` is created by the setup script and git-ignored.

## 3. Architecture

### 3.1 Layers and modules

```
```
┌──────────────────────────────── :app (Android) ────────────────────────────────┐
│ ui/ (Compose screens, ViewModels, navigation)   session/ (SessionController,   │
│ camera/ (Camera2, frames)  audio/ (beeps, TTS)  DrillRunner, ShotPipeline)     │
│ data/ (Room, DataStore, files, export)  render/ (TargetRenderer, PDF, print)   │
└───────────────────────────────────────┬────────────────────────────────────────┘
                                        │ depends on
┌───────────────────────────── :core (pure Kotlin/JVM) ──────────────────────────┐
│ common · geometry · target · detect · clip · sim · drill                       │
└───────────────────────────────────────┬────────────────────────────────────────┘
                                        │
                  :tools:detector-cli (JVM) — runs :core on recorded clips
```

Dependency rules:
- `:core` must **not** depend on Android (enforced by it being a plain JVM module). It is tested with JUnit on the JVM.
- Inside `:app`, the `ui` package talks to `session` and `data`, never to `camera` or `audio` directly. `session` orchestrates the hardware packages.
- Three modules on purpose: the important boundary (Android vs. pure logic) is enforced by the build. Finer modules can be split out later without API changes.

### 3.2 Live session data flow

```
Camera2 ImageReader (YUV_420_888, ROI-cropped reading)
   │  CameraFrame(planes, FrameMeta: sensorTs, exposure, frameDuration, skew, iso)
   ▼  single-thread "detect" dispatcher
ShotDetector.process(frame) ─► DetectorEvent (ShotStarted / ShotCompleted / LightingChanged / ...)
   │                         └─► MovementMonitor.check(frame) every ~500 ms ─► MovementStatus
   ▼
SessionController
   ├─ Homography.map(pixel) → print mm → TargetPlacement.printToReal → real mm
   ├─ Scorer.score(real mm, caliber) → ShotScore
   ├─ DrillRunner.onShot(ScoredShot)  (timer state, early/extra flags, splits)
   ├─ SessionRecorder.persist(shot)   (Room, immediately — N10)
   └─ UI StateFlow<SessionUiState>    (Compose renders TargetView + stats)
```

### 3.3 One timebase

All timestamps are **nanoseconds on `CLOCK_BOOTTIME`** (`SystemClock.elapsedRealtimeNanos()`):
- **Camera:** if `SENSOR_INFO_TIMESTAMP_SOURCE == REALTIME`, sensor timestamps are already on BOOTTIME. If it is `UNKNOWN`, `ClockSync` estimates the offset as the minimum over a window of (callback arrival time − sensor timestamp). The timer is then marked "approximate" (±1 frame plus an unknown constant), and the UI shows it.
- **Audio:** `AudioTimestamp.nanoTime` is on `CLOCK_MONOTONIC` (`System.nanoTime()`). `ClockSync` converts it with offset = `elapsedRealtimeNanos() − nanoTime()`, sampled back to back. The offset is re-sampled at every string start, because it changes if the device sleeps.

### 3.4 Threading

| Thread | Work |
|---|---|
| Main | Compose and the ViewModels' state collection only. |
| `camera` HandlerThread | Camera2 callbacks, `ImageReader.OnImageAvailable`. |
| `detect` single-thread dispatcher | `ShotDetector`, `MovementMonitor`, `PulseProfiler`. The `Image` is closed right after processing. `ImageReader.maxImages = 4`. If processing falls behind, the oldest frame is dropped and *counted*: dropped frames are visible in diagnostics and lower the detection guarantee. |
| `io` dispatcher | Room writes, file export, clip recording (bounded queue; the recorder drops frames rather than block detection). |
| Audio | AudioTrack in `MODE_STATIC` per beep; playback is scheduled from a coroutine. |

## 4. Camera subsystem (`:app` · `camera`)

### 4.1 Capability probe
`CameraRepository.listBackCameras()` returns a `CameraCapabilitiesInfo` for every back-facing camera, including the physical cameras of logical multi-cameras. It contains:
- hardware level and the `MANUAL_SENSOR` capability;
- AE fps ranges, exposure-time and ISO ranges;
- `CONTROL_ZOOM_RATIO_RANGE` (API 30+), otherwise max digital zoom;
- YUV stream sizes and minimum frame durations;
- constrained high-speed sizes and fps ranges;
- timestamp source, focal lengths, and whether `SENSOR_ROLLING_SHUTTER_SKEW` is reported.

The Diagnostics screen shows this as a **Device report**, and it can be exported for the compatibility list (N5).

### 4.2 Camera modes
| Mode | Used by | Configuration |
|---|---|---|
**One capture session for setup and shooting.** It has a preview surface plus a YUV `ImageReader` at the stream size chosen by `ExposurePlanner.chooseStream()` (§4.3). The registration still is a frame from **the same `ImageReader`**, so registration and detection use identical pixel coordinates. The modes differ only in the capture-request settings, so switching mode never reconfigures the session (fast Quick start).

| Mode | Used by | Request settings |
|---|---|---|
| **Framing** | Setup: framing, lens/zoom (SCR-05) | Continuous AF, auto exposure and AWB. The frames are not analyzed, except for a "phone moved" frame difference. |
| **Registration** | Setup: registration (SCR-06) | Like framing. "Freeze" copies the next `ImageReader` frame (a `StillFrame`), then AF and AWB are locked (`CONTROL_AF_TRIGGER_START` → locked state; `CONTROL_AWB_LOCK`). The AE result (exposure, ISO, mean luma) is kept as the `SceneBrightness` for §4.3. |
| **Detection** | Setup checks, live session | AF and AWB stay locked. Exposure comes from the `ExposurePlan`. The zoom ratio is unchanged from registration, because the homography depends on it. Every frame goes to the detector. |
| **Profiler** | Laser profiler (SCR-08) | Detection settings at the highest fps the camera offers in a normal session, with the profiler's short exposure (§6). Analyzed live. |
| **Profiler high-speed** (1.0, D14.2b) | Laser profiler | Constrained high-speed session (120/240 fps) to a `MediaCodec` encoder surface, with per-frame `CaptureResult`s logged, then decoded and analyzed. *Reason:* high-speed sessions accept only preview and encoder surfaces, not `ImageReader`. |

Frames are read with `acquireNextImage()` (every frame, in order). Dropped frames are detected by gaps in the sensor timestamp greater than 1.5·T, and counted.

### 4.3 Exposure planner (`ExposurePlanner`, in `:core` · `detect`, pure)
Two steps:
- `chooseStream(caps)` picks the stream size and fps before registration. It depends only on the capabilities: the highest fixed fps ≥ 30 whose YUV size is ≥ 1280×720, preferring 60 fps.
- `plan(caps, stream, profile, mains, brightness)` then picks the exposure and ISO.

Inputs: camera capabilities, laser profile (pulse length P_min, or a default of P_min = 10 ms when unknown), mains frequency (50/60 Hz from U10), and the scene brightness measured by auto exposure at registration (`SceneBrightness(aeExposureNs, aeIso, meanLuma)`).

Rules, in priority order:
1. **No blind gap:** the frame interval is T = 1/fps and the exposure is E. A pulse is always seen by every row if `P_min ≥ (T − E) + overlap_min`, with `overlap_min` = 2 ms (enough light for a detectable blob). `blindGap = max(0, T − E)`.
2. **Flicker:** if possible, E is a whole multiple of the flicker period: 10 ms at 50 Hz, 8.33 ms at 60 Hz (D8). Otherwise E ≥ 0.9·T, which still averages out most of the flicker.
3. **Brightness:** the ISO is chosen so the background paper sits at a mean luma of about 60 (range 40–90) out of 255. That is dark enough for the laser to dominate, and bright enough for movement checks (T11). Image brightness is proportional to E·ISO, so `ISO = aeIso · (aeExposureNs / E) · (60 / meanLuma)`, clamped to the ISO range. If even the minimum ISO is too bright, shorten E (accepting a blind gap that rule 1 must still cover) or warn "too bright". A red laser saturates the core of the dot; that is fine.
4. **Speed:** the fps comes from `chooseStream`. `plan` may lower it (60 → 30) only when rules 1–3 can't be met. The fps is lowered by changing the AE target fps range in the capture request, on the *same* stream size. So no session reconfiguration and no re-registration are needed.
5. **No manual sensor:** use AE → `CONTROL_AE_LOCK` after setting the minimum `CONTROL_AE_EXPOSURE_COMPENSATION`, read the real exposure back from `CaptureResult`, and evaluate rule 1 on that value.

Output is an `ExposurePlan(fps, streamWidth, streamHeight, exposureNs, iso, mode, blindGapNs, minDetectablePulseNs, warnings)`. Setup checks (SCR-07) and the profiler result (SCR-08) show `minDetectablePulseNs` against the measured pulse. That is the D14.9 compatibility verdict.

### 4.4 Region of interest
The ROI is the bounding box of the registered target in pixels, expanded by 50 % on each side (so misses near the target are recorded with a position, S6) and clipped to the frame. Only ROI rows and columns are read from the planes. The detection mask = ROI minus the user ignore zones (D6) minus the automatic masks (D16).

### 4.5 Lifecycle and interruptions
The `CameraController` is bound to the session screen's lifecycle. `onStop` closes the camera. Disconnection or error (another app took the camera, a call) emits `CameraEvent.Lost` → the session is marked interrupted (N10). On return: reopen with the saved `SetupSnapshot`, run a movement check (T11) against the reference patches, then resume or ask to re-register (US-16).

## 5. Shot detection pipeline (`:core` · `detect`)

Per frame, with the input being the Y plane plus the V (Cr) plane at half resolution, in the ROI only:

| # | Stage | Detail |
|---|---|---|
| 1 | **Background model** | Per-pixel exponential moving average of Y, `bg += (Y − bg)·α`, with α = 1 − exp(−T/τ) and τ = 1 s. It is *not updated* on candidate pixels, so the laser doesn't burn into the background. Per-pixel noise is estimated as an EMA of \|Y − bg\|. The half-resolution V (Cr) plane has its own background `bgV` with the same α (jumps > 24 are not learned). |
| 2 | **Candidates** | A pixel is a candidate if `Y − bg > max(T_local, k·noise)`, where `T_local = clamp(T_abs·(bg+10)/(L_ref+10), T_dark, T_abs)` with `L_ref` = 60 (the planned paper luma). On **black target areas** (bg ≈ 5) the dot is only 5–10 % as bright as on white paper, so the threshold drops to `T_dark` = 10; the per-pixel noise term keeps it safe. Defaults: T_abs = 25, k = 6. Thresholds come from calibration (D7) or the laser profile (D14.6). |
| 3 | **Global change guard** | If more than 2 % of the ROI pixels are candidates, or the mean ROI luma changes by more than 15 % from the previous frame → `LightingChanged`. Suppress shots for 500 ms and re-baseline fast (τ = 100 ms for 1 s) (D16 a). |
| 4 | **Blobs** | Sparse connected-component labelling (8-connected flood fill) over the candidate list only. Filters: area between `minArea` and `maxArea` (from the profile spot size scaled by px/mm, defaults 2–2000 px) and a fill ratio in the bounding box ≥ 0.3. The rolling-shutter band can make it non-round, so there is no roundness filter. |
| 5 | **Centroid and colour gate** | Intensity-weighted centroid of `(Y − bg)` (sub-pixel). Energy = Σ(Y − bg). Colour = the max **rise** of V over `bgV` in the blob's bbox + 2 px (red: `V − bgV`; green, v1.0: `bgV − V`). The blob is kept if colour ≥ `max(c_min, min(T_red, r·peakΔ))` with c_min = 4, T_red = 15, r = 0.15. The ratio term makes the gate scale with the dot's brightness, so dim dots on black ink and pulses split over two frames pass, while shadows and hand motion (colour rise ≈ 0) fail. |
| 6 | **Pulse tracker** (temporal) | Per blob track: `IDLE → ACTIVE` when a blob appears more than `minSeparationPx` (= 3·spot radius) away from active tracks. The first frame emits `ShotStarted` (provisional marker, latency ≈ 1 frame; D9). While the blob persists in consecutive frames, frames are merged into the track (energy-weighted centroid across frames, so a partial rolling-shutter band in the first or last frame is outweighed by full frames; D5). The track ends after `mergeGap` with no blob (default 1 frame; for multi-pulse lasers, from the profile) → `ShotCompleted(PixelShot)`. A cooldown of `P_max + 2T` follows at that spot (D4). |
| 7 | **Static and blinking lights** (D16 b, c) | A track that lasts longer than `max(3·P_max, 1 s)` is a *static light*: no shot (its provisional `ShotStarted` marker is withdrawn with `ShotCancelled`), `StaticLightMasked`, and the area is masked until it disappears. A spot (within 5 px) that produces 3 or more shots at a regular interval (±15 %) is a *blinker*: it is masked permanently for the session, and `BlinkerMasked(shotIds)` flags the earlier shots as suspect. |
| 8 | **Shot time** | Onset time = start of the exposure of the blob's centroid row in the first frame: `ts + (row + cropTop)/sensorRows · skew`. Uncertainty = ±E/2 around `onset + E/2`. With the D14.4 sub-frame refinement (v1.0), onset ≈ row exposure end − φ·E, where φ = first-frame energy / mean full-frame energy. |
| 9 | **Output** | `PixelShot(id, centroidPx, onsetNs, uncertaintyNs, durationNs, frames, peakLuma, areaPx, energy, confidence)`. Confidence ∈ [0, 1] comes from the contrast-to-noise ratio, a duration consistent with the profile, and its area. Shots with confidence < 0.5 are flagged `LOW_CONFIDENCE`. |

Then come the target geometry and scoring (§7, §8).

**Performance budget:** ≤ 4 ms per frame for a 0.5 MP ROI on a mid-range phone (≈ 2020 Snapdragon 7xx). Techniques:
- one pass over the Y plane comparing against the background in an `IntArray`;
- the V plane is read only for pixels that passed the luma test;
- no allocation per frame (preallocated buffers);
- if that isn't enough: row stride 2 for stage 1, and full resolution only near candidates.

**Parameters** live in `DetectorConfig` (a data class) and are built by `DetectorConfigFactory` from the `LaserProfile`, the `ExposurePlan`, the calibration and the region (mains frequency). Every value is logged into `.odfclip` headers so corpus replays are exact.

**Validation on real footage** (Pixel 8a, YMtech red, 30 fps, auto exposure, bright wall): 5/5 shots found, 0 false detections while the phone was on its stand; each shot was a single frame with Δ 35–83 and a colour rise of 14–28. Shadows from the shooter's body had a Δ of 25–45 but a colour rise ≤ 3. That is why colour is a rise over `bgV` and not `Cr − 128`.

**Sensitivity calibration** (D7, SCR-07 "laser test"): the user fires 3–5 shots, **at least one of them on a black part of the target** when the target has black areas. Record each shot's peak `Y − bg` normalised to a white background, and its peak colour rise, then set `T_abs = 0.4 · min(peak Y−bg)` (clamped 15–60) and `T_red = 0.4 · min(peak colour)` (clamped 6–60). During the test-shot step a second `ShotDetector` runs in parallel with halved thresholds (the *sensitive pass*). It is cheap, because there are few candidates. A shot seen only by the sensitive detector means "laser weak": the calibration then takes its lower peaks, or the user is told to dim the light or check the battery (US-12). No frame buffering is needed.

## 6. Laser profiler (`PulseProfiler`, D14)

1. Use the highest fps a normal session offers (MVP, D14.2; constrained high-speed in 1.0, D14.2b) with a fixed exposure E = 0.8·T and an ISO for a dark background. The short exposure leaves a known gap, and it *prevents saturation*, so the energy ratios (D14.4) stay meaningful.
2. The user fires N shots (default 10) at a wall or the target. Each shot is counted live ("Shot 4/10").
3. Each frame goes through the same background and blob stages (no pulse tracker). For each event, store the frames where the blob is visible and its energy per frame.
4. Per event: pulse length ≈ `count · T` (±T). Sub-frame (v1.0): onset/offset from the rows and energy fractions of the first and last frame.
5. Group events into shots. Gaps shorter than 3·T inside one event mean *multi-pulse* (record the gap). An event longer than 1 s means *continuous beam*.
6. Statistics: mean, min, max and SD of the pulse length, spot area, peak luma, and red hue range. Pulses that differ by more than 30 % from the median count as outliers. Too many outliers → "irregular pulses — check the battery".
7. Save a `LaserMeasurement` row, update the `LaserDevice` profile, and run `ExposurePlanner` with the new P_min for the compatibility verdict.

The result is labelled with its resolution (±T). At ≤ 60 fps it is labelled "coarse". Because E = 0.8·T, a pulse can start or end in the 0.2·T gap; the count therefore covers `[(k−1)·T, (k+1)·T]`, and the mean over 10 shots narrows it.

## 7. Target registration and geometry

- **Printed targets** carry four solid black dots (14 mm, since 0.4; T3) near the sheet corners at the former ArUco marker centres, found automatically by `DotFinder` like drawn dots and refined with `MarkerSnapper.snapMarker` (a solid disc is its own hole-filled centroid). Until 0.3 they carried four ArUco 4×4 markers (dictionary `4X4_50`, IDs 0–3, 12 mm), with known centers in mm (in the target JSON). The MVP registers them semi-automatically: the user taps near each marker, and `MarkerSnapper.snapMarker` searches a 60×60 px window. It applies a local Otsu threshold, takes the dark connected component nearest the tap, fills its holes row by row (the marker's white bits), and returns the centroid (sub-pixel). The marker bit patterns are the real ArUco `DICT_4X4_50` codes, so v1.0 can decode them. Markers must be tapped in a fixed order (TL, TR, BR, BL); the UI shows which one is next and where it sits on a mini sheet drawing.
- **Any sheet** (T9): the user taps the 4 sheet corners, with a loupe at 3×. `MarkerSnapper.snapCorner` thresholds the 60×60 window (Otsu) into paper and background and takes the extreme bright pixel in the corner's direction (e.g. the minimum x+y for top-left). If the contrast is too low, the raw tap is used. Sheet size comes from presets (A4 210×297, Letter 216×279) or is entered. An aim point is tapped optionally; otherwise the sheet center is used.
- **Homography:** 4-point DLT solved with an 8×8 Gaussian elimination with partial pivoting, mapping image px → print mm (`Homography.fromCorrespondences`). Its inverse is used for rendering the camera overlay. Lens distortion is ignored in the MVP; the error is documented as < 1 mm over a target in the central area of the frame. If the user places the target near the frame edge, setup advises moving it toward the center.
- **Quality checks (T10):** local scale = |∂(mm)/∂(px)| at the target center. Resolution in px/mm: ≥ 1.0 good, 0.5–1.0 fair (precision ~2 mm), < 0.5 poor (blocks scoring targets, allows any-sheet). View angle from the homography: > 50° gives a warning. Target fraction of the frame < 5 % gives a "zoom in" hint. The thresholds are constants in `SetupQuality`, tuned in milestone M2.
- **Print scale (T5, T8):** the markers are printed at fixed sheet positions, and the artwork is scaled by `printScale` around the aim point. `TargetPlacement.sheetToReal(p) = flipY(p − aim) / printScale`. A printer that shrinks the page ("fit to page") shrinks the markers and the artwork *together*, so the homography (built from the nominal marker positions) cancels it, and **scores stay correct**. Only physical quantities change: `physicalMm = real · printScale · scaleCorrection`, angle = `atan(physicalMm / actualDistance)`. `scaleCorrection` = measured bar length / 100, stored per printer name. Outside 0.9–1.1 the app advises reprinting at 100 % / actual size. For *any sheet* (T9), the user enters the physical size, so the correction is 1.
- **Movement (T11):** on entering detection mode, `MovementReference.capture()` stores 4 reference patches (32×32 px) around the registration points. They are saved in the `SetupSnapshot`, so Quick start can compare against them in a later session; NCC doesn't care about brightness differences. `MovementMonitor` computes the normalized cross-correlation with a ±6 px search every 500 ms. If any point moved more than 2 px, or NCC < 0.6 (occluded), it reports `Moved`. The session then pauses scoring: new shots are still recorded and flagged `AFTER_MOVEMENT`, and a banner asks the user to re-register. During an active blob (a laser in the patch), the check is skipped.

## 8. Scoring and analysis math (`:core` · `target`, `geometry`)

- **Coordinates:** real-target mm, origin at the aim point (the target center), +x right, +y **up** (the image y axis is flipped when mapping).
- **ISSF rings with line-touch (S1):** distance from the center d = |p| and hole radius r = caliber/2, both in real-target mm. Score = the highest ring whose outer radius R_k satisfies `d − r ≤ R_k`. Inner ten (X) if `d − r ≤ R_X`. The MVP shows integer rings + X. Decimal scoring (S2, v1.0) will be added as a per-target rule in the target JSON (data, not code).
- **IPSC zones (S3):** zone polygons in the target JSON. The best zone the hole touches wins (A=5; C=4/3 major/minor; D=2/1). A hit outside all zones but inside the ROI is a **miss (M)**. **Hit factor** = points / string time (first beep → last shot).
- **Group statistics (A1)**, for n ≥ 2 points:
  - MPI = mean point;
  - extreme spread = max pairwise distance (O(n²), fine for n ≤ 100);
  - mean radius = mean |p − MPI|;
  - SD x/y;
  - offset = MPI − aim.
  - Units: mm → angle with `θ = atan(x / distanceSim)`; MOA = θ·(60·180/π), MIL = θ·1000. "cm at your distance" is the default plain-language unit (U10).
- **Sight correction (A3, v1.0):** clicks = −offset_angle / click value, per axis, rounded to 0.5 clicks.

## 9. Timer, audio and drills

- **Beeps:** a 2.8 kHz sine with 5 ms raised-cosine ramps, 300 ms long, generated once into static `AudioTrack`s (`PERFORMANCE_MODE_LOW_LATENCY`, `USAGE_ALARM`, so silent and vibrate mode do not mute them) for the start, par and end beeps.
- **Real start time (R2):** after `play()`, poll `getTimestamp()` until the framePosition advances. Then `beepOutputNs = ts.nanoTime − (ts.framePosition − 0)/sampleRate·1e9`, converted to BOOTTIME (§3.3). If `getTimestamp()` doesn't advance within 200 ms (some devices or routes), fall back to the `play()` call time + an estimated latency (2 × `PROPERTY_OUTPUT_FRAMES_PER_BUFFER` / sample rate), and mark the timer as approximate.
- **Audio route (U9):** `AudioManager.getDevices(GET_DEVICES_OUTPUTS)` plus `AudioDeviceCallback`. A Bluetooth A2DP/LE output during a timed drill shows a warning with two options: "Use phone speaker" (`AudioTrack.setPreferredDevice(builtInSpeaker)`) or "Keep (timing ±0.2 s)". No Bluetooth permission is needed.
- **Voice:** `TextToSpeech` speaks "Make ready", "Standby" and results (A8, v1.0). Voice prompts never define timing; only the beep timestamp does.
- **Drill engine:** a pure reducer, `DrillReducer.reduce(state, event) → (state, effects)`. `DrillRunner` (in `:app`) feeds it with `Tick`, `ShotScored`, `BeepPlayed(actualNs)`, `UserCommand` and `SessionPaused`, and executes its effects: `PlayBeep(kind)`, `Speak(phrase)`, `ScheduleTick(atNs)`, `PersistString`. States: `Idle → MakeReady → Standby(randomDelay) → Running → StringDone → (next string | Finished)`, plus `Paused(reason)`.
  - Shots in `Standby` or `MakeReady` → `EARLY` flag. Drill policy decides: `IGNORE_AND_FLAG` (default) or `RESTART_STRING`.
  - The string ends when the shot count is reached, or at the time limit, or after `endAfterIdleMs` (default 3 s) with no shot when the shot count is open, or on user stop.
  - Missing shots at the end count as misses; shots beyond the count are flagged `EXTRA` and are not scored.
  - Auto-repeat (U5): after `StringDone`, if enabled, `MakeReady` follows after `autoRepeatDelayMs`.
- **Built-in MVP drills** (JSON in `:app` assets):
  - Free practice (R1; no timer);
  - Timed string 5 shots / 10 shots;
  - Par drill (configurable par);
  - Bill drill (6 shots, IPSC target, hit factor);
  - Draw to first shot (1 shot, random start);
  - Precision 10-shot string (ISSF AP target, no time limit).

### 9.4 Click confirmation (D18, `:core` · `audio`)
Evidence (two Pixel 8a recordings, `corpus/raw/vid1`, `vid2`): every laser shot had a trigger/striker click; clicks have their energy centroid at ~8 kHz, 70–90 % of it above 4 kHz, and decay in 10–45 ms. The shooter's shadow is silent; voices sit below 1 kHz. There are also clicks *without* a shot (cocking, handling): a click alone is never a shot.

- **`ClickDetector`** (streaming, pure): RBJ high-pass at 2.5 kHz → 1 ms RMS blocks → a noise floor tracked in the log domain (falls fast, rises slowly, frozen during events) → onset when RMS ≥ 6× floor, ≥ 2·10⁻⁴ FS and ≥ 3× the previous block (a sharp rise; sustained sounds re-crossing the threshold don't count) → the event ends when RMS < 10 % of its peak; it is kept if the decay ≤ 80 ms and the high-band energy share ≥ 0.35. Output `ClickEvent(timeNs, peak, snr, highFraction, decayMs)`.
- **`ShotAudioFusion`**: camera shots and clicks arrive asynchronously; verdicts come out once a window has passed, so the shot itself is shown without waiting.
  - Window before learning: click − camera onset ∈ [−300, +450] ms, taking the strongest click. After 3 matches the latency is the median of the last 15 and the window shrinks to ±max(40 ms, 3·MAD + camera uncertainty), taking the closest click.
  - `Heard(shotId, click, refinedOnsetNs = click − offset)`; `NotHeard(shotId)` only when ≥ 70 % of the last ≥ 3 shots were heard; `HeardNotSeen` for an unclaimed click with peak ≥ 0.5× the median matched peak, only after learning.
  - Peak, not SNR, is compared: phone noise suppression gates silence to ~0 (floor 10⁻⁵ FS on the Pixel), so SNR values are huge and meaningless.
  - The app's own beeps/TTS register as `onSelfSound(start, duration)` and clicks inside them (+80 ms) are dropped. Beeps keep their 5 ms ramps because a hard-cut tone edge *is* a click.
- **App (`audio.MicClickSource`)**: `AudioRecord`, 48 kHz mono PCM16, source `UNPROCESSED` if `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED`, else `VOICE_RECOGNITION` (no AGC); 10 ms reads on its own thread; sample times from `AudioRecord.getTimestamp(TIMEBASE_BOOTTIME)`, else the read time minus the buffered duration. The learned latency absorbs the rest; see `docs/DEVICE_PORTING.md`.
- **Use of the result:** `Heard` → confidence +0.2 and a small ear icon on the shot; `refinedOnsetNs` replaces the camera onset for splits when the offset is learned and |difference| < the camera uncertainty + 20 ms. `HeardNotSeen` in a drill → a grey "?" marker "Heard a shot that wasn't seen — count as miss?" [Miss] [Ignore]. `NotHeard` → confidence −0.1 only.
- **Validation:** `detector-cli fuse <clip> <wav> [--audio-speed 4]` (slow-motion tracks are time-stretched). vid2: 5/5 heard, offset 160 ms, 0 false possible misses; vid1: 5/5 heard, 1 possible miss (a strong click without a dot).

## 10. Persistence and file formats

- **Room database `odf.db`**. Tables: `shooter`, `firearm`, `laser_device`, `laser_measurement`, `setup_snapshot`, `session`, `string_run`, `shot`. Schema export is turned on (`room.schemaLocation`), and migrations are tested in instrumented tests. See CODE_STRUCTURE §5.
- **Target JSON** (`*.odftarget.json`, schema v1): id, name, version, sheet size, aim point, markers, zones, scoring rule, drawing primitives, printable scales, nominal distance, caliber default.
- **Drill JSON** (`*.odfdrill.json`, schema v1): see CODE_STRUCTURE §4.4.
- **Exports (H4):**
  - PNG (rendered target + stats card);
  - CSV, one row per shot: `session_id, string_index, shot_index, t_from_start_s, split_s, x_mm, y_mm, score, zone, flags`;
  - JSON (v1.0): the full session.
- **`.odfclip`** (D17): a binary format, little-endian:
  - magic `ODFC`, version, then a header JSON (camera capabilities, exposure plan, detector config, homography, ROI);
  - then per frame: `int64 ts, int32 exposure, int32 skew, int32 len` + deflate(Y ROI + V ROI);
  - capped at 60 s or 500 MB.
- **Storage locations:** everything lives in app-internal storage (`filesDir`, `noBackupFilesDir` for clips). Export and import go only through the Storage Access Framework (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`) and the share sheet via `FileProvider` (§11).

## 11. Security and privacy (least privilege)

The goal: OpenDryFire can **only** use the camera and play sound. It cannot reach the network, read the user's files or run in the background.

### 11.1 Permissions
| Permission | Status | Why |
|---|---|---|
| `CAMERA` | **Requested at runtime**, only when entering setup, with a rationale screen | Core function. If denied, history, targets and print still work (no dead end). |
| `VIBRATE` | Normal (install-time) | Haptic shot feedback (D9). No user data. |
| `INTERNET`, `ACCESS_NETWORK_STATE` | **Not declared.** Explicitly removed with `tools:node="remove"`, in case a library tries to merge it in | N4: no network. |
| Storage (`READ/WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_*`) | **Not declared** | SAF and FileProvider cover import and export with per-file user consent. |
| `RECORD_AUDIO` | **Declared, requested at runtime only when the user turns on click confirmation (D18)** (later also voice commands, U5b). Denying it just leaves the feature off. | Audio is analysed in memory in 10 ms blocks and never written anywhere; Android's mic-in-use indicator is shown while a session listens. |
| `BLUETOOTH*`, location, notifications, foreground service, wake lock | **Not declared** | Audio routes are readable without permissions. `FLAG_KEEP_SCREEN_ON` replaces the wake lock. |

**CI gate:** a Gradle task (`verifyPermissions`) parses the *merged* release manifest and fails the build if any permission outside the allowlist {CAMERA, RECORD_AUDIO, VIBRATE} appears. The allowlist file is versioned; adding to it needs a review.

### 11.2 Components and data exposure
- Only `MainActivity` is `exported="true"`, with the launcher intent filter. There are no other activities, services, receivers or content providers exported. `android:taskAffinity=""` on the activity (task-hijacking hardening).
- `FileProvider`: `exported="false"`, `grantUriPermissions="true"`, and paths limited to `cache/exports/`. Debug clips are copied there only when the user shares them. Export files are deleted from the cache after 24 h (cleaned at app start). Exported PNGs contain no metadata (no EXIF, no location).
- **Backups:** `android:allowBackup="false"` and `dataExtractionRules` exclude everything from cloud backup and device transfer. The user's own backups (H5, v1.0) are explicit SAF files. *Reason:* data never leaves the device without a user action.
- `android:usesCleartextTraffic="false"` and a network security config that denies cleartext. This is defence in depth, even though there is no INTERNET permission.
- No `WebView`, no dynamic code loading, no `DexClassLoader`, no reflection-based serialization, no native code in the MVP.

### 11.3 Handling untrusted input
Imported target and drill files, `.odfclip` files and backups are untrusted:
- **size limits:** JSON ≤ 1 MB, images ≤ 20 MP decoded with `inSampleSize`, clips verified by magic and version;
- **strict parsing:** kotlinx.serialization with `ignoreUnknownKeys = false` for schema v1, plus a semantic validator (ranges, polygon vertex count ≤ 256, zone count ≤ 64, strings ≤ 200 chars);
- no path components are taken from file contents (no path traversal);
- a backup ZIP (v1.0) is unpacked with canonical-path checks (zip-slip protection) and entry-count and size caps.

### 11.4 Data privacy
- Camera frames are processed in memory and **never stored**, unless the user explicitly starts the debug clip recorder (D17). Then a recording indicator is shown, and clips stay in app-internal storage until the user shares or deletes them.
- No analytics, no crash-reporting SDK, no ads (N4). Crash reports are opt-in and manual: Settings → "Copy crash log" from a locally stored last-crash file.
- Logs: a `Log` wrapper; R8 strips verbose and debug logs in release. No frame data or personal names are ever logged.

### 11.5 Build and supply chain
- Release builds: `isMinifyEnabled = true`, `isShrinkResources = true`, `debuggable false`. The signing key is kept offline, never in the repo; CI signs with a key from encrypted secrets, or a maintainer signs locally.
- Gradle **dependency verification** (SHA-256 checksums for every artifact), the Gradle wrapper checksum is validated, and dependency versions are pinned in the version catalog. Few dependencies, each with a justification line in the catalog.
- GitHub Actions pinned to commit SHAs. Renovate/Dependabot for updates.
- Android Lint security checks set to `error` (e.g. `ExportedActivity`, `SetWorldReadable`, `UnsafeImplicitIntentLaunch`, `TrustAllX509TrustManager`).
- `StrictMode` (detect all, penalty log) in debug builds.
- Reproducible build settings for F-Droid (no timestamps in the build, deterministic resource ordering).

## 12. UI architecture

- One Activity, Compose Navigation with type-safe `@Serializable` routes. Each screen = `XxxScreen` (stateless composable) + `XxxViewModel` (exposes `StateFlow<XxxUiState>`, accepts `onEvent(XxxEvent)`).
- **The live session screen uses a rendered target, not the camera image.** At detection exposure the camera image is dark and of little use. We know the homography, so we draw the clean target vector at full contrast with hits. A small camera picture-in-picture is available for confidence (toggle).
- Range mode (U4/U8) is a separate layout of the same `SessionUiState`: a big score, the last split, shot count and hits; black background (OLED-friendly); text visible at 5 m.
- Orientation: **all image coordinates are in sensor orientation** (the `ImageReader` buffer layout). `ImageDisplayTransform` rotates and scales them for display, and maps taps back (registration, ignore zones). The setup screens follow the device orientation. The session locks the orientation used at registration, so the layout doesn't jump.
- `FLAG_KEEP_SCREEN_ON` on session and setup screens only.
- Strings in `res/values/strings.xml` (English); `values-cs` follows in v1.0 (U6).
- Accessibility: every control has a content description, touch targets are ≥ 48 dp, shot colors come from the Okabe–Ito color-blind-safe palette and are also distinguished by number labels, and TalkBack announces each new shot.

See [UI_SPEC.md](UI_SPEC.md) for every screen.

## 13. Performance, battery, thermal (N3, N6)

- Detection on the ROI only; the preview surface is small (≤ 640×480) or off in range mode (no camera PiP).
- `PowerManager.addThermalStatusListener` (API 29+):
  - at `MODERATE`, lower the fps one step (re-plan exposure, re-check the guarantee, notify);
  - at `SEVERE`, pause the session with an explanation.
- Battery: show a warning when the level is < 15 % and the phone is not charging; recommend a charger for long sessions.
- Startup: Quick start (last setup) → detection running within 2 s.

## 14. Testing and verification

| Level | What | Where |
|---|---|---|
| Unit (JVM) | homography (round-trip, known points), scoring (ring edges, line-touch, zones), group stats, exposure planner (rules 1–5 on synthetic capabilities), drill reducer (every transition, early/extra/miss, auto-repeat), JSON validators (malicious inputs) | `:core` |
| Synthetic detection | Generator of synthetic frames (paper texture, noise, flicker at 100 Hz, rolling-shutter pulses of any length, lamps, blinkers, global light changes). Asserts recall, precision and position error | `:core` tests |
| Corpus regression | Real `.odfclip` recordings + ground-truth JSON (shots: time, px). `detector-cli eval` reports recall, precision, mean position error and time error. **CI fails** if N1/N2 drop below thresholds | `:tools:detector-cli`, `corpus/` (Git LFS) |
| Android instrumented | Room migrations, FileProvider paths, SAF import of malicious files, permission-denied flows | `:app` androidTest |
| UI | Compose UI tests for setup wizard navigation, error states, session state rendering from a fake `SessionController` | `:app` androidTest |
| Manual scenario tests | Every scenario in USER_SCENARIOS.md has a short manual test script, run on ≥ 2 real phones before a release | `docs/USER_SCENARIOS.md` |
| Security | `verifyPermissions` task, Lint security errors, dependency verification | CI |

## 15. Milestones

| # | Milestone | Content | Exit criteria |
|---|---|---|---|
| M0 | Skeleton | Toolchain, Gradle multi-module, CI, license headers, manifest hardening, `verifyPermissions` | `./gradlew assembleDebug test lint` is green; the APK installs and shows Home |
| M1 | Camera and capture | Capability probe + Device report (SCR-17), detection-mode camera with exposure planner, `.odfclip` recorder | Records a clip with metadata on the user's phone. First YMtech clips in the corpus |
| M2 | Detection core | Background, candidates, blobs, tracker, light guards, synthetic generator, `detector-cli` | ≥ 99 % recall and ≤ 0.2 % false positives on synthetic and first real clips |
| M3 | Geometry and targets | Target JSON + 3 MVP targets (bullseye, ISSF AP, IPSC) + any sheet, TargetRenderer, PDF print with markers and 100 mm bar, registration with snapping, homography, quality checks, movement monitor | A target printed and registered; tapping test points maps within 1 mm |
| M4 | Live session | SessionController, free practice, scoring (rings, IPSC), TargetView, shot edit, persistence on every shot, interruption handling | 10-shot free practice session works end to end on a device |
| M5 | Timer and drills | Audio + clock sync, drill reducer + runner, MVP drills, route warning, auto-repeat, volume keys | Bill drill with splits and hit factor; early and extra flags |
| M6 | Laser profiler | Fast capture at max normal fps, analysis, results UI, compatibility verdict; the profile feeds the detector (high-speed capture in 1.0) | Measured YMtech pulse stored; detector uses it |
| M7 | Onboarding and polish | Safety, permission rationale, setup wizard flow, range mode, history, exports (PNG, CSV), settings, help | All MVP scenarios (USER_SCENARIOS) pass the manual test |
| M8 | Release 0.1 | Signed APK, release notes, compatibility list started | GitHub release |

## 16. Risks and mitigations

| Risk | Impact | Mitigation |
|---|---|---|
| The YMtech pulse is shorter than the blind gap on the user's phone | Missed shots | Exposure planner rule 1 + profiler verdict; choose E ≈ T. |
| `SENSOR_TIMESTAMP` source is UNKNOWN | Timer offset | ClockSync estimation; "approximate" label; most modern phones report REALTIME. |
| Device without `MANUAL_SENSOR` | Less control | Rule 5 (AE lock + min compensation); compatibility list. |
| Normal-session fps too low for a precise pulse measurement | Profiler precision | Averaging over 10 shots; 1.0 adds constrained high-speed (D14.2b). |
| Pure Kotlin too slow | Latency, dropped frames | Profile at M2; move the inner loop to C++ (NDK) behind the same interface. |
| Printed scale wrong | Wrong scores | 100 mm bar + correction (T8). |
| Lens distortion at frame edges | Position error | Advise centering the target; v1.0 uses `LENS_DISTORTION` metadata. |
| Users point the phone at the shooter's line of fire | Safety | The safety screen and setup advice place the phone to the side, never behind the target. |

## 17. Things to verify in spikes (M1)

1. The fixed-fps ranges, `MANUAL_SENSOR` support and timestamp source on the user's phone.
2. (For 1.0) Whether the constrained high-speed session delivers a `CaptureResult` per frame, and whether encoder PTS = sensor timestamp.
3. The real YMtech pulse length and dot appearance at the planned exposure (first corpus clips).
4. The per-frame detection cost of pure Kotlin on the user's phone.
