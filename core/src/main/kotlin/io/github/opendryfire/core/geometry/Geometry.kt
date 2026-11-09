// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.geometry

import io.github.opendryfire.core.common.Vec2
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan
import kotlin.math.sqrt

object LinearSolver {
    /** Solves a·x = b with Gaussian elimination and partial pivoting. Throws on (near) singular matrices. */
    fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = b.size
        require(a.size == n && a.all { it.size == n })
        val m = Array(n) { r -> DoubleArray(n + 1).also { row -> a[r].copyInto(row); row[n] = b[r] } }
        for (col in 0 until n) {
            var pivot = col
            for (r in col + 1 until n) if (abs(m[r][col]) > abs(m[pivot][col])) pivot = r
            if (abs(m[pivot][col]) < 1e-12) throw IllegalArgumentException("Singular system")
            val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
            for (r in 0 until n) {
                if (r == col) continue
                val f = m[r][col] / m[col][col]
                if (f == 0.0) continue
                for (c in col..n) m[r][c] -= f * m[col][c]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }
}

/** Projective transform. h is row-major 3x3. */
class Homography(h: DoubleArray) {
    val h: DoubleArray = h.copyOf()

    init {
        require(h.size == 9)
    }

    fun map(p: Vec2): Vec2 {
        val w = h[6] * p.x + h[7] * p.y + h[8]
        return Vec2((h[0] * p.x + h[1] * p.y + h[2]) / w, (h[3] * p.x + h[4] * p.y + h[5]) / w)
    }

    fun inverse(): Homography {
        val a = h
        val det = a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * a[7] - a[4] * a[6])
        require(abs(det) > 1e-15) { "Homography not invertible" }
        val inv = doubleArrayOf(
            a[4] * a[8] - a[5] * a[7], a[2] * a[7] - a[1] * a[8], a[1] * a[5] - a[2] * a[4],
            a[5] * a[6] - a[3] * a[8], a[0] * a[8] - a[2] * a[6], a[2] * a[3] - a[0] * a[5],
            a[3] * a[7] - a[4] * a[6], a[1] * a[6] - a[0] * a[7], a[0] * a[4] - a[1] * a[3],
        ).map { it / det }.toDoubleArray()
        return Homography(inv).normalized()
    }

    fun normalized(): Homography = if (abs(h[8]) > 1e-15) Homography(DoubleArray(9) { h[it] / h[8] }) else this

    /** 2x2 Jacobian [dx'/dx, dx'/dy, dy'/dx, dy'/dy] at p. */
    fun jacobianAt(p: Vec2): DoubleArray {
        val w = h[6] * p.x + h[7] * p.y + h[8]
        val u = h[0] * p.x + h[1] * p.y + h[2]
        val v = h[3] * p.x + h[4] * p.y + h[5]
        val w2 = w * w
        return doubleArrayOf(
            (h[0] * w - u * h[6]) / w2, (h[1] * w - u * h[7]) / w2,
            (h[3] * w - v * h[6]) / w2, (h[4] * w - v * h[7]) / w2,
        )
    }

    companion object {
        /** Exact homography from 4 point pairs (normalized DLT). */
        fun fromCorrespondences(src: List<Vec2>, dst: List<Vec2>): Homography {
            require(src.size == 4 && dst.size == 4) { "Exactly 4 point pairs are required" }
            val (ts, sn) = normalize(src)
            val (td, dn) = normalize(dst)
            val a = Array(8) { DoubleArray(8) }
            val b = DoubleArray(8)
            for (i in 0 until 4) {
                val (x, y) = sn[i]
                val (u, v) = dn[i]
                a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -x * u, -y * u); b[2 * i] = u
                a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -x * v, -y * v); b[2 * i + 1] = v
            }
            val sol = LinearSolver.solve(a, b)
            val hn = DoubleArray(9) { if (it < 8) sol[it] else 1.0 }
            return Homography(mul(inv3(td), mul(hn, ts))).normalized()
        }

        private fun normalize(pts: List<Vec2>): Pair<DoubleArray, List<Pair<Double, Double>>> {
            val cx = pts.sumOf { it.x } / pts.size
            val cy = pts.sumOf { it.y } / pts.size
            val mean = pts.sumOf { Vec2(it.x - cx, it.y - cy).length() } / pts.size
            val s = if (mean > 1e-12) sqrt(2.0) / mean else 1.0
            val t = doubleArrayOf(s, 0.0, -s * cx, 0.0, s, -s * cy, 0.0, 0.0, 1.0)
            return t to pts.map { (it.x - cx) * s to (it.y - cy) * s }
        }

        private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i ->
            val r = i / 3; val c = i % 3
            a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
        }

        private fun inv3(a: DoubleArray) = Homography(a).inverse().h
    }
}

