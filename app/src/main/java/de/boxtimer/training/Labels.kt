package de.boxtimer.training

import android.content.Context
import android.media.AudioDeviceInfo
import java.util.Locale

fun duration(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0) + 999) / 1000
    return if (seconds >= 3600) String.format(Locale.getDefault(), "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60)
}

fun phaseName(context: Context, status: Status) = context.getString(when (status) {
    Status.IDLE -> R.string.idle
    Status.LOADING -> R.string.loading
    Status.PREPARING -> R.string.preparing
    Status.WORK -> R.string.work
    Status.REST -> R.string.rest
    Status.PAUSED -> R.string.paused
    Status.RESUMING -> R.string.resuming
    Status.INTERRUPTED -> R.string.interrupted
    Status.COMPLETED -> R.string.completed
    Status.CANCELLED -> R.string.cancelled
})

fun profileName(context: Context, profile: Profile) = profile.name.ifBlank {
    context.getString(when (profile.preset) {
        "sparring" -> R.string.sparring
        "bag" -> R.string.bag
        "shadow" -> R.string.shadow
        "three" -> R.string.three
        else -> R.string.partner
    })
}

fun clipName(context: Context, name: String): String {
    if (name.isEmpty()) return context.getString(R.string.off)
    if (isCustomClip(name)) return context.getString(R.string.clip_imported)
    @Suppress("DiscouragedApi")
    val id = context.resources.getIdentifier("sound_$name", "string", context.packageName)
    return if (id == 0) name else context.getString(id)
}

fun routeName(context: Context, type: Int?): String = context.getString(when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> R.string.route_phone
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST -> R.string.route_bluetooth
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> R.string.route_wired
    else -> R.string.route_other
})

fun explain(context: Context, problem: Problem): String {
    val message = context.getString(when (problem.code) {
        "round" -> R.string.invalid_round
        "cue" -> R.string.invalid_cue
        "noCue" -> R.string.invalid_no_cue
        "longCue" -> R.string.invalid_long_cue
        else -> R.string.invalid_profile
    })
    return if (problem.round < 0) message else context.getString(R.string.round_option, problem.round + 1) + " · " + message
}
