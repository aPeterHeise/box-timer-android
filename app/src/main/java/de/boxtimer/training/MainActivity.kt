package de.boxtimer.training

import android.Manifest
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val store get() = (application as BoxApplication).store
    private lateinit var preview: SoundPreview
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        volumeControlStream = AudioManager.STREAM_MUSIC
        preview = SoundPreview(this, store)
        setContent { BoxTheme { App(store, preview) { keep ->
            if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } } }
    }
    override fun onStop() {
        preview.stop()
        super.onStop()
    }
    override fun onDestroy() {
        preview.close()
        super.onDestroy()
    }
}

private enum class Screen { TIMER, PROFILES, SETTINGS, ADVANCED, SOUNDS, CHECK, HISTORY, ROUNDS, ROUND }

@Composable
private fun App(store: Store, preview: SoundPreview, keepAwake: (Boolean) -> Unit) {
    val context = checkNotNull(LocalActivity.current as? MainActivity)
    val session by TimerService.session.collectAsStateWithLifecycle()
    var recovered by remember { mutableStateOf<Result?>(null) }
    var recoveryDismissed by rememberSaveable { mutableStateOf(false) }
    var profiles by remember { mutableStateOf(emptyList<Profile>()) }
    var draft by remember {
        val id = store.selectedId
        mutableStateOf(store.draft(id) ?: presets().firstOrNull { it.id == id } ?: presets().first())
    }
    var screen by rememberSaveable { mutableStateOf(Screen.TIMER) }
    var editRound by rememberSaveable { mutableIntStateOf(0) }
    var launchProfile by remember { mutableStateOf<Profile?>(null) }
    var noCueRound by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun report(resource: Int) { scope.launch { snack.showSnackbar(context.getString(resource)) } }
    fun open(next: Screen) { preview.reset(); screen = next }
    fun change(profile: Profile) {
        draft = profile
        store.saveDraft(profile)
    }
    fun select(profile: Profile) {
        change(store.draft(profile.id) ?: profile)
        store.select(profile.id)
    }
    fun back() {
        open(when (screen) {
            Screen.ROUND -> Screen.ROUNDS
            Screen.ROUNDS -> Screen.ADVANCED
            Screen.SOUNDS -> Screen.SETTINGS
            else -> Screen.TIMER
        })
    }
    fun start(profile: Profile, round: Int = -1) {
        preview.stop()
        recoveryDismissed = true
        recovered = null
        open(Screen.TIMER)
        runCatching { TimerService.start(context, profile, round) }.onFailure {
            error = context.getString(R.string.reason_process)
        }
    }
    fun requestStart(profile: Profile) {
        profile.validate()?.let { error = explain(context, it); return }
        val cannotFit = (0 until profile.count).firstOrNull { !Planner.canFit(profile, profile.round(it)) }
        if (cannotFit != null) {
            launchProfile = profile
            noCueRound = cannotFit
        } else if (!profile.sounds || profile.volume == 0 ||
            context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        ) {
            launchProfile = profile
        } else start(profile)
    }
    LaunchedEffect(store) {
        val data = withContext(Dispatchers.IO) { store.profiles() to store.recover() }
        profiles = data.first
        if (!recoveryDismissed && session.status == Status.IDLE) recovered = data.second
    }
    LaunchedEffect(session.status, session.profile?.keepAwake) {
        keepAwake(session.running && session.profile?.keepAwake == true)
    }
    DisposableEffect(Unit) { onDispose { keepAwake(false) } }
    LaunchedEffect(screen) {
        if (screen == Screen.PROFILES) profiles = withContext(Dispatchers.IO) { store.profiles() }
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) report(R.string.permission_limited)
    }
    var export by remember { mutableStateOf<Profile?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val profile = export
        export = null
        if (uri != null && profile != null) context.lifecycleScope.launch {
            if (withContext(Dispatchers.IO) { runCatching { store.export(profile, uri) } }.isFailure) {
                error = context.getString(R.string.write_failed)
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) context.lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { store.import(uri) } }
                .onSuccess { profile ->
                    profiles = withContext(Dispatchers.IO) { store.profiles() }
                    select(profile)
                    report(R.string.profile_imported)
                }.onFailure { error = context.getString(R.string.archive_bad) }
        }
    }
    val persist: (Profile) -> Unit = persist@{ profile ->
        profile.validate()?.let { error = explain(context, it); return@persist }
        context.lifecycleScope.launch {
            profiles = withContext(Dispatchers.IO) { store.save(profile); store.profiles() }
            select(profile)
            open(Screen.TIMER)
            report(R.string.profile_saved)
        }
    }

    val recovery = recovered
    val shown = if (session.status == Status.IDLE && recovery != null && !recoveryDismissed) {
        SessionView(Status.INTERRUPTED, profile = recovery.profile, reason = Interruption.PROCESS, summary = recovery)
    } else session
    if (shown.status != Status.IDLE) {
        val leave = {
            if (shown.controllable) context.moveTaskToBack(true)
            else {
                if (recovery != null && !recoveryDismissed) store.finish(recovery)
                recoveryDismissed = true
                recovered = null
                TimerService.dismiss()
            }
            Unit
        }
        BackHandler(onBack = leave)
        TrainingScreen(shown, leave, { command -> TimerService.action(context, command) }, { round ->
            shown.summary?.takeIf { it.status == Status.INTERRUPTED }?.let(store::finish)
            shown.profile?.let { start(it, round) }
        })
        return
    }

    BackHandler(enabled = screen != Screen.TIMER, onBack = ::back)
    when (screen) {
        Screen.TIMER, Screen.PROFILES, Screen.SETTINGS -> {
            Scaffold(snackbarHost = { SnackbarHost(snack) }, bottomBar = {
                NavigationBar(containerColor = Panel) {
                    listOf(
                        Triple(Screen.TIMER, R.string.timer, Icons.Outlined.Timer),
                        Triple(Screen.PROFILES, R.string.profiles, Icons.Outlined.FolderOpen),
                        Triple(Screen.SETTINGS, R.string.settings, Icons.Outlined.Settings)
                    ).forEach { (item, label, icon) ->
                        NavigationBarItem(selected = screen == item, onClick = { open(item) },
                            icon = { Icon(icon, null) }, label = { Text(stringResource(label)) },
                            colors = NavigationBarItemDefaults.colors(indicatorColor = Orange.copy(alpha = 0.20f),
                                selectedIconColor = Orange, selectedTextColor = Chalk))
                    }
                }
            }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                    contentAlignment = Alignment.TopCenter) {
                    when (screen) {
                        Screen.TIMER -> SetupScreen(draft, ::change, store.hasTestedRoute(currentRoute(context)?.fingerprint()), { requestStart(draft) },
                            { open(Screen.CHECK) }, { open(Screen.ADVANCED) }, { open(Screen.PROFILES) }, { open(Screen.HISTORY) })
                        Screen.PROFILES -> ProfilesScreen(
                            draft, profiles, onSelect = { select(it); open(Screen.TIMER) }, onSave = persist,
                            onImport = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
                            onExport = { profile ->
                                profile.validate()?.let { error = explain(context, it) } ?: run {
                                    export = profile
                                    exportLauncher.launch("box-timer-profile.zip")
                                }
                            },
                            onDelete = { profile ->
                                context.lifecycleScope.launch {
                                    profiles = withContext(Dispatchers.IO) { store.delete(profile.id); store.profiles() }
                                    if (profile.id == draft.id) select(presets().first())
                                }
                            },
                            onRestore = { template ->
                                context.lifecycleScope.launch {
                                    profiles = withContext(Dispatchers.IO) { store.delete(template.id); store.profiles() }
                                    select(template)
                                }
                            },
                            onFavorite = { item ->
                                val profile = if (item.id == draft.id) draft else item
                                profile.validate()?.let { error = explain(context, it) } ?: context.lifecycleScope.launch {
                                    val favorite = profile.copy(favorite = !profile.favorite)
                                    profiles = withContext(Dispatchers.IO) { store.save(favorite); store.profiles() }
                                    if (favorite.id == draft.id) change(favorite)
                                }
                            })
                        Screen.SETTINGS -> SettingsScreen(draft, ::change, { open(Screen.SOUNDS) }, { open(Screen.HISTORY) },
                            { if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) },
                            { runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } })
                        else -> Unit
                    }
                }
            }
        }
        Screen.ADVANCED -> AdvancedScreen(draft, ::change, ::back, { open(Screen.ROUNDS) }, store, preview)
        Screen.SOUNDS -> SoundsScreen(draft, ::change, ::back, preview)
        Screen.ROUNDS -> Page(stringResource(R.string.round_overrides), ::back) {
            Text(stringResource(R.string.individual_help), color = Muted)
            PanelCard {
                repeat(draft.count) { index ->
                    SettingRow(stringResource(R.string.round_option, index + 1),
                        if (index in draft.overrides) stringResource(R.string.customized) else duration(draft.defaults.work * SECOND)) {
                        editRound = index
                        open(Screen.ROUND)
                    }
                    if (index < draft.count - 1) HorizontalDivider()
                }
            }
        }
        Screen.ROUND -> if (editRound in 0 until draft.count) {
            Page(stringResource(R.string.round_option, editRound + 1), ::back) {
                if (editRound in draft.overrides) {
                    OutlinedButton(onClick = { change(draft.copy(overrides = draft.overrides - editRound)) }) {
                        Text(stringResource(R.string.inherits))
                    }
                }
                RoundEditor(draft.round(editRound), draft, { change(draft.copy(overrides = draft.overrides + (editRound to it))) }, store, preview)
            }
        }
        Screen.CHECK -> SoundcheckScreen(draft, store, preview, ::back)
        Screen.HISTORY -> HistoryScreen(store, ::back)
    }
    launchProfile?.let { profile ->
        val close = { launchProfile = null; noCueRound = null }
        Confirm(noCueRound?.let { stringResource(R.string.no_room, it + 1) }
            ?: stringResource(if (profile.sounds && profile.volume > 0) R.string.muted else R.string.silent),
            stringResource(R.string.no_room_continue), close, { start(profile) })
    }
    error?.let { message -> AlertDialog(onDismissRequest = { error = null }, text = { Text(message) },
        confirmButton = { TextButton({ error = null }) { Text(stringResource(R.string.close)) } }) }
}

