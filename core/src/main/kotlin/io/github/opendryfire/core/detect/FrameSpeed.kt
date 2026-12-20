// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.detect

/**
 * How fast pictures really arrive (D2). [usedFps]: pictures the detector analysed; [cameraFps]: pictures the camera
 * took (0 = unknown); [busyMs]: mean time spent on one picture. Used far below camera = the phone can't keep up.
 */
data class FrameSpeed(val usedFps: Double, val cameraFps: Double, val busyMs: Double) {
    val phoneTooSlow: Boolean get() = cameraFps > usedFps * 1.5
}

/** Measures [FrameSpeed] in windows of about one second. Camera thread only. */
class FrameSpeedMeter(private val windowNs: Long = 1_000_000_000L) {
    private var startNs = Long.MIN_VALUE
    private var count = 0
    private var busyNs = 0L
    private var firstNo = -1L; private var firstTs = 0L
    private var lastNo = -1L; private var lastTs = 0L

    /** Every picture the camera took, also the ones that were skipped. */
    fun onCapture(frameNumber: Long, sensorTs: Long) {
        if (firstNo < 0) { firstNo = frameNumber; firstTs = sensorTs }
        lastNo = frameNumber; lastTs = sensorTs
    }

    /** An analysed picture, finished at [nowNs] after [tookNs] of work. Returns the speed once per window. */
    fun onFrame(nowNs: Long, tookNs: Long): FrameSpeed? {
        if (startNs == Long.MIN_VALUE) { startNs = nowNs; return null }
        count++; busyNs += tookNs
        val dt = nowNs - startNs
        if (dt < windowNs) return null
        val cam = if (lastTs > firstTs && lastNo > firstNo) (lastNo - firstNo) * 1e9 / (lastTs - firstTs) else 0.0
        val r = FrameSpeed(count * 1e9 / dt, cam, busyNs / 1e6 / count)
        startNs = nowNs; count = 0; busyNs = 0; firstNo = lastNo; firstTs = lastTs
        return r
    }
}

/** Decides when the speed is too low to trust: [windows] slow windows in a row, so a short hiccup stays quiet. */
class SlowCameraGuard(private val windows: Int = 3) {
    private var bad = 0
    var slow = false; private set

    /** Returns true when the state changed. */
    fun update(usedFps: Double, plannedFps: Int): Boolean {
        val before = slow
        if (usedFps < SLOW_FRACTION * plannedFps) { if (++bad >= windows) slow = true } else { bad = 0; slow = false }
        return slow != before
    }

    companion object {
        /** 30 instead of 60 fps is already too slow: short pulses fall between two exposures. */
        const val SLOW_FRACTION = 0.7
    }
}
