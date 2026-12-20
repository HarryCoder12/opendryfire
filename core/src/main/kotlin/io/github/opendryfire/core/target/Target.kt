// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.target

import io.github.opendryfire.core.common.Vec2
import io.github.opendryfire.core.geometry.AngleMath
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * MARKERS: the 4 solid black dots printed at fixed sheet positions (old printouts: ArUco squares there). SHEET_CORNERS: the corners of a plain sheet.
 * DOTS: 4 dots the user drew at the corners of a measured rectangle; the "sheet" is that rectangle (US-39).
 */
enum class RegistrationKind { MARKERS, SHEET_CORNERS, DOTS }

@Serializable
data class SheetSpec(val widthMm: Double, val heightMm: Double)

/** A solid black registration dot of diameter [sizeMm] printed at a fixed sheet position (not scaled with the artwork). [arucoId] 0..3 is its order: TL, TR, BR, BL. */
@Serializable
data class MarkerSpec(val arucoId: Int, val centerMm: Vec2, val sizeMm: Double)

/**
 * Coordinates:
 *  - sheet mm: origin top-left of the sheet, y down (markers, aim point, scale bar)
 *  - real mm: origin = aim point, y up, at real (unscaled) target size (zones, drawing)
 */
@Serializable
data class TargetDefinition(
    val schema: Int = 1,
    val id: String,
    val name: String,
    val description: String = "",
    val version: Int = 1,
    val sheet: SheetSpec,
    val aimPoint: Vec2,
    val registration: RegistrationKind,
    val markers: List<MarkerSpec> = emptyList(),
    val zones: List<Zone> = emptyList(),
    val scoring: ScoringRule,
    val drawing: List<DrawOp> = emptyList(),
    /** Bounding box of the artwork in real mm (width, height), centred on the aim point unless [artworkOffset] set. */
    val artworkSizeMm: Vec2,
    val artworkCenterMm: Vec2 = Vec2.ZERO,
    val nominalDistanceM: Double? = null,
    val defaultCaliberMm: Double = 9.0,
    /** Start of the 100 mm scale check bar in sheet mm (T8); null = none. */
    val scaleBarStartMm: Vec2? = null,
) {
    /** Registration points in sheet mm, order TL, TR, BR, BL. */
    fun registrationPointsSheet(): List<Vec2> = when (registration) {
        RegistrationKind.MARKERS -> markers.sortedBy { it.arucoId }.map { it.centerMm }
        RegistrationKind.SHEET_CORNERS, RegistrationKind.DOTS -> listOf(
            Vec2(0.0, 0.0), Vec2(sheet.widthMm, 0.0), Vec2(sheet.widthMm, sheet.heightMm), Vec2(0.0, sheet.heightMm),
        )
    }

    /** Largest print scale at which the artwork fits inside the printable area between the registration points. */
    fun maxPrintScale(): Double {
        val margin = if (registration == RegistrationKind.MARKERS) 22.0 else 5.0
        val availW = sheet.widthMm - 2 * margin
        val availH = sheet.heightMm - 2 * margin - (if (scaleBarStartMm != null) 12.0 else 0.0)
        return minOf(1.0, availW / artworkSizeMm.x, availH / artworkSizeMm.y)
    }
}

@Serializable
sealed interface Zone {
    val id: String
    val label: String

    @Serializable @SerialName("circle")
    data class Circle(override val id: String, override val label: String, val center: Vec2, val radiusMm: Double) : Zone

    @Serializable @SerialName("polygon")
    data class Polygon(override val id: String, override val label: String, val points: List<Vec2>) : Zone
}

@Serializable
data class ZoneValue(val major: Double, val minor: Double)

enum class PowerFactor { MAJOR, MINOR }

@Serializable
sealed interface ScoringRule {
    /** Concentric rings around the aim point; radii are outer radii, best ring first. */
    @Serializable @SerialName("rings")
    data class Rings(val ringOuterRadiiMm: List<Double>, val values: List<Int>, val innerTenRadiusMm: Double? = null) : ScoringRule

    /** Zone scoring (IPSC/IDPA/custom). [order] lists zone ids best first. */
    @Serializable @SerialName("zones")
    data class Zones(val zoneValues: Map<String, ZoneValue>, val order: List<String>) : ScoringRule

    @Serializable @SerialName("group")
    data object GroupOnly : ScoringRule
}

/** Vector drawing primitive in real mm (y up, origin aim). Colors are ARGB. */
@Serializable
sealed interface DrawOp {
    @Serializable @SerialName("circle")
    data class Circle(val center: Vec2, val radiusMm: Double, val fill: Long? = null, val stroke: Long? = null, val strokeMm: Double = 0.3) : DrawOp

    @Serializable @SerialName("polygon")
    data class Polygon(val points: List<Vec2>, val fill: Long? = null, val stroke: Long? = null, val strokeMm: Double = 0.3) : DrawOp

    @Serializable @SerialName("line")
    data class Line(val a: Vec2, val b: Vec2, val stroke: Long, val strokeMm: Double = 0.3) : DrawOp

    @Serializable @SerialName("text")
    data class Text(val at: Vec2, val text: String, val sizeMm: Double, val color: Long) : DrawOp
}

data class ShotScore(
    val points: Double,
    val label: String,
    val zoneId: String?,
    val isMiss: Boolean,
    val isInnerTen: Boolean = false,
)

/**
 * Relation between the printed sheet and the real target (T5, T8).
 * Printer scaling ("fit to page") scales markers and artwork together, so the homography from nominal
 * marker positions cancels it: scoring never needs [scaleCorrection]. Physical sizes and angles do.
 */
class TargetPlacement(val target: TargetDefinition, val printScale: Double, val scaleCorrection: Double = 1.0) {
    init {
        require(printScale > 0 && scaleCorrection > 0)
    }

    fun sheetToReal(sheetMm: Vec2): Vec2 =
        Vec2((sheetMm.x - target.aimPoint.x) / printScale, (target.aimPoint.y - sheetMm.y) / printScale)

    fun realToSheet(realMm: Vec2): Vec2 =
        Vec2(target.aimPoint.x + realMm.x * printScale, target.aimPoint.y - realMm.y * printScale)

    /** Size on the paper, as printed. */
    fun physicalMm(realMm: Double): Double = realMm * printScale * scaleCorrection

    /** Angle the real-target length subtends from the shooter's actual distance. */
    fun angleRad(realMm: Double, actualDistanceM: Double): Double = AngleMath.mmToRad(physicalMm(realMm), actualDistanceM)

    fun simulatedDistanceM(actualDistanceM: Double): Double = actualDistanceM / printScale

    /** Real-target mm value as it would be at the simulated distance (same angle). */
    fun simulatedMm(realMm: Double): Double = realMm * scaleCorrection
}
