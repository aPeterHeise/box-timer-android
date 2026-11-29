package de.boxtimer.training

import org.json.JSONArray
import org.json.JSONObject

private fun obj(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
    pairs.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}
private inline fun <T> JSONArray.items(read: (Int) -> T) = List(length(), read)
private fun Interval.json() = obj("min" to min, "max" to max)
private fun JSONObject.interval() = Interval(getInt("min"), getInt("max"))
private fun Cue.json() = obj("label" to label, "clip" to clip, "lengthMs" to lengthMs, "enabled" to enabled)
private fun JSONObject.cue() = Cue(getString("label"), getString("clip"), getLong("lengthMs"), getBoolean("enabled"))

private fun RoundSettings.json() = obj(
    "work" to work, "rest" to rest, "label" to label, "warning" to warning, "restCountdown" to restCountdown,
    "reaction" to reaction, "random" to random, "interval" to interval.json(), "fixedInterval" to fixedInterval,
    "first" to first?.json(), "quiet" to quiet, "cues" to JSONArray(cues.map { it.json() }), "avoidRepeat" to avoidRepeat
)

private fun JSONObject.round(): RoundSettings {
    val cues = getJSONArray("cues")
    require(cues.length() in 1..12)
    return RoundSettings(
        work = getInt("work"), rest = getInt("rest"), label = getString("label"),
        warning = getInt("warning"), restCountdown = getInt("restCountdown"), reaction = getBoolean("reaction"),
        random = getBoolean("random"), interval = getJSONObject("interval").interval(),
        fixedInterval = getInt("fixedInterval"), first = optJSONObject("first")?.interval(), quiet = getInt("quiet"),
        cues = cues.items { cues.getJSONObject(it).cue() }, avoidRepeat = getBoolean("avoidRepeat")
    )
}

fun Profile.json() = obj(
    "schemaVersion" to 1, "id" to id, "name" to name, "preset" to preset, "favorite" to favorite,
    "count" to count, "prep" to prep, "prepCountdown" to prepCountdown, "resumeCountdown" to resumeCountdown,
    "finalRest" to finalRest, "defaults" to defaults.json(),
    "overrides" to JSONObject(overrides.mapKeys { it.key.toString() }.mapValues { it.value.json() }),
    "electronic" to electronic, "sounds" to sounds, "volume" to volume, "duckMusic" to duckMusic,
    "vibration" to vibration, "keepAwake" to keepAwake, "showClock" to showClock, "holdToPause" to holdToPause,
    "pauseOnDisconnect" to pauseOnDisconnect, "clips" to JSONObject(clips.mapKeys { it.key.name })
)

fun JSONObject.profile(): Profile {
    require(getInt("schemaVersion") == 1) { "schema" }
    val overrides = getJSONObject("overrides")
    require(overrides.length() <= 50)
    val clips = getJSONObject("clips")
    return Profile(
        id = getString("id"), name = getString("name"), preset = getString("preset"), favorite = getBoolean("favorite"),
        count = getInt("count"), prep = getInt("prep"), prepCountdown = getInt("prepCountdown"),
        resumeCountdown = getInt("resumeCountdown"), finalRest = getInt("finalRest"), defaults = getJSONObject("defaults").round(),
        overrides = overrides.keys().asSequence().associate { it.toInt() to overrides.getJSONObject(it).round() },
        electronic = getBoolean("electronic"), sounds = getBoolean("sounds"), volume = getInt("volume"),
        duckMusic = getBoolean("duckMusic"), vibration = getBoolean("vibration"), keepAwake = getBoolean("keepAwake"),
        showClock = getBoolean("showClock"), holdToPause = getBoolean("holdToPause"),
        pauseOnDisconnect = getBoolean("pauseOnDisconnect"),
        clips = clips.keys().asSequence().associate { Signal.valueOf(it) to clips.getString(it) }
    )
}

fun Result.json() = obj(
    "id" to id, "startedAt" to startedAt, "profile" to profile.json(), "status" to status.name,
    "completed" to JSONArray(completed.toList()), "begun" to JSONArray(begun.toList()), "skipped" to JSONArray(skipped.toList()),
    "workMs" to workMs, "elapsedMs" to elapsedMs, "cues" to cues, "round" to round
)
fun JSONObject.result(): Result {
    fun indexes(key: String) = getJSONArray(key).let { array -> array.items { array.getInt(it) }.toSet() }
    return Result(getString("id"), getLong("startedAt"), getJSONObject("profile").profile(), Status.valueOf(getString("status")),
        indexes("completed"), indexes("begun"), indexes("skipped"), getLong("workMs"), getLong("elapsedMs"),
        getInt("cues"), getInt("round"))
}

fun Profile.customClips(): List<Cue> = (listOf(defaults) + overrides.values).flatMap { it.cues }
    .filter { isCustomClip(it.clip) }.distinctBy { it.clip }

fun Profile.replaceClips(replacements: Map<String, Cue>): Profile {
    fun RoundSettings.replace() = copy(cues = cues.map { cue ->
        replacements[cue.clip]?.let { cue.copy(clip = it.clip, lengthMs = it.lengthMs) } ?: cue
    })
    return copy(defaults = defaults.replace(), overrides = overrides.mapValues { it.value.replace() })
}