@Composable
private fun SetupScreen(
    profile: Profile, change: (Profile) -> Unit, checked: Boolean, start: () -> Unit, check: () -> Unit,
    advanced: () -> Unit, choose: () -> Unit, history: () -> Unit
) {
    val context = LocalContext.current
    var trim by remember { mutableStateOf<Int?>(null) }
    Column(Modifier.widthIn(max = 620.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.box_logo), contentDescription = null,
                    modifier = Modifier.size(46.dp).clip(RoundedCornerShape(11.dp)))
                Spacer(Modifier.width(11.dp))
                Text("Box Timer", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = history) { Text(stringResource(R.string.history)) }
            }
            Surface(onClick = choose, modifier = Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(22.dp)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(profileName(context, profile), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.change_profile), color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(duration(profile.totalSeconds() * SECOND), color = Orange, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.estimated), color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            PanelCard {
                NumberSetting(stringResource(R.string.rounds), profile.count, 1..50, { count ->
                    if (profile.overrides.keys.any { it >= count }) trim = count else change(profile.copy(count = count))
                }, stepper = true)
                HorizontalDivider()
                NumberSetting(stringResource(R.string.work_time), profile.defaults.work, 15..1800,
                    { change(profile.copy(defaults = profile.defaults.copy(work = it))) }, time = true, stepper = true)
                HorizontalDivider()
                NumberSetting(stringResource(R.string.rest_time), profile.defaults.rest, 0..900,
                    { change(profile.copy(defaults = profile.defaults.copy(rest = it))) }, time = true, stepper = true)
                HorizontalDivider()
                NumberSetting(stringResource(R.string.prep_time), profile.prep, 0..600,
                    { change(profile.copy(prep = it)) }, time = true, stepper = true)
            }
            PanelCard {
                Toggle(stringResource(R.string.reaction), profile.defaults.reaction,
                    { change(profile.copy(defaults = profile.defaults.copy(reaction = it))) })
                if (profile.defaults.reaction) {
                    val round = profile.defaults
                    SettingRow(stringResource(R.string.distance), if (round.random) {
                        stringResource(R.string.random_range, round.interval.min, round.interval.max)
                    } else stringResource(R.string.fixed_range, round.fixedInterval), advanced)
                    Text(stringResource(if (profile.preset == "partner") R.string.ready_note else R.string.bag_note),
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (profile.validate() != null) Text(explain(context, profile.validate()!!), color = MaterialTheme.colorScheme.error)
            if (!checked) Text(stringResource(R.string.soundcheck_hint), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(check, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.soundcheck))
            }
            OutlinedButton(advanced, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.advanced))
            }
        }
        Primary(stringResource(R.string.start_training), start, Modifier.padding(top = 6.dp, bottom = 12.dp))
    }
    trim?.let { count ->
        Confirm(stringResource(R.string.overrides_trim), stringResource(R.string.save_changes), { trim = null }) {
            change(profile.copy(count = count, overrides = profile.overrides.filterKeys { it < count }))
        }
    }
}

