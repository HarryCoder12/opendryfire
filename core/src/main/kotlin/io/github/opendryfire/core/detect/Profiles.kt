// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.detect

import kotlinx.serialization.Serializable

enum class LaserColor { RED, GREEN }
enum class PulseType { PULSE, MULTI_PULSE, CONTINUOUS }

/** Measured laser properties (D14), stored with the laser device. */
@Serializable
data class LaserProfile(
    val color: LaserColor,
    val pulseType: PulseType,
    val pulseMeanNs: Long,
    val pulseMinNs: Long,
    val pulseMaxNs: Long,
    val pulseSdNs: Long,
    val multiPulseGapNs: Long? = null,
    val peakLumaDelta: Int,
    val peakColor: Int,
    val spotAreaPx: Double,
    val measuredAtFps: Double,
    val resolutionNs: Long,
    val shots: Int,
) {
    val coarse: Boolean get() = measuredAtFps < 100
}

/** Thresholds from the test shots (D7). */
@Serializable
data class Calibration(val tAbs: Int, val tColor: Int)

data class DetectorConfig(
    val color: LaserColor = LaserColor.RED,
    /** Minimum luma rise over a white (planned luma ~60) background. Scaled down on dark backgrounds. */
    val tAbs: Int = 25,
    /** Floor of the luma-rise threshold on black target areas (dot reflects only ~5–10 %). */
    val tAbsDark: Int = 10,
    /** Background luma the planner aims for on white paper; tAbs applies there. */
    val referenceLuma: Int = 60,
    /** Colour rise must be ≥ this fraction of the luma rise (real YMtech dots ≥ 0.22, shadows/motion ≈ 0). */
    val minColorRatio: Double = 0.15,
    /** Absolute floor of the colour rise. */
    val minColor: Int = 4,
    /** Luma rise must also exceed noiseK × per-pixel noise. */
    val noiseK: Double = 6.0,
    /** Colour rise over the background V plane (Cr for red, −Cr for green) that always suffices. */
    val tColor: Int = 15,
    val minAreaPx: Int = 2,
    val maxAreaPx: Int = 2000,
    val minFill: Double = 0.25,
    val backgroundTauNs: Long = 1_000_000_000L,
    /** Frames without the blob before a pulse is considered finished. */
    val mergeGapFrames: Int = 1,
    /** A blob near a just-finished shot within this time is ignored. */
    val cooldownNs: Long = 150_000_000L,
    /** A track longer than this is a static light, not a shot. */
    val staticLightNs: Long = 1_000_000_000L,
    val globalChangeFraction: Double = 0.02,
    val globalLumaChange: Double = 0.15,
    val lightingSuppressNs: Long = 500_000_000L,
    val minSeparationPx: Double = 15.0,
    /**
     * Local motion guard (D16d): a laser dot lights up on a still background. When the mean luma change in the ring
     * around a spot at its brightest exceeds this fraction of the spot's own rise (a hand, a sleeve or the shooter's
     * body passing), it is not a shot. Real shots in all corpus clips ≤ 0.08; hand, shirt and handling ≥ 0.22.
     */
    val ringChangeFraction: Double = 0.15,
    /** Colour motion guard (D16e): the same for the colour rise around the spot (a hand over black print). */
    val ringColorFraction: Double = 0.35,
    /** Busy guard (D16e): this many spots rejected as motion from [busyWindowNs] before a spot until its end: it is motion too (a shaken phone, a waving hand). */
    val busySpots: Int = 4,
    val busyWindowNs: Long = 300_000_000L,
    /** One laser makes one spot: more new spots than this in one frame are noise or motion, and none counts. */
    val maxNewSpotsPerFrame: Int = 2,
    /** No shots while the picture is darker than this fraction of its usual brightness (lens or target covered; a covered lens gives ≈5 %, a deep sun shadow ≈20–40 % only while it is new). */
    val coveredFraction: Double = 0.25,
    val warmupFrames: Int = 8,
    /** Accept any colour (profiler). */
    val anyColor: Boolean = false,
    /** Mask regularly repeating lights (D16c). Off in the profiler, where the user fires at one spot on purpose. */
    val blinkerDetection: Boolean = true,
    /** Max position spread of a blinker; a hand-held laser never repeats this precisely. */
    val blinkerMaxSpreadPx: Double = 1.5,
) {
    fun sensitive(): DetectorConfig = copy(tAbs = maxOf(8, tAbs / 2), noiseK = noiseK / 2, tColor = maxOf(3, tColor / 2))

    companion object {
        val DEFAULT = DetectorConfig()

        fun from(profile: LaserProfile?, plan: ExposurePlan?, calibration: Calibration?): DetectorConfig {
            var c = DEFAULT
            if (profile != null) {
                val frameNs = plan?.let { 1_000_000_000L / it.fps } ?: 16_666_667L
                c = c.copy(
                    color = profile.color,
                    cooldownNs = profile.pulseMaxNs + 2 * frameNs,
                    staticLightNs = maxOf(3 * profile.pulseMaxNs, 1_000_000_000L),
                    mergeGapFrames = if (profile.pulseType == PulseType.MULTI_PULSE && profile.multiPulseGapNs != null)
                        maxOf(1, (profile.multiPulseGapNs / frameNs).toInt() + 1) else 1,
                )
            }
            if (calibration != null) c = c.copy(tAbs = calibration.tAbs, tColor = calibration.tColor)
            return c
        }
    }
}
