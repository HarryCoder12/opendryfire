// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.detect

import io.github.opendryfire.core.common.IntRect
import io.github.opendryfire.core.common.Vec2
import kotlin.math.abs
import kotlin.math.sqrt

data class MeasuredPulse(val px: Vec2, val onsetNs: Long, val frames: Int, val durationNs: Long, val peakDelta: Int, val meanCrOffset: Double, val areaPx: Int, val peakColor: Int = 0)

enum class ProfilerIssue { NO_SHOTS, TOO_FEW_SHOTS, IRREGULAR, CONTINUOUS, COARSE }

data class ProfilerResult(
    val pulses: List<MeasuredPulse>,
    val profile: LaserProfile?,
    val outliers: Int,
    val issues: List<ProfilerIssue>,
)

/**
 * Laser pulse profiler (D14, IMPLEMENTATION_PLAN §6). Runs a red and a green colour-gated detector side by side
 * (the shooter's moving shadow is bright-ish but colourless, so a colour-blind detector would count it) and turns
 * completed pulses of the colour that fired more into a [LaserProfile]. Multi-pulse groups are merged when gaps
 * are < 3 frames.
 */
class PulseProfiler(roi: IntRect, private val fps: Double) {
    private val frameNs = (1e9 / fps).toLong()
    private val base = DetectorConfig.DEFAULT.copy(staticLightNs = 3_000_000_000L, cooldownNs = 0, mergeGapFrames = 1, blinkerDetection = false)
    private val detectors = LaserColor.entries.associateWith { ShotDetector(base.copy(color = it), roi) }
    private val raw = LaserColor.entries.associateWith { ArrayList<MeasuredPulse>() }
    private var continuousSeen = false
    var onPulse: ((count: Int) -> Unit)? = null

    private val bestColor: LaserColor get() = LaserColor.entries.maxBy { groups(raw.getValue(it)).size }
    val count: Int get() = groups(raw.getValue(bestColor)).size

    fun addFrame(frame: FrameView) {
        for ((color, detector) in detectors) for (e in detector.process(frame)) when (e) {
            is DetectorEvent.ShotCompleted -> {
                val s = e.shot
                raw.getValue(color) += MeasuredPulse(s.centroidPx, s.onsetNs, s.frames, s.frames * frameNs, s.peakDelta, s.meanCrOffset, s.areaPx, s.peakColor)
                onPulse?.invoke(count)
            }
            is DetectorEvent.StaticLightMasked -> continuousSeen = true
            else -> Unit
        }
    }

    private fun groups(list: List<MeasuredPulse>): List<List<MeasuredPulse>> {
        val out = ArrayList<MutableList<MeasuredPulse>>()
        for (p in list.sortedBy { it.onsetNs }) {
            val last = out.lastOrNull()?.last()
            if (last != null && p.onsetNs - (last.onsetNs + last.durationNs) < 3 * frameNs && p.px.distanceTo(last.px) < 20) out.last() += p
            else out += mutableListOf(p)
        }
        return out
    }

    fun result(): ProfilerResult {
        val color = bestColor
        val gs = groups(raw.getValue(color))
        val issues = mutableListOf<ProfilerIssue>()
        if (fps < 100) issues += ProfilerIssue.COARSE
        if (gs.isEmpty()) {
            if (continuousSeen) issues += ProfilerIssue.CONTINUOUS else issues += ProfilerIssue.NO_SHOTS
            val profile = if (continuousSeen) LaserProfile(LaserColor.RED, PulseType.CONTINUOUS, 0, 0, 0, 0, null, 0, 0, 0.0, fps, frameNs, 0) else null
            return ProfilerResult(emptyList(), profile, 0, issues)
        }
        if (gs.size < 3) issues += ProfilerIssue.TOO_FEW_SHOTS
        val multi = gs.count { it.size > 1 } > gs.size / 2
        val durations = gs.map { g -> if (multi) g.last().onsetNs + g.last().durationNs - g.first().onsetNs else g.first().durationNs }
        val median = durations.sorted()[durations.size / 2].toDouble()
        val outliers = durations.count { abs(it - median) > 0.3 * median }
        if (outliers > gs.size / 5) issues += ProfilerIssue.IRREGULAR
        val good = durations.filter { abs(it - median) <= 0.3 * median }.ifEmpty { durations }
        val mean = good.average()
        val sd = if (good.size > 1) sqrt(good.sumOf { (it - mean) * (it - mean) } / (good.size - 1)) else 0.0
        val pulses = gs.flatten()
        val gaps = gs.filter { it.size > 1 }.flatMap { g -> g.zipWithNext { a, b -> b.onsetNs - (a.onsetNs + a.durationNs) } }
        val profile = LaserProfile(
            color = color,
            pulseType = if (multi) PulseType.MULTI_PULSE else PulseType.PULSE,
            pulseMeanNs = mean.toLong(), pulseMinNs = good.min(), pulseMaxNs = good.max(), pulseSdNs = sd.toLong(),
            multiPulseGapNs = gaps.maxOrNull(),
            peakLumaDelta = pulses.minOf { it.peakDelta },
            peakColor = pulses.minOf { it.peakColor },
            spotAreaPx = pulses.map { it.areaPx }.average(),
            measuredAtFps = fps, resolutionNs = frameNs, shots = gs.size,
        )
        return ProfilerResult(pulses, profile, outliers, issues)
    }
}

/** Sensitivity calibration from test shots (D7). */
class SensitivityCalibrator {
    private val peaks = ArrayList<Pair<Int, Int>>()
    val count: Int get() = peaks.size

    /**
     * @param backgroundLuma luma under the dot before the shot (peakLuma − peakDelta). Shots on black ink are
     * normalised to their white-paper equivalent, matching how the detector scales its threshold (D3).
     */
    fun addTestShot(peakDelta: Int, peakColor: Int, backgroundLuma: Int = REFERENCE_LUMA) {
        val f = if (backgroundLuma >= REFERENCE_LUMA) 1.0 else (REFERENCE_LUMA + 10.0) / (backgroundLuma.coerceAtLeast(0) + 10.0)
        peaks += (peakDelta * f).toInt() to (peakColor * f).toInt()
    }

    private companion object { const val REFERENCE_LUMA = 60 }

    fun calibration(): Calibration? {
        if (peaks.isEmpty()) return null
        val minDelta = peaks.minOf { it.first }
        val minColor = peaks.minOf { it.second }
        return Calibration(
            tAbs = (0.4 * minDelta).toInt().coerceIn(15, 60),
            tColor = (0.4 * minColor).toInt().coerceIn(6, 60),
        )
    }
}
