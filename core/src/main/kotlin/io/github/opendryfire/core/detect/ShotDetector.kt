// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.detect

import io.github.opendryfire.core.common.IntRect
import io.github.opendryfire.core.common.Vec2
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max

data class PixelShot(
    val id: Long,
    /** Centroid in full-frame pixel coordinates (sensor orientation). */
    val centroidPx: Vec2,
    /** Estimated onset (middle of the first exposure of the centroid row), ns BOOTTIME. */
    val onsetNs: Long,
    val uncertaintyNs: Long,
    val durationNs: Long,
    val frames: Int,
    val peakLuma: Int,
    val peakDelta: Int,
    val peakColor: Int,
    val meanCrOffset: Double,
    val areaPx: Int,
    val energy: Double,
    val confidence: Double,
    /** Motion measures of the strongest frame (D16d), for the debug log: see ringChange / ringColor in [ShotDetector]. */
    val ringChange: Double = 0.0,
    val ringColor: Double = 0.0,
)

enum class CancelReason { STATIC_LIGHT, LIGHTING_CHANGE, BLINKER, MOTION }

sealed interface DetectorEvent {
    /** Provisional, emitted on the first frame of a pulse for low latency (D9). */
    data class ShotStarted(val id: Long, val px: Vec2, val onsetNs: Long) : DetectorEvent
    data class ShotCompleted(val shot: PixelShot) : DetectorEvent
    data class ShotCancelled(val id: Long, val reason: CancelReason) : DetectorEvent
    data class LightingChanged(val atNs: Long) : DetectorEvent
    data class StaticLightMasked(val px: Vec2) : DetectorEvent
    data class StaticLightGone(val px: Vec2) : DetectorEvent
    data class BlinkerMasked(val px: Vec2, val shotIds: List<Long>) : DetectorEvent
}

class DetectorStats {
    var frames: Long = 0; internal set
    var lastMeanLuma: Double = 0.0; internal set
    var lastCandidates: Int = 0; internal set
    var medianNoise: Double = 0.0; internal set
    var lastBlobs: Int = 0; internal set
    /** Spots rejected by the motion, many-spots and covered guards (D16d). */
    var motionRejected: Long = 0; internal set
}

/**
 * Laser shot detector (IMPLEMENTATION_PLAN §5). Not thread-safe: call [process] from one thread, in frame order.
 * @param roi region in full-frame pixels; only this area is analyzed.
 * @param ignoreMask optional roi-sized mask, true = ignore (D6).
 */
