// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.common.MainsFrequency
import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.detect.ArrayFrame
import io.github.opendryfire.core.detect.CompatibilityVerdict
import io.github.opendryfire.core.detect.ExposureMode
import io.github.opendryfire.core.detect.ExposurePlanner
import io.github.opendryfire.core.detect.FrameMeta
import io.github.opendryfire.core.detect.LaserColor
import io.github.opendryfire.core.detect.LaserProfile
import io.github.opendryfire.core.detect.MarkerSnapper
import io.github.opendryfire.core.detect.MovementMonitor
import io.github.opendryfire.core.detect.MovementReference
import io.github.opendryfire.core.detect.MovementStatus
import io.github.opendryfire.core.detect.PlanWarning
import io.github.opendryfire.core.detect.PlannerCaps
import io.github.opendryfire.core.detect.PulseType
import io.github.opendryfire.core.detect.SceneBrightness
import io.github.opendryfire.core.detect.StreamSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PlannerAndVisionTest {
    private val ms = 1_000_000L
    private val caps = PlannerCaps(
        manualSensor = true, fpsRanges = listOf(15..30, 30..30, 60..60), exposureRangeNs = 100_000L..500_000_000L, isoRange = 50..3200,
        yuvSizes = listOf(StreamSize(1920, 1080, 16_666_666), StreamSize(1280, 720, 8_333_333), StreamSize(4000, 3000, 33_333_333)),
    )
    private val planner = ExposurePlanner()
    private fun profile(minMs: Long) = LaserProfile(LaserColor.RED, PulseType.PULSE, minMs * ms, minMs * ms, minMs * ms, 0, null, 100, 40, 10.0, 60.0, 16 * ms, 10)

    @Test fun choosesSixtyFpsAtLeast720p() {
        val s = planner.chooseStream(caps)
        assertEquals(60, s.fps); assertEquals(1920, s.width)
    }

    @Test fun flickerMultipleExposureAndIsoFromBrightness() {
        val s = planner.chooseStream(caps)
        val p = planner.plan(caps, s, profile(20), MainsFrequency.HZ_50, SceneBrightness(20 * ms, 400, 120.0))
        assertEquals(ExposureMode.MANUAL, p.mode)
        assertEquals(10 * ms, p.exposureNs) // 10 ms is the largest 100 Hz multiple below 16.6 ms
        assertEquals(400, p.iso) // 400 * (20/10) * (60/120)
        assertIs<CompatibilityVerdict.Ok>(planner.verdict(p, profile(20)))
    }

    @Test fun shortPulseForcesFullFrameExposure() {
        val s = planner.chooseStream(caps)
        val p = planner.plan(caps, s, profile(5), MainsFrequency.HZ_50, SceneBrightness(20 * ms, 400, 120.0))
        assertTrue(p.exposureNs > 15 * ms, "exposure ${p.exposureNs}")
        assertTrue(PlanWarning.FLICKER_POSSIBLE in p.warnings)
        assertIs<CompatibilityVerdict.Ok>(planner.verdict(p, profile(5)))
    }

    @Test fun noManualSensorFallsBackToAeLock() {
        val c = caps.copy(manualSensor = false)
        val p = planner.plan(c, planner.chooseStream(c), profile(3), MainsFrequency.HZ_60, SceneBrightness(5 * ms, 800, 118.0))
        assertEquals(ExposureMode.AE_LOCKED, p.mode)
        assertTrue(PlanWarning.NO_MANUAL_SENSOR in p.warnings)
        assertIs<CompatibilityVerdict.Risk>(planner.verdict(p, profile(3)))
    }

    private fun paperWithMarker(w: Int, h: Int, mx: Int, my: Int, size: Int, shift: Int = 0): ArrayFrame {
        val y = ByteArray(w * h) { 200.toByte() }
        val texture = java.util.Random(42)
        for (r in 0 until h) for (c in 0 until w) {
            val inMarker = c in (mx + shift) until (mx + shift + size) && r in my until my + size
            // marker: black with a white 2x2-cell hole pattern
            val cell = size / 6
            val inner = inMarker && c - mx - shift in cell * 2 until cell * 3 && r - my in cell * 2 until cell * 4
            if (inMarker && !inner) y[r * w + c] = 20
            // texture for NCC
            if (!inMarker && texture.nextInt(9) == 0) y[r * w + c] = (120 + texture.nextInt(60)).toByte()
        }
        return ArrayFrame(w, h, y, ByteArray(((w + 1) / 2) * ((h + 1) / 2)) { 128.toByte() }, FrameMeta(0, 0, 0, 0, 0, 100, h))
    }

    @Test fun snapsToMarkerCentre() {
        val f = paperWithMarker(200, 200, 80, 90, 36)
        val p = assertNotNull(MarkerSnapper.snapMarker(f, Vec2(95.0, 100.0), 30))
        assertTrue(p.distanceTo(Vec2(98.0, 108.0)) < 1.0, "snapped $p")
    }

    /** Paper with four drawn dots and faint texture, the whole picture shifted by (dx, dy) and optionally shadowed. */
    private fun dotScene(dx: Double = 0.0, dy: Double = 0.0, gain: (Double, Double) -> Double = { _, _ -> 1.0 }): ArrayFrame {
        val w = 240; val h = 200
        val dots = listOf(Vec2(50.0, 40.0), Vec2(190.0, 45.0), Vec2(185.0, 160.0), Vec2(55.0, 155.0))
        val y = ByteArray(w * h)
        for (r in 0 until h) for (c in 0 until w) {
            val x0 = c - dx; val y0 = r - dy
            var v = 205.0 + 6 * kotlin.math.sin(x0 * 0.31) * kotlin.math.cos(y0 * 0.23)
            for (d in dots) { val q = (x0 - d.x) * (x0 - d.x) + (y0 - d.y) * (y0 - d.y); v -= 170 * kotlin.math.exp(-q / (2 * 3.5 * 3.5)) }
            y[r * w + c] = (v * gain(c.toDouble(), r.toDouble())).coerceIn(0.0, 255.0).toInt().toByte()
        }
        return ArrayFrame(w, h, y, ByteArray(((w + 1) / 2) * ((h + 1) / 2)) { 128.toByte() }, FrameMeta(0, 0, 0, 0, 0, 100, h))
    }
    private val dotPoints = listOf(Vec2(50.0, 40.0), Vec2(190.0, 45.0), Vec2(185.0, 160.0), Vec2(55.0, 155.0))

    @Test fun smallDriftIsFollowedWithSubPixelPrecision() {
        val mon = MovementMonitor(MovementReference.capture(dotScene(), dotPoints))
        assertEquals(MovementStatus.Stable, mon.check(dotScene()))
        val st = assertIs<MovementStatus.Drift>(mon.check(dotScene(3.4, -1.3)))
        st.points.zip(dotPoints).forEach { (now, was) ->
            assertTrue((now - was - Vec2(3.4, -1.3)).length() < 0.35, "tracked ${now - was}")
        }
        // Keeps following: another 4 px later is relative to the new position.
        assertIs<MovementStatus.Drift>(mon.check(dotScene(7.4, -1.3)))
        assertTrue((mon.current[0] - dotPoints[0] - Vec2(7.4, -1.3)).length() < 0.5)
        assertEquals(MovementStatus.Stable, mon.check(dotScene(7.4, -1.3)))
    }

    @Test fun shadowsAreNotMovement() {
        val mon = MovementMonitor(MovementReference.capture(dotScene(), dotPoints))
        // Even shadow over everything (shooter between lamp and target).
        assertEquals(MovementStatus.Stable, mon.check(dotScene(gain = { _, _ -> 0.45 })))
        // Hard shadow edge running through the two left dots.
        repeat(3) {
            val st = mon.check(dotScene(gain = { x, _ -> if (x < 52) 0.45 else 1.0 }))
            assertTrue(st == MovementStatus.Stable || st == MovementStatus.Occluded, "shadow edge gave $st")
        }
        // Soft shadow blob over one corner.
        val st = mon.check(dotScene(gain = { x, y -> 1 - 0.6 * kotlin.math.exp(-((x - 185) * (x - 185) + (y - 160) * (y - 160)) / 800.0) }))
        assertTrue(st == MovementStatus.Stable || st == MovementStatus.Occluded, "soft shadow gave $st")
    }

    @Test fun bigJumpIsMovedOnSecondCheck() {
        val mon = MovementMonitor(MovementReference.capture(dotScene(), dotPoints))
        val far = dotScene(30.0, 18.0)
        assertEquals(MovementStatus.Occluded, mon.check(far))
        assertIs<MovementStatus.Moved>(mon.check(far))
    }
}
