// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.cli

import io.github.opendryfire.core.clip.OdfClipReader
import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.detect.MovementMonitor
import io.github.opendryfire.core.detect.MovementReference
import io.github.opendryfire.core.detect.MovementStatus
import java.io.File

/**
 * `track <clip> <x,y> <x,y> <x,y> <x,y> [--every N] [--from F]`: runs the movement monitor (T11) over a clip as the
 * app does (reference at frame F, a check every N frames) and prints each status. Points are clip pixels.
 */
fun track(clip: File, points: List<Vec2>, every: Int, from: Int) {
    OdfClipReader(clip.inputStream()).use { r ->
        var mon: MovementMonitor? = null
        val counts = HashMap<String, Int>()
        for ((i, f) in r.withIndex()) {
            if (i == from) { mon = MovementMonitor(MovementReference.capture(f, points)); continue }
            val m = mon ?: continue
            if ((i - from) % every != 0) continue
            val st = m.check(f)
            val name = st::class.simpleName ?: "?"
            counts[name] = (counts[name] ?: 0) + 1
            val detail = when (st) {
                is MovementStatus.Drift -> "shift %.2f px → %s".format(st.shiftPx, st.points.joinToString(" ") { "%.1f,%.1f".format(it.x, it.y) })
                is MovementStatus.Moved -> "max shift %.1f".format(st.maxShiftPx)
                else -> ""
            }
            println("t=%.2fs %-8s %s".format(f.meta.sensorTimestampNs / 1e9, name, detail))
        }
        println("# $counts")
    }
}
