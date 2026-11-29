package de.boxtimer.training

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun AdvancedScreen(p: Profile, change: (Profile) -> Unit, back: () -> Unit, rounds: () -> Unit, store: Store, preview: SoundPreview) {
    Page(stringResource(R.string.advanced), back) {
        PanelCard {
            NumberSetting(stringResource(R.string.prep_ticks), p.prepCountdown, 0..600,
                { change(p.copy(prepCountdown = it)) }, suffix = " s")
            NumberSetting(stringResource(R.string.resume_ticks), p.resumeCountdown, 0..30,
                { change(p.copy(resumeCountdown = it)) }, suffix = " s")
            NumberSetting(stringResource(R.string.final_rest), p.finalRest, 0..900,
                { change(p.copy(finalRest = it)) }, time = true)
        }
        RoundEditor(p.defaults, p, { change(p.copy(defaults = it)) }, store, preview)
        Primary(stringResource(R.string.round_overrides), rounds)
    }
}

@Composable
fun RoundEditor(round: RoundSettings, profile: Profile, change: (RoundSettings) -> Unit, store: Store, preview: SoundPreview) {
    PanelCard {
        OutlinedTextField(round.label, { if (it.length <= 80) change(round.copy(label = it)) },
            label = { Text(stringResource(R.string.round_title)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        NumberSetting(stringResource(R.string.work_time), round.work, 15..1800, { change(round.copy(work = it)) }, time = true)
        NumberSetting(stringResource(R.string.rest_time), round.rest, 0..900, { change(round.copy(rest = it)) }, time = true)
        NumberSetting(stringResource(R.string.warning), round.warning, 0..60, { change(round.copy(warning = it)) }, suffix = " s")
        NumberSetting(stringResource(R.string.rest_ticks), round.restCountdown, 0..60, { change(round.copy(restCountdown = it)) }, suffix = " s")
    }
    PanelCard {
        Toggle(stringResource(R.string.reaction), round.reaction, { change(round.copy(reaction = it)) })
        if (round.reaction) {
            Toggle(stringResource(R.string.interval_random), round.random, { change(round.copy(random = it)) })
            if (round.random) {
                IntervalEditor(round.interval, { change(round.copy(interval = it)) })
            } else NumberSetting(stringResource(R.string.interval_fixed), round.fixedInterval, 2..300,
                { change(round.copy(fixedInterval = it)) }, suffix = " s")
            Toggle(stringResource(R.string.first_interval), round.first != null, {
                change(round.copy(first = if (it) round.interval else null))
            })
            round.first?.let { window -> IntervalEditor(window, { change(round.copy(first = it)) }, first = true) }
            NumberSetting(stringResource(R.string.quiet_end), round.quiet, 0..60, { change(round.copy(quiet = it)) }, suffix = " s")
            Toggle(stringResource(R.string.avoid_repeat), round.avoidRepeat, { change(round.copy(avoidRepeat = it)) })
        }
    }
    if (round.reaction) CueEditor(round, profile, change, store, preview)
}

@Composable
private fun IntervalEditor(interval: Interval, change: (Interval) -> Unit, first: Boolean = false) {
    NumberSetting(stringResource(if (first) R.string.first_min else R.string.interval_min), interval.min, 2..300,
        { change(interval.copy(min = it)) }, suffix = " s")
    NumberSetting(stringResource(if (first) R.string.first_max else R.string.interval_max), interval.max, 2..300,
        { change(interval.copy(max = it)) }, suffix = " s")
    if (!interval.isValid()) Text(stringResource(R.string.invalid_round), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun CueEditor(round: RoundSettings, profile: Profile, change: (RoundSettings) -> Unit, store: Store, preview: SoundPreview) {
    val context = checkNotNull(LocalActivity.current as? ComponentActivity)
    var chosen by remember { mutableStateOf<Int?>(null) }
    var importing by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf(false) }
    val latestRound by rememberUpdatedState(round)
    val latestChange by rememberUpdatedState(change)
    fun update(index: Int, replacement: Cue) {
        val current = latestRound
        if (index !in current.cues.indices) return
        latestChange(current.copy(cues = current.cues.mapIndexed { i, cue -> if (i == index) replacement else cue }))
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val index = importing
        importing = null
        if (uri != null && index != null) context.lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { store.importClip(uri) } }.onSuccess { imported ->
                latestRound.cues.getOrNull(index)?.let { update(index, it.copy(clip = imported.clip, lengthMs = imported.lengthMs)) }
            }.onFailure { error = true }
        }
    }
    Section(stringResource(R.string.cue_set))
    round.cues.forEachIndexed { i, cue ->
        PanelCard {
            OutlinedTextField(cue.label, { if (it.length <= 80) update(i, cue.copy(label = it)) },
                label = { Text(stringResource(R.string.cue_name)) }, placeholder = { Text(stringResource(R.string.cue_default)) },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            Toggle(stringResource(R.string.cue_enabled), cue.enabled, { update(i, cue.copy(enabled = it)) })
            SettingRow(stringResource(R.string.clip_choose), clipName(context, cue.clip)) { chosen = i }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = {
                    preview.play(profile.copy(sounds = true, volume = maxOf(1, profile.volume)),
                        listOf(TimedSignal(0, Signal.REACTION, cue.clip, cue.lengthMs)))
                }) { Text(stringResource(R.string.clip_preview)) }
                if (round.cues.size > 1) {
                    TextButton(onClick = { preview.stop(); change(round.copy(cues = round.cues.filterIndexed { index, _ -> index != i })) },
                        enabled = importing == null) { Text(stringResource(R.string.remove)) }
                }
            }
        }
    }
    if (round.cues.size < 12) OutlinedButton(onClick = { change(round.copy(cues = round.cues + Cue())) }) {
        Text(stringResource(R.string.cue_add))
    }
    chosen?.let { index ->
        val cue = round.cues.getOrNull(index)
        if (cue != null) SoundPicker(stringResource(R.string.clip_choose), builtInClips.keys.toList(), { chosen = null }, {
            update(index, cue.copy(clip = it, lengthMs = builtInClips.getValue(it)))
        }, {
            importing = index
            open.launch(arrayOf("audio/*", "application/octet-stream"))
        })
    }
    if (error) AlertDialog(onDismissRequest = { error = false }, text = { Text(stringResource(R.string.clip_bad)) },
        confirmButton = { TextButton({ error = false }) { Text(stringResource(R.string.close)) } })
}

@Composable
fun SettingsScreen(p: Profile, change: (Profile) -> Unit, sounds: () -> Unit, history: () -> Unit,
    permission: () -> Unit, battery: () -> Unit
) {
    Column(Modifier.widthIn(max = 700.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        PanelCard {
            SettingRow(stringResource(R.string.sound_settings), "${p.volume}%") { sounds() }
            HorizontalDivider()
            Toggle(stringResource(R.string.vibrate), p.vibration, { change(p.copy(vibration = it)) })
        }
        Section(stringResource(R.string.display_control))
        PanelCard {
            Toggle(stringResource(R.string.keep_awake), p.keepAwake, { change(p.copy(keepAwake = it)) })
            Toggle(stringResource(R.string.show_clock), p.showClock, { change(p.copy(showClock = it)) })
            Toggle(stringResource(R.string.hold_pause), p.holdToPause, { change(p.copy(holdToPause = it)) })
            Toggle(stringResource(R.string.pause_route), p.pauseOnDisconnect, { change(p.copy(pauseOnDisconnect = it)) })
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            OutlinedButton(onClick = permission) { Text(stringResource(R.string.permission_enable)) }
        }
        OutlinedButton(onClick = battery) { Text(stringResource(R.string.battery_settings)) }
        Text(stringResource(R.string.battery_help), color = Muted)
        OutlinedButton(onClick = history) { Text(stringResource(R.string.history)) }
        Section(stringResource(R.string.about))
        Text(stringResource(R.string.about_text), color = Muted)
    }
}

@Composable
fun SoundsScreen(p: Profile, change: (Profile) -> Unit, back: () -> Unit, preview: SoundPreview) {
    val context = LocalContext.current
    var choice by remember { mutableStateOf<Signal?>(null) }
    Page(stringResource(R.string.sound_settings), back) {
        PanelCard {
            Toggle(stringResource(R.string.sounds_enabled), p.sounds, { change(p.copy(sounds = it)) })
            NumberSetting(stringResource(R.string.volume), p.volume, 0..100, { change(p.copy(volume = it)) }, suffix = "%")
            Toggle(stringResource(R.string.duck), p.duckMusic, { change(p.copy(duckMusic = it)) }, stringResource(R.string.duck_help))
            Toggle(stringResource(R.string.electronic), p.electronic, { change(p.copy(electronic = it)) },
                stringResource(if (p.electronic) R.string.electronic else R.string.classic))
        }
        Section(stringResource(R.string.signals))
        PanelCard {
            for (event in Signal.entries.filter { it != Signal.REACTION }) {
                val name = p.clips[event] ?: if (p.electronic) event.electronic else event.classic
                SettingRow(stringResource(event.label()), clipName(context, name)) { choice = event }
                if (name.isNotEmpty()) TextButton(onClick = {
                    preview.play(p.copy(sounds = true, volume = maxOf(1, p.volume)),
                        listOf(TimedSignal(0, event, name, builtInClips.getValue(name))))
                }) { Text(stringResource(R.string.clip_preview)) }
                HorizontalDivider()
            }
        }
    }
    choice?.let { event ->
        SoundPicker(stringResource(event.label()), listOf("default", "") + builtInClips.keys, { choice = null }, {
            change(p.copy(clips = if (it == "default") p.clips - event else p.clips + (event to it)))
        })
    }
}

private fun Signal.label() = when (this) {
    Signal.START -> R.string.signal_start
    Signal.END -> R.string.signal_end
    Signal.FINISH -> R.string.signal_finish
    Signal.EXCHANGE -> R.string.signal_exchange
    Signal.WARNING -> R.string.signal_warning
    Signal.TICK -> R.string.signal_tick
    Signal.RESUME -> R.string.signal_resume
    Signal.REACTION -> R.string.reaction
}

@Composable
private fun SoundPicker(title: String, names: List<String>, close: () -> Unit, pick: (String) -> Unit, import: (() -> Unit)? = null) {
    val context = LocalContext.current
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(Modifier.heightIn(max = 410.dp).verticalScroll(rememberScrollState())) {
            names.forEach { name ->
                TextButton(onClick = { close(); pick(name) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (name == "default") stringResource(R.string.default_sound) else clipName(context, name))
                }
            }
            if (import != null) OutlinedButton(onClick = { close(); import() }) { Text(stringResource(R.string.clip_import)) }
        }
    }, confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } })
}

