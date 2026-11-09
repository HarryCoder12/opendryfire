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
    data class Moved(val maxShiftPx: Double) : MovementStatus
    data object Occluded : MovementStatus
}

class MovementMonitor(private val ref: MovementReference, private val searchPx: Int = 6, private val maxShiftPx: Double = 2.0) {
    private val p = ref.patchSize
    private val win = ByteArray((p + 2 * searchPx) * (p + 2 * searchPx))

    /** Best NCC and shift for each reference point. */
    fun measure(frame: FrameView): List<Pair<Double, Vec2>> = ref.points.mapIndexed { idx, pt ->
        val ws = p + 2 * searchPx
        val x0 = (pt.x.toInt() - p / 2).coerceIn(0, frame.width - p)
        val y0 = (pt.y.toInt() - p / 2).coerceIn(0, frame.height - p)
        val wx0 = (x0 - searchPx).coerceIn(0, frame.width - ws)
        val wy0 = (y0 - searchPx).coerceIn(0, frame.height - ws)
        for (y in 0 until ws) frame.copyLumaRow(wy0 + y, wx0, ws, win, y * ws)
        val patch = ref.patches[idx]
        var mp = 0.0
        for (b in patch) mp += (b.toInt() and 0xFF)
        mp /= patch.size
        var vp = 0.0
        for (b in patch) { val d = (b.toInt() and 0xFF) - mp; vp += d * d }
        var bestNcc = -1.0; var bestShift = Vec2.ZERO
        for (sy in 0..(ws - p)) for (sx in 0..(ws - p)) {
            var mw = 0.0
            for (y in 0 until p) for (x in 0 until p) mw += (win[(sy + y) * ws + sx + x].toInt() and 0xFF)
            mw /= (p * p)
            var cov = 0.0; var vw = 0.0
            for (y in 0 until p) for (x in 0 until p) {
                val a = (patch[y * p + x].toInt() and 0xFF) - mp
                val b = (win[(sy + y) * ws + sx + x].toInt() and 0xFF) - mw
                cov += a * b; vw += b * b
            }
            val ncc = if (vp > 1 && vw > 1) cov / sqrt(vp * vw) else if (vp <= 1 && vw <= 1) 1.0 else 0.0
            val shift = Vec2((wx0 + sx - x0).toDouble(), (wy0 + sy - y0).toDouble())
            // Prefer the smallest shift among (near) equal matches.
            if (ncc > bestNcc + 1e-6 || (ncc > bestNcc - 1e-6 && shift.length() < bestShift.length())) { bestNcc = maxOf(ncc, bestNcc); bestShift = shift }
        }
        bestNcc to bestShift
    }

    fun check(frame: FrameView): MovementStatus {
        val m = measure(frame)
        val low = m.count { it.first < 0.6 }
        if (low >= 2) return MovementStatus.Moved(Double.NaN)
        val maxShift = m.filter { it.first >= 0.6 }.maxOfOrNull { it.second.length() } ?: 0.0
        if (maxShift > maxShiftPx) return MovementStatus.Moved(maxShift)
        if (low == 1) return MovementStatus.Occluded
        return MovementStatus.Stable
    }

    @Suppress("unused")
    private fun near(a: Double, b: Double) = abs(a - b) < 1e-9
}
