// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Laser red: the brand accent (the dot the app is all about). */
val LaserRed = Color(0xFFFF3B3B)
val LaserGlow = Color(0x66FF3B3B)

/** Okabe–Ito colour-blind-safe palette for shot markers and states (UI_SPEC visual system). */
object ShotColors {
    val Latest = Color(0xFFE69F00)   // orange
    val Normal = Color(0xFF56B4E9)   // sky blue
    val Good = Color(0xFF009E73)     // bluish green
    val Warn = Color(0xFFF0E442)     // yellow
    val Bad = Color(0xFFD55E00)      // vermillion
    val Neutral = Color(0xFF999999)
}

/** Range mode state colours (amber standby, green go, blue done). */
object RangeColors {
    val Standby = Color(0xFFE69F00)
    val Go = Color(0xFF009E73)
    val Done = Color(0xFF0072B2)
}

private val Dark = darkColorScheme(
    primary = LaserRed, onPrimary = Color.White,
    primaryContainer = Color(0xFF5A1414), onPrimaryContainer = Color(0xFFFFDAD6),
    secondary = Color(0xFF56B4E9), onSecondary = Color(0xFF00121F),
    tertiary = Color(0xFF009E73),
    background = Color(0xFF0F1012), onBackground = Color(0xFFE6E6E9),
    surface = Color(0xFF15161A), onSurface = Color(0xFFE6E6E9),
    surfaceVariant = Color(0xFF23252B), onSurfaceVariant = Color(0xFFB9BBC2),
    surfaceContainer = Color(0xFF1B1D22), surfaceContainerHigh = Color(0xFF22242A), surfaceContainerHighest = Color(0xFF2A2C33),
    outline = Color(0xFF4A4D55), error = Color(0xFFFF6B5B),
)

private val Light = lightColorScheme(
    primary = Color(0xFFC62828), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDAD6), onPrimaryContainer = Color(0xFF410002),
    secondary = Color(0xFF0072B2), tertiary = Color(0xFF00785A),
    background = Color(0xFFF8F8FA), surface = Color(0xFFFFFFFF), surfaceVariant = Color(0xFFEDEDF1),
)

@Composable
fun OdfTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    // Dark by default: easier on the eyes in a dim dry-fire room and saves power on OLED (UI_SPEC).
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
