package de.boxtimer.training

import java.util.UUID
import kotlin.random.Random

enum class Interruption { AUDIO, ROUTE, TIMING, PROCESS }

data class SessionView(
    val status: Status = Status.IDLE,
    val profile: Profile? = null,
    val phase: Phase? = null,
    val deadline: Long = 0,
    val frozenRemaining: Long = 0,
    val plannedRemaining: Long = 0,
    val capturedAt: Long = 0,
    val cue: Cue? = null,
    val cueUntil: Long = 0,
    val reason: Interruption? = null,
    val summary: Result? = null,
    val mediaMuted: Boolean = false
) {
    val running get() = status in setOf(Status.PREPARING, Status.WORK, Status.REST, Status.RESUMING)
    val controllable get() = running || status == Status.LOADING || status == Status.PAUSED ||
        status == Status.INTERRUPTED && phase != null
    fun remaining(now: Long) = if (running) (deadline - now).coerceAtLeast(0) else frozenRemaining
    fun totalRemaining(now: Long) = (plannedRemaining - if (running) (now - capturedAt) else 0).coerceAtLeast(0)
}

data class Result(
    val id: String,
    val startedAt: Long,
    val profile: Profile,
    val status: Status,
    val completed: Set<Int>,
    val begun: Set<Int>,
    val skipped: Set<Int>,
    val workMs: Long,
    val elapsedMs: Long,
    val cues: Int,
    val round: Int
)

data class Upcoming(val event: TimedSignal, val at: Long, val groupEnd: Long)
data class Fired(val upcoming: Upcoming, val terminal: Boolean = false)

