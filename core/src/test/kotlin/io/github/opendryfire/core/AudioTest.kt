// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.audio.AudioVerdict
import io.github.opendryfire.core.audio.ClickDetector
import io.github.opendryfire.core.audio.ClickEvent
import io.github.opendryfire.core.audio.ShotAudioFusion
import io.github.opendryfire.core.sim.SyntheticAudio
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AudioTest {
    private val sr = 48_000
    private val ms = 1_000_000L

    private fun detect(a: SyntheticAudio): List<ClickEvent> {
        val d = ClickDetector(sr)
        val out = ArrayList<ClickEvent>()
        var i = 0
        while (i < a.samples.size) { // 10 ms blocks like AudioRecord reads
            val n = minOf(480, a.samples.size - i)
            d.process(a.samples, i, n, i * 1_000_000_000L / sr, out)
            i += n
        }
        return out
    }

    @Test fun findsClicksAndIgnoresSpeechThumpsAndBeeps() {
        val a = SyntheticAudio(sr, 10_000)
        val clicks = listOf(1000.0, 2500.0, 4000.0, 6200.0, 8800.0)
        clicks.forEach { a.addClick(it, 0.3) }
        a.addSpeech(1500.0, 600.0, 0.2)
        a.addSpeech(5000.0, 900.0, 0.3)
        a.addThump(3000.0, 0.5)
        a.addThump(7000.0, 0.5)
        a.addBeep(7500.0, 300.0, 2800.0, 0.5)
        val found = detect(a)
        assertEquals(clicks.size, found.size, "found ${found.map { it.timeNs / ms }}")
        found.zip(clicks).forEach { (f, c) -> assertTrue(kotlin.math.abs(f.timeNs / 1e6 - c) <= 2.0, "${f.timeNs / 1e6} vs $c") }
        assertTrue(found.all { it.highFraction > 0.5 })
    }

    @Test fun distantClickInNoisyRoomStillFound() {
        // 5× quieter than above (shooting from further away) with louder room noise; the SNR seen in vid2 was 13–24.
        val a = SyntheticAudio(sr, 4_000, seed = 3, noiseRms = 0.004)
        a.addClick(1000.0, 0.06); a.addClick(2500.0, 0.06)
        assertEquals(2, detect(a).size)
    }

    private fun click(tMs: Long, snr: Double = 20.0) = ClickEvent(tMs * ms, 0.1 * snr / 20.0, snr, 0.8, 15.0)

    @Test fun fusionLearnsOffsetConfirmsShotsAndReportsHeardNotSeen() {
        val f = ShotAudioFusion()
        val out = ArrayList<AudioVerdict>()
        val offset = 180L // as in the recorded videos
        val shotTimes = listOf(1000L, 3000L, 5000L, 7000L, 9000L)
        shotTimes.forEachIndexed { i, t -> f.onShot(i + 1L, t * ms, 8 * ms) }
        shotTimes.forEach { f.onClick(click(it + offset + (it % 7) - 3)) }
        f.onClick(click(8000)) // a click with no dot: off target / outside the camera view
        f.onClick(click(8400, snr = 3.0)) // faint handling noise: not reported
        for (now in 0L..12_000L step 50) out += f.advance(now * ms)
        val heard = out.filterIsInstance<AudioVerdict.Heard>()
        assertEquals(5, heard.size)
        assertTrue(kotlin.math.abs(f.learnedOffsetNs!! / ms - offset) <= 3)
        heard.drop(3).forEach { assertTrue(kotlin.math.abs(it.refinedOnsetNs!! - shotTimes[(it.shotId - 1).toInt()] * ms) <= 5 * ms) }
        val miss = out.filterIsInstance<AudioVerdict.HeardNotSeen>()
        assertEquals(1, miss.size)
        assertTrue(kotlin.math.abs(miss[0].estimatedOnsetNs / ms - (8000 - offset)) <= 5)
    }

    @Test fun silentSetupNeverFlagsShots() {
        // Far away / microphone muted: no clicks at all → every shot gets an unexpected NotHeard (no confidence
        // change), nothing else.
        val f = ShotAudioFusion()
        (1..5).forEach { f.onShot(it.toLong(), it * 1000 * ms, 8 * ms) }
        val out = (0L..8000L step 50).flatMap { f.advance(it * ms) }
        assertEquals((1L..5L).map { AudioVerdict.NotHeard(it, expected = false) }, out)
    }

    @Test fun ownBeepIsNotAClick() {
        val f = ShotAudioFusion()
        f.onSelfSound(1000 * ms)
        f.onClick(click(1010))
        (1..4).forEach { f.onShot(it.toLong(), (2000L + it * 1000) * ms, 8 * ms); f.onClick(click(2000L + it * 1000 + 150)) }
        val out = (0L..8000L step 50).flatMap { f.advance(it * ms) }
        assertTrue(out.none { it is AudioVerdict.HeardNotSeen })
        assertEquals(4, out.count { it is AudioVerdict.Heard })
    }

    @Test fun unheardShotFlaggedOnlyOnceClicksAreReliable() {
        val f = ShotAudioFusion()
        (1..4).forEach { f.onShot(it.toLong(), it * 1000 * ms, 8 * ms); f.onClick(click(it * 1000L + 150)) }
        f.onShot(5, 5000 * ms, 8 * ms)
        val out = (0L..8000L step 50).flatMap { f.advance(it * ms) }
        assertEquals(listOf(5L), out.filterIsInstance<AudioVerdict.NotHeard>().filter { it.expected }.map { it.shotId })
    }

    /** vid7: pulling the slide is a series of loud clacks; the trigger is one click out of silence. */
    @Test fun slideNoiseIsNotAShot() {
        val a = SyntheticAudio(sr, 14_000)
        val triggers = listOf(1000.0, 3500.0, 6000.0, 8500.0)
        triggers.forEach { a.addClick(it, 0.3) }
        // The slide between shots, as loud as the trigger; the last one while a false spot is seen.
        for (t in listOf(2000.0, 7000.0, 11_000.0)) for ((d, amp) in listOf(0.0 to 0.25, 130.0 to 0.2, 300.0 to 0.35, 450.0 to 0.25)) a.addClick(t + d, amp)
        val clicks = detect(a)
        triggers.forEach { t -> assertTrue(clicks.first { kotlin.math.abs(it.timeNs / 1e6 - t) < 3 }.before < 0.1) }
        val f = ShotAudioFusion()
        clicks.forEach { f.onClick(it) }
        triggers.forEachIndexed { i, t -> f.onShot(i + 1L, ((t - 150) * ms).toLong(), 8 * ms) }
        f.onShot(9, (11_300 - 150) * ms, 8 * ms)
        val out = (0L..14_000L step 20).flatMap { f.advance(it * ms) }
        assertEquals(listOf(1L, 2L, 3L, 4L), out.filterIsInstance<AudioVerdict.Heard>().map { it.shotId })
        assertEquals(listOf(9L), out.filterIsInstance<AudioVerdict.NotHeard>().map { it.shotId })
        assertTrue(out.none { it is AudioVerdict.HeardNotSeen }, "$out")
    }

    @Test fun fastShotsStillConfirmEachOther() {
        val f = ShotAudioFusion()
        (0..5).forEach { f.onShot(it + 1L, (1000L + it * 200) * ms, 8 * ms); f.onClick(ClickEvent((1150L + it * 200) * ms, 0.1, 20.0, 0.8, 15.0, before = if (it == 0) 0.0 else 1.0)) }
        val out = (0L..5000L step 20).flatMap { f.advance(it * ms) }
        assertEquals(6, out.count { it is AudioVerdict.Heard }, "$out")
    }
}