@Composable
fun ProfilesScreen(
    draft: Profile, profiles: List<Profile>, onSelect: (Profile) -> Unit, onSave: (Profile) -> Unit,
    onImport: () -> Unit, onExport: (Profile) -> Unit, onDelete: (Profile) -> Unit,
    onRestore: (Profile) -> Unit, onFavorite: (Profile) -> Unit
) {
    val context = LocalContext.current
    val templates = remember { presets() }
    var rename by remember { mutableStateOf<Profile?>(null) }
    var originalName by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Profile?>(null) }
    fun edit(profile: Profile, defaultName: String = profileName(context, profile)) {
        rename = profile
        originalName = defaultName
    }
    Column(Modifier.widthIn(max = 700.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.profiles), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        PanelCard {
            Text(profileName(context, draft), style = MaterialTheme.typography.titleLarge)
            Primary(stringResource(R.string.save), { edit(draft) })
            OutlinedButton(onClick = { edit(draft.copy(id = UUID.randomUUID().toString(), favorite = false)) }) {
                Text(stringResource(R.string.save_copy))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { edit(Profile(), "") }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.new_profile)) }
            OutlinedButton(onClick = onImport, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.import_profile)) }
        }
        val favorites = profiles.filter { it.favorite }
        val custom = profiles.filter { entry -> templates.none { it.id == entry.id } }
        val groups = listOf(
            R.string.favorites to favorites,
            R.string.templates to templates.map { template -> profiles.firstOrNull { it.id == template.id } ?: template },
            R.string.my_profiles to custom
        )
        groups.forEach { (title, items) ->
            if (items.isNotEmpty()) {
                Section(stringResource(title))
                PanelCard {
                    items.forEach { profile ->
                        var menu by remember(title, profile.id) { mutableStateOf(false) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                SettingRow(profileName(context, profile), duration(profile.totalSeconds() * SECOND)) { onSelect(profile) }
                            }
                            Box {
                                IconButton(onClick = { menu = true }) {
                                    Icon(Icons.Outlined.MoreVert, stringResource(R.string.options))
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem({ Text(stringResource(R.string.duplicate)) }, onClick = {
                                        menu = false
                                        edit(profile.copy(id = UUID.randomUUID().toString(), favorite = false),
                                            "${profileName(context, profile)} · ${context.getString(R.string.copy_suffix)}")
                                    })
                                    DropdownMenuItem({ Text(stringResource(R.string.favorite)) }, onClick = { menu = false; onFavorite(profile) })
                                    DropdownMenuItem({ Text(stringResource(R.string.export_profile)) }, onClick = {
                                        menu = false
                                        onExport(if (profile.id == draft.id) draft else profile)
                                    })
                                    val template = templates.firstOrNull { it.id == profile.id }
                                    if (template != null) DropdownMenuItem({ Text(stringResource(R.string.restore)) },
                                        onClick = { menu = false; onRestore(template) })
                                    else DropdownMenuItem({ Text(stringResource(R.string.delete)) },
                                        onClick = { menu = false; deleting = profile })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    rename?.let { profile ->
        AlertDialog(onDismissRequest = { rename = null }, title = { Text(stringResource(R.string.edit_name)) }, text = {
            OutlinedTextField(originalName, { if (it.length <= 80) originalName = it }, singleLine = true)
        }, confirmButton = {
            TextButton(onClick = { rename = null; onSave(profile.copy(name = originalName.trim())) },
                enabled = originalName.isNotBlank()) { Text(stringResource(R.string.save)) }
        }, dismissButton = {
            TextButton(onClick = { rename = null }) { Text(stringResource(R.string.cancel)) }
        })
    }
    deleting?.let { profile ->
        Confirm(stringResource(R.string.delete_confirm), stringResource(R.string.delete), { deleting = null }) { onDelete(profile) }
    }
}
