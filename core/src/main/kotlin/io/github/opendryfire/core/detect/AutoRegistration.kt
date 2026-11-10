// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.detect

import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.geometry.Homography
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a [DotFinder] result into registration points (US-39): the order the user sees, the sheet orientation and
 * the bull between the dots.
 */
object AutoRegistration {
    /**
     * Orders four points as top-left, top-right, bottom-right, bottom-left as the user sees them.
     * [toDisplay] maps a frame point to upright screen pixels (y down); the result stays in frame pixels.
     */
    fun order(points: List<Vec2>, toDisplay: (Vec2) -> Vec2): List<Vec2> {
        require(points.size == 4)
        val d = points.map(toDisplay)
        val cx = d.sumOf { it.x } / 4; val cy = d.sumOf { it.y } / 4
        // With y down, increasing atan2 runs clockwise on screen: TL, TR, BR, BL.
        val idx = (0 until 4).sortedBy { atan2(d[it].y - cy, d[it].x - cx) }
        val tl = idx.indices.minBy { d[idx[it]].x + d[idx[it]].y }
        return (0 until 4).map { points[idx[(tl + it) % 4]] }
    }

    /**
     * The dot rectangle as the user measured it, [widthMm] × [heightMm], turned the way the camera sees it: when the
     * user entered portrait sizes but the dots are clearly wider than high on screen, the sizes are swapped.
     * [ordered] is TL, TR, BR, BL in frame pixels.
     */
    fun orient(ordered: List<Vec2>, widthMm: Double, heightMm: Double): Pair<Double, Double> {
        val horiz = (dist(ordered[0], ordered[1]) + dist(ordered[3], ordered[2])) / 2
        val vert = (dist(ordered[0], ordered[3]) + dist(ordered[1], ordered[2])) / 2
        if (horiz <= 0 || vert <= 0) return widthMm to heightMm
        val seen = ln(horiz / vert)
        val asEntered = ln(widthMm / heightMm)
        // Near-square spacing cannot be told apart reliably under perspective: keep what the user entered.
        if (abs(asEntered) < 0.15) return widthMm to heightMm
        return if (abs(seen + asEntered) < abs(seen - asEntered)) heightMm to widthMm else widthMm to heightMm
    }

    /**
     * The bull (the largest solid dark area between the dots), in rectangle mm (origin top-left dot, y down), or null
     * for targets without one. [rectToImage] maps rectangle mm to frame pixels.
     *
     * The rectangle is resampled on a mm grid. Darkness is relative to the local paper (closing with a window of
     * half the rectangle), so a shadow does not count as dark; an opening removes rings, lines and text.
     */
    fun findAim(frame: ArrayFrame, rectToImage: Homography, widthMm: Double, heightMm: Double): Vec2? {
        val step = max(1.0, max(widthMm, heightMm) / 400)
        val gw = (widthMm / step).toInt(); val gh = (heightMm / step).toInt()
        if (gw < 20 || gh < 20) return null
        val g = IntArray(gw * gh)
        for (y in 0 until gh) for (x in 0 until gw) {
            val p = rectToImage.map(Vec2((x + 0.5) * step, (y + 0.5) * step))
            val ix = p.x.toInt(); val iy = p.y.toInt()
            g[y * gw + x] = if (ix in 0 until frame.width && iy in 0 until frame.height) frame.luma(ix, iy) else 255
        }
        val k = (max(min(gw, gh) * 0.5, 40 / step).toInt() / 2) * 2 + 1
        val closing = minFilter(maxFilter(g, gw, gh, k), gw, gh, k)
        val mx = (gw * 0.08).toInt(); val my = (gh * 0.08).toInt()
        val mask = BooleanArray(gw * gh) { i ->
            val x = i % gw; val y = i / gw
            x in mx until gw - mx && y in my until gh - my && closing[i] > 20 && g[i] < closing[i] * 0.65
        }
        val e = max(1, (2 / step).toInt())
        val opened = dilate(erode(mask, gw, gh, e), gw, gh, e)
        // Largest 4-connected component.
        val label = IntArray(gw * gh)
        var bestArea = 0; var bestSx = 0.0; var bestSy = 0.0
        val stack = IntArray(gw * gh)
        var next = 1
        for (i in opened.indices) {
            if (!opened[i] || label[i] != 0) continue
            var sp = 0; stack[sp++] = i; label[i] = next
            var area = 0; var sx = 0.0; var sy = 0.0
            while (sp > 0) {
                val j = stack[--sp]; val x = j % gw; val y = j / gw
                area++; sx += x; sy += y
                if (x > 0 && opened[j - 1] && label[j - 1] == 0) { label[j - 1] = next; stack[sp++] = j - 1 }
                if (x < gw - 1 && opened[j + 1] && label[j + 1] == 0) { label[j + 1] = next; stack[sp++] = j + 1 }
                if (y > 0 && opened[j - gw] && label[j - gw] == 0) { label[j - gw] = next; stack[sp++] = j - gw }
                if (y < gh - 1 && opened[j + gw] && label[j + gw] == 0) { label[j + gw] = next; stack[sp++] = j + gw }
            }
            next++
            if (area > bestArea) { bestArea = area; bestSx = sx; bestSy = sy }
        }
        if (bestArea * step * step < 28) return null          // smaller than a 6 mm disc
        return Vec2((bestSx / bestArea + 0.5) * step, (bestSy / bestArea + 0.5) * step)
    }

