// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.geometry.GroupStats
import io.github.opendryfire.core.target.TargetDefinition
import io.github.opendryfire.render.TargetRenderer
import io.github.opendryfire.session.CheckRow
import io.github.opendryfire.session.CheckState
import io.github.opendryfire.ui.theme.LaserGlow
import io.github.opendryfire.ui.theme.LaserRed
import io.github.opendryfire.ui.theme.OdfIcons
import io.github.opendryfire.ui.theme.ShotColors

/** A hit to draw on the target (real mm, y up). */
data class Hit(val realMm: Vec2, val label: String, val latest: Boolean, val suspect: Boolean = false, val heard: Boolean = false)

/**
 * The rendered target with hits (UI_SPEC "render the target, not the camera"). Hits are drawn at caliber size;
 * the newest is orange with a glow, the group centre is a small cross.
 */
@Composable
fun TargetView(
    target: TargetDefinition,
    hits: List<Hit>,
    caliberMm: Double,
    modifier: Modifier = Modifier,
    showGroupCenter: Boolean = true,
    numbered: Boolean = true,
) {
    val desc = "Target ${target.name} with ${hits.size} hits"
    Canvas(modifier.semantics { contentDescription = desc }) {
        val art = target.artworkSizeMm
        val pad = 0.06
        val pxPerMm = minOf(size.width / (art.x * (1 + pad)), size.height / (art.y * (1 + pad))).toFloat()
        val cx = size.width / 2f - (target.artworkCenterMm.x * pxPerMm).toFloat()
        val cy = size.height / 2f + (target.artworkCenterMm.y * pxPerMm).toFloat()
        fun toPx(p: Vec2) = Pair(cx + (p.x * pxPerMm).toFloat(), cy - (p.y * pxPerMm).toFloat())
        drawIntoCanvas { c -> TargetRenderer.drawArtwork(c.nativeCanvas, target, pxPerMm) { toPx(it) } }
        val r = (caliberMm / 2 * pxPerMm).toFloat().coerceAtLeast(5f)
        val visible = hits.filter { !it.realMm.x.isNaN() }
        visible.forEachIndexed { i, h ->
            val (x, y) = toPx(h.realMm)
            val color = when { h.latest -> ShotColors.Latest; h.suspect -> ShotColors.Neutral; else -> ShotColors.Normal }
            if (h.latest) drawCircle(Brush.radialGradient(listOf(LaserGlow, Color.Transparent), Offset(x, y), r * 3f), r * 3f, Offset(x, y))
            drawCircle(color, r, Offset(x, y))
            drawCircle(Color.Black, r, Offset(x, y), style = Stroke(width = 1.5f))
            if (numbered && r >= 8f) drawIntoCanvas { c ->
                val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    textAlign = android.graphics.Paint.Align.CENTER; textSize = r * 1.1f; this.color = android.graphics.Color.BLACK; isFakeBoldText = true
                }
                c.nativeCanvas.drawText("${i + 1}", x, y + p.textSize / 3, p)
            }
        }
        if (showGroupCenter && visible.size >= 2) {
            GroupStats.of(visible.map { it.realMm })?.let { g ->
                val (x, y) = toPx(g.center)
                val s = 8.dp.toPx()
                drawLine(LaserRed, Offset(x - s, y), Offset(x + s, y), 3f)
                drawLine(LaserRed, Offset(x, y - s), Offset(x, y + s), 3f)
            }
        }
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, big: Boolean = false) {
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = if (big) 34.sp else 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun ChecklistRowView(row: CheckRow, modifier: Modifier = Modifier) {
    val (icon, color) = when (row.state) {
        CheckState.OK -> OdfIcons.Check to ShotColors.Good
        CheckState.WARN -> OdfIcons.Warn to ShotColors.Warn
        CheckState.FAIL -> OdfIcons.Close to ShotColors.Bad
        CheckState.PENDING -> OdfIcons.Dot to ShotColors.Neutral
    }
    Row(modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(color.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = row.state.name, tint = color, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title, style = MaterialTheme.typography.titleSmall)
            Text(row.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A large tappable card with an icon (home screen tiles). */
@Composable
fun ActionCard(title: String, subtitle: String, icon: ImageVector, modifier: Modifier = Modifier, accent: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) {
    Surface(modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun TopBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(OdfIcons.Back, contentDescription = "Back") } else Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 4.dp))
        Row(horizontalArrangement = Arrangement.End, content = actions)
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 18.dp, bottom = 6.dp), letterSpacing = 1.2.sp)
}
