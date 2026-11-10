// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.detect

import io.github.opendryfire.core.common.Vec2
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

private class Window(val buf: ByteArray, val w: Int, val h: Int, val ox: Int, val oy: Int)

private fun lumaWindow(frame: FrameView, cx: Int, cy: Int, r: Int): Window? {
    val x0 = (cx - r).coerceAtLeast(0); val x1 = (cx + r).coerceAtMost(frame.width - 1)
    val y0 = (cy - r).coerceAtLeast(0); val y1 = (cy + r).coerceAtMost(frame.height - 1)
    if (x1 <= x0 || y1 <= y0) return null
    val w = x1 - x0 + 1; val h = y1 - y0 + 1
    val buf = ByteArray(w * h)
    for (y in 0 until h) frame.copyLumaRow(y0 + y, x0, w, buf, y * w)
    return Window(buf, w, h, x0, y0)
}

/** Otsu threshold over 8-bit values. */
internal fun otsu(buf: ByteArray): Int {
    val hist = IntArray(256)
    for (b in buf) hist[b.toInt() and 0xFF]++
    val total = buf.size
    var sumAll = 0.0
    for (i in 0..255) sumAll += i * hist[i].toDouble()
    var sumB = 0.0; var wB = 0; var best = 0.0; var thr = 128
    for (t in 0..255) {
        wB += hist[t]; if (wB == 0) continue
        val wF = total - wB; if (wF == 0) break
        sumB += t * hist[t].toDouble()
        val mB = sumB / wB; val mF = (sumAll - sumB) / wF
        val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
        if (between > best) { best = between; thr = t }
    }
    return thr
}

enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_RIGHT, BOTTOM_LEFT }

/** Semi-automatic registration helpers (IMPLEMENTATION_PLAN §7). */
object MarkerSnapper {
    private const val MIN_CONTRAST = 30

    /** Centroid (hole-filled) of the dark square nearest to [tap], or null if nothing marker-like is found. */
    fun snapMarker(frame: FrameView, tap: Vec2, searchRadiusPx: Int = 30): Vec2? {
        val win = lumaWindow(frame, tap.x.toInt(), tap.y.toInt(), searchRadiusPx) ?: return null
        val buf = win.buf; val w = win.w; val h = win.h; val ox = win.ox; val oy = win.oy
        val thr = otsu(buf)
        val dark = BooleanArray(w * h) { (buf[it].toInt() and 0xFF) <= thr }
        val meanDark = buf.indices.filter { dark[it] }.map { buf[it].toInt() and 0xFF }.average()
        val meanBright = buf.indices.filter { !dark[it] }.map { buf[it].toInt() and 0xFF }.average()
        if (meanDark.isNaN() || meanBright.isNaN() || meanBright - meanDark < MIN_CONTRAST) return null
        val label = IntArray(w * h)
        var best: Vec2? = null; var bestDist = Double.MAX_VALUE; var lab = 0
        val tx = tap.x - ox; val ty = tap.y - oy
        for (seed in 0 until w * h) {
            if (!dark[seed] || label[seed] != 0) continue
            lab++
            val stack = ArrayDeque<Int>(); stack.add(seed); label[seed] = lab
            val rowMin = IntArray(h) { Int.MAX_VALUE }; val rowMax = IntArray(h) { -1 }
            var n = 0
            var touchesEdge = false
            while (stack.isNotEmpty()) {
                val i = stack.removeLast(); n++
                val x = i % w; val y = i / w
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) touchesEdge = true
                if (x < rowMin[y]) rowMin[y] = x; if (x > rowMax[y]) rowMax[y] = x
                for ((dx, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val ni = ny * w + nx
                    if (dark[ni] && label[ni] == 0) { label[ni] = lab; stack.add(ni) }
                }
            }
            if (n < 16 || touchesEdge) continue
            // Fill holes per row (marker's white bits) and take the centroid.
            var sx = 0.0; var sy = 0.0; var a = 0.0
            for (y in 0 until h) if (rowMax[y] >= 0) {
                val len = (rowMax[y] - rowMin[y] + 1).toDouble()
                a += len; sx += len * (rowMin[y] + rowMax[y]) / 2.0; sy += len * y
            }
            val c = Vec2(sx / a, sy / a)
            val d = hypot(c.x - tx, c.y - ty)
            if (d < bestDist) { bestDist = d; best = c }
        }
        return best?.let { Vec2(it.x + ox + 0.5, it.y + oy + 0.5) }
    }

