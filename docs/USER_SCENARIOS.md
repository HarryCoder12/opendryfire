# OpenDryFire — User Scenarios

How people will use the app, including the **unexpected paths**. Each scenario lists the expected behavior, *how the implementation handles it* (components from [CODE_STRUCTURE.md](CODE_STRUCTURE.md) and sections of [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md)), and how it is tested. Every scenario is a manual acceptance test before a release (plan §14). Automated tests are listed where they exist.

## Personas
- **Pavel**, a home dry-fire practitioner (pistol, YMtech red cartridge). He practices 15 minutes in the evening in the living room.
- **Jana**, an IPSC competitor. Timer drills, draw, splits; trains in a garage.
- **Tomáš**, an air-pistol shooter (ISSF). Precision, rings, groups.
- **Instructor Eva**, who runs two students in turn (1.0).

---

## A. Main paths

### US-01 First run to first shot (Pavel) · MVP
1. He installs the app and opens it → SCR-01: welcome, safety checklist, name/handedness/units.
2. Home shows the empty state → "Print a target" → SCR-14 → bullseye → print dialog with the "Actual size" hint → the scale check dialog appears after printing: he measures 100 mm → ok.
3. New session → free practice, bullseye, 3 m → placement "At the target" → framing (camera permission asked here, granted) → he taps 4 markers (snapping) → checks: the laser is "not measured" → he runs the profiler (10 shots, results 18 ms, ✓ verdict) → test shots 3/3 → Start.
4. He shoots 10 shots. Each appears within 0.1 s; range layout shows the score.

**Handled by:** `SafetyScreen`/`OnboardingViewModel` · `PdfTargetPrinter`, scale check → `SettingsRepository.printScaleCorrections` · `CameraController` modes (plan §4.2) · `MarkerSnapper`, `Homography` · `PulseProfiler`, `ExposurePlanner.verdict` · `SensitivityCalibrator` · `ShotDetector` → `SessionController` → `Scorer` → `SessionRepository`.
**Test:** manual. Target: ≤ 5 min excluding printing (UI_SPEC §6).

### US-02 Returning user, Quick start (Pavel) · MVP
The phone stays on its stand, the target stays on the wall. Home → Quick start → SCR-07 fast path: `MovementMonitor` compares the stored reference patches → stable → the detection starts → the session runs in ≤ 15 s.
**Handled by:** `SetupSnapshot` (SetupRepository), `MovementMonitor`, SCR-07 fast path.
**Test:** manual; unit test for `MovementMonitor` with shifted synthetic frames.

### US-03 Bill drill on a timer (Jana) · MVP
Placement "Beside me" with the tele lens and 2× zoom. Drill "Bill drill" (IPSC target, 6 shots, random start 2–4 s). "Make ready" → "Standby" → beep → 6 shots → string result: first shot 1.62 s, splits, points 28/30, hit factor 6.1. Auto-repeat starts the next string in 10 s; she starts it earlier with the volume key.
**Handled by:** `DrillReducer` (states, splits, hit factor), `AndroidTimerAudio.play` (real output timestamp), `AndroidClocks` (BOOTTIME), `ZoneScorer`, volume key handling in `MainActivity.dispatchKeyEvent` → `SessionController.onUserCommand`.
**Test:** unit tests for `DrillReducer`; manual check of the timing against a phone's stopwatch video.

### US-04 Precision 10 shots on a scaled ISSF target (Tomáš) · MVP
He stands 3 m from the wall and wants to simulate 10 m. SCR-03 → "Simulate 10 m" → print at 30 % (SCR-14) → registration → 10-shot precision drill → ring scores with line-touch; the summary shows the group (mm at real scale) and the offset "1.8 cm low left".
**Handled by:** `TargetPlacement` (printScale), `RingScorer` (line touch using caliber × scale), `GroupStats`, `AngleMath`.
**Test:** unit tests for ring edges and scale conversion.

### US-05 Reviewing and sharing (Jana) · MVP
History → filter "Bill drill" → session → export PNG to a messaging app, export CSV to Files.
**Handled by:** `SessionRepository` queries, `PngExporter` (TargetRenderer to a bitmap), `CsvExporter`, `ExportFiles` (FileProvider in `cache/exports`, SAF create document).
**Test:** instrumented test for the CSV content and FileProvider URIs.

