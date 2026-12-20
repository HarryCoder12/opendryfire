# OpenDryFire — Code Structure

Companion to [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md). This document describes the modules, packages, classes and interfaces. Signatures are Kotlin sketches; the code is the final authority, and this document is updated in the same PR when a public type changes.

Root package: `io.github.opendryfire` (application ID `io.github.opendryfire`; can still be changed before the first public release).

## 1. Modules

| Module | Type | Depends on | Content |
|---|---|---|---|
| `:core` | Pure Kotlin/JVM library | kotlinx.serialization | Everything that doesn't need Android: geometry, targets and scoring, detection, profiler analysis, exposure planning, drills, file formats. 100 % unit-testable on the JVM. |
| `:app` | Android application | `:core`, AndroidX (Compose, Navigation, Lifecycle, Room, DataStore) | Camera2, audio, persistence, rendering/print, UI, session orchestration. |
| `:tools:detector-cli` | JVM application | `:core` | Runs the detector on `.odfclip` files and synthetic scenes; `eval` against ground truth (N8). |

Rule: **`:core` never imports `android.*`.** Android types are wrapped behind `:core` interfaces (`FrameView`, `TimeSource`) in `:app`.

## 2. `:core` packages

```
io.github.opendryfire.core
├── common     Vec2, IntRect, TimeSource, RandomSource, units, MainsFrequency
├── geometry   Homography, LinearSolver, GroupStatistics, AngleMath, SetupQuality
├── target     TargetDefinition (+ zones, markers, drawing), scoring, TargetPlacement, BuiltInTargets, TargetJson
├── detect     FrameView, FrameMeta, ShotDetector (+ internals), DetectorConfig, events,
│              ExposurePlanner, LaserProfile, PulseProfiler, SensitivityCalibrator,
│              MovementMonitor, MarkerSnapper
├── clip       OdfClipWriter, OdfClipReader (.odfclip format)
├── sim        SyntheticScene (frame generator for tests and the CLI)
└── drill      DrillDefinition, DrillReducer (state machine), results, BuiltInDrills, DrillJson
```

### 2.1 `core.common`
```kotlin
data class Vec2(val x: Double, val y: Double) { operator fun plus(o: Vec2); operator fun minus(o: Vec2); operator fun times(k: Double); fun length(): Double }
data class IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int) { val width: Int; val height: Int; fun contains(x: Int, y: Int): Boolean; fun expand(f: Double, bounds: IntRect): IntRect }
fun interface TimeSource { fun nowNs(): Long }              // always CLOCK_BOOTTIME-based ns
fun interface RandomSource { fun nextLong(fromInclusive: Long, untilExclusive: Long): Long }
enum class LengthUnit { MM, CM, INCH }
enum class AngleUnit { MOA, MIL }
enum class MainsFrequency(val hz: Int) { HZ_50(50), HZ_60(60); val flickerPeriodNs: Long }
object UnitFormat { fun length(mm: Double, unit: LengthUnit): String; fun angle(rad: Double, unit: AngleUnit): String }
```

### 2.2 `core.geometry`
```kotlin
class Homography(private val h: DoubleArray /* 9, row-major, h[8]=1 */) {
    fun map(p: Vec2): Vec2
    fun inverse(): Homography
    fun jacobianAt(p: Vec2): DoubleArray                    // 2x2 d(out)/d(in)
    companion object { fun fromCorrespondences(src: List<Vec2>, dst: List<Vec2>): Homography } // exactly 4 points, DLT
}
object LinearSolver { fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray }   // partial pivoting; throws on singular
data class GroupStatistics(val count: Int, val center: Vec2, val extremeSpread: Double, val meanRadius: Double,
                           val sdX: Double, val sdY: Double, val offsetFromAim: Vec2)
object GroupStats { fun of(points: List<Vec2>, aim: Vec2 = Vec2(0.0, 0.0)): GroupStatistics? }   // null if count < 2
object AngleMath { fun mmToRad(mm: Double, distanceM: Double): Double; fun radToMoa(r: Double): Double; fun radToMil(r: Double): Double }
data class SetupQuality(val pxPerMm: Double, val viewAngleDeg: Double, val targetFrameFraction: Double, val verdict: Verdict, val hints: List<Hint>) {
    enum class Verdict { GOOD, FAIR, POOR }
    enum class Hint { ZOOM_IN, MOVE_CLOSER, LESS_ANGLE, CENTER_TARGET }
    companion object { fun evaluate(imageToPrint: Homography, targetSizeMm: Vec2, frameW: Int, frameH: Int): SetupQuality }
}
```

