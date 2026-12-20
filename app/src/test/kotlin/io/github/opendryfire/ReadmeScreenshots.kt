// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.opendryfire.data.SessionEntity
import io.github.opendryfire.data.ShotEntity
import java.io.File
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * README screenshots, rendered on the JVM at Pixel 8a size. Skipped unless ODF_SCREENSHOTS names an output folder:
 * `ODF_SCREENSHOTS=$PWD/docs/screenshots ./gradlew :app:testDebugUnitTest --tests '*ReadmeScreenshots*'`
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class ReadmeScreenshots {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val out = System.getenv("ODF_SCREENSHOTS")?.let { File(it) }

    private fun waitFor(text: String) = rule.waitUntilAtLeastOneExists(hasText(text, substring = true), 15_000)

    private fun shot(name: String) {
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun capture() {
        assumeTrue("set ODF_SCREENSHOTS to render", out != null)
        out!!.mkdirs()
        val c = app.container
        runBlocking {
            c.settings.update { it.copy(safetyAccepted = true) }
            // A plausible free-practice session on the bullseye: a 10-shot group slightly low left.
            val sid = c.sessions.sessions.insert(SessionEntity(startedAt = 1_794_326_400_000, targetId = "bullseye", drillId = "free-practice",
                distanceM = 5.0, printScale = 1.0, caliberMm = 9.0, setupJson = "{}"))
            val rnd = Random(4)
            for (i in 0 until 10) {
                val x = -6 + rnd.nextGaussian() * 9; val y = -4 + rnd.nextGaussian() * 9
                val r = Math.hypot(x, y)
                val pts = (10 - (r / 8).toInt()).coerceIn(0, 10)
                c.sessions.shots.insert(ShotEntity(sessionId = sid, stringIndex = 0, index = i, tNs = i * 2_300_000_000L + rnd.nextInt(600) * 1_000_000L,
                    uncertaintyNs = 8_000_000, pxX = 0.0, pxY = 0.0, realX = x, realY = y, points = pts.toDouble(), label = "$pts",
                    zoneId = null, isMiss = false, flags = 0, confidence = 0.95, heard = i != 6))
            }
        }
        waitFor("New session"); shot("home")

        rule.onNodeWithText("History").performScrollTo().performClick()
        waitFor("10 shots"); rule.onNodeWithText("10 shots", substring = true).performClick()
        waitFor("Group (ES)"); shot("summary")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Back").performClick()

        waitFor("Targets & printing"); rule.onNodeWithText("Targets & printing").performScrollTo().performClick()
        waitFor("ISSF"); shot("targets")
        rule.onAllNodesWithText("Bullseye")[0].performClick()
        waitFor("Share PDF"); shot("target-sheet")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Back").performClick()

        waitFor("Drills"); rule.onNodeWithText("Drills").performScrollTo().performClick()
        waitFor("Bill drill"); shot("drills")
    }
}
