// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.session

import android.graphics.Bitmap
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.opendryfire.AppContainer
import io.github.opendryfire.HardwareKey
import io.github.opendryfire.audio.AudioRoute
import io.github.opendryfire.audio.Haptics
import io.github.opendryfire.audio.MicClickSource
import io.github.opendryfire.audio.TimerAudio
import io.github.opendryfire.camera.CameraController
import io.github.opendryfire.camera.CameraEvent
import io.github.opendryfire.camera.CaptureMode
import io.github.opendryfire.core.audio.AudioVerdict
import io.github.opendryfire.core.audio.ShotAudioFusion
import io.github.opendryfire.core.clip.ClipHeader
import io.github.opendryfire.core.detect.FrameSpeed
import io.github.opendryfire.core.detect.SlowCameraGuard
import io.github.opendryfire.core.clip.OdfClipWriter
import io.github.opendryfire.core.common.IntRect
import io.github.opendryfire.core.common.SeededRandom
import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.detect.ArrayFrame
import io.github.opendryfire.core.detect.AutoRegistration
import io.github.opendryfire.core.detect.Calibration
import io.github.opendryfire.core.detect.CompatibilityVerdict
import io.github.opendryfire.core.detect.Corner
import io.github.opendryfire.core.detect.DetectorConfig
import io.github.opendryfire.core.detect.DetectorEvent
import io.github.opendryfire.core.detect.DotCandidate
import io.github.opendryfire.core.detect.DotFinder
import io.github.opendryfire.core.detect.DotSearch
import io.github.opendryfire.core.detect.ExposurePlan
import io.github.opendryfire.core.detect.ExposurePlanner
import io.github.opendryfire.core.detect.FrameView
import io.github.opendryfire.core.detect.GrayPreview
import io.github.opendryfire.core.detect.MarkerSnapper
import io.github.opendryfire.core.detect.MovementMonitor
import io.github.opendryfire.core.detect.MovementReference
import io.github.opendryfire.core.detect.MovementStatus
import io.github.opendryfire.core.detect.PixelShot
import io.github.opendryfire.core.detect.SceneBrightness
import io.github.opendryfire.core.detect.SensitivityCalibrator
import io.github.opendryfire.core.detect.ShotDetector
import io.github.opendryfire.core.detect.StreamChoice
import io.github.opendryfire.core.drill.BuiltInDrills
import io.github.opendryfire.core.drill.DrillDefinition
import io.github.opendryfire.core.drill.DrillEffect
import io.github.opendryfire.core.drill.DrillEvent
import io.github.opendryfire.core.drill.DrillReducer
import io.github.opendryfire.core.drill.DrillShot
import io.github.opendryfire.core.drill.DrillState
import io.github.opendryfire.core.drill.PauseReason
import io.github.opendryfire.core.drill.Phrase
import io.github.opendryfire.core.drill.ShotFlag
import io.github.opendryfire.core.drill.StartSignal
import io.github.opendryfire.core.drill.StringResult
import io.github.opendryfire.core.drill.UserCommand
import io.github.opendryfire.core.geometry.Homography
import io.github.opendryfire.core.geometry.SetupQuality
import io.github.opendryfire.core.target.BuiltInTargets
import io.github.opendryfire.core.target.RegistrationKind
import io.github.opendryfire.core.target.Scorer
import io.github.opendryfire.core.target.Scorers
import io.github.opendryfire.core.target.TargetDefinition
import io.github.opendryfire.core.target.TargetPlacement
import io.github.opendryfire.data.AppSettings
import io.github.opendryfire.debug.DebugRecorder
import io.github.opendryfire.data.SessionEntity
import io.github.opendryfire.data.SessionStatus
import io.github.opendryfire.data.SetupEntity
import io.github.opendryfire.data.ShotEntity
import io.github.opendryfire.data.StringRunEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** What the user chose on SCR-03 (or Quick start). */
data class SessionConfig(
    val targetId: String,
    val printScale: Double,
    val distanceM: Double,
    val drillId: String,
    val reuseSetupId: Long? = null,
)

/** Persisted setup (CODE_STRUCTURE §3.1, simplified): enough to re-score a session and to quick-start (US-02). */
@Serializable
data class SavedSetup(
    val targetId: String,
    val printScale: Double,
    val distanceM: Double,
    val zoom: Float,
    val streamW: Int,
    val streamH: Int,
    val imageToSheet: List<Double>,
    val registrationPx: List<Vec2>,
    val movement: MovementReference? = null,
    val calibration: Calibration? = null,
)

enum class Phase { STARTING, FRAMING, MARKING, CHECKS, LIVE, FINISHED, ERROR }

enum class CheckState { OK, WARN, FAIL, PENDING }
data class CheckRow(val title: String, val state: CheckState, val detail: String)

data class LiveShot(
    val id: Long,
    val dbId: Long?,
    val realMm: Vec2,
    val tNs: Long,
    val points: Double,
    val label: String,
    val isMiss: Boolean,
    val flags: Set<ShotFlag>,
    val heard: Boolean = false,
    val stringIndex: Int? = null,
    val confidence: Double = 1.0,
)

data class PossibleMiss(val id: Long, val estimatedNs: Long)

/** Preview image with the mapping back to sensor pixels (display is the sensor image rotated upright). */
class PreviewFrame(val bitmap: Bitmap, val sensorW: Int, val sensorH: Int, val rotation: Int) {
    /** Normalised display coordinates (0..1) → sensor pixels. */
    fun displayToSensor(u: Double, v: Double): Vec2 = when (rotation) {
        90 -> Vec2(v * sensorW, (1 - u) * sensorH)
        180 -> Vec2((1 - u) * sensorW, (1 - v) * sensorH)
        270 -> Vec2((1 - v) * sensorW, u * sensorH)
        else -> Vec2(u * sensorW, v * sensorH)
    }
    fun sensorToDisplay(p: Vec2): Pair<Double, Double> = when (rotation) {
        90 -> Pair(1 - p.y / sensorH, p.x / sensorW)
        180 -> Pair(1 - p.x / sensorW, 1 - p.y / sensorH)
        270 -> Pair(p.y / sensorH, 1 - p.x / sensorW)
        else -> Pair(p.x / sensorW, p.y / sensorH)
    }
}

data class SessionUiState(
    val phase: Phase = Phase.STARTING,
    val error: String? = null,
    val target: TargetDefinition? = null,
    val drill: DrillDefinition = BuiltInDrills.freePractice,
    val printScale: Double = 1.0,
    val distanceM: Double = 5.0,
    val preview: PreviewFrame? = null,
    val frozen: PreviewFrame? = null,
    val zoom: Float = 1f,
    val zoomMax: Float = 1f,
    val marks: List<Vec2> = emptyList(),
    val markHint: String = "",
    val markWarning: String? = null,
    /** Automatic registration (US-39): the 4 points found on the live picture (TL, TR, BR, BL, sensor px). */
    val autoQuad: List<Vec2>? = null,
    /** The bull found between the dots (sensor px), drawn as a ring. */
    val autoAim: Vec2? = null,
    val autoStatus: String = "",
    /** False for targets registered by their sheet corners (no automatic search). */
    val autoAvailable: Boolean = false,
    val quality: SetupQuality? = null,
    val plan: ExposurePlan? = null,
    val checks: List<CheckRow> = emptyList(),
    val testShots: List<LiveShot> = emptyList(),
    val testWeak: Boolean = false,
    val shots: List<LiveShot> = emptyList(),
    val drillState: DrillState = DrillState.Idle,
    val stringStartNs: Long? = null,
    val lastResult: StringResult? = null,
    val results: List<StringResult> = emptyList(),
    val banner: String? = null,
    val moved: Boolean = false,
    val possibleMisses: List<PossibleMiss> = emptyList(),
    val fps: Double = 0.0,
    val clickEnabled: Boolean = false,
    val clickHeardRate: Double? = null,
    val clickOffsetMs: Long? = null,
    val micSilent: Boolean = false,
    val sessionId: Long? = null,
    val rangeLayout: Boolean = false,
    val recordingClip: Boolean = false,
    val showCamera: Boolean = false,
    /** Free practice: current group number ("New group"). */
    val group: Int = 0,
    val lastClip: File? = null,
    val audioRoute: AudioRoute = AudioRoute.SPEAKER,
    val timerApproximate: Boolean = false,
    val settings: AppSettings = AppSettings(),
)

