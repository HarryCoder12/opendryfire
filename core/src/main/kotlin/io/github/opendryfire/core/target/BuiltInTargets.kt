// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.target

import io.github.opendryfire.core.common.Vec2

/**
 * Built-in targets (T4). They are generated in code for exact geometry but use the same schema as
 * user files (TargetJson), so they can be exported and edited.
 *
 * All printed targets use a common sheet of 210 × 279 mm, which fits both A4 and US Letter
 * (the PDF centres it on the chosen paper).
 */
object BuiltInTargets {
    const val SHEET_W = 210.0
    const val SHEET_H = 279.0
    const val MARKER_SIZE = 12.0
    const val MARKER_INSET = 14.0

    /** ArUco DICT_4X4_50 inner 4x4 bits (1 = white), ids 0..3, generated with OpenCV. */
    val ARUCO_BITS: Map<Int, List<String>> = mapOf(
        0 to listOf("1011", "0101", "0011", "0010"),
        1 to listOf("0000", "1111", "1001", "1010"),
        2 to listOf("0011", "0011", "0010", "1101"),
        3 to listOf("1001", "1001", "0100", "0110"),
    )

    private const val BLACK = 0xFF000000L
    private const val WHITE = 0xFFFFFFFFL
    private const val GREY = 0xFF808080L

    private val sheet = SheetSpec(SHEET_W, SHEET_H)
    private val markers = listOf(
        MarkerSpec(0, Vec2(MARKER_INSET, MARKER_INSET), MARKER_SIZE),
        MarkerSpec(1, Vec2(SHEET_W - MARKER_INSET, MARKER_INSET), MARKER_SIZE),
        MarkerSpec(2, Vec2(SHEET_W - MARKER_INSET, SHEET_H - MARKER_INSET), MARKER_SIZE),
        MarkerSpec(3, Vec2(MARKER_INSET, SHEET_H - MARKER_INSET), MARKER_SIZE),
    )
    private val aim = Vec2(SHEET_W / 2, 128.0)
    private val scaleBar = Vec2(SHEET_W / 2 - 50.0, SHEET_H - 30.0)

    val bullseye: TargetDefinition = run {
        val radii = (1..10).map { it * 8.0 } // 10 ring r = 8 mm … 1 ring r = 80 mm
        val drawing = buildList<DrawOp> {
            for (v in 1..10) {
                val r = radii[10 - v]
                val black = v >= 7
                add(DrawOp.Circle(Vec2.ZERO, r, fill = if (black) BLACK else WHITE, stroke = if (black) WHITE else BLACK, strokeMm = 0.3))
            }
            for (v in 1..8) {
                val mid = (radii[10 - v] + radii[10 - v - 1]) / 2
                val color = if (v >= 7) WHITE else BLACK
                add(DrawOp.Text(Vec2(0.0, mid), v.toString(), 4.0, color))
                add(DrawOp.Text(Vec2(0.0, -mid), v.toString(), 4.0, color))
                add(DrawOp.Text(Vec2(mid, 0.0), v.toString(), 4.0, color))
                add(DrawOp.Text(Vec2(-mid, 0.0), v.toString(), 4.0, color))
            }
        }
        TargetDefinition(
            id = "bullseye", name = "Bullseye", description = "General 10-ring bullseye, 160 mm.",
            sheet = sheet, aimPoint = aim, registration = RegistrationKind.MARKERS, markers = markers,
            scoring = ScoringRule.Rings(radii, (10 downTo 1).toList(), innerTenRadiusMm = 4.0),
            drawing = drawing, artworkSizeMm = Vec2(160.0, 160.0), defaultCaliberMm = 9.0, scaleBarStartMm = scaleBar,
        )
    }

    /** ISSF 10 m air pistol target (ring diameters 11.5 … 155.5 mm, inner ten 5 mm). */
    val issfAirPistol: TargetDefinition = run {
        val diameters = listOf(11.5, 27.5, 43.5, 59.5, 75.5, 91.5, 107.5, 123.5, 139.5, 155.5)
        val radii = diameters.map { it / 2 }
        val drawing = buildList<DrawOp> {
            add(DrawOp.Circle(Vec2.ZERO, 85.0, fill = 0xFFF5F0E1L, stroke = null))
            for (i in 9 downTo 0) {
                val v = 10 - i
                val black = v >= 7
                add(DrawOp.Circle(Vec2.ZERO, radii[i], fill = if (black) BLACK else 0xFFF5F0E1L, stroke = if (black) WHITE else BLACK, strokeMm = 0.2))
            }
            add(DrawOp.Circle(Vec2.ZERO, 2.5, fill = null, stroke = WHITE, strokeMm = 0.2))
            for (v in 1..8) {
                val mid = (radii[10 - v] + radii[10 - v - 1]) / 2
                val color = if (v >= 7) WHITE else BLACK
                add(DrawOp.Text(Vec2(0.0, mid), v.toString(), 3.5, color))
                add(DrawOp.Text(Vec2(0.0, -mid), v.toString(), 3.5, color))
                add(DrawOp.Text(Vec2(mid, 0.0), v.toString(), 3.5, color))
                add(DrawOp.Text(Vec2(-mid, 0.0), v.toString(), 3.5, color))
            }
        }
        TargetDefinition(
            id = "issf-10m-air-pistol", name = "ISSF 10 m air pistol",
            description = "ISSF 10 m air pistol target. Print at full size for 10 m, or scaled to simulate 10 m from a shorter distance.",
            sheet = sheet, aimPoint = aim, registration = RegistrationKind.MARKERS, markers = markers,
            scoring = ScoringRule.Rings(radii, (10 downTo 1).toList(), innerTenRadiusMm = 2.5),
            drawing = drawing, artworkSizeMm = Vec2(170.0, 170.0), nominalDistanceM = 10.0, defaultCaliberMm = 4.5,
            scaleBarStartMm = scaleBar,
        )
    }