@Composable
fun SoundcheckScreen(profile: Profile, store: Store, preview: SoundPreview, back: () -> Unit) {
    val context = LocalContext.current
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    var media by remember { mutableIntStateOf(0) }
    var route by remember { mutableStateOf(currentRoute(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            media = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val next = currentRoute(context)
            if (next?.id != route?.id) {
                store.confirmRoute(null)
                preview.reset()
            }
            route = next
            delay(300)
        }
    }
    Page(stringResource(R.string.soundcheck), back) {
        Text(stringResource(R.string.soundcheck_guide), color = Muted)
        PanelCard {
            Text(routeName(context, route?.type), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.media_level, media, profile.volume), color = Muted)
            if (media == 0) Text(stringResource(R.string.muted), color = Gold)
            if (!profile.sounds || profile.volume == 0) Text(stringResource(R.string.silent), color = Gold)
            if (preview.error) Text(stringResource(R.string.audio_error), color = MaterialTheme.colorScheme.error)
        }
        Primary(stringResource(if (preview.playing) R.string.soundcheck_stop else R.string.soundcheck_play),
            { if (preview.playing) preview.stop() else preview.check(profile) },
            enabled = preview.playing || profile.sounds && profile.volume > 0 && media > 0)
        if (preview.played && !preview.playing) {
            OutlinedButton(onClick = { store.confirmRoute(route?.fingerprint()); back() }) { Text(stringResource(R.string.soundcheck_confirm)) }
        }
    }
}
