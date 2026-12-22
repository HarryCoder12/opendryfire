// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.opendryfire.core.common.AngleUnit
import io.github.opendryfire.core.common.LengthUnit
import io.github.opendryfire.core.common.MainsFrequency
import io.github.opendryfire.core.detect.Calibration
import io.github.opendryfire.core.detect.LaserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.util.Locale

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** User settings (SCR-18, CODE_STRUCTURE §4.2). Plain values only; nothing sensitive is stored. */
data class AppSettings(
    val safetyAccepted: Boolean = false,
    val lengthUnit: LengthUnit = LengthUnit.CM,
    val angleUnit: AngleUnit = AngleUnit.MOA,
    val advancedMetrics: Boolean = false,
    val mains: MainsFrequency = MainsFrequency.HZ_50,
    val randomDelayMinMs: Long = 1500,
    val randomDelayMaxMs: Long = 4000,
    val autoRepeat: Boolean = false,
    val autoRepeatDelayMs: Long = 5000,
    /** Draw drill: the next round starts by itself this long after the shot. */
    val drawRepeat: Boolean = true,
    val drawRepeatDelayMs: Long = 5000,
    val sound: Boolean = true,
    val preferSpeaker: Boolean = true,
    val haptics: Boolean = true,
    val beepPerShot: Boolean = false,
    val clickConfirmation: Boolean = false,
    val askHeardNotSeen: Boolean = true,
    /** D18b: with click confirmation on, a shot counts only when its trigger click is heard (removes hands, sleeves, glints). */
    val clickRequired: Boolean = true,
    val rangeLayoutDefault: Boolean = false,
    val laserProfile: LaserProfile? = null,
    val calibration: Calibration? = null,
    val lastSetupId: Long? = null,
    val caliberMm: Double = 9.0,
    /** 30 fps instead of 60: about half the processing and heat; timing ±17 ms instead of ±8 ms. */
    val batterySaver: Boolean = false,
    /** Show the camera picture during live shooting (costs battery); the rendered target is always shown. */
    val showCameraLive: Boolean = false,
    val darkTheme: Boolean = true,
    /** Measured distance between the drawn dot centres (US-39); A4 with dots 2 cm in from the edges by default. */
    val dotsWidthMm: Int = 170,
    val dotsHeightMm: Int = 257,
    /** TEMPORARY debug aid: record video + sound of the shooting to Movies/OpenDryFire (DebugRecorder). */
    val debugRecording: Boolean = false,
)

class SettingsRepository(private val context: Context) {
    private object K {
        val safety = booleanPreferencesKey("safety_accepted")
        val lengthUnit = stringPreferencesKey("length_unit")
        val angleUnit = stringPreferencesKey("angle_unit")
        val advanced = booleanPreferencesKey("advanced_metrics")
        val mains = stringPreferencesKey("mains")
        val delayMin = longPreferencesKey("random_delay_min")
        val delayMax = longPreferencesKey("random_delay_max")
        val autoRepeat = booleanPreferencesKey("auto_repeat")
        val autoRepeatDelay = longPreferencesKey("auto_repeat_delay")
        val drawRepeat = booleanPreferencesKey("draw_repeat")
        val drawRepeatDelay = longPreferencesKey("draw_repeat_delay")
        val sound = booleanPreferencesKey("sound")
        val preferSpeaker = booleanPreferencesKey("prefer_speaker")
        val haptics = booleanPreferencesKey("haptics")
        val beepPerShot = booleanPreferencesKey("beep_per_shot")
        val click = booleanPreferencesKey("click_confirmation")
        val askHeard = booleanPreferencesKey("ask_heard_not_seen")
        val clickRequired = booleanPreferencesKey("click_required")
        val range = booleanPreferencesKey("range_layout_default")
        val laser = stringPreferencesKey("laser_profile_json")
        val calibration = stringPreferencesKey("calibration_json")
        val lastSetup = longPreferencesKey("last_setup_id")
        val caliber = intPreferencesKey("caliber_tenth_mm")
        val battery = booleanPreferencesKey("battery_saver")
        val cameraLive = booleanPreferencesKey("show_camera_live")
        val dark = booleanPreferencesKey("dark_theme")
        val dotsW = intPreferencesKey("dots_width_mm")
        val dotsH = intPreferencesKey("dots_height_mm")
        val debugRec = booleanPreferencesKey("debug_recording")
    }

    private val json = Json { ignoreUnknownKeys = true }

    val settings: Flow<AppSettings> = context.dataStore.data.map { read(it) }

    suspend fun current(): AppSettings = settings.first()

