// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire

import android.Manifest
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.opendryfire.data.SessionEntity
import io.github.opendryfire.data.ShotEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * Drives the real app on the JVM (Robolectric): every screen must render and navigate without crashing,
 * settings must persist, and a stored session must show up in History and the summary. The camera itself
 * is not available here (no camera device), which also exercises the "no camera" error path.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private fun waitFor(text: String, substring: Boolean = false, ignoreCase: Boolean = false) =
        rule.waitUntilAtLeastOneExists(hasText(text, substring = substring, ignoreCase = ignoreCase), timeoutMillis = 10_000)

    /** Fresh install shows the safety screen; the DataStore singleton outlives a test, so Home may come first. */
    private fun acceptSafety() {
        rule.waitUntilAtLeastOneExists(hasText("I understand", substring = true).or(hasText("New session")), 10_000)
        if (rule.onAllNodesWithText("I understand", substring = true).fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithText("I understand", substring = true).performScrollTo().performClick()
        }
        waitFor("New session")
    }

    @Test fun onboardingThenEveryScreenRendersAndNavigatesBack() {
        acceptSafety()
        assertTrue(runBlocking { app.container.settings.settings.first().safetyAccepted })

        rule.onNodeWithText("New session").performClick()
        waitFor("Set up the camera")
        rule.onNodeWithText("Your target with 4 dots").performScrollTo().performClick()
        waitFor("Across mm")
        rule.onNodeWithText("Any sheet of paper").performScrollTo().performClick()
        rule.onNodeWithText("Bill drill").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Back").performClick()

        waitFor("Drills"); rule.onNodeWithText("Drills").performScrollTo().performClick()
        waitFor("Free practice"); rule.onNode(hasScrollAction()).performScrollToNode(hasText("Bill drill")); rule.onNodeWithContentDescription("Back").performClick()

        waitFor("History"); rule.onNodeWithText("History").performScrollTo().performClick()
        waitFor("No sessions yet", substring = true); rule.onNodeWithContentDescription("Back").performClick()

        waitFor("Targets & printing"); rule.onNodeWithText("Targets & printing").performScrollTo().performClick()
        waitFor("ISSF", substring = true)
        rule.onAllNodesWithText("ISSF", substring = true)[0].performClick()
        waitFor("Print")
        // Sharing renders the file and opens the system share sheet with a readable content:// link.
        // (Only the image here: Robolectric has no PDF backend. TargetExporterRenderTest checks the rendering.)
        rule.onNodeWithText("Share image").performScrollTo().performClick()
        rule.waitUntil(30_000) { shadowOf(rule.activity).peekNextStartedActivity()?.action == Intent.ACTION_CHOOSER }
        val send = shadowOf(rule.activity).nextStartedActivity.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("image/png", send.type)
        val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
        assertEquals("content", uri.scheme)
        val name = uri.lastPathSegment!!
        assertTrue(name, name.startsWith("opendryfire-issf-10m-air-pistol-"))
        assertTrue(File(File(app.cacheDir, "exports"), name).length() > 1000)
        waitFor("Share image")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Back").performClick()

        waitFor("Diagnostics"); rule.onNodeWithText("Diagnostics").performScrollTo().performClick()
        waitFor("Device:", substring = true); rule.onNodeWithContentDescription("Back").performClick()

        waitFor("New session"); rule.onNodeWithContentDescription("Help").performClick()
        waitFor("Getting started", ignoreCase = true); rule.onNodeWithContentDescription("Back").performClick()

        waitFor("New session"); rule.onNodeWithContentDescription("Settings").performClick()
        waitFor("Battery saver")
        rule.onNodeWithText("Battery saver").performClick()
        rule.onNodeWithText("Record video and sound of each session").performScrollTo()
        rule.waitUntil(5_000) { runBlocking { app.container.settings.settings.first().batterySaver } }
        rule.onNodeWithContentDescription("Back").performClick()
        waitFor("New session")
    }

    @Test fun sessionWithoutCameraShowsErrorNotCrash() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        acceptSafety()
        rule.onNodeWithText("New session").performClick()
        waitFor("Set up the camera")
        rule.onNodeWithText("Set up the camera").performScrollTo().performClick()
        waitFor("camera", substring = true)
        rule.waitUntilAtLeastOneExists(hasText("No camera found", substring = true).or(hasText("Camera unavailable", substring = true)).or(hasText("Could not open", substring = true)), 10_000)
        rule.onNodeWithText("Back").performClick()
        waitFor("New session")
    }

    @Test fun cameraPermissionScreenHasNoDeadEnd() {
        acceptSafety()
        rule.onNodeWithText("Laser profiler").performScrollTo().performClick()
        waitFor("Allow camera")
        rule.onNodeWithText("Not now").performClick()
        waitFor("New session")
    }

    @Test fun storedSessionAppearsInHistoryAndSummary() {
        val c = app.container
        val id = runBlocking {
            c.settings.update { it.copy(safetyAccepted = true) }
            val sid = c.sessions.sessions.insert(SessionEntity(startedAt = 1_700_000_000_000, targetId = "bullseye", drillId = "free-practice",
                distanceM = 5.0, printScale = 1.0, caliberMm = 9.0, setupJson = "{}"))
            listOf(0.0 to 0.0, 10.0 to 5.0, -8.0 to 12.0).forEachIndexed { i, (x, y) ->
                c.sessions.shots.insert(ShotEntity(sessionId = sid, stringIndex = 0, index = i, tNs = i * 1_000_000_000L, uncertaintyNs = 8_000_000,
                    pxX = 0.0, pxY = 0.0, realX = x, realY = y, points = 10.0 - i, label = "${10 - i}", zoneId = null, isMiss = false, flags = 0, confidence = 0.9))
            }
            sid
        }
        waitFor("History"); rule.onNodeWithText("History").performScrollTo().performClick()
        waitFor("3 shots", substring = true)
        rule.onNodeWithText("3 shots", substring = true).performClick()
        waitFor("Group (ES)")
        waitFor("27")  // 10 + 9 + 8 points
        // Shot editor: delete shot #1 → score drops to 17.
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("#1"))
        rule.onNodeWithText("#1").performClick()
        rule.waitUntil(5_000) { runBlocking { c.sessions.shots.forSession(id).count { it.deleted } == 1 } }
        waitFor("17")
        assertEquals(1, runBlocking { c.sessions.shots.forSession(id).count { it.deleted } })
    }
}
