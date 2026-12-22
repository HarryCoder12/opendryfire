// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.detect.ArrayFrame
import io.github.opendryfire.core.detect.FrameMeta
import io.github.opendryfire.core.detect.GrayPreview
import kotlin.test.Test
import kotlin.test.assertEquals

class GrayPreviewTest {
    @Test fun turnsThePictureClockwise() {
        val w = 14; val h = 10; val step = 2
        val f = ArrayFrame(w, h, ByteArray(w * h) { (it + 100).toByte() }, ByteArray(w * h), FrameMeta(0, 0, 0, 0, sensorRows = h))
        val sw = w / step; val sh = h / step
        for (rot in listOf(0, 90, 180, 270)) {
            val g = GrayPreview.of(f, step, rot)
            assertEquals(if (rot % 180 == 0) sw to sh else sh to sw, g.width to g.height)
            for (y in 0 until sh) for (x in 0 until sw) {
                val (u, v) = when (rot) {
                    90 -> (sh - 1 - y) to x
                    180 -> (sw - 1 - x) to (sh - 1 - y)
                    270 -> y to (sw - 1 - x)
                    else -> x to y
                }
                val l = f.luma(x * step, y * step)
                assertEquals((0xFF shl 24) or (l shl 16) or (l shl 8) or l, g.argb[v * g.width + u], "rot $rot at $x,$y")
            }
        }
    }
}
