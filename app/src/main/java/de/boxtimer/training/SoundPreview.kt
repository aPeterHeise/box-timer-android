package de.boxtimer.training

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class SoundPreview(context: Context, store: Store) {
    private val handler = Handler(Looper.getMainLooper())
    private val coordinator = AudioCoordinator(context, store, handler) { fail() }
    var playing by mutableStateOf(false)
        private set
    var played by mutableStateOf(false)
        private set
    var error by mutableStateOf(false)
        private set

    fun play(profile: Profile, events: List<TimedSignal>, markCheck: Boolean = false) {
        stop()
        error = false
        played = false
        val audible = events.filter { it.clip != null }
        if (audible.isEmpty() || coordinator.muted() || coordinator.inCall()) return
        playing = true
        coordinator.preload(audible.mapNotNull { it.clip }.toSet()) { success ->
            if (!success) {
                fail()
                return@preload
            }
            val origin = SystemClock.elapsedRealtime() + 150
            val groups = audible.groupBy { it.group }
            for (event in audible) {
                val groupEnd = groups.getValue(event.group).maxOf { it.at + it.length }
                val upcoming = Upcoming(event, origin + event.at, origin + groupEnd)
                handler.postDelayed({
                    if (!coordinator.prepare(profile, upcoming)) fail()
                }, event.at)
                handler.postDelayed({
                    if (!coordinator.play(profile, upcoming)) fail()
                }, 150 + event.at)
            }
            handler.postDelayed({
                playing = false
                played = markCheck
            }, audible.maxOf { it.at + it.length } + 300)
        }
    }

    fun check(profile: Profile) {
        val sample = profile.defaults.cues.firstOrNull { it.enabled } ?: Cue()
        val events = listOf(
            Planner.event(profile, Signal.START, 0),
            TimedSignal(0, Signal.REACTION, sample.clip.takeIf { profile.sounds && profile.volume > 0 }, sample.lengthMs),
            Planner.event(profile, Signal.WARNING, 0),
            Planner.event(profile, Signal.FINISH, 0)
        )
        var at = 0L
        val sequence = events.map { event -> event.copy(at = at).also { at += event.length + 500 } }
        play(profile, Planner.group(sequence), markCheck = true)
    }

    private fun fail() { stop(); error = true }
    fun stop() {
        handler.removeCallbacksAndMessages(null)
        coordinator.cancelLoad()
        coordinator.stop()
        playing = false
    }
    fun reset() { stop(); played = false; error = false }
    fun close() { stop(); coordinator.close() }
}
