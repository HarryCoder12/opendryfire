// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.target.DrawOp
import io.github.opendryfire.core.target.RegistrationKind
import io.github.opendryfire.core.target.TargetDefinition
import io.github.opendryfire.core.target.TargetPlacement
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32

/**
 * Draws targets with android.graphics (used by the in-app target view through nativeCanvas and by the PDF printer).
 * Coordinates: real mm (origin = aim point, y up), see TargetDefinition.
 */
object TargetRenderer {
    /** Paints are mutable: one set per thread, because the share export draws off the UI thread while the preview draws on it. */
    private class Paints {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    }
    private val paints = ThreadLocal.withInitial { Paints() }
    private val fill get() = paints.get()!!.fill
    private val stroke get() = paints.get()!!.stroke
    private val text get() = paints.get()!!.text

    /** Draws the artwork; [toCanvas] maps real mm → canvas px, [pxPerMm] is the scale for widths/text. */
    fun drawArtwork(c: Canvas, t: TargetDefinition, pxPerMm: Float, toCanvas: (Vec2) -> Pair<Float, Float>) {
        for (op in t.drawing) when (op) {
            is DrawOp.Circle -> {
                val (x, y) = toCanvas(op.center)
                val r = (op.radiusMm * pxPerMm).toFloat()
                op.fill?.let { fill.color = it.toInt(); c.drawCircle(x, y, r, fill) }
                op.stroke?.let { stroke.color = it.toInt(); stroke.strokeWidth = (op.strokeMm * pxPerMm).toFloat().coerceAtLeast(1f); c.drawCircle(x, y, r, stroke) }
            }
            is DrawOp.Polygon -> {
                val path = Path()
                op.points.forEachIndexed { i, p -> val (x, y) = toCanvas(p); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
                path.close()
                op.fill?.let { fill.color = it.toInt(); c.drawPath(path, fill) }
                op.stroke?.let { stroke.color = it.toInt(); stroke.strokeWidth = (op.strokeMm * pxPerMm).toFloat().coerceAtLeast(1f); c.drawPath(path, stroke) }
            }
            is DrawOp.Line -> {
                val (x1, y1) = toCanvas(op.a); val (x2, y2) = toCanvas(op.b)
                stroke.color = op.stroke.toInt(); stroke.strokeWidth = (op.strokeMm * pxPerMm).toFloat().coerceAtLeast(1f)
                c.drawLine(x1, y1, x2, y2, stroke)
            }
            is DrawOp.Text -> {
                val (x, y) = toCanvas(op.at)
                text.color = op.color.toInt(); text.textSize = (op.sizeMm * pxPerMm).toFloat()
                c.drawText(op.text, x, y + text.textSize / 3, text)
            }
        }
    }

    /** A solid black registration dot (T3, T12) of diameter [sizePx] on a white ring, centred on [centerX],[centerY]. */
    fun drawDot(c: Canvas, centerX: Float, centerY: Float, sizePx: Float) {
        fill.color = 0xFFFFFFFF.toInt()
        c.drawCircle(centerX, centerY, sizePx * 0.75f, fill) // keep paper around the dot
        fill.color = 0xFF000000.toInt()
        c.drawCircle(centerX, centerY, sizePx / 2, fill)
    }

    /**
     * Draws the full printable sheet (T4, T8) at [pxPerMm] with the sheet's top-left at ([ox], [oy]):
     * artwork at the print scale, the four corner dots (not scaled) and the 100 mm scale-check bar.
     */
    fun drawSheet(c: Canvas, t: TargetDefinition, printScale: Double, pxPerMm: Float, ox: Float, oy: Float) {
        val placement = TargetPlacement(t, printScale)
        fun sheetPx(s: Vec2) = Pair(ox + (s.x * pxPerMm).toFloat(), oy + (s.y * pxPerMm).toFloat())
        fill.color = 0xFFFFFFFF.toInt()
        c.drawRect(ox, oy, ox + (t.sheet.widthMm * pxPerMm).toFloat(), oy + (t.sheet.heightMm * pxPerMm).toFloat(), fill)
        drawArtwork(c, t, (pxPerMm * printScale).toFloat()) { real -> sheetPx(placement.realToSheet(real)) }
        if (t.registration == RegistrationKind.MARKERS) for (m in t.markers) {
            val (x, y) = sheetPx(m.centerMm)
            drawDot(c, x, y, (m.sizeMm * pxPerMm).toFloat())
        }
        t.scaleBarStartMm?.let { s ->
            val (x1, y1) = sheetPx(s); val (x2, _) = sheetPx(Vec2(s.x + 100.0, s.y))
            stroke.color = 0xFF000000.toInt(); stroke.strokeWidth = (0.4 * pxPerMm).toFloat()
            c.drawLine(x1, y1, x2, y1, stroke)
            for (k in 0..10) { val x = x1 + (x2 - x1) * k / 10f; c.drawLine(x, y1 - (if (k % 5 == 0) 3f else 1.5f) * pxPerMm, x, y1, stroke) }
            text.color = 0xFF000000.toInt(); text.textSize = 3f * pxPerMm
            c.drawText("100 mm — measure this to check the print scale", (x1 + x2) / 2, y1 + 5f * pxPerMm, text)
        }
        text.color = 0xFF606060.toInt(); text.textSize = 3f * pxPerMm
        val footer = "OpenDryFire · ${t.name}" + if (printScale < 0.999) " · scale ${"%.2f".format(printScale)} (simulates ${"%.0f".format(100 / printScale)} % distance)" else ""
        c.drawText(footer, ox + (t.sheet.widthMm / 2 * pxPerMm).toFloat(), oy + ((t.sheet.heightMm - 6) * pxPerMm).toFloat(), text)
        text.textSize = 2.5f * pxPerMm
        c.drawText("Print at 100 % / actual size, no \"fit to page\".", ox + (t.sheet.widthMm / 2 * pxPerMm).toFloat(), oy + (6 * pxPerMm).toFloat(), text)
    }
}

/** Prints a target through the system print dialog (no storage permission needed; T4). */
object TargetPrinter {
    fun print(context: Context, t: TargetDefinition, printScale: Double) {
        val pm = context.getSystemService(PrintManager::class.java) ?: return
        val attrs = PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS).setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME).build()
        pm.print("OpenDryFire ${t.name}", Adapter(context, t, printScale), attrs)
    }

    private class Adapter(private val context: Context, private val t: TargetDefinition, private val scale: Double) : PrintDocumentAdapter() {
        private var attrs: PrintAttributes? = null

        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
            if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
            attrs = new
            cb.onLayoutFinished(PrintDocumentInfo.Builder("odf-target.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(1).build(), true)
        }

        override fun onWrite(pages: Array<out PageRange>?, dest: ParcelFileDescriptor, cancel: CancellationSignal?, cb: WriteResultCallback) {
            val doc = PrintedPdfDocument(context, attrs ?: return cb.onWriteFailed("no layout"))
            try {
                val page: PdfDocument.Page = doc.startPage(0)
                val c = page.canvas
                val ptPerMm = 72f / 25.4f
                // Centre the sheet on the page; the page canvas is in points (1/72 in).
                val pw = page.info.pageWidth; val ph = page.info.pageHeight
                val ox = (pw - t.sheet.widthMm.toFloat() * ptPerMm) / 2f
                val oy = (ph - t.sheet.heightMm.toFloat() * ptPerMm) / 2f
                TargetRenderer.drawSheet(c, t, scale, ptPerMm, ox, oy)
                doc.finishPage(page)
                if (cancel?.isCanceled == true) { cb.onWriteCancelled(); return }
                FileOutputStream(dest.fileDescriptor).use { doc.writeTo(it) }
                cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                cb.onWriteFailed(e.message)
            } finally {
                doc.close()
            }
        }
    }
}

