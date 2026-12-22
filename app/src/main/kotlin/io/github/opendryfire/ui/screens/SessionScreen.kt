// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.opendryfire.container
import io.github.opendryfire.core.common.UnitFormat
import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.target.RegistrationKind
import io.github.opendryfire.core.drill.DrillState
import io.github.opendryfire.core.drill.ShotFlag
import io.github.opendryfire.core.drill.StringResult
import io.github.opendryfire.core.drill.UserCommand
import io.github.opendryfire.core.geometry.GroupStats
import io.github.opendryfire.session.CheckState
import io.github.opendryfire.session.Phase
import io.github.opendryfire.session.PreviewFrame
import io.github.opendryfire.session.SessionConfig
import io.github.opendryfire.session.SessionController
import io.github.opendryfire.session.SessionUiState
import io.github.opendryfire.ui.components.ChecklistRowView
import io.github.opendryfire.ui.components.Hit
import io.github.opendryfire.ui.components.StatTile
import io.github.opendryfire.ui.components.TargetView
import io.github.opendryfire.ui.components.TopBar
import io.github.opendryfire.ui.theme.LaserRed
import io.github.opendryfire.ui.theme.OdfIcons
import io.github.opendryfire.ui.theme.RangeColors
import io.github.opendryfire.ui.theme.ShotColors
import kotlinx.coroutines.launch

/** SCR-04…SCR-10 in one screen: the camera stays open across setup steps (IMPLEMENTATION_PLAN §12). */
@Composable
fun SessionScreen(config: SessionConfig, onExit: () -> Unit, onFinished: (Long?) -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (!granted) {
        PermissionScreen(onRequest = { launcher.launch(Manifest.permission.CAMERA) }, onBack = onExit)
        return
    }
    val app = context.container
    val vm: SessionController = viewModel(factory = viewModelFactory { initializer { SessionController(app, config) } })
    val st by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    KeepScreenOn()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var started = false
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_STOP -> vm.onLifecyclePause()
                Lifecycle.Event.ON_START -> { if (started) vm.onLifecycleResume(); started = true }
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    var confirmExit by remember { mutableStateOf(false) }
    BackHandler { if (st.phase == Phase.LIVE) confirmExit = true else onExit() }
    if (confirmExit) AlertDialog(
        onDismissRequest = { confirmExit = false },
        title = { Text("End session?") },
        text = { Text("Your shots are saved. You can review them in History.") },
        confirmButton = { TextButton(onClick = { confirmExit = false; scope.launch { onFinished(vm.finish()) } }) { Text("End and review") } },
        dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Keep shooting") } },
    )

    Surface(Modifier.fillMaxSize(), color = if (st.phase == Phase.LIVE && st.rangeLayout) Color.Black else MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            when (st.phase) {
                Phase.STARTING -> Centered("Opening the camera…")
                Phase.ERROR -> ErrorView(st.error ?: "Something went wrong", onExit)
                Phase.FRAMING -> FramingView(st, vm, onExit)
                Phase.MARKING -> MarkingView(st, vm)
                Phase.CHECKS -> ChecksView(st, vm)
                Phase.LIVE -> if (st.rangeLayout) RangeView(st, vm) else LiveView(st, vm) { scope.launch { onFinished(vm.finish()) } }
                Phase.FINISHED -> Centered("Saving…")
            }
        }
    }
}

@Composable
private fun KeepScreenOn() {
    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

@Composable
private fun Centered(text: String) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(text, style = MaterialTheme.typography.titleMedium) }

@Composable
private fun ErrorView(msg: String, onExit: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(OdfIcons.Warn, null, tint = ShotColors.Bad, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(12.dp))
        Text(msg, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onExit) { Text("Back") }
    }
}

