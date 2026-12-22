# OpenDryFire: using a different phone

This doc lists what can differ when OpenDryFire runs on a phone other than the reference **Google Pixel 8a**, and for each item:
- what the app does about it automatically;
- what the user has to do;
- what a developer has to check.

Use it as a checklist when you bring up a new device, or when a user reports "it doesn't work on my phone".

Legend: **Auto** = handled in code at runtime · **User** = a setup step does it · **Dev** = needs checking or code on new hardware.

## 1. Reference values (Pixel 8a, measured 2026-11-09)

| Quantity | Value | Source |
|---|---|---|
| Video recording rate | 30 fps (normal), 120 fps slow motion (`com.android.capture.fps = 120` in the MP4) | `corpus/raw/vid1`, `vid2` |
| YMtech red dot on white paper | single frame at 30 fps; ΔY 35–83, colour rise 14–28 (auto exposure, bright wall) | vid1 |
| YMtech pulse length | ≤ 16.7 ms (2 frames at 120 fps, once 4) | vid2 |
| Dot on black ink | ΔY ≈ 10–30 at the planned exposure, still a clear red rise | vid2, synthetic test |
| Audio click vs camera, in the **recorded video files** | +151…+205 ms (stable within ±3 ms per recording) | `detector-cli fuse` |
| Mic noise floor between sounds | ~1e-5 FS (noise suppression gates silence) | vid1 |
| Click spectrum | centroid ≈ 8 kHz, 70–90 % of energy above 4 kHz, decay 10–45 ms | vid1 |

The **in-app** audio↔camera latency is a different number from the video-file one. The video file includes encoder and muxer delays; the app uses `AudioRecord` and Camera2 timestamps directly. In both cases the app **learns** it, so no number is hard-coded.

## 2. Audio (click confirmation, D18)

| # | What differs | Auto / User / Dev | What happens |
|---|---|---|---|
| A1 | **Audio↔camera latency** (offset between the click and the camera onset) | Auto | `ShotAudioFusion` starts with a wide window (−300…+450 ms), takes the strongest click, and after 3 matches uses the median offset of the last 15 shots with a ±40 ms (or 3·MAD) window. A phone whose latency is outside −300…+450 ms will never match. **Dev:** check `fuse` output or the diagnostics value "learned offset". If it's outside the range, widen `FusionConfig.initialMin/MaxOffsetNs`. |
| A2 | **Latency drifts during a session** (Bluetooth mic, thermal, audio HAL buffer changes) | Auto | Median over the last 15 matches follows slow drift. A sudden jump > window → shots become `NotHeard` until 3 new matches (only confidence changes, no shots lost). **Dev:** if a device jumps often, reset the learned offset on `AudioDeviceCallback` route changes. |
| A3 | **`AudioRecord.getTimestamp(TIMEBASE_BOOTTIME)` unsupported or wrong** | Auto + Dev | Falls back to read-time minus buffered duration (jitter ≈ one buffer, 5–20 ms). The learned offset absorbs the constant part. **Dev:** log `getTimestamp` results in diagnostics; if the timestamps run at a wrong rate (drift > 1 ms/min), use the fallback. |
| A4 | **Mic processing** (noise suppression, AGC, "voice" filters cutting > 4 kHz) | Auto + Dev | Prefer the `UNPROCESSED` source when `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED` is true, otherwise `VOICE_RECOGNITION` (no AGC). If a phone low-passes the mic at 4 kHz, clicks lose their high-band share. **Dev:** check `highFraction` of matched clicks; if < 0.35, lower `ClickDetectorConfig.highPassHz`/`minHighFraction` for that device class, or make them follow the median of matched clicks. |
| A5 | **Sample rate** (44.1 vs 48 kHz, some only 16 kHz) | Auto | Everything is derived from `sampleRate`. At 16 kHz the 2.5 kHz high-pass still works but the click's 8 kHz centroid is gone. **Dev:** require ≥ 32 kHz for D18, otherwise show "Click confirmation not supported on this microphone". |
| A6 | **Which microphone** (bottom vs top vs back; the phone may face away from the shooter) | User | Placement next to the target and facing the shooter is best. SCR-07 shows "clicks heard 3/3" after the test shots. |
| A7 | **Distance and room noise** | Auto + User | Adaptive noise floor; audio never deletes shots. `NotHeard` only when clicks are normally heard. User: move the phone closer or turn D18 off. |
| A8 | **Speaker → mic (own beeps)** | Auto | Beeps have 5 ms ramps (a hard edge is a click). The fusion ignores clicks during beep playback + 80 ms using the *actual* beep output time (R2). **Dev:** on devices with long output latency, check that the `BeepPlayed` timestamp is the real output time, otherwise the guard misses. |
| A9 | **Different gun / cartridge** (striker vs hammer, plastic training gun, silent trigger) | User | The learned offset and the matched-click peak are per session. A gun with no audible click simply never gets "heard" and nothing is flagged. |
| A10 | **Mic permission / privacy toggles** (Android 12+ mic kill switch) | Auto | The read returns silence → nothing heard → D18 does nothing. **Dev:** detect all-zero input for 5 s → SCR-07 warning "Microphone is blocked (privacy toggle?)". |

