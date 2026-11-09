// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.common

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 2D point/vector. Units are given by the variable name (px, sheet mm, real mm). */
@Serializable
data class Vec2(val x: Double, val y: Double) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(k: Double) = Vec2(x * k, y * k)
    operator fun div(k: Double) = Vec2(x / k, y / k)
    fun length(): Double = hypot(x, y)
    fun distanceTo(o: Vec2): Double = hypot(x - o.x, y - o.y)

    companion object {
        val ZERO = Vec2(0.0, 0.0)
    }
}

/** Integer rectangle, right/bottom exclusive. */
@Serializable
data class IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init {
        require(right >= left && bottom >= top) { "Invalid rect $this" }
    }

    val width: Int get() = right - left
    val height: Int get() = bottom - top
    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom

    /** Grows the rectangle by [fraction] of its size on every side, clipped to [bounds]. */
    fun expand(fraction: Double, bounds: IntRect): IntRect {
        val dx = (width * fraction).roundToInt()
        val dy = (height * fraction).roundToInt()
        return IntRect(
            maxOf(bounds.left, left - dx), maxOf(bounds.top, top - dy),
            minOf(bounds.right, right + dx), minOf(bounds.bottom, bottom + dy),
        )
    }

    companion object {
        fun bounding(points: List<Vec2>, bounds: IntRect): IntRect {
            require(points.isNotEmpty())
            val l = points.minOf { it.x }.toInt()
            val t = points.minOf { it.y }.toInt()
            val r = points.maxOf { it.x }.toInt() + 1
            val b = points.maxOf { it.y }.toInt() + 1
            return IntRect(
                l.coerceIn(bounds.left, bounds.right), t.coerceIn(bounds.top, bounds.bottom),
                r.coerceIn(bounds.left, bounds.right), b.coerceIn(bounds.top, bounds.bottom),
            )
        }
    }
}

/** Monotonic time in nanoseconds on CLOCK_BOOTTIME (IMPLEMENTATION_PLAN §3.3). */
fun interface TimeSource {
    fun nowNs(): Long
}

fun interface RandomSource {
    fun nextLong(fromInclusive: Long, untilExclusive: Long): Long
}

class SeededRandom(seed: Long) : RandomSource {
    private val r = kotlin.random.Random(seed)
    override fun nextLong(fromInclusive: Long, untilExclusive: Long): Long =
        if (untilExclusive <= fromInclusive) fromInclusive else r.nextLong(fromInclusive, untilExclusive)
}

enum class LengthUnit { MM, CM, INCH }
enum class AngleUnit { MOA, MIL }

enum class MainsFrequency(val hz: Int) {
    HZ_50(50), HZ_60(60);

    /** Light flickers at twice the mains frequency. */
    val flickerPeriodNs: Long get() = 1_000_000_000L / (2L * hz)

    companion object {
        private val sixtyHzRegions = setOf(
            "US", "CA", "MX", "BR", "CO", "VE", "PE", "EC", "TW", "KR", "PH", "SA", "CR", "PA", "GT", "HN",
            "SV", "NI", "DO", "PR", "CU", "BS", "BZ", "JM", "HT", "SR", "GU", "AS", "LR", "BO",
        )

        fun forRegion(countryCode: String?): MainsFrequency =
            if (countryCode != null && countryCode.uppercase() in sixtyHzRegions) HZ_60 else HZ_50
    }
}

object UnitFormat {
    fun length(mm: Double, unit: LengthUnit, decimals: Int = 1): String = when (unit) {
        LengthUnit.MM -> "%.${decimals}f mm".format(mm)
        LengthUnit.CM -> "%.${decimals}f cm".format(mm / 10.0)
        LengthUnit.INCH -> "%.${decimals + 1}f in".format(mm / 25.4)
    }

    fun angle(rad: Double, unit: AngleUnit): String = when (unit) {
        AngleUnit.MOA -> "%.1f MOA".format(rad * 60.0 * 180.0 / Math.PI)
        AngleUnit.MIL -> "%.2f mil".format(rad * 1000.0)
    }

    fun seconds(ns: Long, decimals: Int = 2): String = "%.${decimals}f s".format(ns / 1e9)

    /** "2.1 cm low, 0.8 cm left" style offset description (real mm, y up). */
    fun offset(offset: Vec2, unit: LengthUnit): String {
        val v = when {
            abs(offset.y) < 0.5 -> null
            offset.y < 0 -> "${length(abs(offset.y), unit)} low"
            else -> "${length(offset.y, unit)} high"
        }
        val h = when {
            abs(offset.x) < 0.5 -> null
            offset.x < 0 -> "${length(abs(offset.x), unit)} left"
            else -> "${length(offset.x, unit)} right"
        }
        return listOfNotNull(v, h).joinToString(", ").ifEmpty { "centered" }
    }
}