/**
 * Target files to share (e.g. to a computer through Signal) and print there. They go to cache/exports/, the only
 * folder the FileProvider exposes; no storage permission. The PDF is an A4 page at exact size, the PNG is the same
 * page at 300 dpi with the resolution stored in the file, so "actual size" printing keeps the scale.
 */
object TargetExporter {
    private const val A4_W_MM = 210.0
    private const val A4_H_MM = 297.0
    const val PNG_DPI = 300

    private fun baseName(t: TargetDefinition, scale: Double): String {
        val id = t.id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(60)
        return "opendryfire-$id-${Math.round(scale * 100)}pct"
    }

    private fun exportsDir(context: Context): File = File(context.cacheDir, "exports").apply {
        mkdirs()
        listFiles()?.filter { it.name.startsWith("opendryfire-") && (it.name.endsWith(".pdf") || it.name.endsWith(".png")) }?.forEach { it.delete() }
    }

    /** Draws the sheet centred on an A4 page of [pageW] × [pageH] canvas units at [perMm] units per mm. */
    private fun drawPage(c: Canvas, t: TargetDefinition, scale: Double, perMm: Float, pageW: Float, pageH: Float) {
        val ox = (pageW - t.sheet.widthMm.toFloat() * perMm) / 2f
        val oy = (pageH - t.sheet.heightMm.toFloat() * perMm) / 2f
        TargetRenderer.drawSheet(c, t, scale, perMm, ox, oy)
    }