    private fun maxFilter(a: IntArray, w: Int, h: Int, k: Int) = filter(a, w, h, k) { x, y -> max(x, y) }
    private fun minFilter(a: IntArray, w: Int, h: Int, k: Int) = filter(a, w, h, k) { x, y -> min(x, y) }

    /** Separable k×k max/min (edges clamp to the image). Small grids only. */
    private inline fun filter(a: IntArray, w: Int, h: Int, k: Int, op: (Int, Int) -> Int): IntArray {
        val r = k / 2
        val t = IntArray(a.size); val o = IntArray(a.size)
        for (y in 0 until h) for (x in 0 until w) {
            var v = a[y * w + x]
            for (d in max(0, x - r)..min(w - 1, x + r)) v = op(v, a[y * w + d])
            t[y * w + x] = v
        }
        for (y in 0 until h) for (x in 0 until w) {
            var v = t[y * w + x]
            for (d in max(0, y - r)..min(h - 1, y + r)) v = op(v, t[d * w + x])
            o[y * w + x] = v
        }
        return o
    }

    private fun erode(m: BooleanArray, w: Int, h: Int, r: Int) = BooleanArray(m.size) { i ->
        val x = i % w; val y = i / w
        x >= r && y >= r && x < w - r && y < h - r && (-r..r).all { dy -> (-r..r).all { dx -> m[(y + dy) * w + x + dx] } }
    }

    private fun dilate(m: BooleanArray, w: Int, h: Int, r: Int) = BooleanArray(m.size) { i ->
        val x = i % w; val y = i / w
        (max(0, y - r)..min(h - 1, y + r)).any { yy -> (max(0, x - r)..min(w - 1, x + r)).any { xx -> m[yy * w + xx] } }
    }

    /** True when every point of [b] is within [tolPx] of the matching point of [a] (same order). */
    fun same(a: List<Vec2>?, b: List<Vec2>?, tolPx: Double): Boolean =
        a != null && b != null && a.size == b.size && a.indices.all { dist(a[it], b[it]) <= tolPx }

    /** The candidate closest to [tap] within [radiusPx] (manual marking snaps onto drawn dots). */
    fun nearest(candidates: List<DotCandidate>, tap: Vec2, radiusPx: Double): DotCandidate? =
        candidates.filter { dist(it.center, tap) <= radiusPx + it.radiusPx }.minByOrNull { dist(it.center, tap) }

    private fun dist(a: Vec2, b: Vec2) = hypot(a.x - b.x, a.y - b.y)

    private fun insideConvex(p: Vec2, poly: List<Vec2>): Boolean {
        var sign = 0
        for (i in poly.indices) {
            val a = poly[i]; val b = poly[(i + 1) % poly.size]
            val cr = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
            val s = if (cr > 0) 1 else if (cr < 0) -1 else 0
            if (s != 0) { if (sign == 0) sign = s else if (s != sign) return false }
        }
        return true
    }
}
