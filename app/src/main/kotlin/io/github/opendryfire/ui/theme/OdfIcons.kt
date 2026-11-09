// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * OpenDryFire's own icon set: 24 dp line icons (2 dp round strokes), drawn for the app so it needs no icon
 * library (keeps the APK small). Tinted by Icon() like any vector.
 */
object OdfIcons {
    private fun icon(name: String, strokes: List<String>, fills: List<String> = emptyList()): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in strokes) b.addPath(
            PathParser().parsePathString(d).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
        for (d in fills) b.addPath(PathParser().parsePathString(d).toNodes(), fill = SolidColor(Color.Black))
        return b.build()
    }

    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r},${cy}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0"

    val Target by lazy { icon("Target", listOf(circle(12f, 12f, 9f), circle(12f, 12f, 5f)), listOf(circle(12f, 12f, 1.8f))) }
    val Laser by lazy { icon("Laser", listOf("M2,12h8", "M16,3.5v2", "M16,18.5v2", "M22.5,12h-2", "M20.6,7.4l-1.4,1.4", "M20.6,16.6l-1.4,-1.4"), listOf(circle(16f, 12f, 3.2f))) }
    val Stopwatch by lazy { icon("Stopwatch", listOf(circle(12f, 14f, 7.5f), "M9.5,2.5h5", "M12,2.5v4", "M12,14l3,-3", "M18.5,6.5l1.5,-1.5")) }
    val History by lazy { icon("History", listOf("M3.5,12a8.5,8.5 0 1,0 2.5,-6", "M3,3.5v4.5h4.5", "M12,7.5v4.5l3,2")) }
    val Print by lazy { icon("Print", listOf("M6.5,9V3h11v6", "M6.5,18H4.5a2,2 0 0,1 -2,-2v-5a2,2 0 0,1 2,-2h15a2,2 0 0,1 2,2v5a2,2 0 0,1 -2,2h-2", "M6.5,14h11v7h-11z")) }
    val Mic by lazy { icon("Mic", listOf("M9,5.5a3,3 0 0,1 6,0v5.5a3,3 0 0,1 -6,0z", "M5,11a7,7 0 0,0 14,0", "M12,18v3.5")) }
    val Ear by lazy { icon("Ear", listOf("M6.5,9.5a5.5,5.5 0 0,1 11,0c0,3.5 -3.5,4.5 -3.5,7.5a3,3 0 0,1 -6,0", "M10,9.5a2,2 0 0,1 4,0")) }
    val Pulse by lazy { icon("Pulse", listOf("M2,12h4l3,-7l4,14l3,-7h6")) }
    val Camera by lazy { icon("Camera", listOf("M3,8.5a2,2 0 0,1 2,-2h3l2,-2.5h4l2,2.5h3a2,2 0 0,1 2,2v9.5a2,2 0 0,1 -2,2H5a2,2 0 0,1 -2,-2z", circle(12f, 13f, 3.5f))) }
    val Crosshair by lazy { icon("Crosshair", listOf(circle(12f, 12f, 7.5f), "M12,1.5v5", "M12,17.5v5", "M1.5,12h5", "M17.5,12h5")) }
    val Stats by lazy { icon("Stats", listOf("M5,20v-6", "M12,20V4", "M19,20v-10", "M3,20.5h18")) }
    val Help by lazy { icon("Help", listOf(circle(12f, 12f, 9.5f), "M9.5,9.5a2.5,2.5 0 1,1 3.5,2.3c-0.6,0.3 -1,0.9 -1,1.7v0.5", "M12,17.3v0.2")) }
    val Bolt by lazy { icon("Bolt", listOf("M13,2.5L4.5,13.5h7l-1,8l8.5,-11h-7z")) }
    val Shield by lazy { icon("Shield", listOf("M12,2.5l8,3v6c0,5 -3.5,8.5 -8,10.5c-4.5,-2 -8,-5.5 -8,-10.5v-6z", "M8.5,12l2.5,2.5l4.5,-5")) }
    val Play by lazy { icon("Play", emptyList(), listOf("M7,4.5l13,7.5l-13,7.5z")) }
    val Stop by lazy { icon("Stop", emptyList(), listOf("M6,6h12v12h-12z")) }
    val Redo by lazy { icon("Redo", listOf("M20.5,12a8.5,8.5 0 1,1 -2.5,-6", "M21,3.5v4.5h-4.5")) }
    val Gear by lazy { icon("Gear", listOf(circle(12f, 12f, 3f), "M12,2.5v2.5M12,19v2.5M2.5,12h2.5M19,12h2.5M5.3,5.3l1.8,1.8M16.9,16.9l1.8,1.8M5.3,18.7l1.8,-1.8M16.9,7.1l1.8,-1.8", circle(12f, 12f, 7f))) }
    val Back by lazy { icon("Back", listOf("M19,12H5", "M11,6l-6,6l6,6")) }
    val Close by lazy { icon("Close", listOf("M6,6l12,12", "M18,6l-12,12")) }
    val Check by lazy { icon("Check", listOf("M4.5,12.5l5,5l10,-11")) }
    val Warn by lazy { icon("Warn", listOf("M12,3l9.5,17h-19z", "M12,9.5v4.5", "M12,17v0.2")) }
    val Dot by lazy { icon("Dot", emptyList(), listOf(circle(12f, 12f, 4f))) }
    val Share by lazy { icon("Share", listOf(circle(18f, 5.5f, 2.5f), circle(6f, 12f, 2.5f), circle(18f, 18.5f, 2.5f), "M8.2,10.8l7.6,-4.1", "M8.2,13.2l7.6,4.1")) }
    val Trash by lazy { icon("Trash", listOf("M4,6.5h16", "M9,6.5V4h6v2.5", "M6,6.5l1,14h10l1,-14", "M10,10.5v6", "M14,10.5v6")) }
    val Record by lazy { icon("Record", listOf(circle(12f, 12f, 9f)), listOf(circle(12f, 12f, 4.5f))) }
    val Layout by lazy { icon("Layout", listOf("M3,4h18v16h-18z", "M3,9h18", "M10,9v11")) }
    val Ruler by lazy { icon("Ruler", listOf("M3,15.5l12.5,-12.5l5.5,5.5l-12.5,12.5z", "M7,11.5l2,2", "M10,8.5l2,2", "M13,5.5l2,2")) }
    val Undo by lazy { icon("Undo", listOf("M3.5,12a8.5,8.5 0 1,0 2.5,-6", "M3,3.5v4.5h4.5")) }
    val Plus by lazy { icon("Plus", listOf("M12,5v14", "M5,12h14")) }
}