### 2.3 `core.target`
```kotlin
@Serializable data class TargetDefinition(
    val schema: Int = 1, val id: String, val name: String, val version: Int,
    val sheet: SheetSpec,                    // printable sheet size in mm at printScale 1
    val aimPoint: Vec2Mm,                    // in sheet mm (origin top-left, y down)
    val markers: List<MarkerSpec>,           // empty for any-sheet targets
    val registration: RegistrationKind,      // MARKERS or SHEET_CORNERS
    val zones: List<Zone>,                   // in REAL target mm, relative to aim, y up
    val scoring: ScoringRule,
    val drawing: List<DrawOp>,               // in REAL target mm, relative to aim, y up
    val realSizeMm: Vec2Mm,                  // size of the printed artwork at scale 1
    val nominalDistanceM: Double?,           // the distance the target is designed for (ISSF 10 m) – used for scaled printing
    val defaultCaliberMm: Double,
)
@Serializable data class SheetSpec(val widthMm: Double, val heightMm: Double)
@Serializable data class MarkerSpec(val arucoId: Int, val centerMm: Vec2Mm, val sizeMm: Double)  // since 0.4 a solid dot; arucoId = order TL,TR,BR,BL
@Serializable sealed interface Zone { val id: String; val label: String
    @Serializable data class Circle(...,val radiusMm: Double, val center: Vec2Mm) : Zone
    @Serializable data class Polygon(..., val points: List<Vec2Mm>) : Zone }
@Serializable sealed interface ScoringRule {
    @Serializable data class Rings(val ringOuterRadiiMm: List<Double> /* index 0 = 10 */, val values: List<Int>, val innerTenRadiusMm: Double?) : ScoringRule
    @Serializable data class Zones(val zoneValues: Map<String, ZoneValue>, val order: List<String>) : ScoringRule   // IPSC/IDPA/custom
    @Serializable data object GroupOnly : ScoringRule }
@Serializable sealed interface DrawOp { Circle, Polygon, Line, Text, Rect }          // fill/stroke ARGB, stroke width mm
data class ShotScore(val points: Double, val label: String, val zoneId: String?, val isMiss: Boolean, val isInnerTen: Boolean = false)
interface Scorer { fun score(realMm: Vec2, caliberMm: Double): ShotScore }
object Scorers { fun forRule(rule: ScoringRule, def: TargetDefinition, powerFactor: PowerFactor = PowerFactor.MINOR): Scorer }
class TargetPlacement(val target: TargetDefinition, val printScale: Double, val scaleCorrection: Double) {
    fun sheetToReal(sheetMm: Vec2): Vec2         // flipY(sheet − aim) / printScale — independent of printer scaling (markers scale too)
    fun realToSheet(realMm: Vec2): Vec2
    fun physicalMm(realMm: Double): Double       // real · printScale · scaleCorrection — size on the paper
    fun angleRad(realMm: Double, actualDistanceM: Double): Double
    fun simulatedDistanceM(actualDistanceM: Double): Double = actualDistanceM / printScale
}
object BuiltInTargets { val all: List<TargetDefinition>; fun byId(id: String): TargetDefinition?; fun anySheet(widthMm: Double, heightMm: Double, aim: Vec2Mm?): TargetDefinition }
object TargetJson { fun encode(t: TargetDefinition): String; fun decode(text: String): TargetDefinition /* validates; throws InvalidFileException */ }
```

