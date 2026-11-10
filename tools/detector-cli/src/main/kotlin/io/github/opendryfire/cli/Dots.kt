// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.cli

import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.detect.ArrayFrame
import io.github.opendryfire.core.detect.AutoRegistration
import io.github.opendryfire.core.geometry.Homography
import io.github.opendryfire.core.detect.DotFinder
import io.github.opendryfire.core.detect.FrameMeta
import java.awt.Image
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/** Grey image as 0..255 floats. */
private class Gray(val w: Int, val h: Int, val px: FloatArray) {
    fun frame(): ArrayFrame {
        val y = ByteArray(w * h) { px[it].coerceIn(0f, 255f).toInt().toByte() }
        return ArrayFrame(w, h, y, ByteArray(((w + 1) / 2) * ((h + 1) / 2)) { 128.toByte() }, FrameMeta(0, 0, 0, 0, sensorRows = h))
    }
    fun map(f: (Int, Int, Float) -> Float) = Gray(w, h, FloatArray(px.size) { f(it % w, it / w, px[it]) })
}

/** Loads a photo and scales it like the camera stream: longest side 1920 px (area averaging). */
private fun loadStream(file: File, longSide: Int = 1920): Pair<Gray, Double> {
    val src = ImageIO.read(file) ?: error("cannot read $file")
    val s = min(1.0, longSide.toDouble() / max(src.width, src.height))
    val w = (src.width * s).toInt(); val h = (src.height * s).toInt()
    val img = if (s < 1) BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also {
        it.graphics.drawImage(src.getScaledInstance(w, h, Image.SCALE_AREA_AVERAGING), 0, 0, null)
    } else src
    val px = FloatArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        val c = img.getRGB(x, y)
        px[y * w + x] = (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255))
    }
    return Gray(w, h, px) to s
}

private fun readTruth(file: File): Map<String, List<Vec2>> = file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { l ->
    val parts = l.trim().split(Regex("\\s+"))
    parts[0] to parts.drop(1).map { p -> p.split(",").let { Vec2(it[0].toDouble(), it[1].toDouble()) } }
}

private fun angular(p: List<Vec2>): List<Vec2> {
    val cx = p.sumOf { it.x } / p.size; val cy = p.sumOf { it.y } / p.size
    return p.sortedBy { atan2(it.y - cy, it.x - cx) }
}

/** Max point error after the best cyclic alignment, or null if nothing was found. */
private fun error(found: List<Vec2>?, truth: List<Vec2>): Double? {
    found ?: return null
    val a = angular(found); val t = angular(truth)
    return (0 until 4).minOf { k -> (0 until 4).maxOf { i -> hypot(a[(i + k) % 4].x - t[i].x, a[(i + k) % 4].y - t[i].y) } }
}

/** `dots <image…>`: prints the dot quad and candidates found in each photo. */
fun dots(files: List<File>) {
    for (f in files) {
        val (g, s) = loadStream(f)
        val t0 = System.nanoTime()
        val frame = g.frame()
        val r = DotFinder.find(frame)
        val ms = (System.nanoTime() - t0) / 1e6
        val q = r.quad?.points?.joinToString(" ") { "%.0f,%.0f".format(it.x / s, it.y / s) } ?: "NONE"
        // Bull between the dots, as the app does it (frame upright, A4 with dots 2 cm in).
        val aim = r.quad?.let { quad ->
            val o = AutoRegistration.order(quad.points) { it }
            val (w, h) = AutoRegistration.orient(o, 170.0, 257.0)
            val toImg = Homography.fromCorrespondences(listOf(Vec2(0.0, 0.0), Vec2(w, 0.0), Vec2(w, h), Vec2(0.0, h)), o)
            AutoRegistration.findAim(frame, toImg, w, h)?.let { a -> val p = toImg.map(a); "bull %.0f,%.0f px (%.0f,%.0f mm)".format(p.x / s, p.y / s, a.x, a.y) } ?: "no bull"
        } ?: ""
        println("${f.name}: $q  $aim  (${r.candidates.size} candidates, %.0f ms)".format(ms))
        if (System.getenv("ODF_DEBUG") != null) r.candidates.forEach { c ->
            println("   cand %.0f,%.0f r=%.1f area=%.0f dark=%.2f scale=%d".format(c.center.x / s, c.center.y / s, c.radiusPx, c.areaPx, c.darkness, c.scale))
        }
    }
}

/**
 * `dotsbench <dir> <truth.txt>`: each photo plus harder variants (dim + noise, tone curves, hard and soft shadows
 * across the target, a side lamp, blur, heavy JPEG, a lower-resolution stream, landscape rotation).
 */