    /** The paper corner near [tap]: the extreme bright pixel in the corner's direction. */
    fun snapCorner(frame: FrameView, tap: Vec2, corner: Corner, searchRadiusPx: Int = 30): Vec2? {
        val win = lumaWindow(frame, tap.x.toInt(), tap.y.toInt(), searchRadiusPx) ?: return null
        val buf = win.buf; val w = win.w; val h = win.h; val ox = win.ox; val oy = win.oy
        val thr = otsu(buf)
        val bright = buf.indices.filter { (buf[it].toInt() and 0xFF) > thr }
        val dark = buf.indices.filter { (buf[it].toInt() and 0xFF) <= thr }
        if (bright.isEmpty() || dark.isEmpty()) return null
        if (bright.map { buf[it].toInt() and 0xFF }.average() - dark.map { buf[it].toInt() and 0xFF }.average() < MIN_CONTRAST) return null
        fun score(i: Int): Int { val x = i % w; val y = i / w
            return when (corner) { Corner.TOP_LEFT -> -(x + y); Corner.TOP_RIGHT -> x - y; Corner.BOTTOM_RIGHT -> x + y; Corner.BOTTOM_LEFT -> y - x } }
        val top = bright.sortedByDescending { score(it) }.take(5)
        val x = top.map { it % w }.average(); val y = top.map { it / w }.average()
        return Vec2(x + ox + 0.5, y + oy + 0.5)
    }
}

/** Reference patches for movement detection (T11), stored in the setup snapshot. */
@Serializable
class MovementReference(val points: List<Vec2>, val patchSize: Int, val patches: List<ByteArray>) {
    companion object {
        const val PATCH = 32

        fun capture(frame: FrameView, points: List<Vec2>): MovementReference {
            val patches = points.map { p ->
                val buf = ByteArray(PATCH * PATCH)
                val x0 = (p.x.toInt() - PATCH / 2).coerceIn(0, frame.width - PATCH)
                val y0 = (p.y.toInt() - PATCH / 2).coerceIn(0, frame.height - PATCH)
                for (y in 0 until PATCH) frame.copyLumaRow(y0 + y, x0, PATCH, buf, y * PATCH)
                buf
            }
            return MovementReference(points, PATCH, patches)
        }
    }
}

sealed interface MovementStatus {
    data object Stable : MovementStatus
    /**
     * The picture shifted a little (phone stand sagging, table bumped lightly): [points] are where the registration
     * points are now. The session follows this instead of stopping (vid3: 6 px of drift in 37 s).
     */
    data class Drift(val points: List<Vec2>, val shiftPx: Double) : MovementStatus
    /** Moved too far to follow (or most points lost twice in a row): the target must be registered again. */
    data class Moved(val maxShiftPx: Double) : MovementStatus
    /** Too few points visible to tell (shadow edge or a hand over them); nothing changes. */
    data object Occluded : MovementStatus
}

/**
 * Follows the registration points (T11) with normalised cross-correlation of the original reference patches.
 * NCC ignores brightness and contrast changes, so a shadow covering a patch evenly does not matter. A shadow edge
 * through a patch lowers its score; such points are treated as not visible, never as moved. Small consistent
 * shifts are tracked with sub-pixel precision and reported as [MovementStatus.Drift]. Only a shift beyond the search
 * range, or most points lost on two checks in a row, is [MovementStatus.Moved].
 */
