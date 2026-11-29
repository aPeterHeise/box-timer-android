package de.boxtimer.training

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
fun TrainingScreen(view: SessionView, leave: () -> Unit, command: (String) -> Unit, start: (Int) -> Unit) {
    val context = LocalContext.current
    val profile = view.profile ?: return
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(view.running, view.deadline, view.cueUntil) {
        now = SystemClock.elapsedRealtime()
        while (view.running) {
            delay(80)
            now = SystemClock.elapsedRealtime()
        }
    }
    var confirm by remember { mutableStateOf(false) }
    val phase = view.phase
    val accent = when (view.status) {
        Status.WORK -> Lime
        Status.REST -> Sky
        Status.PREPARING, Status.RESUMING -> Gold
        Status.INTERRUPTED, Status.CANCELLED -> MaterialTheme.colorScheme.error
        else -> Orange
    }
    val finished = !view.controllable && view.summary != null
    val gate = view.status == Status.PAUSED || view.status == Status.INTERRUPTED && !finished
    val action = @Composable {
        when {
            finished -> {
                Primary(stringResource(R.string.repeat_training), { start(-1) })
                val previous = view.summary
                if (view.status == Status.INTERRUPTED && previous.begun.isNotEmpty()) {
                    OutlinedButton(onClick = { start(previous.round) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.restart_round))
                    }
                }
                TextButton(onClick = leave, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.dismiss))
                }
            }
            gate -> {
                if (view.reason != Interruption.TIMING || view.frozenRemaining > 0) {
                    Primary(stringResource(R.string.resume), { command(TimerService.RESUME) })
                }
                if (phase?.type == PhaseType.WORK) OutlinedButton(onClick = { command(TimerService.RESTART) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.restart_round)) }
                OutlinedButton(onClick = { command(TimerService.NEXT) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.next_phase))
                }
                TextButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.end_training))
                }
            }
            view.running -> PauseControl(profile.holdToPause, pause = { command(TimerService.PAUSE) })
            view.status == Status.LOADING -> {
                CircularProgressIndicator(Modifier.size(28.dp))
                TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.cancel)) }
            }
        }
    }
    val reading = @Composable {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()) {
            Text(phaseName(context, view.status), color = accent,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (phase != null && phase.type != PhaseType.PREPARING) {
                Text(stringResource(R.string.round_counter, phase.round + 1, profile.count),
                    color = Chalk, style = MaterialTheme.typography.titleMedium)
            }
            if (phase?.type == PhaseType.WORK && phase.label.isNotBlank()) Text(phase.label, color = Muted)
            val clockVisible = view.status != Status.WORK || profile.showClock
            if (phase != null && clockVisible) {
                if (view.running || gate) {
                    ClockDial(view, now, accent)
                }
            } else if (phase?.type == PhaseType.WORK) {
                Spacer(Modifier.height(40.dp))
            }
            if (view.status == Status.REST && phase != null) {
                Text(if (phase.round + 1 >= profile.count) stringResource(R.string.next_finish)
                    else stringResource(R.string.next_round, phase.round + 2, profile.count),
                    color = Chalk, textAlign = TextAlign.Center)
                if (phase.round + 1 < profile.count) {
                    val next = profile.round(phase.round + 1)
                    Text(listOf(next.label, duration(next.work * SECOND)).filter { it.isNotBlank() }.joinToString(" · "), color = Muted)
                }
            }
            if (view.running && (profile.showClock || view.status != Status.WORK)) {
                Text(stringResource(R.string.total_remaining, duration(view.totalRemaining(now))), color = Muted)
            }
            if (view.status == Status.WORK && profile.round(phase?.round ?: 0).reaction) {
                val cue = view.cue?.takeIf { now < view.cueUntil }
                Text(cue?.label?.ifBlank { stringResource(R.string.cue_default) } ?: profileName(context, profile),
                    color = if (cue != null) Orange else Muted, style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center, modifier = Modifier.heightIn(min = 30.dp))
            }
            view.reason?.let {
                Text(stringResource(when (it) {
                    Interruption.AUDIO -> R.string.audio_error
                    Interruption.ROUTE -> R.string.reason_route
                    Interruption.TIMING -> R.string.reason_timing
                    Interruption.PROCESS -> R.string.reason_process
                }), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error)
            }
            if (view.running && view.mediaMuted && profile.sounds && profile.volume > 0) {
                Text(stringResource(R.string.muted), color = Gold, textAlign = TextAlign.Center)
            }
            view.summary?.let { summary -> ResultDetails(summary) }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp)) {
        val wide = maxWidth > maxHeight * 1.25f && maxWidth >= 510.dp
        if (wide) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.weight(1.35f).verticalScroll(rememberScrollState())) { reading() }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) { action() }
            }
        } else {
            Column(Modifier.widthIn(max = 620.dp).fillMaxSize().align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center) { reading() }
                Column(Modifier.fillMaxWidth().heightIn(max = this@BoxWithConstraints.maxHeight * 0.48f)
                    .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) { action() }
            }
        }
    }
    if (confirm) Confirm(stringResource(R.string.end_confirm), stringResource(R.string.end_training), { confirm = false }) {
        command(TimerService.CANCEL)
    }
}