    fun pdf(context: Context, t: TargetDefinition, scale: Double): File {
        val ptPerMm = 72f / 25.4f
        val pw = Math.round(A4_W_MM * ptPerMm).toInt(); val ph = Math.round(A4_H_MM * ptPerMm).toInt()
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(pw, ph, 1).create())
            page.canvas.drawColor(0xFFFFFFFF.toInt())
            drawPage(page.canvas, t, scale, ptPerMm, pw.toFloat(), ph.toFloat())
            doc.finishPage(page)
            val f = File(exportsDir(context), baseName(t, scale) + ".pdf")
            FileOutputStream(f).use { doc.writeTo(it) }
            return f
        } finally {
            doc.close()
        }
    }

    fun png(context: Context, t: TargetDefinition, scale: Double): File {
        val pxPerMm = PNG_DPI / 25.4f
        val w = Math.round(A4_W_MM * pxPerMm).toInt(); val h = Math.round(A4_H_MM * pxPerMm).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val bytes = try {
            val c = Canvas(bmp)
            c.drawColor(0xFFFFFFFF.toInt())
            drawPage(c, t, scale, pxPerMm, w.toFloat(), h.toFloat())
            ByteArrayOutputStream(4 shl 20).also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
        val f = File(exportsDir(context), baseName(t, scale) + ".png")
        FileOutputStream(f).use { it.write(withDpi(bytes, PNG_DPI)) }
        return f
    }

    /** Inserts a pHYs chunk (pixels per metre) right after IHDR, so printing at "actual size" keeps the scale. */
    internal fun withDpi(png: ByteArray, dpi: Int): ByteArray {
        val ihdrEnd = 8 + 4 + 4 + 13 + 4
        if (png.size < ihdrEnd || String(png, 12, 4, Charsets.US_ASCII) != "IHDR") return png
        val ppm = Math.round(dpi / 0.0254).toInt()
        val chunk = java.nio.ByteBuffer.allocate(4 + 4 + 9 + 4)
        chunk.putInt(9).put("pHYs".toByteArray(Charsets.US_ASCII)).putInt(ppm).putInt(ppm).put(1)
        val crc = CRC32().apply { update(chunk.array(), 4, 4 + 9) }
        chunk.putInt(crc.value.toInt())
        return png.copyOfRange(0, ihdrEnd) + chunk.array() + png.copyOfRange(ihdrEnd, png.size)
    }
}