class MovementMonitor(
    private val ref: MovementReference,
    private val searchPx: Int = 10,
    private val goodNcc: Double = 0.7,
    private val lostNcc: Double = 0.5,
) {
    private val p = ref.patchSize
    private val ws = p + 2 * searchPx
    private val win = ByteArray(ws * ws)
    private val nccMap = DoubleArray((2 * searchPx + 1) * (2 * searchPx + 1))
    private val patchMean = DoubleArray(ref.patches.size)
    private val patchVar = DoubleArray(ref.patches.size)
    private var bigCount = 0

    /** Where the registration points are now (moves with [MovementStatus.Drift]). */
    var current: List<Vec2> = ref.points
        private set

    init {
        ref.patches.forEachIndexed { i, patch ->
            var m = 0.0
            for (b in patch) m += (b.toInt() and 0xFF)
            m /= patch.size
            var v = 0.0
            for (b in patch) { val d = (b.toInt() and 0xFF) - m; v += d * d }
            patchMean[i] = m; patchVar[i] = v
        }
    }

    /** Best NCC and sub-pixel shift (relative to [current]) for each point. */
    fun measure(frame: FrameView): List<Pair<Double, Vec2>> = current.mapIndexed { idx, pt -> match(frame, idx, pt) }

    private fun match(frame: FrameView, idx: Int, pt: Vec2): Pair<Double, Vec2> {
        if (frame.width < ws || frame.height < ws) return 0.0 to Vec2.ZERO
        val cx = pt.x.toInt(); val cy = pt.y.toInt()
        val wx0 = (cx - p / 2 - searchPx).coerceIn(0, frame.width - ws)
        val wy0 = (cy - p / 2 - searchPx).coerceIn(0, frame.height - ws)
        for (y in 0 until ws) frame.copyLumaRow(wy0 + y, wx0, ws, win, y * ws)
        val patch = ref.patches[idx]
        val mp = patchMean[idx]; val vp = patchVar[idx]
        val n = 2 * searchPx + 1
        var best = -2.0; var bx = 0; var by = 0
        for (sy in 0 until n) for (sx in 0 until n) {
            var sw = 0.0; var sww = 0.0; var spw = 0.0
            for (y in 0 until p) {
                val wo = (sy + y) * ws + sx; val po = y * p
                for (x in 0 until p) {
                    val w = (win[wo + x].toInt() and 0xFF).toDouble()
                    sw += w; sww += w * w; spw += ((patch[po + x].toInt() and 0xFF) - mp) * w
                }
            }
            val vw = sww - sw * sw / (p * p)
            val ncc = if (vp > 1 && vw > 1) spw / sqrt(vp * vw) else if (vp <= 1 && vw <= 1) 1.0 else 0.0
            nccMap[sy * n + sx] = ncc
            // Prefer the smallest shift among (near) equal matches.
            val d2 = (sx - searchPx) * (sx - searchPx) + (sy - searchPx) * (sy - searchPx)
            val bd2 = (bx - searchPx) * (bx - searchPx) + (by - searchPx) * (by - searchPx)
            if (ncc > best + 1e-6 || (ncc > best - 1e-6 && d2 < bd2)) { best = ncc; bx = sx; by = sy }
        }
        // Sub-pixel peak: parabola through the neighbours.
        fun sub(a: Double, b: Double, c: Double): Double { val den = a - 2 * b + c; return if (abs(den) < 1e-9) 0.0 else (0.5 * (a - c) / den).coerceIn(-0.5, 0.5) }
        val dx = if (bx in 1 until n - 1) sub(nccMap[by * n + bx - 1], best, nccMap[by * n + bx + 1]) else 0.0
        val dy = if (by in 1 until n - 1) sub(nccMap[(by - 1) * n + bx], best, nccMap[(by + 1) * n + bx]) else 0.0
        // The reference patch was cut with its top-left at floor(ref) − p/2; the point sits at the same offset in it.
        val r0 = ref.points[idx]
        val offX = r0.x - (r0.x.toInt() - p / 2); val offY = r0.y - (r0.y.toInt() - p / 2)
        val now = Vec2(wx0 + bx + dx + offX, wy0 + by + dy + offY)
        return best to (now - pt)
    }

    fun check(frame: FrameView): MovementStatus {
        val m = measure(frame)
        val good = m.indices.filter { m[it].first >= goodNcc }
        val lost = m.count { it.first < lostNcc }
        if (good.size < 2) {
            if (lost >= 3) return big(Double.NaN)
            bigCount = 0
            return MovementStatus.Occluded
        }
        val sx = good.map { m[it].second.x }.sorted(); val sy = good.map { m[it].second.y }.sorted()
        val med = Vec2(sx[sx.size / 2], sy[sy.size / 2])
        val agreeing = good.filter { (m[it].second - med).length() <= 1.5 }
        if (agreeing.size < 2) { bigCount = 0; return MovementStatus.Occluded }
        val atEdge = agreeing.any { abs(m[it].second.x) >= searchPx - 1.0 || abs(m[it].second.y) >= searchPx - 1.0 }
        if (atEdge) return big(med.length())
        bigCount = 0
        if (med.length() <= 0.75) return MovementStatus.Stable
        // Follow: measured shift for the agreeing points, the common shift for the others.
        current = current.mapIndexed { i, pt -> pt + (if (i in agreeing) m[i].second else med) }
        return MovementStatus.Drift(current, med.length())
    }

    private fun big(shift: Double): MovementStatus {
        bigCount++
        return if (bigCount >= 2) MovementStatus.Moved(shift) else MovementStatus.Occluded
    }
}
