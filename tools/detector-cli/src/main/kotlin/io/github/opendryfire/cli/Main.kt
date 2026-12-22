// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.cli

import io.github.opendryfire.core.clip.OdfClipReader
import io.github.opendryfire.core.common.IntRect
import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.detect.DetectorConfig
import io.github.opendryfire.core.detect.DetectorEvent
import io.github.opendryfire.core.detect.PulseProfiler
import io.github.opendryfire.core.detect.ShotDetector
import io.github.opendryfire.core.sim.SyntheticScene
import java.io.File
import kotlin.system.exitProcess

/**
 * OpenDryFire detector CLI (N8).
 *   run <clip.odfclip> [--any-color] [--t-abs N] [--roi l,t,r,b]   detect shots in a recorded clip
 *   profile <clip.odfclip>             measure laser pulses in a clip
 *   fuse <clip.odfclip> <audio.wav> [--audio-speed K] [--roi l,t,r,b]   camera shots + microphone clicks (D18);
 *        K = slow-motion factor of the audio (a 120 fps clip played at 30 fps → 4)
 *   bench                              synthetic benchmark: recall, precision, position error, ms/frame
 *   track <clip> <x,y>×4 [--every N] [--from F]   movement monitor over a clip (drift / moved / occluded)
 *   dots <image…>                      automatic registration: find the 4 drawn dots / markers in photos
 *   dotsbench <dir> <truth.txt>        dot finder on photos and harder variants (light, shadows, blur, JPEG, resolution)
 */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "run" -> run(File(args.getOrNull(1) ?: usage()), "--any-color" in args, opt(args, "--t-abs")?.toInt(),
            opt(args, "--roi")?.split(",")?.map { it.trim().toInt() }?.let { IntRect(it[0], it[1], it[2], it[3]) },
            opt(args, "--decimate")?.toInt() ?: 1)
        "profile" -> profile(File(args.getOrNull(1) ?: usage()))
        "fuse" -> fuse(File(args.getOrNull(1) ?: usage()), File(args.getOrNull(2) ?: usage()), opt(args, "--audio-speed")?.toDouble() ?: 1.0,
            opt(args, "--roi")?.split(",")?.map { it.trim().toInt() }?.let { IntRect(it[0], it[1], it[2], it[3]) },
            opt(args, "--decimate")?.toInt() ?: 1)
        "bench" -> bench()
        "track" -> track(File(args.getOrNull(1) ?: usage()), args.drop(2).filter { "," in it && !it.startsWith("--") }.map { p -> p.split(",").let { Vec2(it[0].toDouble(), it[1].toDouble()) } },
            opt(args, "--every")?.toInt() ?: 30, opt(args, "--from")?.toInt() ?: 0)
        "dots" -> dots(args.drop(1).map(::File).ifEmpty { usage() })
        "dotsbench" -> dotsBench(File(args.getOrNull(1) ?: usage()), File(args.getOrNull(2) ?: usage()))
        else -> usage()
    }
}

private fun opt(args: Array<String>, name: String): String? = args.indexOf(name).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }

private fun usage(): Nothing {
    System.err.println("usage: detector-cli run <clip> [--any-color] [--t-abs N] [--roi l,t,r,b] [--decimate N] | profile <clip> | fuse <clip> <wav> [--audio-speed K] [--roi l,t,r,b] [--decimate N] | bench | dots <image…> | dotsbench <dir> <truth.txt>")
    exitProcess(2)
}