class SessionEngine(
    val profile: Profile,
    private val plan: Plan,
    private val startedAt: Long,
    private val random: Random = Random.Default
) {
    val id: String = UUID.randomUUID().toString()
    private val phases = plan.phases.toMutableList()
    private var phaseIndex = 0
    private var cursor = 0
    private var origin = 0L
    private var createdAt = 0L
    private var stoppedAt: Long? = null
    private var frozenOffset = 0L
    private var workAccrued = 0L
    private var completed = linkedSetOf<Int>()
    private var begun = linkedSetOf<Int>()
    private var skipped = linkedSetOf<Int>()
    private var cueCount = 0
    private var lastCue: Cue? = null
    private var cueUntil = 0L
    private var reason: Interruption? = null
    private var resumeEvents = emptyList<TimedSignal>()
    private var resumeOrigin = 0L
    private var resumeLength = 0L
    private var resumeCursor = 0
    private var resumeAsRestart = false
    var status = Status.LOADING
        private set
    private val current get() = phases[phaseIndex]
    private val inPhase get() = status in setOf(Status.PREPARING, Status.WORK, Status.REST)

    fun start(at: Long, startRound: Int = -1) {
        check(status == Status.LOADING)
        createdAt = at
        if (startRound >= 0) {
            phaseIndex = phases.indexOfFirst { it.phase.type == PhaseType.WORK && it.phase.round == startRound }
            skipped.addAll(0 until startRound)
        }
        enter(at)
    }

    private fun enter(at: Long) {
        origin = at
        cursor = 0
        lastCue = null
        reason = null
        status = when (current.phase.type) {
            PhaseType.PREPARING -> Status.PREPARING
            PhaseType.WORK -> Status.WORK
            PhaseType.REST -> Status.REST
        }
        if (status == Status.WORK) begun += current.phase.round
    }

    fun peek(): Upcoming? {
        if (status == Status.RESUMING) return inGroup(resumeEvents, resumeCursor, resumeOrigin)
        if (!inPhase) return null
        inGroup(current.events, cursor, origin)?.let { return it }
        val boundary = origin + current.phase.length
        if (phaseIndex == phases.lastIndex) return Upcoming(plan.finish, boundary, boundary + plan.finish.length)
        val next = phases[phaseIndex + 1].events
        return if (next.firstOrNull()?.at == 0L) inGroup(next, 0, boundary) else null
    }

    private fun inGroup(events: List<TimedSignal>, index: Int, base: Long): Upcoming? {
        val event = events.getOrNull(index) ?: return null
        var last = index
        while (last + 1 < events.size && events[last + 1].group == event.group) last++
        val tail = events[last]
        return Upcoming(event, base + event.at, base + tail.at + tail.length)
    }

    fun nextDeadline(): Long? = when {
        status == Status.RESUMING -> minOf(resumeOrigin + resumeLength, peek()?.at ?: Long.MAX_VALUE)
        inPhase -> minOf(origin + current.phase.length, peek()?.at ?: Long.MAX_VALUE)
        else -> null
    }

    fun advance(now: Long): Fired? {
        if (status == Status.RESUMING) {
            if (now >= resumeOrigin + resumeLength) {
                val target = resumeOrigin + resumeLength
                if (now - target > SECOND) {
                    pause(now, Interruption.TIMING)
                    return null
                }
                if (resumeAsRestart) {
                    enter(target)
                } else {
                    origin = target - frozenOffset
                    status = Status.valueOf(current.phase.type.name)
                }
            } else {
                val next = peek()?.takeIf { now >= it.at } ?: return null
                resumeCursor++
                return if (now - next.at <= 500) Fired(next) else null
            }
        }
        if (!inPhase) return null
        val boundary = origin + current.phase.length
        if (now >= boundary) {
            if (now - boundary > SECOND) {
                pause(boundary, Interruption.TIMING)
                return null
            }
            chargeWork(boundary)
            if (current.phase.type == PhaseType.WORK) completed += current.phase.round
            if (phaseIndex == phases.lastIndex) {
                status = Status.COMPLETED
                stoppedAt = now
                lastCue = null
                return Fired(Upcoming(plan.finish, boundary, boundary + plan.finish.length), terminal = true)
            }
            phaseIndex++
            enter(boundary)
        }
        val next = inGroup(current.events, cursor, origin)?.takeIf { now >= it.at } ?: return null
        cursor++
        if (next.event.signal in setOf(Signal.REACTION, Signal.TICK, Signal.WARNING) && now - next.at > 500) return null
        return Fired(next)
    }

    fun acknowledge(fired: Fired, now: Long) {
        val cue = fired.upcoming.event.cue ?: return
        cueCount++
        lastCue = cue
        cueUntil = now + maxOf(1250, cue.lengthMs)
    }

    private fun chargeWork(now: Long) {
        if (status == Status.WORK) workAccrued += (now - origin).coerceIn(frozenOffset, current.phase.length) - frozenOffset
        frozenOffset = 0
    }

    fun pause(now: Long, why: Interruption? = null) {
        if (!inPhase && status != Status.RESUMING) return
        if (inPhase) {
            val offset = (now - origin).coerceIn(0L, current.phase.length)
            if (status == Status.WORK) workAccrued += (offset - frozenOffset).coerceAtLeast(0)
            frozenOffset = offset
        }
        lastCue = null
        status = if (why == null) Status.PAUSED else Status.INTERRUPTED
        reason = why
    }

    fun resume(now: Long): Boolean {
        if (status !in setOf(Status.PAUSED, Status.INTERRUPTED)) return false
        if (reason == Interruption.TIMING && frozenOffset == current.phase.length) return false
        beginResume(now, restart = false)
        return true
    }

    fun restartRound(now: Long): Boolean {
        if (status !in setOf(Status.PAUSED, Status.INTERRUPTED) || current.phase.type != PhaseType.WORK) return false
        val round = profile.round(current.phase.round)
        val signal = if (current.phase.round > 0 && profile.round(current.phase.round - 1).rest == 0) {
            Signal.EXCHANGE
        } else Signal.START
        phases[phaseIndex] = current.copy(events = Planner.group(Planner.work(profile, round, signal, random)))
        frozenOffset = 0
        cursor = 0
        beginResume(now, restart = true)
        return true
    }

    private fun beginResume(now: Long, restart: Boolean) {
        reason = null
        resumeOrigin = now + 150
        resumeLength = profile.resumeCountdown * SECOND
        resumeCursor = 0
        val ticks = Planner.ticks(profile, profile.resumeCountdown, profile.resumeCountdown)
        val resume = Planner.event(profile, Signal.RESUME, 0)
        val resumeTone = if (!restart && resumeLength > 0 && resume.clip != null) {
            listOf(resume.copy(at = (resumeLength - resume.length - 90).coerceAtLeast(0)))
        } else emptyList()
        resumeEvents = Planner.group(ticks + resumeTone)
        resumeAsRestart = restart
        status = Status.RESUMING
    }

    fun skip(now: Long): Boolean {
        if (status !in setOf(Status.PAUSED, Status.INTERRUPTED)) return false
        if (current.phase.type == PhaseType.WORK) skipped += current.phase.round
        if (phaseIndex == phases.lastIndex) {
            status = Status.COMPLETED
            stoppedAt = now
        } else {
            phaseIndex++
            frozenOffset = 0
            cursor = 0
            beginResume(now, restart = true)
        }
        return true
    }

    fun cancel(now: Long) {
        if (inPhase) pause(now)
        status = Status.CANCELLED
        stoppedAt = now
    }

    fun snapshot(now: Long): SessionView {
        val phase = current.phase
        val offset = if (inPhase) (now - origin).coerceIn(0L, phase.length) else frozenOffset
        val countingDown = status == Status.RESUMING
        val resumeRemaining = if (countingDown) (resumeOrigin + resumeLength - now).coerceAtLeast(0) else 0
        val terminal = status == Status.COMPLETED || status == Status.CANCELLED
        return SessionView(
            status, profile, phase.takeUnless { terminal || status == Status.LOADING },
            if (countingDown) resumeOrigin + resumeLength else origin + phase.length,
            phase.length - offset,
            if (terminal) 0 else plan.length - phase.start - offset + resumeRemaining,
            now, lastCue, cueUntil, reason, if (terminal) result(now) else null
        )
    }

    fun result(now: Long, outcome: Status = status): Result = Result(
        id, startedAt, profile, outcome, completed.toSet(), begun.toSet(), skipped.toSet(),
        workAccrued + if (status == Status.WORK) {
            ((now - origin).coerceIn(0L, current.phase.length) - frozenOffset).coerceAtLeast(0)
        } else 0,
        if (createdAt == 0L) 0L else ((stoppedAt ?: now) - createdAt).coerceAtLeast(0), cueCount, current.phase.round
    )
}
