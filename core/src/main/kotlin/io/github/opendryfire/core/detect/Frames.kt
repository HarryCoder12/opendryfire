// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.detect

/** Per-frame camera metadata. Times are ns on CLOCK_BOOTTIME (after clock sync). */
data class FrameMeta(
    val index: Long,
    val sensorTimestampNs: Long,
    val exposureNs: Long,
    val frameDurationNs: Long,
    val rollingShutterSkewNs: Long = 0,
    val iso: Int = 100,
    /** Number of rows of the image as delivered (rows over which [rollingShutterSkewNs] spreads). */
    val sensorRows: Int,
    val cropTop: Int = 0,
)

/**
 * A YUV_420 frame (sensor orientation). Implemented over android.media.Image in the app and over
 * arrays in tests, clips and simulations. Implementations must be cheap to copy rows from.
 */
interface FrameView {
    val width: Int
    val height: Int
    val meta: FrameMeta

    /** Copies [len] luma bytes of row [y] starting at column [x0]. */
    fun copyLumaRow(y: Int, x0: Int, len: Int, dst: ByteArray, dstOff: Int)

    /** Copies [lenHalf] Cr (V) bytes of half-resolution row [yHalf] starting at half column [x0Half]. */
    fun copyChromaVRow(yHalf: Int, x0Half: Int, lenHalf: Int, dst: ByteArray, dstOff: Int)
}

/** Array-backed frame: y is width×height, v is ceil(w/2)×ceil(h/2). */
class ArrayFrame(
    override val width: Int,
    override val height: Int,
    val y: ByteArray,
    val v: ByteArray,
    override val meta: FrameMeta,
) : FrameView {
    val halfWidth = (width + 1) / 2
    val halfHeight = (height + 1) / 2

    init {
        require(y.size >= width * height && v.size >= halfWidth * halfHeight)
    }

    override fun copyLumaRow(y: Int, x0: Int, len: Int, dst: ByteArray, dstOff: Int) {
        System.arraycopy(this.y, y * width + x0, dst, dstOff, len)
    }

    override fun copyChromaVRow(yHalf: Int, x0Half: Int, lenHalf: Int, dst: ByteArray, dstOff: Int) {
        System.arraycopy(v, yHalf * halfWidth + x0Half, dst, dstOff, lenHalf)
    }

    fun luma(x: Int, y: Int): Int = this.y[y * width + x].toInt() and 0xFF

    companion object {
        /** Copies any FrameView into an owned ArrayFrame (e.g. registration still). */
        fun copyOf(f: FrameView): ArrayFrame {
            val hw = (f.width + 1) / 2
            val hh = (f.height + 1) / 2
            val y = ByteArray(f.width * f.height)
            val v = ByteArray(hw * hh)
            for (r in 0 until f.height) f.copyLumaRow(r, 0, f.width, y, r * f.width)
            for (r in 0 until hh) f.copyChromaVRow(r, 0, hw, v, r * hw)
            return ArrayFrame(f.width, f.height, y, v, f.meta)
        }
    }
}

/**
 * Grey ARGB preview of a frame: every [step]-th pixel, turned clockwise by [rotation] (0/90/180/270). Runs on the
 * camera thread, so it allocates nothing per pixel.
 */
class GrayPreview(val width: Int, val height: Int, val argb: IntArray) {
    companion object {
        fun of(f: FrameView, step: Int, rotation: Int): GrayPreview {
            val sw = f.width / step; val sh = f.height / step
            val turned = rotation == 90 || rotation == 270
            val bw = if (turned) sh else sw; val bh = if (turned) sw else sh
            val px = IntArray(bw * bh)
            val row = ByteArray(f.width)
            for (sy in 0 until sh) {
                f.copyLumaRow(sy * step, 0, f.width, row, 0)
                // Where this row starts in the turned picture, and how far apart its pixels are there.
                var o: Int; val d: Int
                when (rotation) {
                    90 -> { o = sh - 1 - sy; d = bw }
                    180 -> { o = (sh - 1 - sy) * bw + sw - 1; d = -1 }
                    270 -> { o = (sw - 1) * bw + sy; d = -bw }
                    else -> { o = sy * bw; d = 1 }
                }
                var x = 0
                for (sx in 0 until sw) {
                    px[o] = (0xFF shl 24) or ((row[x].toInt() and 0xFF) * 0x010101)
                    o += d; x += step
                }
            }
            return GrayPreview(bw, bh, px)
        }
    }
}
