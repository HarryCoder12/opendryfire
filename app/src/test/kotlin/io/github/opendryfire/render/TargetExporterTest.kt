// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.render

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.opendryfire.core.target.BuiltInTargets
import java.awt.image.BufferedImage
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The shared PNG carries its print resolution, so "actual size" printing on a computer keeps the scale. */
class TargetExporterTest {
    @Test fun pngGetsAValidPhysChunkAndStillDecodes() {
        val src = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(7, 5, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        val out = TargetExporter.withDpi(src, 300)
        assertEquals(src.size + 21, out.size)
        val b = ByteBuffer.wrap(out, 33, 21)
        assertEquals(9, b.int)
        assertEquals("pHYs", String(out, 37, 4, Charsets.US_ASCII))
        b.position(33 + 8)
        assertEquals(11811, b.int); assertEquals(11811, b.int); assertEquals(1, b.get().toInt())
        val crc = CRC32().apply { update(out, 37, 13) }
        assertEquals(crc.value.toInt(), b.int)
        val img = ImageIO.read(ByteArrayInputStream(out))
        assertNotNull(img)
        assertEquals(7, img.width)
        // Not a PNG: unchanged.
        val junk = ByteArray(40) { it.toByte() }
        assertEquals(junk.toList(), TargetExporter.withDpi(junk, 300).toList())
    }
}

/** Real rendering (Robolectric native graphics): every built-in target exports as a 300 dpi A4 PNG. Robolectric has no PDF backend. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TargetExporterRenderTest {
    @Test fun everyBuiltInTargetExportsAsA4Png() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dump = System.getenv("ODF_DUMP_TARGETS")?.let { File(it).apply { mkdirs() } }
        for (t in BuiltInTargets.all) {
            val f = TargetExporter.png(ctx, t, t.maxPrintScale())
            assertEquals("opendryfire-${t.id}-${Math.round(t.maxPrintScale() * 100)}pct.png", f.name)
            val img = ImageIO.read(f)
            assertNotNull(img)
            assertEquals(2480, img.width); assertEquals(3508, img.height)
            // The top-left corner dot is printed solid black at sheet (14, 14) mm; the sheet sits 9 mm down on A4.
            val px = 300 / 25.4
            assertEquals(0, img.getRGB((14 * px).toInt(), ((14 + 9) * px).toInt()) and 0xFFFFFF)
            assertEquals(0xFFFFFF, img.getRGB((14 * px).toInt(), ((14 + 9 + 9) * px).toInt()) and 0xFFFFFF)
            dump?.let { f.copyTo(File(it, f.name), overwrite = true) }
        }
    }
}
