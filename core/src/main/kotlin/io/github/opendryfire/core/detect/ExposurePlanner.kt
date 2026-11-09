// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.detect

import io.github.opendryfire.core.common.MainsFrequency
import kotlinx.serialization.Serializable

@Serializable
data class StreamSize(val width: Int, val height: Int, val minFrameDurationNs: Long)

/** Pure summary of camera capabilities needed for planning. */
data class PlannerCaps(
    val manualSensor: Boolean,
    val fpsRanges: List<IntRange>,
    val exposureRangeNs: LongRange?,
    val isoRange: IntRange?,
    val yuvSizes: List<StreamSize>,
)

@Serializable
data class SceneBrightness(val aeExposureNs: Long, val aeIso: Int, val meanLuma: Double)

@Serializable
data class StreamChoice(val width: Int, val height: Int, val fps: Int)

enum class ExposureMode { MANUAL, AE_LOCKED }

enum class PlanWarning { NO_MANUAL_SENSOR, LOW_FPS, FLICKER_POSSIBLE, TOO_BRIGHT, TOO_DARK, BLIND_GAP }

@Serializable
data class ExposurePlan(
    val fps: Int,
    val streamWidth: Int,
    val streamHeight: Int,
    val exposureNs: Long,
    val iso: Int,
    val mode: ExposureMode,
    val blindGapNs: Long,
    val minDetectablePulseNs: Long,
    val warnings: List<PlanWarning> = emptyList(),
) {
    val frameNs: Long get() = 1_000_000_000L / fps
}

sealed interface CompatibilityVerdict {
    data object Unknown : CompatibilityVerdict
    data object Ok : CompatibilityVerdict
    data class Risk(val pulseMinNs: Long, val minDetectableNs: Long) : CompatibilityVerdict
    data object UnsupportedColor : CompatibilityVerdict
}

