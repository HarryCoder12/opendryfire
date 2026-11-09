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

    @Test fun movementDetected() {
        val f0 = paperWithMarker(200, 200, 80, 90, 36)
        val ref = MovementReference.capture(f0, listOf(Vec2(98.0, 108.0), Vec2(40.0, 40.0), Vec2(160.0, 160.0), Vec2(40.0, 160.0)))
        val mon = MovementMonitor(ref)
        assertEquals(MovementStatus.Stable, mon.check(f0))
        val moved = mon.check(paperWithMarker(200, 200, 80, 90, 36, shift = 4))
        assertIs<MovementStatus.Moved>(moved)
    }
}
