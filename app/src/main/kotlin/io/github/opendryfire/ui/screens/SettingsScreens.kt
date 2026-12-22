// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.opendryfire.BuildConfigInfo
import io.github.opendryfire.audio.MicClickSource
import io.github.opendryfire.container
import io.github.opendryfire.core.common.AngleUnit
import io.github.opendryfire.core.common.LengthUnit
import io.github.opendryfire.core.common.MainsFrequency
import io.github.opendryfire.core.detect.ExposurePlanner
import io.github.opendryfire.data.AppSettings
import io.github.opendryfire.debug.DebugRecorder
import io.github.opendryfire.ui.components.SectionTitle
import io.github.opendryfire.ui.components.TopBar
import io.github.opendryfire.ui.theme.OdfIcons
import io.github.opendryfire.ui.theme.ShotColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
private fun SwitchRow(title: String, subtitle: String = "", checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> ChipRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (v, label) -> FilterChip(selected = v == selected, onClick = { onSelect(v) }, label = { Text(label) }) }
    }
}

/** Draw drill: automatic next round and its pause; shown in Settings and when the drill is chosen. */
@Composable
fun DrawRepeatRows(s: AppSettings, upd: ((AppSettings) -> AppSettings) -> Unit) {
    SwitchRow("Draw drill: next round by itself", "After each shot, wait and start the next round. No need to press Start.", s.drawRepeat) { v -> upd { it.copy(drawRepeat = v) } }
    if (s.drawRepeat) {
        Text("Pause before the next round: %.0f s".format(s.drawRepeatDelayMs / 1000.0))
        Slider(value = s.drawRepeatDelayMs / 1000f, onValueChange = { v -> upd { it.copy(drawRepeatDelayMs = Math.round(v) * 1000L) } }, valueRange = 2f..30f)
    }
}

