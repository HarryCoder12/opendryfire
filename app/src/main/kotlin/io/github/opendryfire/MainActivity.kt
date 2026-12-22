// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire

import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.opendryfire.data.AppSettings
import io.github.opendryfire.session.SessionConfig
import io.github.opendryfire.ui.screens.DiagnosticsScreen
import io.github.opendryfire.ui.screens.DrillsScreen
import io.github.opendryfire.ui.screens.HelpScreen
import io.github.opendryfire.ui.screens.HistoryScreen
import io.github.opendryfire.ui.screens.HomeScreen
import io.github.opendryfire.ui.screens.NewSessionScreen
import io.github.opendryfire.ui.screens.OnboardingScreen
import io.github.opendryfire.ui.screens.ProfilerScreen
import io.github.opendryfire.ui.screens.SessionScreen
import io.github.opendryfire.ui.screens.SettingsScreen
import io.github.opendryfire.ui.screens.SummaryScreen
import io.github.opendryfire.ui.screens.TargetsScreen
import io.github.opendryfire.ui.theme.OdfTheme
import kotlinx.coroutines.launch

object BuildConfigInfo {
    fun versionName(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = android.media.AudioManager.STREAM_ALARM // the beeps play at alarm volume
        enableEdgeToEdge()
        setContent { OdfRoot() }
    }

    /** Volume keys start/stop strings during a live session (U5); otherwise they keep their normal function. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val key = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> HardwareKey.VOLUME_UP
            KeyEvent.KEYCODE_VOLUME_DOWN -> HardwareKey.VOLUME_DOWN
            else -> null
        }
        if (key != null && event.repeatCount == 0 && container.onKey(key)) return true
        if (key != null && container.captureVolumeKeys) return true
        return super.onKeyDown(keyCode, event)
    }
}

private object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val NEW = "new?drill={drill}"
    const val SESSION = "session?target={target}&scale={scale}&distance={distance}&drill={drill}&setup={setup}"
    const val SUMMARY = "summary/{id}"
    const val HISTORY = "history"
    const val TARGETS = "targets"
    const val DRILLS = "drills"
    const val SETTINGS = "settings"
    const val DIAGNOSTICS = "diagnostics"
    const val HELP = "help"
    const val PROFILER = "profiler"

    fun session(c: SessionConfig) = "session?target=${android.net.Uri.encode(c.targetId)}&scale=${c.printScale}&distance=${c.distanceM}&drill=${android.net.Uri.encode(c.drillId)}&setup=${c.reuseSetupId ?: -1}"
    fun newSession(drill: String? = null) = "new?drill=${drill ?: ""}"
}

@Composable
private fun OdfRoot() {
    val c = (androidx.compose.ui.platform.LocalContext.current).container
    val settings by c.settings.settings.collectAsStateWithLifecycle(null)
    OdfTheme(dark = settings?.darkTheme ?: true) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val s = settings ?: return@Box // wait for the first settings read (tiny), avoids flashing onboarding
            OdfNavHost(rememberNavController(), s)
        }
    }
}

@Composable
private fun OdfNavHost(nav: NavHostController, settings: AppSettings) {
    val c = (androidx.compose.ui.platform.LocalContext.current).container
    val scope = rememberCoroutineScope()
    fun back() { if (!nav.popBackStack()) nav.navigate(Routes.HOME) }
    NavHost(nav, startDestination = if (settings.safetyAccepted) Routes.HOME else Routes.ONBOARDING) {
        composable(Routes.ONBOARDING) {
            OnboardingScreen(onAccept = {
                if (settings.safetyAccepted) back() // re-opened from Help
                else {
                    scope.launch { c.settings.update { it.copy(safetyAccepted = true) } }
                    nav.navigate(Routes.HOME) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                }
            })
        }
        composable(Routes.HOME) {
            HomeScreen(
                onQuickStart = { nav.navigate(Routes.session(it)) },
                onNew = { nav.navigate(Routes.newSession()) },
                onHistory = { nav.navigate(Routes.HISTORY) },
                onTargets = { nav.navigate(Routes.TARGETS) },
                onDrills = { nav.navigate(Routes.DRILLS) },
                onProfiler = { nav.navigate(Routes.PROFILER) },
                onSettings = { nav.navigate(Routes.SETTINGS) },
                onHelp = { nav.navigate(Routes.HELP) },
                onDiagnostics = { nav.navigate(Routes.DIAGNOSTICS) },
                onSummary = { nav.navigate("summary/$it") },
            )
        }
        composable(Routes.NEW, arguments = listOf(navArgument("drill") { type = NavType.StringType; defaultValue = "" })) { e ->
            NewSessionScreen(presetDrill = e.arguments?.getString("drill")?.takeIf { it.isNotEmpty() }, onBack = ::back,
                onStart = { cfg -> nav.navigate(Routes.session(cfg)) })
        }
        composable(Routes.SESSION, arguments = listOf(
            navArgument("target") { type = NavType.StringType; defaultValue = "bullseye" },
            navArgument("scale") { type = NavType.FloatType; defaultValue = 1f },
            navArgument("distance") { type = NavType.FloatType; defaultValue = 5f },
            navArgument("drill") { type = NavType.StringType; defaultValue = "free-practice" },
            navArgument("setup") { type = NavType.LongType; defaultValue = -1L },
        )) { e ->
            val a = e.arguments!!
            val cfg = SessionConfig(
                targetId = a.getString("target") ?: "bullseye",
                printScale = a.getFloat("scale").toDouble(),
                distanceM = a.getFloat("distance").toDouble(),
                drillId = a.getString("drill") ?: "free-practice",
                reuseSetupId = a.getLong("setup").takeIf { it >= 0 },
            )
            SessionScreen(cfg, onExit = ::back, onFinished = { id ->
                if (id != null) nav.navigate("summary/$id") { popUpTo(Routes.HOME) } else back()
            })
        }
        composable(Routes.SUMMARY, arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
            SummaryScreen(e.arguments!!.getLong("id"), onBack = ::back)
        }
        composable(Routes.HISTORY) { HistoryScreen(onBack = ::back, onOpen = { nav.navigate("summary/$it") }) }
        composable(Routes.TARGETS) { TargetsScreen(onBack = ::back) }
        composable(Routes.DRILLS) { DrillsScreen(onBack = ::back, onPick = { nav.navigate(Routes.newSession(it.id)) }) }
        composable(Routes.SETTINGS) { SettingsScreen(onBack = ::back) }
        composable(Routes.DIAGNOSTICS) { DiagnosticsScreen(onBack = ::back) }
        composable(Routes.HELP) { HelpScreen(onBack = ::back, onSafety = { nav.navigate(Routes.ONBOARDING) }) }
        composable(Routes.PROFILER) { ProfilerScreen(onBack = ::back) }
    }
}
