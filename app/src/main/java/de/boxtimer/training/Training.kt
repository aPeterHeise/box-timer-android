package de.boxtimer.training

import java.util.UUID
import kotlin.random.Random

const val SECOND = 1000L
const val MAX_SESSION_SECONDS = 14_400
const val SOUND_GUARD_MS = 250L

enum class PhaseType { PREPARING, WORK, REST }
enum class Status { IDLE, LOADING, PREPARING, WORK, REST, PAUSED, RESUMING, INTERRUPTED, COMPLETED, CANCELLED }
enum class Signal(val classic: String, val electronic: String) {
    START("bell_start", "digital_start"),
    END("bell_end", "digital_end"),
    FINISH("bell_finish", "digital_finish"),
    EXCHANGE("bell_exchange", "digital_exchange"),
    WARNING("wood", "digital_warning"),
    TICK("tick", "digital_tick"),
    RESUME("resume", "digital_start"),
    REACTION("cue", "cue")
}

val builtInClips = mapOf(
    "bell_start" to 550L, "bell_end" to 670L, "bell_finish" to 950L, "bell_exchange" to 550L,
    "wood" to 420L, "tick" to 100L, "resume" to 220L, "cue" to 180L, "cue_double" to 350L,
    "cue_rise" to 320L, "digital_start" to 340L, "digital_end" to 500L, "digital_finish" to 730L,
    "digital_exchange" to 370L, "digital_warning" to 380L, "digital_tick" to 95L
)

data class Interval(val min: Int = 20, val max: Int = 30) {
    fun isValid() = min in 2..300 && max in min..300
    fun draw(random: Random) = random.nextInt(min, max + 1)
}

data class Cue(
    val label: String = "",
    val clip: String = "cue",
    val lengthMs: Long = 180,
    val enabled: Boolean = true
)

data class RoundSettings(
    val work: Int = 120,
    val rest: Int = 60,
    val label: String = "",
    val warning: Int = 10,
    val restCountdown: Int = 3,
    val reaction: Boolean = true,
    val random: Boolean = true,
    val interval: Interval = Interval(),
    val fixedInterval: Int = 25,
    val first: Interval? = null,
    val quiet: Int = 10,
    val cues: List<Cue> = listOf(Cue()),
    val avoidRepeat: Boolean = true
)

data class Profile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val preset: String = "",
    val favorite: Boolean = false,
    val count: Int = 6,
    val prep: Int = 30,
    val prepCountdown: Int = 3,
    val resumeCountdown: Int = 3,
    val finalRest: Int = 0,
    val defaults: RoundSettings = RoundSettings(),
    val overrides: Map<Int, RoundSettings> = emptyMap(),
    val electronic: Boolean = false,
    val sounds: Boolean = true,
    val volume: Int = 80,
    val duckMusic: Boolean = true,
    val vibration: Boolean = false,
    val keepAwake: Boolean = true,
    val showClock: Boolean = true,
    val holdToPause: Boolean = true,
    val pauseOnDisconnect: Boolean = true,
    val clips: Map<Signal, String> = emptyMap()
) {
    fun round(index: Int) = overrides[index] ?: defaults

    fun totalSeconds() = prep + finalRest + (0 until count).sumOf { index ->
        round(index).work + if (index < count - 1) round(index).rest else 0
    }

    fun clip(signal: Signal): String? = if (sounds && volume > 0) {
        (clips[signal] ?: if (electronic) signal.electronic else signal.classic).ifBlank { null }
    } else null

    fun validate(): Problem? {
        if (count !in 1..50 || prep !in 0..600 || prepCountdown !in 0..600 ||
            resumeCountdown !in 0..30 || finalRest !in 0..900 || volume !in 0..100 ||
            totalSeconds() > MAX_SESSION_SECONDS || name.length > 80 ||
            overrides.keys.any { it !in 0 until count } ||
            clips.any { (_, file) -> file.isNotEmpty() && file !in builtInClips }
        ) return Problem("profile")
        for ((index, round) in listOf(-1 to defaults) + overrides.toList().sortedBy { it.first }) {
            if (round.work !in 15..1800 || round.rest !in 0..900 || round.label.length > 80 ||
                round.warning !in 0..60 || round.warning >= round.work ||
                round.restCountdown !in 0..60 || round.fixedInterval !in 2..300 ||
                !round.interval.isValid() || round.first?.isValid() == false || round.quiet !in 0..60
            ) return Problem("round", index)
            if (round.cues.size !in 1..12 || round.cues.any { !validCue(it) }) return Problem("cue", index)
            if (round.reaction && round.cues.none { it.enabled }) return Problem("noCue", index)
            val laterMin = if (round.random) round.interval.min else round.fixedInterval
            if (round.reaction && round.cues.filter { it.enabled }.any {
                it.lengthMs + SOUND_GUARD_MS > laterMin * SECOND
            }) return Problem("longCue", index)
        }
        return null
    }
}

data class Problem(val code: String, val round: Int = -1)

fun validCue(cue: Cue): Boolean =
    cue.label.length <= 80 && cue.lengthMs in 1..3000 &&
        (builtInClips[cue.clip] == cue.lengthMs || isCustomClip(cue.clip))
fun isCustomClip(name: String) = name.matches(Regex("[0-9a-f-]{36}\\.audio"))

fun presets(): List<Profile> = listOf(
    Profile(id = "partner", preset = "partner"),
    Profile(id = "sparring", preset = "sparring", defaults = RoundSettings(reaction = false)),
    Profile(id = "bag", preset = "bag"),
    Profile(id = "shadow", preset = "shadow", count = 3, prep = 15, defaults = RoundSettings(rest = 45)),
    Profile(id = "three", preset = "three", defaults = RoundSettings(work = 180, reaction = false))
)