@Composable
private fun ClockDial(view: SessionView, now: Long, accent: Color) {
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 320.dp), contentAlignment = Alignment.Center) {
        val dial = minOf(maxWidth, maxHeight, 320.dp)
        val numericWidth = dial.value
        val fontScale = LocalDensity.current.fontScale
        val remaining = view.remaining(now)
        val size = (numericWidth / 3.15f / fontScale).coerceIn(34f, 120f).sp
        val progress = if (view.status == Status.RESUMING) 1f
            else (remaining.toFloat() / (view.phase?.length ?: 1).coerceAtLeast(1)).coerceIn(0f, 1f)
        val backing = MaterialTheme.colorScheme.outlineVariant
        val isWarning = view.status == Status.WORK && view.phase?.let {
            val warning = view.profile?.round(it.round)?.warning ?: 0
            warning > 0 && remaining <= warning * SECOND
        } == true
        val color = if (isWarning) Gold else accent
        Box(Modifier.size(dial).padding(4.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 5.dp.toPx()
                val inset = stroke * 2
                val diameter = this.size.minDimension - inset * 2
                val bounds = Size(diameter, diameter)
                val point = Offset((this.size.width - diameter) / 2, (this.size.height - diameter) / 2)
                drawArc(backing, 141f, 258f, false, point, bounds, style = Stroke(stroke, cap = StrokeCap.Round))
                if (progress > 0f) drawArc(color, 141f, 258f * progress, false, point, bounds,
                    style = Stroke(stroke, cap = StrokeCap.Round))
            }
            if (view.running && remaining <= 0) {
                Text("—", style = TextStyle(fontSize = size, fontWeight = FontWeight.Bold), color = color)
            } else {
                Text(duration(remaining), maxLines = 1, color = color, textAlign = TextAlign.Center,
                    style = TextStyle(fontSize = size, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
                        letterSpacing = (-2).sp, fontFeatureSettings = "tnum"))
            }
        }
    }
}

@Composable
private fun PauseControl(hold: Boolean, pause: () -> Unit) {
    if (!hold) {
        Primary(stringResource(R.string.pause), pause, Modifier.heightIn(min = 88.dp))
        return
    }
    val action by rememberUpdatedState(pause)
    var progress by remember { mutableFloatStateOf(0f) }
    val label = stringResource(R.string.hold_to_pause)
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxWidth().heightIn(min = 88.dp).clip(RoundedCornerShape(20.dp)).background(Panel)
        .semantics(mergeDescendants = true) {
            role = Role.Button
            onClick(label) { action(); true }
        }.onKeyEvent {
            if (it.type == KeyEventType.KeyUp && it.key in setOf(Key.Enter, Key.Spacebar, Key.DirectionCenter)) {
                action()
                true
            } else false
        }.focusable().pointerInput(Unit) {
            detectTapGestures(onPress = {
                val job = scope.launch {
                    val start = SystemClock.elapsedRealtime()
                    while (progress < 1f) {
                        progress = ((SystemClock.elapsedRealtime() - start) / 1000f).coerceAtMost(1f)
                        if (progress < 1f) delay(16)
                    }
                    action()
                }
                try {
                    tryAwaitRelease()
                } finally {
                    job.cancel()
                    progress = 0f
                }
            })
        }, contentAlignment = Alignment.Center) {
        if (progress > 0) Box(Modifier.matchParentSize().padding(4.dp)) {
            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().clip(RoundedCornerShape(16.dp)).background(Orange.copy(alpha = 0.4f)))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(12.dp)) {
            Icon(Icons.Outlined.Pause, null, tint = Orange)
            Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
fun ResultDetails(result: Result) {
    PanelCard {
        Text(stringResource(R.string.round_stats, result.completed.size, result.begun.size, result.skipped.size),
            style = MaterialTheme.typography.titleMedium)
        Stat(stringResource(R.string.work_elapsed), duration(result.workMs))
        Stat(stringResource(R.string.elapsed), duration(result.elapsedMs))
        Stat(stringResource(R.string.cue_count), result.cues.toString())
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f), color = Muted)
        Text(value, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun HistoryScreen(store: Store, back: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(store.historyEnabled) }
    var results by remember { mutableStateOf(emptyList<Result>()) }
    var clear by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(store) { results = withContext(Dispatchers.IO) { store.history() } }
    Page(stringResource(R.string.history), back) {
        Toggle(stringResource(R.string.history_enable), enabled, { store.historyEnabled = it; enabled = it })
        if (results.isEmpty()) Text(stringResource(R.string.history_empty), color = Muted)
        results.forEach { result ->
            Section(profileName(context, result.profile))
            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(result.startedAt)) +
                " · " + phaseName(context, result.status), color = Muted)
            ResultDetails(result)
        }
        if (results.isNotEmpty()) OutlinedButton(onClick = { clear = true }) { Text(stringResource(R.string.history_clear)) }
    }
    if (clear) Confirm(stringResource(R.string.clear_confirm), stringResource(R.string.history_clear), { clear = false }) {
        scope.launch {
            withContext(Dispatchers.IO) { store.clearHistory() }
            results = emptyList()
        }
    }
}
