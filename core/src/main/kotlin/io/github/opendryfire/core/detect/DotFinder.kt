// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.detect

import io.github.opendryfire.core.common.Vec2
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A dark compact blob (drawn dot, printed marker, bull…) in frame pixels. */
data class DotCandidate(val center: Vec2, val radiusPx: Double, val areaPx: Double, val darkness: Double, val scale: Int)

/** Four dots in convex (angular) order around their centre, frame pixels. */
data class DotQuad(val points: List<Vec2>, val dots: List<DotCandidate>, val score: Double)

data class DotSearch(val quad: DotQuad?, val candidates: List<DotCandidate>)

/**
 * Automatic registration (US-39): finds the four dark dots the user drew around the target (or the four printed
 * markers) on a still frame.
 *
 * It must work in any light and with the shooter's shadow on the target, so darkness is measured relative to the
 * local paper: `ratio = 1 − luma / closing(luma)`. A shadow scales paper and dot alike, so the ratio does not change.
 * The closing (max then min filter) is computed at several window sizes. Each blob is taken from the smallest window
 * that removes it, which keeps the false band along a shadow edge no wider than about one dot.
 * Candidates are compact, have a clearly dark core and are surrounded by bright paper. The chosen quadruple
 * looks like a rectangle in perspective, its dots are alike in size and darkness, and its sides run over paper.
 */
object DotFinder {
    /** Closing windows at a 1920 px working size; each handles blobs of 0.25–0.7× its size. */
    private val SCALES = intArrayOf(5, 9, 17, 33, 65)
    private const val WORK_MAX = 1920
    private const val MAX_CANDIDATES = 30

    fun find(frame: FrameView): DotSearch {
        // Working image: the frame itself up to 1920 px, otherwise box-downscaled by an integer factor.
        val step = (max(frame.width, frame.height) + WORK_MAX - 1) / WORK_MAX
        val w = frame.width / step
        val h = frame.height / step
        val g = loadLuma(frame, step, w, h)
        smooth121(g, w, h)

        val maps = HashMap<Int, ByteArray>()
        for (r in SCALES) maps[r] = ratioMap(g, w, h, r)
        val sigma = robustSigma(maps.getValue(SCALES[1]))
        val seed = max(0.10, 8 * sigma)
        val grow = max(0.06, 4 * sigma)

        val raw = ArrayList<Blob>()
        for (r in SCALES) raw += blobs(g, maps.getValue(r), w, h, r, seed, grow, sigma)
        // The same dot can pass at two scales (a fine window sees only part of a big dot): keep the most complete one.
        val kept = ArrayList<Blob>()
        for (b in raw.sortedByDescending { it.area }) {
            if (kept.none { hypot(b.cx - it.cx, b.cy - it.cy) <= max(b.r, it.r) + 2 }) kept += b
        }
        val cands = kept.sortedByDescending { it.peak * sqrt(it.area) }.take(MAX_CANDIDATES)
        val quad = bestQuad(cands, maps, w, grow)
        fun Blob.out() = DotCandidate(Vec2(cx * step + (step - 1) / 2.0, cy * step + (step - 1) / 2.0), r * step, area * step * step, peak, scale)
        return DotSearch(
            quad?.let { q -> DotQuad(q.second.map { it.out().center }, q.second.map { it.out() }, q.first) },
            cands.map { it.out() },
        )
    }

    // ------------------------------------------------------------------ image helpers

    private fun loadLuma(frame: FrameView, step: Int, w: Int, h: Int): FloatArray {
        val g = FloatArray(w * h)
        val row = ByteArray(frame.width)
        for (y in 0 until h) for (sy in 0 until step) {
            frame.copyLumaRow(y * step + sy, 0, w * step, row, 0)
            val o = y * w
            for (x in 0 until w) {
                var s = 0
                for (sx in 0 until step) s += row[x * step + sx].toInt() and 0xFF
                g[o + x] += s.toFloat() / (step * step)
            }
        }
        return g
    }

    /** In-place [1 2 1]² blur (sensor noise and JPEG blocks). */
    private fun smooth121(g: FloatArray, w: Int, h: Int) {
        val t = FloatArray(g.size)
        for (y in 0 until h) {
            val o = y * w
            for (x in 0 until w) {
                val l = g[o + max(0, x - 1)]; val r = g[o + min(w - 1, x + 1)]
                t[o + x] = (l + 2 * g[o + x] + r) / 4
            }
        }
        for (y in 0 until h) {
            val u = max(0, y - 1) * w; val d = min(h - 1, y + 1) * w; val o = y * w
            for (x in 0 until w) g[o + x] = (t[u + x] + 2 * t[o + x] + t[d + x]) / 4
        }
    }

