// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.target

import io.github.opendryfire.core.common.Vec2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

fun interface Scorer {
    /** @param realMm hit position in real-target mm (origin aim, y up). */
    fun score(realMm: Vec2, caliberMm: Double): ShotScore
}

object Scorers {
    fun forTarget(def: TargetDefinition, powerFactor: PowerFactor = PowerFactor.MINOR): Scorer = when (val rule = def.scoring) {
        is ScoringRule.Rings -> RingScorer(rule)
        is ScoringRule.Zones -> ZoneScorer(rule, def.zones, powerFactor)
        ScoringRule.GroupOnly -> GroupOnlyScorer(def)
    }
}

/** ISSF-style rings with the line-touch rule (S1). */
class RingScorer(private val rule: ScoringRule.Rings) : Scorer {
    init {
        require(rule.ringOuterRadiiMm.size == rule.values.size && rule.values.isNotEmpty())
    }

    override fun score(realMm: Vec2, caliberMm: Double): ShotScore {
        val edge = realMm.length() - caliberMm / 2.0
        for (i in rule.ringOuterRadiiMm.indices) {
            if (edge <= rule.ringOuterRadiiMm[i]) {
                val inner = i == 0 && rule.innerTenRadiusMm != null && edge <= rule.innerTenRadiusMm
                val v = rule.values[i]
                return ShotScore(v.toDouble(), if (inner) "X" else v.toString(), "ring$v", isMiss = false, isInnerTen = inner)
            }
        }
        return ShotScore(0.0, "M", null, isMiss = true)
    }
}

/** IPSC/IDPA/custom zones: the best zone touched by the hole wins (S3). */
class ZoneScorer(
    private val rule: ScoringRule.Zones,
    private val zones: List<Zone>,
    private val powerFactor: PowerFactor,
) : Scorer {
    override fun score(realMm: Vec2, caliberMm: Double): ShotScore {
        val r = caliberMm / 2.0
        for (id in rule.order) {
            val touched = zones.filter { it.id == id }.any { touches(it, realMm, r) }
            if (touched) {
                val v = rule.zoneValues[id] ?: continue
                val pts = if (powerFactor == PowerFactor.MAJOR) v.major else v.minor
                return ShotScore(pts, zones.first { it.id == id }.label, id, isMiss = false)
            }
        }
        return ShotScore(0.0, "M", null, isMiss = true)
    }

    companion object {
        fun touches(zone: Zone, p: Vec2, r: Double): Boolean = when (zone) {
            is Zone.Circle -> p.distanceTo(zone.center) - r <= zone.radiusMm
            is Zone.Polygon -> pointInPolygon(p, zone.points) || distanceToPolygon(p, zone.points) <= r
        }

        fun pointInPolygon(p: Vec2, poly: List<Vec2>): Boolean {
            var inside = false
            var j = poly.size - 1
            for (i in poly.indices) {
                val a = poly[i]; val b = poly[j]
                if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
                j = i
            }
            return inside
        }

        fun distanceToPolygon(p: Vec2, poly: List<Vec2>): Double {
            var best = Double.MAX_VALUE
            for (i in poly.indices) best = min(best, distanceToSegment(p, poly[i], poly[(i + 1) % poly.size]))
            return best
        }

        private fun distanceToSegment(p: Vec2, a: Vec2, b: Vec2): Double {
            val dx = b.x - a.x; val dy = b.y - a.y
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else max(0.0, min(1.0, ((p.x - a.x) * dx + (p.y - a.y) * dy) / len2))
            return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
        }
    }
}

/** Any sheet / unscored targets: hits on the sheet are hits, the rest are misses (T9, S6). */
class GroupOnlyScorer(private val def: TargetDefinition) : Scorer {
    override fun score(realMm: Vec2, caliberMm: Double): ShotScore {
        // real mm → sheet mm at print scale 1 (any-sheet targets are always 1:1)
        val sx = def.aimPoint.x + realMm.x
        val sy = def.aimPoint.y - realMm.y
        val onSheet = sx in 0.0..def.sheet.widthMm && sy in 0.0..def.sheet.heightMm
        return if (onSheet) ShotScore(0.0, "•", "sheet", isMiss = false) else ShotScore(0.0, "M", null, isMiss = true)
    }
}