private operator fun Pair<Double, Double>.component1() = first
private operator fun Pair<Double, Double>.component2() = second

data class GroupStatistics(
    val count: Int,
    val center: Vec2,
    val extremeSpread: Double,
    val meanRadius: Double,
    val sdX: Double,
    val sdY: Double,
    val offsetFromAim: Vec2,
)

object GroupStats {
    /** Group statistics for real-target mm points. Returns null for fewer than 2 points. */
    fun of(points: List<Vec2>, aim: Vec2 = Vec2.ZERO): GroupStatistics? {
        if (points.size < 2) return null
        val n = points.size.toDouble()
        val c = Vec2(points.sumOf { it.x } / n, points.sumOf { it.y } / n)
        var es = 0.0
        for (i in points.indices) for (j in i + 1 until points.size) es = maxOf(es, points[i].distanceTo(points[j]))
        val mr = points.sumOf { it.distanceTo(c) } / n
        val sdX = sqrt(points.sumOf { (it.x - c.x) * (it.x - c.x) } / (n - 1))
        val sdY = sqrt(points.sumOf { (it.y - c.y) * (it.y - c.y) } / (n - 1))
        return GroupStatistics(points.size, c, es, mr, sdX, sdY, c - aim)
    }
}

object AngleMath {
    fun mmToRad(mm: Double, distanceM: Double): Double = atan(mm / (distanceM * 1000.0))
    fun radToMoa(rad: Double): Double = rad * 60.0 * 180.0 / Math.PI
    fun radToMil(rad: Double): Double = rad * 1000.0
}

/** Setup quality check after registration (T10). */
data class SetupQuality(
    val pxPerMm: Double,
    val viewAngleDeg: Double,
    val targetFrameFraction: Double,
    val verdict: Verdict,
    val hints: List<Hint>,
) {
    enum class Verdict { GOOD, FAIR, POOR }
    enum class Hint { ZOOM_IN, MOVE_CLOSER, LESS_ANGLE, CENTER_TARGET }

    companion object {
        const val GOOD_PX_PER_MM = 1.0
        const val FAIR_PX_PER_MM = 0.5
        const val MAX_ANGLE_DEG = 50.0
        const val MIN_FRAME_FRACTION = 0.05

        /**
         * @param sheetToImage maps sheet mm → image px.
         * @param regionSheetMm the 4 corners (sheet mm) of the area that matters (target artwork or sheet).
         */
        fun evaluate(sheetToImage: Homography, regionSheetMm: List<Vec2>, frameW: Int, frameH: Int): SetupQuality {
            val center = Vec2(regionSheetMm.sumOf { it.x } / regionSheetMm.size, regionSheetMm.sumOf { it.y } / regionSheetMm.size)
            val j = sheetToImage.jacobianAt(center)
            // singular values of 2x2 J
            val a = j[0]; val b = j[1]; val c = j[2]; val d = j[3]
            val s1 = a * a + b * b + c * c + d * d
            val s2 = sqrt(maxOf(0.0, (a * a + b * b - c * c - d * d).let { it * it } + 4 * (a * c + b * d).let { it * it }))
            val sMax = sqrt((s1 + s2) / 2)
            val sMin = sqrt(maxOf(0.0, (s1 - s2) / 2))
            val angle = if (sMax > 0) Math.toDegrees(acos((sMin / sMax).coerceIn(0.0, 1.0))) else 90.0
            val img = regionSheetMm.map { sheetToImage.map(it) }
            var area2 = 0.0
            for (i in img.indices) { val p = img[i]; val q = img[(i + 1) % img.size]; area2 += p.x * q.y - q.x * p.y }
            val fraction = abs(area2) / 2 / (frameW.toDouble() * frameH)
            val imgCenter = sheetToImage.map(center)
            val off = Vec2(imgCenter.x - frameW / 2.0, imgCenter.y - frameH / 2.0).length() / Vec2(frameW.toDouble(), frameH.toDouble()).length()
            val hints = buildList {
                if (sMin < GOOD_PX_PER_MM) add(if (fraction < MIN_FRAME_FRACTION) Hint.ZOOM_IN else Hint.MOVE_CLOSER)
                if (angle > MAX_ANGLE_DEG) add(Hint.LESS_ANGLE)
                if (off > 0.35) add(Hint.CENTER_TARGET)
                if (fraction < MIN_FRAME_FRACTION && Hint.ZOOM_IN !in this) add(Hint.ZOOM_IN)
            }
            val verdict = when {
                sMin < FAIR_PX_PER_MM -> Verdict.POOR
                sMin < GOOD_PX_PER_MM || angle > MAX_ANGLE_DEG -> Verdict.FAIR
                else -> Verdict.GOOD
            }
            return SetupQuality(sMin, angle, fraction, verdict, hints)
        }
    }
}
