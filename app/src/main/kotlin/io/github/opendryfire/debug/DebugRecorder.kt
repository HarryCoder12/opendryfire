// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.debug

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Surface
import androidx.annotation.RequiresApi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * TEMPORARY debug aid (user request, to be removed after the field tests): records what the camera sees and what
 * the microphone hears during a session into an MP4 in Movies/OpenDryFire, so a failed session can be replayed
 * through the detector. A text sidecar with the session's events goes to Download/OpenDryFire.
 *
 * Off by default (Settings → Debugging). Uses MediaStore (Android 10+), so no storage permission is needed.
 * Everything lives in this file plus a few guarded calls in SessionController / CameraController / MicClickSource;
 * remove those and this file to drop the feature.
 *
 * Timing: video and sound are both stamped on CLOCK_BOOTTIME (rule 4), so they stay in sync and match the
 * times in the sidecar ("t" = ms since the recording started).
 */
class DebugRecorder private constructor(
    private val context: Context,
    private val video: MediaCodec,
    format: MediaFormat,
    private val withAudio: Boolean,
    private val orientation: Int,
    /** Camera timestamp (ns) → BOOTTIME ns. */
    private val toBootNs: (Long) -> Long,
) {
    private val lock = Any()
    private val thread = HandlerThread("odf-debug-rec").apply { start() }
    private val handler = Handler(thread.looper)
    private var muxer: MediaMuxer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var lastVideoUs = -1L
    private var lastAudioUs = -1L
    @Volatile private var t0Ns = 0L
    @Volatile private var stopping = false
    private var codecStarted = false
    private val videoEos = CountDownLatch(1)
    private var audio: MediaCodec? = null
    private var audioThread: Thread? = null
    private val pcm = LinkedBlockingQueue<Pair<ShortArray, Long>>(400)
    private val log = StringBuilder()
    private val name = "OpenDryFire-debug-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())

    /** Starts writing; [startBootNs] is time 0 of the file. Call after the camera session is running. */
    fun start(startBootNs: Long): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        t0Ns = startBootNs
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/OpenDryFire")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val u = context.contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return false
            uri = u
            val fd = context.contentResolver.openFileDescriptor(u, "rw") ?: return false
            pfd = fd
            muxer = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply { setOrientationHint(orientation) }
            video.start(); codecStarted = true
            if (withAudio) startAudio()
            true
        } catch (e: Exception) {
            note("recorder start failed: ${e.message}")
            false
        }
    }

    /** PCM from the app's microphone (mic thread); [firstNs] = BOOTTIME of the first sample. */
    fun onPcm(block: ShortArray, n: Int, firstNs: Long) {
        if (!withAudio || stopping) return
        pcm.offer(block.copyOf(n) to firstNs)
    }

    /** One line for the sidecar, stamped with the recording time. */
    fun note(text: String, atBootNs: Long = SystemClock.elapsedRealtimeNanos()) {
        val t = if (t0Ns == 0L) 0 else (atBootNs - t0Ns) / 1_000_000
        synchronized(log) { if (log.length < 2_000_000) log.append("t=").append(t).append(" ms  ").append(text).append('\n') }
    }

    private val videoCallback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit // surface input
        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            synchronized(lock) { videoTrack = muxer?.addTrack(format) ?: -1; maybeStart() }
        }
        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val us = (toBootNs(info.presentationTimeUs * 1000) - t0Ns) / 1000
                    synchronized(lock) {
                        if (started && us >= 0 && us > lastVideoUs) {
                            val buf = codec.getOutputBuffer(index)
                            if (buf != null) { info.presentationTimeUs = us; muxer?.writeSampleData(videoTrack, buf, info); lastVideoUs = us }
                        }
                    }
                }
                codec.releaseOutputBuffer(index, false)
            } catch (_: Exception) {}
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) videoEos.countDown()
        }
        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) { note("video encoder error: ${e.diagnosticInfo}"); videoEos.countDown() }
    }

    /** Encoder input; add it to the camera session as a second output. */
    val surface: Surface

    init {
        // Async mode: the callback must be set before configure().
        video.setCallback(videoCallback, handler)
        video.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = video.createInputSurface()
    }

    private fun maybeStart() {
        if (started || videoTrack < 0 || (withAudio && audioTrack < 0)) return
        muxer?.start(); started = true
    }

    private fun startAudio() {
        val rate = 48_000
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val a = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        a.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        a.start()
        audio = a
        // The muxer starts only once both tracks exist, and the AAC track appears after its first input: prime it
        // with 10 ms of silence so a microphone that never delivers cannot block the video.
        pcm.offer(ShortArray(rate / 100) to t0Ns)
        audioThread = Thread({ audioLoop(a) }, "odf-debug-aac").apply { start() }
    }

    private fun audioLoop(a: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var eosSent = false
        try {
            while (true) {
                val chunk = pcm.poll(20, TimeUnit.MILLISECONDS)
                if (chunk != null) {
                    val idx = a.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        val buf = a.getInputBuffer(idx)!!
                        buf.clear()
                        val n = minOf(chunk.first.size, buf.remaining() / 2)
                        for (i in 0 until n) buf.putShort(chunk.first[i])
                        val us = (chunk.second - t0Ns) / 1000
                        a.queueInputBuffer(idx, 0, n * 2, maxOf(0, us), 0)
                    }
                } else if (stopping && !eosSent) {
                    val idx = a.dequeueInputBuffer(10_000)
                    if (idx >= 0) { a.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eosSent = true }
                }
                while (true) {
                    val o = a.dequeueOutputBuffer(info, 0)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { synchronized(lock) { audioTrack = muxer?.addTrack(a.outputFormat) ?: -1; maybeStart() }; continue }
                    if (o < 0) break
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) synchronized(lock) {
                        if (started && info.presentationTimeUs > lastAudioUs) {
                            a.getOutputBuffer(o)?.let { muxer?.writeSampleData(audioTrack, it, info); lastAudioUs = info.presentationTimeUs }
                        }
                    }
                    a.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } catch (_: Exception) {}
    }

    /**
     * Finishes the file and makes it visible in the gallery. Call after the camera stopped sending frames.
     * Returns the gallery path for a banner, or null if nothing was recorded.
     */
    fun stop(): String? {
        if (stopping) return null
        stopping = true
        if (codecStarted) {
            runCatching { video.signalEndOfInputStream() }
            videoEos.await(2, TimeUnit.SECONDS)
        }
        audioThread?.join(2000)
        val ok: Boolean
        synchronized(lock) {
            ok = started && lastVideoUs > 0
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
            muxer = null
        }
        runCatching { video.stop() }; runCatching { video.release() }
        runCatching { audio?.stop() }; runCatching { audio?.release() }
        runCatching { surface.release() }
        runCatching { pfd?.close() }
        thread.quitSafely()
        val u = uri ?: return null
        val resolver = context.contentResolver
        if (!ok || Build.VERSION.SDK_INT < 29) { runCatching { resolver.delete(u, null, null) }; return null }
        runCatching { resolver.update(u, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) }
        writeSidecar()
        return "Movies/OpenDryFire/$name.mp4"
    }

    @RequiresApi(29)
    private fun writeSidecar() {
        val text = synchronized(log) { log.toString() }
        if (text.isEmpty()) return
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "$name.txt")
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OpenDryFire")
            }
            val u = context.contentResolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return
            context.contentResolver.openOutputStream(u)?.use { it.write(text.toByteArray()) }
        }
    }

    companion object {
        val supported: Boolean get() = Build.VERSION.SDK_INT >= 29

        /** Encoder for [width]×[height] at [fps]; null if this phone cannot encode that size. */
        fun create(context: Context, width: Int, height: Int, fps: Int, sensorOrientation: Int, withAudio: Boolean, toBootNs: (Long) -> Long): DebugRecorder? {
            if (Build.VERSION.SDK_INT < 29) return null
            return try {
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    // High enough that the short laser pulses survive compression (~110 MB per minute at 1080p60).
                    setInteger(MediaFormat.KEY_BIT_RATE, minOf(16_000_000, (width.toLong() * height * fps / 8).toInt()))
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                try {
                    DebugRecorder(context.applicationContext, codec, fmt, withAudio, sensorOrientation, toBootNs)
                } catch (e: Exception) { codec.release(); throw e }
            } catch (_: Exception) { null }
        }
    }
}
