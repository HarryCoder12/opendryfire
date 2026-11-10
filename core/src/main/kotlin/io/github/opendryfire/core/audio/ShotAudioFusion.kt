// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.audio

import kotlin.math.abs
import kotlin.math.max

/**
 * What the microphone says about shots (D18). Audio never creates a shot. It removes one only when the user turned
 * on "Count only shots with a click" (D18b): then the session holds each shot until its verdict.
 */
sealed interface AudioVerdict {
    /** A visible shot also had its click. [refinedOnsetNs] = click time − learned offset (≈ 1 ms precise), once learned. */
    data class Heard(val shotId: Long, val click: ClickEvent, val refinedOnsetNs: Long?) : AudioVerdict
    /**
     * A visible shot without a click. Emitted for every such shot. [expected] = clicks are normally heard in this
     * setup (≥ 70 % of the last shots), so the missing click means something: lower confidence a little.
     */
    data class NotHeard(val shotId: Long, val expected: Boolean) : AudioVerdict
    /** A click like the learned shot clicks but no dot: a possible miss off the target / out of view (S6). */
    data class HeardNotSeen(val click: ClickEvent, val estimatedOnsetNs: Long) : AudioVerdict
}

data class FusionConfig(
    /** Search window before learning: audio relative to the camera onset. Recorded files showed +150…+205 ms. */
    val initialMinOffsetNs: Long = -300_000_000L,
    val initialMaxOffsetNs: Long = 450_000_000L,
    /** After [learnAfter] matches the window shrinks to median ± max(this, 3·MAD + camera uncertainty). 40 ms missed a vid3 shot (offsets 96–139 ms). */
    val learnedHalfWindowNs: Long = 60_000_000L,
    val learnAfter: Int = 3,
    /**
     * HeardNotSeen only if the click's peak is at least this fraction of the median matched click's peak.
     * Peak, not SNR: phone noise suppression gates silence to ~0, which makes SNR values meaningless (vid1/vid2).
     */
    val missPeakFraction: Double = 0.5,
    /** Ignore clicks during our own beeps / speech and this long after (the phone speaker is louder than the gun). */
    val selfSoundGuardNs: Long = 80_000_000L,
    /**
     * A click is reported only after its decay has been measured (≤ 80 ms) plus audio buffering, so a shot's
     * verdict waits this long after its window closes. Without it a late-reported click became
     * NotHeard + HeardNotSeen for the same shot (vid3, shot at 20.15 s).
     */
    val clickReportDelayNs: Long = 200_000_000L,
)

/**
 * Matches camera shots with microphone clicks (D18, IMPLEMENTATION_PLAN §9.4). Both streams arrive with delays,
 * so decisions are emitted from [advance] once a shot's or a click's window has fully passed. The shot is shown
 * immediately by the session; the verdict is a later annotation.
 *
 * Timebase: shot onsets and click times must be in the same clock (BOOTTIME in the app); a constant
 * latency between the two is learned, so it does not need to be known.
 */
class ShotAudioFusion(private val config: FusionConfig = FusionConfig()) {
    private class PendingShot(val id: Long, val onsetNs: Long, val uncertaintyNs: Long)
    private class PendingClick(val click: ClickEvent, var used: Boolean = false)

    private val shots = ArrayList<PendingShot>()
    private val clicks = ArrayList<PendingClick>()
    private val offsets = ArrayDeque<Long>()
    private val matchedPeak = ArrayDeque<Double>()
    private val recentHeard = ArrayDeque<Boolean>()
    private val selfSounds = ArrayDeque<LongRange>()

    /** Learned audio − camera latency, null until enough matches. */
    var learnedOffsetNs: Long? = null
        private set

    /** Share of the last 10 visible shots that were heard; null before any. Shown in SCR-07 / diagnostics. */
    val heardRate: Double? get() = if (recentHeard.isEmpty()) null else recentHeard.count { it }.toDouble() / recentHeard.size

    fun onShot(id: Long, onsetNs: Long, uncertaintyNs: Long) {
        val at = shots.indexOfFirst { it.onsetNs > onsetNs }.let { if (it < 0) shots.size else it }
        shots.add(at, PendingShot(id, onsetNs, uncertaintyNs))
    }

