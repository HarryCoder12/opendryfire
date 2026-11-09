// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.drill

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class Discipline { FREE, PRECISION, PRACTICAL, FUNDAMENTALS }
enum class DrillScoring { NONE, POINTS, HIT_FACTOR, GROUP }
enum class EarlyShotPolicy { FLAG, RESTART_STRING }

@Serializable
sealed interface StartSignal {
    /** The string starts when the user presses start; no beep. */
    @Serializable @SerialName("manual") data object Manual : StartSignal
    @Serializable @SerialName("random") data class RandomBeep(val minMs: Long, val maxMs: Long) : StartSignal
    @Serializable @SerialName("fixed") data class FixedBeep(val delayMs: Long) : StartSignal
}

@Serializable
data class StringSpec(
    /** null = open (any number of shots). */
    val shots: Int?,
    val start: StartSignal,
    val parTimesMs: List<Long> = emptyList(),
    val timeLimitMs: Long? = null,
    /** End the string this long after the last shot; null = only by count, limit or user. */
    val endAfterIdleMs: Long? = 3000,
)

@Serializable
data class PassCriteria(val minPoints: Double? = null, val maxTimeMs: Long? = null, val minHits: Int? = null)

@Serializable
data class DrillDefinition(
    val schema: Int = 1,
    val id: String,
    val name: String,
    val description: String,
    val discipline: Discipline,
    /** Allowed targets; empty = any. */
    val targetIds: List<String> = emptyList(),
    val strings: List<StringSpec>,
    val repeat: Int = 1,
    val scoring: DrillScoring,
    val earlyShotPolicy: EarlyShotPolicy = EarlyShotPolicy.FLAG,
    val pass: PassCriteria? = null,
) {
    val totalStrings: Int get() = strings.size * repeat
    fun spec(index: Int): StringSpec = strings[index % strings.size]
    val isFreePractice: Boolean get() = id == BuiltInDrills.FREE_PRACTICE_ID
}

enum class BeepKind { START, PAR, END }
enum class Phrase { MAKE_READY, STANDBY, FALSE_START, STOP, DRILL_COMPLETE }
enum class UserCommand { START_NEXT, STOP, REDO }
enum class PauseReason { USER, INTERRUPTED, TARGET_MOVED, THERMAL }
enum class ShotFlag { EARLY, EXTRA, AFTER_MOVEMENT, SUSPECT_LIGHT, LOW_CONFIDENCE, OUTSIDE_TARGET, MANUAL, EDITED, INTERRUPTED }

data class DrillShot(val shotId: Long, val tNs: Long, val points: Double, val isMiss: Boolean)

data class StringResult(
    val stringIndex: Int,
    val startNs: Long?,
    val firstShotNs: Long?,
    val splitsNs: List<Long>,
    val totalNs: Long?,
    val shots: List<DrillShot>,
    val points: Double,
    val hits: Int,
    val misses: Int,
    val early: Int,
    val hitFactor: Double?,
    val parMet: Boolean?,
    val passed: Boolean?,
    val interrupted: Boolean = false,
)

sealed interface DrillState {
    data object Idle : DrillState
    data class MakeReady(val stringIndex: Int, val untilNs: Long) : DrillState
    data class Standby(
        val stringIndex: Int,
        val beepAtNs: Long,
        val beepRequested: Boolean = false,
        val early: Int = 0,
        val pending: List<DrillShot> = emptyList(),
    ) : DrillState
    data class Running(
        val stringIndex: Int,
        val startNs: Long,
        val shots: List<DrillShot> = emptyList(),
        val early: Int = 0,
        val parsPlayed: Int = 0,
        val manualStart: Boolean = false,
    ) : DrillState
    data class StringDone(val result: StringResult, val nextIndex: Int?, val autoNextAtNs: Long?) : DrillState
    data class Finished(val results: List<StringResult>, val autoRestartAtNs: Long?) : DrillState
    data class Paused(val reason: PauseReason, val resumeIndex: Int?) : DrillState
}

sealed interface DrillEvent {
    data class Tick(val nowNs: Long) : DrillEvent
    data class BeepPlayed(val kind: BeepKind, val actualNs: Long) : DrillEvent
    data class Shot(val shot: DrillShot) : DrillEvent
    data class Command(val cmd: UserCommand, val nowNs: Long) : DrillEvent
    data class Pause(val reason: PauseReason) : DrillEvent
    data class Resume(val nowNs: Long) : DrillEvent
}

sealed interface DrillEffect {
    data class PlayBeep(val kind: BeepKind) : DrillEffect
    data class Speak(val phrase: Phrase) : DrillEffect
    data class ScheduleTick(val atNs: Long) : DrillEffect
    data class FlagShot(val shotId: Long, val flag: ShotFlag) : DrillEffect
    data class StringStarted(val stringIndex: Int, val startNs: Long) : DrillEffect
    data class StringFinished(val result: StringResult) : DrillEffect
    data class DrillFinished(val results: List<StringResult>) : DrillEffect
}
