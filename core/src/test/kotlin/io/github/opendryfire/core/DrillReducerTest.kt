// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.core

import io.github.opendryfire.core.common.SeededRandom
import io.github.opendryfire.core.drill.BeepKind
import io.github.opendryfire.core.drill.BuiltInDrills
import io.github.opendryfire.core.drill.DrillEffect
import io.github.opendryfire.core.drill.DrillEvent
import io.github.opendryfire.core.drill.DrillJson
import io.github.opendryfire.core.drill.DrillReducer
import io.github.opendryfire.core.drill.DrillShot
import io.github.opendryfire.core.drill.DrillState
import io.github.opendryfire.core.drill.EarlyShotPolicy
import io.github.opendryfire.core.drill.PauseReason
import io.github.opendryfire.core.drill.ShotFlag
import io.github.opendryfire.core.drill.UserCommand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DrillReducerTest {
    private val ms = 1_000_000L

    private class Harness(val r: DrillReducer) {
        var state: DrillState = DrillState.Idle
        val effects = ArrayList<DrillEffect>()
        fun send(e: DrillEvent) { val (s, fx) = r.reduce(state, e); state = s; effects += fx }
    }

    private fun toRunning(h: Harness, beepActualMs: Long): Long {
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 0))
        assertIs<DrillState.MakeReady>(h.state)
        h.send(DrillEvent.Tick(1500 * ms))
        val standby = assertIs<DrillState.Standby>(h.state)
        h.send(DrillEvent.Tick(standby.beepAtNs))
        assertTrue(h.effects.any { it is DrillEffect.PlayBeep && it.kind == BeepKind.START })
        h.send(DrillEvent.BeepPlayed(BeepKind.START, beepActualMs * ms))
        assertIs<DrillState.Running>(h.state)
        return beepActualMs * ms
    }

    @Test fun billDrillSplitsAndHitFactor() {
        val h = Harness(DrillReducer(BuiltInDrills.bill, SeededRandom(1)))
        val start = toRunning(h, 5000)
        val times = listOf(1600L, 1850, 2100, 2350, 2600, 2850)
        times.forEachIndexed { i, t -> h.send(DrillEvent.Shot(DrillShot(i.toLong(), start + t * ms, 5.0, false))) }
        val done = assertIs<DrillState.StringDone>(h.state)
        val r = done.result
        assertEquals(1600 * ms, r.firstShotNs)
        assertEquals(List(5) { 250 * ms }, r.splitsNs)
        assertEquals(30.0, r.points)
        assertEquals(30.0 / 2.85, r.hitFactor!!, 1e-9)
        assertEquals(1, done.nextIndex)
    }

    @Test fun shotBeforeBeepIsEarly() {
        val h = Harness(DrillReducer(BuiltInDrills.timed5, SeededRandom(1)))
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 0))
        h.send(DrillEvent.Tick(1500 * ms))
        h.send(DrillEvent.Shot(DrillShot(7, 1600 * ms, 10.0, false)))
        assertTrue(h.effects.contains(DrillEffect.FlagShot(7, ShotFlag.EARLY)))
        assertEquals(1, assertIs<DrillState.Standby>(h.state).early)
    }

    @Test fun shotBetweenBeepRequestAndOutputIsEarly() {
        val h = Harness(DrillReducer(BuiltInDrills.timed5, SeededRandom(1)))
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 0))
        h.send(DrillEvent.Tick(1500 * ms))
        val sb = h.state as DrillState.Standby
        h.send(DrillEvent.Tick(sb.beepAtNs))
        h.send(DrillEvent.Shot(DrillShot(1, sb.beepAtNs + 10 * ms, 10.0, false)))
        h.send(DrillEvent.BeepPlayed(BeepKind.START, sb.beepAtNs + 40 * ms))
        assertTrue(h.effects.contains(DrillEffect.FlagShot(1, ShotFlag.EARLY)))
        assertEquals(0, assertIs<DrillState.Running>(h.state).shots.size)
    }

    @Test fun restartPolicyRestartsString() {
        val h = Harness(DrillReducer(BuiltInDrills.timed5.copy(earlyShotPolicy = EarlyShotPolicy.RESTART_STRING), SeededRandom(1)))
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 0))
        h.send(DrillEvent.Tick(1500 * ms))
        h.send(DrillEvent.Shot(DrillShot(1, 1600 * ms, 10.0, false)))
        assertIs<DrillState.MakeReady>(h.state)
    }

    @Test fun fewerShotsEndByIdleWithMisses() {
        val h = Harness(DrillReducer(BuiltInDrills.bill, SeededRandom(1)))
        val start = toRunning(h, 5000)
        repeat(5) { h.send(DrillEvent.Shot(DrillShot(it.toLong(), start + (1000 + it * 300L) * ms, 5.0, false))) }
        h.send(DrillEvent.Tick(start + (2200 + 3000) * ms))
        val r = assertIs<DrillState.StringDone>(h.state).result
        assertEquals(1, r.misses)
    }

    @Test fun settleTimeWaitsForHeldShots() {
        // D18b: shots arrive up to 0.8 s late (held until the trigger click is heard). The idle end must wait, a
        // late shot that happened before it counts, one that happened after it is EXTRA.
        val h = Harness(DrillReducer(BuiltInDrills.bill, SeededRandom(1), settleMs = 800))
        val start = toRunning(h, 5000)
        repeat(4) { h.send(DrillEvent.Shot(DrillShot(it.toLong(), start + (1000 + it * 300L) * ms, 5.0, false))) }
        val idleEnd = start + (1900 + 3000) * ms
        h.send(DrillEvent.Tick(idleEnd))
        assertIs<DrillState.Running>(h.state)                                       // settling
        h.send(DrillEvent.Shot(DrillShot(4, idleEnd - 100 * ms, 5.0, false)))      // happened in time, arrived late
        val newEnd = idleEnd - 100 * ms + 3000 * ms
        h.send(DrillEvent.Shot(DrillShot(9, newEnd + 50 * ms, 5.0, false)))         // after the (new) idle end
        assertTrue(h.effects.contains(DrillEffect.FlagShot(9, ShotFlag.EXTRA)))
        h.send(DrillEvent.Tick(newEnd + 700 * ms))
        assertIs<DrillState.Running>(h.state)
        h.send(DrillEvent.Tick(newEnd + 800 * ms))
        val r = assertIs<DrillState.StringDone>(h.state).result
        assertEquals(5, r.shots.size); assertEquals(1, r.misses)
    }

    @Test fun extraShotsAfterStringAreFlagged() {
        val h = Harness(DrillReducer(BuiltInDrills.bill, SeededRandom(1)))
        val start = toRunning(h, 5000)
        repeat(7) { h.send(DrillEvent.Shot(DrillShot(it.toLong(), start + (1000 + it * 300L) * ms, 5.0, false))) }
        assertTrue(h.effects.contains(DrillEffect.FlagShot(6, ShotFlag.EXTRA)))
    }

    @Test fun autoRepeatStartsNextString() {
        val h = Harness(DrillReducer(BuiltInDrills.bill, SeededRandom(1), autoRepeatDelayMs = 5000))
        val start = toRunning(h, 5000)
        repeat(6) { h.send(DrillEvent.Shot(DrillShot(it.toLong(), start + (1000 + it * 300L) * ms, 5.0, false))) }
        val done = assertIs<DrillState.StringDone>(h.state)
        h.send(DrillEvent.Tick(done.autoNextAtNs!!))
        assertEquals(1, assertIs<DrillState.MakeReady>(h.state).stringIndex)
    }

    @Test fun freePracticeManualStartAndNewGroup() {
        val h = Harness(DrillReducer(BuiltInDrills.freePractice, SeededRandom(1)))
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 0))
        assertIs<DrillState.Running>(h.state)
        repeat(3) { h.send(DrillEvent.Shot(DrillShot(it.toLong(), (1000 + it * 4000L) * ms, 9.0, false))) }
        h.send(DrillEvent.Tick(60_000 * ms))
        assertIs<DrillState.Running>(h.state) // never ends by itself
        h.send(DrillEvent.Command(UserCommand.STOP, 61_000 * ms))
        val done = assertIs<DrillState.StringDone>(h.state)
        assertEquals(27.0, done.result.points)
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 62_000 * ms))
        assertIs<DrillState.Running>(h.state)
    }

    @Test fun pauseInterruptsAndResumes() {
        val h = Harness(DrillReducer(BuiltInDrills.bill, SeededRandom(1)))
        val start = toRunning(h, 5000)
        h.send(DrillEvent.Shot(DrillShot(1, start + 1000 * ms, 5.0, false)))
        h.send(DrillEvent.Pause(PauseReason.INTERRUPTED))
        assertTrue(h.effects.any { it is DrillEffect.StringFinished && it.result.interrupted })
        h.send(DrillEvent.Resume(20_000 * ms))
        assertEquals(0, assertIs<DrillState.MakeReady>(h.state).stringIndex)
    }

    @Test fun parBeepPlays() {
        val h = Harness(DrillReducer(BuiltInDrills.par, SeededRandom(1)))
        val start = toRunning(h, 5000)
        h.send(DrillEvent.Tick(start + 5000 * ms))
        assertTrue(h.effects.any { it is DrillEffect.PlayBeep && it.kind == BeepKind.PAR })
    }

    @Test fun drillJsonRoundTrip() {
        BuiltInDrills.all.forEach { assertEquals(it, DrillJson.decode(DrillJson.encode(it))) }
    }

    /** The app's timer fired a fraction of a millisecond early: the drill ignored it and never beeped. */
    @Test fun earlyTicksDoNotLoseTheBeep() {
        val h = Harness(DrillReducer(BuiltInDrills.timed5, SeededRandom(1)))
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 0))
        var fed = 0
        while (h.effects.none { it is DrillEffect.PlayBeep }) {
            val at = (h.effects.last { it is DrillEffect.ScheduleTick } as DrillEffect.ScheduleTick).atNs
            val before = h.effects.count { it is DrillEffect.ScheduleTick }
            h.send(DrillEvent.Tick(at - 400_000))
            assertEquals(before + 1, h.effects.count { it is DrillEffect.ScheduleTick }, "an early tick must be scheduled again")
            h.send(DrillEvent.Tick(at))
            assertTrue(++fed < 5)
        }
    }

    @Test fun startWorksAfterAPause() {
        val h = Harness(DrillReducer(BuiltInDrills.timed5, SeededRandom(1)))
        h.send(DrillEvent.Pause(PauseReason.INTERRUPTED)) // before the first string
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 0))
        assertEquals(0, assertIs<DrillState.MakeReady>(h.state).stringIndex)
        h.send(DrillEvent.Pause(PauseReason.TARGET_MOVED))
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 5_000 * ms))
        assertEquals(0, assertIs<DrillState.MakeReady>(h.state).stringIndex)
    }

    @Test fun drawDrillRunsItsRoundsByItselfAndStopCancels() {
        val h = Harness(DrillReducer(BuiltInDrills.draw, SeededRandom(1), autoRepeatDelayMs = 5000, autoRestart = false))
        h.send(DrillEvent.Command(UserCommand.START_NEXT, 0))
        var now = 0L
        repeat(10) { round ->
            h.send(DrillEvent.Tick(assertIs<DrillState.MakeReady>(h.state).untilNs))
            val beep = assertIs<DrillState.Standby>(h.state).beepAtNs
            h.send(DrillEvent.Tick(beep)); h.send(DrillEvent.BeepPlayed(BeepKind.START, beep))
            now = beep + 1500 * ms
            h.send(DrillEvent.Shot(DrillShot(round.toLong(), now, 5.0, false)))
            if (round < 9) {
                val done = assertIs<DrillState.StringDone>(h.state)
                assertEquals(now + 5000 * ms, done.autoNextAtNs)
                h.send(DrillEvent.Tick(done.autoNextAtNs!!))
                assertEquals(round + 1, assertIs<DrillState.MakeReady>(h.state).stringIndex)
            }
        }
        assertEquals(null, assertIs<DrillState.Finished>(h.state).autoRestartAtNs)

        val h2 = Harness(DrillReducer(BuiltInDrills.draw, SeededRandom(1), autoRepeatDelayMs = 5000))
        val start = toRunning(h2, 9000)
        h2.send(DrillEvent.Shot(DrillShot(1, start + 1000 * ms, 5.0, false)))
        h2.send(DrillEvent.Command(UserCommand.STOP, start + 2000 * ms))
        h2.send(DrillEvent.Tick(start + 6000 * ms))
        assertIs<DrillState.StringDone>(h2.state)
    }
}
