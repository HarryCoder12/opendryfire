// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire

import android.app.Application
import android.content.Context
import io.github.opendryfire.camera.AndroidClocks
import io.github.opendryfire.camera.CameraRepository
import io.github.opendryfire.data.OdfDatabase
import io.github.opendryfire.data.SessionRepository
import io.github.opendryfire.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import java.io.File

/** Hardware buttons the live session listens to (volume keys = start / stop; U5). */
enum class HardwareKey { VOLUME_UP, VOLUME_DOWN }

/** Manual DI (CODE_STRUCTURE §3.1): one instance per process, created in [OdfApplication]. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db: OdfDatabase by lazy { OdfDatabase.create(appContext) }
    val settings = SettingsRepository(appContext)
    val sessions: SessionRepository by lazy { SessionRepository(db) }
    val clocks = AndroidClocks()
    val cameras = CameraRepository(appContext)

    private val _keys = MutableSharedFlow<HardwareKey>(extraBufferCapacity = 8)
    val keys: SharedFlow<HardwareKey> get() = _keys
    /** True while a live session wants the volume keys; otherwise they keep their normal function. */
    @Volatile var captureVolumeKeys: Boolean = false
    fun onKey(k: HardwareKey): Boolean = captureVolumeKeys && _keys.tryEmit(k)
}

class OdfApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Shared files (CSV, target sheets, debug clips) live only until the receiving app has read them (IMPLEMENTATION_PLAN §11.2).
        container.appScope.launch {
            val old = System.currentTimeMillis() - 24 * 3600_000L
            File(cacheDir, "exports").listFiles()?.filter { it.isFile && it.lastModified() < old }?.forEach { it.delete() }
        }
    }
}

val Context.container: AppContainer get() = (applicationContext as OdfApplication).container
