package de.boxtimer.training

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

val Ink = Color(0xFF101216)
val Panel = Color(0xFF1B1F26)
val Chalk = Color(0xFFF6F3EC)
val Orange = Color(0xFFFF6B35)
val Muted = Color(0xFFB5BCC8)
val Lime = Color(0xFFC6F38C)
val Sky = Color(0xFF9AC7FF)
val Gold = Color(0xFFFFD07E)

private val colors = darkColorScheme(
    primary = Orange, onPrimary = Ink, secondary = Sky, onSecondary = Ink,
    background = Ink, onBackground = Chalk, surface = Panel, onSurface = Chalk,
    surfaceVariant = Color(0xFF262C36), onSurfaceVariant = Muted,
    outline = Color(0xFF7E8799), outlineVariant = Color(0xFF404956), error = Color(0xFFFFA9A0)
)
@Composable fun BoxTheme(content: @Composable () -> Unit) = MaterialTheme(colors, content = content)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = back) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.dismiss))
                }
            }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Ink))
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 700.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
fun PanelCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(22.dp), color = Panel, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable fun Section(text: String) {
    Text(text, color = Muted, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp))
}

@Composable
fun Primary(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = 64.dp),
        enabled = enabled, shape = RoundedCornerShape(18.dp)) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun Toggle(text: String, value: Boolean, change: (Boolean) -> Unit, help: String? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            help?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
        }
        Switch(checked = value, onCheckedChange = change,
            modifier = Modifier.semantics { contentDescription = text })
    }
}

@Composable
fun SettingRow(title: String, detail: String, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Color.Transparent, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Row(Modifier.padding(horizontal = 2.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(detail, color = Orange, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun NumberSetting(title: String, value: Int, range: IntRange, change: (Int) -> Unit,
    time: Boolean = false, suffix: String = "", stepper: Boolean = false
) {
    var editing by remember { mutableStateOf(false) }
    val formatted = if (time) duration(value * SECOND) else "$value$suffix"
    if (stepper) {
        val step = if (time) 5 else 1
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { SettingRow(title, formatted) { editing = true } }
            IconButton(onClick = { change((value - step).coerceAtLeast(range.first)) }, enabled = value > range.first) {
                Icon(Icons.Outlined.Remove, stringResource(R.string.lower, title))
            }
            IconButton(onClick = { change((value + step).coerceAtMost(range.last)) }, enabled = value < range.last) {
                Icon(Icons.Outlined.Add, stringResource(R.string.raise, title))
            }
        }
    } else SettingRow(title, formatted) { editing = true }
    if (editing) {
        var input by remember { mutableStateOf(if (time) formatted else value.toString()) }
        val pieces = input.trim().split(':')
        val candidate = when {
            pieces.size == 1 -> pieces[0].toIntOrNull()
            time && pieces.size == 2 -> {
                val minutes = pieces[0].toIntOrNull()
                val seconds = pieces[1].toIntOrNull()
                if (minutes != null && minutes in 0..600 && seconds != null && seconds in 0..59) minutes * 60 + seconds else null
            }
            else -> null
        }
        val valid = candidate != null && candidate in range
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(title) },
            text = {
                OutlinedTextField(value = input, onValueChange = { if (it.length <= 8) input = it },
                    singleLine = true, isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = if (time) KeyboardType.Text else KeyboardType.Number),
                    supportingText = { Text(if (time && valid) stringResource(R.string.minutes_seconds)
                        else stringResource(R.string.range_hint, range.first, range.last)) })
            },
            confirmButton = { TextButton(onClick = { candidate?.let(change); editing = false }, enabled = valid) {
                Text(stringResource(R.string.save_changes))
            } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
fun Confirm(title: String, action: String, close: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { TextButton(onClick = { close(); accept() }) { Text(action) } })
}
