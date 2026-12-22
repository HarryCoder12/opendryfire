// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Range
import android.view.Surface
import io.github.opendryfire.core.detect.ExposurePlan
import io.github.opendryfire.core.detect.FrameSpeed
import io.github.opendryfire.core.detect.FrameSpeedMeter
import io.github.opendryfire.core.detect.ExposureMode
import io.github.opendryfire.core.detect.FrameMeta
import io.github.opendryfire.core.detect.FrameView
import io.github.opendryfire.core.detect.PlannerCaps
import io.github.opendryfire.core.detect.StreamChoice
import io.github.opendryfire.core.detect.StreamSize
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One timebase (IMPLEMENTATION_PLAN §3.3): everything is CLOCK_BOOTTIME ns. Camera timestamps are BOOTTIME when
 * the sensor's timestamp source is REALTIME; otherwise they are mapped with a running minimum of arrival − timestamp.
 * AudioTrack/AudioRecord timestamps are CLOCK_MONOTONIC (System.nanoTime) and are mapped with [monoToBoot].
 */
class AndroidClocks {
    fun bootNow(): Long = SystemClock.elapsedRealtimeNanos()
    fun monoToBoot(monoNs: Long): Long = monoNs + (SystemClock.elapsedRealtimeNanos() - System.nanoTime())
}

/** Camera facts the app needs (CODE_STRUCTURE §3.1), read once per camera. */
data class CameraCapabilitiesInfo(
    val id: String,
    val hardwareLevel: Int,
    val manualSensor: Boolean,
    val aeFpsRanges: List<IntRange>,
    val exposureRangeNs: LongRange?,
    val isoRange: IntRange?,
    val zoomMax: Float,
    val zoomRatioApi: Boolean,
    val activeArray: Rect,
    val yuvSizes: List<StreamSize>,
    val timestampRealtime: Boolean,
    val sensorOrientation: Int,
    val focalLengthsMm: List<Float>,
    val minFocusDistance: Float,
    /** The camera takes the frame rate as a session parameter (Android 9+). */
    val fpsIsSessionKey: Boolean = false,
) {
    fun toPlannerCaps() = PlannerCaps(
        manualSensor = manualSensor, fpsRanges = aeFpsRanges, exposureRangeNs = exposureRangeNs,
        isoRange = isoRange, yuvSizes = yuvSizes,
    )

    val hardwareLevelName: String get() = when (hardwareLevel) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        else -> "EXTERNAL/$hardwareLevel"
    }
}

class CameraRepository(context: Context) {
    private val manager = context.getSystemService(CameraManager::class.java)

    /** The main back camera: the first back-facing id (the logical default on most phones). */
    fun backCameraId(): String? = runCatching {
        manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            ?: manager.cameraIdList.firstOrNull()
    }.getOrNull()

    fun capabilities(id: String): CameraCapabilitiesInfo {
        val c = manager.getCameraCharacteristics(id)
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList() ?: emptyList()
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.map {
            StreamSize(it.width, it.height, map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, it))
        } ?: emptyList()
        val zoomRange = if (Build.VERSION.SDK_INT >= 30) c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) else null
        return CameraCapabilitiesInfo(
            id = id,
            hardwareLevel = c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) ?: CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY,
            manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps,
            aeFpsRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.map { it.lower..it.upper } ?: listOf(30..30),
            exposureRangeNs = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { it.lower..it.upper },
            isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { it.lower..it.upper },
            zoomMax = zoomRange?.upper ?: (c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f),
            zoomRatioApi = zoomRange != null,
            activeArray = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 4000, 3000),
            yuvSizes = sizes,
            timestampRealtime = c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME,
            sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            focalLengthsMm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList() ?: emptyList(),
            minFocusDistance = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            fpsIsSessionKey = Build.VERSION.SDK_INT >= 28 && c.availableSessionKeys.orEmpty().any { it.name == CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE.name },
        )
    }

    internal val cameraManager: CameraManager get() = manager
}

sealed interface CameraEvent {
    data object Opened : CameraEvent
    data class Lost(val reason: String) : CameraEvent
    data class Error(val code: Int) : CameraEvent
}

