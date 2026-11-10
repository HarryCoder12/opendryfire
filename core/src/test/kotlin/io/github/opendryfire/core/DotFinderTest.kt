// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.detect.ArrayFrame
import io.github.opendryfire.core.detect.AutoRegistration
import io.github.opendryfire.core.detect.DotFinder
import io.github.opendryfire.core.detect.FrameMeta
import io.github.opendryfire.core.geometry.Homography
import java.util.Random
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Automatic registration (US-39) on synthetic scenes: different targets, dot shapes and sizes, perspective,
 * lighting, shadows and distractors. Real photos are checked with `detector-cli dotsbench`.
 */
class DotFinderTest {
    private enum class Art { BULLSEYE, BIG_BLACK, ZONES, BLANK }
    private enum class DotShape { ROUND, SQUARE, BLOB, MARKER }

    private data class Scene(
        val art: Art = Art.BULLSEYE,
        val shape: DotShape = DotShape.ROUND,
        val dotMm: Double = 9.0,
        val sheetPxHigh: Double = 420.0,
        /** Horizontal foreshortening: right edge height / left edge height. */
        val perspective: Double = 1.0,
        val rotationDeg: Double = 0.0,
        val wall: Double = 0.72,
        val light: (Double, Double) -> Double = { _, _ -> 1.0 },
        val noise: Double = 1.5,
        val exposure: Double = 230.0,
        val doorFrame: Boolean = false,
        val dots: Boolean = true,
        val w: Int = 1280,
        val h: Int = 720,
    )

    private val sheetW = 210.0; private val sheetH = 297.0
    private val dotSheet = listOf(Vec2(22.0, 25.0), Vec2(188.0, 25.0), Vec2(188.0, 272.0), Vec2(22.0, 272.0))

    /** sheet mm → image px. */
    private fun homography(s: Scene): Homography {
        val hgt = s.sheetPxHigh; val wid = hgt * sheetW / sheetH
        val cx = s.w / 2.0; val cy = s.h / 2.0
        val l = hgt / 2; val r = hgt * s.perspective / 2
        val pts = listOf(Vec2(cx - wid / 2, cy - l), Vec2(cx + wid / 2, cy - r), Vec2(cx + wid / 2, cy + r), Vec2(cx - wid / 2, cy + l))
        val a = Math.toRadians(s.rotationDeg)
        val rot = pts.map { p -> val dx = p.x - cx; val dy = p.y - cy; Vec2(cx + dx * cos(a) - dy * sin(a), cy + dx * sin(a) + dy * cos(a)) }
        return Homography.fromCorrespondences(listOf(Vec2(0.0, 0.0), Vec2(sheetW, 0.0), Vec2(sheetW, sheetH), Vec2(0.0, sheetH)), rot)
    }

    /** Reflectance at sheet mm (x, y), or null outside the sheet. */
    private fun sheetReflectance(s: Scene, x: Double, y: Double): Double? {
        if (x < 0 || y < 0 || x > sheetW || y > sheetH) return null
        val cx = sheetW / 2; val cy = sheetH / 2 + 5
        val d = hypot(x - cx, y - cy)
        var v = 0.86
        when (s.art) {
            Art.BULLSEYE -> { if (d < 9) v = 0.06; for (k in 1..6) if (abs(d - 14.0 * k) < 0.35) v = 0.15 }
            Art.BIG_BLACK -> { if (d < 30) v = 0.05; for (k in 1..4) if (abs(d - 30 - 12.0 * k) < 0.3) v = 0.2 }
            Art.ZONES -> { if (abs(x - cx) < 60 && abs(y - cy) < 90) v = 0.6; if (abs(x - cx) < 25 && abs(y - cy) < 40) v = 0.45 }
            Art.BLANK -> {}
        }
        if (s.dots) for ((i, c) in dotSheet.withIndex()) {
            val r = s.dotMm / 2; val dx = x - c.x; val dy = y - c.y
            val inside = when (s.shape) {
                DotShape.ROUND -> hypot(dx, dy) < r
                DotShape.SQUARE -> abs(dx) < r * 0.9 && abs(dy) < r * 0.9
                DotShape.BLOB -> hypot(dx, dy) < r * (1 + 0.25 * sin(3 * atan2(dy, dx) + i))
                DotShape.MARKER -> abs(dx) < r && abs(dy) < r && !(abs(dx + r / 3) < r / 6 && abs(dy) < r / 3)
            }
            if (inside) v = 0.07
        }
        return v
    }