    /** ratio = 1 − g / closing(g) quantised to 0..255. */
    private fun ratioMap(g: FloatArray, w: Int, h: Int, win: Int): ByteArray {
        val mx = filter2d(g, w, h, win, true)
        val bg = filter2d(mx, w, h, win, false)
        val out = ByteArray(g.size)
        for (i in g.indices) {
            val r = 1f - g[i] / max(bg[i], 1f)
            out[i] = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
        }
        return out
    }

    private fun filter2d(src: FloatArray, w: Int, h: Int, win: Int, isMax: Boolean): FloatArray {
        val tmp = FloatArray(src.size)
        val line = FloatArray(max(w, h)); val res = FloatArray(max(w, h))
        for (y in 0 until h) {
            System.arraycopy(src, y * w, line, 0, w)
            filter1d(line, w, win, isMax, res)
            System.arraycopy(res, 0, tmp, y * w, w)
        }
        val out = FloatArray(src.size)
        for (x in 0 until w) {
            for (y in 0 until h) line[y] = tmp[y * w + x]
            filter1d(line, h, win, isMax, res)
            for (y in 0 until h) out[y * w + x] = res[y]
        }
        return out
    }

    /** Van Herk / Gil–Werman running max (or min) over a centred window, O(1) per sample. */
    private fun filter1d(a: FloatArray, n: Int, win: Int, isMax: Boolean, out: FloatArray) {
        val k = win / 2
        val pad = n + 2 * k
        val m = (pad + win - 1) / win * win
        val ext = FloatArray(m); val fwd = FloatArray(m); val bwd = FloatArray(m)
        val fill = if (isMax) Float.NEGATIVE_INFINITY else Float.POSITIVE_INFINITY
        for (i in 0 until m) ext[i] = if (i - k in 0 until n) a[i - k] else fill
        fun pick(p: Float, q: Float) = if (isMax) max(p, q) else min(p, q)
        for (i in 0 until m) fwd[i] = if (i % win == 0) ext[i] else pick(fwd[i - 1], ext[i])
        for (i in m - 1 downTo 0) bwd[i] = if (i % win == win - 1 || i == m - 1) ext[i] else pick(bwd[i + 1], ext[i])
        for (i in 0 until n) {
            val lo = i; val hi = i + win - 1 // window over ext covering a[i-k .. i+k]
            out[i] = if (hi < m) pick(bwd[lo], fwd[hi]) else bwd[lo]
        }
    }

    private fun robustSigma(map: ByteArray): Double {
        val hist = IntArray(256)
        for (b in map) hist[b.toInt() and 0xFF]++
        fun quantile(q: Double, hh: IntArray): Int {
            val target = (map.size * q).toLong(); var acc = 0L
            for (i in 0..255) { acc += hh[i]; if (acc > target) return i }
            return 255
        }
        val med = quantile(0.5, hist)
        val dev = IntArray(256)
        for (i in 0..255) dev[abs(i - med)] += hist[i]
        return 1.4826 * quantile(0.5, dev) / 255.0 + 1e-3
    }

    // ------------------------------------------------------------------ blobs

    private class Blob(val cx: Double, val cy: Double, val r: Double, val area: Double, val peak: Double, val scale: Int, val paper: Double)