### 2.4 `core.detect`
```kotlin
data class FrameMeta(val index: Long, val sensorTimestampNs: Long, val exposureNs: Long, val frameDurationNs: Long,
                     val rollingShutterSkewNs: Long, val iso: Int, val sensorRows: Int, val cropTop: Int)
interface FrameView {                         // a YUV_420 frame, implemented over android.media.Image in :app and over arrays in tests
    val width: Int; val height: Int; val meta: FrameMeta
    fun copyLumaRow(y: Int, x0: Int, len: Int, dst: ByteArray, dstOff: Int)
    fun copyChromaVRow(yHalf: Int, x0Half: Int, lenHalf: Int, dst: ByteArray, dstOff: Int)   // Cr at half resolution
}
enum class LaserColor { RED, GREEN }
enum class PulseType { PULSE, MULTI_PULSE, CONTINUOUS }
@Serializable data class LaserProfile(val color: LaserColor, val pulseType: PulseType, val pulseMeanNs: Long, val pulseMinNs: Long,
                                     val pulseMaxNs: Long, val pulseSdNs: Long, val multiPulseGapNs: Long?, val peakLumaDelta: Int,
                                     val peakRed: Int, val spotAreaPx: Double, val measuredAtFps: Double, val coarse: Boolean)
data class DetectorConfig(val color: LaserColor, val tAbs: Int, val noiseK: Double, val tRed: Int, val minAreaPx: Int, val maxAreaPx: Int,
                          val minFill: Double, val backgroundTauNs: Long, val mergeGapFrames: Int, val cooldownNs: Long,
                          val staticLightNs: Long, val globalChangeFraction: Double, val globalLumaChange: Double, val minSeparationPx: Double) {
    companion object { val DEFAULT: DetectorConfig; fun from(profile: LaserProfile?, plan: ExposurePlan, calibration: Calibration?): DetectorConfig }
}
data class PixelShot(val id: Long, val centroidPx: Vec2, val onsetNs: Long, val uncertaintyNs: Long, val durationNs: Long,
                     val frames: Int, val peakLuma: Int, val areaPx: Int, val energy: Double, val confidence: Double)
sealed interface DetectorEvent {
    data class ShotStarted(val id: Long, val px: Vec2, val onsetNs: Long) : DetectorEvent          // provisional, for latency
    data class ShotCompleted(val shot: PixelShot) : DetectorEvent
    data class ShotCancelled(val id: Long, val reason: CancelReason) : DetectorEvent              // turned out to be static light etc.
    data class LightingChanged(val atNs: Long) : DetectorEvent
    data class StaticLightMasked(val px: Vec2) : DetectorEvent
    data class BlinkerMasked(val px: Vec2, val shotIds: List<Long>) : DetectorEvent
}
class ShotDetector(config: DetectorConfig, roi: IntRect, ignoreMask: BooleanArray? /* roi-sized */) {
    fun process(frame: FrameView): List<DetectorEvent>
    fun reset()
    val stats: DetectorStats                    // frames, avg ms, dropped (reported by caller), last noise
}
// internals (internal visibility): BackgroundModel, CandidateExtractor, BlobFinder, Blob, PulseTracker, LightAnomalyFilter

data class PlannerCaps(val manualSensor: Boolean, val fpsRanges: List<IntRange>, val exposureRangeNs: LongRange, val isoRange: IntRange,
                       val yuvSizes: List<StreamSize> /* with min frame duration */)
enum class ExposureMode { MANUAL, AE_LOCKED }
data class ExposurePlan(val fps: Int, val streamWidth: Int, val streamHeight: Int, val exposureNs: Long, val iso: Int, val mode: ExposureMode,
                        val blindGapNs: Long, val minDetectablePulseNs: Long, val warnings: List<PlanWarning>)
data class SceneBrightness(val aeExposureNs: Long, val aeIso: Int, val meanLuma: Double)
data class StreamChoice(val width: Int, val height: Int, val fps: Int)
class ExposurePlanner { fun chooseStream(caps: PlannerCaps): StreamChoice
                        fun plan(caps: PlannerCaps, stream: StreamChoice, profile: LaserProfile?, mains: MainsFrequency, brightness: SceneBrightness?): ExposurePlan
                        fun profilerPlan(caps: PlannerCaps, stream: StreamChoice, brightness: SceneBrightness?): ExposurePlan
                        fun verdict(plan: ExposurePlan, profile: LaserProfile?): CompatibilityVerdict }
class PulseProfiler(color: LaserColor, roi: IntRect) { fun addFrame(frame: FrameView); fun result(): ProfilerResult }
data class ProfilerResult(val shots: List<MeasuredPulse>, val profile: LaserProfile?, val outliers: Int, val issues: List<ProfilerIssue>)
class SensitivityCalibrator { fun addTestShot(peakLumaDelta: Int, peakRed: Int); fun calibration(): Calibration? }
@Serializable class MovementReference(val points: List<Vec2>, val patchSize: Int, val patches: List<ByteArray>) { companion object { fun capture(frame: FrameView, points: List<Vec2>): MovementReference } }
class MovementMonitor(reference: MovementReference) { fun check(frame: FrameView): MovementStatus }
sealed interface MovementStatus { data object Stable; data class Moved(val maxShiftPx: Double); data object Occluded }
object MarkerSnapper { fun snapMarker(frame: FrameView, tap: Vec2, searchRadiusPx: Int): Vec2?; fun snapCorner(frame: FrameView, tap: Vec2, searchRadiusPx: Int): Vec2? }
```