/** How the capture request is set up. */
sealed interface CaptureMode {
    /** Framing/registration: auto exposure, continuous AF. */
    data object Auto : CaptureMode
    /** Detection: the exposure plan (manual sensor or AE locked), focus and white balance locked. */
    data class Detection(val plan: ExposurePlan) : CaptureMode
}

/** Latest AE values, used to compute [io.github.opendryfire.core.detect.SceneBrightness]. */
data class AeSnapshot(val exposureNs: Long, val iso: Int, val frameDurationNs: Long, val focusDistance: Float?)

/**
 * Camera2 controller (IMPLEMENTATION_PLAN §4): one capture session with one YUV ImageReader on a dedicated
 * thread. Frames go to [FrameSink] synchronously on that thread and the image is closed right after, so the sink
 * must copy what it keeps. The UI preview is rendered from the same frames (no second stream).
 */
class CameraController(private val repo: CameraRepository, private val clocks: AndroidClocks) {
    fun interface FrameSink { fun onFrame(frame: FrameView) }

    private val thread = HandlerThread("odf-camera", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    // Written by open()/close() on the caller's thread, read on the camera thread.
    @Volatile private var device: CameraDevice? = null
    @Volatile private var session: CameraCaptureSession? = null
    @Volatile private var reader: ImageReader? = null
    @Volatile private var caps: CameraCapabilitiesInfo? = null
    @Volatile private var stream: StreamChoice? = null
    @Volatile private var sink: FrameSink? = null
    @Volatile private var mode: CaptureMode = CaptureMode.Auto
    @Volatile private var zoom: Float = 1f
    @Volatile var lastAe: AeSnapshot? = null
        private set
    private val results = ConcurrentHashMap<Long, TotalCaptureResult>()
    private var frameIndex = 0L
    @Volatile private var bootOffsetNs = Long.MAX_VALUE
    private var lockedFocus: Float? = null

    private val _events = MutableSharedFlow<CameraEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<CameraEvent> get() = _events

    /** Measured frames per second (diagnostics, thermal check). */
    val measuredFps: Double get() = speed?.usedFps ?: 0.0
    /** Latest speed measurement, replaced about once a second; null until the first one. */
    @Volatile var speed: FrameSpeed? = null
        private set
    @Volatile private var meter = FrameSpeedMeter()

    /** Second output (debug video encoder); null when not recording or the phone refused the extra stream. */
    @Volatile private var extra: Surface? = null

    /**
     * Opens the camera. [extraSurface] (debug recording) is added as a second output; if the phone cannot run both,
     * the camera opens without it. Returns true when [extraSurface] is in use.
     */
    @SuppressLint("MissingPermission") // The caller checks CAMERA before opening (SCR-20).
    suspend fun open(cameraId: String, stream: StreamChoice, extraSurface: Surface? = null, sink: FrameSink): Boolean {
        close() // never hold two devices (e.g. a reopen after the camera was lost)
        this.caps = repo.capabilities(cameraId)
        this.stream = stream
        this.sink = sink
        speed = null; meter = FrameSpeedMeter()
        val dev = suspendCancellableCoroutine { cont ->
            repo.cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) { if (cont.isActive) cont.resume(camera) else camera.close() }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close(); _events.tryEmit(CameraEvent.Lost("disconnected"))
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("Camera disconnected"))
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close(); _events.tryEmit(CameraEvent.Error(error))
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("Camera error $error"))
                }
            }, handler)
        }
        device = dev
        val r = ImageReader.newInstance(stream.width, stream.height, ImageFormat.YUV_420_888, 4)
        r.setOnImageAvailableListener({ onImage(it) }, handler)
        reader = r
        var withExtra = extraSurface != null
        val s = try { createSession(dev, listOfNotNull(r.surface, extraSurface)) } catch (e: Exception) {
            if (extraSurface == null) throw e
            withExtra = false
            createSession(dev, listOf(r.surface))
        }
        session = s
        extra = if (withExtra) extraSurface else null
        _events.tryEmit(CameraEvent.Opened)
        applyRequest()
        return withExtra
    }

    private suspend fun createSession(dev: CameraDevice, surfaces: List<Surface>): CameraCaptureSession = suspendCancellableCoroutine { cont ->
        val cb = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) { if (cont.isActive) cont.resume(session) else session.close() }
            override fun onConfigureFailed(session: CameraCaptureSession) {
                if (cont.isActive) cont.resumeWithException(IllegalStateException("Session configuration failed"))
            }
        }
        if (Build.VERSION.SDK_INT >= 28) {
            val cfg = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, surfaces.map { OutputConfiguration(it) }, executor, cb)
            // Tell the camera the frame rate before it picks a sensor mode; asked only later, it may stay at 30 fps (C1).
            val c = caps; val st = stream
            val range = if (c != null && st != null && c.fpsIsSessionKey) fpsRange(c, st.fps) else null
            if (range != null) cfg.setSessionParameters(dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range) }.build())
            dev.createCaptureSession(cfg)
        } else {
            @Suppress("DEPRECATION") dev.createCaptureSession(surfaces, cb, handler)
        }
    }

    /** Camera sensor timestamp → CLOCK_BOOTTIME ns (same conversion as the frames get). */
    fun toBootNs(sensorTs: Long): Long = if (caps?.timestampRealtime != false || bootOffsetNs == Long.MAX_VALUE) sensorTs else sensorTs + bootOffsetNs

    fun setMode(m: CaptureMode) { mode = m; if (m is CaptureMode.Auto) lockedFocus = null else lockedFocus = lastAe?.focusDistance; handler.post { applyRequest() } }
    fun setZoom(ratio: Float) { zoom = ratio.coerceIn(1f, caps?.zoomMax ?: 1f); handler.post { applyRequest() } }
    fun setSink(s: FrameSink?) { sink = s }
    val capabilities: CameraCapabilitiesInfo? get() = caps
    val currentStream: StreamChoice? get() = stream
    val currentZoom: Float get() = zoom

    private fun applyRequest() {
        val dev = device ?: return
        val s = session ?: return
        val r = reader ?: return
        val c = caps ?: return
        val st = stream ?: return
        try {
            val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            b.addTarget(r.surface)
            extra?.let { b.addTarget(it) }
            // Stabilisation shifts and crops the image, which would break the target registration (DEVICE_PORTING C8).
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
            if (c.zoomRatioApi && Build.VERSION.SDK_INT >= 30) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            } else if (zoom > 1f) {
                val a = c.activeArray
                val w = (a.width() / zoom).toInt(); val h = (a.height() / zoom).toInt()
                b.set(CaptureRequest.SCALER_CROP_REGION, Rect(a.centerX() - w / 2, a.centerY() - h / 2, a.centerX() + w / 2, a.centerY() + h / 2))
            }
            when (val m = mode) {
                CaptureMode.Auto -> {
                    b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange(c, st.fps) ?: Range(15, 30))
                }
                is CaptureMode.Detection -> {
                    val p = m.plan
                    b.set(CaptureRequest.CONTROL_AWB_LOCK, true)
                    // Also with manual exposure: without it the Pixel 8a delivered 30 fps although 60 was asked for
                    // through SENSOR_FRAME_DURATION (vid6, DEVICE_PORTING C1).
                    fpsRange(c, p.fps)?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                    val focus = lockedFocus
                    if (focus != null && c.minFocusDistance > 0f) {
                        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focus)
                    } else {
                        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    }
                    if (p.mode == ExposureMode.MANUAL && c.manualSensor) {
                        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, p.exposureNs)
                        b.set(CaptureRequest.SENSOR_SENSITIVITY, p.iso)
                        b.set(CaptureRequest.SENSOR_FRAME_DURATION, p.frameNs)
                    } else {
                        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        b.set(CaptureRequest.CONTROL_AE_LOCK, true)
                    }
                }
            }
            s.setRepeatingRequest(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
                    results[ts] = result
                    meter.onCapture(result.frameNumber, ts)
                    if (results.size > 16) results.keys.sorted().take(results.size - 16).forEach { results.remove(it) }
                    lastAe = AeSnapshot(
                        result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L,
                        result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100,
                        result.get(CaptureResult.SENSOR_FRAME_DURATION) ?: (1_000_000_000L / st.fps),
                        result.get(CaptureResult.LENS_FOCUS_DISTANCE),
                    )
                }
            }, handler)
        } catch (e: Exception) {
            _events.tryEmit(CameraEvent.Lost(e.message ?: "capture failed"))
        }
    }

    /** The narrowest range the phone offers for [fps] (a fixed one when it exists), or null. */
    private fun fpsRange(c: CameraCapabilitiesInfo, fps: Int): Range<Int>? =
        c.aeFpsRanges.filter { fps in it }.minByOrNull { it.last - it.first }?.let { Range(it.first, it.last) }

    private fun onImage(r: ImageReader) {
        val img = try { r.acquireLatestImage() } catch (_: IllegalStateException) { null } ?: return
        try {
            val c = caps ?: return
            val ts = img.timestamp
            val now = clocks.bootNow()
            val bootTs = if (c.timestampRealtime) ts else {
                val off = now - ts
                if (off < bootOffsetNs) bootOffsetNs = off
                ts + bootOffsetNs
            }
            val res = results.remove(ts)
            val ae = lastAe
            val frameNs = res?.get(CaptureResult.SENSOR_FRAME_DURATION) ?: ae?.frameDurationNs ?: (1_000_000_000L / (stream?.fps ?: 30))
            val exp = res?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: ae?.exposureNs ?: frameNs / 2
            val skew = res?.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: (frameNs - exp).coerceAtLeast(0)
            val meta = FrameMeta(
                index = frameIndex++, sensorTimestampNs = bootTs, exposureNs = exp, frameDurationNs = frameNs,
                rollingShutterSkewNs = skew, iso = res?.get(CaptureResult.SENSOR_SENSITIVITY) ?: ae?.iso ?: 100,
                sensorRows = img.height,
            )
            sink?.onFrame(ImageFrameView(img, meta))
            val end = clocks.bootNow()
            meter.onFrame(end, end - now)?.let { speed = it }
        } catch (_: Exception) {
            // A single bad frame must not kill the camera thread.
        } finally {
            img.close()
        }
    }

    fun close() {
        sink = null
        runCatching { session?.close() }; session = null
        runCatching { device?.close() }; device = null
        runCatching { reader?.close() }; reader = null
        extra = null
        results.clear()
    }

    fun release() { close(); thread.quitSafely() }
}

