// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.geometry.Homography
import io.github.opendryfire.core.target.BuiltInTargets
import io.github.opendryfire.core.target.InvalidFileException
import io.github.opendryfire.core.target.PowerFactor
import io.github.opendryfire.core.target.Scorers
import io.github.opendryfire.core.target.TargetJson
import io.github.opendryfire.core.target.TargetPlacement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TargetTest {
    private val issf = BuiltInTargets.issfAirPistol

    @Test fun issfLineTouchCountsHigherRing() {
        val s = Scorers.forTarget(issf)
        // 10 ring outer radius 5.75; pellet radius 2.25 → touches if d ≤ 8.0
        assertEquals(10.0, s.score(Vec2(7.99, 0.0), 4.5).points)
        assertEquals(9.0, s.score(Vec2(8.01, 0.0), 4.5).points)
        assertTrue(s.score(Vec2(0.0, 1.0), 4.5).isInnerTen)
        assertTrue(s.score(Vec2(200.0, 0.0), 4.5).isMiss)
    }

    @Test fun practicalZones() {
        val s = Scorers.forTarget(BuiltInTargets.practical, PowerFactor.MINOR)
        assertEquals("A", s.score(Vec2(0.0, 0.0), 9.0).label)
        assertEquals(3.0, s.score(Vec2(120.0, 0.0), 9.0).points)
        assertEquals(1.0, s.score(Vec2(200.0, 0.0), 9.0).points)
        assertTrue(s.score(Vec2(400.0, 0.0), 9.0).isMiss)
        // Hole touching the A edge from the C side counts A.
        assertEquals("A", s.score(Vec2(78.0, 0.0), 9.0).label)
    }

    @Test fun printerScalingDoesNotChangeScores() {
        // Markers printed at 94 % (fit to page): the homography from nominal marker positions cancels the scaling.
        val t = BuiltInTargets.bullseye
        val placement = TargetPlacement(t, printScale = 1.0, scaleCorrection = 0.94)
        val nominal = t.registrationPointsSheet()
        val centre = Vec2(t.sheet.widthMm / 2, t.sheet.heightMm / 2)
        val printed = nominal.map { centre + (it - centre) * 0.94 }
        // camera sees the printed sheet at 3 px/mm
        val image = printed.map { it * 3.0 }
        val imgToSheet = Homography.fromCorrespondences(image, nominal)
        val realHit = Vec2(20.0, -10.0)
        val printedHit = centre + (placement.realToSheet(realHit) - centre) * 0.94
        val recovered = placement.sheetToReal(imgToSheet.map(printedHit * 3.0))
        assertTrue(recovered.distanceTo(realHit) < 1e-6)
        assertEquals(20.0 * 0.94, placement.physicalMm(20.0), 1e-9)
    }

    @Test fun scaledPrintSimulatesDistance() {
        val p = TargetPlacement(issf, printScale = 0.3)
        assertEquals(10.0, p.simulatedDistanceM(3.0), 1e-9)
        val sheet = p.realToSheet(Vec2(10.0, 10.0))
        assertTrue(p.sheetToReal(sheet).distanceTo(Vec2(10.0, 10.0)) < 1e-9)
    }

    @Test fun practicalFitsOnSheet() {
        val s = BuiltInTargets.practical.maxPrintScale()
        assertTrue(s in 0.3..0.4, "scale $s")
    }

    @Test fun jsonRoundTripAndValidation() {
        BuiltInTargets.all.forEach { t -> assertEquals(t, TargetJson.decode(TargetJson.encode(t))) }
        assertFailsWith<InvalidFileException> { TargetJson.decode("x".repeat(TargetJson.MAX_BYTES + 1)) }
        assertFailsWith<InvalidFileException> { TargetJson.decode("{\"schema\":1}") }
        val evil = TargetJson.encode(issf).replace("\"id\": \"issf-10m-air-pistol\"", "\"id\": \"../../etc\"")
        assertFailsWith<InvalidFileException> { TargetJson.decode(evil) }
    }

    @Test fun anySheetGroupOnly() {
        val t = BuiltInTargets.anySheet(210.0, 297.0)
        val s = Scorers.forTarget(t)
        assertFalse(s.score(Vec2(0.0, 0.0), 9.0).isMiss)
        assertTrue(s.score(Vec2(200.0, 0.0), 9.0).isMiss)
        assertEquals(t.id, BuiltInTargets.resolve(t.id)?.id)
    }
}
