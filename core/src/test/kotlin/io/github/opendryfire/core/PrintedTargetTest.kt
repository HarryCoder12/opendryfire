// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.detect.ArrayFrame
import io.github.opendryfire.core.detect.AutoRegistration
import io.github.opendryfire.core.detect.DotFinder
import io.github.opendryfire.core.detect.FrameMeta
import io.github.opendryfire.core.detect.MarkerSnapper
import io.github.opendryfire.core.geometry.Homography
import io.github.opendryfire.core.target.BuiltInTargets
import io.github.opendryfire.core.target.DrawOp
import io.github.opendryfire.core.target.TargetDefinition
import io.github.opendryfire.core.target.TargetPlacement
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The built-in printed targets carry 4 solid black corner dots (T3, T12). This renders the real sheets (artwork at the
 * print scale and the dots, centred on A4 paper on a wall) and checks that the automatic search finds exactly the
 * dots, in any print scale, at an angle and in a shadow, and that a tap snaps onto the dot centre.
 */
class PrintedTargetTest {
    private val paperW = 210.0; private val paperH = 297.0
    private val sheetTop = (paperH - BuiltInTargets.SHEET_H) / 2

    private fun luma(argb: Long): Double {
        val r = (argb shr 16) and 0xFF; val g = (argb shr 8) and 0xFF; val b = argb and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    }

    private fun inPolygon(p: Vec2, poly: List<Vec2>): Boolean {
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val a = poly[i]; val b = poly[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    private fun segDist(p: Vec2, a: Vec2, b: Vec2): Double {
        val dx = b.x - a.x; val dy = b.y - a.y
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
        return hypot(p.x - a.x - t * dx, p.y - a.y - t * dy)
    }

    /** Reflectance of the printed paper at paper mm (y down), or null off the paper. Text is left out. */
    private fun paper(t: TargetDefinition, pl: TargetPlacement, x: Double, y: Double): Double? {
        if (x < 0 || y < 0 || x > paperW || y > paperH) return null
        val sheet = Vec2(x, y - sheetTop)
        for (m in t.markers) if (hypot(sheet.x - m.centerMm.x, sheet.y - m.centerMm.y) < m.sizeMm / 2) return 0.05
        val real = pl.sheetToReal(sheet)
        var v = 0.88
        for (op in t.drawing) when (op) {
            is DrawOp.Circle -> {
                val d = hypot(real.x - op.center.x, real.y - op.center.y)
                if (op.fill != null && d < op.radiusMm) v = luma(op.fill!!) * 0.88 + 0.04
                if (op.stroke != null && abs(d - op.radiusMm) < op.strokeMm / 2) v = luma(op.stroke!!) * 0.88 + 0.04
            }
            is DrawOp.Polygon -> {
                if (op.fill != null && inPolygon(real, op.points)) v = luma(op.fill!!) * 0.88 + 0.04
                if (op.stroke != null && op.points.indices.any { segDist(real, op.points[it], op.points[(it + 1) % op.points.size]) < op.strokeMm / 2 })
                    v = luma(op.stroke!!) * 0.88 + 0.04
            }
            is DrawOp.Line -> if (segDist(real, op.a, op.b) < op.strokeMm / 2) v = luma(op.stroke) * 0.88 + 0.04
            is DrawOp.Text -> {}
        }
        // 100 mm scale bar.
        t.scaleBarStartMm?.let { s -> if (sheet.y in s.y - 0.3..s.y + 0.3 && sheet.x in s.x..s.x + 100) v = 0.05 }
        return v
    }

    private class Shot(val frame: ArrayFrame, val dots: List<Vec2>)

    /** Paper on a wall, [paperPxHigh] tall, right edge shortened by [perspective], lit by [light]. */
    private fun render(
        t: TargetDefinition, scale: Double, paperPxHigh: Double = 600.0, perspective: Double = 1.0,
        light: (Double, Double) -> Double = { _, _ -> 1.0 }, w: Int = 1280, h: Int = 960,
    ): Shot {
        val pl = TargetPlacement(t, scale)
        val wid = paperPxHigh * paperW / paperH
        val cx = w / 2.0; val cy = h / 2.0
        val l = paperPxHigh / 2; val r = paperPxHigh * perspective / 2
        val toImg = Homography.fromCorrespondences(
            listOf(Vec2(0.0, 0.0), Vec2(paperW, 0.0), Vec2(paperW, paperH), Vec2(0.0, paperH)),
            listOf(Vec2(cx - wid / 2, cy - l), Vec2(cx + wid / 2, cy - r), Vec2(cx + wid / 2, cy + r), Vec2(cx - wid / 2, cy + l)),
        )
        val toPaper = toImg.inverse()
        val rnd = Random(11)
        val y = ByteArray(w * h)
        for (py in 0 until h) for (px in 0 until w) {
            var acc = 0.0
            for (sy in 0..1) for (sx in 0..1) {
                val p = toPaper.map(Vec2(px + 0.25 + 0.5 * sx, py + 0.25 + 0.5 * sy))
                acc += paper(t, pl, p.x, p.y) ?: 0.55
            }
            val v = acc / 4 * 230 * light(px.toDouble(), py.toDouble()) + rnd.nextGaussian() * 1.5
            y[py * w + px] = v.coerceIn(0.0, 255.0).toInt().toByte()
        }
        val frame = ArrayFrame(w, h, y, ByteArray(((w + 1) / 2) * ((h + 1) / 2)) { 128.toByte() }, FrameMeta(0, 0, 0, 0, sensorRows = h))
        return Shot(frame, t.registrationPointsSheet().map { toImg.map(Vec2(it.x, it.y + sheetTop)) })
    }

    private fun assertFinds(s: Shot, name: String) {
        val r = DotFinder.find(s.frame)
        val q = assertNotNull(r.quad, "$name: no quad (${r.candidates.size} candidates)").points
        val ordered = AutoRegistration.order(q) { it }
        for (i in 0 until 4) {
            val e = hypot(ordered[i].x - s.dots[i].x, ordered[i].y - s.dots[i].y)
            assertTrue(e < 3.0, "$name: dot $i off by %.1f px (found $ordered, truth ${s.dots})".format(e))
        }
        // The session refines found points with the snapper (and manual taps snap with it): it must hit the centre.
        for ((i, d) in s.dots.withIndex()) {
            val p = assertNotNull(MarkerSnapper.snapMarker(s.frame, Vec2(d.x + 4, d.y - 3), 30), "$name: snap $i")
            assertTrue(hypot(p.x - d.x, p.y - d.y) < 1.5, "$name: snapped $i to $p, dot at $d")
        }
    }

    @Test fun everyBuiltInTargetAtFullAndSmallScale() {
        for (t in BuiltInTargets.all) for (scale in listOf(t.maxPrintScale(), 0.3)) {
            assertFinds(render(t, scale), "${t.id} @ %.2f".format(scale))
        }
    }

    @Test fun atAnAngleFarAndInShadow() {
        val t = BuiltInTargets.bullseye
        assertFinds(render(t, 1.0, perspective = 0.7), "angle")
        assertFinds(render(t, 1.0, paperPxHigh = 330.0), "far")
        assertFinds(render(t, 1.0, light = { x, _ -> if (x < 600) 0.45 else 1.0 }), "shadow")
        assertFinds(render(BuiltInTargets.practical, BuiltInTargets.practical.maxPrintScale(), light = { x, y -> 0.4 + 0.6 * min(1.0, max(0.0, (x + y) / 2000)) }), "practical, side light")
    }
}
