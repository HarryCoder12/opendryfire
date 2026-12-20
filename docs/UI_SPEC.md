# OpenDryFire — UI Specification

Every screen, its parts and its functions. Requirement IDs refer to [REQUIREMENTS.md](REQUIREMENTS.md); scenario IDs (US-xx) refer to [USER_SCENARIOS.md](USER_SCENARIOS.md). Release column: **MVP** = 0.1, **1.0**, **Later**.

## 1. Design principles

1. **Two viewing distances.** Setup happens at arm's length with a normal UI. Shooting happens 2–7 m away: the screen then shows only what can be read from there (big numbers, high contrast), and actions don't need a tap on the phone (volume keys, auto-repeat).
2. **Show the target, not the camera.** During shooting the app draws a clean vector target with the hits. The camera image is only used in setup and as an optional thumbnail.
3. **Every problem comes with its fix.** Errors and warnings say what to do ("Move the phone closer — the target is too small"), not just what is wrong.
4. **Setup once, then one tap.** The last setup is remembered. "Quick start" reaches a running session in about 2 s when nothing has moved.
5. **No dead ends.** Without camera permission, a printer or a laser profile, the app still offers a way forward (history, print later, any-sheet mode, default detection).
6. **Plain language first.** Results default to "cm at your distance" and score points. MOA/MIL and technical details are opt-in (Settings), and every metric has an info sheet explaining it.
7. **Undo instead of confirm.** Deleting a shot or ending a string shows an undo snackbar. Destructive confirmations only for deleting sessions and profiles.
8. **Accessible.**
   - Touch targets ≥ 48 dp; content descriptions on everything.
   - Shot markers use Okabe–Ito colors **and** numbers.
   - TalkBack announces new shots.
   - Supports font scaling up to 200 % (setup screens scroll).

## 2. Visual system

| Token | Normal mode | Range mode |
|---|---|---|
| Background | Material 3 surface (dark theme default, light available) | Pure black |
| Primary | Orange `#E69F00` (Okabe–Ito) | Same |
| Text | Material on-surface | White, ≥ 7:1 contrast |
| Score numerals | `displayLarge` | 120 sp bold (≈ 2 cm high, readable at ~5 m) |
| Shot markers | Numbered circles at caliber size (min 6 dp), newest = filled orange + white outline, older = sky blue `#56B4E9`, flagged = vermillion `#D55E00` outline with dashes | Same, scaled up |

Iconography: Material icons bundled in the APK (no downloadable fonts or icons, since there is no network).

## 3. Navigation map

```
First run: SCR-01 Welcome & Safety ─► SCR-02 Home
SCR-02 Home
 ├─ Quick start ───────────────► SCR-07 Checks (fast path) ─► SCR-09 Live session
 ├─ New session ─► SCR-03 ─► SCR-04 Placement ─► SCR-05 Framing ─► SCR-06 Registration ─► SCR-07 Checks ─► SCR-09
 │                                                                       (first time with this laser: ─► SCR-08 Profiler ─► back to SCR-07)
 ├─ History ─► SCR-13 ─► SCR-12 Session summary (read-only) ─► export
 ├─ Targets ─► SCR-14 (print, scale check)
 ├─ Drills ─► SCR-15
 └─ ☰ menu: Profiles SCR-16 · Laser profiler SCR-08 · Settings SCR-18 · Diagnostics SCR-17 · Help SCR-19 · Safety SCR-01b
SCR-09 Live session ─► SCR-10 String result (sheet) ─► SCR-11 Shot editor ─► SCR-12 Session summary ─► Home
Camera permission is requested on entering SCR-05 or SCR-08 ─► SCR-20 if denied
```

Back behavior: system back in the setup steps goes to the previous step. In a live session, back = "End session?" with options *End & save* / *Keep shooting* (the session is never lost: N10).

## 4. Screens