## 3. Camera and detection

| # | What differs | Auto / User / Dev | What happens |
|---|---|---|---|
| C1 | **Max frame rate** at a usable resolution (30 vs 60 fps; high-speed 120/240 only in constrained sessions) | Auto | `ExposurePlanner.chooseStream` picks the fastest stream with width 1280–1920. Timing uncertainty = ±½ frame; with D18 the audio-refined onset helps (~1 ms). SCR-07 shows "timing ±33 ms" for 30 fps. The AE target fps range is set with manual exposure too: a Pixel 8a reported 33 ms frames when only `SENSOR_FRAME_DURATION` asked for 60 fps (vid6), and it is also passed as a session parameter where the camera supports that. `FrameSpeedMeter` compares pictures taken and analysed; below 70 % of the plan the app warns. |
| C2 | **Manual exposure** (`MANUAL_SENSOR` capability missing; LEGACY/LIMITED HAL) | Auto | Planner falls back to AE with exposure compensation and AE lock (`ExposureMode`), with a warning. Thresholds stay background-relative, so detection still works, but blind gaps between frames may miss pulses ≤ 17 ms. `CompatibilityVerdict` explains this. **Dev:** test the YMtech on such a device with the profiler. |
| C3 | **Pulse vs frame gap** (exposure shorter than frame period → blind gap) | Auto | Planner rule: exposure ≥ frame period − pulse min + 2 ms. With the YMtech at ≤ 16.7 ms, the exposure must cover nearly the whole frame. Needs a measured profile (D14) on each phone and laser. |
| C4 | **Rolling-shutter skew** not reported (`SENSOR_ROLLING_SHUTTER_SKEW` missing) | Auto | Assume skew = frame period − exposure (upper bound); onset uncertainty grows by up to one frame. Diagnostics shows "skew: estimated". |
| C5 | **Timestamp source** (`SENSOR_INFO_TIMESTAMP_SOURCE` = UNKNOWN instead of REALTIME) | Auto + Dev | `ClockSync` maps camera time to BOOTTIME by pairing frame arrival with `elapsedRealtimeNanos()` (jitter ≈ a few ms). **Dev:** check that splits from the beep to the first shot look plausible (US-scenario timer test). |
| C6 | **Colour response** (different sensor/ISP: the red dot may be pinker or more orange; strong denoise can smear chroma) | Auto + User | The colour gate is a *rise* over the background colour and scales with the luma rise; test-shot calibration (D7) sets `tColor`. **User:** fire the test shots, including one on the black. **Dev:** if the profiler's `peakColor` is < 8 on a new phone, lower `DetectorConfig.minColorRatio`. |
| C7 | **Chroma subsampling / YUV layout** (pixel stride 1 vs 2, NV12 vs NV21, row padding) | Auto | `ImageFrameView` reads planes by `rowStride`/`pixelStride` and never assumes a layout. **Dev:** unit test with both strides exists. On a new device, the diagnostics "show detection image" must look right. |
| C8 | **Noise reduction / edge enhancement / "AI" processing** | Auto | Requests `NOISE_REDUCTION_MODE_FAST`/`OFF`, `EDGE_MODE_OFF`, video stabilisation **off** (stabilisation crops and shifts the image → the registration breaks). **Dev:** check that `CONTROL_VIDEO_STABILIZATION_MODE` and `LENS_OPTICAL_STABILIZATION_MODE` are really off in the capture result. |
| C9 | **Lens choice / zoom** (logical multi-camera switches lenses during zoom) | Auto + User | The app uses one physical lens. Zoom is digital (crop region) on the chosen lens, so the target image does not jump. After any zoom change, re-registration is required (SCR-06). |
| C10 | **Focus** (fixed-focus phones; AF hunting) | Auto | AF runs once on the target, then locks (`CONTROL_AF_MODE_OFF` with the found distance). Fixed-focus: skip. |
| C11 | **Sensor noise at the planned ISO** (dim rooms) | Auto | Per-pixel noise model; the threshold is max(local threshold, 6·noise). A noisy phone just raises the minimum detectable dot. Shown in SCR-07 "Lighting". |
| C12 | **Thermal throttling** (fps drops after 10–20 min) | Auto | Measured fps is monitored; SCR-09 warns and the planner can drop to a lower stream. |
| C13 | **Mains flicker** (50 vs 60 Hz) | Auto + User | Region → `MainsFrequency`, exposure is a multiple of the flicker period when possible. User can change it in Settings. |

