package de.boxtimer.training

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class TimerService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val store get() = (application as BoxApplication).store
    private lateinit var coordinator: AudioCoordinator
    private lateinit var notifications: NotificationManager
    private lateinit var manager: AudioManager
    private var wake: PowerManager.WakeLock? = null
    private var serviceForeground = false
    private var engine: SessionEngine? = null
    private var finished = false
    private var routeId: Int? = null
    private var lastNotification = ""
    private var lastCheckpoint = 0L
    private var prepared: Upcoming? = null
    private val tick = Runnable { pump() }
    private val delayedShutdown = Runnable { shutdown() }
    private val audioFault = { interrupt(Interruption.AUDIO) }

    private val routes = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { routeChanged(false) }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            routeChanged(removedDevices.any { it.id == routeId })
        }
    }

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(AudioManager::class.java)
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_LOW))
        coordinator = AudioCoordinator(this, store, handler, audioFault)
        routeId = currentRoute(this)?.id
        manager.registerAudioDeviceCallback(routes, handler)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val now = SystemClock.elapsedRealtime()
        when (intent?.action) {
            START -> {
                if (engine == null || finished) {
                    handler.removeCallbacks(delayedShutdown)
                    suspendOutputs()
                    engine = null
                    finished = false
                    lastNotification = ""
                    lastCheckpoint = 0
                    startTraining(intent)
                    if (engine == null && serviceForeground) shutdown()
                }
            }
            PAUSE -> perform(intent) { active ->
                active.pause(now)
                suspendOutputs()
            }
            RESUME -> perform(intent) { active ->
                if (active.resume(now)) acquireWake()
            }
            RESTART -> perform(intent) { active ->
                if (active.restartRound(now)) acquireWake()
            }
            NEXT -> perform(intent) { active ->
                if (active.skip(now)) {
                    if (active.status == Status.COMPLETED) {
                        val end = Planner.event(active.profile, Signal.FINISH, 0)
                        output(active.profile, Upcoming(end, now, now + end.length), terminal = true)
                        finish(active, now, end.length)
                    } else acquireWake()
                }
            }
            CANCEL -> perform(intent) { active ->
                if (active.status in setOf(Status.PAUSED, Status.INTERRUPTED, Status.LOADING)) {
                    active.cancel(now)
                    suspendOutputs()
                    finish(active, now, 0)
                }
            }
        }
        if (engine == null && !serviceForeground) stopSelf(startId)
        return START_NOT_STICKY
    }

    private inline fun perform(intent: Intent, block: (SessionEngine) -> Unit) {
        val active = engine ?: return
        if (finished || intent.getStringExtra(EXTRA_SESSION)?.let { it != active.id } == true) return
        block(active)
        if (!finished) {
            lastCheckpoint = 0
            pump()
        }
    }

    private fun startTraining(intent: Intent) {
        val profile = runCatching { org.json.JSONObject(intent.getStringExtra(EXTRA_PROFILE).orEmpty()).profile() }.getOrNull()
            ?.takeIf { it.validate() == null } ?: return
        val startRound = intent.getIntExtra(EXTRA_ROUND, -1).coerceIn(-1, profile.count - 1)
        val active = SessionEngine(profile, Planner.make(profile), System.currentTimeMillis())
        engine = active
        val loading = active.snapshot(SystemClock.elapsedRealtime())
        store.select(profile.id)
        val notice = notification(loading, active.id)
        if (Build.VERSION.SDK_INT >= 34) {
            val audible = if (profile.sounds && profile.volume > 0) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            startForeground(NOTIFICATION, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or audible)
        } else startForeground(NOTIFICATION, notice)
        serviceForeground = true
        state.value = loading
        val clips = if (profile.sounds && profile.volume > 0) {
            Signal.entries.mapNotNull(profile::clip).toSet() + profile.customClips().map { it.clip } +
                (listOf(profile.defaults) + profile.overrides.values).flatMap { round -> round.cues.filter { it.enabled }.map { it.clip } }
        } else emptySet()
        coordinator.preload(clips) { success ->
            if (finished || active != engine) return@preload
            val now = SystemClock.elapsedRealtime()
            active.start(now + 150, startRound)
            if (success) {
                acquireWake()
                pump()
            } else {
                active.pause(now, Interruption.AUDIO)
                state.value = active.snapshot(now)
                finishInterruptedLoad(active, now)
            }
        }
    }

    private fun finishInterruptedLoad(active: SessionEngine, now: Long) {
        val result = active.result(now, Status.INTERRUPTED)
        store.finish(result)
        state.value = SessionView(Status.INTERRUPTED, profile = active.profile, reason = Interruption.AUDIO, summary = result)
        finished = true
        shutdown()
    }

    private fun pump() {
        handler.removeCallbacks(tick)
        val active = engine ?: return
        if (finished) return
        val now = SystemClock.elapsedRealtime()
        val initial = active.snapshot(now)
        if (initial.running && coordinator.inCall()) {
            interrupt(Interruption.AUDIO)
            return
        }
        var iterations = 0
        while (iterations++ < 12 && active.nextDeadline()?.let { it <= now } == true) {
            val fired = active.advance(now) ?: continue
            val ok = output(active.profile, fired.upcoming, fired.terminal)
            if (ok) active.acknowledge(fired, now)
            if (fired.terminal) {
                finish(active, now, if (ok) fired.upcoming.event.length else 0)
                return
            }
            if (!ok && fired.upcoming.event.signal !in setOf(Signal.REACTION, Signal.TICK, Signal.WARNING)) {
                interrupt(Interruption.AUDIO)
                return
            }
        }
        val view = active.snapshot(now).copy(mediaMuted = coordinator.muted())
        if (view.status == Status.INTERRUPTED) suspendOutputs()
        val next = active.peek()
        if (next != null && next != prepared && next.at - now in 1..150 && now < next.groupEnd && next.event.clip != null) {
            if (!coordinator.prepare(active.profile, next)) {
                interrupt(Interruption.AUDIO)
                return
            }
            prepared = next
        }
        val prev = state.value
        state.value = view
        if (view.status != prev.status || view.phase != prev.phase || now - lastCheckpoint >= 5000) {
            store.checkpoint(active.result(now, Status.INTERRUPTED))
            lastCheckpoint = now
        }
        val key = "${view.status}|${view.phase?.start}|${view.deadline}|${view.mediaMuted}"
        if (key != lastNotification) {
            notifications.notify(NOTIFICATION, notification(view, active.id))
            lastNotification = key
        }
        var deadline = active.nextDeadline() ?: return
        if (next != null && next.event.clip != null && next != prepared && next.at - now > 150) {
            deadline = minOf(deadline, next.at - 150)
        }
        handler.postDelayed(tick, minOf((deadline - now).coerceAtLeast(1), 500))
    }

    private fun output(profile: Profile, next: Upcoming, terminal: Boolean): Boolean {
        val event = next.event
        if (profile.vibration && event.signal != Signal.TICK) vibrate(event.signal)
        if (event.clip == null || coordinator.muted()) return true
        if (prepared != next && !coordinator.prepare(profile, next)) {
            if (!terminal) interrupt(Interruption.AUDIO)
            return false
        }
        return coordinator.play(profile, next)
    }

    private fun routeChanged(removedCurrent: Boolean) {
        val update = currentRoute(this)?.id
        if (update == routeId && !removedCurrent) return
        val hadRoute = routeId != null
        routeId = update
        store.confirmRoute(null)
        if (removedCurrent && hadRoute && engine?.profile?.pauseOnDisconnect == true) interrupt(Interruption.ROUTE)
    }

    private fun interrupt(reason: Interruption) {
        val active = engine ?: return
        if (finished || !active.snapshot(SystemClock.elapsedRealtime()).running) return
        active.pause(SystemClock.elapsedRealtime(), reason)
        suspendOutputs()
        handler.post(tick)
    }

    private fun suspendOutputs() {
        prepared = null
        handler.removeCallbacks(tick)
        coordinator.stop()
        if (engine?.profile?.vibration == true) vibrator().cancel()
        releaseWake()
    }

    private fun finish(active: SessionEngine, now: Long, tail: Long) {
        if (finished) return
        finished = true
        coordinator.cancelLoad()
        handler.removeCallbacks(tick)
        val view = active.snapshot(now)
        state.value = view
        view.summary?.let(store::finish)
        handler.postDelayed(delayedShutdown, if (tail > 0) tail + 150 else 0)
    }

    private fun shutdown() {
        suspendOutputs()
        stopForeground(STOP_FOREGROUND_REMOVE)
        serviceForeground = false
        stopSelf()
    }

    private fun notification(view: SessionView, session: String): Notification {
        val phase = phaseName(this, view.status)
        val round = view.phase?.takeIf { it.type != PhaseType.PREPARING }?.let {
            getString(R.string.round_counter, it.round + 1, view.profile?.count ?: 1)
        }
        val body = listOfNotNull(round, phase).distinct().joinToString(" · ")
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PENDING_FLAGS)
        val builder = NotificationCompat.Builder(this, CHANNEL).setContentTitle("Box Timer").setContentText(body)
            .setSmallIcon(R.drawable.ic_timer_notification).setContentIntent(open)
            .setSilent(true).setOnlyAlertOnce(true).setOngoing(true).setCategory(NotificationCompat.CATEGORY_STOPWATCH)
        if (view.running) {
            val remaining = view.remaining(SystemClock.elapsedRealtime())
            builder.setWhen(System.currentTimeMillis() + remaining).setShowWhen(true)
                .setUsesChronometer(true).setChronometerCountDown(true)
            builder.addAction(0, getString(R.string.pause), command(PAUSE, session, 2))
        } else if (view.status == Status.PAUSED || view.status == Status.INTERRUPTED) {
            builder.setContentText("$body · ${duration(view.frozenRemaining)}")
            if (view.reason != Interruption.TIMING || view.frozenRemaining > 0) {
                builder.addAction(0, getString(R.string.resume), command(RESUME, session, 3))
            }
        }
        return builder.build()
    }

    private fun command(action: String, id: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, TimerService::class.java).setAction(action).putExtra(EXTRA_SESSION, id), PENDING_FLAGS
    )

    private fun acquireWake() {
        val lock = wake ?: getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "BoxTimer:ActiveTraining"
        ).also { wake = it; it.setReferenceCounted(false) }
        if (!lock.isHeld) lock.acquire((MAX_SESSION_SECONDS + 60) * SECOND)
    }

    private fun releaseWake() { wake?.takeIf { it.isHeld }?.release() }

    @Suppress("DEPRECATION")
    private fun vibrator(): Vibrator =
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
        else getSystemService(Vibrator::class.java)

    private fun vibrate(signal: Signal) {
        val vibrator = vibrator()
        if (!vibrator.hasVibrator()) return
        val pattern = when (signal) {
            Signal.FINISH -> longArrayOf(0, 95, 60, 95, 60, 190)
            Signal.END, Signal.EXCHANGE -> longArrayOf(0, 90, 50, 120)
            Signal.WARNING -> longArrayOf(0, 35, 50, 35, 50, 35)
            Signal.START, Signal.RESUME -> longArrayOf(0, 150)
            else -> longArrayOf(0, 65)
        }
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        manager.unregisterAudioDeviceCallback(routes)
        coordinator.close()
        releaseWake()
        engine?.takeUnless { finished }?.let { active ->
            val result = active.result(SystemClock.elapsedRealtime(), Status.INTERRUPTED)
            store.checkpoint(result)
            state.value = SessionView(Status.INTERRUPTED, profile = active.profile, reason = Interruption.PROCESS, summary = result)
        }
        super.onDestroy()
    }

    companion object {
        const val START = "start"
        const val PAUSE = "pause"
        const val RESUME = "resume"
        const val RESTART = "restart"
        const val NEXT = "next"
        const val CANCEL = "cancel"
        private const val EXTRA_PROFILE = "profile"
        private const val EXTRA_ROUND = "startRound"
        private const val EXTRA_SESSION = "session"
        private const val CHANNEL = "running_training"
        private const val NOTIFICATION = 42
        private const val PENDING_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        private val state = MutableStateFlow(SessionView())
        val session = state.asStateFlow()

        fun start(context: Context, profile: Profile, startRound: Int = -1) {
            context.startForegroundService(Intent(context, TimerService::class.java).setAction(START)
                .putExtra(EXTRA_PROFILE, profile.json().toString()).putExtra(EXTRA_ROUND, startRound))
        }
        fun action(context: Context, action: String) {
            context.startService(Intent(context, TimerService::class.java).setAction(action))
        }
        fun dismiss() {
            if (!state.value.controllable) state.value = SessionView()
        }
    }
}
