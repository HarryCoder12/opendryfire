// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.detect.FrameSpeed
import io.github.opendryfire.core.detect.FrameSpeedMeter
import io.github.opendryfire.core.detect.SlowCameraGuard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FrameSpeedTest {
    private val frame = 16_666_667L

    /** Camera at 60 fps; the detector gets every [every]th picture. */
    private fun measure(every: Int, tookNs: Long): FrameSpeed {
        val m = FrameSpeedMeter()
        var last: FrameSpeed? = null
        for (i in 0L until 400L) {
            m.onCapture(i, i * frame)
            if (i % every == 0L) m.onFrame(i * frame, tookNs)?.let { last = it }
        }
        return assertNotNull(last)
    }

    @Test fun fullSpeed() {
        val s = measure(1, 8_000_000)
        assertEquals(60.0, s.usedFps, 0.5); assertEquals(60.0, s.cameraFps, 0.5); assertEquals(8.0, s.busyMs, 0.01)
        assertFalse(s.phoneTooSlow)
    }

    /** vid6: one picture per second reached the detector and every shot was missed. */
    @Test fun onePicturePerSecondIsThePhoneNotTheCamera() {
        val s = measure(60, 990_000_000)
        assertEquals(1.0, s.usedFps, 0.05); assertEquals(60.0, s.cameraFps, 0.5)
        assertTrue(s.phoneTooSlow)
    }

    @Test fun warnsAfterThreeSlowWindowsAndRecovers() {
        val g = SlowCameraGuard()
        assertFalse(g.update(1.0, 60)); assertFalse(g.update(59.0, 60)) // one hiccup
        assertFalse(g.update(30.0, 60)); assertFalse(g.update(30.0, 60)); assertTrue(g.update(30.0, 60)); assertTrue(g.slow)
        assertFalse(g.update(30.0, 60)) // no repeated warning
        assertTrue(g.update(58.0, 60)); assertFalse(g.slow)
        repeat(5) { assertFalse(g.update(29.5, 30)) } // a 30 fps phone running as planned
    }
}