fun dotsBench(dir: File, truthFile: File) {
    val truth = readTruth(truthFile)
    var ok = 0; var total = 0
    for ((name, tFull) in truth) {
        val (g, s) = loadStream(File(dir, name))
        val t = tFull.map { Vec2(it.x * s, it.y * s) }
        val cx = t.sumOf { it.x } / 4; val cy = t.sumOf { it.y } / 4
        val size = t.maxOf { it.x } - t.minOf { it.x }
        val rnd = Random(name.hashCode())
        val variants = linkedMapOf<String, Pair<Gray, (Vec2) -> Vec2>>()
        val id: (Vec2) -> Vec2 = { it }
        variants["clean"] = g to id
        variants["dim+noise"] = g.map { _, _, v -> v * 0.35f + (rnd.nextFloat() + rnd.nextFloat() + rnd.nextFloat() - 1.5f) * 6f } to id
        variants["gamma0.5"] = g.map { _, _, v -> 255f * (v / 255f).pow(0.5f) } to id
        variants["gamma2"] = g.map { _, _, v -> 255f * (v / 255f).pow(2f) } to id
        variants["hard-shadow"] = g.map { x, y, v -> if ((x - cx) * 0.8 + (y - cy) * 0.6 > 0) v * 0.45f else v } to id
        variants["hard-shadow2"] = g.map { x, y, v -> if ((x - cx) * 0.3 - (y - cy) * 0.95 > size * 0.15) v * 0.4f else v } to id
        variants["soft-shadow"] = g.map { x, y, v ->
            val d2 = (x - t[0].x).pow(2) + (y - t[0].y).pow(2)
            (v * (1 - 0.6 * exp(-d2 / (2 * (size * 0.6).pow(2))))).toFloat()
        } to id
        variants["side-lamp"] = g.map { x, _, v -> (v * (0.25 + 0.75 * ((x - cx + size * 2) / (size * 4)).coerceIn(0.0, 1.0))).toFloat() } to id
        variants["blur"] = blur(g, 2.0) to id
        variants["jpeg30"] = jpeg(g, 0.3f) to id
        variants["half-res"] = half(g) to { p: Vec2 -> Vec2(p.x * 2, p.y * 2) }
        variants["rot90"] = rot90(g) to { p: Vec2 -> Vec2(p.y, g.h - 1 - p.x) }
        val res = StringBuilder(name.takeLast(8)).append(':')
        for ((vn, pair) in variants) {
            val (img, back) = pair
            val found = DotFinder.find(img.frame())
            val q = found.quad?.points?.map(back)
            val e = error(q, t)
            val pass = e != null && e < 0.04 * size
            total++; if (pass) ok++
            if (!pass) res.append(" $vn=").append(if (e == null) "NONE" else "WRONG(%.0f)".format(e))
            if (!pass && System.getenv("ODF_DEBUG") != null) {
                println("  [$vn] truth ${t.joinToString(" ") { "%.0f,%.0f".format(it.x, it.y) }} found ${q?.joinToString(" ") { "%.0f,%.0f".format(it.x, it.y) }}")
                found.candidates.take(12).forEach { c -> val p = back(c.center); println("     cand %.0f,%.0f r=%.1f dark=%.2f scale=%d".format(p.x, p.y, c.radiusPx, c.darkness, c.scale)) }
            }
        }
        println(res)
    }
    println("passed $ok / $total")
}

private fun blur(g: Gray, sigma: Double): Gray {
    val r = (3 * sigma).toInt()
    val k = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }.let { a -> val s = a.sum(); DoubleArray(a.size) { a[it] / s } }
    val t = FloatArray(g.px.size); val o = FloatArray(g.px.size)
    for (y in 0 until g.h) for (x in 0 until g.w) { var s = 0.0; for (i in -r..r) s += k[i + r] * g.px[y * g.w + (x + i).coerceIn(0, g.w - 1)]; t[y * g.w + x] = s.toFloat() }
    for (y in 0 until g.h) for (x in 0 until g.w) { var s = 0.0; for (i in -r..r) s += k[i + r] * t[(y + i).coerceIn(0, g.h - 1) * g.w + x]; o[y * g.w + x] = s.toFloat() }
    return Gray(g.w, g.h, o)
}

private fun jpeg(g: Gray, quality: Float): Gray {
    val img = BufferedImage(g.w, g.h, BufferedImage.TYPE_BYTE_GRAY)
    for (y in 0 until g.h) for (x in 0 until g.w) img.raster.setSample(x, y, 0, g.px[y * g.w + x].coerceIn(0f, 255f).toInt())
    val bos = ByteArrayOutputStream()
    val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
    writer.output = ImageIO.createImageOutputStream(bos)
    val p = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = quality }
    writer.write(null, IIOImage(img, null, null), p); writer.dispose()
    val back = ImageIO.read(ByteArrayInputStream(bos.toByteArray()))
    return Gray(g.w, g.h, FloatArray(g.w * g.h) { (back.raster.getSample(it % g.w, it / g.w, 0)).toFloat() })
}

private fun half(g: Gray): Gray {
    val w = g.w / 2; val h = g.h / 2
    return Gray(w, h, FloatArray(w * h) { i ->
        val x = (i % w) * 2; val y = (i / w) * 2
        (g.px[y * g.w + x] + g.px[y * g.w + x + 1] + g.px[(y + 1) * g.w + x] + g.px[(y + 1) * g.w + x + 1]) / 4
    })
}

/** Rotates 90° clockwise: new (x', y') = (h − 1 − y, x). */
private fun rot90(g: Gray): Gray {
    val w = g.h; val h = g.w
    return Gray(w, h, FloatArray(w * h) { i -> val x = i % w; val y = i / w; g.px[(g.h - 1 - x) * g.w + y] })
}

