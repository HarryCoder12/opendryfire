// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import io.github.opendryfire.camera.AndroidClocks
import io.github.opendryfire.core.audio.ClickDetector
import io.github.opendryfire.core.audio.ClickEvent
import io.github.opendryfire.core.drill.BeepKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class AudioRoute { SPEAKER, WIRED, BLUETOOTH, OTHER }

/**
 * Timer beeps (IMPLEMENTATION_PLAN §9): pre-rendered tones with 5 ms raised-cosine ramps (a hard edge is a click
 * that the microphone would pick up, D18) in static AudioTracks. [play] returns the BOOTTIME of the real output
 * start, from AudioTrack.getTimestamp() when available (R2).
 */
class TimerAudio(private val context: Context, private val clocks: AndroidClocks) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val sampleRate = 48_000
    private val tracks = HashMap<BeepKind, AudioTrack>()
    var approximate: Boolean = false
        private set

    private fun tone(freq: Double, ms: Int): ShortArray {
        val n = sampleRate * ms / 1000
        val ramp = sampleRate * 5 / 1000
        return ShortArray(n) { i ->
            val g = when {
                i < ramp -> 0.5 - 0.5 * cos(PI * i / ramp)
                i > n - ramp -> 0.5 - 0.5 * cos(PI * (n - i) / ramp)
                else -> 1.0
            }
            (sin(2 * PI * freq * i / sampleRate) * g * 0.8 * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun track(kind: BeepKind): AudioTrack = tracks.getOrPut(kind) {
        val pcm = when (kind) {
            BeepKind.START -> tone(2800.0, 300)
            BeepKind.PAR -> tone(2200.0, 200)
            BeepKind.END -> tone(1600.0, 400)
        }
        // Alarm volume: a "sonification" sound is muted when the phone is on silent or vibrate, and the beep must be heard.
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val fmt = AudioFormat.Builder().setSampleRate(sampleRate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val b = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(fmt)
            .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC)
        b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        b.build().also { it.write(pcm, 0, pcm.size) }
    }

    fun durationNs(kind: BeepKind): Long = when (kind) { BeepKind.START -> 300; BeepKind.PAR -> 200; BeepKind.END -> 400 } * 1_000_000L

    fun prepare() { BeepKind.entries.forEach { track(it) } }

    /** The beeps' volume (alarm) is at zero. */
    fun muted(): Boolean = am.getStreamVolume(AudioManager.STREAM_ALARM) == 0

    fun route(): AudioRoute {
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return when {
            outs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= 31 && (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)) } -> AudioRoute.BLUETOOTH
            outs.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } -> AudioRoute.WIRED
            else -> AudioRoute.SPEAKER
        }
    }

    /** Route beeps to the built-in speaker (Bluetooth adds 150–300 ms of variable delay; U9). */
    fun preferSpeaker(enable: Boolean) {
        val speaker = if (enable) am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } else null
        tracks.values.forEach { it.setPreferredDevice(speaker) }
    }

    /** Plays a beep; returns the BOOTTIME ns when the sound actually left the speaker (or a best estimate). */
    suspend fun play(kind: BeepKind): Long = withContext(Dispatchers.Default) {
        val t = track(kind)
        runCatching { t.stop() }
        t.reloadStaticData()
        val callMono = System.nanoTime()
        t.play()
        val ts = AudioTimestamp()
        val deadline = callMono + 200_000_000L
        while (System.nanoTime() < deadline) {
            if (t.getTimestamp(ts) && ts.framePosition > 0) {
                approximate = false
                return@withContext clocks.monoToBoot(ts.nanoTime - ts.framePosition * 1_000_000_000L / sampleRate)
            }
            delay(2)
        }
        approximate = true
        val outFrames = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toLongOrNull() ?: 256L
        clocks.monoToBoot(callMono + 2 * outFrames * 1_000_000_000L / sampleRate)
    }

    fun release() { tracks.values.forEach { runCatching { it.release() } }; tracks.clear() }
}

/** Shot haptics (D9). */
class Haptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31)
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)

    fun shot() { runCatching { vibrator?.takeIf { it.hasVibrator() }?.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE)) } }
    fun warn() { runCatching { vibrator?.takeIf { it.hasVibrator() }?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 60, 80, 60), -1)) } }
}

/**
 * Microphone click source for click confirmation (D18). Audio is analysed in 10 ms blocks in memory and never
 * stored or sent anywhere. Requires RECORD_AUDIO, which is requested only when the user enables the feature.
 */
class MicClickSource(private val context: Context, private val clocks: AndroidClocks, private val onClick: (ClickEvent) -> Unit) {
    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile var noiseFloor: Double = 0.0
        private set
    @Volatile var silentInput: Boolean = false
        private set
    var sourceName: String = ""
        private set
    /** TEMPORARY debug recording (DebugRecorder): receives every PCM block with the BOOTTIME of its first sample. */
    @Volatile var pcmTap: ((ShortArray, Int, Long) -> Unit)? = null

    fun hasPermission() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // checked in start()
    fun start(): Boolean {
        if (running || !hasPermission()) return false
        val rate = 48_000
        val am = context.getSystemService(AudioManager::class.java)
        val unprocessed = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val source = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        sourceName = if (unprocessed) "UNPROCESSED" else "VOICE_RECOGNITION"
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return false
        val rec = try {
            AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, rate / 5 * 2))
        } catch (_: Exception) { return false }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }
        running = true
        thread = Thread({ loop(rec, rate) }, "odf-mic").apply { priority = Thread.MAX_PRIORITY; start() }
        return true
    }

    private fun loop(rec: AudioRecord, rate: Int) {
        val det = ClickDetector(rate)
        val block = ShortArray(rate / 100)
        val out = ArrayList<ClickEvent>()
        val ts = AudioTimestamp()
        var framesRead = 0L
        var silentBlocks = 0
        try {
            rec.startRecording()
            while (running) {
                val n = rec.read(block, 0, block.size)
                if (n <= 0) { if (n < 0) break else continue }
                val readEndBoot = clocks.bootNow()
                // Time of the first sample of this block: from the HAL timestamp if available, else read time − duration.
                val firstNs = if (rec.getTimestamp(ts, AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS) {
                    ts.nanoTime + (framesRead - ts.framePosition) * 1_000_000_000L / rate
                } else readEndBoot - n * 1_000_000_000L / rate
                framesRead += n
                var anyNonZero = false
                for (i in 0 until n) if (block[i].toInt() != 0) { anyNonZero = true; break }
                silentBlocks = if (anyNonZero) 0 else silentBlocks + 1
                silentInput = silentBlocks > 500 // 5 s of exact zeros: privacy toggle or blocked mic (DEVICE_PORTING A10)
                pcmTap?.invoke(block, n, firstNs)
                out.clear()
                det.process(block, 0, n, firstNs, out)
                noiseFloor = det.noiseFloor
                out.forEach(onClick)
            }
        } catch (_: Exception) {
        } finally {
            runCatching { rec.stop() }
            rec.release()
            running = false
        }
    }

    fun stop() { running = false; thread?.join(500); thread = null }
}