### 2.4b `core.audio` (D18 click confirmation, pure)
```kotlin
data class ClickEvent(val timeNs: Long, val peak: Double, val snr: Double, val highFraction: Double, val decayMs: Double)
data class ClickDetectorConfig(highPassHz = 2500.0, snrThreshold = 6.0, minRms = 2e-4, minHighFraction = 0.35, maxDecayMs = 80.0, refractoryMs = 80.0, onsetRise = 3.0)
class ClickDetector(sampleRate: Int, config: ClickDetectorConfig) {
    fun process(samples: FloatArray|ShortArray, offset: Int, length: Int, firstSampleNs: Long, out: MutableList<ClickEvent>)
    val noiseFloor: Double }
sealed interface AudioVerdict { Heard(shotId, click, refinedOnsetNs?); NotHeard(shotId); HeardNotSeen(click, estimatedOnsetNs) }
class ShotAudioFusion(config: FusionConfig) {
    fun onShot(id, onsetNs, uncertaintyNs); fun onClick(c); fun onSelfSound(startNs, durationNs); fun cancelShot(id)
    fun advance(nowNs): List<AudioVerdict>; val learnedOffsetNs: Long?; val heardRate: Double? }
```
`core.sim.SyntheticAudio` generates noise, clicks, speech, beeps and thumps for tests.

### 2.5 `core.clip` and `core.sim`
```kotlin
class OdfClipWriter(out: OutputStream, header: ClipHeader) { fun write(frame: FrameView, roi: IntRect); fun close() }
class OdfClipReader(input: InputStream) : Iterator<FrameView> { val header: ClipHeader }
@Serializable data class ClipHeader(val version: Int, val device: String, val roi: IntRectS, val plan: String, val config: String, val notes: String)
class SyntheticScene(width: Int, height: Int, seed: Long) {          // paper texture + noise + flicker + light events
    fun addPulse(at: Vec2, startNs: Long, durationNs: Long, radiusPx: Double, color: LaserColor)
    fun addStaticLight(...); fun addBlinker(...); fun addGlobalChange(atNs: Long, factor: Double)
    fun frames(fps: Int, exposureNs: Long, skewNs: Long, durationNs: Long): Sequence<FrameView>
    val groundTruth: List<GroundTruthShot>
}
```