    private fun render(s: Scene): Pair<ArrayFrame, List<Vec2>> {
        val toImg = homography(s); val toSheet = toImg.inverse()
        val rnd = Random(7)
        val y = ByteArray(s.w * s.h)
        for (py in 0 until s.h) for (px in 0 until s.w) {
            var acc = 0.0
            for (sy in 0..1) for (sx in 0..1) {              // 2×2 supersampling
                val ix = px + 0.25 + 0.5 * sx; val iy = py + 0.25 + 0.5 * sy
                val p = toSheet.map(Vec2(ix, iy))
                var refl = sheetReflectance(s, p.x, p.y) ?: s.wall
                if (s.doorFrame && ix in 80.0..140.0) refl = 0.25
                acc += refl
            }
            val v = acc / 4 * s.exposure * s.light(px.toDouble(), py.toDouble()) + rnd.nextGaussian() * s.noise
            y[py * s.w + px] = v.coerceIn(0.0, 255.0).toInt().toByte()
        }
        val frame = ArrayFrame(s.w, s.h, y, ByteArray(((s.w + 1) / 2) * ((s.h + 1) / 2)) { 128.toByte() }, FrameMeta(0, 0, 0, 0, sensorRows = s.h))
        return frame to dotSheet.map { toImg.map(it) }
    }

    private fun assertFinds(s: Scene, name: String) {
        val (frame, truth) = render(s)
        val r = DotFinder.find(frame)
        val q = assertNotNull(r.quad, "$name: no quad (candidates ${r.candidates.size})").points
        val tol = maxOf(2.0, s.sheetPxHigh * 0.012)
        for (t in truth) {
            val e = q.minOf { hypot(it.x - t.x, it.y - t.y) }
            assertTrue(e < tol, "$name: dot at $t off by %.1f px (found $q)".format(e))
        }
    }

    @Test fun bullseyeRoundDots() = assertFinds(Scene(), "bullseye")
    @Test fun bigBlackBullSmallDots() = assertFinds(Scene(art = Art.BIG_BLACK, dotMm = 6.0), "big black bull")
    @Test fun greyZonesSquareDots() = assertFinds(Scene(art = Art.ZONES, shape = DotShape.SQUARE), "zones + squares")
    @Test fun blankSheetIrregularDots() = assertFinds(Scene(art = Art.BLANK, shape = DotShape.BLOB, dotMm = 12.0), "blank + blobs")
    @Test fun printedMarkers() = assertFinds(Scene(shape = DotShape.MARKER, dotMm = 16.0), "markers")
    @Test fun steepAngleAndRotation() = assertFinds(Scene(perspective = 0.6, rotationDeg = 12.0), "perspective")
    @Test fun sideLamp() = assertFinds(Scene(light = { x, _ -> 0.3 + 0.7 * (x / 1280) }), "side lamp")
    @Test fun hardShadowThroughTwoDots() {
        // The shooter's shadow: a hard edge running through the left dots, everything left of it at 40 %.
        val (_, truth) = render(Scene())
        val edgeX = truth[0].x
        assertFinds(Scene(light = { x, _ -> if (x < edgeX) 0.4 else 1.0 }), "hard shadow")
    }
    @Test fun softShadowBlob() = assertFinds(Scene(light = { x, y -> 1 - 0.6 * exp(-((x - 560) * (x - 560) + (y - 250) * (y - 250)) / (2 * 120.0 * 120)) }), "soft shadow")
    @Test fun dimAndNoisy() = assertFinds(Scene(exposure = 80.0, noise = 3.0), "dim")
    @Test fun farAndSmall() = assertFinds(Scene(sheetPxHigh = 170.0, dotMm = 9.0), "far")
    @Test fun darkWallWithDoorFrame() = assertFinds(Scene(wall = 0.3, doorFrame = true), "dark wall")
    @Test fun whiteOnWhiteWall() = assertFinds(Scene(wall = 0.86), "white wall")