/** [FrameView] over a YUV_420_888 [Image]; honours row and pixel strides (DEVICE_PORTING C7). Valid only until the image closes. */
class ImageFrameView(private val img: Image, override val meta: FrameMeta) : FrameView {
    override val width: Int = img.width
    override val height: Int = img.height
    private val yPlane = img.planes[0]
    private val vPlane = img.planes[2]
    private val yBuf: ByteBuffer = yPlane.buffer
    private val vBuf: ByteBuffer = vPlane.buffer
    private val yRow = yPlane.rowStride
    private val yPix = yPlane.pixelStride
    private val vRow = vPlane.rowStride
    private val vPix = vPlane.pixelStride
    private var vRowBuf = ByteArray(0)

    override fun copyLumaRow(y: Int, x0: Int, len: Int, dst: ByteArray, dstOff: Int) {
        val base = y * yRow + x0 * yPix
        if (yPix == 1) {
            yBuf.position(base); yBuf.get(dst, dstOff, len)
        } else for (i in 0 until len) dst[dstOff + i] = yBuf.get(base + i * yPix)
    }

    override fun copyChromaVRow(yHalf: Int, x0Half: Int, lenHalf: Int, dst: ByteArray, dstOff: Int) {
        val base = yHalf * vRow + x0Half * vPix
        val limit = vBuf.limit()
        // One bulk read per row: single reads from a camera buffer are slow. The last row may end early.
        val n = minOf((lenHalf - 1) * vPix + 1, limit - base).coerceAtLeast(0)
        if (vRowBuf.size < n) vRowBuf = ByteArray(n)
        vBuf.position(minOf(base, limit)); vBuf.get(vRowBuf, 0, n)
        for (i in 0 until lenHalf) {
            val idx = i * vPix
            dst[dstOff + i] = if (idx < n) vRowBuf[idx] else 128.toByte()
        }
    }
}