    private fun blobs(g: FloatArray, map: ByteArray, w: Int, h: Int, win: Int, seed: Double, grow: Double, sigma: Double): List<Blob> {
        val g8 = (grow * 255).toInt()
        val seen = BooleanArray(map.size)
        val stack = IntArray(map.size)
        val members = IntArray(map.size)
        val out = ArrayList<Blob>()
        for (start in map.indices) {
            if (seen[start] || (map[start].toInt() and 0xFF) <= g8) continue
            var sp = 0; stack[sp++] = start; seen[start] = true
            var n = 0; var peak = 0; var tooBig = false
            var minX = w; var maxX = 0; var minY = h; var maxY = 0
            while (sp > 0) {
                val p = stack[--sp]; val x = p % w; val y = p / w
                members[n++] = p
                val v = map[p].toInt() and 0xFF
                if (v > peak) peak = v
                if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
                if (maxX - minX > 2 * win || maxY - minY > 2 * win) tooBig = true
                if (x > 0) push(map, seen, p - 1, g8)?.let { stack[sp++] = it }
                if (x < w - 1) push(map, seen, p + 1, g8)?.let { stack[sp++] = it }
                if (y > 0) push(map, seen, p - w, g8)?.let { stack[sp++] = it }
                if (y < h - 1) push(map, seen, p + w, g8)?.let { stack[sp++] = it }
                if (x > 0 && y > 0) push(map, seen, p - w - 1, g8)?.let { stack[sp++] = it }
                if (x < w - 1 && y > 0) push(map, seen, p - w + 1, g8)?.let { stack[sp++] = it }
                if (x > 0 && y < h - 1) push(map, seen, p + w - 1, g8)?.let { stack[sp++] = it }
                if (x < w - 1 && y < h - 1) push(map, seen, p + w + 1, g8)?.let { stack[sp++] = it }
            }
            if (tooBig || n < 4 || peak / 255.0 < seed) continue
            // Shape from the core (≥ half the peak): noise and blur fray the low-threshold outline, not the core.
            val half = max(g8, peak / 2)
            var area = 0; var sw = 0.0; var sx = 0.0; var sy = 0.0
            minX = w; maxX = 0; minY = h; maxY = 0
            for (k in 0 until n) {
                val p = members[k]; val v = map[p].toInt() and 0xFF
                if (v < half) continue
                val x = p % w; val y = p / w
                area++; sw += v; sx += v.toDouble() * x; sy += v.toDouble() * y
                if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
            }
            if (area < 3) continue
            val bw = maxX - minX + 1; val bh = maxY - minY + 1
            val d = max(bw, bh)
            if (d < win * 0.25 || d > win * 0.7) continue           // handled at the scale that fits it
            if (max(bw, bh) > (if (d <= 8) 3.5 else 2.6) * min(bw, bh)) continue   // thin: rings, lines, edges
            if (area.toDouble() / (bw * bh) < 0.45) continue
            val cx = sx / sw; val cy = sy / sw; val r = d / 2.0
            if (cx < 3 * r + 4 || cy < 3 * r + 4 || cx > w - 3 * r - 4 || cy > h - 3 * r - 4) continue
            val ringLimit = max(max(g8, (5 * sigma * 255).toInt()), min((0.12 * 255).toInt(), (0.35 * peak).toInt()))
            val paper = paperAround(g, map, w, cx, cy, r, ringLimit) ?: continue
            out += Blob(cx, cy, r, area.toDouble(), peak / 255.0, win, paper)
        }
        return out
    }

    private fun push(map: ByteArray, seen: BooleanArray, q: Int, g8: Int): Int? {
        if (seen[q] || (map[q].toInt() and 0xFF) <= g8) return null
        seen[q] = true
        return q
    }

    /** The ring 1.6r…3r around the blob is paper (its 90th percentile is not dark); returns the paper's median luma. */
    private fun paperAround(g: FloatArray, map: ByteArray, w: Int, cx: Double, cy: Double, r: Double, limit: Int): Double? {
        val rIn = 1.6 * r + 1; val rOut = 3 * r + 2
        val vals = ArrayList<Int>(); val lum = ArrayList<Float>()
        val y0 = (cy - rOut).toInt(); val y1 = (cy + rOut).toInt(); val x0 = (cx - rOut).toInt(); val x1 = (cx + rOut).toInt()
        for (y in y0..y1) for (x in x0..x1) {
            val d = hypot(x - cx, y - cy)
            if (d > rIn && d < rOut) { vals += map[y * w + x].toInt() and 0xFF; lum += g[y * w + x] }
        }
        if (vals.size < 8) return null
        vals.sort()
        if (vals[(vals.size * 0.9).toInt().coerceAtMost(vals.size - 1)] > limit) return null
        lum.sort()
        return lum[lum.size / 2].toDouble()
    }

    // ------------------------------------------------------------------ quadruple

