// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.sim

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Synthetic microphone signal for tests and the CLI bench: room noise, speech-like low-frequency bursts,
 * beeps and gun clicks (a decaying high-frequency noise burst, like the measured YMtech/trigger clicks:
 * centroid ≈ 8 kHz, decay 10–40 ms).
 */
class SyntheticAudio(val sampleRate: Int, durationMs: Long, seed: Long = 1, noiseRms: Double = 0.002) {
    val samples = FloatArray((sampleRate * durationMs / 1000).toInt())
    private val rnd = java.util.Random(seed)

    init { for (i in samples.indices) samples[i] = (rnd.nextGaussian() * noiseRms).toFloat() }

    /** A click with peak amplitude [amp]; distance just lowers [amp] (≈ 1/r). */
    fun addClick(atMs: Double, amp: Double, decayMs: Double = 15.0) {
        val i0 = (atMs * sampleRate / 1000).toInt()
        val n = (decayMs * 4 * sampleRate / 1000).toInt()
        var prev = 0.0
        for (k in 0 until n) {
            val i = i0 + k; if (i >= samples.size) break
            val w = rnd.nextGaussian()
            val hp = w - prev; prev = w // first difference: tilts the noise towards high frequencies
            samples[i] += (amp * hp * exp(-k * 1000.0 / sampleRate / (decayMs / 2.3))).toFloat()
        }
    }

    /** Low-frequency "speech" burst (vowel-like harmonics around 150–900 Hz). */
    fun addSpeech(atMs: Double, durMs: Double, amp: Double) {
        val i0 = (atMs * sampleRate / 1000).toInt(); val n = (durMs * sampleRate / 1000).toInt()
        for (k in 0 until n) {
            val i = i0 + k; if (i >= samples.size) break
            val t = k.toDouble() / sampleRate
            val env = sin(PI * k / n)
            samples[i] += (amp * env * (sin(2 * PI * 150 * t) + 0.6 * sin(2 * PI * 450 * t) + 0.3 * sin(2 * PI * 900 * t))).toFloat()
        }
    }

    /** A timer beep with [rampMs] fades, as the app generates them (a hard-cut tone edge is itself a click). */
    fun addBeep(atMs: Double, durMs: Double, freqHz: Double, amp: Double, rampMs: Double = 5.0) {
        val i0 = (atMs * sampleRate / 1000).toInt(); val n = (durMs * sampleRate / 1000).toInt()
        val r = (rampMs * sampleRate / 1000).toInt().coerceAtLeast(1)
        for (k in 0 until n) {
            val i = i0 + k; if (i >= samples.size) break
            val g = minOf(1.0, k.toDouble() / r, (n - k).toDouble() / r)
            samples[i] += (amp * g * sin(2 * PI * freqHz * k / sampleRate)).toFloat()
        }
    }

    /** A dull knock (footstep, table): energy mostly below 1 kHz. */
    fun addThump(atMs: Double, amp: Double) {
        val i0 = (atMs * sampleRate / 1000).toInt(); val n = sampleRate / 20
        for (k in 0 until n) {
            val i = i0 + k; if (i >= samples.size) break
            samples[i] += (amp * sin(2 * PI * 80 * k / sampleRate) * exp(-k * 1000.0 / sampleRate / 15)).toFloat()
        }
    }
}