### SCR-01 Welcome & Safety · MVP · U7, U10, H3
| Part | Function |
|---|---|
| Page 1 — Welcome | What the app does (one illustration: phone, target, laser), "Works offline. No account. No tracking." |
| Page 2 — Safety (SCR-01b, also reachable from the menu) | Checklist the user ticks: firearm unloaded and checked twice · no live ammunition in the room · safe backstop · phone beside the shooter or beside the target, never behind it. "I understand" is enabled only after all are ticked. The ticked version is stored (`safetyAcceptedVersion`); if the text changes in an update, it is shown again. |
| Page 3 — You | Name (optional, default "Shooter"), handedness (right/left), units (metric/imperial, prefilled from region), mains frequency (50/60 Hz, prefilled from region, with an "Why?" info). |
| Footer | Next / Back, page dots. |

No camera permission is asked here (asked in context, SCR-05).

### SCR-02 Home · MVP
| Part | Function |
|---|---|
| Top bar | App name, ☰ menu (Profiles, Laser profiler, Settings, Diagnostics, Help, Safety). |
| **Quick start card** | Shown if a saved setup exists: target thumbnail, mode (last drill or free practice), placement, "last used 2 days ago". Button **Start** → SCR-07 fast path. Secondary: "Change drill", "New setup". |
| New session | Big button → SCR-03. |
| Unfinished session card | Shown when a session is ACTIVE or INTERRUPTED (app killed, call): "Unfinished session from 20:14" [Resume] [End] (N10, US-16). |
| Last session card | Mini target with hits, score/group, date → SCR-12. |
| Shortcuts row | History · Targets (print) · Drills. |
| Empty state (first use) | "Print a target or use any sheet of paper" → SCR-14 / SCR-03 with any-sheet preselected. |

### SCR-03 New session · MVP · R1–R5, H3, T5, T9
A single scrollable form with sensible defaults (everything prefilled from the last session):
| Part | Function |
|---|---|
| Mode | Segmented: **Free practice** / **Drill**. If Drill: drill picker (list from SCR-15 with name, shots, time). |
| Target | Target picker (thumbnails): built-in targets and **Any sheet** (A4, Letter, custom W×H). The drill can restrict targets (e.g. Bill drill → IPSC). |
| Distance | "I stand __ m from the target" (number + stepper). If the target has a nominal distance: "Simulate ISSF 10 m" toggle → shows the print scale to use ("Print at 30 %") with a link to print it (SCR-14). |
| Shooter / firearm / laser | Chips with the current profile; tap to switch or create (SCR-16 sheet). The laser chip shows "not measured" with a hint to run the profiler (optional). |
| Continue | → SCR-04. |

### SCR-04 Setup: Placement · MVP · U8
| Part | Function |
|---|---|
| Two large illustrated choices | **Beside me** — "Phone on a stand next to you, zoomed onto the target. Best for timer drills: you can read the screen." **At the target** — "Phone 0.5–1.5 m from the target, to the side. Best precision. Results in big numbers." |
| Safety note | "Never put the phone behind the target or in the line of fire." |
| Next | → SCR-05. |

### SCR-05 Setup: Framing · MVP · D15, T10, SCR-20
| Part | Function |
|---|---|
| Camera preview | Full width, live (auto exposure). |
| Lens chips | One per back camera: "Wide 1×", "Tele 3×", "Ultra-wide 0.6×" (from focal lengths). |
| Zoom slider | 1× … max (pinch-to-zoom also works). |
| Framing guide | A translucent sheet outline at the expected size. Hint text: "Fill about half of the frame with the target." |
| Hold steady indicator | "Phone moved" if the image shifts (simple frame difference); recommends a stand. |
| Next | Freezes the frame → SCR-06. |
| Permission | On entry: if the camera permission is missing → rationale dialog → system dialog → if denied, SCR-20. |

### SCR-06 Setup: Registration · MVP · T1, T2, T9
| Part | Function |
|---|---|
| Frozen frame | Zoomable and pannable still image. |
| Instruction | Marker targets: "Tap the **top-left** marker" (then TR, BR, BL), with a mini sheet diagram highlighting which one. Any sheet: "Tap the top-left corner of the paper". |
| Loupe | 3× magnifier above the finger while touching; the snapped point is shown as a crosshair. Snapping failure → the raw tap position is used, with a yellow dot and "Not snapped — tap precisely". |
| Point list | 4 chips, ✓ when placed. Tap a chip to redo that point. Drag to adjust. |
| Overlay | After 4 points: the target outline and rings are projected onto the frame, so the user sees immediately whether it matches. |
| Aim point (any sheet) | Optional: "Tap your aim point" (default: center). |
| Retake | Unfreeze → back to the live preview (SCR-05). |
| Next | → SCR-07. |