/**
 * One live session (IMPLEMENTATION_PLAN §3.2): framing → marking → checks/test shots → live → finished.
 * Threads: frames arrive on the camera thread and go through detection there; all state changes happen on a
 * single "session" thread; the UI only reads [state].
 */
class SessionController(private val c: AppContainer, private val config: SessionConfig) : ViewModel() {
    private val sessionThread = Executors.newSingleThreadExecutor { Thread(it, "odf-session") }
    private val sessionDispatcher = sessionThread.asCoroutineDispatcher()
    private val scope = CoroutineScope(viewModelScope.coroutineContext + sessionDispatcher)
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> get() = _state

    private val camera = CameraController(c.cameras, c.clocks)
    private val planner = ExposurePlanner()
    private val audio = TimerAudio(c.appContext, c.clocks)
    private val haptics = Haptics(c.appContext)
    private var settings = AppSettings()
    private lateinit var target: TargetDefinition
    private lateinit var placement: TargetPlacement
    private lateinit var scorer: Scorer
    private var drill: DrillDefinition = BuiltInDrills.freePractice
    private var reducer: DrillReducer? = null
    private var drillState: DrillState = DrillState.Idle

    // Camera-thread state.
    @Volatile private var phase = Phase.STARTING
    @Volatile private var detector: ShotDetector? = null
    @Volatile private var sensitive: ShotDetector? = null
    @Volatile private var movement: MovementMonitor? = null
    @Volatile private var imageToSheet: Homography? = null
    @Volatile private var roi: IntRect? = null
    @Volatile private var freezeRequested = AtomicBoolean(false)
    @Volatile private var clipWriter: OdfClipWriter? = null
    @Volatile private var clipUntilNs = 0L
    @Volatile private var showCamera = false
    private var frozenFrame: ArrayFrame? = null
    private var frameCounter = 0L
    private var stream: StreamChoice? = null
    private var sensorOrientation = 90
    private var lastMeanLuma = 0.0

    private var plan: ExposurePlan? = null
    private val calibrator = SensitivityCalibrator()
    private var calibration: Calibration? = null
    private var sensitiveCount = 0
    private var movementRef: MovementReference? = null
    private var sessionId: Long? = null
    private var setupId: Long? = null
    private var mic: MicClickSource? = null
    private var fusion: ShotAudioFusion? = null
    /** D18b: shots waiting for their trigger click (session thread only). */
    private val held = LinkedHashMap<Long, PixelShot>()
    private var ignoredNoClick = 0
    private val pendingTicks = ArrayList<Job>()
    private var nextLocalId = 1L
    private var shotIndex = 0
    private var interrupted = false
    /** The app is in the background (session thread); the camera must not stay open. */
    private var backgrounded = false
    private val clipLock = Any()
    // Automatic registration (US-39).
    private val autoBusy = AtomicBoolean(false)
    private var auto: AutoFound? = null
    private var autoMisses = 0
    /** DotFinder candidates on the frozen frame, for snapping manual taps onto drawn dots. */
    @Volatile private var frozenCandidates: List<DotCandidate> = emptyList()
    /** Latest movement result from the camera thread (quick start waits for it). */
    @Volatile private var lastMovement: MovementStatus? = null
    /** Registration points the current ROI was built from (drift beyond 2 % rebuilds it). */
    private var roiPoints: List<Vec2> = emptyList()
    /** The user's dot spacing (mm) before orientation; the target id carries the oriented one. */
    private var dotsSpacing: Pair<Double, Double>? = null

    /** TEMPORARY debug recording (Settings → Debugging); see DebugRecorder. */
    @Volatile private var recorder: DebugRecorder? = null

    /** Camera thread: the last speed measurement already passed on. */
    private var seenSpeed: FrameSpeed? = null
    private val slowGuard = SlowCameraGuard()
    private var speedCount = 0
    private val debugBuild = c.appContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

    private class AutoFound(val frame: ArrayFrame, val points: List<Vec2>, val search: DotSearch)

    init {
        scope.launch { start() }
        scope.launch { c.keys.collect { onKey(it) } }
        scope.launch { camera.events.collect { onCameraEvent(it) } }
    }

    private fun set(block: (SessionUiState) -> SessionUiState) = _state.update(block)

    private suspend fun start() {
        settings = c.settings.current()
        showCamera = settings.showCameraLive
        calibration = settings.calibration
        val t = BuiltInTargets.resolve(config.targetId)
        if (t == null) { fail("Unknown target ${config.targetId}"); return }
        target = t
        val printScale = config.printScale.coerceIn(0.05, 1.0)
        placement = TargetPlacement(t, printScale)
        scorer = Scorers.forTarget(t)
        drill = (BuiltInDrills.byId(config.drillId) ?: BuiltInDrills.freePractice).let { d ->
            // The user's random-delay range applies to random-start drills (SCR-18 Timer).
            d.copy(strings = d.strings.map { s -> if (s.start is StartSignal.RandomBeep) s.copy(start = StartSignal.RandomBeep(settings.randomDelayMinMs, settings.randomDelayMaxMs)) else s })
        }
        if (t.registration == RegistrationKind.DOTS) dotsSpacing = t.sheet.widthMm to t.sheet.heightMm
        set { it.copy(autoAvailable = t.registration != RegistrationKind.SHEET_CORNERS, autoStatus = searchText(), target = t, drill = drill, printScale = printScale, distanceM = config.distanceM, settings = settings, rangeLayout = settings.rangeLayoutDefault, clickEnabled = settings.clickConfirmation, showCamera = settings.showCameraLive) }
        audio.prepare()
        audio.preferSpeaker(settings.preferSpeaker)
        val id = c.cameras.backCameraId() ?: return fail("No camera found")
        val caps = runCatching { c.cameras.capabilities(id) }.getOrElse { return fail("Camera unavailable: ${it.message}") }
        sensorOrientation = caps.sensorOrientation
        val pc = caps.toPlannerCaps()
        // Battery saver: cap at 30 fps (about half the per-frame work).
        val s = planner.chooseStream(if (settings.batterySaver) pc.copy(fpsRanges = pc.fpsRanges.filter { it.last <= 30 }.ifEmpty { pc.fpsRanges }) else pc)
        stream = s
        try {
            openCamera(id, s)
        } catch (e: Exception) {
            return fail("Could not open the camera: ${e.message}")
        }
        // The app went to the background while the camera was opening: release it until onLifecycleResume.
        if (backgrounded) { camera.close(); stopRecording() }
        set { it.copy(zoomMax = caps.zoomMax) }
        val reuse = config.reuseSetupId?.let { c.sessions.setups.get(it) }?.let { runCatching { json.decodeFromString(SavedSetup.serializer(), it.json) }.getOrNull() }
        if (reuse != null && reuse.streamW == s.width && reuse.streamH == s.height && sameTarget(reuse.targetId, config.targetId)) {
            setupId = config.reuseSetupId
            // A dots target keeps its orientation and bull from last time.
            if (reuse.targetId != target.id) BuiltInTargets.resolve(reuse.targetId)?.let { useTarget(it) }
            camera.setZoom(reuse.zoom)
            set { it.copy(zoom = reuse.zoom) }
            reuse.calibration?.let { calibration = it }
            applyRegistration(reuse.registrationPx, Homography(reuse.imageToSheet.toDoubleArray()), reuse.movement, quick = true)
        } else {
            enterPhase(Phase.FRAMING)
        }
    }

