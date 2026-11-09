// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.geometry.GroupStats
import io.github.opendryfire.core.geometry.Homography
import io.github.opendryfire.core.geometry.SetupQuality
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GeometryTest {
    private val src = listOf(Vec2(100.0, 120.0), Vec2(900.0, 80.0), Vec2(950.0, 700.0), Vec2(60.0, 650.0))
    private val dst = listOf(Vec2(14.0, 14.0), Vec2(196.0, 14.0), Vec2(196.0, 265.0), Vec2(14.0, 265.0))

    @Test fun homographyMapsCorrespondencesExactly() {
        val h = Homography.fromCorrespondences(src, dst)
        src.zip(dst).forEach { (s, d) -> assertTrue(h.map(s).distanceTo(d) < 1e-6, "mapped ${h.map(s)} vs $d") }
    }

    @Test fun inverseRoundTrips() {
        val h = Homography.fromCorrespondences(src, dst)
        val inv = h.inverse()
        val p = Vec2(400.0, 333.0)
        assertTrue(inv.map(h.map(p)).distanceTo(p) < 1e-6)
    }

    @Test fun groupStats() {
        val g = GroupStats.of(listOf(Vec2(0.0, 0.0), Vec2(10.0, 0.0), Vec2(0.0, 10.0), Vec2(10.0, 10.0)))!!
        assertEquals(Vec2(5.0, 5.0), g.center)
        assertEquals(Math.sqrt(200.0), g.extremeSpread, 1e-9)
        assertEquals(Math.sqrt(50.0), g.meanRadius, 1e-9)
    }

    @Test fun setupQualityFrontalIsGood() {
        // 2 px per mm, frontal
        val sheetToImage = Homography(doubleArrayOf(2.0, 0.0, 200.0, 0.0, 2.0, 100.0, 0.0, 0.0, 1.0))
        val q = SetupQuality.evaluate(sheetToImage, dst, 1280, 720)
        assertEquals(SetupQuality.Verdict.GOOD, q.verdict)
        assertEquals(2.0, q.pxPerMm, 1e-6)
        assertTrue(q.viewAngleDeg < 1)
    }

    @Test fun setupQualityTinyIsPoor() {
        val sheetToImage = Homography(doubleArrayOf(0.3, 0.0, 600.0, 0.0, 0.3, 300.0, 0.0, 0.0, 1.0))
        val q = SetupQuality.evaluate(sheetToImage, dst, 1280, 720)
        assertEquals(SetupQuality.Verdict.POOR, q.verdict)
        assertTrue(SetupQuality.Hint.ZOOM_IN in q.hints)
    }
}