### SCR-07 Setup: Checks · MVP · D1–D3, D7, D14.9, T10, U1, U9
A live checklist; each row is ✓ / ⚠ / ✗ with a one-line fix:
| Row | Check | Fix shown on ⚠/✗ |
|---|---|---|
| Target size | `SetupQuality` (px/mm) | "Zoom in" / "Move the phone closer" |
| View angle | `SetupQuality` | "Put the phone more in front of the target" |
| Camera speed | Exposure plan fps, measured fps, dropped frames | "Close other apps" / "This phone can only do 30 fps — timing ±33 ms" |
| Laser compatibility | `minDetectablePulseNs` vs the laser profile | "Run the laser profiler" (if unmeasured) / "Pulse too short for this phone at 30 fps" |
| Lighting | Background luma and noise in detection mode | "Too bright: close the blinds" / "Lamp in view: masked automatically" |
| Sound | Audio route (timed drills only) | "Bluetooth headphones add delay — [Use phone speaker]" |
| Click confirmation (D18, if enabled) | Microphone open, room noise floor, and after the test shots: "3/3 clicks heard" | "Not hearing the clicks — move the phone closer or turn it off" (⚠ only, never ✗) |
| **Test shot** | "Fire 3 test shots at the target — at least one on the black" → each detected shot appears on the mini target, then calibration (D7) | "Not seen — check the laser battery, or aim at the target" → [Try sensitive mode] |
| Ignore zones | Optional: "Mark areas to ignore" → draw rectangles on the dark detection image | — |

Buttons: **Start** (enabled when no ✗ remain; ⚠ allowed), *Re-register* (→ SCR-06).
Fast path (Quick start): the same screen, but it auto-advances to SCR-09 within about 2 s if all rows pass and the movement check confirms the target is where it was; otherwise it stays here and shows what changed.

### SCR-08 Laser profiler · MVP (D14 M items), 1.0 (rest)
| Part | Function |
|---|---|
| Intro | "We'll measure how long your laser flashes, so detection is tuned to it. Takes 1 minute." Laser picker / new laser name. Illustration: phone 1–3 m from a wall. |
| Measuring | Live dark preview, a big counter "Shot 4 / 10", the fps used and the resulting resolution ("60 fps — ±17 ms per shot, averaged"; 1.0: "240 fps — precise" via high-speed capture, D14.2b). A cancel button. |
| Analysis | Immediate in the MVP (frames are analyzed live). 1.0 high-speed: a progress spinner while the clip is decoded. |
| Results | Pulse length "18.4 ms ± 0.9 (min 17.0, max 20.1)", type (single pulse / multi / continuous), color, spot size. A bar per shot (consistency chart), outlier note. |
| Compatibility verdict | ✓ "This phone catches every shot from this laser at 60 fps" or ⚠ with the reason and fix (D14.9). |
| Actions | Save to laser profile · Measure again · (1.0) Export measurement. |
| Errors | "No flashes seen" → tips (aim at a plain wall, dim the room, check the battery). "Irregular pulses" → battery advice (D14.5). |

### SCR-09 Live session · MVP · R1–R3, S4, D9, T11, U4, U5, U8
Two layouts of the same state.

**Normal layout (placement Beside me):**
| Part | Function |
|---|---|
| Header | Drill name / "Free practice", string 2/5, status pill (Ready · Standby · **GO** · Done · Paused). |
| TargetView | Rendered target, numbered hits (newest highlighted), MPI cross after ≥ 3 shots (toggle), zoom to group (double tap). |
| Stats row | Last shot score · total score · shots · group size (cm/MOA) · last split · total time / hit factor (drills). |
| Shot list (collapsible) | #, time, split, score, flags. |
| Controls | Drills: **big start/stop button** (labelled by state: Start · Stop · Next string), Redo string, Pause. Free practice: **New group** (closes the current group as a string and clears the target), Pause. Volume keys do the same as the big button. |
| Camera PiP (optional) | Small live detection image with the ROI outline; tapping it opens diagnostics. |