### US-06 Measuring a new laser (Pavel's friend brings another one) · MVP
Profiles → Lasers → "+" → name → Measure → SCR-08. Result: green laser, pulse 60 ms → the profile is saved. Detection for green is 1.0, so the verdict says "Green lasers are supported from version 1.0".
**Handled by:** `PulseProfiler` (color classification from Cr/Cb), `LaserProfile.color`, a verdict rule in `ExposurePlanner.verdict`.

---

## B. Unexpected paths

### US-10 Target printed with "Fit to page" · MVP
The scale check shows 94 mm instead of 100 → the app stores a correction of 0.94 for this printer and says "Scores are fine (they come from the printed markers). Sizes in cm and MOA are corrected." If the value is outside 90–110 mm → "Reprint at Actual size" (correction not accepted).
**Handled by:** SCR-14 scale check, `TargetPlacement.scaleCorrection`.
**Test:** unit test: a homography built from markers printed at 94 % gives the same scores as one at 100 %, and physical sizes differ by 0.94.

### US-11 No printer · MVP
New session → target "Any sheet" → A4 → registration by sheet corners → aim point tapped on a hand-drawn dot → group-only scoring (sizes, offset; no rings).
**Handled by:** `BuiltInTargets.anySheet`, `MarkerSnapper.snapCorner`, `GroupOnly` scorer.

### US-12 Laser not detected · MVP
In the SCR-07 test shot nothing appears. The app:
1. checks whether the parallel **sensitive detector** (halved thresholds, plan §5) saw it;
2. if a weak candidate was found → "Laser is weak — lower the room light or replace the battery", calibrated with lower thresholds;
3. if nothing → a checklist: aim at the target, check the cartridge battery, laser color supported?, open Diagnostics (live candidate view).

**Handled by:** `SensitivityCalibrator`, the second `ShotDetector` in the setup checks, `ChecklistRow` help link → SCR-19.

### US-13 Phantom shots from lights · MVP
- *Sunlight reflection or a lamp in view:* a static light → `StaticLightMasked` banner, no shots.
- *Router LED blinking:* after 3 regular repeats → `BlinkerMasked`; the earlier shots at that spot are flagged `SUSPECT_LIGHT` and shown dashed, so the user can delete them with one tap ("Delete 3 suspect shots").
- *A person walking past in the background:* outside the ROI → ignored. Inside the ROI → a large, non-red blob → rejected by the color and area filters.
- *A TV flickering in the ROI:* the global change guard plus the color filter; if it persists → the user marks an ignore zone in SCR-07.

**Handled by:** `LightAnomalyFilter`, `CandidateExtractor` color test, ROI + ignore mask.
**Test:** `SyntheticScene` with static lights, blinkers and global changes → no false shots (unit test).

### US-14 Lights switched on during a session · MVP
The mean luma jumps 40 % → `LightingChanged` → banner "Light changed — recalibrating" for 1 s, no shot produced. If the new brightness makes the background too bright (luma > 150), `SessionController` re-runs the `ExposurePlanner` with the new brightness and applies the new plan (no user action).
**Handled by:** global change guard (plan §5 stage 3), re-plan in `SessionController`.

### US-15 Phone bumped or target falls · MVP
`MovementMonitor` reports `Moved` → banner "Target moved — shots paused" [Re-register]. Shots fired afterwards are still recorded but flagged `AFTER_MOVEMENT` (excluded from stats until the user confirms). Re-register → SCR-06 with the last points prefilled (only small drags needed) → shots after movement are re-mapped with the new homography.
**Handled by:** `MovementMonitor`, `ShotFlag.AFTER_MOVEMENT`, `SessionController.reRegister()` (stores pixel positions, so re-mapping is possible).

### US-16 Phone call in the middle of a string · MVP
The activity stops → the camera closes → `CameraEvent.Lost` → the string is marked `INTERRUPTED` and the session `ACTIVE` stays in the DB. After the call: dialog "Session paused. Resume?" → Resume → the camera reopens with the `SetupSnapshot`, movement check → the string restarts (the interrupted one is kept, flagged). If the app was killed meanwhile → on the next start, Home shows "Unfinished session from 20:14 — Resume / End".
**Handled by:** `SessionController.onLifecyclePause/Resume`, `SessionRepository` (status), shots persisted immediately (N10).

### US-17 Phone gets hot / battery low · MVP
Thermal `MODERATE` → fps 60 → 30, re-plan, banner "Phone is hot — lower frame rate"; if the laser verdict becomes ⚠, the banner says so. `SEVERE` → pause. Battery < 15 % → banner "Connect a charger".
**Handled by:** `SessionController` thermal listener (plan §13).