    suspend fun update(block: (AppSettings) -> AppSettings) {
        context.dataStore.edit { p ->
            val cur = read(p)
            val n = block(cur)
            p[K.safety] = n.safetyAccepted
            p[K.lengthUnit] = n.lengthUnit.name
            p[K.angleUnit] = n.angleUnit.name
            p[K.advanced] = n.advancedMetrics
            p[K.mains] = n.mains.name
            p[K.delayMin] = n.randomDelayMinMs.coerceIn(0, 10_000)
            p[K.delayMax] = n.randomDelayMaxMs.coerceIn(n.randomDelayMinMs.coerceIn(0, 10_000), 15_000)
            p[K.autoRepeat] = n.autoRepeat
            p[K.autoRepeatDelay] = n.autoRepeatDelayMs.coerceIn(1000, 60_000)
            p[K.drawRepeat] = n.drawRepeat
            p[K.drawRepeatDelay] = n.drawRepeatDelayMs.coerceIn(1000, 60_000)
            p[K.sound] = n.sound
            p[K.preferSpeaker] = n.preferSpeaker
            p[K.haptics] = n.haptics
            p[K.beepPerShot] = n.beepPerShot
            p[K.click] = n.clickConfirmation
            p[K.askHeard] = n.askHeardNotSeen
            p[K.clickRequired] = n.clickRequired
            p[K.range] = n.rangeLayoutDefault
            if (n.laserProfile != null) p[K.laser] = json.encodeToString(LaserProfile.serializer(), n.laserProfile) else p.remove(K.laser)
            if (n.calibration != null) p[K.calibration] = json.encodeToString(Calibration.serializer(), n.calibration) else p.remove(K.calibration)
            if (n.lastSetupId != null) p[K.lastSetup] = n.lastSetupId else p.remove(K.lastSetup)
            p[K.caliber] = (n.caliberMm.coerceIn(1.0, 20.0) * 10).toInt()
            p[K.battery] = n.batterySaver
            p[K.cameraLive] = n.showCameraLive
            p[K.dark] = n.darkTheme
            p[K.dotsW] = n.dotsWidthMm.coerceIn(20, 2000)
            p[K.dotsH] = n.dotsHeightMm.coerceIn(20, 2000)
            p[K.debugRec] = n.debugRecording
        }
    }

    private fun <T : Enum<T>> enumOr(v: String?, values: Array<T>, def: T): T = values.firstOrNull { it.name == v } ?: def

    private fun read(p: Preferences) = AppSettings(
        safetyAccepted = p[K.safety] ?: false,
        lengthUnit = enumOr(p[K.lengthUnit], LengthUnit.entries.toTypedArray(), LengthUnit.CM),
        angleUnit = enumOr(p[K.angleUnit], AngleUnit.entries.toTypedArray(), AngleUnit.MOA),
        advancedMetrics = p[K.advanced] ?: false,
        mains = enumOr(p[K.mains], MainsFrequency.entries.toTypedArray(), MainsFrequency.forRegion(Locale.getDefault().country)),
        randomDelayMinMs = p[K.delayMin] ?: 1500,
        randomDelayMaxMs = p[K.delayMax] ?: 4000,
        autoRepeat = p[K.autoRepeat] ?: false,
        autoRepeatDelayMs = p[K.autoRepeatDelay] ?: 5000,
        drawRepeat = p[K.drawRepeat] ?: true,
        drawRepeatDelayMs = p[K.drawRepeatDelay] ?: 5000,
        sound = p[K.sound] ?: true,
        preferSpeaker = p[K.preferSpeaker] ?: true,
        haptics = p[K.haptics] ?: true,
        beepPerShot = p[K.beepPerShot] ?: false,
        clickConfirmation = p[K.click] ?: false,
        askHeardNotSeen = p[K.askHeard] ?: true,
        clickRequired = p[K.clickRequired] ?: true,
        rangeLayoutDefault = p[K.range] ?: false,
        // Stored JSON is our own, but decode defensively (a corrupt value must not crash the app).
        laserProfile = p[K.laser]?.let { runCatching { json.decodeFromString(LaserProfile.serializer(), it) }.getOrNull() },
        calibration = p[K.calibration]?.let { runCatching { json.decodeFromString(Calibration.serializer(), it) }.getOrNull() },
        lastSetupId = p[K.lastSetup],
        caliberMm = (p[K.caliber] ?: 90) / 10.0,
        batterySaver = p[K.battery] ?: false,
        showCameraLive = p[K.cameraLive] ?: false,
        darkTheme = p[K.dark] ?: true,
        dotsWidthMm = p[K.dotsW] ?: 170,
        dotsHeightMm = p[K.dotsH] ?: 257,
        debugRecording = p[K.debugRec] ?: false,
    )
}
