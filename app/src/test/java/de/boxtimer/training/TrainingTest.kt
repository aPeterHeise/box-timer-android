package de.boxtimer.training

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class TrainingTest {
    @Test fun standardTrainingHasExactlyFiveRestsAndOneFinalBell() {
        val plan = Planner.make(Profile(), Random(121))
        assertEquals(1_050_000L, plan.length)
        assertEquals(6, plan.phases.count { it.phase.type == PhaseType.WORK })
        assertEquals(5, plan.phases.count { it.phase.type == PhaseType.REST })
        val engine = SessionEngine(Profile(), plan, 1)
        engine.start(100)
        val emitted = mutableListOf<Signal>()
        while (true) {
            val next = engine.nextDeadline() ?: break
            engine.advance(next)?.let { event ->
                emitted += event.upcoming.event.signal
                engine.acknowledge(event, next)
            }
        }
        assertEquals(Status.COMPLETED, engine.status)
        assertEquals(6, emitted.count { it == Signal.START })
        assertEquals(5, emitted.count { it == Signal.END })
        assertEquals(1, emitted.count { it == Signal.FINISH })
        assertEquals(720_000L, engine.result(1_050_100L).workMs)
    }

    @Test fun overridesZeroRestAndOptionalFinalRestComposeWithoutDuplicateBells() {
        val profile = Profile(count = 2, prep = 0, finalRest = 10,
            overrides = mapOf(0 to RoundSettings(work = 30, rest = 0)))
        val plan = Planner.make(profile)
        assertEquals(listOf(PhaseType.WORK, PhaseType.WORK, PhaseType.REST), plan.phases.map { it.phase.type })
        assertEquals(Signal.EXCHANGE, plan.phases[1].events.first().signal)
        assertEquals(160_000L, plan.length)
        assertEquals(1, plan.phases.last().events.size)
        assertEquals(Signal.FINISH, plan.finish.signal)
    }

    @Test fun firstAndFurtherGapsStayDeterministicAndReserveWarning() {
        val round = RoundSettings(work = 80, random = false, fixedInterval = 10, first = Interval(19, 19),
            warning = 31, quiet = 10, cues = listOf(Cue("A"), Cue("B", "cue_double", 350)))
        val p = Profile(defaults = round, count = 1, prep = 0)
        val events = Planner.make(p, Random(4)).phases.first().events
        val cues = events.filter { it.signal == Signal.REACTION }
        assertEquals(listOf(19000L, 29000L, 39000L, 59000L, 69000L), cues.map { it.at })
        assertTrue(cues.zipWithNext().all { (a, b) -> a.cue != b.cue })
        assertTrue(cues.all { it.at + it.length <= 70_000 })
    }

    @Test fun detectingAnUnreachableCueAccountsForCadenceAndWarning() {
        val r = RoundSettings(work = 25, random = false, fixedInterval = 15, warning = 10, quiet = 0)
        val p = Profile(defaults = r, count = 1, prep = 0)
        assertFalse(Planner.canFit(p, r))
        assertTrue(Planner.canFit(p, r.copy(warning = 0)))
    }

    @Test fun pauseImmediatelyBeforeCueDoesNotConsumeItAndResumeKeepsRemainingGap() {
        val round = RoundSettings(random = false, fixedInterval = 20)
        val p = Profile(defaults = round, prep = 0, count = 1, resumeCountdown = 3)
        val engine = SessionEngine(p, Planner.make(p), startedAt = 1)
        engine.start(100)
        engine.advance(100)
        val cueDeadline = engine.peek()!!.at
        engine.pause(cueDeadline - 50)
        assertNull(engine.advance(cueDeadline + 3000))
        assertTrue(engine.resume(30_000))
        val resumed = 33_150L
        val fired = mutableListOf<Fired>()
        while (true) {
            val deadline = engine.nextDeadline() ?: break
            if (deadline > resumed + 50) break
            engine.advance(deadline)?.let(fired::add)
        }
        assertEquals(listOf(resumed + 50), fired.filter { it.upcoming.event.signal == Signal.REACTION }.map { it.upcoming.at })
        assertEquals(Status.WORK, engine.status)
        assertEquals(20_000L, engine.result(resumed + 50).workMs)
    }

    @Test fun lateEventsAreDroppedAndLateRoundBoundaryInterrupts() {
        val p = Profile(prep = 0, count = 1, defaults = RoundSettings(random = false, fixedInterval = 25))
        val engine = SessionEngine(p, Planner.make(p), 1)
        engine.start(500)
        engine.advance(500)
        assertNull(engine.advance(26_001))
        assertEquals(Status.WORK, engine.status)
        assertNull(engine.advance(121_501))
        assertEquals(Status.INTERRUPTED, engine.status)
        assertEquals(Interruption.TIMING, engine.snapshot(121_501).reason)
        assertFalse(engine.resume(121_501))
        assertTrue(engine.restartRound(122_000))
    }

    @Test fun oneRoundStillEndsWithFinalBellAndNoExtraRest() {
        val p = Profile(count = 1, prep = 0, defaults = RoundSettings(reaction = false))
        val plan = Planner.make(p)
        assertEquals(1, plan.phases.size)
        assertEquals(Signal.FINISH, plan.finish.signal)
        assertFalse(plan.phases.any { it.events.any { event -> event.signal == Signal.REACTION } })
    }
}