    private fun useTarget(t: TargetDefinition) {
        target = t
        placement = TargetPlacement(t, placement.printScale)
        scorer = Scorers.forTarget(t)
        set { it.copy(target = t) }
    }

    /** Same target for quick start: ids before '@' match; a dots target may be turned (sizes swapped). */
    private fun sameTarget(a: String, b: String): Boolean {
        val x = a.substringBefore('@'); val y = b.substringBefore('@')
        if (x == y) return true
        if (!x.startsWith(BuiltInTargets.DOTS_PREFIX + "-") || !y.startsWith(BuiltInTargets.DOTS_PREFIX + "-")) return false
        val dx = x.substringAfter('-').split('x'); val dy = y.substringAfter('-').split('x')
        return dx.size == 2 && dy.size == 2 && dx[0] == dy[1] && dx[1] == dy[0]
    }

    private fun searchText() = if (target.registration == RegistrationKind.MARKERS) "Looking for the 4 corner dots…" else "Looking for the 4 dots…"

    /** Opens the camera, with the debug video encoder as a second output when debug recording is on. */
    private suspend fun openCamera(id: String, s: StreamChoice) {
        val rec = if (settings.debugRecording && DebugRecorder.supported) {
            val withAudio = c.appContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            DebugRecorder.create(c.appContext, s.width, s.height, s.fps, sensorOrientation, withAudio) { camera.toBootNs(it) }
        } else null
        val used = camera.open(id, s, rec?.surface) { onFrame(it) }
        if (rec == null) {
            if (settings.debugRecording) set { it.copy(banner = "Debug recording is not possible on this phone") }
            return
        }
        if (used && rec.start(c.clocks.bootNow())) {
            recorder = rec
            rec.note("start target=${target.id} stream=${s.width}x${s.height}@${s.fps} orientation=$sensorOrientation device=${Build.MANUFACTURER} ${Build.MODEL} drill=${drill.id} distance=${config.distanceM}")
            mic?.let { it.pcmTap = rec::onPcm } ?: startMic()
        } else {
            rec.stop()
            set { it.copy(banner = "Debug recording is not possible with this camera stream") }
        }
    }

