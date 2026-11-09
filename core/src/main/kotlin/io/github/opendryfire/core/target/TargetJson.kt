// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.target

import io.github.opendryfire.core.common.Vec2
import kotlinx.serialization.json.Json

class InvalidFileException(message: String) : Exception(message)

/** Strict, size-limited (de)serialization of target files (IMPLEMENTATION_PLAN §11.3). */
object TargetJson {
    const val MAX_BYTES = 1_000_000
    const val MAX_ZONES = 64
    const val MAX_POLYGON_POINTS = 256
    const val MAX_DRAW_OPS = 2000
    const val MAX_STRING = 200
    const val MAX_COORD_MM = 10_000.0

    val json = Json {
        ignoreUnknownKeys = false
        classDiscriminator = "type"
        encodeDefaults = true
        prettyPrint = true
    }

    fun encode(t: TargetDefinition): String = json.encodeToString(TargetDefinition.serializer(), t)

    fun decode(text: String): TargetDefinition {
        if (text.length > MAX_BYTES) throw InvalidFileException("File too large")
        val t = try {
            json.decodeFromString(TargetDefinition.serializer(), text)
        } catch (e: Exception) {
            throw InvalidFileException("Not a valid OpenDryFire target: ${e.message?.take(120)}")
        }
        validate(t)
        return t
    }

    fun validate(t: TargetDefinition) {
        fun check(ok: Boolean, msg: String) { if (!ok) throw InvalidFileException(msg) }
        fun ok(v: Double) = v.isFinite() && kotlin.math.abs(v) <= MAX_COORD_MM
        fun ok(p: Vec2) = ok(p.x) && ok(p.y)
        check(t.schema == 1, "Unsupported schema ${t.schema}")
        check(t.id.length in 1..MAX_STRING && t.id.all { it.isLetterOrDigit() || it in "-_." }, "Invalid id")
        check(t.name.length in 1..MAX_STRING && t.description.length <= 2000, "Invalid name")
        check(ok(t.sheet.widthMm) && ok(t.sheet.heightMm) && t.sheet.widthMm > 0 && t.sheet.heightMm > 0, "Invalid sheet")
        check(ok(t.aimPoint) && ok(t.artworkSizeMm) && t.artworkSizeMm.x > 0 && t.artworkSizeMm.y > 0, "Invalid geometry")
        check(t.defaultCaliberMm in 0.5..30.0, "Invalid caliber")
        check(t.nominalDistanceM == null || t.nominalDistanceM in 1.0..2000.0, "Invalid distance")
        if (t.registration == RegistrationKind.MARKERS) {
            check(t.markers.map { it.arucoId }.sorted() == listOf(0, 1, 2, 3), "Marker targets need markers 0..3")
            check(t.markers.all { ok(it.centerMm) && it.sizeMm in 5.0..50.0 }, "Invalid marker")
        }
        check(t.zones.size <= MAX_ZONES, "Too many zones")
        t.zones.forEach { z ->
            check(z.id.length in 1..MAX_STRING && z.label.length <= MAX_STRING, "Invalid zone id")
            when (z) {
                is Zone.Circle -> check(ok(z.center) && ok(z.radiusMm) && z.radiusMm > 0, "Invalid circle zone")
                is Zone.Polygon -> check(z.points.size in 3..MAX_POLYGON_POINTS && z.points.all { ok(it) }, "Invalid polygon zone")
            }
        }
        when (val s = t.scoring) {
            is ScoringRule.Rings -> check(
                s.values.size == s.ringOuterRadiiMm.size && s.values.size in 1..20 &&
                    s.ringOuterRadiiMm.all { ok(it) && it > 0 } && s.ringOuterRadiiMm.zipWithNext().all { (a, b) -> a < b },
                "Invalid rings",
            )
            is ScoringRule.Zones -> check(
                s.order.isNotEmpty() && s.order.size <= MAX_ZONES && s.order.all { id -> t.zones.any { it.id == id } && id in s.zoneValues },
                "Invalid zone scoring",
            )
            ScoringRule.GroupOnly -> Unit
        }
        check(t.drawing.size <= MAX_DRAW_OPS, "Too many drawing operations")
        t.drawing.forEach { d ->
            when (d) {
                is DrawOp.Circle -> check(ok(d.center) && ok(d.radiusMm) && d.radiusMm > 0, "Invalid circle")
                is DrawOp.Polygon -> check(d.points.size in 2..MAX_POLYGON_POINTS && d.points.all { ok(it) }, "Invalid polygon")
                is DrawOp.Line -> check(ok(d.a) && ok(d.b), "Invalid line")
                is DrawOp.Text -> check(ok(d.at) && d.text.length <= MAX_STRING && d.sizeMm in 0.5..200.0, "Invalid text")
            }
        }
    }
}