### 2.6 `core.drill`
```kotlin
@Serializable data class DrillDefinition(val schema: Int = 1, val id: String, val name: String, val description: String,
    val discipline: Discipline, val targetIds: List<String> /* allowed targets; empty = any */, val strings: List<StringSpec>,
    val repeat: Int = 1, val scoring: DrillScoring, val earlyShotPolicy: EarlyShotPolicy = EarlyShotPolicy.FLAG, val pass: PassCriteria? = null)
@Serializable data class StringSpec(val shots: Int? /* null = open */, val start: StartSignal, val parTimesMs: List<Long> = emptyList(),
    val timeLimitMs: Long? = null, val endAfterIdleMs: Long = 3000)
@Serializable sealed interface StartSignal { data object Manual; data class RandomBeep(val minMs: Long, val maxMs: Long); data class FixedBeep(val delayMs: Long) }
enum class DrillScoring { NONE, POINTS, HIT_FACTOR, GROUP }
enum class EarlyShotPolicy { FLAG, RESTART_STRING }

data class DrillShot(val shotId: Long, val tNs: Long, val points: Double, val isMiss: Boolean)
sealed interface DrillState { data object Idle; data class MakeReady(val stringIndex: Int); data class Standby(val stringIndex: Int, val beepAtNs: Long)
    data class Running(val stringIndex: Int, val startNs: Long, val shots: List<DrillShot>)
    data class StringDone(val result: StringResult); data class Finished(val results: List<StringResult>); data class Paused(val reason: PauseReason, val resume: DrillState) }
sealed interface DrillEvent { data class Start(val nowNs: Long); data class Tick(val nowNs: Long); data class BeepPlayed(val kind: BeepKind, val actualNs: Long)
    data class Shot(val shot: DrillShot); data class Command(val cmd: UserCommand, val nowNs: Long); data class Pause(val reason: PauseReason); data object Resume }
sealed interface DrillEffect { data class PlayBeep(val kind: BeepKind); data class Speak(val phrase: Phrase); data class ScheduleTick(val atNs: Long)
    data class FlagShot(val shotId: Long, val flag: ShotFlag); data class StringFinished(val result: StringResult) }
data class StringResult(val stringIndex: Int, val startNs: Long?, val firstShotNs: Long?, val splitsNs: List<Long>, val totalNs: Long?,
                        val points: Double, val hits: Int, val misses: Int, val early: Int, val extra: Int, val hitFactor: Double?, val passed: Boolean?)
class DrillReducer(val drill: DrillDefinition, private val random: RandomSource, private val autoRepeatDelayMs: Long?) {
    fun reduce(state: DrillState, event: DrillEvent): Pair<DrillState, List<DrillEffect>>
}
enum class ShotFlag { EARLY, EXTRA, AFTER_MOVEMENT, SUSPECT_LIGHT, LOW_CONFIDENCE, OUTSIDE_TARGET, MANUAL, EDITED, INTERRUPTED }
object BuiltInDrills { val all: List<DrillDefinition> }
object DrillJson { fun encode(d: DrillDefinition): String; fun decode(text: String): DrillDefinition }
```

## 3. `:app` packages

```
io.github.opendryfire
├── OdfApplication, AppContainer (manual DI), MainActivity
├── camera     CameraRepository, CameraCapabilitiesInfo, CameraController, ImageFrameView, ImageDisplayTransform, AndroidClocks, ClipRecorder
│              (HighSpeedRecorder: 1.0)
├── audio      TimerAudio (+ AndroidTimerAudio), AudioRouteMonitor, VoicePrompter, MicClickSource (D18)
├── data       db/ (OdfDatabase, entities, DAOs), SessionRepository, ProfileRepository, SetupRepository,
│              SettingsRepository (DataStore), TargetStore, DrillStore, export/ (CsvExporter, PngExporter, ExportFiles)
├── render     TargetRenderer (android.graphics.Canvas), PdfTargetPrinter, TargetPrintAdapter
├── session    SessionController, DrillRunner, ShotPipeline, SetupSnapshot, SessionUiState
└── ui
    ├── theme       OdfTheme, colors (incl. range palette, Okabe–Ito shot colors), typography
    ├── components  TargetView, StatTile, ChecklistRow, StatusBanner, Loupe, BigActionButton, ShotList, RangeScaffold
    ├── nav         Routes (@Serializable), OdfNavHost
    └── screens     onboarding/, home/, setup/, session/, summary/, history/, targets/, profiler/, profiles/, settings/, diagnostics/, help/
```

