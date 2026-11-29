package de.boxtimer.training

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.Handler
import android.os.SystemClock

val signalAttributes: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

class AudioCoordinator(
    private val context: Context,
    private val store: Store,
    private val handler: Handler,
    private val onLoss: () -> Unit
) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(signalAttributes).build()
    private val loaded = mutableMapOf<String, Int>()
    private val waiting = mutableMapOf<Int, String>()
    private var onLoaded: ((Boolean) -> Unit)? = null
    private var stream = 0
    private var clippingUntil = 0L
    private var releaseAt = 0L
    private var focus: AudioFocusRequest? = null
    private var focusGeneration = 0
    private val releaseFocus = Runnable {
        focusGeneration++
        focus?.let(manager::abandonAudioFocusRequest)
        focus = null
        releaseAt = 0
    }
    private val timeout = Runnable { completeLoad(false) }

    init {
        pool.setOnLoadCompleteListener { _, id, status ->
            val name = waiting.remove(id) ?: return@setOnLoadCompleteListener
            if (status != 0) {
                pool.unload(id)
                completeLoad(false)
            } else {
                loaded[name] = id
                if (waiting.isEmpty()) completeLoad(true)
            }
        }
    }

    fun preload(clips: Set<String>, callback: (Boolean) -> Unit) {
        cancelLoad()
        onLoaded = callback
        for (name in loaded.keys.toList() - clips) {
            loaded.remove(name)?.let(pool::unload)
        }
        val resources = context.resources
        for (name in clips - loaded.keys) {
            val id = runCatching {
                if (isCustomClip(name)) pool.load(store.clipFile(name).absolutePath, 1)
                else {
                    @Suppress("DiscouragedApi")
                    val resourceId = resources.getIdentifier(name, "raw", context.packageName)
                    if (resourceId == 0) 0 else pool.load(context, resourceId, 1)
                }
            }.getOrDefault(0)
            if (id == 0) {
                completeLoad(false)
                return
            }
            waiting[id] = name
        }
        if (waiting.isEmpty()) completeLoad(true) else handler.postDelayed(timeout, 5000)
    }

    private fun completeLoad(success: Boolean) {
        val callback = onLoaded ?: return
        cancelLoad()
        callback(success)
    }

    fun cancelLoad() {
        onLoaded = null
        handler.removeCallbacks(timeout)
        waiting.keys.forEach(pool::unload)
        waiting.clear()
    }

    fun prepare(profile: Profile, upcoming: Upcoming): Boolean {
        if (upcoming.event.clip == null || muted() || !profile.duckMusic) return true
        if (focus == null) {
            val generation = ++focusGeneration
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(signalAttributes)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener({ change ->
                    if (focus != null && generation == focusGeneration && change < 0) {
                        stop()
                        onLoss()
                    }
                }, handler).build()
            val granted = runCatching { manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
                .getOrDefault(false)
            if (!granted) return false
            focus = request
        }
        val now = SystemClock.elapsedRealtime()
        releaseAt = maxOf(releaseAt, upcoming.groupEnd + 100, now + upcoming.event.length + 100)
        handler.removeCallbacks(releaseFocus)
        handler.postDelayed(releaseFocus, (releaseAt - now).coerceIn(0, 12_000))
        return true
    }

    fun play(profile: Profile, upcoming: Upcoming): Boolean {
        val clip = upcoming.event.clip ?: return true
        if (muted()) return true
        val id = loaded[clip] ?: return false
        val now = SystemClock.elapsedRealtime()
        if (now < clippingUntil && stream != 0) {
            if (upcoming.event.signal in setOf(Signal.TICK, Signal.REACTION, Signal.WARNING)) return false
            pool.stop(stream)
        }
        val level = profile.volume / 100f
        stream = pool.play(id, level, level, 1, 0, 1f)
        if (stream == 0) return false
        clippingUntil = now + upcoming.event.length
        if (profile.duckMusic && focus != null && clippingUntil + 100 > releaseAt) {
            handler.removeCallbacks(releaseFocus)
            releaseAt = clippingUntil + 100
            handler.postDelayed(releaseFocus, upcoming.event.length + 100)
        }
        return true
    }

    fun muted() = manager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 || manager.isStreamMute(AudioManager.STREAM_MUSIC)
    fun inCall() = manager.mode == AudioManager.MODE_IN_CALL || manager.mode == AudioManager.MODE_IN_COMMUNICATION
    fun stop() {
        if (stream != 0) pool.stop(stream)
        stream = 0
        clippingUntil = 0
        handler.removeCallbacks(releaseFocus)
        releaseFocus.run()
    }
    fun close() {
        cancelLoad()
        stop()
        pool.release()
    }
}

fun currentRoute(context: Context): AudioDeviceInfo? {
    val manager = context.getSystemService(AudioManager::class.java)
    if (Build.VERSION.SDK_INT >= 33) {
        runCatching { manager.getAudioDevicesForAttributes(signalAttributes).firstOrNull() }.getOrNull()?.let { return it }
    }
    @Suppress("DEPRECATION")
    val type = when {
        manager.isBluetoothA2dpOn -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        manager.isWiredHeadsetOn -> AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        else -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    }
    return manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
        it.type == type || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES && it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
    }
}

fun AudioDeviceInfo.fingerprint() = "$type:$id:${if (Build.VERSION.SDK_INT >= 28) address else ""}"