/** Exposure planning rules (IMPLEMENTATION_PLAN §4.3). */
class ExposurePlanner(
    private val targetLuma: Double = 60.0,
    private val overlapMinNs: Long = 2_000_000L,
    private val defaultPulseMinNs: Long = 10_000_000L,
) {
    fun chooseStream(caps: PlannerCaps): StreamChoice {
        val fixed = caps.fpsRanges.filter { it.first == it.last }.map { it.last }.toSet()
        val maxUpper = caps.fpsRanges.maxOfOrNull { it.last } ?: 30
        val candidatesFps = (if (fixed.isNotEmpty()) fixed else setOf(maxUpper)).filter { it in 24..120 }.ifEmpty { listOf(30) }
        // Prefer 60, then higher (≤120), then lower.
        val ordered = candidatesFps.sortedWith(compareBy({ if (it == 60) 0 else if (it > 60) 1 else 2 }, { -it }))
        val sizes = caps.yuvSizes.filter { it.width <= 1920 }.sortedByDescending { it.width.toLong() * it.height }
        for (fps in ordered) {
            val frame = 1_000_000_000L / fps
            val ok = sizes.filter { it.minFrameDurationNs <= frame + 100_000 }
            val pick = ok.firstOrNull { it.width >= 1280 } ?: ok.firstOrNull()
            if (pick != null) return StreamChoice(pick.width, pick.height, fps)
        }
        val fallback = sizes.lastOrNull() ?: StreamSize(1280, 720, 33_333_333L)
        return StreamChoice(fallback.width, fallback.height, 30)
    }

    fun plan(
        caps: PlannerCaps,
        stream: StreamChoice,
        profile: LaserProfile?,
        mains: MainsFrequency,
        brightness: SceneBrightness?,
    ): ExposurePlan {
        val t = 1_000_000_000L / stream.fps
        val pMin = profile?.pulseMinNs ?: defaultPulseMinNs
        val warnings = mutableListOf<PlanWarning>()
        if (stream.fps < 60) warnings += PlanWarning.LOW_FPS
        if (!caps.manualSensor || caps.exposureRangeNs == null || caps.isoRange == null) {
            warnings += PlanWarning.NO_MANUAL_SENSOR
            val e = (brightness?.aeExposureNs ?: (t / 2)).coerceAtMost(t)
            val gap = (t - e).coerceAtLeast(0)
            if (pMin < gap + overlapMinNs) warnings += PlanWarning.BLIND_GAP
            return ExposurePlan(stream.fps, stream.width, stream.height, e, brightness?.aeIso ?: 100, ExposureMode.AE_LOCKED,
                gap, gap + overlapMinNs, warnings)
        }
        val expRange = caps.exposureRangeNs
        val isoRange = caps.isoRange
        val maxE = minOf(t - 300_000, expRange.last) // leave readout headroom
        val flicker = mains.flickerPeriodNs
        // Rule 2: largest flicker multiple that fits; Rule 1: fall back to ~0.95 T if the gap is too big.
        val multiples = (1..8).map { it * flicker }.filter { it <= maxE }
        var e = multiples.lastOrNull() ?: maxE
        if (pMin < (t - e) + overlapMinNs || multiples.isEmpty()) {
            if (multiples.isEmpty() || pMin < (t - e) + overlapMinNs) {
                e = maxE
                if (e % flicker != 0L) warnings += PlanWarning.FLICKER_POSSIBLE
            }
        }
        e = e.coerceIn(expRange.first, expRange.last)
        // Rule 3: ISO for target background luma.
        var iso = if (brightness != null && brightness.meanLuma > 1) {
            (brightness.aeIso * (brightness.aeExposureNs.toDouble() / e) * (targetLuma / brightness.meanLuma)).toInt()
        } else isoRange.first * 2
        if (iso < isoRange.first) {
            // Too bright even at minimum ISO: shorten exposure.
            val factor = iso.toDouble() / isoRange.first
            e = (e * factor).toLong().coerceAtLeast(expRange.first)
            iso = isoRange.first
            warnings += PlanWarning.TOO_BRIGHT
        }
        if (iso > isoRange.last) { iso = isoRange.last; warnings += PlanWarning.TOO_DARK }
        val gap = (t - e).coerceAtLeast(0)
        if (pMin < gap + overlapMinNs) warnings += PlanWarning.BLIND_GAP
        return ExposurePlan(stream.fps, stream.width, stream.height, e, iso, ExposureMode.MANUAL, gap, gap + overlapMinNs, warnings.distinct())
    }

    /** Profiler: short fixed exposure (0.8 T) so the dot does not saturate (§6). */
    fun profilerPlan(caps: PlannerCaps, stream: StreamChoice, brightness: SceneBrightness?): ExposurePlan {
        val t = 1_000_000_000L / stream.fps
        if (!caps.manualSensor || caps.exposureRangeNs == null || caps.isoRange == null) {
            return plan(caps, stream, null, MainsFrequency.HZ_50, brightness)
        }
        val e = (t * 8 / 10).coerceIn(caps.exposureRangeNs.first, caps.exposureRangeNs.last)
        val iso = if (brightness != null && brightness.meanLuma > 1)
            (brightness.aeIso * (brightness.aeExposureNs.toDouble() / e) * (40.0 / brightness.meanLuma)).toInt() else caps.isoRange.first
        val isoC = iso.coerceIn(caps.isoRange.first, caps.isoRange.last)
        return ExposurePlan(stream.fps, stream.width, stream.height, e, isoC, ExposureMode.MANUAL, t - e, t - e + overlapMinNs)
    }

    fun verdict(plan: ExposurePlan, profile: LaserProfile?, supportedColors: Set<LaserColor> = setOf(LaserColor.RED)): CompatibilityVerdict = when {
        profile == null -> CompatibilityVerdict.Unknown
        profile.color !in supportedColors -> CompatibilityVerdict.UnsupportedColor
        profile.pulseType == PulseType.CONTINUOUS -> CompatibilityVerdict.Ok
        profile.pulseMinNs >= plan.minDetectablePulseNs -> CompatibilityVerdict.Ok
        else -> CompatibilityVerdict.Risk(profile.pulseMinNs, plan.minDetectablePulseNs)
    }
}