**Range layout (placement At target, or toggled):** black screen, a huge last score + shot count, the last split under it, a mini target with hits in the corner, the state shown as a full-screen color flash (amber Standby, green GO, blue Done). Tapping anywhere switches to the normal layout for 10 s.

Banners (top, non-blocking, with an action):
- "Target moved — shots paused" [Re-register]
- "Light changed — recalibrating…" (auto-dismiss)
- "Lamp at the left edge masked"
- "Phone is hot — lower frame rate"
- "Camera too slow: 1 of 60 pictures per second. Shots will be missed." (after 3 slow seconds, < 70 % of the planned fps; D2)
- "Bluetooth audio — timing ±0.2 s" [Use speaker]
- "Low battery"

Interruption (N10): on return after a call or app switch → dialog "Session paused. Resume?" [Resume] (runs the movement check) / [End session].

### SCR-10 String result · MVP · R2, R3, S3, A1
A bottom sheet that appears when a string ends (it doesn't cover the target view completely):
| Part | Function |
|---|---|
| Headline | Score or hit factor, total time, pass/fail (if the drill has criteria). |
| Timing | First shot, splits (bar chart), par result. |
| Flags | Early (n), extra (n), misses (n), after-movement shots — each with an info icon. |
| Actions | **Next string** (or auto-repeat countdown "Next in 5 s… [Cancel]") · Redo string · Edit shots (→ SCR-11) · End session. |

### SCR-11 Shot editor · MVP · S5
| Part | Function |
|---|---|
| TargetView (zoomable) | Tap a shot to select it. |
| Selected shot actions | **Delete** (undo snackbar) · **Move** (drag, with loupe) · Restore original. |
| Add missed shot | "+" → tap the position on the target → it is added as MANUAL (flagged, excluded from timing). |
| Footer | Done. All edits are flagged EDITED and visible in history. |

### SCR-12 Session summary · MVP · A1, A2, H1, H4
| Part | Function |
|---|---|
| Header | Date, drill/free practice, target, distance (actual + simulated), shooter, firearm, laser. |
| TargetView | All strings' hits (filter per string), MPI and group circle. |
| Stats | Shots, total score, average per shot, group size (extreme spread), mean radius, offset of the group center ("2.1 cm low, 0.8 cm left"), best and worst string. Drills: hit factor, times, splits per string. |
| Sequence replay | Play button: hits appear in order with their times (A2). |
| Strings list | Per string: score, time, flags; tap → filter. |
| Notes | Free text field (H6, 1.0: tags). |
| Export | Share as image (PNG) · Save CSV (SAF) — H4. |
| Delete session | With confirmation. |

### SCR-13 History · MVP · H2
| Part | Function |
|---|---|
| Filter chips | Drill/free practice · firearm · date range. |
| List | Cards: date, mode, mini target, score / group / time, a status badge (interrupted, edited). |
| Tap | → SCR-12 (read-only, editable shots). |
| Empty state | "No sessions yet — start one" → SCR-03. |
| (1.0) Progress tab | Charts of score, group size and splits over time (A7), personal bests. |

### SCR-14 Target library & print · MVP · T4, T5, T8
| Part | Function |
|---|---|
| Grid | Built-in targets (bullseye, ISSF 10 m air pistol, IPSC) and (1.0) imported custom targets. |
| Target detail | Preview of the whole sheet as it prints (artwork at the chosen scale, the 4 black corner dots, the 100 mm bar), description, real size. |
| Print options | Paper (A4/Letter), scale: "Full size" or "Simulate distance: I stand __ m, simulate __ m" → computed scale (warning if the artwork doesn't fit the paper). |
| Print | Android print dialog via `PrintManager`. A hint before it opens: "Choose **100 % / Actual size**, not 'Fit to page'". Also "Save as PDF" via the same dialog. |
| Share PDF / Share image | Renders the sheet as an exact-size A4 PDF or a 300 dpi PNG (resolution stored in the file) into `cache/exports/` and opens the system share sheet, e.g. to send it to a computer with Signal and print it there. Hint: "print it there at 100 % / actual size". |
| Scale check (first print per printer) | Dialog: "Measure the 100 mm bar on the printout: __ mm" → stores the correction, or recommends reprinting if outside 90–110 mm. |

### SCR-15 Drill library · MVP (built-ins), 1.0 (edit/import)
| Part | Function |
|---|---|
| List | Built-in drills grouped by discipline (precision / practical / fundamentals) with shots, start type and par. |
| Drill detail | Description, how to perform it (steps), target, scoring, pass criteria; "Start this drill" → SCR-03 prefilled. |
| (1.0) Edit / duplicate / import / export | JSON-backed editor with a form UI; imports are validated (§11.3 of the plan). |

### SCR-16 Profiles · MVP (single shooter + firearms + lasers), 1.0 (multi-shooter)
Tabs:
- **Shooters:** name, handedness.
- **Firearms:** name, caliber (for the hole size), sight type, click value (1.0).
- **Lasers:** name, color, measured profile summary, measurement history (D14.10 in 1.0), "Measure" → SCR-08.

### SCR-17 Diagnostics · MVP · D17, N5, U2
| Part | Function |
|---|---|
| Device report | The camera capabilities table (per camera); "Copy as text" for compatibility reports. |
| Live detector | Detection image with candidate pixels highlighted, blobs and ROI; numbers: fps, dropped, frame time (ms), exposure, ISO, noise, thresholds. |
| Clip recorder | Record / stop (red recording indicator), list of clips with size, share (FileProvider), delete. Shows the privacy note: "Clips contain camera images of your target area." |
| Last crash | "Copy crash log" (if a local crash file exists). |

### SCR-18 Settings · MVP · U6, U9, U10
Sections:
- **Units:** length unit, angle unit (MOA/MIL), advanced metrics toggle.
- **Region:** mains frequency.
- **Timer:** random delay range, auto-repeat on/off + delay, sound on/off, prefer phone speaker, voice prompts on/off.
- **Feedback:** haptics, beep per detected shot.
- **Click confirmation (D18):** off by default. Turning it on shows a one-line rationale ("The microphone listens for the trigger click to confirm shots and spot misses. Sound is analysed on the phone and never saved.") and then the system permission dialog. If denied, the switch returns to off with "Microphone permission denied — [Open settings]". Sub-option: "Ask about heard-but-not-seen shots" (on).
- **Session:** show camera PiP, range layout default.
- **Data:** delete all data (MVP); export all as CSV and backup/restore (1.0, H5).
- **About:** version, GPL-3.0 license text, source code location (as text, no link opening needed), third-party licenses, privacy statement ("This app has no internet permission").

### SCR-19 Help & troubleshooting · MVP
Offline articles:
- Getting started; printing correctly;
- placement and lighting;
- "Shots are not detected"; "Phantom shots"; "Timing seems off";
- what the metrics mean;
- safety.

Banners and check rows deep-link to the matching article.

### SCR-20 Camera permission · MVP · §11.1 of the plan
Explains why the camera is needed and that images never leave the phone. Buttons: Grant (system dialog) / Open app settings (if permanently denied) / Not now (→ Home; history, targets and printing still work).

## 5. Shared components

| Component | Used in | Behavior |
|---|---|---|
| `TargetView` | SCR-06 (overlay), 07, 09, 11, 12 | Renders a `TargetDefinition` via `TargetRenderer`, with hits, MPI and group circle. Pinch-zoom. Hit tap callback. |
| `StatTile` | 09, 10, 12 | Label + value + unit; tap → explanation sheet. |
| `ChecklistRow` | 07 | Icon state, title, fix text, optional action button, help deep link. |
| `StatusBanner` | 09 | Queue of banners by priority, max 1 visible + a counter. |
| `Loupe` | 06, 11 | 3× magnifier with crosshair. |
| `BigActionButton` | 09 | ≥ 96 dp tall, label by state, mirrors volume-key actions. |
| `RangeScaffold` | 09 | Black full-screen layout with state color flash. |
| `ShotList` | 09, 12 | Numbered rows with split and flags. |

## 6. UX acceptance targets
- A first-time user with a printed target reaches their first detected shot in **≤ 5 minutes** (excluding printing).
- A returning user goes from Quick start to the first shot in **≤ 15 seconds**.
- Every warning in SCR-07/09 offers an action or a help link.
- Hallway test with 3–5 shooters before release 0.1 (M7); record task times and confusion points.
