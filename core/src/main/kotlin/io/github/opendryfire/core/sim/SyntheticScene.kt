// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.sim

import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.detect.ArrayFrame
import io.github.opendryfire.core.detect.FrameMeta
import io.github.opendryfire.core.detect.LaserColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class GroundTruthShot(val px: Vec2, val startNs: Long, val durationNs: Long)

/**
 * Synthetic camera scene for tests and the CLI (IMPLEMENTATION_PLAN §14): paper background with texture
 * and noise, mains flicker, rolling-shutter exposure of laser pulses, static lamps, blinkers and global
 * light changes.
 */
class SyntheticScene(val width: Int, val height: Int, seed: Long = 1) {
    private class Light(val pos: Vec2, val startNs: Long, val durationNs: Long, val radius: Double, val intensity: Double, val color: Double)

    private val lights = ArrayList<Light>()
    private val changes = ArrayList<Pair<Long, Double>>()
    private val rnd = java.util.Random(seed)
    private val texture = ByteArray(width * height) { (rnd.nextInt(11) - 5).toByte() }
    val groundTruth = ArrayList<GroundTruthShot>()

    var backgroundLuma = 60.0
    private val darkDiscs = ArrayList<Pair<Vec2, Double>>()

    /** A black printed area (e.g. the black of a bullseye): background and laser reflect only [DARK_REFLECTANCE]. */
    fun addBlackDisc(center: Vec2, radiusPx: Double) { darkDiscs += center to radiusPx }

    private fun reflectance(c: Int, r: Int): Double =
        if (darkDiscs.any { (p, rad) -> (c - p.x) * (c - p.x) + (r - p.y) * (r - p.y) <= rad * rad }) DARK_REFLECTANCE else 1.0
    var noiseSigma = 2.0
    var flickerAmplitude = 0.0
    var flickerHz = 100.0

    fun addPulse(at: Vec2, startNs: Long, durationNs: Long, radiusPx: Double = 3.0, color: LaserColor = LaserColor.RED, intensity: Double = 1200.0) {
        // Chroma/luma ratio as measured on a real YMtech dot (red halo ≈ 0.4× the luma rise).
        lights += Light(at, startNs, durationNs, radiusPx, intensity, if (color == LaserColor.RED) 0.35 * intensity else -0.35 * intensity)
        groundTruth += GroundTruthShot(at, startNs, durationNs)
    }

    /** A light that is not a shot (lamp, reflection, stuck laser). */
    fun addStaticLight(at: Vec2, startNs: Long, durationNs: Long, radiusPx: Double = 4.0, red: Boolean = true) {
        lights += Light(at, startNs, durationNs, radiusPx, 300.0, if (red) 120.0 else 0.0)
    }

    fun addBlinker(at: Vec2, startNs: Long, periodNs: Long, onNs: Long, count: Int) {
        for (k in 0 until count) lights += Light(at, startNs + k * periodNs, onNs, 2.5, 250.0, 100.0)
    }

    fun addGlobalChange(atNs: Long, factor: Double) { changes += atNs to factor }

    private class Hand(val from: Vec2, val to: Vec2, val startNs: Long, val durationNs: Long, val radius: Double, val luma: Double, val red: Double)
    private val hands = ArrayList<Hand>()

    /**
     * A hand (or sleeve) of [luma] and reddish skin colour moving from [from] to [to]: darker than white paper but
     * brighter and redder than black print, so over the bull it looks like a laser dot locally (vid4 2026-11-10).
     */
    fun addHand(from: Vec2, to: Vec2, startNs: Long, durationNs: Long, radiusPx: Double = 60.0, luma: Double = 40.0, red: Double = 14.0) {
        hands += Hand(from, to, startNs, durationNs, radiusPx, luma, red)
    }

    fun frames(fps: Int, exposureNs: Long, skewNs: Long, durationNs: Long, startNs: Long = 0): Sequence<ArrayFrame> = sequence {
        val t = 1_000_000_000L / fps
        var k = 0L
        while (k * t < durationNs) {
            yield(render(k, startNs + k * t, t, exposureNs, skewNs))
            k++
        }
    }

    private fun render(index: Long, ts: Long, frameNs: Long, e: Long, skew: Long): ArrayFrame {
        val y = ByteArray(width * height)
        val hw = (width + 1) / 2; val hh = (height + 1) / 2
        val vAcc = DoubleArray(hw * hh)
        val factor = changes.filter { it.first <= ts }.fold(1.0) { a, c -> a * c.second }
        for (r in 0 until height) {
            val rs = ts + r * skew / height
            val re = rs + e
            val flick = if (flickerAmplitude > 0) 1 + flickerAmplitude * meanCos(rs, re) else 1.0
            val active = lights.mapNotNull { l ->
                val ov = min(re, l.startNs + l.durationNs) - max(rs, l.startNs)
                if (ov > 0 && kotlin.math.abs(r - l.pos.y) <= 4 * l.radius) l to ov.toDouble() / e else null
            }
            val handNow = hands.mapNotNull { hd ->
                if (rs < hd.startNs || rs > hd.startNs + hd.durationNs) null
                else { val f = (rs - hd.startNs).toDouble() / hd.durationNs; hd to Vec2(hd.from.x + (hd.to.x - hd.from.x) * f, hd.from.y + (hd.to.y - hd.from.y) * f) }
            }
            for (c in 0 until width) {
                val hand = handNow.firstOrNull { (hd, p) -> (c - p.x) * (c - p.x) + (r - p.y) * (r - p.y) <= hd.radius * hd.radius }?.first
                if (hand != null) {
                    y[r * width + c] = (hand.luma * factor + texture[r * width + c] + rnd.nextGaussian() * noiseSigma).toInt().coerceIn(0, 255).toByte()
                    vAcc[(r / 2) * hw + c / 2] += hand.red / 4
                    continue
                }
                val refl = if (darkDiscs.isEmpty()) 1.0 else reflectance(c, r)
                var v = (backgroundLuma * factor * flick + texture[r * width + c]) * refl + rnd.nextGaussian() * noiseSigma * kotlin.math.sqrt(refl)
                for ((l, frac0) in active) {
                    val frac = frac0 * refl
                    val dx = c - l.pos.x; val dy = r - l.pos.y
                    val g = exp(-(dx * dx + dy * dy) / (2 * l.radius * l.radius))
                    if (g < 0.01) continue
                    v += l.intensity * frac * g
                    vAcc[(r / 2) * hw + c / 2] += l.color * frac * g / 4
                }
                y[r * width + c] = v.toInt().coerceIn(0, 255).toByte()
            }
        }
        val vb = ByteArray(hw * hh) { (128 + vAcc[it] + rnd.nextGaussian()).toInt().coerceIn(0, 255).toByte() }
        return ArrayFrame(width, height, y, vb, FrameMeta(index, ts, e, frameNs, skew, 100, height))
    }

    /** Mean of cos(2π f t) over [a, b] (flicker integrated by the exposure). */
    private fun meanCos(a: Long, b: Long): Double {
        val w = 2 * PI * flickerHz / 1e9
        val len = (b - a).toDouble()
        if (len <= 0) return cos(w * a)
        return (kotlin.math.sin(w * b) - kotlin.math.sin(w * a)) / (w * len)
    }

    @Suppress("unused") private fun unused() = sqrt(0.0)

    companion object { const val DARK_REFLECTANCE = 0.07 }
}