### US-18 Old or limited phone · MVP
No `MANUAL_SENSOR`, 30 fps max, timestamp source UNKNOWN. The planner uses AE lock + minimum compensation. SCR-07 shows: camera speed ⚠ "30 fps — timing ±33 ms", laser ✓ if the pulse ≥ the blind gap; the timer is labelled "approx." in results. The profiler runs in coarse mode.
**Handled by:** `ExposurePlanner` rule 5, `AndroidClocks` (offset estimation), `ProfilerResult.coarse`.
**Test:** unit tests for the planner with limited capabilities.

### US-19 Bluetooth headphones or electronic ear protection · MVP
Timed drill with BT audio → SCR-07 sound row ⚠ "Bluetooth adds delay" [Use phone speaker]. If kept, results show "timer approximate (Bluetooth)".
**Handled by:** `AudioRouteMonitor`, `AndroidTimerAudio.preferSpeaker`.

### US-20 False start (shot before the beep) · MVP
Jana anticipates: a shot during Standby → flagged `EARLY`. The drill policy is FLAG (default): the string continues after the beep, and the result shows "1 early shot". With policy RESTART_STRING (drill setting) → the voice says "False start", and the string restarts.
**Handled by:** `DrillReducer` (Standby + Shot event).
**Test:** unit test.

### US-21 More or fewer shots than the drill expects · MVP
Seven shots in a 6-shot Bill drill → the 7th is flagged `EXTRA`, not scored. Five shots → the string ends after `endAfterIdleMs` or at the time limit → the 6th counts as a miss (S6: 0 points and counted in the MVP; the IPSC −10 penalty comes in 1.0).
**Handled by:** `DrillReducer`, `StringResult`.
**Test:** unit tests.

### US-22 Shot outside the target · MVP
A hit outside the paper but within the ROI (target + 50 %) → recorded as a **miss with a position** (drawn outside the target in TargetView). Outside the ROI or outside the camera view → not detected; in drills it counts as a miss at the string end; in free practice nothing appears (the help article explains it).
**Handled by:** ROI expansion (plan §4.4), `Scorer` → `isMiss`.

### US-23 Two shots very close in time · MVP
With a cartridge the minimum interval is a slide rack (> 0.5 s), but SIRT-style trainers can fire twice in 0.15 s. The tracker ends a pulse after `mergeGap` frames without light, so two pulses separated by ≥ 1 dark frame are two shots. The cooldown is `P_max + 2T` (≈ 50 ms), which is shorter than any realistic split.
**Handled by:** `PulseTracker`.
**Test:** synthetic double pulse with a 100 ms gap → 2 shots.

### US-24 Laser stuck on / continuous take-up laser · MVP
A continuous beam lasting > 1 s → static light → no shot, banner "Continuous laser seen — is the laser stuck on?". If the profile says CONTINUOUS (D4b, 1.0) → beam onset mode.
**Handled by:** `LightAnomalyFilter` static rule.

### US-25 Left-handed shooter · MVP (handedness stored), 1.0 (diagnostic wheel)
The profile handedness is stored from onboarding; the error-pattern hints (A4, 1.0) mirror.

### US-26 Steep angle / target tiny in frame · MVP
After registration, `SetupQuality` = POOR (0.3 px/mm) → the SCR-07 target size row ✗ "Target is too small — zoom in or move closer". Scoring targets can't start until FAIR; any-sheet can start with ⚠.
**Handled by:** `SetupQuality.evaluate`.

### US-27 Dark room · MVP
Registration in auto exposure may be noisy. The SCR-05 hint "Turn on a light for setup — you can switch it off before shooting". Switching it off later → `LightingChanged` → re-baseline (US-14).

### US-28 Crash or app killed by the system · MVP
All shots are already in the DB (N10). The next start: Home shows the unfinished session card (US-16).

### US-29 Denies the camera permission · MVP
SCR-20: explanation; "Not now" → Home. History, targets, printing, drills and profiles all work. Next time the user enters setup, the rationale shows again; if permanently denied → "Open app settings".

### US-30 Imports a malicious or broken target file · 1.0 (MVP has no import)
The target JSON is 50 MB or has 10 000 polygon points → rejected with "File is not a valid OpenDryFire target" (size and limit checks, plan §11.3). No crash, nothing stored.
**Test:** unit tests for `TargetJson.decode` with oversized and invalid input (the validator is part of the MVP, since built-ins go through it too).

### US-31 Rotates the phone during the session · MVP
The orientation is locked for the session screen (plan §12), so the layout doesn't jump. A rotation of the *physical* phone shifts the image → movement detection (US-15).