    /**
     * Practical (IPSC-style) target with A/C/D zones. Geometry is approximate (about 460 × 640 mm);
     * check it against the current IPSC rules before using it for official comparisons.
     */
    val practical: TargetDefinition = run {
        fun oct(hw: Double, bottom: Double, top: Double, cut: Double) = listOf(
            Vec2(-hw + cut, top), Vec2(hw - cut, top), Vec2(hw, top - cut), Vec2(hw, bottom + cut),
            Vec2(hw - cut, bottom), Vec2(-hw + cut, bottom), Vec2(-hw, bottom + cut), Vec2(-hw, top - cut),
        )
        fun rect(l: Double, b: Double, r: Double, t: Double) = listOf(Vec2(l, t), Vec2(r, t), Vec2(r, b), Vec2(l, b))
        val bodyD = oct(230.0, -240.0, 240.0, 70.0)
        val bodyC = oct(150.0, -180.0, 170.0, 40.0)
        val bodyA = rect(-75.0, -140.0, 75.0, 140.0)
        val headD = rect(-75.0, 245.0, 75.0, 395.0)
        val headC = rect(-60.0, 260.0, 60.0, 380.0)
        val headA = rect(-40.0, 290.0, 40.0, 360.0)
        val zones = listOf(
            Zone.Polygon("A", "A", bodyA), Zone.Polygon("A", "A", headA),
            Zone.Polygon("C", "C", bodyC), Zone.Polygon("C", "C", headC),
            Zone.Polygon("D", "D", bodyD), Zone.Polygon("D", "D", headD),
        )
        val tan = 0xFFC8A87AL
        val line = 0xFF6B5535L
        val drawing = listOf<DrawOp>(
            DrawOp.Polygon(bodyD, fill = tan, stroke = BLACK, strokeMm = 1.0),
            DrawOp.Polygon(headD, fill = tan, stroke = BLACK, strokeMm = 1.0),
            DrawOp.Polygon(bodyC, stroke = line, strokeMm = 1.0),
            DrawOp.Polygon(headC, stroke = line, strokeMm = 1.0),
            DrawOp.Polygon(bodyA, stroke = line, strokeMm = 1.0),
            DrawOp.Polygon(headA, stroke = line, strokeMm = 1.0),
            DrawOp.Text(Vec2(0.0, 0.0), "A", 30.0, line),
            DrawOp.Text(Vec2(110.0, 0.0), "C", 30.0, line),
            DrawOp.Text(Vec2(190.0, -150.0), "D", 30.0, line),
        )
        TargetDefinition(
            id = "practical", name = "Practical (IPSC-style)",
            description = "IPSC-style target with A/C/D zones (approximate geometry). Printed scaled to simulate distance.",
            sheet = sheet, aimPoint = Vec2(SHEET_W / 2, 150.0), registration = RegistrationKind.MARKERS, markers = markers,
            zones = zones,
            scoring = ScoringRule.Zones(
                mapOf("A" to ZoneValue(5.0, 5.0), "C" to ZoneValue(4.0, 3.0), "D" to ZoneValue(2.0, 1.0)),
                listOf("A", "C", "D"),
            ),
            drawing = drawing, artworkSizeMm = Vec2(460.0, 635.0), artworkCenterMm = Vec2(0.0, 77.5),
            nominalDistanceM = null, defaultCaliberMm = 9.0, scaleBarStartMm = Vec2(SHEET_W / 2 - 50.0, SHEET_H - 22.0),
        )
    }

    val all: List<TargetDefinition> = listOf(bullseye, issfAirPistol, practical)

    fun byId(id: String): TargetDefinition? = all.firstOrNull { it.id == id }

    const val ANY_SHEET_PREFIX = "any-sheet"

