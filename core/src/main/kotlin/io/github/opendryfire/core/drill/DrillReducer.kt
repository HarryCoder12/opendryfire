// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core.drill

import io.github.opendryfire.core.common.RandomSource

/**
 * Pure drill state machine (IMPLEMENTATION_PLAN §9). All time values are ns on one clock.
 * The caller executes the effects (beeps, speech, tick scheduling, persistence).
 *
 * [settleMs]: shots may arrive this long after they happened (D18b holds each shot until its trigger click is
 * heard). A string then closes on a time limit or idle end only this much later, so a late shot that happened
 * before the deadline still counts; one that happened after it is EXTRA. Par beeps are never delayed.
 */
class DrillReducer(
    val drill: DrillDefinition,
    private val random: RandomSource,
    private val autoRepeatDelayMs: Long? = null,
    private val makeReadyMs: Long = 1500,
    private val firstShotTimeoutMs: Long = 10_000,
    private val settleMs: Long = 0,
    /** With auto-repeat: also start the whole drill again after its last string. */
    private val autoRestart: Boolean = true,
) {
    private val ms = 1_000_000L
    private val settleNs get() = settleMs * ms
    private val results = ArrayList<StringResult>()

    fun reduce(state: DrillState, event: DrillEvent): Pair<DrillState, List<DrillEffect>> {
        val fx = ArrayList<DrillEffect>()
        val next = when (event) {
            is DrillEvent.Command -> onCommand(state, event, fx)
            is DrillEvent.Tick -> onTick(state, event.nowNs, fx)
            is DrillEvent.BeepPlayed -> onBeep(state, event, fx)
            is DrillEvent.Shot -> onShot(state, event.shot, fx)
            is DrillEvent.Pause -> onPause(state, event.reason, fx)
            is DrillEvent.Resume -> when (state) {
                is DrillState.Paused -> if (state.resumeIndex != null) beginString(state.resumeIndex, event.nowNs, fx) else DrillState.Idle
                else -> state
            }
        }
        return next to fx
    }

    private fun beginString(index: Int, now: Long, fx: MutableList<DrillEffect>): DrillState {
        val spec = drill.spec(index)
        return if (spec.start is StartSignal.Manual) {
            fx += DrillEffect.StringStarted(index, now)
            scheduleRunningTicks(spec, now, now, fx)
            DrillState.Running(index, now, manualStart = true)
        } else {
            fx += DrillEffect.Speak(Phrase.MAKE_READY)
            val until = now + makeReadyMs * ms
            fx += DrillEffect.ScheduleTick(until)
            DrillState.MakeReady(index, until)
        }
    }

    private fun onCommand(state: DrillState, e: DrillEvent.Command, fx: MutableList<DrillEffect>): DrillState = when (e.cmd) {
        UserCommand.START_NEXT -> when (state) {
            DrillState.Idle -> { results.clear(); beginString(0, e.nowNs, fx) }
            is DrillState.StringDone -> if (state.nextIndex != null) beginString(state.nextIndex, e.nowNs, fx) else state
            is DrillState.Finished -> { results.clear(); beginString(0, e.nowNs, fx) }
            is DrillState.Running -> finishString(state, e.nowNs, fx) // big button: stop
            // After an interruption (app left, camera lost, target moved) Start goes on with the string that was cut off.
            is DrillState.Paused -> { if (state.resumeIndex == null) results.clear(); beginString(state.resumeIndex ?: 0, e.nowNs, fx) }
            else -> state
        }
        UserCommand.STOP -> when (state) {
            is DrillState.Running -> finishString(state, e.nowNs, fx)
            is DrillState.MakeReady, is DrillState.Standby -> { fx += DrillEffect.Speak(Phrase.STOP); DrillState.Idle }
            is DrillState.StringDone -> DrillState.StringDone(state.result, state.nextIndex, null)
            is DrillState.Finished -> DrillState.Finished(state.results, null)
            else -> state
        }
        UserCommand.REDO -> when (state) {
            is DrillState.StringDone -> {
                if (results.isNotEmpty()) results.removeAt(results.lastIndex)
                beginString(state.result.stringIndex, e.nowNs, fx)
            }
            is DrillState.Finished -> {
                val last = state.results.lastOrNull()
                if (last == null) state else { if (results.isNotEmpty()) results.removeAt(results.lastIndex); beginString(last.stringIndex, e.nowNs, fx) }
            }
            is DrillState.Running -> beginString(state.stringIndex, e.nowNs, fx)
            else -> state
        }
    }

    private fun onTick(state: DrillState, now: Long, fx: MutableList<DrillEffect>): DrillState = when (state) {
        is DrillState.MakeReady -> if (now >= state.untilNs) {
            val spec = drill.spec(state.stringIndex)
            val delayMs = when (val s = spec.start) {
                is StartSignal.RandomBeep -> random.nextLong(s.minMs, s.maxMs + 1)
                is StartSignal.FixedBeep -> s.delayMs
                StartSignal.Manual -> 0
            }
            fx += DrillEffect.Speak(Phrase.STANDBY)
            val at = now + delayMs * ms
            fx += DrillEffect.ScheduleTick(at)
            DrillState.Standby(state.stringIndex, at)
        } else { fx += DrillEffect.ScheduleTick(state.untilNs); state } // early tick: ask again, or the beep never comes
        is DrillState.Standby -> if (!state.beepRequested && now >= state.beepAtNs) {
            fx += DrillEffect.PlayBeep(BeepKind.START)
            state.copy(beepRequested = true)
        } else { if (!state.beepRequested) fx += DrillEffect.ScheduleTick(state.beepAtNs); state }
        is DrillState.Running -> onRunningTick(state, now, fx)
        is DrillState.StringDone -> if (state.autoNextAtNs != null && now >= state.autoNextAtNs && state.nextIndex != null)
            beginString(state.nextIndex, now, fx) else state
        is DrillState.Finished -> if (state.autoRestartAtNs != null && now >= state.autoRestartAtNs) {
            results.clear(); beginString(0, now, fx)
        } else state
        else -> state
    }

    private fun onRunningTick(state: DrillState.Running, now: Long, fx: MutableList<DrillEffect>): DrillState {
        val spec = drill.spec(state.stringIndex)
        var s = state
        while (s.parsPlayed < spec.parTimesMs.size && now >= s.startNs + spec.parTimesMs[s.parsPlayed] * ms) {
            fx += DrillEffect.PlayBeep(BeepKind.PAR)
            s = s.copy(parsPlayed = s.parsPlayed + 1)
        }
        if (spec.timeLimitMs != null && now >= s.startNs + spec.timeLimitMs * ms + settleNs) return finishString(s, now, fx)
        val idleEnd = idleDeadline(spec, s)
        if (idleEnd != null && now >= idleEnd + settleNs) return finishString(s, now, fx)
        return s
    }

    private fun idleDeadline(spec: StringSpec, s: DrillState.Running): Long? {
        val last = s.shots.lastOrNull()
        return when {
            last != null && spec.endAfterIdleMs != null -> last.tNs + spec.endAfterIdleMs * ms
            last == null && !s.manualStart -> s.startNs + maxOf(firstShotTimeoutMs, spec.endAfterIdleMs ?: 0) * ms
            else -> null
        }
    }

    private fun scheduleRunningTicks(spec: StringSpec, start: Long, now: Long, fx: MutableList<DrillEffect>) {
        spec.parTimesMs.forEach { fx += DrillEffect.ScheduleTick(start + it * ms) }
        spec.timeLimitMs?.let { fx += DrillEffect.ScheduleTick(start + it * ms + settleNs) }
        if (spec.start !is StartSignal.Manual) fx += DrillEffect.ScheduleTick(start + maxOf(firstShotTimeoutMs, spec.endAfterIdleMs ?: 0) * ms + settleNs)
        @Suppress("UNUSED_VARIABLE") val unused = now
    }

    private fun onBeep(state: DrillState, e: DrillEvent.BeepPlayed, fx: MutableList<DrillEffect>): DrillState {
        if (e.kind != BeepKind.START || state !is DrillState.Standby) return state
        val start = e.actualNs
        var early = state.early
        val shots = ArrayList<DrillShot>()
        for (p in state.pending) {
            if (p.tNs < start) { early++; fx += DrillEffect.FlagShot(p.shotId, ShotFlag.EARLY) } else shots += p
        }
        val spec = drill.spec(state.stringIndex)
        fx += DrillEffect.StringStarted(state.stringIndex, start)
        scheduleRunningTicks(spec, start, start, fx)
        var running: DrillState = DrillState.Running(state.stringIndex, start, early = early)
        for (s in shots) running = onShot(running, s, fx)
        return running
    }

    private fun onShot(state: DrillState, shot: DrillShot, fx: MutableList<DrillEffect>): DrillState = when (state) {
        is DrillState.MakeReady -> earlyShot(state.stringIndex, shot, fx) ?: state
        is DrillState.Standby -> if (state.beepRequested) state.copy(pending = state.pending + shot) else {
            earlyShot(state.stringIndex, shot, fx) ?: state.copy(early = state.early + 1)
        }
        is DrillState.Running -> {
            val spec = drill.spec(state.stringIndex)
            val idleEnd = idleDeadline(spec, state)
            if (shot.tNs < state.startNs && !state.manualStart) {
                fx += DrillEffect.FlagShot(shot.shotId, ShotFlag.EARLY)
                state.copy(early = state.early + 1)
            } else if ((spec.timeLimitMs != null && shot.tNs > state.startNs + spec.timeLimitMs * ms) || (idleEnd != null && shot.tNs > idleEnd)) {
                // Arrived late (settle time) but happened after the string had ended.
                fx += DrillEffect.FlagShot(shot.shotId, ShotFlag.EXTRA)
                state
            } else {
                val s = state.copy(shots = state.shots + shot)
                spec.endAfterIdleMs?.let { fx += DrillEffect.ScheduleTick(shot.tNs + it * ms + settleNs) }
                if (spec.shots != null && s.shots.size >= spec.shots) finishString(s, shot.tNs, fx) else s
            }
        }
        else -> { fx += DrillEffect.FlagShot(shot.shotId, ShotFlag.EXTRA); state }
    }

    /** Returns a new state if the drill restarts on a false start, otherwise flags and returns null. */
    private fun earlyShot(index: Int, shot: DrillShot, fx: MutableList<DrillEffect>): DrillState? {
        fx += DrillEffect.FlagShot(shot.shotId, ShotFlag.EARLY)
        return if (drill.earlyShotPolicy == EarlyShotPolicy.RESTART_STRING) {
            fx += DrillEffect.Speak(Phrase.FALSE_START)
            val until = shot.tNs + makeReadyMs * ms
            fx += DrillEffect.ScheduleTick(until)
            DrillState.MakeReady(index, until)
        } else null
    }

    private fun onPause(state: DrillState, reason: PauseReason, fx: MutableList<DrillEffect>): DrillState {
        val index = when (state) {
            is DrillState.MakeReady -> state.stringIndex
            is DrillState.Standby -> state.stringIndex
            is DrillState.Running -> {
                val r = computeResult(state, state.shots.lastOrNull()?.tNs ?: state.startNs).copy(interrupted = true)
                fx += DrillEffect.StringFinished(r)
                state.stringIndex
            }
            is DrillState.StringDone -> state.nextIndex
            is DrillState.Paused -> return state
            else -> null
        }
        return DrillState.Paused(reason, index)
    }

    private fun finishString(state: DrillState.Running, now: Long, fx: MutableList<DrillEffect>): DrillState {
        val r = computeResult(state, now)
        results += r
        fx += DrillEffect.StringFinished(r)
        val nextIndex = state.stringIndex + 1
        val auto = autoRepeatDelayMs?.let { now + it * ms }
        return if (nextIndex < drill.totalStrings) {
            auto?.let { fx += DrillEffect.ScheduleTick(it) }
            DrillState.StringDone(r, nextIndex, auto)
        } else {
            fx += DrillEffect.Speak(Phrase.DRILL_COMPLETE)
            fx += DrillEffect.DrillFinished(results.toList())
            val again = auto?.takeIf { autoRestart }
            again?.let { fx += DrillEffect.ScheduleTick(it) }
            if (drill.totalStrings == 1) DrillState.StringDone(r, 0, again) else DrillState.Finished(results.toList(), again)
        }
    }

    fun computeResult(state: DrillState.Running, now: Long): StringResult {
        val spec = drill.spec(state.stringIndex)
        val shots = state.shots
        val start = state.startNs
        val first = shots.firstOrNull()?.tNs?.minus(start)?.takeUnless { state.manualStart }
        val splits = shots.zipWithNext { a, b -> b.tNs - a.tNs }
        val total = shots.lastOrNull()?.tNs?.minus(start)?.takeUnless { state.manualStart }
        val points = shots.sumOf { it.points }
        val hits = shots.count { !it.isMiss }
        val missing = if (spec.shots != null) (spec.shots - shots.size).coerceAtLeast(0) else 0
        val misses = shots.count { it.isMiss } + missing
        val hf = if (drill.scoring == DrillScoring.HIT_FACTOR && total != null && total > 0) points / (total / 1e9) else null
        val parMet = spec.parTimesMs.lastOrNull()?.let { par -> total != null && missing == 0 && total <= par * ms }
        val passed = drill.pass?.let { p ->
            (p.minPoints == null || points >= p.minPoints) &&
                (p.maxTimeMs == null || (total != null && total <= p.maxTimeMs * ms)) &&
                (p.minHits == null || hits >= p.minHits)
        }
        @Suppress("UNUSED_VARIABLE") val n = now
        return StringResult(state.stringIndex, if (state.manualStart) null else start, first, splits, total, shots, points, hits, misses,
            state.early, hf, parMet, passed)
    }
}