/** SCR-20: camera permission with a rationale; no dead end (history and printing work without it). */
@Composable
fun PermissionScreen(onRequest: () -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(OdfIcons.Camera, null, tint = LaserRed, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(16.dp))
        Text("Camera access", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text("OpenDryFire watches the target with the camera to see where your laser hits. Frames are analysed on the phone and never saved or sent anywhere — the app has no internet access.",
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        Button(onClick = onRequest) { Text("Allow camera") }
        TextButton(onClick = onBack) { Text("Not now") }
    }
}

@Composable
private fun PreviewImage(pf: PreviewFrame?, modifier: Modifier = Modifier, overlay: @Composable (PreviewFrame) -> Unit = {}) {
    if (pf == null) { Box(modifier.fillMaxWidth().aspectRatio(0.75f).background(Color.Black), contentAlignment = Alignment.Center) { Text("…", color = Color.White) }; return }
    val ratio = pf.bitmap.width.toFloat() / pf.bitmap.height
    Box(modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(12.dp)).background(Color.Black)) {
        Image(pf.bitmap.asImageBitmap(), contentDescription = "Camera picture", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        overlay(pf)
    }
}

@Composable
private fun FramingView(st: SessionUiState, vm: SessionController, onExit: () -> Unit) {
    val reg = st.target?.registration
    TopBar("Frame the target", onBack = onExit)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
        Text(when (reg) {
            RegistrationKind.DOTS -> "Point the camera at the target so all 4 dots are in the picture. Zoom in until they fill most of it, then hold the phone still (a stand helps)."
            RegistrationKind.MARKERS -> "Point the camera at the whole sheet with all 4 black corner dots in the picture. Zoom in until the sheet fills most of it, then hold the phone still."
            else -> "Point the camera at the whole sheet, as straight-on as you can. Zoom in until the sheet fills most of the picture, then hold the phone still (a stand helps)."
        }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        PreviewImage(st.preview, Modifier.weight(1f, fill = false)) { pf -> st.autoQuad?.let { q -> FoundOutline(pf, q, st.autoAim) } }
        if (st.zoomMax > 1.01f) {
            Spacer(Modifier.height(8.dp))
            Text("Zoom %.1f×".format(st.zoom), style = MaterialTheme.typography.labelLarge)
            Slider(value = st.zoom, onValueChange = { vm.setZoom(it) }, valueRange = 1f..minOf(st.zoomMax, 8f))
        }
        Spacer(Modifier.height(12.dp))
        if (st.autoAvailable) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (st.autoQuad != null) OdfIcons.Check else OdfIcons.Crosshair, null, tint = if (st.autoQuad != null) ShotColors.Good else ShotColors.Neutral)
                Spacer(Modifier.width(8.dp))
                Text(st.autoStatus, style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { vm.confirmAuto() }, enabled = st.autoQuad != null, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Icon(OdfIcons.Check, null); Spacer(Modifier.width(8.dp)); Text("Use this target")
            }
            OutlinedButton(onClick = { vm.markByHand() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Mark by hand instead") }
            if (reg == RegistrationKind.DOTS && st.autoQuad == null) Text(
                "Not found? Draw 4 solid black dots (about 1 cm, a thick marker works) at the corners around the target, on white paper. Measure the distance between the dot centres and enter it when you start a session.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        } else {
            Button(onClick = { vm.freezeForMarking() }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Icon(OdfIcons.Crosshair, null); Spacer(Modifier.width(8.dp)); Text("Mark the target")
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** The found registration points (TL, TR, BR, BL) joined into an outline, plus the bull. */
@Composable
private fun FoundOutline(pf: PreviewFrame, quad: List<Vec2>, aim: Vec2?) {
    Canvas(Modifier.fillMaxSize()) {
        val pts = quad.map { p -> val (u, v) = pf.sensorToDisplay(p); Offset((u * size.width).toFloat(), (v * size.height).toFloat()) }
        for (i in pts.indices) drawLine(ShotColors.Good, pts[i], pts[(i + 1) % pts.size], 3.dp.toPx())
        pts.forEach { drawCircle(ShotColors.Good, 12.dp.toPx(), it, style = Stroke(3.dp.toPx())) }
        aim?.let { a -> val (u, v) = pf.sensorToDisplay(a); drawCircle(LaserRed, 10.dp.toPx(), Offset((u * size.width).toFloat(), (v * size.height).toFloat()), style = Stroke(2.dp.toPx())) }
    }
}

@Composable
private fun MarkingView(st: SessionUiState, vm: SessionController) {
    TopBar("Mark the target", onBack = { vm.remark() }) {
        IconButton(onClick = { vm.undoMark() }, enabled = st.marks.isNotEmpty()) { Icon(OdfIcons.Undo, "Undo last point") }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Text("${st.marks.size + 1}/4 · ${st.markHint}", modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.titleSmall)
        }
        st.markWarning?.let { Text(it, color = ShotColors.Warn, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
        Spacer(Modifier.height(8.dp))
        PreviewImage(st.frozen) { pf ->
            Canvas(Modifier.fillMaxSize().pointerInput(pf) {
                detectTapGestures { o -> vm.onMarkTap(o.x.toDouble() / size.width, o.y.toDouble() / size.height) }
            }) {
                st.marks.forEachIndexed { i, m ->
                    val (u, v) = pf.sensorToDisplay(m)
                    val c = Offset((u * size.width).toFloat(), (v * size.height).toFloat())
                    drawCircle(LaserRed, 14.dp.toPx(), c, style = Stroke(3.dp.toPx()))
                    drawCircle(LaserRed, 3.dp.toPx(), c)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(when (st.target?.registration) {
            RegistrationKind.MARKERS -> "Tip: tap right on the corner dot. The app snaps to its centre."
            RegistrationKind.DOTS -> "Tip: tap on each dot. The app snaps to its centre."
            else -> "Tip: tap exactly on the paper corner. Zoom in first if the corners are small."
        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChecksView(st: SessionUiState, vm: SessionController) {
    TopBar("Checks", onBack = { vm.remark() })
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.weight(1f)) { PreviewImage(st.preview) }
                Spacer(Modifier.width(12.dp))
                st.target?.let { t ->
                    Surface(Modifier.weight(1f).aspectRatio(0.8f), shape = RoundedCornerShape(12.dp), color = Color.White) {
                        TargetView(t, st.testShots.mapIndexed { i, s -> Hit(s.realMm, s.label, i == st.testShots.lastIndex, heard = s.heard) }, st.settings.caliberMm, Modifier.fillMaxSize().padding(4.dp))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        items(st.checks) { ChecklistRowView(it) }
        item {
            if (st.testWeak) Text("Some shots were only seen by the sensitive detector — the laser may be weak (battery?) or the room too bright.",
                color = ShotColors.Warn, style = MaterialTheme.typography.bodySmall)
            st.banner?.let { Text(it, color = ShotColors.Warn, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
            Spacer(Modifier.height(12.dp))
            val blocked = st.checks.any { it.state == CheckState.FAIL }
            Button(onClick = { vm.startLive() }, enabled = !blocked, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Icon(OdfIcons.Play, null); Spacer(Modifier.width(8.dp)); Text(if (st.testShots.size >= 3) "Start" else "Start without test shots")
            }
            if (blocked) Text("Fix the red items first.", style = MaterialTheme.typography.bodySmall, color = ShotColors.Bad)
            OutlinedButton(onClick = { vm.remark() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text(if (st.moved) "Find the target again" else "Re-mark the target") }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun elapsedNs(startNs: Long?): Long {
    val v by produceState(0L, startNs) {
        if (startNs == null) { value = 0L; return@produceState }
        while (true) { value = SystemClock.elapsedRealtimeNanos() - startNs; kotlinx.coroutines.delay(31) }
    }
    return v
}

/** Boottime ns at which the next round starts by itself, or null. */
private fun autoNextAt(s: DrillState): Long? = (s as? DrillState.StringDone)?.autoNextAtNs ?: (s as? DrillState.Finished)?.autoRestartAtNs

/** "Next in 3 s" while a round is about to start by itself, else the plain [label]. */
@Composable
private fun labelWithCountdown(s: DrillState, label: String): String {
    val at = autoNextAt(s)
    val left by produceState(0L, at) {
        while (at != null) { value = ((at - SystemClock.elapsedRealtimeNanos() + 999_999_999) / 1_000_000_000).coerceAtLeast(0); kotlinx.coroutines.delay(100) }
    }
    return if (at != null) "Next in $left s" else label
}

private fun stateLabel(s: DrillState): Pair<String, Color> = when (s) {
    DrillState.Idle -> "Ready" to ShotColors.Neutral
    is DrillState.MakeReady -> "Make ready" to RangeColors.Standby
    is DrillState.Standby -> "Standby…" to RangeColors.Standby
    is DrillState.Running -> (if (s.manualStart) "Shooting" else "GO") to RangeColors.Go
    is DrillState.StringDone -> "Done" to RangeColors.Done
    is DrillState.Finished -> "Drill complete" to RangeColors.Done
    is DrillState.Paused -> "Paused" to ShotColors.Warn
}

@Composable
private fun LiveView(st: SessionUiState, vm: SessionController, onFinish: () -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    TopBar(st.drill.name, onBack = null) {
        if (st.clickEnabled) Icon(OdfIcons.Ear, "Click confirmation on", tint = if ((st.clickHeardRate ?: 0.0) >= 0.6) ShotColors.Good else ShotColors.Neutral, modifier = Modifier.padding(8.dp))
        IconButton(onClick = { vm.toggleRangeLayout() }) { Icon(OdfIcons.Layout, "Range layout") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(OdfIcons.Gear, "More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(if (st.showCamera) "Hide camera picture" else "Show camera picture") }, leadingIcon = { Icon(OdfIcons.Camera, null) }, onClick = { menu = false; vm.toggleCamera() })
                DropdownMenuItem(text = { Text("Re-mark the target") }, leadingIcon = { Icon(OdfIcons.Crosshair, null) }, onClick = { menu = false; vm.remark() })
                DropdownMenuItem(text = { Text(if (st.recordingClip) "Recording debug clip…" else "Record 10 s debug clip") }, leadingIcon = { Icon(OdfIcons.Record, null) }, enabled = !st.recordingClip, onClick = { menu = false; vm.recordClip() })
                st.lastClip?.takeIf { !st.recordingClip && it.exists() }?.let { f ->
                    DropdownMenuItem(text = { Text("Share debug clip") }, leadingIcon = { Icon(OdfIcons.Share, null) }, onClick = {
                        menu = false
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".exports", f)
                        val send = Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(send, "Share debug clip"))
                    })
                }
            }
        }
    }
    val visibleShots = st.shots
    val currentString = (st.drillState as? DrillState.Running)?.stringIndex
    val stringShots = if (currentString != null) visibleShots.filter { it.stringIndex == currentString } else st.lastResult?.let { r -> visibleShots.filter { it.stringIndex == r.stringIndex } } ?: emptyList()
    val shownOnTarget = if (st.drill.isFreePractice) visibleShots.filter { it.stringIndex == st.group } else stringShots
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        st.banner?.let { b ->
            Surface(color = if (st.moved) ShotColors.Bad.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().clickable { vm.dismissBanner() }) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(b, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    if (st.moved) TextButton(onClick = { vm.remark() }) { Text("Find again") }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        st.possibleMisses.firstOrNull()?.let { pm ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(OdfIcons.Ear, null, tint = ShotColors.Warn); Spacer(Modifier.width(8.dp))
                    Text("Heard a shot that wasn't seen — count as miss?", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { vm.resolvePossibleMiss(pm.id, true) }) { Text("Miss") }
                    TextButton(onClick = { vm.resolvePossibleMiss(pm.id, false) }) { Text("Ignore") }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            st.target?.let { t ->
                Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(16.dp), color = Color.White) {
                    TargetView(t, shownOnTarget.mapIndexed { i, s -> Hit(s.realMm, s.label, i == shownOnTarget.lastIndex, ShotFlag.SUSPECT_LIGHT in s.flags, s.heard) }, st.settings.caliberMm, Modifier.fillMaxSize().padding(6.dp))
                }
            }
            if (st.showCamera) st.preview?.let { pf ->
                Box(Modifier.align(Alignment.TopEnd).padding(8.dp).width(96.dp)) { PreviewImage(pf) }
            }
        }
        Spacer(Modifier.height(8.dp))
        val (label, color) = stateLabel(st.drillState)
        val animated by animateColorAsState(color, label = "state")
        val elapsed = elapsedNs(st.stringStartNs)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(color = animated.copy(alpha = 0.22f), shape = RoundedCornerShape(50)) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(animated)); Spacer(Modifier.width(6.dp))
                    Text(labelWithCountdown(st.drillState, label), fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.weight(1f))
            if (!st.drill.isFreePractice) Text(if (st.stringStartNs != null) "%.2f s".format(elapsed / 1e9) else st.lastResult?.totalNs?.let { "%.2f s".format(it / 1e9) } ?: "", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        val pts = shownOnTarget.sumOf { it.points }
        val splits = shownOnTarget.zipWithNext { a, b -> b.tNs - a.tNs }
        val group = GroupStats.of(shownOnTarget.filter { !it.realMm.x.isNaN() }.map { it.realMm })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Shots", "${shownOnTarget.size}" + (st.drill.strings.firstOrNull()?.shots?.let { "/$it" } ?: ""), Modifier.weight(1f))
            StatTile("Score", if (pts % 1.0 == 0.0) "%.0f".format(pts) else "%.1f".format(pts), Modifier.weight(1f))
            StatTile(if (st.drill.isFreePractice) "Group" else "Last split",
                if (st.drill.isFreePractice) group?.let { UnitFormat.length(it.extremeSpread, st.settings.lengthUnit) } ?: "–" else splits.lastOrNull()?.let { "%.2f".format(it / 1e9) } ?: "–", Modifier.weight(1f))
        }
        st.lastResult?.takeIf { st.drillState is DrillState.StringDone || st.drillState is DrillState.Finished }?.let { ResultLine(it) }
        Spacer(Modifier.height(8.dp))
        Controls(st, vm, onFinish)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ResultLine(r: StringResult) {
    val first = r.firstShotNs?.let { f -> r.startNs?.let { (f - it) / 1e9 } }
    Text(buildString {
        append("String ${r.stringIndex + 1}: ")
        r.totalNs?.let { append("%.2f s · ".format(it / 1e9)) }
        first?.let { append("first %.2f s · ".format(it)) }
        append("${r.hits} hits")
        if (r.misses > 0) append(", ${r.misses} miss")
        r.hitFactor?.let { append(" · HF %.2f".format(it)) }
        if (r.early > 0) append(" · ${r.early} early")
        r.passed?.let { append(if (it) " · PASS" else " · fail") }
    }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun Controls(st: SessionUiState, vm: SessionController, onFinish: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (st.drill.isFreePractice) {
            FilledTonalButton(onClick = { vm.newGroup() }, modifier = Modifier.weight(1f).height(56.dp)) { Icon(OdfIcons.Plus, null); Spacer(Modifier.width(6.dp)); Text("New group") }
        } else {
            val running = st.drillState is DrillState.Running || st.drillState is DrillState.Standby || st.drillState is DrillState.MakeReady ||
                autoNextAt(st.drillState) != null // Stop also cancels the automatic next round
            Button(
                onClick = { vm.command(if (running) UserCommand.STOP else UserCommand.START_NEXT) },
                colors = if (running) ButtonDefaults.buttonColors(containerColor = ShotColors.Bad) else ButtonDefaults.buttonColors(),
                modifier = Modifier.weight(1.4f).height(64.dp),
            ) {
                Icon(if (running) OdfIcons.Stop else OdfIcons.Play, null); Spacer(Modifier.width(8.dp))
                Text(if (running) "Stop" else if (st.drillState is DrillState.StringDone || st.drillState is DrillState.Finished) "Next" else "Start", fontSize = 18.sp)
            }
            OutlinedButton(onClick = { vm.command(UserCommand.REDO) }, enabled = st.drillState is DrillState.StringDone || st.drillState is DrillState.Finished,
                modifier = Modifier.weight(1f).height(64.dp)) { Icon(OdfIcons.Redo, null); Spacer(Modifier.width(4.dp)); Text("Redo") }
        }
        OutlinedButton(onClick = onFinish, modifier = Modifier.height(if (st.drill.isFreePractice) 56.dp else 64.dp)) { Text("Finish") }
    }
    if (!st.drill.isFreePractice) Text("Volume up = start · volume down = stop", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
}

/** Range layout (U4/U8): big, high-contrast, readable at 5 m; state as a full-screen colour band. */
@Composable
private fun RangeView(st: SessionUiState, vm: SessionController) {
    val (label, color) = stateLabel(st.drillState)
    val animated by animateColorAsState(color, label = "range")
    val current = if (st.drill.isFreePractice) st.group else (st.drillState as? DrillState.Running)?.stringIndex ?: st.lastResult?.stringIndex
    val shots = st.shots.filter { it.stringIndex == current }
    val elapsed = elapsedNs(st.stringStartNs)
    Column(Modifier.fillMaxSize().clickable { vm.toggleRangeLayout() }) {
        Box(Modifier.fillMaxWidth().height(64.dp).background(animated), contentAlignment = Alignment.Center) {
            Text(labelWithCountdown(st.drillState, label).uppercase(), color = Color.Black, fontSize = 32.sp, fontWeight = FontWeight.Black)
        }
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(shots.lastOrNull()?.label ?: "–", color = Color.White, fontSize = 120.sp, fontWeight = FontWeight.Black)
            Text("${shots.size} shots · %.0f pts".format(shots.sumOf { it.points }), color = Color.White, fontSize = 32.sp)
            val t = st.stringStartNs?.let { elapsed } ?: st.lastResult?.totalNs
            if (t != null && !st.drill.isFreePractice) Text("%.2f s".format(t / 1e9), color = ShotColors.Latest, fontSize = 56.sp, fontWeight = FontWeight.Bold)
            shots.zipWithNext { a, b -> b.tNs - a.tNs }.lastOrNull()?.let { Text("split %.2f".format(it / 1e9), color = Color.LightGray, fontSize = 28.sp) }
        }
        Text("Tap anywhere for the normal view", color = Color.Gray, modifier = Modifier.align(Alignment.CenterHorizontally).padding(12.dp))
    }
}