class ShotDetector(
    val config: DetectorConfig,
    val roi: IntRect,
    ignoreMask: BooleanArray? = null,
) {
    private val w = roi.width
    private val h = roi.height
    private val hx0 = roi.left / 2
    private val hy0 = roi.top / 2
    private val hw = (roi.right + 1) / 2 - hx0
    private val hh = (roi.bottom + 1) / 2 - hy0
    private val yBuf = ByteArray(w * h)
    private val vBuf = ByteArray(hw * hh)
    /** Background of the V (Cr) plane: colour is measured as the rise over it, so warm light or tinted paper does not count as red. */
    private val bgV = FloatArray(hw * hh)
    private val bg = FloatArray(w * h)
    private val noise = FloatArray(w * h)
    /**
     * Highest luma (0..255) that is still background, per pixel: floor(bg + threshold), 255 = never a candidate
     * (masked). The per-frame scan is then one byte comparison per pixel, which is what lets a phone keep 60 fps.
     */
    private val limit = ByteArray(w * h)
    /** When each interleaved set of background rows was last updated (see [BG_STRIPES]). */
    private val stripeTs = LongArray(BG_STRIPES)
    private val mask: BooleanArray? = ignoreMask?.also { require(it.size == w * h) }
    private val dynMask = BooleanArray(w * h)
    private var candidates = IntArray(4096)
    private var nCand = 0
    private val candStamp = IntArray(w * h)
    private val visitStamp = IntArray(w * h)
    private var stamp = 0
    private var stack = IntArray(4096)

    private var frameCount = 0L
    private var prevMeanLuma = -1.0
    private var prevTs = Long.MIN_VALUE
    private var suppressUntilNs = Long.MIN_VALUE
    private var fastBaselineUntilNs = Long.MIN_VALUE
    private var nextId = 1L
    /** Usual mean luma of the ROI, for the covered guard (D16d). */
    private var usualMean = -1.0

    private val tAbsF = config.tAbs.toFloat()
    private val tDarkF = config.tAbsDark.toFloat()
    private val refScale = 1f / (config.referenceLuma + 10)
    private val noiseKF = config.noiseK.toFloat()

    /** Luma-change threshold at pixel [i]: local (dark areas reflect less laser light) and ≥ noiseK × noise. */
    private fun thresholdAt(i: Int): Float {
        var t = tAbsF * (bg[i] + 10f) * refScale
        if (t > tAbsF) t = tAbsF
        if (t < tDarkF) t = tDarkF
        val n = noiseKF * noise[i]
        return if (n > t) n else t
    }

    private fun updateLimit(i: Int) {
        limit[i] = if (dynMask[i] || (mask != null && mask[i])) 255.toByte()
        else (bg[i] + thresholdAt(i)).toInt().coerceIn(0, 255).toByte()
    }

    /** [ringChange]: fraction of the ring around the spot that changed too (motion, not a laser; D16d). */
    private class Blob(val area: Int, val cx: Double, val cy: Double, val energy: Double, val peakLuma: Int, val peakDelta: Int, val peakColor: Int, val meanCr: Double, val ringChange: Double, val ringColor: Double)

    private class Track(val id: Long, val firstTs: Long, val onsetNs: Long, val uncertaintyNs: Long) {
        var lastTs = firstTs
        var missed = 0
        var frames = 0
        var sumE = 0.0; var sumXE = 0.0; var sumYE = 0.0
        var peakLuma = 0; var peakDelta = 0; var peakColor = 0; var maxArea = 0
        var sumCr = 0.0
        var isStatic = false
        /** Ring change (D16d) of the frame with the strongest rise: a pulse that started mid-frame is judged lit. */
        var peakRing = 0.0
        var peakRingColor = 0.0
        val pos get() = Vec2(sumXE / sumE, sumYE / sumE)
        var maskRadius = 0.0
    }

    private class Recent(val id: Long, val pos: Vec2, val onsetNs: Long, val endNs: Long, val durationNs: Long)

    private val tracks = ArrayList<Track>()
    private val recent = ArrayDeque<Recent>()
    private val blinkerMasks = ArrayList<Pair<Vec2, Double>>()
    /** Times of the last spots rejected as motion (busy guard, D16e). */
    private val rejectedAt = ArrayDeque<Long>()

    private fun rejectMotion(ts: Long, n: Int = 1) {
        stats.motionRejected += n
        repeat(n) { rejectedAt.addLast(ts) }
        while (rejectedAt.size > 64) rejectedAt.removeFirst()
    }

    val stats = DetectorStats()

    fun reset() {
        frameCount = 0; prevMeanLuma = -1.0; usualMean = -1.0; tracks.clear(); recent.clear(); rejectedAt.clear(); prevTs = Long.MIN_VALUE
        dynMask.fill(false); blinkerMasks.clear()
    }

    fun process(frame: FrameView): List<DetectorEvent> {
        require(frame.width >= roi.right && frame.height >= roi.bottom) { "Frame smaller than ROI" }
        val m = frame.meta
        val ts = m.sensorTimestampNs
        for (r in 0 until h) frame.copyLumaRow(roi.top + r, roi.left, w, yBuf, r * w)
        for (r in 0 until hh) frame.copyChromaVRow(hy0 + r, hx0, hw, vBuf, r * hw)
        val events = ArrayList<DetectorEvent>(2)
        val dt = if (prevTs == Long.MIN_VALUE) m.frameDurationNs else (ts - prevTs).coerceAtLeast(1)
        prevTs = ts
        frameCount++
        stats.frames = frameCount

        // Warm-up: initialise the background quickly.
        if (frameCount <= config.warmupFrames) {
            var sum = 0L
            for (i in 0 until w * h) {
                val yv = (yBuf[i].toInt() and 0xFF).toFloat()
                if (frameCount == 1L) { bg[i] = yv; noise[i] = 2f } else {
                    val d = yv - bg[i]
                    bg[i] += d * 0.3f
                    noise[i] += (abs(d) - noise[i]) * 0.3f
                }
                sum += yv.toLong()
            }
            for (i in 0 until hw * hh) {
                val v = (vBuf[i].toInt() and 0xFF).toFloat()
                bgV[i] = if (frameCount == 1L) v else bgV[i] + (v - bgV[i]) * 0.3f
            }
            prevMeanLuma = sum.toDouble() / (w * h)
            stats.lastMeanLuma = prevMeanLuma
            stripeTs.fill(ts)
            if (frameCount == config.warmupFrames.toLong()) for (i in 0 until w * h) updateLimit(i)
            return events
        }

        // Stage 1+2: candidates by luma rise over the background.
        nCand = 0
        stamp++
        var sum = 0L
        val yb = yBuf; val lim = limit
        for (i in 0 until w * h) {
            val yv = yb[i].toInt() and 0xFF
            sum += yv
            // Dark (black ring) areas reflect much less laser light: the threshold scales with the background.
            if (yv > (lim[i].toInt() and 0xFF)) {
                if (nCand == candidates.size) candidates = candidates.copyOf(nCand * 2)
                candidates[nCand++] = i
                candStamp[i] = stamp
            }
        }
        val mean = sum.toDouble() / (w * h)
        stats.lastMeanLuma = mean
        stats.lastCandidates = nCand
        // Covered guard (D16d): a hand over the lens or the target makes the picture much darker than usual. The
        // usual brightness follows slowly (≈3 s), so a light switched off stops blocking shots after a few seconds.
        if (usualMean < 0) usualMean = mean
        val covered = mean < config.coveredFraction * usualMean
        usualMean += (mean - usualMean) * (1.0 - exp(-dt / 3e9))

        // Stage 3: global change guard.
        val globalChange = nCand > config.globalChangeFraction * w * h ||
            (prevMeanLuma > 5 && abs(mean - prevMeanLuma) / prevMeanLuma > config.globalLumaChange)
        prevMeanLuma = mean
        if (globalChange) {
            for (i in 0 until w * h) bg[i] = (yBuf[i].toInt() and 0xFF).toFloat()
            for (i in 0 until hw * hh) bgV[i] = (vBuf[i].toInt() and 0xFF).toFloat()
            for (t in tracks) if (!t.isStatic) events += DetectorEvent.ShotCancelled(t.id, CancelReason.LIGHTING_CHANGE)
            tracks.clear()
            dynMask.fill(false)
            stripeTs.fill(ts)
            for (i in 0 until w * h) updateLimit(i)
            suppressUntilNs = ts + config.lightingSuppressNs
            fastBaselineUntilNs = ts + 1_000_000_000L
            events += DetectorEvent.LightingChanged(ts)
            return events
        }

        // Stage 4+5: blobs.
        val blobs = findBlobs()
        stats.lastBlobs = blobs.size

        // Background update (not on candidate pixels), every BG_STRIPES-th row per frame: the background is slow (≈1 s),
        // so each row can wait a few frames; its step then covers the whole time since its last update.
        val stripe = (frameCount % BG_STRIPES).toInt()
        val tau = if (ts < fastBaselineUntilNs) 100_000_000.0 else config.backgroundTauNs.toDouble()
        val alpha = (1.0 - exp(-(ts - stripeTs[stripe]) / tau)).toFloat()
        stripeTs[stripe] = ts
        for (r in stripe until h step BG_STRIPES) for (i in r * w until (r + 1) * w) {
            if (candStamp[i] == stamp) continue
            val yv = (yBuf[i].toInt() and 0xFF).toFloat()
            val d = yv - bg[i]
            bg[i] += d * alpha
            val nz = noise[i] + (abs(d) - noise[i]) * alpha
            noise[i] = if (nz < 1f) 1f else nz
            updateLimit(i)
        }
        for (r in stripe until hh step BG_STRIPES) for (i in r * hw until (r + 1) * hw) {
            val v = (vBuf[i].toInt() and 0xFF).toFloat()
            val d = v - bgV[i]
            // A one-frame laser pulse barely moves the slow background; a large jump is held back like luma candidates.
            if (d > -24f && d < 24f) bgV[i] += d * alpha
        }
        if (frameCount % 30 == 0L) stats.medianNoise = sampleMedianNoise()

        // Stage 6: pulse tracking.
        val matched = BooleanArray(blobs.size)
        for (t in tracks) {
            if (t.isStatic) {
                // Masked lights produce no candidates; check directly whether the masked area is still lit.
                if (maskedAreaLit(t.pos, t.maskRadius)) { t.lastTs = ts; t.missed = 0 } else t.missed++
                continue
            }
            var best = -1; var bestD = Double.MAX_VALUE
            val p = t.pos
            for (bi in blobs.indices) {
                if (matched[bi]) continue
                val d = hypot(blobs[bi].cx - p.x, blobs[bi].cy - p.y)
                if (d < bestD) { bestD = d; best = bi }
            }
            if (best >= 0 && bestD <= max(config.minSeparationPx, 2.5 * kotlin.math.sqrt(t.maxArea.toDouble()))) {
                matched[best] = true
                addToTrack(t, blobs[best], ts)
            } else {
                t.missed++
            }
        }
        val suppressed = ts < suppressUntilNs || covered
        val born = ArrayList<Track>(2)
        for (bi in blobs.indices) {
            if (matched[bi]) continue
            val b = blobs[bi]
            val pos = Vec2(b.cx, b.cy)
            if (suppressed) continue
            // A dot split into fragments (white core + red halo, or a dot across the edge of black ink) is one shot.
            val near = tracks.filter { !it.isStatic && it.lastTs == ts }
                .minByOrNull { it.pos.distanceTo(pos) }
                ?.takeIf { it.pos.distanceTo(pos) <= max(config.minSeparationPx, 2.5 * kotlin.math.sqrt(max(it.maxArea, b.area).toDouble())) }
            if (near != null) { addToTrack(near, b, ts); continue }
            if (recent.any { it.pos.distanceTo(pos) < max(config.minSeparationPx, 10.0) && ts - it.endNs < config.cooldownNs }) continue
            if (blinkerMasks.any { it.first.distanceTo(pos) < it.second }) continue
            // Obvious motion is dropped at once; the rest is judged on the pulse's strongest frame (finishTrack).
            if (b.ringChange > 2 * config.ringChangeFraction) { rejectMotion(ts); continue }
            val rowStart = rowStartNs(m, b.cy)
            val t = Track(nextId++, ts, rowStart + m.exposureNs / 2, max(m.exposureNs, m.frameDurationNs) / 2)
            addToTrack(t, b, ts)
            tracks += t
            born += t
        }
        // One laser makes one spot; several new spots at once are sensor noise (dark picture) or motion.
        if (born.size > config.maxNewSpotsPerFrame) {
            tracks.removeAll(born.toSet()); rejectMotion(ts, born.size)
        } else for (t in born) events += DetectorEvent.ShotStarted(t.id, toFrame(t.pos), t.onsetNs)

        // Static lights and finished tracks.
        val it = tracks.iterator()
        while (it.hasNext()) {
            val t = it.next()
            if (!t.isStatic && t.lastTs - t.firstTs > config.staticLightNs) {
                t.isStatic = true
                events += DetectorEvent.ShotCancelled(t.id, CancelReason.STATIC_LIGHT)
                events += DetectorEvent.StaticLightMasked(toFrame(t.pos))
                t.maskRadius = 2.0 * kotlin.math.sqrt(t.maxArea.toDouble()) + 3
                setDynMask(t.pos, t.maskRadius, true)
            }
            if (t.missed > config.mergeGapFrames) {
                it.remove()
                if (t.isStatic) {
                    setDynMask(t.pos, t.maskRadius, false)
                    // Cooldown at the spot: the fading light's last rolling-shutter band must not become a shot.
                    recent.addLast(Recent(-1, t.pos, t.onsetNs, ts + config.cooldownNs, 0))
                    events += DetectorEvent.StaticLightGone(toFrame(t.pos))
                } else {
                    finishTrack(t, m, events)
                }
            }
        }
        return events
    }

    private fun finishTrack(t: Track, m: FrameMeta, events: MutableList<DetectorEvent>) {
        val duration = (t.lastTs - t.firstTs) + m.exposureNs
        val pos = t.pos
        val busy = rejectedAt.count { it >= t.firstTs - config.busyWindowNs } >= config.busySpots
        if (t.peakRing > config.ringChangeFraction || t.peakRingColor > config.ringColorFraction || busy) {
            // Something moved around the spot at its brightest: a hand, sleeve or body, not a laser.
            if (!busy) rejectMotion(t.lastTs) else stats.motionRejected++
            events += DetectorEvent.ShotCancelled(t.id, CancelReason.MOTION)
            return
        }
        // Blinker detection: ≥4 events at the same spot (≤1.5 px) with regular intervals (±10 %) and durations (±15 %).
        val spread = config.blinkerMaxSpreadPx
        val same = recent.filter { it.pos.distanceTo(pos) <= spread } + Recent(t.id, pos, t.onsetNs, t.lastTs, duration)
        if (config.blinkerDetection && same.size >= 4) {
            val last4 = same.takeLast(4)
            val intervals = last4.zipWithNext { a, b -> (b.onsetNs - a.onsetNs).toDouble() }
            val mi = intervals.average()
            val md = last4.map { it.durationNs.toDouble() }.average()
            val q = m.frameDurationNs // durations and onsets are quantized to frames
            val regular = intervals.all { abs(it - mi) <= 0.10 * mi + q } && last4.all { abs(it.durationNs - md) <= 0.15 * md + q }
            if (regular) {
                blinkerMasks += pos to 6.0
                events += DetectorEvent.ShotCancelled(t.id, CancelReason.BLINKER)
                events += DetectorEvent.BlinkerMasked(toFrame(pos), last4.dropLast(1).map { it.id })
                recent.removeAll { it.pos.distanceTo(pos) <= spread }
                return
            }
        }
        recent.addLast(Recent(t.id, pos, t.onsetNs, t.lastTs, duration))
        while (recent.size > 32) recent.removeFirst()
        val contrast = t.peakDelta.toDouble() / max(1, config.tAbs)
        val colorOk = if (config.anyColor) 1.0 else (t.peakColor.toDouble() / max(1, config.tColor)).coerceAtMost(2.0) / 2
        val confidence = ((contrast / 3.0).coerceAtMost(1.0) * 0.6 + colorOk * 0.4).coerceIn(0.0, 1.0)
        events += DetectorEvent.ShotCompleted(
            PixelShot(
                id = t.id, centroidPx = toFrame(pos), onsetNs = t.onsetNs, uncertaintyNs = t.uncertaintyNs,
                durationNs = duration, frames = t.frames, peakLuma = t.peakLuma, peakDelta = t.peakDelta,
                peakColor = t.peakColor, meanCrOffset = t.sumCr / t.frames, areaPx = t.maxArea, energy = t.sumE,
                confidence = confidence, ringChange = t.peakRing, ringColor = t.peakRingColor,
            ),
        )
    }

    private fun addToTrack(t: Track, b: Blob, ts: Long) {
        val newFrame = t.frames == 0 || t.lastTs != ts
        t.lastTs = ts; t.missed = 0
        if (newFrame) { t.frames++; t.sumCr += b.meanCr }
        t.sumE += b.energy; t.sumXE += b.cx * b.energy; t.sumYE += b.cy * b.energy
        if (b.peakDelta > t.peakDelta) { t.peakRing = b.ringChange; t.peakRingColor = b.ringColor }
        t.peakLuma = max(t.peakLuma, b.peakLuma); t.peakDelta = max(t.peakDelta, b.peakDelta)
        t.peakColor = max(t.peakColor, b.peakColor); t.maxArea = max(t.maxArea, b.area)
    }

    private fun rowStartNs(m: FrameMeta, roiRow: Double): Long {
        val row = roiRow + roi.top + m.cropTop
        return m.sensorTimestampNs + if (m.sensorRows > 0) (row / m.sensorRows * m.rollingShutterSkewNs).toLong() else 0L
    }

    private fun toFrame(p: Vec2) = Vec2(p.x + roi.left, p.y + roi.top)

    private fun findBlobs(): List<Blob> {
        val out = ArrayList<Blob>()
        val visit = stamp
        for (ci in 0 until nCand) {
            val seed = candidates[ci]
            if (visitStamp[seed] == visit) continue
            var sp = 0
            stack[sp++] = seed
            visitStamp[seed] = visit
            var area = 0; var e = 0.0; var sx = 0.0; var sy = 0.0
            var minX = Int.MAX_VALUE; var maxX = -1; var minY = Int.MAX_VALUE; var maxY = -1
            var peakLuma = 0; var peakDelta = 0
            while (sp > 0) {
                val i = stack[--sp]
                val x = i % w; val y = i / w
                val yv = yBuf[i].toInt() and 0xFF
                val d = (yv - bg[i]).toDouble()
                area++; e += d; sx += x * d; sy += y * d
                if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
                if (yv > peakLuma) peakLuma = yv
                if (d > peakDelta) peakDelta = d.toInt()
                if (area > config.maxAreaPx * 4) continue
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val ni = ny * w + nx
                    if (candStamp[ni] == stamp && visitStamp[ni] != visit) {
                        visitStamp[ni] = visit
                        if (sp == stack.size) stack = stack.copyOf(sp * 2)
                        stack[sp++] = ni
                    }
                }
            }
            if (area < config.minAreaPx || area > config.maxAreaPx || e <= 0) continue
            val bboxArea = (maxX - minX + 1) * (maxY - minY + 1)
            if (area.toDouble() / bboxArea < config.minFill) continue
            // Colour: examine half-res V over the bbox (+1 half pixel); take the max colour score and mean Cr offset.
            var peakColor = Int.MIN_VALUE; var crSum = 0.0; var crN = 0
            // ROI x → full-frame x → half-res column relative to the copied V window.
            val hx1 = ((roi.left + (minX - 2).coerceAtLeast(0)) / 2 - hx0).coerceIn(0, hw - 1)
            val hx2 = ((roi.left + (maxX + 2).coerceAtMost(w - 1)) / 2 - hx0).coerceIn(0, hw - 1)
            val hy1 = ((roi.top + (minY - 2).coerceAtLeast(0)) / 2 - hy0).coerceIn(0, hh - 1)
            val hy2 = ((roi.top + (maxY + 2).coerceAtMost(h - 1)) / 2 - hy0).coerceIn(0, hh - 1)
            for (hy in hy1..hy2) for (hx in hx1..hx2) {
                val vi = hy * hw + hx
                val cr = ((vBuf[vi].toInt() and 0xFF) - bgV[vi]).roundToInt()
                crSum += cr; crN++
                val score = if (config.color == LaserColor.RED) cr else -cr
                if (score > peakColor) peakColor = score
            }
            // Partial exposures (pulse split over frames) scale chroma with luma, so the colour gate scales too.
            val requiredColor = maxOf(config.minColor.toDouble(), minOf(config.tColor.toDouble(), config.minColorRatio * peakDelta))
            if (!config.anyColor && peakColor < requiredColor) continue
            out += Blob(area, sx / e, sy / e, e, peakLuma, peakDelta, peakColor, if (crN > 0) crSum / crN else 0.0, ringChange(sx / e, sy / e, area, peakDelta), ringColor(sx / e, sy / e, area, peakColor))
        }
        return out
    }

    /**
     * Mean luma change in the ring around a spot (2·r+3 … +max(6, 2·r) px, r = spot radius), relative to the spot's
     * own rise. A laser lights a spot on a still background (≈0.05); a hand, sleeve or body changes the surroundings
     * as much as the spot (≥0.5). Lit pixels (the dot's glow, a second fragment) are left out. The shooter's still
     * shadow does not count: the background has absorbed it.
     */
    private fun ringChange(cx: Double, cy: Double, area: Int, peakDelta: Int): Double {
        val rb = kotlin.math.sqrt(area / Math.PI)
        val r1 = 2 * rb + 3; val r2 = r1 + max(6.0, 2 * rb)
        val x0 = (cx - r2).toInt().coerceAtLeast(0); val x1 = (cx + r2).toInt().coerceAtMost(w - 1)
        val y0 = (cy - r2).toInt().coerceAtLeast(0); val y1 = (cy + r2).toInt().coerceAtMost(h - 1)
        var n = 0; var sum = 0.0
        for (y in y0..y1) for (x in x0..x1) {
            val r = hypot(x - cx, y - cy)
            if (r < r1 || r > r2) continue
            val i = y * w + x
            if ((mask != null && mask[i]) || candStamp[i] == stamp) continue
            n++
            sum += abs((yBuf[i].toInt() and 0xFF) - bg[i])
        }
        return if (n < 8 || peakDelta <= 0) 0.0 else sum / n / peakDelta
    }

    /**
     * Mean colour rise in the ring around a spot, relative to the spot's own (D16e). A hand is about as bright as
     * paper, so over a printed target only the black parts seem to light up and [ringChange] stays low; but the skin
     * colours the paper around them just as much. A laser colours only its spot.
     */
    private fun ringColor(cx: Double, cy: Double, area: Int, peakColor: Int): Double {
        if (peakColor <= 0) return 0.0
        val rb = kotlin.math.sqrt(area / Math.PI)
        val r1 = (2 * rb + 3) / 2; val r2 = r1 + max(4.0, rb)            // half-resolution pixels
        val hx = (cx + roi.left) / 2 - hx0; val hy = (cy + roi.top) / 2 - hy0
        var n = 0; var sum = 0.0
        for (y in (hy - r2).toInt().coerceAtLeast(0)..(hy + r2).toInt().coerceAtMost(hh - 1))
            for (x in (hx - r2).toInt().coerceAtLeast(0)..(hx + r2).toInt().coerceAtMost(hw - 1)) {
                val r = hypot(x - hx, y - hy)
                if (r < r1 || r > r2) continue
                val i = y * hw + x
                n++; sum += (vBuf[i].toInt() and 0xFF) - bgV[i]
            }
        if (n < 8) return 0.0
        return (if (config.color == LaserColor.RED) sum else -sum) / n / peakColor
    }

    private fun maskedAreaLit(p: Vec2, r: Double): Boolean {
        val x0 = (p.x - r).toInt().coerceAtLeast(0); val x1 = (p.x + r).toInt().coerceAtMost(w - 1)
        val y0 = (p.y - r).toInt().coerceAtLeast(0); val y1 = (p.y + r).toInt().coerceAtMost(h - 1)
        for (y in y0..y1) for (x in x0..x1) {
            val i = y * w + x
            if ((yBuf[i].toInt() and 0xFF) - bg[i] > config.tAbs) return true
        }
        return false
    }

    private fun setDynMask(p: Vec2, r: Double, value: Boolean) {
        val x0 = (p.x - r).toInt().coerceAtLeast(0); val x1 = (p.x + r).toInt().coerceAtMost(w - 1)
        val y0 = (p.y - r).toInt().coerceAtLeast(0); val y1 = (p.y + r).toInt().coerceAtMost(h - 1)
        for (y in y0..y1) for (x in x0..x1) if (hypot(x - p.x, y - p.y) <= r) {
            dynMask[y * w + x] = value
            updateLimit(y * w + x)
        }
    }

    private fun sampleMedianNoise(): Double {
        val n = minOf(512, w * h)
        val step = maxOf(1, (w * h) / n)
        val s = FloatArray(n) { noise[minOf(w * h - 1, it * step)] }
        s.sort()
        return s[n / 2].toDouble()
    }

    private companion object {
        /** The background is updated in this many interleaved row sets, one per frame. */
        const val BG_STRIPES = 4
    }
}