### US-32 Switches units or language mid-use · MVP
Settings change → all screens update from `SettingsRepository` flows. Stored values are always in mm and ns, so history converts too.

### US-33 Two shooters taking turns (Eva) · 1.0
Switch the shooter between strings from the string result sheet; each string is stored with its shooter. MVP workaround: a separate session per shooter.

### US-34 Uses a store-bought target · MVP
Option A: Any sheet with the target's dimensions (group only). Option B (1.0): import a custom target with zones (T6).

### US-35 Tries to use the app with live fire · MVP (safety)
The app can't detect it; the safety screen and help state that the app is for dry fire only, and the phone must never be downrange of live fire. (Out of scope: live-fire hole detection.)

### US-36 Click confirmation in a noisy room / from far away · 1.0 (D18)
Lukas enables click confirmation. The TV is on and he shoots from 7 m with the phone next to the target. Most clicks are still heard (sharp, ~8 kHz); the TV's speech is low-frequency and ignored. A few shots are not heard: they stay valid shots (audio never deletes a shot), with only a small confidence change. The timer beeps from the phone are ignored by the click detector.
**Handled by:** `ClickDetector` (high-pass, sharp-onset, decay and high-band gates), `ShotAudioFusion` (NotHeard only when clicks are reliably heard; `onSelfSound`). **Tests:** `AudioTest.distantClickInNoisyRoomStillFound`, `ownBeepIsNotAClick`, `silentSetupNeverFlagsShots`.

### US-37 Shot off the target / outside the camera view · 1.0 (D18, S6)
During a 5-shot drill one shot goes wide. No dot is seen, but the click is heard. The live screen shows a grey "?" marker: "Heard a shot that wasn't seen — count as miss?" [Miss] [Ignore]. Racking the slide or cocking can produce a similar click, which is why the user decides.
**Handled by:** `AudioVerdict.HeardNotSeen` (only after the latency is learned and the click is ≥ 0.5× as loud as the matched clicks). **Tests:** `AudioTest.fusionLearnsOffsetConfirmsShotsAndReportsHeardNotSeen`.

### US-38 Shot lands on the black of the target · MVP (D3)
The dot on black ink is 10–20× dimmer. The detector lowers its luma threshold on dark background and checks the red rise over the local background colour, so the shot still counts.
**Handled by:** `ShotDetector` (`tAbsDark`, `bgV`), `SensitivityCalibrator` (normalises shots on black). **Tests:** `DetectorTest.detectsShotsOnBlackTargetArea`, `calibrationNormalisesShotsOnBlack`; real clip `corpus/raw/vid2` (one shot fully in the black).

### US-39 Own target with 4 drawn dots, found automatically · 0.2 (T12)
Petra has no printer. She tapes her own paper target to the wall and draws 4 black dots with a marker in a rectangle around it, then measures the distance between the dot centres (e.g. 150 × 150 mm). In New session she picks "Your target with 4 dots" and enters the two distances. On the framing screen the app finds the dots by itself within a second and draws a green outline, with a red ring on the bull. She taps "Use this target". It works in a dim room, with a side lamp, and with her own shadow across the sheet. If the dots are not found (too far, too blurry) she taps them by hand; the taps snap onto the dots.
**Handled by:** `DotFinder` (multi-scale closing ratio, paper ring test, quad search), `AutoRegistration` (order as seen, orientation, bull), `SessionController.confirmAuto`. **Tests:** `DotFinderTest` (14 synthetic scenes + ordering/bull), `detector-cli dotsbench` on real photos (108/108 incl. shadow, dim, blur, JPEG, rotation variants).

### US-40 The stand sags slowly during a session · 0.2 (T11)
Over half an hour the phone tilts a few pixels. The app follows the shift (sub-pixel patch tracking) and keeps scoring without interrupting. The shooter's shadow passing over the registration points is ignored. Only a jump beyond the search range, or most points lost twice in a row, pauses the drill with "find the target again".
**Handled by:** `MovementMonitor` (`Drift`, `Occluded`, `Moved`), `SessionController.followDrift`. **Tests:** `PlannerAndVisionTest.smallDriftIsFollowedWithSubPixelPrecision`, `shadowsAreNotMovement`, `bigJumpIsMovedOnSecondCheck`; `detector-cli track` on vid3 (0 false "moved").