/** [decimate] N keeps every Nth frame: a 120 fps slow-motion clip with N = 4 moves like the app's 30 fps stream. */
private fun run(f: File, anyColor: Boolean, tAbs: Int?, roiArg: IntRect?, decimate: Int = 1) {
    OdfClipReader(f.inputStream()).use { r ->
        val roi = roiArg ?: IntRect(0, 0, r.header.roi.width, r.header.roi.height)
        var cfg = DetectorConfig.DEFAULT.copy(anyColor = anyColor)
        if (tAbs != null) cfg = cfg.copy(tAbs = tAbs, tAbsDark = minOf(cfg.tAbsDark, tAbs))
        val d = ShotDetector(cfg, roi)
        var n = 0; var t0 = Long.MIN_VALUE
        println("# clip ${f.name} roi=${r.header.roi} fps=${r.header.fps}")
        val startNs = System.nanoTime()
        var frames = 0; var index = 0
        for (frame in r) {
            if (index++ % decimate != 0) continue
            frames++
            if (t0 == Long.MIN_VALUE) t0 = frame.meta.sensorTimestampNs
            for (e in d.process(frame)) when (e) {
                is DetectorEvent.ShotCompleted -> {
                    n++
                    val s = e.shot
                    println("shot %d t=%.3fs x=%.1f y=%.1f frames=%d dur=%.1fms peakΔ=%d color=%d conf=%.2f ring=%.2f ringColor=%.2f".format(
                        n, (s.onsetNs - t0) / 1e9, s.centroidPx.x + r.header.roi.left, s.centroidPx.y + r.header.roi.top,
                        s.frames, s.durationNs / 1e6, s.peakDelta, s.peakColor, s.confidence, s.ringChange, s.ringColor))
                }
                is DetectorEvent.ShotStarted, is DetectorEvent.ShotCancelled -> Unit
                else -> println("event t=%.3fs %s".format((frame.meta.sensorTimestampNs - t0) / 1e9, e))
            }
        }
        println("# $n shots, $frames frames, %.2f ms/frame, %d spots rejected as motion/noise".format((System.nanoTime() - startNs) / 1e6 / maxOf(1, frames), d.stats.motionRejected))
    }
}

