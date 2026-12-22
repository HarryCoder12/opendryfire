// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.drill

import io.github.opendryfire.core.target.InvalidFileException
import kotlinx.serialization.json.Json

/** MVP starter set (R5, IMPLEMENTATION_PLAN §9). */
object BuiltInDrills {
    const val FREE_PRACTICE_ID = "free-practice"
    const val DRAW_ID = "draw-first-shot"
    private val random2to4 = StartSignal.RandomBeep(2000, 4000)

    val freePractice = DrillDefinition(
        id = FREE_PRACTICE_ID, name = "Free practice", description = "Shoot at your own pace. Use \"New group\" to start a fresh group.",
        discipline = Discipline.FREE, strings = listOf(StringSpec(shots = null, start = StartSignal.Manual, endAfterIdleMs = null)),
        repeat = 1, scoring = DrillScoring.POINTS,
    )
    val timed5 = DrillDefinition(
        id = "timed-5", name = "Timed string · 5 shots", description = "Random start beep, 5 shots. Measures first shot and splits.",
        discipline = Discipline.FUNDAMENTALS, strings = listOf(StringSpec(5, random2to4)), repeat = 5, scoring = DrillScoring.POINTS,
    )
    val timed10 = DrillDefinition(
        id = "timed-10", name = "Timed string · 10 shots", description = "Random start beep, 10 shots.",
        discipline = Discipline.FUNDAMENTALS, strings = listOf(StringSpec(10, random2to4)), repeat = 3, scoring = DrillScoring.POINTS,
    )
    val par = DrillDefinition(
        id = "par-5s", name = "Par drill · 5 shots in 5 s", description = "Fire 5 shots before the par beep at 5 seconds.",
        discipline = Discipline.FUNDAMENTALS, strings = listOf(StringSpec(5, random2to4, parTimesMs = listOf(5000))), repeat = 5,
        scoring = DrillScoring.POINTS,
    )
    val bill = DrillDefinition(
        id = "bill-drill", name = "Bill drill", description = "6 shots on one target from the start beep. Scored by hit factor.",
        discipline = Discipline.PRACTICAL, targetIds = listOf("practical"), strings = listOf(StringSpec(6, random2to4)), repeat = 5,
        scoring = DrillScoring.HIT_FACTOR,
    )
    val draw = DrillDefinition(
        id = DRAW_ID, name = "Draw to first shot", description = "From the holster (or low ready), one shot after a random beep. Goal: under 2.0 s with a hit. 10 rounds; the next one starts by itself.",
        discipline = Discipline.PRACTICAL, strings = listOf(StringSpec(1, StartSignal.RandomBeep(2000, 5000), endAfterIdleMs = 500)), repeat = 10,
        scoring = DrillScoring.POINTS, pass = PassCriteria(maxTimeMs = 2000, minHits = 1),
    )
    val precision10 = DrillDefinition(
        id = "precision-10", name = "Precision · 10 shots", description = "10 slow, careful shots. No timer. Scored in rings.",
        discipline = Discipline.PRECISION, targetIds = listOf("issf-10m-air-pistol", "bullseye"),
        strings = listOf(StringSpec(10, StartSignal.Manual, endAfterIdleMs = null)), repeat = 1, scoring = DrillScoring.POINTS,
    )

    val all: List<DrillDefinition> = listOf(freePractice, precision10, timed5, timed10, par, draw, bill)
    fun byId(id: String): DrillDefinition? = all.firstOrNull { it.id == id }
}

object DrillJson {
    const val MAX_BYTES = 200_000
    private val json = Json { ignoreUnknownKeys = false; classDiscriminator = "type"; encodeDefaults = true; prettyPrint = true }

    fun encode(d: DrillDefinition): String = json.encodeToString(DrillDefinition.serializer(), d)

    fun decode(text: String): DrillDefinition {
        if (text.length > MAX_BYTES) throw InvalidFileException("File too large")
        val d = try { json.decodeFromString(DrillDefinition.serializer(), text) } catch (e: Exception) {
            throw InvalidFileException("Not a valid OpenDryFire drill: ${e.message?.take(120)}")
        }
        fun check(ok: Boolean, m: String) { if (!ok) throw InvalidFileException(m) }
        check(d.schema == 1, "Unsupported schema")
        check(d.id.length in 1..100 && d.id.all { it.isLetterOrDigit() || it in "-_." }, "Invalid id")
        check(d.name.length in 1..200 && d.description.length <= 2000, "Invalid name")
        check(d.strings.size in 1..50 && d.repeat in 1..100, "Invalid strings")
        d.strings.forEach { s ->
            check(s.shots == null || s.shots in 1..100, "Invalid shot count")
            check(s.parTimesMs.size <= 10 && s.parTimesMs.all { it in 1..600_000 }, "Invalid par")
            check(s.timeLimitMs == null || s.timeLimitMs in 1..3_600_000, "Invalid limit")
            val st = s.start
            if (st is StartSignal.RandomBeep) check(st.minMs in 0..60_000 && st.maxMs in st.minMs..60_000, "Invalid delay")
            if (st is StartSignal.FixedBeep) check(st.delayMs in 0..60_000, "Invalid delay")
        }
        return d
    }
}
