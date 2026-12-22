// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.opendryfire.container
import io.github.opendryfire.core.drill.BuiltInDrills
import io.github.opendryfire.core.drill.DrillDefinition
import io.github.opendryfire.core.target.BuiltInTargets
import io.github.opendryfire.core.target.TargetDefinition
import io.github.opendryfire.data.AppSettings
import io.github.opendryfire.data.SessionStatus
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.content.FileProvider
import io.github.opendryfire.render.TargetExporter
import io.github.opendryfire.render.TargetRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.opendryfire.render.TargetPrinter
import io.github.opendryfire.session.SavedSetup
import io.github.opendryfire.session.SessionConfig
import io.github.opendryfire.ui.components.ActionCard
import io.github.opendryfire.ui.components.SectionTitle
import io.github.opendryfire.ui.components.TargetView
import io.github.opendryfire.ui.components.TopBar
import io.github.opendryfire.ui.theme.LaserGlow
import io.github.opendryfire.ui.theme.LaserRed
import io.github.opendryfire.ui.theme.OdfIcons
import io.github.opendryfire.ui.theme.ShotColors
import kotlinx.serialization.json.Json
import java.text.DateFormat
import java.util.Date

@Composable
fun Screen(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) { content() }
    }
}

/** SCR-01 / SCR-01b: first start — what the app is, and dry-fire safety. Must be accepted once. */
@Composable
fun OnboardingScreen(onAccept: () -> Unit) = Screen {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Spacer(Modifier.height(24.dp))
        Box(Modifier.size(88.dp).clip(CircleShape).background(Brush.radialGradient(listOf(LaserGlow, Color.Transparent))), contentAlignment = Alignment.Center) {
            Icon(OdfIcons.Target, null, tint = LaserRed, modifier = Modifier.size(56.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text("OpenDryFire", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text("Laser dry-fire training with your phone's camera. Free, open source, offline.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(OdfIcons.Shield, null, tint = ShotColors.Warn); Spacer(Modifier.width(8.dp))
            Text("Safety first", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(8.dp))
        listOf(
            "Dry fire only. Unload the firearm and check it twice. Keep all live ammunition in another room.",
            "Treat every gun as loaded. Never point it at anything you are not willing to destroy — choose a safe backstop.",
            "This app cannot detect live fire. Never place the phone downrange of a live firearm.",
            "Never look into the laser and never point it at people or animals.",
        ).forEach { Row(Modifier.padding(vertical = 4.dp)) { Text("•  "); Text(it) } }
        Spacer(Modifier.height(16.dp))
        Text("Privacy: the app has no internet permission. Camera and (optional) microphone are analysed on the phone and never saved unless you record a debug clip yourself.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAccept, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("I understand — let's start") }
    }
}

/** SCR-02 Home. */
@Composable
fun HomeScreen(
    onQuickStart: (SessionConfig) -> Unit, onNew: () -> Unit, onHistory: () -> Unit, onTargets: () -> Unit, onDrills: () -> Unit,
    onProfiler: () -> Unit, onSettings: () -> Unit, onHelp: () -> Unit, onDiagnostics: () -> Unit, onSummary: (Long) -> Unit,
) = Screen {
    val c = LocalContext.current.container
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var quick by remember { mutableStateOf<Pair<SessionConfig, String>?>(null) }
    var unfinished by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(settings.lastSetupId) {
        quick = settings.lastSetupId?.let { id ->
            c.sessions.setups.get(id)?.let { e ->
                runCatching { Json { ignoreUnknownKeys = true }.decodeFromString(SavedSetup.serializer(), e.json) }.getOrNull()?.let { s ->
                    SessionConfig(s.targetId, s.printScale, s.distanceM, BuiltInDrills.FREE_PRACTICE_ID, reuseSetupId = id) to
                        (BuiltInTargets.resolve(s.targetId)?.name ?: s.targetId) + " · used " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(e.lastUsedAt))
                }
            }
        }
        unfinished = c.sessions.sessions.unfinished()?.takeIf { it.status == SessionStatus.INTERRUPTED }?.id
    }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(OdfIcons.Target, null, tint = LaserRed, modifier = Modifier.size(30.dp)); Spacer(Modifier.width(10.dp))
        Text("OpenDryFire", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        IconButton(onClick = onHelp) { Icon(OdfIcons.Help, "Help") }
        IconButton(onClick = onSettings) { Icon(OdfIcons.Gear, "Settings") }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        unfinished?.let { id -> ActionCard("Unfinished session", "It was interrupted — review what you shot", OdfIcons.History, accent = ShotColors.Warn) { onSummary(id) } }
        quick?.let { (cfg, sub) ->
            Surface(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).clickable { onQuickStart(cfg) }, shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(OdfIcons.Bolt, null, tint = LaserRed, modifier = Modifier.size(36.dp)); Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Quick start", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("Same setup as last time · $sub", style = MaterialTheme.typography.bodySmall)
                    }
                    Icon(OdfIcons.Play, null)
                }
            }
        }
        ActionCard("New session", "Choose target, drill and distance", OdfIcons.Crosshair, onClick = onNew)
        ActionCard("Drills", "Timed strings, par times, Bill drill…", OdfIcons.Stopwatch, accent = ShotColors.Good, onClick = onDrills)
        ActionCard("History", "Past sessions, groups and scores", OdfIcons.History, accent = MaterialTheme.colorScheme.secondary, onClick = onHistory)
        ActionCard("Targets & printing", "Print or share targets with corner dots", OdfIcons.Print, accent = ShotColors.Latest, onClick = onTargets)
        ActionCard("Laser profiler", settings.laserProfile?.let { "Measured: ${it.color.name.lowercase()} · ${it.pulseMeanNs / 1_000_000} ms pulse" } ?: "Measure your laser once for best detection",
            OdfIcons.Laser, accent = LaserRed, onClick = onProfiler)
        ActionCard("Diagnostics", "Camera, microphone and detection details", OdfIcons.Pulse, accent = ShotColors.Neutral, onClick = onDiagnostics)
    }
}

/** SCR-03 New session. */
@Composable
fun NewSessionScreen(presetDrill: String?, onBack: () -> Unit, onStart: (SessionConfig) -> Unit) = Screen {
    val c = LocalContext.current.container
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf(BuiltInTargets.all.first()) }
    var drill by remember { mutableStateOf(BuiltInDrills.byId(presetDrill ?: "") ?: BuiltInDrills.freePractice) }
    var scale by remember { mutableDoubleStateOf(1.0) }
    var distanceText by remember { mutableStateOf("5") }
    /** 0 = printed target, 1 = any sheet (tap corners), 2 = own target with 4 dots (US-39). */
    var mode by remember { mutableIntStateOf(0) }
    var sheetW by remember { mutableStateOf("210") }
    var sheetH by remember { mutableStateOf("297") }
    var dotsW by remember { mutableStateOf("") }
    var dotsH by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { val st = c.settings.current(); if (dotsW.isEmpty()) dotsW = st.dotsWidthMm.toString(); if (dotsH.isEmpty()) dotsH = st.dotsHeightMm.toString() }
    LaunchedEffect(drill) { drill.targetIds.firstOrNull()?.let { id -> BuiltInTargets.byId(id)?.let { target = it; mode = 0 } } }
    TopBar("New session", onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        SectionTitle("Target")
        ChoiceRow("Your target with 4 dots", "Any target: draw 4 black dots around it. The app finds them by itself.", selected = mode == 2) { mode = 2; scale = 1.0 }
        if (mode == 2) {
            Text("Draw 4 solid black dots (about 1 cm) in a rectangle around the target, on white paper. Measure the distance between the dot centres:",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(dotsW, { dotsW = it.filter(Char::isDigit).take(4) }, label = { Text("Across mm") }, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                OutlinedTextField(dotsH, { dotsH = it.filter(Char::isDigit).take(4) }, label = { Text("Down mm") }, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            }
        }
        BuiltInTargets.all.forEach { t ->
            ChoiceRow(t.name, t.description, selected = mode == 0 && target.id == t.id) { target = t; mode = 0; scale = scale.coerceAtMost(t.maxPrintScale()) }
        }
        ChoiceRow("Any sheet of paper", "No printing needed — tap its 4 corners. Group size only.", selected = mode == 1) { mode = 1; scale = 1.0 }
        if (mode == 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(sheetW, { sheetW = it.filter(Char::isDigit).take(4) }, label = { Text("Width mm") }, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            OutlinedTextField(sheetH, { sheetH = it.filter(Char::isDigit).take(4) }, label = { Text("Height mm") }, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
        }
        if (mode == 0) {
            SectionTitle("Print scale")
            val max = target.maxPrintScale()
            Text(if (scale >= 0.999) "Real size" else "%.0f %% — simulates %.0f %% of your distance".format(scale * 100, 100 / scale), style = MaterialTheme.typography.bodyMedium)
            Slider(value = scale.toFloat(), onValueChange = { scale = (Math.round(it * 20) / 20.0).coerceIn(0.1, max) }, valueRange = 0.1f..max.toFloat())
            Text("Print the target at the same scale (Targets & printing).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SectionTitle("Your distance to the target")
        OutlinedTextField(distanceText, { distanceText = it.filter { ch -> ch.isDigit() || ch == '.' }.take(5) }, label = { Text("metres") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        SectionTitle("Drill")
        val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
        BuiltInDrills.all.forEach { d ->
            ChoiceRow(d.name, d.description, selected = drill.id == d.id) { drill = d }
            if (d.id == BuiltInDrills.DRAW_ID && drill.id == d.id) DrawRepeatRows(settings) { f -> scope.launch { c.settings.update(f) } }
        }
        Spacer(Modifier.height(16.dp))
        val dist = distanceText.toDoubleOrNull()?.takeIf { it in 0.5..100.0 }
        val w = sheetW.toDoubleOrNull()?.takeIf { it in 50.0..2000.0 }
        val h = sheetH.toDoubleOrNull()?.takeIf { it in 50.0..2000.0 }
        val dw = dotsW.toDoubleOrNull()?.takeIf { it in 20.0..2000.0 }
        val dh = dotsH.toDoubleOrNull()?.takeIf { it in 20.0..2000.0 }
        val ok = dist != null && when (mode) { 1 -> w != null && h != null; 2 -> dw != null && dh != null; else -> true }
        Button(onClick = {
            val id = when (mode) {
                1 -> BuiltInTargets.anySheet(w!!, h!!).id
                2 -> { scope.launch { c.settings.update { it.copy(dotsWidthMm = dw!!.toInt(), dotsHeightMm = dh!!.toInt()) } }; BuiltInTargets.dots(dw!!, dh!!).id }
                else -> target.id
            }
            onStart(SessionConfig(id, if (mode == 0) scale else 1.0, dist!!, drill.id))
        }, enabled = ok, modifier = Modifier.fillMaxWidth().height(56.dp)) { Icon(OdfIcons.Camera, null); Spacer(Modifier.width(8.dp)); Text("Set up the camera") }
        if (!ok) Text("Enter a distance of 0.5–100 m" + when (mode) { 1 -> " and a sheet size of 50–2000 mm"; 2 -> " and a dot spacing of 20–2000 mm"; else -> "" },
            style = MaterialTheme.typography.bodySmall, color = ShotColors.Bad)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ChoiceRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** SCR-13 History. */
@Composable
fun HistoryScreen(onBack: () -> Unit, onOpen: (Long) -> Unit) = Screen {
    val c = LocalContext.current.container
    val rows by c.sessions.sessions.observeAll().collectAsStateWithLifecycle(emptyList())
    TopBar("History", onBack)
    if (rows.isEmpty()) Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text("No sessions yet. Your shots will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(rows, key = { it.id }) { r ->
            val name = BuiltInTargets.resolve(r.targetId)?.name ?: r.targetId
            val drill = BuiltInDrills.byId(r.drillId)?.name ?: r.drillId
            ActionCard("$drill · ${r.shots} shots · %.0f pts".format(r.points),
                "$name · " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.startedAt)) + if (r.status == SessionStatus.INTERRUPTED) " · interrupted" else "",
                OdfIcons.Target) { onOpen(r.id) }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

/** SCR-14 Targets & print (T4, T8). */
@Composable
fun TargetsScreen(onBack: () -> Unit) = Screen {
    val context = LocalContext.current
    var selected by remember { mutableStateOf<TargetDefinition?>(null) }
    var scale by remember { mutableDoubleStateOf(1.0) }
    var sharing by remember { mutableStateOf(false) }
    var shareError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    TopBar(selected?.name ?: "Targets & printing", onBack = { if (selected != null) selected = null else onBack() })
    val t = selected
    if (t == null) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BuiltInTargets.all.forEach { tt ->
                Surface(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable { selected = tt; scale = 1.0.coerceAtMost(tt.maxPrintScale()) },
                    shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Surface(Modifier.size(84.dp), shape = RoundedCornerShape(12.dp), color = Color.White) { TargetView(tt, emptyList(), 0.0, Modifier.fillMaxSize().padding(4.dp)) }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(tt.name, style = MaterialTheme.typography.titleMedium)
                            Text(tt.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            // The whole sheet as it prints: artwork at the chosen scale and the 4 corner dots the app registers on.
            Surface(Modifier.fillMaxWidth(0.8f).align(Alignment.CenterHorizontally).aspectRatio((t.sheet.widthMm / t.sheet.heightMm).toFloat()),
                shape = RoundedCornerShape(6.dp), color = Color.White, shadowElevation = 2.dp) {
                Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Printed sheet of ${t.name} with 4 corner dots" }) {
                    val perMm = minOf(size.width / t.sheet.widthMm, size.height / t.sheet.heightMm).toFloat()
                    drawIntoCanvas { TargetRenderer.drawSheet(it.nativeCanvas, t, scale, perMm, 0f, 0f) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(t.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
            t.nominalDistanceM?.let { Text("Real size is meant for %.0f m.".format(it), style = MaterialTheme.typography.bodySmall) }
            SectionTitle("Print scale")
            Text(if (scale >= 0.999) "Real size" else "%.0f %% — at 5 m it looks like %.1f m".format(scale * 100, 5 / scale))
            Slider(value = scale.toFloat(), onValueChange = { scale = (Math.round(it * 20) / 20.0).coerceIn(0.1, t.maxPrintScale()) }, valueRange = 0.1f..t.maxPrintScale().toFloat())
            Spacer(Modifier.height(8.dp))
            Button(onClick = { TargetPrinter.print(context, t, scale) }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Icon(OdfIcons.Print, null); Spacer(Modifier.width(8.dp)); Text("Print") }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { shareTarget(context, scope, t, scale, pdf = true) { b, e -> sharing = b; shareError = e } }, enabled = !sharing,
                    modifier = Modifier.weight(1f).height(52.dp)) { Text("Share PDF") }
                OutlinedButton(onClick = { shareTarget(context, scope, t, scale, pdf = false) { b, e -> sharing = b; shareError = e } }, enabled = !sharing,
                    modifier = Modifier.weight(1f).height(52.dp)) { Text(if (sharing) "Preparing…" else "Share image") }
            }
            shareError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
            Text("Send the target to a computer (Signal, email…) and print it there at 100 % / actual size. The PDF is an exact-size A4 page; the image is the same page at 300 dpi.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.Top) {
                Icon(OdfIcons.Ruler, null, tint = ShotColors.Latest); Spacer(Modifier.width(8.dp))
                Text("Print at 100 % (\"actual size\", no fit-to-page). Then measure the 100 mm bar: if it isn't 100 mm, scoring still works (the dots scale too), only distances in mm are off.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Renders the target as PDF or PNG off the main thread and opens the share sheet (FileProvider, cache/exports only). */
private fun shareTarget(context: Context, scope: CoroutineScope, t: TargetDefinition, scale: Double, pdf: Boolean, status: (busy: Boolean, error: String?) -> Unit) {
    status(true, null)
    scope.launch {
        var error: String? = null
        try {
            val file = withContext(Dispatchers.Default) {
                runCatching { if (pdf) TargetExporter.pdf(context, t, scale) else TargetExporter.png(context, t, scale) }.getOrNull()
            }
            if (file == null) {
                error = "Couldn't create the file. Try the other format, or Print."
                return@launch
            }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".exports", file)
            val mime = if (pdf) "application/pdf" else "image/png"
            val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_TITLE, file.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(file.name, uri) // lets the share sheet show a preview
            context.startActivity(Intent.createChooser(send, "Share ${t.name}"))
        } catch (e: ActivityNotFoundException) {
            error = "No app on this phone can receive the file."
        } finally {
            status(false, error)
        }
    }
}

/** SCR-15 Drill library. */
@Composable
fun DrillsScreen(onBack: () -> Unit, onPick: (DrillDefinition) -> Unit) = Screen {
    TopBar("Drills", onBack)
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(BuiltInDrills.all, key = { it.id }) { d ->
            val details = buildList {
                d.strings.first().shots?.let { add("$it shots") }
                if (d.repeat > 1) add("×${d.repeat}")
                d.strings.first().parTimesMs.firstOrNull()?.let { add("par %.1f s".format(it / 1000.0)) }
                d.pass?.maxTimeMs?.let { add("goal < %.1f s".format(it / 1000.0)) }
            }.joinToString(" · ")
            ActionCard(d.name, d.description + if (details.isNotEmpty()) "\n$details" else "",
                if (d.isFreePractice) OdfIcons.Target else OdfIcons.Stopwatch, accent = if (d.isFreePractice) LaserRed else ShotColors.Good) { onPick(d) }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

/** SCR-19 Help (offline). */
@Composable
fun HelpScreen(onBack: () -> Unit, onSafety: () -> Unit) = Screen {
    TopBar("Help", onBack)
    val articles = listOf(
        "Getting started" to "1) Print a target (Targets & printing) at 100 %. 2) Tape it at eye level on a safe backstop. 3) Put the phone on a stand 1–3 m from the target, or next to you. 4) New session → frame the target → the app finds the 4 black corner dots, you confirm → fire 3 test shots (one on the black) → Start.",
        "Your own target (4 dots)" to "Use any paper target: draw 4 solid black dots (about 1 cm, a thick marker works) in a rectangle around it, on white paper, and measure the distance between the dot centres. Choose \"Your target with 4 dots\" and enter the two distances. The app finds the dots and the bull by itself; you only confirm the green outline. Scoring is group size only.",
        "Shots are not detected" to "Check the laser battery and that the dot is inside the sheet. Dim very bright light (sun on the paper). Zoom in so the sheet fills the picture. Run the laser profiler once. On black areas the dot is much dimmer — the test shots calibrate for it.",
        "Phantom shots" to "Lamps that blink (router LEDs, TVs) are masked after a few repeats. Your own shadow on the target is fine — it changes slowly and has no colour, while a shot is a short red flash. A strong light switching on is ignored automatically. A hand, sleeve or body moving in front of the target is ignored too: a laser dot lights up on a still background. For the fewest false shots, turn on click confirmation in Settings: then only shots with a trigger click count.",
        "Timing seems off" to "Use the phone speaker, not Bluetooth headphones (they add 0.15–0.3 s). Battery saver mode halves the frame rate (timing ±17 ms). With click confirmation on, times are refined by the trigger sound.",
        "Click confirmation" to "When enabled in Settings, the microphone listens for the trigger click. With \"Count only shots with a click\" (on by default) a spot counts only when its click is heard, so shots appear about half a second later. A click without a visible dot is offered as a possible miss. If the phone can't hear your trigger (too far, loud room), the app tells you; move the phone closer or turn that option off. Sound is analysed on the phone and never saved.",
        "Target moved" to "Small shifts (the stand sagging, a light bump) are followed automatically. If the paper or the phone moves more, the app pauses and asks you to find the target again, so the scores stay accurate.",
        "Debug recording" to "For bug reports (temporary): Settings → Debugging records what the camera sees and the microphone hears to Movies/OpenDryFire, with an event log in Download/OpenDryFire. Send these files with your report. Turn it off afterwards — the videos are large.",
        "Privacy" to "The app has no internet permission. Nothing leaves your phone unless you export or share it yourself.",
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        articles.forEach { (title, body) ->
            SectionTitle(title)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onSafety, modifier = Modifier.fillMaxWidth()) { Icon(OdfIcons.Shield, null); Spacer(Modifier.width(8.dp)); Text("Safety rules") }
        Spacer(Modifier.height(16.dp))
        Text("OpenDryFire is free software (GPL-3.0-or-later).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
    }
}
