// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.opendryfire.container
import io.github.opendryfire.core.common.UnitFormat
import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.drill.BuiltInDrills
import io.github.opendryfire.core.geometry.AngleMath
import io.github.opendryfire.core.geometry.GroupStats
import io.github.opendryfire.core.target.BuiltInTargets
import io.github.opendryfire.core.target.TargetPlacement
import io.github.opendryfire.data.AppSettings
import io.github.opendryfire.data.SessionEntity
import io.github.opendryfire.data.ShotEntity
import io.github.opendryfire.data.StringRunEntity
import io.github.opendryfire.ui.components.Hit
import io.github.opendryfire.ui.components.SectionTitle
import io.github.opendryfire.ui.components.StatTile
import io.github.opendryfire.ui.components.TargetView
import io.github.opendryfire.ui.components.TopBar
import io.github.opendryfire.ui.theme.OdfIcons
import io.github.opendryfire.ui.theme.ShotColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.text.DateFormat
import java.util.Date

/** SCR-12 Session summary with the shot editor (S5) and export (H4). */
@Composable
fun SummaryScreen(sessionId: Long, onBack: () -> Unit) = Screen {
    val context = LocalContext.current
    val c = context.container
    val scope = rememberCoroutineScope()
    val session by c.sessions.sessions.observe(sessionId).collectAsStateWithLifecycle(null)
    val shots by c.sessions.shots.observeForSession(sessionId).collectAsStateWithLifecycle(emptyList())
    val strings by c.sessions.strings.observeForSession(sessionId).collectAsStateWithLifecycle(emptyList())
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var confirmDelete by remember { mutableStateOf(false) }
    val s = session
    TopBar("Session", onBack) {
        IconButton(onClick = { s?.let { scope.launch { shareCsv(context, it, shots, strings) } } }, enabled = s != null) { Icon(OdfIcons.Share, "Export CSV") }
        IconButton(onClick = { confirmDelete = true }) { Icon(OdfIcons.Trash, "Delete session") }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete this session?") }, text = { Text("Its shots and results are removed permanently.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; scope.launch { c.sessions.deleteSession(sessionId); onBack() } }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
    if (s == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Loading…") }; return@Screen }
    val target = BuiltInTargets.resolve(s.targetId)
    val live = shots.filter { !it.deleted }
    val onTarget = live.filter { !it.manual }
    val group = GroupStats.of(onTarget.map { Vec2(it.realX, it.realY) })
    val placement = target?.let { TargetPlacement(it, s.printScale) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Text((BuiltInDrills.byId(s.drillId)?.name ?: s.drillId) + " · " + (target?.name ?: s.targetId), style = MaterialTheme.typography.titleMedium)
            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.startedAt)) + " · %.1f m".format(s.distanceM) +
                if (s.printScale < 0.999) " · print %.0f %%".format(s.printScale * 100) else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            if (target != null) Surface(Modifier.fillMaxWidth().aspectRatio(1f), shape = RoundedCornerShape(16.dp), color = Color.White) {
                TargetView(target, onTarget.mapIndexed { i, sh -> Hit(Vec2(sh.realX, sh.realY), sh.label, i == onTarget.lastIndex, heard = sh.heard) }, s.caliberMm, Modifier.fillMaxSize().padding(6.dp), numbered = onTarget.size <= 30)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("Shots", "${live.size}", Modifier.weight(1f))
                StatTile("Score", "%.0f".format(live.sumOf { it.points }), Modifier.weight(1f))
                StatTile("Hits", "${live.count { !it.isMiss }}", Modifier.weight(1f))
            }
            if (group != null && placement != null) {
                Spacer(Modifier.height(8.dp))
                val es = group.extremeSpread
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile("Group (ES)", UnitFormat.length(placement.simulatedMm(es), settings.lengthUnit), Modifier.weight(1f))
                    StatTile("Mean radius", UnitFormat.length(placement.simulatedMm(group.meanRadius), settings.lengthUnit), Modifier.weight(1f))
                }
                Spacer(Modifier.height(4.dp))
                val dist = (target.nominalDistanceM ?: s.distanceM / s.printScale)
                Text("Centre offset: " + UnitFormat.offset(group.offsetFromAim, settings.lengthUnit) + " · ES " +
                    UnitFormat.angle(AngleMath.mmToRad(placement.simulatedMm(es), dist), settings.angleUnit) + " at %.1f m".format(dist),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (strings.isNotEmpty()) SectionTitle("Strings")
        }
        items(strings, key = { "s" + it.id }) { r ->
            Text("String ${r.index + 1}: " + (r.totalNs?.let { "%.2f s · ".format(it / 1e9) } ?: "") + "${r.hits} hits · %.0f pts".format(r.points) +
                (r.hitFactor?.let { " · HF %.2f".format(it) } ?: "") + (r.passed?.let { if (it) " · PASS" else " · fail" } ?: ""),
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 3.dp))
        }
        item { SectionTitle("Shots — tap to delete or restore") }
        items(shots, key = { "h" + it.id }) { sh ->
            val first = shots.firstOrNull { !it.deleted }?.tNs
            Row(Modifier.fillMaxWidth().clickable { scope.launch { c.sessions.shots.update(sh.copy(deleted = !sh.deleted)) } }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("#${sh.index + 1}", Modifier.width(44.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(sh.label, Modifier.width(48.dp), style = MaterialTheme.typography.titleMedium, textDecoration = if (sh.deleted) TextDecoration.LineThrough else null)
                Text(if (first != null) "+%.2f s".format((sh.tNs - first) / 1e9) else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                if (sh.heard) Icon(OdfIcons.Ear, "heard", tint = ShotColors.Good, modifier = Modifier.size(18.dp))
                if (sh.manual) Text("manual", style = MaterialTheme.typography.labelSmall, color = ShotColors.Warn, modifier = Modifier.padding(start = 6.dp))
                if (sh.deleted) Text("deleted", style = MaterialTheme.typography.labelSmall, color = ShotColors.Bad, modifier = Modifier.padding(start = 6.dp))
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** CSV export through the FileProvider (cache/exports only) and the system share sheet: no storage permission. */
private suspend fun shareCsv(context: Context, s: SessionEntity, shots: List<ShotEntity>, strings: List<StringRunEntity>) {
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.filter { it.name.endsWith(".csv") }?.forEach { it.delete() }
        val f = File(dir, "opendryfire-session-${s.id}.csv")
        fun cell(raw: String): String { // CSV injection guard + RFC 4180 quoting
            val v = if (raw.firstOrNull() in setOf('=', '+', '-', '@', '\t', '\r') && raw.toDoubleOrNull() == null) "'$raw" else raw
            return if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) '"' + v.replace("\"", "\"\"") + '"' else v
        }
        f.bufferedWriter().use { w ->
            w.write("session,started,target,drill,distance_m,print_scale\n")
            w.write("${s.id},${s.startedAt},${cell(s.targetId)},${cell(s.drillId)},${s.distanceM},${s.printScale}\n\n")
            w.write("shot,string,time_s,x_mm,y_mm,points,label,miss,heard,manual,deleted,confidence\n")
            val t0 = shots.firstOrNull()?.tNs ?: 0L
            for (h in shots) w.write("${h.index + 1},${h.stringIndex ?: ""},${"%.4f".format(Locale.ROOT, (h.tNs - t0) / 1e9)},${"%.2f".format(Locale.ROOT, h.realX)},${"%.2f".format(Locale.ROOT, h.realY)},${h.points},${cell(h.label)},${h.isMiss},${h.heard},${h.manual},${h.deleted},${"%.2f".format(Locale.ROOT, h.confidence)}\n")
            if (strings.isNotEmpty()) {
                w.write("\nstring,total_s,points,hits,misses,hit_factor,passed\n")
                for (r in strings) w.write("${r.index + 1},${r.totalNs?.let { "%.3f".format(Locale.ROOT, it / 1e9) } ?: ""},${r.points},${r.hits},${r.misses},${r.hitFactor ?: ""},${r.passed ?: ""}\n")
            }
        }
        f
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".exports", file)
    val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Export session"))
}
