// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.opendryfire.AppContainer
import io.github.opendryfire.camera.CameraController
import io.github.opendryfire.camera.CaptureMode
import io.github.opendryfire.container
import io.github.opendryfire.core.common.IntRect
import io.github.opendryfire.core.detect.ExposurePlanner
import io.github.opendryfire.core.detect.FrameView
import io.github.opendryfire.core.detect.ProfilerIssue
import io.github.opendryfire.core.detect.ProfilerResult
import io.github.opendryfire.core.detect.PulseProfiler
import io.github.opendryfire.core.detect.SceneBrightness
import io.github.opendryfire.ui.components.TopBar
import io.github.opendryfire.ui.theme.LaserRed
import io.github.opendryfire.ui.theme.OdfIcons
import io.github.opendryfire.ui.theme.ShotColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfilerUi(val status: String = "Opening the camera…", val count: Int = 0, val fps: Int = 0, val result: ProfilerResult? = null, val ready: Boolean = false, val saved: Boolean = false)

/** SCR-08 Laser profiler (D14): measures pulse length and colour with the camera at its fastest normal rate. */
class ProfilerViewModel(private val c: AppContainer) : ViewModel() {
    private val _ui = MutableStateFlow(ProfilerUi())
    val ui: StateFlow<ProfilerUi> get() = _ui
    private val camera = CameraController(c.cameras, c.clocks)
    @Volatile private var profiler: PulseProfiler? = null
    private val target = 10

    init {
        viewModelScope.launch {
            val id = c.cameras.backCameraId() ?: run { _ui.update { it.copy(status = "No camera") }; return@launch }
            val caps = c.cameras.capabilities(id)
            val planner = ExposurePlanner()
            val stream = planner.chooseStream(caps.toPlannerCaps())
            val mean = doubleArrayOf(120.0)
            var roi: IntRect? = null
            try {
                camera.open(id, stream) { f -> onFrame(f, mean) }
            } catch (e: Exception) { _ui.update { it.copy(status = "Camera error: ${e.message}") }; return@launch }
            delay(1500) // let auto exposure settle
            val ae = camera.lastAe
            val plan = planner.profilerPlan(caps.toPlannerCaps(), stream, ae?.let { SceneBrightness(it.exposureNs, it.iso, mean[0]) })
            camera.setMode(CaptureMode.Detection(plan))
            delay(500)
            // Centre 60 % of the picture: aim at the wall or the target there.
            val w = stream.width; val h = stream.height
            roi = IntRect((w * 0.2).toInt() and 1.inv(), (h * 0.2).toInt() and 1.inv(), (w * 0.8).toInt() and 1.inv(), (h * 0.8).toInt() and 1.inv())
            profiler = PulseProfiler(roi, stream.fps.toDouble()).also { p -> p.onPulse = { n -> _ui.update { it.copy(count = minOf(n, target)) } } }
            _ui.update { it.copy(status = "Fire $target shots at the middle of the picture (wall or target), about 1 s apart.", fps = stream.fps, ready = true) }
        }
    }

    private fun onFrame(f: FrameView, mean: DoubleArray) {
        val p = profiler
        if (p == null) {
            // Rough mean luma for the exposure plan (sampled).
            var s = 0L; var n = 0
            val row = ByteArray(f.width)
            var y = f.height / 4
            while (y < f.height * 3 / 4) { f.copyLumaRow(y, 0, f.width, row, 0); var x = f.width / 4; while (x < f.width * 3 / 4) { s += row[x].toInt() and 0xFF; n++; x += 16 }; y += 16 }
            if (n > 0) mean[0] = s.toDouble() / n
            return
        }
        p.addFrame(f)
    }

    fun finish() {
        val p = profiler ?: return
        val r = p.result()
        profiler = null
        camera.close()
        _ui.update { it.copy(result = r, status = "Done") }
    }

    fun save() = viewModelScope.launch {
        val prof = _ui.value.result?.profile ?: return@launch
        c.settings.update { it.copy(laserProfile = prof) }
        _ui.update { it.copy(saved = true) }
    }

    override fun onCleared() { camera.release() }
}

@Composable
fun ProfilerScreen(onBack: () -> Unit) = Screen {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (!granted) { PermissionScreen(onRequest = { launcher.launch(Manifest.permission.CAMERA) }, onBack = onBack); return@Screen }
    val app = context.container
    val vm: ProfilerViewModel = viewModel(factory = viewModelFactory { initializer { ProfilerViewModel(app) } })
    val ui by vm.ui.collectAsStateWithLifecycle()
    TopBar("Laser profiler", onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(OdfIcons.Laser, null, tint = LaserRed, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(12.dp))
        Text("Put the phone on a stand facing a wall or the target, 1–3 m away. Keep the room's light steady.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        val r = ui.result
        if (r == null) {
            Text(ui.status, style = MaterialTheme.typography.titleMedium)
            if (ui.ready) {
                Spacer(Modifier.height(16.dp))
                Text("${ui.count} / 10", fontSize = 56.sp, fontWeight = FontWeight.Black)
                LinearProgressIndicator(progress = { ui.count / 10f }, modifier = Modifier.fillMaxWidth())
                Text("Camera at ${ui.fps} fps", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(16.dp))
                Button(onClick = { vm.finish() }, enabled = ui.count >= 3, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text(if (ui.count >= 10) "See the result" else "Finish early (${ui.count} shots)") }
            }
        } else {
            val p = r.profile
            if (p == null) {
                Text(if (ProfilerIssue.CONTINUOUS in r.issues) "The laser seems to stay on (continuous). Use the pulse mode of your laser." else "No laser shots were seen. Check the battery and aim at the middle of the picture.",
                    color = ShotColors.Bad)
            } else {
                Text("${p.color.name.lowercase().replaceFirstChar { it.uppercase() }} laser · ${p.pulseType.name.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.titleLarge)
                Text("Pulse ≈ ${p.pulseMeanNs / 1_000_000} ms (range ${p.pulseMinNs / 1_000_000}–${p.pulseMaxNs / 1_000_000} ms) from ${p.shots} shots", style = MaterialTheme.typography.bodyLarge)
                if (p.coarse) Text("Measured at %.0f fps: the length is accurate to ±%d ms. That is enough for detection.".format(p.measuredAtFps, p.resolutionNs / 2_000_000),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (ProfilerIssue.IRREGULAR in r.issues) Text("Pulse lengths varied — some shots may have been partly outside the picture.", color = ShotColors.Warn, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(16.dp))
                Button(onClick = { vm.save() }, enabled = !ui.saved, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text(if (ui.saved) "Saved" else "Use this profile") }
            }
            OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Close") }
        }
    }
}