/** SCR-18 Settings. Behaviour trade-offs (battery, precision) are user choices here. */
@Composable
fun SettingsScreen(onBack: () -> Unit) = Screen {
    val context = LocalContext.current
    val c = context.container
    val scope = rememberCoroutineScope()
    val s by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    fun upd(block: (AppSettings) -> AppSettings) { scope.launch { c.settings.update(block) } }
    var micDenied by remember { mutableStateOf(false) }
    var confirmWipe by remember { mutableStateOf(false) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        micDenied = !ok
        if (ok) upd { it.copy(clickConfirmation = true) }
    }
    val debugMicLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    TopBar("Settings", onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        SectionTitle("Battery & performance")
        SwitchRow("Battery saver", "30 fps instead of 60: about half the processing and heat. Shot timing ±17 ms instead of ±8 ms.", s.batterySaver) { v -> upd { it.copy(batterySaver = v) } }
        SwitchRow("Camera picture while shooting", "Off saves battery; the rendered target with your hits is always shown.", s.showCameraLive) { v -> upd { it.copy(showCameraLive = v) } }

        SectionTitle("Click confirmation (microphone)")
        SwitchRow("Confirm shots by the trigger click",
            "The microphone listens for the click to confirm shots, refine their time and spot misses off the target. Sound is analysed on the phone and never saved.",
            s.clickConfirmation) { v ->
            if (!v) upd { it.copy(clickConfirmation = false) }
            else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) upd { it.copy(clickConfirmation = true) }
            else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        if (micDenied) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Microphone permission denied.", color = ShotColors.Bad, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) } }) { Text("Open settings") }
        }
        if (s.clickConfirmation) {
            SwitchRow("Count only shots with a click",
                "A shot counts only when its trigger click is heard. Stops a hand or sleeve in front of the target from counting. Shots appear about half a second later. Turn off if the phone can't hear your trigger.",
                s.clickRequired) { v -> upd { it.copy(clickRequired = v) } }
            SwitchRow("Ask about heard-but-not-seen shots", "Offer to count them as misses.", s.askHeardNotSeen) { v -> upd { it.copy(askHeardNotSeen = v) } }
        }

        SectionTitle("Timer")
        SwitchRow("Beeps", checked = s.sound) { v -> upd { it.copy(sound = v) } }
        SwitchRow("Prefer phone speaker", "Bluetooth headphones add 0.15–0.3 s delay to the start beep.", s.preferSpeaker) { v -> upd { it.copy(preferSpeaker = v) } }
        Text("Random start delay: %.1f–%.1f s".format(s.randomDelayMinMs / 1000.0, s.randomDelayMaxMs / 1000.0), modifier = Modifier.padding(top = 8.dp))
        RangeSlider(value = s.randomDelayMinMs / 1000f..s.randomDelayMaxMs / 1000f, onValueChange = { r ->
            upd { it.copy(randomDelayMinMs = (r.start * 2).toInt() * 500L, randomDelayMaxMs = (r.endInclusive * 2).toInt() * 500L) }
        }, valueRange = 0f..10f, steps = 19)
        SwitchRow("Auto-repeat strings", "Start the next string automatically after a pause.", s.autoRepeat) { v -> upd { it.copy(autoRepeat = v) } }
        if (s.autoRepeat) {
            Text("Pause between strings: %.0f s".format(s.autoRepeatDelayMs / 1000.0))
            Slider(value = s.autoRepeatDelayMs / 1000f, onValueChange = { v -> upd { it.copy(autoRepeatDelayMs = v.toLong() * 1000) } }, valueRange = 2f..30f)
        }

        DrawRepeatRows(s) { f -> upd(f) }

        SectionTitle("Feedback & display")
        SwitchRow("Vibrate on each shot", checked = s.haptics) { v -> upd { it.copy(haptics = v) } }
        SwitchRow("Range layout by default", "Big numbers readable from 5 m.", s.rangeLayoutDefault) { v -> upd { it.copy(rangeLayoutDefault = v) } }
        SwitchRow("Dark theme", "Easier on the eyes in a dim room; saves power on OLED screens.", s.darkTheme) { v -> upd { it.copy(darkTheme = v) } }

        SectionTitle("Debugging (temporary)")
        SwitchRow("Record video and sound of each session",
            if (DebugRecorder.supported) "For bug reports: saves what the camera sees and the microphone hears to Movies/OpenDryFire (in your gallery), plus an event log in Download/OpenDryFire. About 100 MB per minute. Nothing is sent anywhere. Turn it off when you are done."
            else "Needs Android 10 or newer.",
            s.debugRecording && DebugRecorder.supported) { v ->
            if (!DebugRecorder.supported) return@SwitchRow
            upd { it.copy(debugRecording = v) }
            // Sound is optional: without the microphone permission the video is recorded silent.
            if (v && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) debugMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }

        SectionTitle("Units & region")
        ChipRow("Length", listOf(LengthUnit.MM to "mm", LengthUnit.CM to "cm", LengthUnit.INCH to "inch"), s.lengthUnit) { v -> upd { it.copy(lengthUnit = v) } }
        ChipRow("Angle", listOf(AngleUnit.MOA to "MOA", AngleUnit.MIL to "MIL"), s.angleUnit) { v -> upd { it.copy(angleUnit = v) } }
        ChipRow("Mains frequency (light flicker)", listOf(MainsFrequency.HZ_50 to "50 Hz", MainsFrequency.HZ_60 to "60 Hz"), s.mains) { v -> upd { it.copy(mains = v) } }
        Text("Caliber for scoring: %.1f mm".format(s.caliberMm), modifier = Modifier.padding(top = 8.dp))
        Slider(value = s.caliberMm.toFloat(), onValueChange = { v -> upd { it.copy(caliberMm = Math.round(v * 10) / 10.0) } }, valueRange = 4.5f..12f)

        SectionTitle("Laser")
        Text(s.laserProfile?.let { "Measured ${it.color.name.lowercase()} laser, pulse ${it.pulseMeanNs / 1_000_000} ms (${it.shots} shots at %.0f fps)".format(it.measuredAtFps) } ?: "Not measured yet.",
            style = MaterialTheme.typography.bodySmall)
        Text(s.calibration?.let { "Sensitivity calibrated from test shots (threshold ${it.tAbs}, colour ${it.tColor})." } ?: "Sensitivity: defaults.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { upd { it.copy(laserProfile = null, calibration = null) } }, modifier = Modifier.padding(top = 6.dp)) { Text("Reset laser measurements") }

        SectionTitle("Data")
        OutlinedButton(onClick = { confirmWipe = true }) { Icon(OdfIcons.Trash, null); Spacer(Modifier.width(6.dp)); Text("Delete all sessions") }
        if (confirmWipe) AlertDialog(onDismissRequest = { confirmWipe = false }, title = { Text("Delete everything?") },
            text = { Text("All sessions, shots and saved setups are removed permanently.") },
            confirmButton = { TextButton(onClick = { confirmWipe = false; scope.launch { c.sessions.deleteAll(); c.settings.update { it.copy(lastSetupId = null) } } }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmWipe = false }) { Text("Cancel") } })

        SectionTitle("About")
        Text("OpenDryFire ${BuildConfigInfo.versionName(context)} · GPL-3.0-or-later", style = MaterialTheme.typography.bodyMedium)
        Text("This app has no internet permission. Your data stays on this phone and is excluded from cloud backups.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Free software: you may use, study, share and change it under the GPL. See the project README for the source.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(32.dp))
    }
}