/** Minimal 16-bit PCM WAV reader (mono or first channel). */
private fun readWav(f: File): Pair<Int, FloatArray> {
    val b = java.nio.ByteBuffer.wrap(f.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    require(b.getInt(0) == 0x46464952 && b.getInt(8) == 0x45564157) { "not a WAV file" }
    var pos = 12; var rate = 0; var channels = 1; var bits = 16
    while (pos + 8 <= b.limit()) {
        val id = b.getInt(pos); val size = b.getInt(pos + 4)
        if (id == 0x20746d66) { channels = b.getShort(pos + 10).toInt(); rate = b.getInt(pos + 12); bits = b.getShort(pos + 22).toInt() }
        if (id == 0x61746164) {
            require(bits == 16) { "only 16-bit PCM" }
            val n = size / 2 / channels
            return rate to FloatArray(n) { b.getShort(pos + 8 + it * 2 * channels) / 32768f }
        }
        pos += 8 + size + (size and 1)
    }
    error("no data chunk")
}

private fun fuse(clip: File, wav: File, audioSpeed: Double, roiArg: IntRect?, decimate: Int = 1) {
    val (rate, pcm) = readWav(wav)
    // A slowed-down track is real time × speed: treat it as recorded at rate × speed.
    val realRate = (rate * audioSpeed).toInt()
    val clicks = ArrayList<io.github.opendryfire.core.audio.ClickEvent>()
    val cd = io.github.opendryfire.core.audio.ClickDetector(realRate)
    val fusion = io.github.opendryfire.core.audio.ShotAudioFusion()
    var fed = 0
    fun feedUntil(tNs: Long) {
        val until = minOf(pcm.size.toLong(), tNs * realRate / 1_000_000_000L).toInt()
        while (fed < until) {
            val n = minOf(realRate / 100, until - fed)
            val before = clicks.size
            cd.process(pcm, fed, n, fed * 1_000_000_000L / realRate, clicks)
            for (i in before until clicks.size) {
                val c = clicks[i]
                println("click t=%.3fs snr=%.1f hi=%.2f decay=%.0fms peak=%.4f".format(c.timeNs / 1e9, c.snr, c.highFraction, c.decayMs, c.peak))
                fusion.onClick(c)
            }
            fed += n
        }
    }
    OdfClipReader(clip.inputStream()).use { r ->
        val roi = roiArg ?: IntRect(0, 0, r.header.roi.width, r.header.roi.height)
        val d = ShotDetector(DetectorConfig.DEFAULT, roi)
        var lastTs = 0L
        fun report(vs: List<io.github.opendryfire.core.audio.AudioVerdict>) = vs.forEach { v ->
            when (v) {
                is io.github.opendryfire.core.audio.AudioVerdict.Heard -> println("  HEARD shot ${v.shotId}: click at %.3fs (offset %.0f ms) refined onset %s".format(
                    v.click.timeNs / 1e9, (fusion.learnedOffsetNs ?: 0) / 1e6, v.refinedOnsetNs?.let { "%.4fs".format(it / 1e9) } ?: "-"))
                is io.github.opendryfire.core.audio.AudioVerdict.NotHeard -> println("  NOT HEARD shot ${v.shotId}" + if (v.expected) "" else " (clicks not reliable yet)")
                is io.github.opendryfire.core.audio.AudioVerdict.HeardNotSeen -> println("  HEARD, NOT SEEN at %.3fs (possible miss)".format(v.estimatedOnsetNs / 1e9))
            }
        }
        var index = 0
        for (frame in r) {
            if (index++ % decimate != 0) continue
            val ts = frame.meta.sensorTimestampNs
            lastTs = ts
            feedUntil(ts)
            for (e in d.process(frame)) when (e) {
                is DetectorEvent.ShotCompleted -> {
                    println("shot %d t=%.3fs x=%.1f y=%.1f".format(e.shot.id, e.shot.onsetNs / 1e9, e.shot.centroidPx.x, e.shot.centroidPx.y))
                    fusion.onShot(e.shot.id, e.shot.onsetNs, e.shot.uncertaintyNs)
                }
                is DetectorEvent.ShotCancelled -> fusion.cancelShot(e.id)
                is DetectorEvent.BlinkerMasked -> e.shotIds.forEach { fusion.cancelShot(it) }
                else -> Unit
            }
            report(fusion.advance(ts))
        }
        feedUntil(Long.MAX_VALUE / realRate)
        report(fusion.advance(lastTs + 2_000_000_000L))
        println("# heard rate %s, learned offset %s ms, room noise floor %.5f".format(fusion.heardRate, fusion.learnedOffsetNs?.div(1_000_000), cd.noiseFloor))
    }
}

private fun profile(f: File) {
    OdfClipReader(f.inputStream()).use { r ->
        val p = PulseProfiler(IntRect(0, 0, r.header.roi.width, r.header.roi.height), r.header.fps.toDouble())
        for (frame in r) p.addFrame(frame)
        val res = p.result()
        println("issues: ${res.issues}")
        res.profile?.let { println("profile: $it") }
        res.pulses.forEach { println("pulse frames=${it.frames} dur=%.1fms".format(it.durationNs / 1e6)) }
    }
}

private fun bench() {
    val ms = 1_000_000L
    val w = 640; val h = 480
    val s = SyntheticScene(w, h, seed = 99).apply { noiseSigma = 3.0; flickerAmplitude = 0.2 }
    val r = java.util.Random(5)
    repeat(50) { s.addPulse(Vec2(50 + r.nextDouble() * 540, 50 + r.nextDouble() * 380), (500 + it * 400L + r.nextInt(50)) * ms, (8 + r.nextInt(40)) * ms) }
    s.addStaticLight(Vec2(600.0, 40.0), 1000 * ms, 8000 * ms)
    s.addBlinker(Vec2(30.0, 450.0), 700 * ms, 1300 * ms, 40 * ms, 12)
    s.addGlobalChange(9000 * ms, 1.4)
    val d = ShotDetector(DetectorConfig.DEFAULT, IntRect(0, 0, w, h))
    val found = ArrayList<io.github.opendryfire.core.detect.PixelShot>()
    var frames = 0; var nanos = 0L
    for (f in s.frames(60, 16 * ms, 12 * ms, 21_000 * ms)) {
        val t = System.nanoTime()
        for (e in d.process(f)) when (e) {
            is DetectorEvent.ShotCompleted -> found += e.shot
            // The session retracts shots that turned out to be a blinking light (US-17).
            is DetectorEvent.BlinkerMasked -> found.removeAll { it.id in e.shotIds }
            else -> Unit
        }
        nanos += System.nanoTime() - t
        frames++
    }
    val tp = s.groundTruth.count { g -> found.any { it.centroidPx.distanceTo(g.px) < 2 } }
    val fp = found.count { f -> s.groundTruth.none { it.px.distanceTo(f.centroidPx) < 2 } }
    val err = s.groundTruth.mapNotNull { g -> found.minByOrNull { it.centroidPx.distanceTo(g.px) }?.centroidPx?.distanceTo(g.px)?.takeIf { it < 2 } }
    s.groundTruth.filter { g -> found.none { it.centroidPx.distanceTo(g.px) < 2 } }.forEach { println("missed $it") }
    found.filter { f -> s.groundTruth.none { it.px.distanceTo(f.centroidPx) < 2 } }.forEach { println("false $it") }
    println("recall %d/%d  false positives %d  mean position error %.2f px  %.2f ms/frame (%dx%d)".format(
        tp, s.groundTruth.size, fp, err.average(), nanos / 1e6 / frames, w, h))
}