    private fun bestQuad(c: List<Blob>, maps: Map<Int, ByteArray>, w: Int, grow: Double): Pair<Double, List<Blob>>? {
        var best: Pair<Double, List<Blob>>? = null
        val n = c.size
        val idx = IntArray(4)
        for (a in 0 until n) for (b in a + 1 until n) for (cc in b + 1 until n) for (d in cc + 1 until n) {
            idx[0] = a; idx[1] = b; idx[2] = cc; idx[3] = d
            val q = idx.map { c[it] }
            val areaRatio = q.maxOf { it.area } / q.minOf { it.area }
            if (areaRatio > 8) continue
            val darkRatio = q.maxOf { it.peak } / q.minOf { it.peak }
            if (darkRatio > 2.5) continue
            val mx = q.sumOf { it.cx } / 4; val my = q.sumOf { it.cy } / 4
            val o = q.sortedBy { atan2(it.cy - my, it.cx - mx) }
            if (!convex(o)) continue
            val sides = DoubleArray(4) { i -> hypot(o[(i + 1) % 4].cx - o[i].cx, o[(i + 1) % 4].cy - o[i].cy) }
            val dMax = q.maxOf { it.r } * 2
            if (sides.min() < max(30.0, 6 * dMax)) continue
            val r1 = max(sides[0], sides[2]) / min(sides[0], sides[2])
            val r2 = max(sides[1], sides[3]) / min(sides[1], sides[3])
            if (r1 > 1.8 || r2 > 1.8) continue
            var cosMax = 0.0
            for (i in 0 until 4) {
                val p = o[i]; val pa = o[(i + 3) % 4]; val pb = o[(i + 1) % 4]
                val ax = pa.cx - p.cx; val ay = pa.cy - p.cy; val bx = pb.cx - p.cx; val by = pb.cy - p.cy
                cosMax = max(cosMax, abs(ax * bx + ay * by) / (hypot(ax, ay) * hypot(bx, by)))
            }
            if (cosMax > 0.6) continue
            val bad = darkSideFraction(o, maps.getValue(q.maxOf { it.scale }), w, max(grow, 0.5 * q.minOf { it.peak }))
            if (bad > 0.12) continue
            val area = polygonArea(o)
            // Drawn dots and printed markers are clearly dark; faint specks (wall texture, floor) are not. Size breaks ties.
            val darkMean = q.sumOf { it.peak } / 4
            // Same sheet → similar paper brightness around the dots (a shadow may halve it; a door frame is darker still).
            val paperRatio = q.maxOf { it.paper } / max(1.0, q.minOf { it.paper })
            val score = 3 * ln(darkMean) - 1.5 * ln(paperRatio) + 0.25 * ln(area) - 4 * bad - ln(darkRatio) - 0.5 * ln(areaRatio) - 2 * (r1 - 1) - 2 * (r2 - 1) - 2 * cosMax
            if (best == null || score > best.first) best = score to o
        }
        return best
    }

    private fun convex(o: List<Blob>): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val a = o[i]; val b = o[(i + 1) % 4]; val c = o[(i + 2) % 4]
            val cr = (b.cx - a.cx) * (c.cy - b.cy) - (b.cy - a.cy) * (c.cx - b.cx)
            val s = if (cr > 0) 1 else if (cr < 0) -1 else 0
            if (s == 0 || (sign != 0 && s != sign)) return false
            sign = s
        }
        return true
    }

    /** Fraction of samples along the four sides (outside the dots) that are dark: a side over a door frame fails. */
    private fun darkSideFraction(o: List<Blob>, map: ByteArray, w: Int, limit: Double): Double {
        val lim = (limit * 255).toInt()
        var bad = 0; var tot = 0
        for (i in 0 until 4) {
            val a = o[i]; val b = o[(i + 1) % 4]
            val len = hypot(b.cx - a.cx, b.cy - a.cy)
            val n = max(8, (len / 2).toInt())
            for (k in 0..n) {
                val t = k.toDouble() / n
                val x = a.cx + (b.cx - a.cx) * t; val y = a.cy + (b.cy - a.cy) * t
                if (t * len < 2 * a.r + 2 || (1 - t) * len < 2 * b.r + 2) continue
                tot++
                if ((map[y.toInt() * w + x.toInt()].toInt() and 0xFF) > lim) bad++
            }
        }
        return if (tot == 0) 1.0 else bad.toDouble() / tot
    }

    private fun polygonArea(o: List<Blob>): Double {
        var s = 0.0
        for (i in 0 until 4) { val a = o[i]; val b = o[(i + 1) % 4]; s += a.cx * b.cy - b.cx * a.cy }
        return abs(s) / 2
    }
}