data class Phase(
    val type: PhaseType,
    val round: Int,
    val start: Long,
    val length: Long,
    val label: String = ""
) {
    val end get() = start + length
}

data class TimedSignal(
    val at: Long,
    val signal: Signal,
    val clip: String?,
    val length: Long,
    val cue: Cue? = null,
    val group: Int = 0
)

data class PlannedPhase(val phase: Phase, val events: List<TimedSignal>)
data class Plan(val phases: List<PlannedPhase>, val length: Long, val finish: TimedSignal)

object Planner {
    fun make(profile: Profile, random: Random = Random.Default): Plan {
        require(profile.validate() == null)
        val phases = mutableListOf<PlannedPhase>()
        var time = 0L
        fun add(type: PhaseType, round: Int, seconds: Int, label: String = "", events: List<TimedSignal>) {
            if (seconds == 0) return
            phases += PlannedPhase(Phase(type, round, time, seconds * SECOND, label), group(events))
            time += seconds * SECOND
        }

        add(PhaseType.PREPARING, 0, profile.prep,
            events = ticks(profile, profile.prep, profile.prepCountdown))
        repeat(profile.count) { index ->
            val round = profile.round(index)
            val start = if (index > 0 && profile.round(index - 1).rest == 0) Signal.EXCHANGE else Signal.START
            add(PhaseType.WORK, index, round.work, round.label, work(profile, round, start, random))
            val last = index == profile.count - 1
            val rest = if (last) profile.finalRest else round.rest
            val events = listOf(event(profile, Signal.END, 0)) +
                if (last) emptyList() else ticks(profile, rest, round.restCountdown)
            add(PhaseType.REST, index, rest, events = events)
        }
        return Plan(phases, time, event(profile, Signal.FINISH, 0))
    }

    fun work(
        profile: Profile,
        round: RoundSettings,
        start: Signal,
        random: Random
    ): List<TimedSignal> {
        val events = mutableListOf(event(profile, start, 0))
        val end = round.work * SECOND
        val warning = (round.work - round.warning) * SECOND
        if (round.warning > 0) events += event(profile, Signal.WARNING, warning)
        if (!round.reaction) return events
        val eligible = round.cues.filter { it.enabled }
        val interval = if (round.random) round.interval else Interval(round.fixedInterval, round.fixedInterval)
        var at = (round.first ?: interval).draw(random) * SECOND
        var last: Cue? = null
        while (at < end - round.quiet * SECOND) {
            val options = if (round.avoidRepeat && eligible.any { it != last }) eligible.filter { it != last } else eligible
            val cue = options.random(random)
            val candidate = TimedSignal(at, Signal.REACTION,
                cue.clip.takeIf { profile.sounds && profile.volume > 0 }, cue.lengthMs, cue)
            if (fits(candidate, events.filter { it.signal != Signal.REACTION }, end, round.quiet)) {
                events += candidate
                last = cue
            }
            at += interval.draw(random) * SECOND
        }
        return events.sortedBy { it.at }
    }

    private fun fits(candidate: TimedSignal, reserved: List<TimedSignal>, end: Long, quiet: Int) =
        candidate.at + candidate.length <= end - quiet * SECOND &&
            candidate.at + candidate.length + SOUND_GUARD_MS <= end &&
            reserved.none { other ->
                candidate.at < other.at + other.length + SOUND_GUARD_MS &&
                    candidate.at + candidate.length + SOUND_GUARD_MS > other.at
            }

    fun canFit(profile: Profile, round: RoundSettings): Boolean {
        if (!round.reaction) return true
        val step = if (round.random) round.interval else Interval(round.fixedInterval, round.fixedInterval)
        val first = round.first ?: step
        val end = round.work * SECOND
        val reserved = listOf(event(profile, Signal.START, 0), event(profile, Signal.EXCHANGE, 0)) +
            if (round.warning > 0) listOf(event(profile, Signal.WARNING, end - round.warning * SECOND)) else emptyList()
        val length = round.cues.filter { it.enabled }.minOfOrNull { it.lengthMs } ?: return false
        val limit = round.work - round.quiet
        if (limit < first.min) return false
        val reachable = BooleanArray(limit + 1)
        for (second in first.min..minOf(first.max, limit)) reachable[second] = true
        for (second in first.min..limit) {
            if (!reachable[second]) continue
            if (fits(TimedSignal(second * SECOND, Signal.REACTION, null, length), reserved, end, round.quiet)) return true
            for (next in second + step.min..minOf(second + step.max, limit)) reachable[next] = true
        }
        return false
    }

    fun event(profile: Profile, signal: Signal, offset: Long): TimedSignal {
        val clip = profile.clip(signal)
        return TimedSignal(offset, signal, clip, builtInClips[clip] ?: 0L)
    }

    fun ticks(profile: Profile, duration: Int, count: Int): List<TimedSignal> =
        (minOf(duration, count) downTo 1).filter { it > 0 }.map {
            event(profile, Signal.TICK, (duration - it) * SECOND)
        }

    fun group(events: List<TimedSignal>): List<TimedSignal> {
        var group = 0
        var last: TimedSignal? = null
        return events.sortedBy { it.at }.mapNotNull { event ->
            val previous = last
            if (previous != null && event.at < previous.at + previous.length) return@mapNotNull null
            val countdown = previous?.signal == Signal.TICK && event.signal == Signal.TICK
            if (previous == null || !countdown && event.at - previous.at - previous.length >= 500) group++
            event.copy(group = group).also { last = it }
        }
    }
}