    /** Session thread, after the camera stopped: finishes the debug video. */
    private fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        mic?.pcmTap = null
        r.note("stop")
        r.stop()?.let { path -> set { it.copy(banner = "Debug video saved to $path") } }
    }

    private fun dbg(text: String, atNs: Long = c.clocks.bootNow()) { recorder?.note(text, atNs) }

    private fun fail(msg: String) { enterPhase(Phase.ERROR); set { it.copy(error = msg) } }

    private fun enterPhase(p: Phase) {
        phase = p
        dbg("phase $p")
        c.captureVolumeKeys = p == Phase.LIVE
        set { it.copy(phase = p) }
    }

    private fun onCameraEvent(e: CameraEvent) {
        if (e is CameraEvent.Lost || e is CameraEvent.Error) {
            if (phase == Phase.LIVE) scope.launch { pauseDrill(PauseReason.INTERRUPTED) }
            set { it.copy(banner = "Camera lost — it will reopen when you return to the app.") }
        }
    }

    // ---------------------------------------------------------------- camera thread

    private fun onFrame(f: FrameView) {
        frameCounter++
        val p = phase
        // Preview ~10–20 Hz while framing/checking. During LIVE the rendered target is shown instead; the camera
        // picture is only produced when the user turns it on (battery).
        val wantPreview = when (p) {
            Phase.FRAMING -> frameCounter % 4 == 0L
            Phase.CHECKS -> frameCounter % 6 == 0L // small picture; the detectors need the time
            Phase.LIVE -> showCamera && frameCounter % 6 == 0L
            else -> false
        }
        if (wantPreview) {
            val pf = makePreview(f, if (p == Phase.FRAMING) 720 else 480)
            set { it.copy(preview = pf, fps = camera.measuredFps) }
        }
        if (freezeRequested.compareAndSet(true, false)) {
            val copy = ArrayFrame.copyOf(f)
            frozenFrame = copy
            val pf = makePreview(copy)
            scope.launch { onFrozen(copy, pf) }
        }
        if (p == Phase.FRAMING && target.registration != RegistrationKind.SHEET_CORNERS &&
            frameCounter % (if (settings.batterySaver) 40 else 20) == 0L && autoBusy.compareAndSet(false, true)) {
            // About once a second (the search itself takes ~0.5–1.5 s on a background core).
            val copy = ArrayFrame.copyOf(f)
            viewModelScope.launch(Dispatchers.Default) {
                try {
                    val r = runCatching { DotFinder.find(copy) }.getOrNull()
                    val snapped = r?.quad?.let { q -> refineAuto(copy, q.points, q.dots.map { it.radiusPx }) }
                    scope.launch { onAutoResult(copy, r, snapped) }.join()
                } finally { autoBusy.set(false) }
            }
        }
        val d = detector ?: return
        if (p != Phase.CHECKS && p != Phase.LIVE) return
        camera.speed?.let { sp -> if (sp !== seenSpeed) { seenSpeed = sp; scope.launch { onSpeed(sp) } } }
        val events = d.process(f)
        val sensEvents = if (p == Phase.CHECKS) sensitive?.process(f) else null
        val mv = if (frameCounter % 30 == 0L) movement?.check(f)?.also { lastMovement = it } else null
        if (clipWriter != null) synchronized(clipLock) {
            clipWriter?.let { w ->
                runCatching { w.write(f) }
                if (f.meta.sensorTimestampNs >= clipUntilNs) scope.launch { finishClip() }
            }
        }
        val ts = f.meta.sensorTimestampNs
        val fusionTick = fusion != null && frameCounter % 6 == 0L
        if (events.isNotEmpty() || sensEvents?.isNotEmpty() == true || mv != null || fusionTick) {
            scope.launch { onDetections(events, sensEvents, mv, ts) }
        }
    }

    private fun makePreview(f: FrameView, maxSide: Int = 720): PreviewFrame {
        val g = GrayPreview.of(f, maxOf(1, maxOf(f.width, f.height) / maxSide), sensorOrientation)
        return PreviewFrame(Bitmap.createBitmap(g.argb, g.width, g.height, Bitmap.Config.ARGB_8888), f.width, f.height, sensorOrientation)
    }

    // ---------------------------------------------------------------- framing & marking (session thread)

    fun setZoom(z: Float) { camera.setZoom(z); set { it.copy(zoom = camera.currentZoom) } }

    fun freezeForMarking() { freezeRequested.set(true) }

    private fun onFrozen(frame: ArrayFrame, pf: PreviewFrame) {
        enterPhase(Phase.MARKING)
        set { it.copy(frozen = pf, marks = emptyList(), markHint = hintFor(0), markWarning = null) }
        frozenCandidates = emptyList()
        if (target.registration == RegistrationKind.DOTS) viewModelScope.launch(Dispatchers.Default) {
            frozenCandidates = runCatching { DotFinder.find(frame).candidates }.getOrDefault(emptyList())
        }
    }

    private fun hintFor(i: Int): String {
        val names = listOf("top-left", "top-right", "bottom-right", "bottom-left")
        return when (target.registration) {
            RegistrationKind.MARKERS -> "Tap the ${names[i]} corner dot on the sheet"
            RegistrationKind.DOTS -> "Tap the ${names[i]} dot"
            RegistrationKind.SHEET_CORNERS -> "Tap the ${names[i]} corner of the sheet"
        }
    }

    /** Upright screen pixels for a sensor point (for ordering the found points as the user sees them). */
    private fun toDisplay(p: Vec2, w: Int, h: Int): Vec2 = when (sensorOrientation) {
        90 -> Vec2(h - p.y, p.x)
        180 -> Vec2(w - p.x, h - p.y)
        270 -> Vec2(p.y, w - p.x)
        else -> p
    }

    /** Background thread: order the found points; printed dots (and old square codes) are refined onto their centre. */
    private fun refineAuto(frame: ArrayFrame, pts: List<Vec2>, radii: List<Double>): List<Vec2> {
        val refined = if (target.registration == RegistrationKind.MARKERS) pts.mapIndexed { i, p ->
            MarkerSnapper.snapMarker(frame, p, (radii[i] * 2).toInt().coerceIn(8, 60)) ?: p
        } else pts
        return AutoRegistration.order(refined) { toDisplay(it, frame.width, frame.height) }
    }

    private fun onAutoResult(frame: ArrayFrame, r: DotSearch?, points: List<Vec2>?) {
        if (phase != Phase.FRAMING) return
        if (r == null || points == null) {
            // Keep the last outline through one bad frame (a hand, a shadow passing) before dropping it.
            if (++autoMisses >= 2) { auto = null; set { it.copy(autoQuad = null, autoAim = null, autoStatus = searchText()) } }
            return
        }
        autoMisses = 0
        val tol = maxOf(frame.width, frame.height) * 0.01
        val steady = AutoRegistration.same(auto?.points, points, tol)
        auto = AutoFound(frame, points, r)
        val aimPx = if (target.registration == RegistrationKind.DOTS) dotsTarget(frame, points)?.let { (t, h) ->
            if (t.aimPoint == Vec2(t.sheet.widthMm / 2, t.sheet.heightMm / 2)) null else h.inverse().map(t.aimPoint)
        } else null
        val what = if (target.registration == RegistrationKind.MARKERS) "the 4 corner dots" else "the 4 dots"
        set { it.copy(autoQuad = points, autoAim = aimPx, autoStatus = if (steady) "Found $what. Check the outline, then confirm." else "Found $what — hold still…") }
    }

    /** The dots target for these points (sizes turned to match the picture, bull found) and its image→rectangle map. */
    private fun dotsTarget(frame: ArrayFrame, points: List<Vec2>): Pair<TargetDefinition, Homography>? {
        val (w0, h0) = dotsSpacing ?: return null
        val (w, h) = AutoRegistration.orient(points, w0, h0)
        val rect = listOf(Vec2(0.0, 0.0), Vec2(w, 0.0), Vec2(w, h), Vec2(0.0, h))
        val toImg = runCatching { Homography.fromCorrespondences(rect, points) }.getOrNull() ?: return null
        val aim = runCatching { AutoRegistration.findAim(frame, toImg, w, h) }.getOrNull()
        val t = runCatching { BuiltInTargets.dots(w, h, aim) }.getOrNull() ?: return null
        return t to toImg.inverse()
    }

    /** "Use this target": registers the found points (US-39). */
    fun confirmAuto() = scope.launch {
        if (phase != Phase.FRAMING) return@launch
        val a = auto ?: return@launch
        register(a.frame, a.points)
    }

    private suspend fun register(frame: ArrayFrame, points: List<Vec2>) {
        val h: Homography
        if (target.registration == RegistrationKind.DOTS) {
            val (t, toRect) = dotsTarget(frame, points) ?: run { set { it.copy(markWarning = "These points don't form a rectangle — try again.") }; return }
            useTarget(t)
            h = toRect
        } else {
            h = runCatching { Homography.fromCorrespondences(points, target.registrationPointsSheet()) }.getOrNull()
                ?: run { set { it.copy(marks = emptyList(), markHint = hintFor(0), markWarning = "These points don't form a sheet — try again.") }; return }
        }
        frozenFrame = frame
        val ref = runCatching { MovementReference.capture(frame, points) }.getOrNull()
        set { it.copy(autoQuad = null, autoAim = null) }
        applyRegistration(points, h, ref, quick = false)
    }

    /** A tap on the frozen image, in normalised display coordinates. */
    fun onMarkTap(u: Double, v: Double) = scope.launch {
        val st = _state.value
        val pf = st.frozen ?: return@launch
        val frame = frozenFrame ?: return@launch
        if (st.marks.size >= 4) return@launch
        val tap = pf.displayToSensor(u, v)
        val radius = (minOf(frame.width, frame.height) * 0.06).toInt().coerceAtLeast(20)
        val i = st.marks.size
        val snapped = when (target.registration) {
            RegistrationKind.MARKERS -> MarkerSnapper.snapMarker(frame, tap, radius)
            RegistrationKind.DOTS -> AutoRegistration.nearest(frozenCandidates, tap, radius.toDouble())?.center
            RegistrationKind.SHEET_CORNERS -> MarkerSnapper.snapCorner(frame, tap, Corner.entries[i], radius)
        }
        val point = snapped ?: tap
        val marks = st.marks + point
        set { it.copy(marks = marks, markHint = if (marks.size < 4) hintFor(marks.size) else "", markWarning = if (snapped == null) "Couldn't lock onto it — tap closer or zoom in, or keep this point." else null) }
        if (marks.size == 4) {
            // Dots: the order the user tapped in does not matter.
            val pts = if (target.registration == RegistrationKind.DOTS) AutoRegistration.order(marks) { toDisplay(it, frame.width, frame.height) } else marks
            register(frame, pts)
        }
    }

    fun undoMark() = scope.launch { set { val m = it.marks.dropLast(1); it.copy(marks = m, markHint = hintFor(m.size), markWarning = null) } }

    fun remark() = scope.launch { remarkNow(null) }

    private fun remarkNow(banner: String?) {
        detector = null; sensitive = null; movement = null
        camera.setMode(CaptureMode.Auto)
        auto = null; autoMisses = 0
        if (target.registration == RegistrationKind.DOTS) dotsSpacing?.let { (w, h) -> runCatching { BuiltInTargets.dots(w, h) }.getOrNull()?.let { useTarget(it) } }
        set { it.copy(marks = emptyList(), testShots = emptyList(), checks = emptyList(), moved = false, banner = banner, autoQuad = null, autoAim = null, autoStatus = searchText()) }
        enterPhase(Phase.FRAMING)
    }

    /** Framing: skip the automatic search and tap the points by hand. */
    fun markByHand() = freezeForMarking()

    private suspend fun applyRegistration(marks: List<Vec2>, h: Homography, ref: MovementReference?, quick: Boolean) {
        val s = stream ?: return
        imageToSheet = h
        movementRef = ref
        val sheetToImage = h.inverse()
        val region = listOf(Vec2(0.0, 0.0), Vec2(target.sheet.widthMm, 0.0), Vec2(target.sheet.widthMm, target.sheet.heightMm), Vec2(0.0, target.sheet.heightMm))
        val quality = SetupQuality.evaluate(sheetToImage, region, s.width, s.height)
        roi = roiFor(sheetToImage, s.width, s.height)
        roiPoints = marks
        // Exposure plan from the current AE values and the paper brightness inside the ROI (§4.3).
        val ae = camera.lastAe
        val luma = frozenFrame?.let { meanLuma(it, roi!!) } ?: 120.0
        lastMeanLuma = luma
        val caps = camera.capabilities ?: return
        val p = planner.plan(caps.toPlannerCaps(), s, settings.laserProfile, settings.mains, ae?.let { SceneBrightness(it.exposureNs, it.iso, luma) })
        plan = p
        camera.setMode(CaptureMode.Detection(p))
        rebuildDetectors()
        lastMovement = null
        movement = ref?.let { MovementMonitor(it) }
        set { it.copy(quality = quality, plan = p, marks = marks, testShots = emptyList(), testWeak = false) }
        enterPhase(Phase.CHECKS)
        refreshChecks()
        if (settings.clickConfirmation) startMic()
        dbg("registered target=${target.id} points=${marks.joinToString(" ") { "%.1f,%.1f".format(java.util.Locale.ROOT, it.x, it.y) }} roi=${roi} plan=${p.mode} exp=${p.exposureNs} iso=${p.iso} fps=${p.fps} quick=$quick")
        if (quick) {
            // Quick start (US-02): the camera thread checks that the target is where it was (it follows small
            // shifts); go live only when that is confirmed.
            if (movement == null) { startLive(); return }
            var waited = 0
            while (waited < 5000) {
                delay(100); waited += 100
                when (lastMovement) {
                    is MovementStatus.Stable, is MovementStatus.Drift -> { startLive(); return }
                    is MovementStatus.Moved -> { remarkNow("The target or phone moved since last time — find the target again."); return }
                    else -> Unit
                }
                if (phase != Phase.CHECKS) return
            }
            set { it.copy(banner = "Couldn't confirm the target is where it was. Check the picture, then press Start or re-mark.") }
        }
    }

    /** The detection region: the sheet (dots: the rectangle plus a margin, shots land outside the dots too). */
    private fun roiFor(sheetToImage: Homography, w: Int, h: Int): IntRect {
        val region = listOf(Vec2(0.0, 0.0), Vec2(target.sheet.widthMm, 0.0), Vec2(target.sheet.widthMm, target.sheet.heightMm), Vec2(0.0, target.sheet.heightMm))
        val bounds = IntRect(0, 0, w, h)
        val r = IntRect.bounding(region.map { sheetToImage.map(it) }, bounds).expand(if (target.registration == RegistrationKind.DOTS) 0.12 else 0.05, bounds)
        return IntRect(r.left and 1.inv(), r.top and 1.inv(), minOf(w, (r.right + 1) and 1.inv()), minOf(h, (r.bottom + 1) and 1.inv()))
    }

    private fun meanLuma(f: ArrayFrame, r: IntRect): Double {
        var sum = 0L; var n = 0
        var y = r.top
        while (y < r.bottom) { var x = r.left; while (x < r.right) { sum += f.luma(x, y); n++; x += 4 }; y += 4 }
        return if (n == 0) 0.0 else sum.toDouble() / n
    }

    private fun rebuildDetectors() {
        val r = roi ?: return
        val cfg = DetectorConfig.from(settings.laserProfile, plan, calibration)
        detector = ShotDetector(cfg, r)
        sensitive = ShotDetector(cfg.sensitive(), r)
    }

    /** About once a second (D2): at 1 picture per second nearly every shot is missed (vid6), so say it loudly. */
    private fun onSpeed(sp: FrameSpeed) {
        val p = plan ?: return
        val changed = slowGuard.update(sp.usedFps, p.fps)
        set { it.copy(fps = sp.usedFps) }
        if (changed || slowGuard.slow || speedCount++ % 10 == 0) dbg("speed ${speedText(sp)}")
        if (changed && slowGuard.slow) set {
            it.copy(banner = "Camera too slow: %.0f of ${p.fps} pictures per second. Shots will be missed.".format(sp.usedFps) +
                if (debugBuild) " This is the slow debug app — install the release APK." else "")
        }
        if (phase == Phase.CHECKS) refreshChecks()
    }

    private fun speedText(sp: FrameSpeed) = "used=%.1ffps camera=%.1ffps work=%.1fms build=${if (debugBuild) "debug" else "release"}"
        .format(java.util.Locale.ROOT, sp.usedFps, sp.cameraFps, sp.busyMs)

    private fun refreshChecks() {
        val q = _state.value.quality
        val p = plan
        val rows = ArrayList<CheckRow>()
        if (q != null) {
            rows += CheckRow("Target size", when (q.verdict) { SetupQuality.Verdict.GOOD -> CheckState.OK; else -> CheckState.WARN },
                "%.1f px/mm".format(q.pxPerMm) + when {
                    SetupQuality.Hint.ZOOM_IN in q.hints -> " — zoom in"
                    SetupQuality.Hint.MOVE_CLOSER in q.hints -> " — move the phone closer"
                    else -> ""
                })
            rows += CheckRow("View angle", if (q.viewAngleDeg < 35) CheckState.OK else CheckState.WARN,
                "%.0f°".format(q.viewAngleDeg) + if (q.viewAngleDeg >= 35) " — put the phone more in front of the target" else "")
        }
        if (p != null) {
            val sp = camera.speed
            val tooSlow = sp != null && sp.usedFps < SlowCameraGuard.SLOW_FRACTION * p.fps
            rows += CheckRow("Camera speed", if (p.fps >= 60 && !tooSlow) CheckState.OK else CheckState.WARN,
                (if (sp == null) "${p.fps} fps" else "%.0f of ${p.fps} fps, %.0f ms work per picture".format(sp.usedFps, sp.busyMs)) +
                (if (tooSlow) " — too slow, shots will be missed" + (if (sp.phoneTooSlow) " (the phone can't keep up)" else " (the camera delivers too few)") +
                    (if (debugBuild) " · debug app, install the release APK" else "") else " — timing ±%d ms".format(p.frameNs / 2_000_000)) + if (p.mode.name != "MANUAL") " · auto exposure (no manual sensor)" else "")
            val verdict = planner.verdict(p, settings.laserProfile)
            rows += when (verdict) {
                CompatibilityVerdict.Ok -> CheckRow("Laser compatibility", CheckState.OK, "Pulse longer than the shortest detectable (${p.minDetectablePulseNs / 1_000_000} ms)")
                CompatibilityVerdict.Unknown -> CheckRow("Laser compatibility", CheckState.WARN, "Laser not measured yet — run the laser profiler once (menu)")
                is CompatibilityVerdict.Risk -> CheckRow("Laser compatibility", CheckState.WARN, "Pulse ${verdict.pulseMinNs / 1_000_000} ms may be missed (min ${verdict.minDetectableNs / 1_000_000} ms)")
                CompatibilityVerdict.UnsupportedColor -> CheckRow("Laser compatibility", CheckState.FAIL, "This laser colour is not supported yet")
            }
            val warn = p.warnings.map { it.name.lowercase().replace('_', ' ') }
            rows += CheckRow("Lighting", if (warn.any { it.startsWith("too") }) CheckState.WARN else CheckState.OK,
                "Paper brightness %.0f".format(lastMeanLuma) + if (warn.isNotEmpty()) " · " + warn.joinToString() else "")
        }
        val timed = drill.strings.any { it.start !is StartSignal.Manual }
        if (timed) {
            val route = audio.route()
            if (!settings.sound) rows += CheckRow("Sound", CheckState.WARN, "Beeps are off — turn them on in Settings")
            else if (audio.muted()) rows += CheckRow("Sound", CheckState.WARN, "Alarm volume is zero — press volume up now, or you won't hear the beep")
            else rows += CheckRow("Sound", if (route == AudioRoute.BLUETOOTH && !settings.preferSpeaker) CheckState.WARN else CheckState.OK,
                if (route == AudioRoute.BLUETOOTH) (if (settings.preferSpeaker) "Bluetooth connected — beeps forced to the phone speaker" else "Bluetooth adds delay — enable \"Prefer phone speaker\"") else "Phone speaker")
        }
        if (settings.clickConfirmation) {
            val m = mic
            val f = fusion
            rows += when {
                m == null -> CheckRow("Click confirmation", CheckState.WARN, "Microphone not available (permission?)")
                m.silentInput -> CheckRow("Click confirmation", CheckState.WARN, "Microphone gives silence — privacy toggle?")
                f?.heardRate != null -> CheckRow("Click confirmation", if ((f.heardRate ?: 0.0) >= 0.6) CheckState.OK else CheckState.WARN,
                    "Clicks heard: %.0f %%".format((f.heardRate ?: 0.0) * 100) + if ((f.heardRate ?: 0.0) < 0.6) " — move the phone closer or turn it off" else "")
                else -> CheckRow("Click confirmation", CheckState.PENDING, "Listening (source ${m.sourceName}) — fire the test shots")
            }
        }
        val n = _state.value.testShots.size
        rows += CheckRow("Test shots", if (n >= 3) CheckState.OK else CheckState.PENDING,
            if (n >= 3) "3/3 detected — calibrated" else "Fire 3 test shots at the target — at least one on the black ($n/3)")
        set { it.copy(checks = rows) }
    }

    // ---------------------------------------------------------------- detections (session thread)

    private suspend fun onDetections(events: List<DetectorEvent>, sens: List<DetectorEvent>?, mv: MovementStatus?, frameTs: Long) {
        if (sens != null) sensitiveCount += sens.count { it is DetectorEvent.ShotCompleted }
        for (e in events) when (e) {
            is DetectorEvent.ShotCompleted -> onShot(e.shot)
            is DetectorEvent.ShotCancelled -> { fusion?.cancelShot(e.id); held.remove(e.id) }
            is DetectorEvent.LightingChanged -> set { it.copy(banner = "Light changed — shots ignored for a moment") }
            is DetectorEvent.StaticLightMasked -> set { it.copy(banner = "A steady light in view is masked automatically") }
            is DetectorEvent.BlinkerMasked -> {
                e.shotIds.forEach { fusion?.cancelShot(it); held.remove(it) }
                set { st -> st.copy(shots = st.shots.map { s -> if (s.id in e.shotIds) s.copy(flags = s.flags + ShotFlag.SUSPECT_LIGHT) else s }, banner = "A blinking light was found and masked; its shots are marked suspect") }
            }
            else -> Unit
        }
        if (phase == Phase.CHECKS && sens != null) {
            val testCount = _state.value.testShots.size
            if (sensitiveCount > testCount + 1) set { it.copy(testWeak = true) }
        }
        if (mv != null && mv !is MovementStatus.Stable) dbg("movement $mv", frameTs)
        if (mv is MovementStatus.Drift && !_state.value.moved) followDrift(mv.points)
        if (mv is MovementStatus.Moved && !_state.value.moved) {
            haptics.warn()
            set { it.copy(moved = true, banner = "Target or phone moved — find the target again to keep scoring accurate") }
            if (phase == Phase.LIVE) pauseDrill(PauseReason.TARGET_MOVED)
        }
        if (held.isNotEmpty() && !clickRequired()) {
            // The microphone went away or went silent: nothing will confirm the held shots, count them as seen.
            val waiting = held.values.toList(); held.clear()
            for (s in waiting) acceptShot(s, heard = false)
        }
        fusion?.let { f ->
            for (v in f.advance(frameTs)) onAudioVerdict(v)
            set { it.copy(clickHeardRate = f.heardRate, clickOffsetMs = f.learnedOffsetNs?.div(1_000_000), micSilent = mic?.silentInput == true) }
        }
    }

    /** Small shift of the picture: move the registration with it (and the detection region once it is off by 2 %). */
    private fun followDrift(points: List<Vec2>) {
        val s = stream ?: return
        val sheet = target.registrationPointsSheet()
        val h = runCatching { Homography.fromCorrespondences(points, sheet) }.getOrNull() ?: return
        imageToSheet = h
        set { it.copy(marks = points) }
        val off = points.indices.maxOfOrNull { i -> roiPoints.getOrNull(i)?.let { (points[i] - it).length() } ?: 0.0 } ?: 0.0
        if (off > maxOf(s.width, s.height) * 0.02) {
            roi = roiFor(h.inverse(), s.width, s.height)
            roiPoints = points
            rebuildDetectors()
        }
    }

    private fun mapShot(px: Vec2): Vec2? {
        val h = imageToSheet ?: return null
        val sheet = h.map(px)
        return placement.sheetToReal(sheet)
    }

    /** D18b is active: click confirmation with "Count only shots with a click", and a microphone that hears. */
    private fun clickRequired() = settings.clickConfirmation && settings.clickRequired && fusion != null && mic?.silentInput != true

    private suspend fun onShot(s: PixelShot) {
        dbg("shot id=${s.id} px=%.1f,%.1f conf=%.2f peak=%d color=%d ring=%.2f ringColor=%.2f phase=$phase".format(java.util.Locale.ROOT, s.centroidPx.x, s.centroidPx.y, s.confidence, s.peakDelta, s.peakColor, s.ringChange, s.ringColor), s.onsetNs)
        if ((phase == Phase.CHECKS || phase == Phase.LIVE) && clickRequired()) {
            // Shown once its trigger click is heard (≈0.4–0.7 s); a hand or sleeve makes no click and is dropped.
            held[s.id] = s
            fusion?.onShot(s.id, s.onsetNs, s.uncertaintyNs)
            return
        }
        if (phase == Phase.CHECKS || phase == Phase.LIVE) fusion?.onShot(s.id, s.onsetNs, s.uncertaintyNs)
        acceptShot(s, heard = false)
    }

    /** Scores, stores and shows a shot ([heard]: its click was already matched, D18b). */
    private suspend fun acceptShot(s: PixelShot, heard: Boolean) {
        val real = mapShot(s.centroidPx) ?: return
        val score = scorer.score(real, settings.caliberMm)
        val flags = mutableSetOf<ShotFlag>()
        if (s.confidence < 0.5) flags += ShotFlag.LOW_CONFIDENCE
        if (_state.value.moved) flags += ShotFlag.AFTER_MOVEMENT
        val sheet = placement.realToSheet(real)
        if (sheet.x < 0 || sheet.y < 0 || sheet.x > target.sheet.widthMm || sheet.y > target.sheet.heightMm) flags += ShotFlag.OUTSIDE_TARGET
        val live = LiveShot(s.id, null, real, s.onsetNs, score.points, score.label, score.isMiss, flags,
            confidence = if (heard) minOf(1.0, s.confidence + 0.2) else s.confidence, heard = heard)
        if (settings.haptics) haptics.shot()
        if (phase == Phase.CHECKS) {
            calibrator.addTestShot(s.peakDelta, s.peakColor, (s.peakLuma - s.peakDelta).coerceAtLeast(0))
            val list = _state.value.testShots + live
            set { it.copy(testShots = list) }
            if (list.size == 3) {
                calibrator.calibration()?.let { cal ->
                    calibration = cal
                    c.settings.update { it.copy(calibration = cal) }
                    rebuildDetectors()
                }
            }
            refreshChecks()
            return
        }
        if (phase != Phase.LIVE) return
        val running = drillState as? DrillState.Running
        val stringIndex = if (drill.isFreePractice) _state.value.group else running?.stringIndex ?: (drillState as? DrillState.Standby)?.stringIndex
        val sid = sessionId
        var dbId: Long? = null
        if (sid != null) {
            dbId = c.sessions.shots.insert(ShotEntity(
                sessionId = sid, stringIndex = stringIndex, index = shotIndex++, tNs = s.onsetNs, uncertaintyNs = s.uncertaintyNs,
                pxX = s.centroidPx.x, pxY = s.centroidPx.y, realX = real.x, realY = real.y, points = score.points, label = score.label,
                zoneId = score.zoneId, isMiss = score.isMiss, flags = flagBits(flags), confidence = live.confidence, heard = heard,
            ))
        }
        set { it.copy(shots = it.shots + live.copy(dbId = dbId, stringIndex = stringIndex)) }
        dispatch(DrillEvent.Shot(DrillShot(s.id, s.onsetNs, score.points, score.isMiss)))
    }

    private fun flagBits(f: Set<ShotFlag>): Int = f.fold(0) { acc, x -> acc or (1 shl x.ordinal) }

    private suspend fun onAudioVerdict(v: AudioVerdict) {
        dbg("audio $v")
        when (v) {
            is AudioVerdict.Heard -> {
                held.remove(v.shotId)?.let { acceptShot(it, heard = true); return }
                set { st -> st.copy(shots = st.shots.map { if (it.id == v.shotId) it.copy(heard = true, confidence = minOf(1.0, it.confidence + 0.2)) else it },
                    testShots = st.testShots.map { if (it.id == v.shotId) it.copy(heard = true) else it }) }
                _state.value.shots.firstOrNull { it.id == v.shotId }?.dbId?.let { db ->
                    c.sessions.shots.get(db)?.let { e -> c.sessions.shots.update(e.copy(heard = true)) }
                }
                if (phase == Phase.CHECKS) refreshChecks()
            }
            is AudioVerdict.NotHeard -> {
                if (held.remove(v.shotId) != null) {
                    ignoredNoClick++
                    set { it.copy(banner = if (phase == Phase.CHECKS) "A spot was seen but no trigger click heard, so it was not counted. Move the phone closer to you, or turn off \"Count only shots with a click\" in Settings."
                        else "Ignored $ignoredNoClick spot${if (ignoredNoClick == 1) "" else "s"} without a trigger click") }
                } else if (v.expected) set { st -> st.copy(shots = st.shots.map { if (it.id == v.shotId) it.copy(confidence = it.confidence - 0.1) else it }) }
            }
            is AudioVerdict.HeardNotSeen -> if (phase == Phase.LIVE && settings.askHeardNotSeen) {
                set { it.copy(possibleMisses = it.possibleMisses + PossibleMiss(nextLocalId++, v.estimatedOnsetNs)) }
            }
        }
    }

    /** "Heard a shot that wasn't seen — count as miss?" (US-37). */
    fun resolvePossibleMiss(id: Long, countAsMiss: Boolean) = scope.launch {
        val pm = _state.value.possibleMisses.firstOrNull { it.id == id } ?: return@launch
        set { it.copy(possibleMisses = it.possibleMisses.filterNot { m -> m.id == id }) }
        if (!countAsMiss) return@launch
        val sid = sessionId
        val flags = setOf(ShotFlag.MANUAL, ShotFlag.OUTSIDE_TARGET)
        var dbId: Long? = null
        if (sid != null) dbId = c.sessions.shots.insert(ShotEntity(
            sessionId = sid, stringIndex = null, index = shotIndex++, tNs = pm.estimatedNs, uncertaintyNs = 5_000_000, pxX = 0.0, pxY = 0.0,
            realX = 0.0, realY = 0.0, points = 0.0, label = "M", zoneId = null, isMiss = true, flags = flagBits(flags), confidence = 0.5, manual = true, heard = true,
        ))
        val localId = -(nextLocalId++)
        set { it.copy(shots = it.shots + LiveShot(localId, dbId, Vec2(Double.NaN, Double.NaN), pm.estimatedNs, 0.0, "M", true, flags, heard = true)) }
        dispatch(DrillEvent.Shot(DrillShot(localId, pm.estimatedNs, 0.0, true)))
    }

    // ---------------------------------------------------------------- live & drill (session thread)

    fun startLive() = scope.launch {
        if (phase != Phase.CHECKS) return@launch
        held.clear()            // a test shot still waiting for its click must not become the first live shot
        val p = plan ?: return@launch
        val h = imageToSheet ?: return@launch
        val saved = SavedSetup(target.id, placement.printScale, config.distanceM, camera.currentZoom, stream!!.width, stream!!.height,
            h.h.toList(), _state.value.marks, movementRef, calibration)
        val setupJson = json.encodeToString(SavedSetup.serializer(), saved)
        val now = System.currentTimeMillis()
        val sId = setupId?.also { c.sessions.setups.get(it)?.let { e -> c.sessions.setups.update(e.copy(lastUsedAt = now, json = setupJson)) } }
            ?: c.sessions.setups.insert(SetupEntity(createdAt = now, lastUsedAt = now, json = setupJson))
        setupId = sId
        c.settings.update { it.copy(lastSetupId = sId) }
        val id = c.sessions.sessions.insert(SessionEntity(
            startedAt = now, targetId = target.id, drillId = drill.id, distanceM = config.distanceM, printScale = placement.printScale,
            caliberMm = settings.caliberMm, setupJson = setupJson,
        ))
        sessionId = id
        // D18b holds shots up to ≈0.7 s for their click: string ends wait for them (par beeps do not).
        reducer = DrillReducer(drill, SeededRandom(System.nanoTime()), autoRepeatDelayMs = when {
                drill.id == BuiltInDrills.DRAW_ID && settings.drawRepeat -> settings.drawRepeatDelayMs
                settings.autoRepeat -> settings.autoRepeatDelayMs
                else -> null
            },
            autoRestart = settings.autoRepeat,
            settleMs = if (settings.clickConfirmation && settings.clickRequired) 800 else 0)
        drillState = DrillState.Idle
        enterPhase(Phase.LIVE)
        set { it.copy(sessionId = id, plan = p, audioRoute = audio.route()) }
        if (drill.isFreePractice) dispatch(DrillEvent.Command(UserCommand.START_NEXT, c.clocks.bootNow()))
    }

    fun command(cmd: UserCommand) = scope.launch { dispatch(DrillEvent.Command(cmd, c.clocks.bootNow())) }

    /** Free practice: close the current group and start a new one. */
    fun newGroup() = scope.launch {
        set { it.copy(group = it.group + 1) }
        dispatch(DrillEvent.Command(UserCommand.STOP, c.clocks.bootNow()))
        dispatch(DrillEvent.Command(UserCommand.START_NEXT, c.clocks.bootNow()))
    }

    private fun onKey(k: HardwareKey) {
        if (phase != Phase.LIVE) return
        when (k) {
            HardwareKey.VOLUME_UP -> command(UserCommand.START_NEXT)
            HardwareKey.VOLUME_DOWN -> command(UserCommand.STOP)
        }
    }

    private suspend fun dispatch(e: DrillEvent) {
        val r = reducer ?: return
        val (next, effects) = r.reduce(drillState, e)
        drillState = next
        set { it.copy(drillState = next) }
        for (fx in effects) handle(fx)
    }

    private suspend fun pauseDrill(reason: PauseReason) = dispatch(DrillEvent.Pause(reason))

    private suspend fun handle(fx: DrillEffect) {
        when (fx) {
            is DrillEffect.PlayBeep -> {
                val dur = audio.durationNs(fx.kind)
                fusion?.onSelfSound(c.clocks.bootNow(), dur + 300_000_000L)
                val actual = if (settings.sound) audio.play(fx.kind) else c.clocks.bootNow()
                fusion?.onSelfSound(actual, dur)
                set { it.copy(timerApproximate = audio.approximate) }
                dispatch(DrillEvent.BeepPlayed(fx.kind, actual))
            }
            is DrillEffect.Speak -> set { it.copy(banner = when (fx.phrase) {
                Phrase.MAKE_READY -> "Make ready"
                Phrase.STANDBY -> "Standby…"
                Phrase.FALSE_START -> "False start"
                Phrase.STOP -> "Stop"
                Phrase.DRILL_COMPLETE -> "Drill complete"
            }) }
            is DrillEffect.ScheduleTick -> {
                val job = scope.launch {
                    // Never early: delay() counts whole milliseconds, and the drill ignores a tick before its time
                    // (a tick 0.5 ms early left the drill in "Make ready" without a beep).
                    while (true) {
                        val left = fx.atNs - c.clocks.bootNow()
                        if (left <= 0) break
                        delay(left / 1_000_000 + 1)
                    }
                    dispatch(DrillEvent.Tick(c.clocks.bootNow()))
                }
                pendingTicks += job
                pendingTicks.removeAll { it.isCompleted }
            }
            is DrillEffect.FlagShot -> set { st -> st.copy(shots = st.shots.map { if (it.id == fx.shotId) it.copy(flags = it.flags + fx.flag) else it }) }
            is DrillEffect.StringStarted -> set { it.copy(stringStartNs = fx.startNs, banner = null) }
            is DrillEffect.StringFinished -> {
                val r = fx.result
                set { it.copy(lastResult = r, results = it.results + r, stringStartNs = null) }
                sessionId?.let { sid ->
                    c.sessions.strings.insert(StringRunEntity(
                        sessionId = sid, index = r.stringIndex, startNs = r.startNs, totalNs = r.totalNs, points = r.points, hits = r.hits,
                        misses = r.misses, hitFactor = r.hitFactor, passed = r.passed, resultJson = resultJson(r),
                    ))
                }
            }
            is DrillEffect.DrillFinished -> set { it.copy(banner = "Drill complete") }
        }
    }

    private fun resultJson(r: StringResult): String =
        """{"index":${r.stringIndex},"firstShotNs":${r.firstShotNs?.let { it - (r.startNs ?: it) } ?: "null"},"splitsNs":[${r.splitsNs.joinToString(",")}],"early":${r.early},"parMet":${r.parMet}}"""

    fun toggleRangeLayout() = set { it.copy(rangeLayout = !it.rangeLayout) }
    fun toggleCamera() { showCamera = !showCamera; set { it.copy(showCamera = showCamera, preview = if (showCamera) it.preview else null) } }
    fun dismissBanner() = set { it.copy(banner = null) }

    /** Ends the session and returns its id (for the summary screen). */
    suspend fun finish(): Long? {
        val done = scope.launch {
            val st = drillState
            if (st is DrillState.Running) dispatch(DrillEvent.Command(UserCommand.STOP, c.clocks.bootNow()))
            sessionId?.let { c.sessions.sessions.setStatus(it, SessionStatus.COMPLETED, System.currentTimeMillis()) }
            enterPhase(Phase.FINISHED)
            shutdown() // on the session thread: nothing else touches the camera or mic meanwhile
        }
        done.join()
        return sessionId
    }

    // ---------------------------------------------------------------- microphone (D18)

    private fun startMic() {
        if (mic != null) return
        // The microphone also runs for the debug recording when click confirmation is off; then there is no fusion.
        val f = if (settings.clickConfirmation) ShotAudioFusion() else null
        val m = MicClickSource(c.appContext, c.clocks) { click ->
            recorder?.note("click snr=%.1f high=%.2f decay=%.0f ms peak=%.4f before=%.2f".format(java.util.Locale.ROOT, click.snr, click.highFraction, click.decayMs, click.peak, click.before), click.timeNs)
            if (f != null) scope.launch { f.onClick(click) }
        }
        m.pcmTap = recorder?.let { r -> r::onPcm }
        if (m.start()) { mic = m; fusion = f; held.clear() } else if (f != null) set { it.copy(banner = "Microphone unavailable — click confirmation is off for this session") }
    }

    // ---------------------------------------------------------------- debug clip (D17)

    fun recordClip(seconds: Int = 10) = scope.launch {
        if (clipWriter != null) return@launch
        val r = roi ?: return@launch
        val dir = File(c.appContext.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.filter { it.name.endsWith(".odfclip") }?.sortedBy { it.lastModified() }?.dropLast(2)?.forEach { it.delete() }
        val file = File(dir, "odf-${System.currentTimeMillis()}.odfclip")
        val p = plan
        val header = ClipHeader(
            device = "${Build.MANUFACTURER} ${Build.MODEL}", roi = r, fps = p?.fps ?: 30,
            planJson = p?.let { json.encodeToString(ExposurePlan.serializer(), it) } ?: "",
            homography = imageToSheet?.h?.toList(), notes = "target=${target.id}" + (camera.speed?.let { " " + speedText(it) } ?: ""),
        )
        clipUntilNs = c.clocks.bootNow() + seconds * 1_000_000_000L
        clipWriter = OdfClipWriter(file.outputStream(), header)
        set { it.copy(recordingClip = true, lastClip = file) }
    }

    private fun finishClip() {
        val w = synchronized(clipLock) { clipWriter.also { clipWriter = null } } ?: return
        runCatching { w.close() }
        set { it.copy(recordingClip = false) }
    }

    // ---------------------------------------------------------------- lifecycle

    /** App went to the background: release the camera and microphone; the drill is paused (N10). */
    fun onLifecyclePause() = scope.launch {
        backgrounded = true
        if (phase == Phase.LIVE) {
            interrupted = true
            pauseDrill(PauseReason.INTERRUPTED)
            sessionId?.let { c.sessions.sessions.setStatus(it, SessionStatus.INTERRUPTED, null) }
        }
        finishClip()
        camera.close()
        stopRecording()
        mic?.stop(); mic = null
    }

    /** Back in the foreground: reopen, check for movement (US-16). */
    fun onLifecycleResume() = scope.launch {
        backgrounded = false
        // STARTING: start() is still opening the camera and will keep it now that the app is visible again.
        if (phase == Phase.ERROR || phase == Phase.FINISHED || phase == Phase.STARTING) return@launch
        val id = c.cameras.backCameraId() ?: return@launch
        val s = stream ?: return@launch
        try { openCamera(id, s) } catch (e: Exception) { fail("Could not reopen the camera: ${e.message}"); return@launch }
        camera.setZoom(_state.value.zoom)
        plan?.takeIf { phase == Phase.CHECKS || phase == Phase.LIVE }?.let { camera.setMode(CaptureMode.Detection(it)) }
        rebuildDetectors()
        if (settings.clickConfirmation && (phase == Phase.CHECKS || phase == Phase.LIVE)) startMic()
        recorder?.let { r -> mic?.let { it.pcmTap = r::onPcm } }
        if (interrupted) {
            interrupted = false
            sessionId?.let { c.sessions.sessions.setStatus(it, SessionStatus.ACTIVE, null) }
            // The live movement monitor checks the reopened camera within a second and raises "moved" if needed.
            if (drill.isFreePractice) dispatch(DrillEvent.Command(UserCommand.START_NEXT, c.clocks.bootNow()))
            else set { it.copy(banner = "Resumed — press Start for the next string") }
        }
    }

    private fun shutdown() {
        c.captureVolumeKeys = false
        pendingTicks.forEach { it.cancel() }
        finishClip()
        camera.release()
        stopRecording()
        mic?.stop(); mic = null
        audio.release()
    }

    override fun onCleared() {
        shutdown()
        sessionThread.shutdown()
    }
}