/** SCR-17 Diagnostics: what this phone can do (DEVICE_PORTING §6). */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) = Screen {
    val context = LocalContext.current
    val c = context.container
    val s by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var lines by remember { mutableStateOf(listOf("Reading…")) }
    var micFloor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(s) {
        val out = ArrayList<String>()
        out += "Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val id = c.cameras.backCameraId()
        if (id == null) out += "Camera: none" else runCatching {
            val caps = c.cameras.capabilities(id)
            out += "Camera $id: ${caps.hardwareLevelName}, manual sensor ${caps.manualSensor}, timestamps ${if (caps.timestampRealtime) "REALTIME" else "UNKNOWN (mapped)"}"
            out += "Orientation ${caps.sensorOrientation}°, zoom up to %.1f×, focal ${caps.focalLengthsMm.joinToString()} mm".format(caps.zoomMax)
            out += "FPS ranges: " + caps.aeFpsRanges.joinToString { "${it.first}-${it.last}" }
            caps.exposureRangeNs?.let { out += "Exposure %.3f–%.0f ms".format(it.first / 1e6, it.last / 1e6) }
            caps.isoRange?.let { out += "ISO ${it.first}–${it.last}" }
            val planner = ExposurePlanner()
            val pc = caps.toPlannerCaps()
            val stream = planner.chooseStream(if (s.batterySaver) pc.copy(fpsRanges = pc.fpsRanges.filter { it.last <= 30 }.ifEmpty { pc.fpsRanges }) else pc)
            out += "Detection stream: ${stream.width}×${stream.height} @ ${stream.fps} fps" + if (s.batterySaver) " (battery saver)" else ""
            val plan = planner.plan(pc, stream, s.laserProfile, s.mains, null)
            out += "Plan: exposure %.1f ms, ISO ${plan.iso}, ${plan.mode}, blind gap %.1f ms, min pulse %.1f ms".format(plan.exposureNs / 1e6, plan.blindGapNs / 1e6, plan.minDetectablePulseNs / 1e6)
            if (plan.warnings.isNotEmpty()) out += "Warnings: " + plan.warnings.joinToString()
        }.onFailure { out += "Camera error: ${it.message}" }
        out += "Laser profile: " + (s.laserProfile?.toString() ?: "none")
        out += "Calibration: " + (s.calibration?.toString() ?: "defaults")
        val am = context.getSystemService(android.media.AudioManager::class.java)
        out += "Mic: unprocessed source ${am.getProperty(android.media.AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) ?: "unknown"}, output rate ${am.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)} Hz, buffer ${am.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)}"
        lines = out
    }
    // Live microphone noise floor, only while this screen is open and only if permission was already given.
    DisposableEffect(Unit) {
        val m = MicClickSource(context, c.clocks) { }
        val started = m.hasPermission() && m.start()
        val job = if (started) kotlinx.coroutines.MainScope().launch {
            while (true) { micFloor = "Mic (${m.sourceName}) noise floor %.6f FS".format(m.noiseFloor) + if (m.silentInput) " — silent input!" else ""; delay(500) }
        } else null
        onDispose { job?.cancel(); m.stop() }
    }
    TopBar("Diagnostics", onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        (lines + listOfNotNull(micFloor)).forEach { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 3.dp)) }
        Spacer(Modifier.height(12.dp))
        Text("Debug clips: start a session, then use the ⚙ menu → \"Record 10 s debug clip\" and share it with the developers.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
    }
}
