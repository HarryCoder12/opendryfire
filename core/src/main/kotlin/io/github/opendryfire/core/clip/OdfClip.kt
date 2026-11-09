// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.clip

import io.github.opendryfire.core.common.IntRect
import io.github.opendryfire.core.detect.ArrayFrame
import io.github.opendryfire.core.detect.FrameMeta
import io.github.opendryfire.core.detect.FrameView
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Header of a `.odfclip` debug recording (D17). Frames contain only the ROI. */
@Serializable
data class ClipHeader(
    val version: Int = 1,
    val device: String = "",
    val roi: IntRect,
    val fps: Int,
    val planJson: String = "",
    val configJson: String = "",
    val homography: List<Double>? = null,
    val notes: String = "",
)

private const val MAGIC = 0x4F444643 // "ODFC"
private val json = Json { ignoreUnknownKeys = true }

class OdfClipWriter(out: OutputStream, val header: ClipHeader) : AutoCloseable {
    private val o = DataOutputStream(out.buffered())
    private val roi = header.roi
    private val w = roi.width
    private val h = roi.height
    private val hw = (w + 1) / 2
    private val hh = (h + 1) / 2
    private val raw = ByteArray(w * h + hw * hh)
    private val deflater = Deflater(Deflater.BEST_SPEED)
    private var outBuf = ByteArray(raw.size + 1024)
    var bytesWritten = 0L; private set
    var frames = 0; private set

    init {
        val hb = json.encodeToString(ClipHeader.serializer(), header).toByteArray()
        o.writeInt(MAGIC); o.writeInt(header.version); o.writeInt(hb.size); o.write(hb)
        bytesWritten = 12L + hb.size
    }

    fun write(frame: FrameView) {
        for (r in 0 until h) frame.copyLumaRow(roi.top + r, roi.left, w, raw, r * w)
        val hx0 = roi.left / 2; val hy0 = roi.top / 2
        val vw = minOf(hw, (frame.width + 1) / 2 - hx0)
        for (r in 0 until minOf(hh, (frame.height + 1) / 2 - hy0)) frame.copyChromaVRow(hy0 + r, hx0, vw, raw, w * h + r * hw)
        deflater.reset(); deflater.setInput(raw); deflater.finish()
        var n = 0
        while (!deflater.finished()) {
            if (n == outBuf.size) outBuf = outBuf.copyOf(outBuf.size * 2)
            n += deflater.deflate(outBuf, n, outBuf.size - n)
        }
        val m = frame.meta
        o.writeLong(m.sensorTimestampNs); o.writeLong(m.exposureNs); o.writeLong(m.frameDurationNs)
        o.writeLong(m.rollingShutterSkewNs); o.writeInt(m.iso); o.writeInt(m.sensorRows); o.writeInt(n)
        o.write(outBuf, 0, n)
        bytesWritten += 44 + n; frames++
    }

    override fun close() { o.flush(); o.close(); deflater.end() }
}

/** Reads `.odfclip` files. Frames are returned in ROI coordinates (width = roi.width). */
class OdfClipReader(input: InputStream, private val maxFrameBytes: Int = 64 * 1024 * 1024) : Iterator<ArrayFrame>, AutoCloseable {
    private val i = DataInputStream(input.buffered())
    val header: ClipHeader
    private val w: Int
    private val h: Int
    private var next: ArrayFrame? = null
    private var index = 0L
    private val inflater = Inflater()

    init {
        if (i.readInt() != MAGIC) throw IllegalArgumentException("Not an .odfclip file")
        val version = i.readInt()
        require(version == 1) { "Unsupported clip version $version" }
        val len = i.readInt()
        require(len in 1..1_000_000) { "Invalid header" }
        header = json.decodeFromString(ClipHeader.serializer(), String(ByteArray(len).also { i.readFully(it) }))
        w = header.roi.width; h = header.roi.height
        require(w in 1..8192 && h in 1..8192) { "Invalid ROI" }
        next = readFrame()
    }

    private fun readFrame(): ArrayFrame? = try {
        val ts = i.readLong(); val exp = i.readLong(); val dur = i.readLong(); val skew = i.readLong()
        val iso = i.readInt(); val rows = i.readInt(); val n = i.readInt()
        require(n in 0..maxFrameBytes) { "Invalid frame size" }
        val comp = ByteArray(n).also { i.readFully(it) }
        val hw = (w + 1) / 2; val hh = (h + 1) / 2
        val raw = ByteArray(w * h + hw * hh)
        inflater.reset(); inflater.setInput(comp)
        var got = 0
        while (got < raw.size && !inflater.finished()) { val k = inflater.inflate(raw, got, raw.size - got); if (k == 0 && inflater.needsInput()) break; got += k }
        ArrayFrame(w, h, raw.copyOfRange(0, w * h), raw.copyOfRange(w * h, raw.size),
            FrameMeta(index++, ts, exp, dur, skew, iso, rows, header.roi.top))
    } catch (_: EOFException) { null }

    override fun hasNext() = next != null
    override fun next(): ArrayFrame { val f = next ?: throw NoSuchElementException(); next = readFrame(); return f }
    override fun close() { i.close(); inflater.end() }
}