    /** Any rectangular sheet of known physical size, registered by its corners (T9). */
    fun anySheet(widthMm: Double, heightMm: Double, aim: Vec2? = null): TargetDefinition {
        require(widthMm in 20.0..2000.0 && heightMm in 20.0..2000.0) { "Sheet size out of range" }
        val a = aim ?: Vec2(widthMm / 2, heightMm / 2)
        return TargetDefinition(
            id = "$ANY_SHEET_PREFIX-${widthMm.toInt()}x${heightMm.toInt()}", name = "Any sheet ${widthMm.toInt()} × ${heightMm.toInt()} mm",
            description = "Any paper of known size; group-only scoring.",
            sheet = SheetSpec(widthMm, heightMm), aimPoint = a, registration = RegistrationKind.SHEET_CORNERS,
            scoring = ScoringRule.GroupOnly,
            drawing = listOf(
                DrawOp.Polygon(
                    listOf(Vec2(-a.x, a.y), Vec2(widthMm - a.x, a.y), Vec2(widthMm - a.x, a.y - heightMm), Vec2(-a.x, a.y - heightMm)),
                    fill = WHITE, stroke = GREY, strokeMm = 0.5,
                ),
                DrawOp.Line(Vec2(-8.0, 0.0), Vec2(8.0, 0.0), GREY, 0.5),
                DrawOp.Line(Vec2(0.0, -8.0), Vec2(0.0, 8.0), GREY, 0.5),
            ),
            artworkSizeMm = Vec2(widthMm, heightMm), artworkCenterMm = Vec2(widthMm / 2 - a.x, a.y - heightMm / 2),
            defaultCaliberMm = 9.0,
        )
    }

    const val DOTS_PREFIX = "dots"

    /**
     * The user's own target with 4 drawn dots (US-39). [widthMm] × [heightMm] is the measured distance between the dot
     * centres; [aim] (rectangle mm, origin top-left dot, y down) is the bull found between them, or the centre.
     * Id: "dots-170x257" or "dots-170x257@85.0,120.5".
     */
    fun dots(widthMm: Double, heightMm: Double, aim: Vec2? = null): TargetDefinition {
        require(widthMm in 20.0..2000.0 && heightMm in 20.0..2000.0) { "Dot spacing out of range" }
        val a = aim?.takeIf { it.x in 0.0..widthMm && it.y in 0.0..heightMm } ?: Vec2(widthMm / 2, heightMm / 2)
        val w = widthMm.toInt(); val h = heightMm.toInt()
        val id = "$DOTS_PREFIX-${w}x$h" + (aim?.let { "@%.1f,%.1f".format(java.util.Locale.ROOT, a.x, a.y) } ?: "")
        // Drawing in real mm (origin = aim, y up): the dot rectangle, the 4 dots and the aim point.
        fun real(x: Double, y: Double) = Vec2(x - a.x, a.y - y)
        val corners = listOf(real(0.0, 0.0), real(widthMm, 0.0), real(widthMm, heightMm), real(0.0, heightMm))
        return TargetDefinition(
            id = id, name = "Your target with 4 dots ($w × $h mm)",
            description = "Any target with 4 dots drawn around it; group-only scoring.",
            sheet = SheetSpec(widthMm, heightMm), aimPoint = a, registration = RegistrationKind.DOTS,
            scoring = ScoringRule.GroupOnly,
            drawing = listOf(DrawOp.Polygon(corners, fill = WHITE, stroke = GREY, strokeMm = 0.5)) +
                corners.map { DrawOp.Circle(it, 4.0, fill = BLACK) } + listOf(
                    DrawOp.Circle(Vec2.ZERO, minOf(widthMm, heightMm) * 0.12, stroke = GREY, strokeMm = 0.5),
                    DrawOp.Line(Vec2(-8.0, 0.0), Vec2(8.0, 0.0), GREY, 0.5),
                    DrawOp.Line(Vec2(0.0, -8.0), Vec2(0.0, 8.0), GREY, 0.5),
                ),
            artworkSizeMm = Vec2(widthMm + 12, heightMm + 12), artworkCenterMm = Vec2(widthMm / 2 - a.x, a.y - heightMm / 2),
            defaultCaliberMm = 9.0,
        )
    }

    /** Resolves built-in ids, any-sheet ids ("any-sheet-210x297") and dot targets ("dots-170x257@85.0,120.5"). */
    fun resolve(id: String): TargetDefinition? = byId(id) ?: runCatching {
        when {
            id.startsWith("$ANY_SHEET_PREFIX-") -> {
                val dims = id.removePrefix("$ANY_SHEET_PREFIX-").split("x").mapNotNull { it.toDoubleOrNull() }
                if (dims.size == 2) anySheet(dims[0], dims[1]) else null
            }
            id.startsWith("$DOTS_PREFIX-") -> {
                val body = id.removePrefix("$DOTS_PREFIX-")
                val dims = body.substringBefore('@').split("x").mapNotNull { it.toDoubleOrNull() }
                val aim = body.substringAfter('@', "").takeIf { it.isNotEmpty() }?.split(",")?.mapNotNull { it.toDoubleOrNull() }
                    ?.takeIf { it.size == 2 }?.let { Vec2(it[0], it[1]) }
                if (dims.size == 2) dots(dims[0], dims[1], aim) else null
            }
            else -> null
        }
    }.getOrNull()
}