    fun onClick(c: ClickEvent) {
        if (selfSounds.any { c.timeNs in it }) return
        clicks += PendingClick(c)
    }

    /** The app's own beep/speech plays from [startNs] for [durationNs] (same timebase as clicks). */
    fun onSelfSound(startNs: Long, durationNs: Long = 0L) {
        selfSounds.addLast(startNs..(startNs + durationNs + config.selfSoundGuardNs))
        while (selfSounds.size > 16) selfSounds.removeFirst()
    }

    /** A shot that the user or the detector withdrew (static light, blinker, deletion). */
    fun cancelShot(id: Long) { shots.removeAll { it.id == id } }

    private fun window(s: PendingShot): LongRange {
        val off = learnedOffsetNs ?: return (s.onsetNs + config.initialMinOffsetNs)..(s.onsetNs + config.initialMaxOffsetNs)
        val mad = if (offsets.size >= 3) offsets.map { abs(it - off) }.sorted()[offsets.size / 2] else 0L
        val half = max(config.learnedHalfWindowNs, 3 * mad + s.uncertaintyNs)
        return (s.onsetNs + off - half)..(s.onsetNs + off + half)
    }

    /**
     * Emit verdicts for everything whose window ended before [nowNs] (camera and audio clocks).
     * Call it once per frame or audio block.
     */
    fun advance(nowNs: Long): List<AudioVerdict> {
        val out = ArrayList<AudioVerdict>()
        val itS = shots.iterator()
        // Shots are judged in onset order, so the drill sees them in order (D18b holds them until now).
        while (itS.hasNext()) {
            val s = itS.next()
            val w = window(s)
            if (w.last + config.clickReportDelayNs > nowNs) break
            itS.remove()
            val inWindow = clicks.filter { !it.used && it.click.timeNs in w }
            // Before learning the latency is unknown: take the strongest click; afterwards the one closest in time.
            val best = learnedOffsetNs?.let { lo -> inWindow.minByOrNull { abs(it.click.timeNs - s.onsetNs - lo) } }
                ?: inWindow.maxByOrNull { it.click.snr }
            if (best != null) {
                best.used = true
                val off = best.click.timeNs - s.onsetNs
                offsets.addLast(off); if (offsets.size > 15) offsets.removeFirst()
                matchedPeak.addLast(best.click.peak); if (matchedPeak.size > 15) matchedPeak.removeFirst()
                if (offsets.size >= config.learnAfter) learnedOffsetNs = offsets.sorted()[offsets.size / 2]
                remember(true)
                out += AudioVerdict.Heard(s.id, best.click, learnedOffsetNs?.let { best.click.timeNs - it })
            } else {
                // Only a meaningful signal once clicks are known to be audible in this setup.
                out += AudioVerdict.NotHeard(s.id, expected = (heardRate ?: 0.0) >= 0.7 && recentHeard.size >= 3)
                remember(false)
            }
        }
        // Unmatched clicks: once no pending/future shot window can still claim them.
        val off = learnedOffsetNs
        val itC = clicks.iterator()
        while (itC.hasNext()) {
            val c = itC.next()
            if (c.used) { itC.remove(); continue }
            val claimable = shots.any { c.click.timeNs in window(it) }
            // A shot onset can only be reported after the camera sees it; allow the widest window as latency.
            val latestShotOnset = c.click.timeNs - (off?.minus(config.learnedHalfWindowNs) ?: config.initialMinOffsetNs)
            if (claimable || nowNs < latestShotOnset + 250_000_000L) continue
            itC.remove()
            if (off == null) continue
            val medPeak = matchedPeak.sorted()[matchedPeak.size / 2]
            if (c.click.peak >= config.missPeakFraction * medPeak) out += AudioVerdict.HeardNotSeen(c.click, c.click.timeNs - off)
        }
        return out
    }

    private fun remember(heard: Boolean) {
        recentHeard.addLast(heard); if (recentHeard.size > 10) recentHeard.removeFirst()
    }

    fun reset() {
        shots.clear(); clicks.clear(); offsets.clear(); matchedPeak.clear(); recentHeard.clear(); selfSounds.clear()
        learnedOffsetNs = null
    }
}