### 3.1 Key `:app` types
```kotlin
class AppContainer(context: Context) {           // created in OdfApplication; screens get dependencies via ViewModel factories
    val db: OdfDatabase; val settings: SettingsRepository; val sessions: SessionRepository; val profiles: ProfileRepository
    val setups: SetupRepository; val targets: TargetStore; val drills: DrillStore; val cameras: CameraRepository
    val clocks: AndroidClocks; fun newTimerAudio(): TimerAudio
}
data class CameraCapabilitiesInfo(val id: String, val physicalIds: List<String>, val focalLengthsMm: List<Float>, val hardwareLevel: Int,
    val manualSensor: Boolean, val aeFpsRanges: List<IntRange>, val exposureRangeNs: LongRange?, val isoRange: IntRange?, val zoomRatioRange: ClosedFloatingPointRange<Float>,
    val yuvSizes: List<Size>, val highSpeed: List<HighSpeedConfig>, val timestampRealtime: Boolean, val sensorRows: Int) { fun toPlannerCaps(): PlannerCaps }
class CameraController(context: Context, private val clocks: AndroidClocks) {
    val events: SharedFlow<CameraEvent>                          // Opened, Lost(reason), Error(code), FpsMeasured(fps, dropped)
    suspend fun open(cameraId: String)
    fun startPreview(surface: Surface, zoomRatio: Float)          // framing/registration, AE + continuous AF
    suspend fun captureStill(): StillFrame                         // copy of the next ImageReader frame (same size as detection)
    fun lockFocusAndWhiteBalance()
    fun startDetection(plan: ExposurePlan, zoomRatio: Float, preview: Surface?, sink: (FrameView) -> Unit)   // sink called on detect thread
    fun close()
}
data class SetupSnapshot(val cameraId: String, val zoomRatio: Float, val streamW: Int, val streamH: Int, val plan: ExposurePlan,
    val imageToSheet: DoubleArray, val registrationPointsPx: List<Vec2>, val targetId: String, val printScale: Double, val scaleCorrection: Double,
    val placement: Placement, val distanceM: Double, val ignoreZones: List<IntRect>, val laserDeviceId: Long?, val calibration: Calibration?,
    val movementReference: MovementReference?, val sheetWidthMm: Double?, val sheetHeightMm: Double? /* any-sheet */)
enum class Placement { BESIDE_SHOOTER, AT_TARGET }
class SessionController(...) {                 // one per live session; owned by SessionViewModel
    val state: StateFlow<SessionUiState>
    fun start(mode: SessionMode)               // FreePractice or Drill(drillId)
    fun onUserCommand(cmd: UserCommand)        // Start, Stop, NextString, Redo, Pause, Resume
    fun editShot(id: Long, edit: ShotEdit)     // Delete, Move(newRealMm), Restore
    fun addManualShot(realMm: Vec2)
    fun onLifecyclePause(); fun onLifecycleResume()
}
interface TimerAudio { val route: StateFlow<AudioRoute>; suspend fun prepare(); suspend fun play(kind: BeepKind): Long /* BOOTTIME ns of real output */
                       fun speak(phrase: Phrase); fun preferSpeaker(enable: Boolean); fun release() }
```

## 4. Data model

### 4.1 Room entities (`odf.db`, version 1)
| Entity | Columns (main) |
|---|---|
| `ShooterEntity` | id, name, handedness (RIGHT/LEFT), createdAt |
| `FirearmEntity` | id, name, caliberMm, sightType, clickValueMoa?, archived |
| `LaserDeviceEntity` | id, name, color, profileJson (LaserProfile?), builtInKey? |
| `LaserMeasurementEntity` | id, laserDeviceId, measuredAt, cameraId, fps, profileJson, clipPath? |
| `SetupSnapshotEntity` | id, createdAt, lastUsedAt, json (SetupSnapshot), name? |
| `SessionEntity` | id, startedAt, endedAt?, shooterId, firearmId?, laserDeviceId?, targetId, drillId?, distanceM, printScale, setupJson, status (ACTIVE/COMPLETED/INTERRUPTED), notes |
| `StringRunEntity` | id, sessionId, index, startNs?, endNs?, resultJson, status |
| `ShotEntity` | id, sessionId, stringId?, index, tNs, uncertaintyNs, pxX, pxY, realX, realY, points, label, zoneId?, isMiss, flags (bitset), confidence, origin (DETECTED/MANUAL), deleted, originalRealX?, originalRealY? |

Edits are stored on the shot itself (`deleted`, `original*`, `EDITED` flag) — no hard deletes, so editing can be undone and audited (S5).

### 4.2 DataStore (settings)
`units`, `angleUnit`, `mainsFrequency` (null = auto from region), `defaultShooterId`, `autoRepeat`, `autoRepeatDelayMs`, `randomDelayMinMs/MaxMs`, `soundOn`, `hapticsOn`, `voiceOn`, `preferSpeakerForTimer`, `printScaleCorrections: Map<printerName, Double>`, `onboardingDone`, `safetyAcceptedVersion`, `cameraPipInSession`.

## 5. Naming and conventions
- Composables `XxxScreen(state, onEvent)`, ViewModels `XxxViewModel`, UI state `XxxUiState`, events `XxxEvent`.
- Units in names: `Ns`, `Ms`, `Mm`, `Px`, `Deg`, `Rad`. No unit-less time or length values.
- Coordinates: `px` = image pixels (sensor orientation, y down), `sheet` = printed sheet mm (origin top-left, y down), `real` = real-target mm (origin aim point, y up).
- Every source file starts with `// SPDX-License-Identifier: GPL-3.0-or-later`.