## 4. Audio output (timer)

| # | What differs | Auto / User / Dev | What happens |
|---|---|---|---|
| T1 | **Beep output latency** (10–200 ms between `play()` and sound) | Auto | `AudioTrack.getTimestamp()` gives the real output time; splits are measured from it (R2). Fallback: an estimate + "timer approximate". |
| T2 | **Bluetooth headphones** (150–300 ms extra, variable) | User | SCR-07 warns: "Use phone speaker" or keep with ±0.2 s. |
| T3 | **Vibration motor** | Auto | `VibratorManager` / `Vibrator.hasVibrator()`; haptics off if absent. |

## 5. System behaviour

| # | What differs | Auto / User / Dev | What happens |
|---|---|---|---|
| S1 | **Android version** (minSdk 26) | Auto | APIs above 26 are guarded (`Build.VERSION.SDK_INT`). |
| S2 | **OEM battery savers** killing the camera when the screen dims | Auto | `FLAG_KEEP_SCREEN_ON` during sessions; no background work is needed. |
| S3 | **Camera taken by another app / a call** | Auto | `CameraEvent.Lost` → session paused, movement check on return (US-16). |
| S4 | **Screen size / cut-outs** | Auto | Compose layouts with window insets; range layout is designed for 5 m readability. |

## 6. Bring-up procedure for a new phone (Dev)

1. Install the debug APK, open **Diagnostics** (SCR-17): note camera level, streams, manual sensor, skew, timestamp source, mic sources and sample rates.
2. **Laser profiler** (SCR-08) with 10 shots. Check pulse length and colour, and the `CompatibilityVerdict`.
3. Record a **debug clip** (D17) of 10 shots: 5 on white, 5 on black. Copy it to `corpus/raw/<device>/`, run `detector-cli run` and compare with what you saw.
4. With click confirmation on, fire 10 shots plus 2 deliberate misses off the target: expect ≥ 8 *heard* and 2 *possible miss*. Note the learned offset in Diagnostics. Optionally record a phone video and run `detector-cli fuse <clip> <wav>` (use `--audio-speed` for slow motion: the factor is `capture.fps / playback fps`).
5. If anything is outside the reference ranges in §1, add the device to the table below and adjust defaults only if more than one device needs it.

## 7. Known devices

| Device | Camera | Max fps used | Click latency (video file) | Notes |
|---|---|---|---|---|
| Google Pixel 8a | FULL, manual sensor | 60 (planned), recordings 30/120 | 150–205 ms | Reference device. |
