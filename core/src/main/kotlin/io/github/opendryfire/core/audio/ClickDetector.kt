// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A short, sharp, high-frequency transient: the striker / trigger click of a dry-fire gun (D18).
 *
 * @param timeNs onset (first 1 ms block over threshold), in the timebase of the samples passed in.
 * @param snr peak high-band envelope / noise floor.
 * @param highFraction share of the click's energy above the high-pass corner (clicks ≈ 0.7–0.9, voice/thumps < 0.3).
 * @param decayMs time from peak until the envelope falls below 10 % of it.
 * @param before loudest sound in the 0.3 s before the click, relative to its peak. A trigger breaks out of silence
 *   (≤ 0.02 in all recordings); pulling the slide is a series of loud clacks (mostly 0.1–1.6).
 */
data class ClickEvent(val timeNs: Long, val peak: Double, val snr: Double, val highFraction: Double, val decayMs: Double, val before: Double = 0.0)

data class ClickDetectorConfig(
    /** High-pass corner; real clicks centre at ~8 kHz, speech and room rumble sit far below. */
    val highPassHz: Double = 2500.0,
    /** Onset when the 1 ms high-band RMS exceeds this many times the noise floor. */
    val snrThreshold: Double = 6.0,
    /** Absolute floor for the 1 ms RMS (full scale = 1.0) so digital silence does not trigger on dither. */
    val minRms: Double = 2e-4,
    val minHighFraction: Double = 0.35,
    /** Mechanical clicks ring out quickly; longer events are speech, music or knocks. */
    val maxDecayMs: Double = 80.0,
    val refractoryMs: Double = 80.0,
    /** Onset block must be this many times louder than the block before it. */
    val onsetRise: Double = 3.0,
)

/**
 * Streaming click detector over mono PCM (pure JVM, IMPLEMENTATION_PLAN §9.4). Evidence: in both reference
 * videos every laser shot had a click with SNR ≥ 13 and ≥ 70 % of its energy above 4 kHz; the shooter's shadow is
 * silent, voices are low-frequency. Clicks without a shot (cocking, handling) exist, so a click alone is never a shot.
 *
 * Not thread-safe; feed it from one audio thread.
 */
class ClickDetector(val sampleRate: Int, val config: ClickDetectorConfig = ClickDetectorConfig()) {
    private val block = (sampleRate / 1000).coerceAtLeast(8)
    private val nsPerSample = 1e9 / sampleRate

    // RBJ biquad high-pass, Q = 0.707.
    private val b0: Double; private val b1: Double; private val b2: Double; private val a1: Double; private val a2: Double
    init {
        val w0 = 2 * PI * config.highPassHz / sampleRate
        val alpha = sin(w0) / (2 * 0.7071)
        val cw = cos(w0)
        val a0 = 1 + alpha
        b0 = (1 + cw) / 2 / a0; b1 = -(1 + cw) / a0; b2 = (1 + cw) / 2 / a0
        a1 = -2 * cw / a0; a2 = (1 - alpha) / a0
    }
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    private var accHi = 0.0; private var accAll = 0.0; private var accN = 0
    private var blockStartNs = Long.MIN_VALUE
    private var logFloor = Double.NaN
    private var blocksSeen = 0
    private var prevRms = 0.0

    // Active event.
    private var active = false
    private var evStartNs = 0L
    private var evPeak = 0.0; private var evPeakBlock = 0
    private var evHi = 0.0; private var evAll = 0.0
    private var evBlocks = 0
    private var evDecayBlocks = -1
    private var refractoryUntilNs = Long.MIN_VALUE
    /** 1 ms levels of the last 0.3 s, for [ClickEvent.before]. */
    private val history = DoubleArray(300)
    private var evBefore = 0.0

    /** Current noise floor (1 ms RMS of the high band), for diagnostics and the SCR-07 sound check. */
    val noiseFloor: Double get() = if (logFloor.isNaN()) 0.0 else exp(logFloor)

    /**
     * @param samples mono PCM, full scale ±1.0.
     * @param firstSampleNs timestamp of samples[offset].
     */
    fun process(samples: FloatArray, offset: Int, length: Int, firstSampleNs: Long, out: MutableList<ClickEvent>) {
        for (k in 0 until length) {
            if (accN == 0) blockStartNs = firstSampleNs + (k * nsPerSample).toLong()
            val x = samples[offset + k].toDouble()
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            accHi += y * y; accAll += x * x; accN++
            if (accN == block) {
                onBlock(sqrt(accHi / block), accHi, accAll, blockStartNs, out)
                accHi = 0.0; accAll = 0.0; accN = 0
            }
        }
    }

    fun process(samples: ShortArray, offset: Int, length: Int, firstSampleNs: Long, out: MutableList<ClickEvent>) {
        val f = FloatArray(length) { samples[offset + it] / 32768f }
        process(f, 0, length, firstSampleNs, out)
    }

    private fun onBlock(rms: Double, eHi: Double, eAll: Double, tNs: Long, out: MutableList<ClickEvent>) {
        blocksSeen++
        val lr = ln(rms + 1e-9)
        if (logFloor.isNaN()) logFloor = lr
        val floor = exp(logFloor)
        val snr = rms / floor
        val prev = prevRms
        prevRms = rms
        history[blocksSeen % history.size] = rms
        if (active) {
            evBlocks++
            evHi += eHi; evAll += eAll
            if (rms > evPeak) { evPeak = rms; evPeakBlock = evBlocks; evDecayBlocks = -1 }
            if (evDecayBlocks < 0 && rms < 0.1 * evPeak) evDecayBlocks = evBlocks - evPeakBlock
            val tooLong = evBlocks - evPeakBlock > config.maxDecayMs
            if (evDecayBlocks >= 0 || tooLong) finish(tooLong, floor, out)
            return
        }
        // Noise floor: a low percentile tracker in the log domain (falls fast, rises slowly), not updated on events.
        // The first 200 ms adapt quickly so the detector is usable right after start.
        val up = if (blocksSeen < 200) 0.05 else 0.002
        logFloor += (lr - logFloor) * (if (lr < logFloor) 0.05 else up)
        if (blocksSeen < 50) return
        if (tNs < refractoryUntilNs) return
        // A click rises out of the floor within ~1 ms; a sustained sound (beep, music) re-crossing the threshold does not.
        if (snr >= config.snrThreshold && rms >= config.minRms && rms >= config.onsetRise * prev) {
            active = true
            evStartNs = tNs; evPeak = rms; evPeakBlock = 0; evBlocks = 0
            evHi = eHi; evAll = eAll; evDecayBlocks = -1
            // The block before the onset may already hold the start of the click.
            evBefore = 0.0
            for (k in 3 until history.size) evBefore = maxOf(evBefore, history[(blocksSeen - k).mod(history.size)])
        }
    }

    private fun finish(tooLong: Boolean, floor: Double, out: MutableList<ClickEvent>) {
        active = false
        refractoryUntilNs = evStartNs + (config.refractoryMs * 1e6).toLong()
        val hiFrac = if (evAll > 0) evHi / evAll else 0.0
        val decayMs = if (tooLong) config.maxDecayMs + 1 else evDecayBlocks.toDouble() * 1000.0 * block / sampleRate
        if (tooLong || hiFrac < config.minHighFraction) return
        out += ClickEvent(evStartNs, evPeak, evPeak / floor, hiFrac, decayMs, evBefore / evPeak)
    }
}