### US-41 Debug recording for a bug report · 0.2 (temporary)
Something did not work. The user turns on Settings → Debugging → "Record video and sound of each session" and repeats the session. The video (what the camera saw, with the trigger sound) appears in the gallery under Movies/OpenDryFire; an event log goes to Download/OpenDryFire. The user sends both to the developer, who converts the video with `tools/video_to_odfclip.py --sensor-orientation` and replays it through the detector.
**Handled by:** `DebugRecorder` (MediaCodec H.264 from a second camera output + AAC from the app's microphone, MediaStore, no storage permission). To be removed after the field tests.

### US-42 No false shots from moving in front of the target · 0.3 (D16d, D18b)
Jana adjusts her target, reaches past the phone and walks in front of it between strings. None of this counts as a shot: a hand over the black bull looks red and bright like a laser dot, but everything around it changes too. With click confirmation on, she also leaves "Count only shots with a click" on: a spot counts only with its trigger click, so a shot appears about half a second after she fires. When the phone cannot hear the click (too far away), the banner says so and she moves the phone closer.
**Handled by:** `ShotDetector` ring test, many-spots and covered guards; `ShotAudioFusion` verdict for every shot; `SessionController` holds shots (`held`) until the verdict; `DrillReducer(settleMs)`.

### US-43 Print the target on a computer · 0.4 (T3, T4)
Jana's printer is connected to her laptop, not her phone. On Targets she picks the bullseye, sets the scale and taps **Share PDF**, sends it to herself with Signal and prints it on the laptop at "actual size". The sheet has 4 solid black dots in the corners; in the session the app finds them on its own, she confirms the outline and starts. Her older printout with square codes still works too.
**Handled by:** `TargetExporter` (PDF/PNG into `cache/exports/`), FileProvider share; `TargetRenderer.drawDot`; `DotFinder` + `MarkerSnapper` refinement; `PrintedTargetTest`, `TargetExporterRenderTest`, smoke test.

---

## C. Traceability

| Scenario | Requirements | Screens | Key components | Automated tests |
|---|---|---|---|---|
| US-01 | U1, U7, T2, T4, T8, D14, D7 | 01, 03–09, 14 | Onboarding, PdfTargetPrinter, MarkerSnapper, PulseProfiler, ShotDetector | partial (core units) |
| US-02 | D10, T11 | 02, 07, 09 | SetupRepository, MovementMonitor | MovementMonitorTest |
| US-03 | R2, R3, S3, U5, U8 | 09, 10 | DrillReducer, AndroidTimerAudio, ZoneScorer | DrillReducerTest, ZoneScorerTest |
| US-04 | T5, S1, A1 | 03, 14, 12 | TargetPlacement, RingScorer, GroupStats | RingScorerTest, PlacementTest, GroupStatsTest |
| US-05 | H2, H4 | 12, 13 | CsvExporter, PngExporter, ExportFiles | CsvExporterTest |
| US-06 | D14.6, D14.7, H3 | 08, 16 | PulseProfiler | PulseProfilerTest |
| US-10 | T8 | 14 | TargetPlacement | PlacementTest |
| US-11 | T9 | 03, 06 | BuiltInTargets.anySheet, GroupOnly scorer | TargetsTest |
| US-12 | D7, U2 | 07, 17, 19 | SensitivityCalibrator | SensitivityCalibratorTest |
| US-13 | D6, D16 | 07, 09 | LightAnomalyFilter | DetectorSyntheticTest |
| US-14 | D8, D16 | 09 | ShotDetector global guard, ExposurePlanner | DetectorSyntheticTest |
| US-15 | T11 | 06, 09 | MovementMonitor, SessionController | MovementMonitorTest |
| US-16, US-28 | N10 | 02, 09 | SessionController, SessionRepository | (instrumented, 1.0) |
| US-17 | N6 | 09 | SessionController thermal | manual |
| US-18 | N5, D2 | 07, 08 | ExposurePlanner, AndroidClocks | ExposurePlannerTest |
| US-19 | U9 | 07, 09 | AudioRouteMonitor | manual |
| US-20, US-21 | R2 | 10 | DrillReducer | DrillReducerTest |
| US-22 | S6 | 09 | ROI, Scorer | ScorerTest |
| US-23 | D4 | — | PulseTracker | DetectorSyntheticTest |
| US-24 | D16, D4b | 09 | LightAnomalyFilter | DetectorSyntheticTest |
| US-26 | T10 | 07 | SetupQuality | SetupQualityTest |
| US-29 | §11.1 | 20 | permission flow | manual |
| US-30 | §11.3 | — | TargetJson validator | TargetJsonTest |
| US-31, US-32 | U10, U4 | 09, 18 | Settings flows | manual |
