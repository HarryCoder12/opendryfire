// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.common.IntRect
import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.detect.SensitivityCalibrator
import io.github.opendryfire.core.detect.DetectorConfig
import io.github.opendryfire.core.detect.DetectorEvent
import io.github.opendryfire.core.detect.LaserColor
import io.github.opendryfire.core.detect.PulseProfiler
import io.github.opendryfire.core.detect.PulseType
import io.github.opendryfire.core.detect.ShotDetector
import io.github.opendryfire.core.sim.SyntheticScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DetectorTest {
    private val ms = 1_000_000L
    private val roi = IntRect(0, 0, 320, 240)

    private fun run(scene: SyntheticScene, fps: Int = 60, exposureMs: Long = 10, skewMs: Long = 10, durationMs: Long, cfg: DetectorConfig = DetectorConfig.DEFAULT): List<DetectorEvent> {
        val d = ShotDetector(cfg, roi)
        return scene.frames(fps, exposureMs * ms, skewMs * ms, durationMs * ms).flatMap { d.process(it) }.toList()
    }

    private fun shots(ev: List<DetectorEvent>) = ev.filterIsInstance<DetectorEvent.ShotCompleted>().map { it.shot }

    @Test fun detectsPulsesWithPositionAndTime() {
        val s = SyntheticScene(320, 240, seed = 3)
        val truth = listOf(Vec2(100.3, 80.7), Vec2(200.0, 150.0), Vec2(50.5, 200.2), Vec2(260.0, 40.0), Vec2(160.0, 120.0))
        truth.forEachIndexed { i, p -> s.addPulse(p, (500 + i * 700L) * ms, 20 * ms) }
        val found = shots(run(s, durationMs = 4500))
        assertEquals(truth.size, found.size, "found $found")
        found.zip(truth).forEach { (f, t) -> assertTrue(f.centroidPx.distanceTo(t) < 0.5, "pos ${f.centroidPx} vs $t") }
        found.zip(s.groundTruth).forEach { (f, g) -> assertTrue(kotlin.math.abs(f.onsetNs - g.startNs) < 17 * ms, "time ${f.onsetNs} vs ${g.startNs}") }
    }

    @Test fun shortPulseInBlindGapStillSeenWhenExposureCoversFrame() {
        // 8 ms pulse, 60 fps, 16 ms exposure → no blind gap → never missed.
        val s = SyntheticScene(320, 240, seed = 4)
        val r = java.util.Random(1)
        repeat(20) { s.addPulse(Vec2(140.0 + r.nextDouble() * 40, 100.0 + r.nextDouble() * 40), (300 + it * 230L + it % 7) * ms, 8 * ms) }
        val found = shots(run(s, exposureMs = 16, durationMs = 5200))
        assertEquals(20, found.size)
    }

    @Test fun detectsShotsOnBlackTargetArea() {
        val s = SyntheticScene(320, 240, seed = 12)
        s.addBlackDisc(Vec2(160.0, 120.0), 70.0)
        val r = java.util.Random(3)
        val pts = List(10) { Vec2(110.0 + r.nextDouble() * 100, 70.0 + r.nextDouble() * 100) }
        pts.forEachIndexed { i, p -> s.addPulse(p, (400 + i * 450L) * ms, 12 * ms) }
        val found = shots(run(s, exposureMs = 16, durationMs = 5000))
        assertEquals(10, found.size, "found ${found.map { it.peakDelta }}")
        found.zip(pts).forEach { (f, t) -> assertTrue(f.centroidPx.distanceTo(t) < 1.0) }
    }

    @Test fun calibrationNormalisesShotsOnBlack() {
        val c = SensitivityCalibrator()
        c.addTestShot(150, 50)
        c.addTestShot(15, 5, backgroundLuma = 4) // on black: ×5 → 75 / 25
        val cal = c.calibration()!!
        assertEquals(30, cal.tAbs)
        assertEquals(10, cal.tColor)
    }

    @Test fun movingShadowIsNotAShot() {
        // Real footage: shadows/motion raise luma by 20–60 but have almost no red (Cr ratio < 0.1).
        val s = SyntheticScene(320, 240, seed = 13)
        s.addStaticLight(Vec2(100.0, 100.0), 500 * ms, 100 * ms, radiusPx = 4.0, red = false)
        s.addStaticLight(Vec2(200.0, 150.0), 900 * ms, 60 * ms, radiusPx = 3.0, red = false)
        assertEquals(0, shots(run(s, durationMs = 1500)).size)
    }

    @Test fun twoPulsesCloseInTimeAreTwoShots() {
        val s = SyntheticScene(320, 240, seed = 5)
        s.addPulse(Vec2(100.0, 100.0), 500 * ms, 20 * ms)
        s.addPulse(Vec2(130.0, 100.0), 650 * ms, 20 * ms)
        assertEquals(2, shots(run(s, durationMs = 1200)).size)
    }

    @Test fun staticLightIsNotAShot() {
        val s = SyntheticScene(320, 240, seed = 6)
        s.addStaticLight(Vec2(50.0, 50.0), 300 * ms, 3000 * ms)
        s.addPulse(Vec2(200.0, 150.0), 2000 * ms, 20 * ms)
        val ev = run(s, durationMs = 4000)
        assertEquals(1, shots(ev).size)
        assertTrue(ev.any { it is DetectorEvent.StaticLightMasked })
        assertTrue(ev.any { it is DetectorEvent.ShotCancelled })
    }

    @Test fun blinkerIsMaskedAndFlagged() {
        val s = SyntheticScene(320, 240, seed = 7)
        s.addBlinker(Vec2(30.0, 200.0), 200 * ms, 1000 * ms, 30 * ms, 6)
        s.addPulse(Vec2(200.0, 100.0), 2500 * ms, 20 * ms)
        val ev = run(s, durationMs = 6500)
        val masked = ev.filterIsInstance<DetectorEvent.BlinkerMasked>()
        assertEquals(1, masked.size)
        assertEquals(3, masked[0].shotIds.size)
        val real = shots(ev).filter { it.centroidPx.distanceTo(Vec2(200.0, 100.0)) < 2 }
        assertEquals(1, real.size)
        // after masking, no more shots at the blinker
        val lastBlinkerShot = shots(ev).filter { it.centroidPx.distanceTo(Vec2(30.0, 200.0)) < 3 }.maxOf { it.onsetNs }
        assertTrue(lastBlinkerShot < 3500 * ms)
    }

    @Test fun lightSwitchIsNotAShot() {
        val s = SyntheticScene(320, 240, seed = 8)
        s.addGlobalChange(1000 * ms, 1.6)
        s.addPulse(Vec2(150.0, 100.0), 2500 * ms, 20 * ms)
        val ev = run(s, durationMs = 3500)
        assertTrue(ev.any { it is DetectorEvent.LightingChanged })
        assertEquals(1, shots(ev).size)
    }

    @Test fun handOverTheBullIsNotAShot() {
        // vid4: a hand sliding over the black bull is brighter and redder than the ink, like a laser dot locally.
        // The ring around the spot changes as much as the spot itself, so it is motion (D16d).
        fun scene() = SyntheticScene(320, 240, seed = 14).apply {
            addBlackDisc(Vec2(160.0, 120.0), 12.0)
            addHand(Vec2(-70.0, 125.0), Vec2(390.0, 115.0), 600 * ms, 500 * ms)
            addHand(Vec2(160.0, -70.0), Vec2(160.0, 310.0), 1500 * ms, 300 * ms, radiusPx = 40.0, luma = 30.0, red = 20.0)
            addPulse(Vec2(160.0, 120.0), 2600 * ms, 12 * ms)
        }
        val unguarded = DetectorConfig.DEFAULT.copy(ringColorFraction = 9.0, busySpots = 9999, ringChangeFraction = 100.0, maxNewSpotsPerFrame = 100)
        assertTrue(shots(run(scene(), exposureMs = 16, durationMs = 3200, cfg = unguarded)).size > 1, "the scene must fool a detector without the guard")
        val found = shots(run(scene(), exposureMs = 16, durationMs = 3200))
        assertEquals(1, found.size, "hand taken for a shot: ${found.map { it.onsetNs / ms }}")
        assertTrue(found[0].onsetNs > 2500 * ms)
    }

    @Test fun coveredLensIsNotAShotAndShotsResumeAfter() {
        val s = SyntheticScene(320, 240, seed = 15).apply { noiseSigma = 4.0 }
        s.addGlobalChange(800 * ms, 0.05)          // hand over the lens
        s.addGlobalChange(2000 * ms, 20.0)         // hand away
        s.addPulse(Vec2(120.0, 90.0), 1400 * ms, 12 * ms)   // a laser cannot reach the target now; nothing must count
        s.addPulse(Vec2(200.0, 150.0), 3200 * ms, 12 * ms)
        val found = shots(run(s, exposureMs = 16, durationMs = 3800))
        assertEquals(1, found.size, "found ${found.map { it.onsetNs / ms }}")
        assertTrue(found[0].centroidPx.distanceTo(Vec2(200.0, 150.0)) < 1.0)
    }

    @Test fun flickerAndNoiseProduceNoFalseShots() {
        val s = SyntheticScene(320, 240, seed = 9).apply { flickerAmplitude = 0.3; noiseSigma = 4.0 }
        val ev = run(s, exposureMs = 13, durationMs = 5000)
        assertEquals(0, shots(ev).size)
    }

    @Test fun greenPulseIgnoredByRedDetector() {
        val s = SyntheticScene(320, 240, seed = 10)
        s.addPulse(Vec2(100.0, 100.0), 500 * ms, 20 * ms, color = LaserColor.GREEN)
        assertEquals(0, shots(run(s, durationMs = 1000)).size)
        assertEquals(1, shots(run(s, durationMs = 1000, cfg = DetectorConfig.DEFAULT.copy(color = LaserColor.GREEN))).size)
    }

    @Test fun profilerMeasuresPulseLength() {
        val s = SyntheticScene(320, 240, seed = 11)
        repeat(10) { s.addPulse(Vec2(160.0 + it, 120.0), (400 + it * 400L) * ms, 40 * ms) }
        // The shooter's shadow/arm: colourless brightness changes must not count as pulses (vid2 finding).
        repeat(6) { s.addStaticLight(Vec2(60.0 + it * 20, 200.0), (600 + it * 500L) * ms, 60 * ms, radiusPx = 4.0, red = false) }
        val p = PulseProfiler(roi, 120.0)
        s.frames(120, 6 * ms, 4 * ms, 4600 * ms).forEach { p.addFrame(it) }
        val r = p.result()
        val prof = r.profile!!
        assertEquals(10, prof.shots)
        assertEquals(PulseType.PULSE, prof.pulseType)
        assertEquals(LaserColor.RED, prof.color)
        assertTrue(kotlin.math.abs(prof.pulseMeanNs - 40 * ms) <= 9 * ms, "mean ${prof.pulseMeanNs}")
    }

    @Test fun profilerRecognisesGreenLaser() {
        val s = SyntheticScene(320, 240, seed = 14)
        repeat(5) { s.addPulse(Vec2(100.0 + it * 20, 120.0), (400 + it * 400L) * ms, 20 * ms, color = LaserColor.GREEN) }
        val p = PulseProfiler(roi, 60.0)
        s.frames(60, 12 * ms, 8 * ms, 2600 * ms).forEach { p.addFrame(it) }
        val prof = p.result().profile!!
        assertEquals(LaserColor.GREEN, prof.color)
        assertEquals(5, prof.shots)
    }

    /** vid7: a hand as bright as the paper lights up only the black print, in skin red. */
    @Test fun handOverBlackPrintIsNotAShot() {
        fun scene() = SyntheticScene(320, 240, seed = 21).apply {
            for (p in listOf(Vec2(80.0, 70.0), Vec2(160.0, 120.0), Vec2(250.0, 170.0))) addBlackDisc(p, 9.0)
            addHand(Vec2(-60.0, 120.0), Vec2(380.0, 120.0), 1000 * ms, 500 * ms, radiusPx = 55.0, luma = 60.0, red = 30.0)
            addPulse(Vec2(160.0, 60.0), 3000 * ms, 20 * ms)
        }
        val old = DetectorConfig.DEFAULT.copy(ringColorFraction = 9.0, busySpots = 9999)
        assertTrue(shots(run(scene(), durationMs = 4000, cfg = old)).size > 1, "the scene must be hard enough to fool the old rules")
        val found = shots(run(scene(), durationMs = 4000))
        assertEquals(1, found.size, "found $found"); assertTrue(found[0].centroidPx.distanceTo(Vec2(160.0, 60.0)) < 1)
    }
}