    @Test fun autoRegistrationOrdersOrientsAndFindsTheBull() {
        for (art in listOf(Art.BULLSEYE, Art.BIG_BLACK)) {
            val s = Scene(art = art, rotationDeg = 8.0)
            val (frame, truth) = render(s)
            val r = DotFinder.find(frame)
            val q = assertNotNull(r.quad).points
            // Upright display = frame as is.
            val ordered = AutoRegistration.order(q) { it }
            for (i in 0 until 4) assertTrue(hypot(ordered[i].x - truth[i].x, ordered[i].y - truth[i].y) < 6, "$art: point $i in the wrong place")
            // Sensor rotated 90° (portrait phone): display (x, y) = (h − y, x) — the top-left changes.
            val rot = AutoRegistration.order(q) { Vec2(s.h - it.y, it.x) }
            assertTrue(hypot(rot[0].x - truth[3].x, rot[0].y - truth[3].y) < 6, "$art: rotated order")
            val (w, h) = AutoRegistration.orient(ordered, 166.0, 247.0)
            assertEquals(166.0, w); assertEquals(247.0, h)
            assertEquals(247.0 to 166.0, AutoRegistration.orient(rot, 166.0, 247.0), "landscape on screen swaps the sizes")
            val toImg = Homography.fromCorrespondences(listOf(Vec2(0.0, 0.0), Vec2(166.0, 0.0), Vec2(166.0, 247.0), Vec2(0.0, 247.0)), ordered)
            val aim = assertNotNull(AutoRegistration.findAim(frame, toImg, 166.0, 247.0), "$art: no bull")
            assertTrue(hypot(aim.x - 83.0, aim.y - 128.0) < 4, "$art: bull at $aim")
        }
        val (blank, _) = render(Scene(art = Art.BLANK))
        val r = DotFinder.find(blank)
        val q = AutoRegistration.order(assertNotNull(r.quad).points) { it }
        val toImg = Homography.fromCorrespondences(listOf(Vec2(0.0, 0.0), Vec2(166.0, 0.0), Vec2(166.0, 247.0), Vec2(0.0, 247.0)), q)
        assertNull(AutoRegistration.findAim(blank, toImg, 166.0, 247.0), "blank sheet has no bull")
        // The bull in a hard shadow is still found; the shadow itself is not a bull.
        val (_, truth) = render(Scene())
        val edgeX = (truth[0].x + truth[1].x) / 2 + 30
        for (sc in listOf(Scene(light = { x, _ -> if (x < edgeX) 0.4 else 1.0 }), Scene(art = Art.BLANK, light = { x, _ -> if (x < edgeX) 0.4 else 1.0 }))) {
            val (f, _) = render(sc)
            val rr = DotFinder.find(f)
            val qq = AutoRegistration.order(assertNotNull(rr.quad).points) { it }
            val ti = Homography.fromCorrespondences(listOf(Vec2(0.0, 0.0), Vec2(166.0, 0.0), Vec2(166.0, 247.0), Vec2(0.0, 247.0)), qq)
            val a = AutoRegistration.findAim(f, ti, 166.0, 247.0)
            if (sc.art == Art.BLANK) assertNull(a, "shadow taken for a bull at $a")
            else assertTrue(a != null && hypot(a.x - 83.0, a.y - 128.0) < 4, "bull in shadow at $a")
        }
    }

    @Test fun noDotsNoQuad() {
        val (frame, _) = render(Scene(dots = false))
        assertNull(DotFinder.find(frame).quad, "a plain bullseye must not produce a quad")
    }
}
