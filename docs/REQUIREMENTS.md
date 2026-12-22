# OpenDryFire — Requirements

Name: **OpenDryFire** (repo folder `lasershot` is legacy and can be renamed).
License: **GPL‑3.0**
Status: draft v0.1 · 2026-11-09
Target platform: **Android** (phone or tablet, rear camera pointed at a paper target)

---

## 1. Goal

A free, open-source Android app that uses the phone camera to detect the hits of a laser
training device (laser cartridge, SIRT-style training pistol or laser insert) on a printed
target. It scores the hits, times them and analyzes them, so the shooter can practice and
track progress at home. It works fully offline, needs no account and sends no telemetry.

## 2. Prior art and the gap we fill

### 2.1 Open-source projects

| Project | Platform | State | Notes |
|---|---|---|---|
| [ShootOFF](https://github.com/phrack/ShootOFF) | Desktop Java (Win/Mac/Linux), OpenCV, webcam | GPL‑3.0, last push **Aug 2021**, dormant | The most complete OSS trainer. It has an exercise manager, scriptable training exercises, a projector arena (animated targets, auto-calibration with a checkerboard), session recording with ~5 s of video around each shot, and virtual target creation. **No mobile version.** |
| [HomeLESS](https://github.com/laabicz/HomeLESS) | Desktop Processing (Linux/Win), webcam | GPL‑2.0+, last push **2014** | Hit Analyzer for paper targets, optional projector with moving targets, plus a DIY laser gun ("LaBr-gun"). Academic project from UNOB Brno. |
| Misc. (`python-laser-tracker`, MATLAB demo, papers like LID‑ESMIC) | Desktop | Demos | They only track the laser spot. No training features. |

**Gap:** no maintained open-source **Android** app exists. ShootOFF is the best reference
for features and architecture, but it needs a PC and a webcam, and it is no longer developed.

### 2.2 Commercial apps (the feature benchmark)

| App | Model | Notable features |
|---|---|---|
| **Mantis Laser Academy** | Free app plus kit or paid unlock (~12 free / ~31 total drills) | "Smart targets" with automatic detection and scoring; custom targets with hand-drawn hit zones; split time, distance from center, total score; heat maps; duel/multi-shooter drills; **Training Journey** (videos → walk-throughs → drills → quizzes → assessments, earnable course); optional MantisX sensor integration (muzzle trace per shot). |
| **Strikeman** | Free app, Pro sub $9.99/mo | Drills, shot timer, MOA calculation, "open target" (any target), 4 game modes incl. rapid fire, 2-player compete mode on multi-targets. |
| **LaserHIT** | Free plus Pro | Target scale 1:1–1:100 → **simulated distance** (1 yd–1 mi); group size in in/cm/**MOA/MIL**; **virtual spotter** (voice calls hit placement, splits, group); 15 structured drills (pistol and rifle) with shot count, time limit and goal; Top Score / Quick Hit modes; global leaderboard; offline, no account, data stays on device; printed "Reload mark" for target geometry. |
| **LASR / LASRx** | Desktop (Windows) / web; $9/mo–$120 lifetime | Up to **9 target zones** and 1–9 shooters; shot timer modes; **diagnostic mode** (trigger control and movement); target-down mode; reload mode; **community portal** for sharing drills. |
| **iDryfire** | iOS, paid | Random start beep → reaction time; split-time viewer; manual brightness/exposure control for detection; export to email, social or photos; external USB camera support. Sister app iDryfire Path: muzzle path trace. |
| **G-Sight** | Free plus paid modes | 10-shot mode, unlimited mode, shot timer with splits. Works only with its own lasers (reviewers report unreliable detection). |
| **DryFireOnline, Infra Range** | Mobile | Camera detection of red/green dots; Infra Range also detects IR lasers. |
| **Laser Ammo Smokeless Range** | Desktop plus high-speed/IR camera | Scenario/judgmental simulator, 20+ resizable targets, timed courses of fire, one-time license. |

### 2.3 Lessons from reviews and vendor docs

- **Detection reliability is the #1 complaint.** Missed shots come from dropped frames, from
  auto-exposure, and from glare. Vendors fix this with exposure control, setup guides and minimum
  hardware specs.
- **Setup friction kills usage.** The best apps have a 1–2 step guided setup and give live
  feedback that the camera sees the target and the laser.
- **Shot timers are less meaningful with dry fire,** because the shooter racks the slide or resets the
  trigger by hand. Drills have to be built around that.
- **Paywalls and vendor lock-in** (G-Sight works only with its own lasers) are common pain points.
  Being free, offline and hardware-agnostic is our main selling point.

## 3. Users and use cases

- **Home dry-fire practitioner** (pistol, sometimes rifle) with a laser cartridge, a phone
  and a printed target, 2–7 m away.
- **Sport shooter** (IPSC/USPSA/IDPA) who practices draw, splits and transitions on a timer.
- **Precision shooter** (ISSF-style rings) who wants decimal scoring and group analysis.
- **Instructor** running several students, who reviews and exports their sessions.

## 4. Functional requirements

Priority: **M** = MVP (first usable release), **S** = should (v1.0), **C** = could (later).

### 4.1 Camera and shot detection (the core)

| ID | Requirement | Pri |
|---|---|---|
| D1 | Use the rear camera through Camera2/CameraX. **Lock exposure, ISO, white balance and focus** after setup. Manual low exposure makes the laser dot the brightest thing in the frame. | M |
| D2 | Run at the highest stable frame rate the device has (target ≥ 60 fps; 30 fps as the minimum supported). Show the measured fps and dropped frames in a diagnostics overlay. | M |
| D3 | Detect visible lasers: **red (MVP — the team's own device is a red YMtech pulse cartridge)**, then green. Use background differencing, brightness and color thresholds, and blob size and shape filtering. **Shots must be detected on the black parts of a target too** (black ink reflects only ~5–10 % of the dot), so the brightness threshold is relative to the local background, and colour is measured as a rise over the background colour (warm light or tinted paper must not count as red). | M (red) / S (green) |
| D4 | **Shot de-duplication:** merge a laser pulse that spans several frames into one shot. The merge window and cooldown come from the **measured pulse length** in the laser profile (D14), e.g. cooldown = pulse length + 2 frame intervals. Default ~150 ms if no profile exists. | M |
| D4b | **Continuous-beam** mode for laser pointers and the SIRT "take-up" laser: a shot is registered on beam onset, or through an external trigger. | S |
| D5 | Handle **rolling shutter**: a short pulse may show up as a partial band in only one frame. Locate the hit sub-pixel from the blob centroid. | M |
| D6 | **Detection mask:** ignore everything outside the target area, plus user-painted ignore zones (reflections, lamps). | M |
| D7 | **Sensitivity calibration:** the user fires 3–5 test shots and the app picks the thresholds itself. Manual slider as a fallback. | M |
| D8 | Reject **mains-light flicker** (50/100 Hz in Europe, 60/120 Hz in the US) and slow ambient light changes. | M |
| D9 | Feedback latency from laser pulse to on-screen marker under 100 ms. Optional sound or vibration per shot. | M |
| D10 | Per-device detection profile (saved camera settings), so the next session's setup is a single tap. | S |
| D11 | Multi-shooter by **laser color** (red vs green), or by target zone. | S |
| D12 | Infrared lasers (most phone cameras block IR, so this works only on some devices). Mark as experimental. | C |
| D13 | External USB (UVC) camera support, so the phone can sit next to the shooter. | C |

| D15 | **Lens and zoom selection:** list every back camera (wide, ultra-wide, tele) and allow zoom (`CONTROL_ZOOM_RATIO`). Save the choice in the setup. Needed when the phone stands next to the shooter, far from the target. | M |
| D16 | **Light disturbances:** (a) a sudden global light change (lamp switched on, curtain opened) re-baselines the detector and creates no shot; (b) a **static light** in view (lamp, laser left on) is masked automatically while it is present; (c) a **blinking light** (router LED, smoke detector) is masked after 3 repeats at the same spot, and the shots it already caused are flagged as suspect; (d) **motion in front of the target** (a hand, sleeve or body; vid4) is not a shot: a laser dot lights up on a still background, so a spot whose surrounding ring changes by more than 15 % of the spot's own rise (at its brightest frame) is dropped; more than 2 new spots in one frame are noise; while the picture is under 25 % of its usual brightness (lens covered) nothing counts. | M |
| D18 | **Click confirmation by microphone (optional, off until the user enables it):** listen for the gun's trigger/striker click. A visible shot with a click is marked *heard* and its time is refined to ~1 ms (audio is far more precise than a 30/60 fps frame). A click like the learned shot clicks but with no dot is a *possible miss* (heard, not seen; S6) for the user to confirm. Audio **never creates or deletes a shot by itself**: other clicks (cocking, handling, other people) exist, and at a distance or in a noisy room the click may be inaudible. The audio↔camera latency is learned from the first matched shots (no per-phone constant). The app's own beeps are ignored. Audio is processed in memory and never stored. **D18b (setting, on by default with click confirmation): "Count only shots with a click"**, so audio does remove unconfirmed spots: each shot is held until its click window has passed (≈0.4–0.7 s) and dropped without a click; string ends (time limit, idle) wait 0.8 s for held shots, par beeps do not. Turn it off when the phone cannot hear the trigger. | S (1.0); M for the core algorithm |
| D17 | **Debug clip recorder:** record the raw detection frames of the target area plus all camera metadata to a clip file (`.odfclip`), for bug reports and for the test corpus (N8). | M |

#### D14 — Laser profiler (measure the laser pulse with the camera) · **M**

A built-in tool that measures the laser device's pulse with the phone camera. It saves the result to the laser device profile (H3). Detection then uses the measured values instead of guessed defaults.

| ID | Requirement | Pri |
|---|---|---|
| D14.1 | **Guided measurement:** the user points the phone at a plain wall or target from 1–3 m and fires N shots (default 10). The app shows progress ("shot 4/10 measured") and discards unclear samples. | M |
| D14.2 | **Fast capture:** measure at the highest frame rate a normal camera session offers (often 60, sometimes 120 fps), with a short fixed exposure, analyzed live. Show the frame rate used, because it limits precision. | M |
| D14.2b | **High-speed capture:** Camera2 *constrained high-speed* (120/240 fps) through a video encoder, decoded and analyzed afterwards, for ±2–4 ms precision. | S |
| D14.3 | **Pulse length:** for each shot, find the first and last frame where the dot is visible. Pulse length ≈ (last − first + 1) × frame interval, with an error of ± 1 frame. | M |
| D14.4 | **Sub-frame precision:** use rolling-shutter timing (`SENSOR_ROLLING_SHUTTER_SKEW`, frame timestamps, exposure time). The image row where the dot appears or disappears gives the onset and offset time within a frame. Works when the device reports these values; otherwise fall back to D14.3. | S |
| D14.5 | **Statistics:** report mean, min, max and standard deviation of the pulse length across shots, plus the measurement resolution. Flag inconsistent pulses (a weak battery or loose contact often shows as short or flickering pulses). | M |
| D14.6 | **Spot properties:** also measure the dot's color (hue/saturation range), its peak brightness and its size in pixels at the measured distance. These seed the detection thresholds (D3, D7). | M |
| D14.7 | **Pulse type:** classify the device as *pulse* (one flash per shot), *multi-pulse* (several flashes per shot) or *continuous beam* (D4b), and set the detection mode to match. | M |
| D14.8 | **Use the results:** detection derives its settings from the saved profile: merge window and cooldown (D4); minimum fps and maximum exposure gap needed to never miss a pulse (D2); rolling-shutter band handling (D5). | M |
| D14.9 | **Compatibility check:** after measuring, tell the user whether this phone can reliably catch this laser. For example: "Pulse 18 ms, but at 30 fps with 10 ms exposure a pulse can fall between frames. Use 60 fps or longer exposure." The setup wizard (U1) shows a warning if the conditions get worse. | M |
| D14.10 | **Battery health:** keep a history of each laser's measurements, and warn when the pulse gets shorter or dimmer over time ("replace the cartridge battery"). The app can re-check the pulse silently from normal shots during sessions. | S |
| D14.11 | **Export:** save the measurement (stats plus optional raw clip) as a file. It can be shared with the project as a public laser device profile, and the clip can go into the test corpus (N8). | S |
| D14.12 | **Built-in profiles:** ship known profiles for common lasers (starting with the **YMtech red cartridge**, measured by the team), so users can skip the measurement. They can still re-measure their own unit. | S |

### 4.2 Target registration and geometry

| ID | Requirement | Pri |
|---|---|---|
| T1 | **Perspective correction:** compute a homography that maps camera pixels to real target coordinates in millimetres. The phone does not have to be square to the target. | M |
| T2 | Registration by **tapping the 4 corners** of the target in the preview. | M |
| T3 | **Automatic registration** through 4 solid black corner dots (14 mm) printed on our targets, found by the same search as drawn dots (T12), plus automatic re-registration after movement (T11). Until 0.3 the sheets carried ArUco squares; their centres are where the dots are now, so old printouts keep working. | S |
| T4 | **Built-in printable target library** (PDF export, A4 and US Letter, true scale; **share as PDF or 300 dpi PNG** to print on a computer): ISSF 10 m air pistol, 25 m precision/rapid, 50 m pistol, 10 m air rifle; IPSC/USPSA silhouette (A/C/D zones); IDPA; dot drill / "dot torture"; simple bullseye; grid/zeroing target; multi-target sheets. | M (bullseye, ISSF AP, IPSC) / S (rest) |
| T5 | **Target scaling / simulated distance:** print a target at reduced scale so it matches the real target at the real distance (e.g. a 25 m target shot at 3 m). Scoring and group metrics are reported at the simulated distance. Required in the MVP, because full-size IPSC targets don't fit on A4/Letter. | M |
| T6 | **Custom targets:** import an image or PDF, set its real size, and draw scoring zones (circles, polygons) with point values. Shareable as a file (JSON plus image). | S |
| T8 | **Print scale check:** every printed target has a 100 mm check bar. On the first print, the app asks the user to measure the bar and enter the real length. *Scores are not affected by a wrong print scale,* because registration uses the printed markers, which scale together with the rings. The correction (stored per printer) fixes physical sizes and angular values (cm, MOA, MIL). Outside 90–110 % the user is asked to reprint at actual size. | M |
| T9 | **Any sheet** mode for users without a printer or with their own targets: register any rectangle of known size (A4, Letter or custom). Scoring is group-only, with an optional aim point set by tapping. | M |
| T10 | **Setup quality check:** after registration, compute the target resolution (px/mm) and the view angle. Warn when precision will suffer, with a concrete fix ("zoom in", "move the phone closer", "less steep angle"). | M |
| T11 | **Movement detection:** compare small image patches at the registration points about twice a second. Small shifts are followed automatically (sub-pixel); shadows over the points are ignored. Only a large move pauses scoring, flags affected shots and asks the user to find the target again. | M |
| T12 | **Own target with 4 drawn dots** (US-39): the user draws 4 black dots around any target and enters their spacing. The app finds the dots on the live picture (any light, the shooter's shadow, dim rooms, perspective) and the user only confirms. Printed targets carry 4 solid corner dots and use the same automatic search (T3). Manual taps snap onto the dots. | M |
| T7 | Multiple targets in one camera view (up to ~9 zones, as LASR does) for transitions and multi-target drills. | S |

### 4.3 Scoring

| ID | Requirement | Pri |
|---|---|---|
| S1 | Ring scoring (integer) with **ISSF line-touch rule** (the hit counts as the higher ring if any part of the simulated bullet hole touches the line; caliber is configurable). | M |
| S2 | Decimal scoring (10.9 style). | S |
| S3 | Zone scoring for IPSC (A/C/D with Major/Minor), IDPA (down-zero, −1, −3) and custom point zones. Hit factor = points / time. | M (IPSC) / S (IDPA, custom) |
| S4 | Show each hit as a correctly-sized bullet hole for the chosen caliber. | M |
| S6 | **Misses:** a hit outside every scoring zone but inside the detection area is recorded as a miss *with its position*. In drills, shots missing when the string ends count as misses. The IPSC miss penalty (−10) is 1.0. | M |
| S5 | Manual correction: delete a false shot, add a missed shot by tapping, move a shot. Edits are flagged in the session log. | M |

### 4.4 Shot timer and drill engine

| ID | Requirement | Pri |
|---|---|---|
| R1 | **Free practice** mode: unlimited shots, live markers, running stats. | M |
| R2 | **Shot timer:** "Make ready / Standby" voice prompts, **random start delay** (configurable range), start beep, then first-shot time, **split times** and total time. The beep time comes from the audio output timestamp (latency compensated). Shots before the beep are flagged **early** (false start). Shots beyond the drill's count are flagged **extra**. Missing shots count as **misses** when the string ends. | M |
| R3 | **Par time** (one or more par beeps) and a time limit per string. | M |
| R4 | **Drill definitions as data** (JSON/YAML): number of strings, shots per string, targets/zones, start delay, par times, scoring rule, pass criteria. Ship the built-in drills as editable files. | S |
| R5 | Built-in drills (the MVP ships a starter set: free practice, timed 5/10-shot strings, par drill, Bill drill, draw to first shot, 10-shot precision; the full first set is S): fixed-count precision string (5/10 shots), timed/rapid fire strings (ISSF-style 150 s / 20 s / 10 s), Bill drill (6 shots, 1 target), draw to first shot, dot torture, multi-target transitions, "reload" drill (a shot, a pause, a shot), reaction/random target call-out (voice names the zone to hit). | S |
| R6 | **Per-shot start mode** for dry fire: each shot gets its own start beep after the shooter has reset the trigger or racked the slide (confirmed by a tap, the volume key or a pause). The app reports the reaction time per shot, so manual reset time never pollutes the timing. | S |
| R7 | Import and export drills as files. Community sharing through a Git repo of drill files (no server). | C |
| R8 | Guided training plans / progression (Mantis-style "journey"): a sequence of drills with pass criteria that unlock the next step. | C |
| R9 | Head-to-head mode for 2 shooters (alternating turns, or split by laser color). | C |
| R10 | Moving or appearing targets on a second screen (Chromecast / HDMI / second Android device), like a projector arena. | C |

### 4.5 Analysis and feedback

| ID | Requirement | Pri |
|---|---|---|
| A1 | Per-string stats: shot count, score, **group size (extreme spread)**, **mean radius**, **group centre (MPI) offset** from the point of aim (x/y), in **mm / in / MOA / MIL** at the actual or simulated distance. | M |
| A2 | **Shot sequence** view: numbered hits, replay in order, with a timeline of splits. | M |
| A3 | **Sight correction suggestion:** "move the point of impact 2.3 MOA up, 1.1 MOA right". With a click value entered, it shows clicks. | S |
| A4 | **Diagnostic / error-pattern feedback:** a pistol correction wheel (mirrored for left-handed shooters, from H3) that maps where groups land to likely causes (e.g. low-left → jerking the trigger or anticipating recoil, for a right-hander). Present it as a hint, not a diagnosis. | S |
| A5 | Group shape: dispersion ellipse, horizontal vs vertical spread, flyer detection. | S |
| A6 | **Heat map** of hits across a session or a date range. | S |
| A7 | **Progress over time:** charts of score, group size and splits per drill/firearm, plus personal bests. | S |
| A8 | **Virtual spotter:** optional voice readout after each shot or string ("nine, low left, split 0.42"). | S |
| A9 | Short **video clip around each shot** (ring buffer, ~2 s before and 1 s after), for reviewing the sight picture or trigger press when a second camera or phone films the shooter. | C |
| A10 | Integration with external motion sensors / muzzle-trace devices (open protocols only). | C |

### 4.6 Sessions, data and export

| ID | Requirement | Pri |
|---|---|---|
| H1 | Every session is saved locally: date, firearm profile, laser device, distance, target, drill, every shot (time, x/y in mm, score, edited flag). | M |
| H2 | History list with filters (drill, firearm, date). Open any past session to see its full analysis. | M |
| H3 | **Profiles:** shooters (name, **handedness**), firearms (name, caliber, sight/optic, click value), laser devices (name, color, pulse type, **measured pulse length and spot properties from D14**, measurement history). | M (single shooter) / S (multi) |
| H4 | Export a session as an image (target plus stats, for sharing), CSV, and JSON (documented open schema). | M (image, CSV) / S (JSON) |
| H5 | Full backup and restore to a single file (no cloud dependency). Optional user-chosen sync folder (e.g. via Android Storage Access Framework). | S |
| H6 | Session notes / tags (e.g. "new grip", "tired"). | S |
| H7 | PDF training report for a date range (useful for instructors). | C |

### 4.7 Setup and usability

| ID | Requirement | Pri |
|---|---|---|
| U1 | **Setup wizard** in ≤ 3 steps: (1) mount the phone and frame the target, (2) register the target, (3) fire a test shot. On first use with a new laser, it first runs the laser profiler (D14). Show clear pass/fail indicators (target found, exposure OK, fps OK, laser seen). | M |
| U2 | Live **diagnostics overlay** (fps, exposure, threshold, the raw detection mask) for troubleshooting. | M |
| U3 | Placement guidance: recommended distance and angle, glare warnings, "the phone moved" warning. | S |
| U4 | Keep the screen on during a session. Big and readable from 3–5 m away (the shooter is far from the phone). High-contrast "range mode". | M |
| U5 | **Hands-free control (basic):** start the next string with a big on-screen button, the **volume keys** (this also covers cheap Bluetooth selfie remotes, which send volume-up), or automatically after a configurable pause. | M |
| U5b | **Hands-free control (advanced):** voice command ("start"), or shooting a "start" zone on the target. | S |
| U6 | Dark/light theme. Localization-ready (English first; Czech and others through community translation). | S |
| U8 | **Placement modes:** "beside me" (phone next to the shooter, zoomed onto the target → normal UI) and "at the target" (phone near the target → range mode, U4). The setup wizard asks which one and adapts its advice and layout. | M |
| U9 | **Audio route check:** detect Bluetooth audio output (high, unpredictable latency) and, for timed drills, warn the user and offer to play the beeps on the phone speaker. | M |
| U10 | **Units and region:** metric or imperial units, and the mains frequency (50/60 Hz, for D8). Both are taken from the device region, and the user can change them. | M |
| U7 | Built-in safety notice: check the firearm is unloaded, keep live ammo out of the room. Shown on first run and easy to reach later. | M |

## 5. Non-functional requirements

| ID | Requirement |
|---|---|
| N1 | **Detection accuracy:** ≥ 99 % of shots detected, and ≤ 1 false shot per 500, under the documented conditions (indoor, no direct sunlight on the target, 2–7 m, supported device). Verified with a recorded test-video corpus (see N8). |
| N2 | **Position accuracy:** hit location error ≤ 2 mm on the target at 5 m with a mid-range phone, after registration. |
| N3 | **Latency:** under 100 ms from pulse to marker; analysis on string end under 500 ms. |
| N4 | **Offline-first:** every feature works without a network. No account. **No telemetry or ads.** No network permission in the default build. |
| N5 | **Device support:** Android 8.0 (API 26)+; graceful fallback when manual camera controls (Camera2 FULL/LEVEL_3) are not available. Publish a device compatibility list maintained by users. |
| N6 | **Battery/thermal:** a 30-minute session must not overheat a mid-range phone. Process only the target area (ROI) and keep the preview cheap. Watch the thermal status; when it rises, lower the fps, tell the user, and recheck the D14.9 detection guarantee. |
| N7 | **Open source:** permissive or copyleft license (to decide), reproducible builds, distribution on **F-Droid** and GitHub Releases (Google Play optional). |
| N8 | **Testability:** the detection pipeline runs on recorded video files and image sequences, so the same algorithm can be regression-tested on a PC/CI with a growing corpus of real recordings from contributors. |
| N9 | **Extensibility:** targets, drills and scoring rules are data files, not code. Detection is a pluggable module (new laser types, sensors). |
| N10 | **Interruption and crash safety:** every shot is written to the database the moment it is scored. A phone call, a switch to another app, a screen lock or a crash marks the running string as *interrupted*. On return, the app offers to resume with a quick movement check (T11) or to end the session. |
| N11 | **Security and least privilege:** the only runtime permissions are CAMERA and, **only if the user enables click confirmation (D18)**, RECORD_AUDIO (plus the install-time VIBRATE). There is **no INTERNET permission**, no storage permission and no exported components except the launcher. No cloud backup. Imported files are treated as untrusted. Camera frames are never stored without an explicit user action. The release build is minified, with verified dependencies. A CI check fails the build if any other permission appears. Details: IMPLEMENTATION_PLAN §11. |

## 6. Technical approach

See [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) (stack, detection algorithm, security), [CODE_STRUCTURE.md](CODE_STRUCTURE.md), [UI_SPEC.md](UI_SPEC.md) and [USER_SCENARIOS.md](USER_SCENARIOS.md).
In short: Kotlin, Jetpack Compose, Camera2, and a pure-Kotlin detection core that also runs on a PC over recorded clips. No OpenCV and no NDK in the MVP. Room for storage. No network.

## 7. Release plan

1. **MVP (0.1)** — covers **precision and practical shooting equally**, red pulse cartridge only: D1–D9 (red), D14 (M items), D15–D17, T1–T2, T4 (bullseye, ISSF AP, IPSC), T5, T8–T11, S1, S3 (IPSC A/C/D + hit factor), S4–S6, R1–R3, R5 (starter set), A1–A2, H1–H4 (M parts), U1–U2, U4, U5, U7–U10, N1–N11.
2. **1.0:** auto-registration and re-registration with markers, per-shot start mode, scaled targets and simulated distance, custom targets, multi-target, drill engine with the built-in drills, IPSC/IDPA scoring, sight correction, error-pattern feedback, heat map, progress charts, virtual spotter, backup/restore, hands-free control, F-Droid release.
3. **Later:** IR and USB cameras, training plans, head-to-head, second-screen moving targets, video replay, sensor integration, community drill repo, PDF reports.

## 8. Out of scope

- Live-fire hole detection (paper or steel) — a different problem with different optics.
- Projectile ballistics simulation beyond simple angular scaling.
- Cloud accounts, leaderboards and social features (they may come later through optional, self-hostable sync).
- Selling hardware or tying the app to one laser brand.

## 9. Decisions and open questions

### Decided
| Date | Decision |
|---|---|
| 2026-11-09 | **Platform:** Android. |
| 2026-11-09 | **Name: OpenDryFire.** Before publishing, check EUIPO/USPTO, Google Play, F-Droid and GitHub for conflicts. A quick web search found none. |
| 2026-11-09 | **License:** GPL‑3.0. This lets us port and adapt ShootOFF code (keep its copyright headers). |
| 2026-11-09 | **Reference laser:** **YMtech red laser cartridge** (one pulse per trigger pull). Detection is tuned for it first; other devices come after. |
| 2026-11-09 | **MVP focus:** precision (rings, groups) **and** practical (IPSC zones, timer, splits) equally. |
| 2026-11-09 | **MVP is paper-only.** Second-device/screen modes (R10) stay in "Later". |
| 2026-11-09 | **Process:** 1) requirements (this doc) → 2) implementation plan → 3) implementation. |
| 2026-11-09 | **Shots on the black of the target must be detected** (D3): background-relative luma threshold + colour rise over the background colour. Verified on a 120 fps recording (one shot fully inside the black). |
| 2026-11-09 | **Click confirmation (D18)** added at the user's request, as confirmation and miss hint only. Two recordings: every laser shot had a click 150–205 ms after the camera time (stable within ±3 ms per phone/recording). |
| 2026-11-09 | **Automatic registration from 4 drawn dots (T12, US-39)** at the user's request, after a new angle and light broke the manual flow. Target size and view angle become warnings, not blockers. |
| 2026-11-09 | **The shooter's shadow is expected on the target.** Detection, registration and movement checks must work with it (verified on vid3: shadow over the target for the whole clip, 6/6 shots, 0 false). |
| 2026-11-09 | **Temporary debug recording (US-41)**: video + sound to the gallery for bug reports; off by default, to be removed after the field tests. |
| 2026-11-10 | **False shots from motion (D16d) and "only shots with a click" (D18b)**, after the user saw false shots even with the microphone on. vid4 (new daylight; a no-shot clip with the user's shirt, fingers over the bull and a covered lens) gave 16 false spots; now 0, with every real shot in vid1–vid4 kept. The microphone used to only annotate shots, which is why it did not help. |
| 2026-11-10 | **Printed targets carry solid black corner dots instead of ArUco squares (T3), and targets can be shared as PDF/PNG (T4)**, at the user's request: the app's registration looks for dark dots, and the user prints from a computer (sends the file with Signal). The dots sit at the old marker centres, so older printouts still register. |
| 2026-12-20 | **The app measures its real camera speed and warns when it is too low (D2).** On the user's Pixel 8a a session analysed 1 picture per second and counted no shots, while the same detector found 29/29 shots in the phone's own videos of the same setup (vid6). The detection method stays. |
| 2026-12-22 | **A hand over black print (D16e) and slide noise (D18c)**, after vid7 (the user waving over the target, 4 shots, slide pulled between them). A hand is as bright as paper, so only the bull and corner marks lit up; now the colour rise around a spot counts too (real shots ≤ 0.09 of the spot, hand ≥ 0.75, limit 0.35), and so do many rejected spots at once. A trigger is one click out of silence (≤ 0.02 before it); a series of loud clacks is the slide and neither confirms a shot nor asks about a miss. |
| 2026-12-22 | **The draw drill starts its next round by itself** (default 5 s after the shot, adjustable, can be switched off), 10 rounds per Start. |

### Still open
1. ~~**YMtech pulse length.**~~ **Measured 2026-11-09** from a Pixel 8a 120 fps slow-motion clip (`corpus/raw/vid2`, metadata `com.android.capture.fps = 120`): the dot is visible in 2 consecutive frames for 4 of 5 shots and 4 frames once, so the pulse is **≤ 16.7 ms** (typically one pulse straddling a frame boundary). At 30 fps it shows in a single frame. A 240 fps clip would narrow it further.
2. The YMtech model/caliber. Note it in the test corpus metadata.

## 10. Reference open-source code (read these before you build)

> **License note:** ShootOFF is GPL‑3.0 and HomeLESS is GPL‑2.0+. Studying their ideas is fine.
> **Copying or porting their code makes our app GPL too** (this matters for open question 2).
> python-laser-tracker is MIT.

### ShootOFF — [github.com/phrack/ShootOFF](https://github.com/phrack/ShootOFF) (Java, GPL‑3.0, last push 2021‑08)
The most relevant reference. Code paths are on the `master` branch.

| Area | Where to look | Why it matters for us |
|---|---|---|
| Shot detection | [`camera/shotdetection/`](https://github.com/phrack/ShootOFF/tree/master/src/main/java/com/shootoff/camera/shotdetection): `FrameProcessingShotDetector`, `JavaShotDetector`, `PixelClusterManager`, `PixelCluster` | Per-pixel brightness tracking, pixel clustering into shots, and red/green color classification. Years of real-world tuning went into this. Reference for D3–D8. |
| Native detector | `camera/shotdetection/NativeShotDetector.java` | How they moved the hot loop out of Java. Relevant to our NDK decision. |
| Perspective / real-world units | [`camera/perspective/PerspectiveManager.java`](https://github.com/phrack/ShootOFF/blob/master/src/main/java/com/shootoff/camera/perspective/PerspectiveManager.java) | Converts camera pixels to real distances and sizes. Reference for T1, T5. |
| Auto-calibration | [`camera/autocalibration/AutoCalibrationManager.java`](https://github.com/phrack/ShootOFF/blob/master/src/main/java/com/shootoff/camera/autocalibration/AutoCalibrationManager.java), [`targets/PerspectiveCalibrationPattern.pdf`](https://github.com/phrack/ShootOFF/blob/master/targets/PerspectiveCalibrationPattern.pdf) | Checkerboard detection → automatic registration. Reference for T3. |
| Training exercises | [`plugins/`](https://github.com/phrack/ShootOFF/tree/master/src/main/java/com/shootoff/plugins): `TrainingExerciseBase`, `ParForScore`, `ParRandomShot`, `RandomShoot`, `ShootForScore`, `TimedHolsterDrill`, `ISSFStandardPistol`, `SteelChallenge`, `DuelingTree`, `ShootDontShoot`, `BouncingTargets` | The exercise API (hooks for shot, reset, target change) and concrete drill logic. Reference for R2–R5, R9. |
| Targets as data | [`targets/`](https://github.com/phrack/ShootOFF/tree/master/targets): `*.target` files (IPSC, USPSA, ISSF, bullseye, steel, plate rack, `POI_Offset_Adjustment`, `Reset`) | Target and scoring-zone file format. Note the **`Reset` target** ("shoot here to restart") — the same idea as our U5 — and the **POI offset** target, which relates to A3. Reference for T4, T6. |
| Courses | `courses/` | Saved multi-target layouts. Reference for T7. |
| Session recording | `camera/recorders/`, `session/` | Event log plus video around each shot. Reference for A9, H1. |
| Headless / remote control | `headless/`: `HeadlessServer`, `BluetoothServer`, `QRCodeListener`, `protocol/` | Phone-as-remote over Bluetooth/QR pairing. Reference for U5 and the second-device mode (R10). |
| Docs | [Wiki](https://github.com/phrack/ShootOFF/wiki): [Projector Arena](https://github.com/phrack/ShootOFF/wiki/Using-the-Projector-Arena), Creating Training Exercises, Recording and Viewing Sessions, [Alternative Software](https://github.com/phrack/ShootOFF/wiki/Alternative-Software), FAQ | Setup pitfalls that real users hit, and the exercise authoring guide. |
| Project site | [phrack.github.io/ShootOFF](https://phrack.github.io/ShootOFF/) | Overview and supported hardware. |

### HomeLESS — [github.com/laabicz/HomeLESS](https://github.com/laabicz/HomeLESS) (Processing, GPL‑2.0+, last push 2014)
- `HomeLESS_Hit_Analyzer/`: a simple webcam laser-hit analyzer for paper targets. A compact read compared to ShootOFF.
- `The_Bubbles_TD/`: projected moving-target game (reference for R10).
- DIY "LaBr-gun" documentation, plus papers from UNOB Brno:
  [Hit Analyzer 0.2](https://lib.unob.cz/UNOB_CZ/UNOB/VEDA/VEREJNE_DOSTUPNE_VYSLEDKY_VYZKUMU/2015/SW%20HomeLESS-Shooting-Analyzer-0_2-01.pdf),
  [Hit Analyzer 1.3a](https://lib.unob.cz/UNOB_CZ/UNOB/VEDA/VEREJNE_DOSTUPNE_VYSLEDKY_VYZKUMU/2016/HomeLESS-HA-2016-1_3a.pdf).
- Coverage: [Hackaday, 2014](https://hackaday.com/2014/11/20/open-source-laser-shooting-simulator).

### Smaller references
- [bradmontgomery/python-laser-tracker](https://github.com/bradmontgomery/python-laser-tracker) (MIT): minimal OpenCV laser-dot tracking with HSV thresholds. Good for quick prototyping of D3.
- [msc0v0/detect-a-laser-pointer_winter-hack](https://github.com/msc0v0/detect-a-laser-pointer_winter-hack): another small laser-dot detector.
- Paper: *Image Processing for Laser Impact Detection in Shooting Simulators* (LID‑ESMIC) — [PDF](https://www.redalyc.org/journal/3442/344281653008/344281653008.pdf). An academic detection method. Useful for N1/N8 test methodology.
- MathWorks example: [real-time blob analysis for target practice](https://www.mathworks.com/help/fixedpoint/ug/real-time-image-acquisition-image-processing-and-fixed-point-blob-analysis-for-target-practice-analysis.html). Its notes on webcams missing hits because of low frame rate are relevant to D2/D5.

### Commercial apps worth studying (UX only, no code)
[LaserHIT setup guides](https://www.laserhit.com/blog/2025/11/5/express-setup-two-steps-to-trustworthy-practice) and
[drill design](https://www.laserhit.com/blog/2025/12/25/how-drills-work-from-setup-to-measured-results),
[Mantis Laser Academy Training Journey](https://mantisx.com/blogs/news/mantis-laser-academy-introducing-the-training-journey),
[LASR overview](https://www.concealedcarry.com/lasr),
[Strikeman review](https://shootingillustrated.com/content/review-strikeman-laser-training-system).
