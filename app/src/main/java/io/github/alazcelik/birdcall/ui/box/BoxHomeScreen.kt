package io.github.alazcelik.birdcall.ui.box

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.box.BoxConn
import io.github.alazcelik.birdcall.box.BoxEvent
import io.github.alazcelik.birdcall.box.BoxLink
import io.github.alazcelik.birdcall.box.BoxRepository
import io.github.alazcelik.birdcall.box.BoxState
import io.github.alazcelik.birdcall.box.BoxStatus
import io.github.alazcelik.birdcall.box.BoxSettings
import io.github.alazcelik.birdcall.box.DaySummary
import io.github.alazcelik.birdcall.box.TodayCounts
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.SectionHeader
import io.github.alazcelik.birdcall.ui.theme.SpectrogramBackground
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import kotlinx.coroutines.delay
import java.time.LocalDate

/** The Box tab: the connect screen until a box is known, then its dashboard. */
@Composable
fun BoxHomeScreen(
    onOpenCaptures: () -> Unit,
    onOpenCapture: (Long) -> Unit,
    onOpenReport: () -> Unit,
    onConnectOther: () -> Unit,
) {
    val repo = LocalContext.current.container.box
    val state by repo.state.collectAsStateWithLifecycle()
    if (state.remembered == null && !state.connected) {
        BoxConnectScreen(onBack = null, onConnected = {})
    } else {
        BoxDashboard(state, repo, onOpenCaptures, onOpenCapture, onOpenReport, onConnectOther)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BoxDashboard(
    state: BoxState,
    repo: BoxRepository,
    onOpenCaptures: () -> Unit,
    onOpenCapture: (Long) -> Unit,
    onOpenReport: () -> Unit,
    onConnectOther: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var codeFor by remember { mutableStateOf(false) }
    val name = state.info?.name ?: state.remembered?.name ?: "BirdBox"
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(15_000); value = System.currentTimeMillis() } }

    // A wrong remembered code: ask again.
    LaunchedEffect(state.conn) { if ((state.conn as? BoxConn.Failed)?.wrongCode == true) codeFor = true }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        ConnectionLine(state)
                    }
                },
                actions = {
                    IconButton(onClick = { settings = true }, enabled = state.connected && state.status != null) { Icon(Icons.Outlined.Tune, "Box settings") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (state.connected) {
                            DropdownMenuItem(text = { Text("Sync now") }, leadingIcon = { Icon(Icons.Outlined.Sync, null) }, onClick = { menu = false; repo.syncNow() })
                            DropdownMenuItem(text = { Text("Disconnect") }, leadingIcon = { Icon(Icons.Outlined.LinkOff, null) }, onClick = { menu = false; repo.disconnect() })
                        }
                        DropdownMenuItem(text = { Text("Connect another box") }, leadingIcon = { Icon(Icons.Outlined.Add, null) }, onClick = { menu = false; onConnectOther() })
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Forget this box") }, leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null) }, onClick = { menu = false; confirmForget = true })
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        val status = state.status.takeIf { state.connected }
        val today = status?.today ?: remember(state.events) { todayFromCache(state.events) }
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 32.dp)) {
            item {
                if (status != null) LiveCard(status, state.link, onPause = { repo.setPaused(!status.paused) })
                else OfflineCard(state, now, onConnect = { repo.reconnect() })
            }
            if (status != null) {
                if (!status.powerOk || status.powerWarning) item {
                    Warning(
                        Icons.Outlined.BatteryAlert,
                        if (!status.powerOk) "Power too weak right now" else "The power bank dipped",
                        "The Pi saw under-voltage${if (status.powerOk) " since it started" else ""}. Recordings can stop or the SD card can be damaged. " +
                            "Use a power bank that gives 5 V 3 A (15 W) and a short, thick USB-C cable.",
                    )
                }
                if (!status.micOk) item {
                    Warning(Icons.Outlined.MicOff, "Microphone not found", "Check that the DJI receiver is plugged into the box's USB port and switched on.")
                }
                item { Vitals(status, state) }
            }
            item { SectionHeader(if (status != null) "Today" else "Today, saved on this phone") }
            item { TodayTiles(today) }
            item {
                SectionHeader("Latest captures", action = {
                    if (state.events.isNotEmpty()) TextButton(onClick = onOpenCaptures) {
                        Text("All ${state.events.size}")
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(16.dp))
                    }
                })
            }
            if (state.events.isEmpty()) {
                item {
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Outlined.GraphicEq, null, tint = MaterialTheme.colorScheme.outline)
                            Spacer(Modifier.height(8.dp))
                            Text(if (state.syncing) "Copying captures…" else "No captures yet", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Every animal the box hears appears here, with a spectrogram and a short clip.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                item {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier.bleed(16.dp),
                    ) {
                        items(state.events.take(10), key = { it.id }) { e ->
                            CaptureCard(
                                e, state.connected, onClick = { onOpenCapture(e.id) },
                                fresh = isFresh(state, e.id, now), modifier = Modifier.width(176.dp),
                            )
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
            item { ReportLink(state.events, onOpenReport) }
        }
    }

    if (settings) state.status?.let { st -> BoxSettingsSheet(st.settings, repo, onDismiss = { settings = false }) }
    if (codeFor) state.remembered?.let { r ->
        CodeDialog(
            boxName = r.name, initial = "", conn = state.conn,
            onDismiss = { codeFor = false; repo.clearFailure() },
            onConnect = { code -> repo.connect(io.github.alazcelik.birdcall.box.BoxTarget(r.link, r.address, r.name, r.port), code) },
        )
        LaunchedEffect(state.conn) { if (state.connected) codeFor = false }
    }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget this box?") },
            text = { Text("The phone disconnects and deletes the ${state.events.size} captures copied from it. Captures stay on the box itself.") },
            confirmButton = { TextButton(onClick = { confirmForget = false; repo.forget() }) { Text("Forget", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
        )
    }
}

internal fun isFresh(state: BoxState, id: Long, now: Long): Boolean = state.fresh[id]?.let { now - it < 5 * 60_000 } == true

private fun todayFromCache(events: List<BoxEvent>): TodayCounts {
    val s = DaySummary.fromEvents(events, LocalDate.now())
    return TodayCounts(
        captures = s.captures + s.unknown + s.threats,
        species = s.species.size,
        threatened = s.species.count { it.iucn.isThreatened },
        unknown = s.unknown,
    )
}

@Composable
private fun ConnectionLine(state: BoxState) {
    val (color, text) = when (val c = state.conn) {
        BoxConn.Connected -> MaterialTheme.colorScheme.primary to ("Connected · ${state.link}" + if (state.syncing) " · syncing" else "")
        is BoxConn.Connecting -> MaterialTheme.colorScheme.secondary to "Connecting…"
        is BoxConn.Lost -> MaterialTheme.colorScheme.error to "Connection lost"
        is BoxConn.Failed -> MaterialTheme.colorScheme.error to "Not connected"
        BoxConn.Offline -> MaterialTheme.colorScheme.onSurfaceVariant to "Not connected"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(8.dp)) { drawCircle(color) }
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** Dark hero card while connected: recording state, uptime, mic and live level. */
@Composable
private fun LiveCard(s: BoxStatus, link: String, onPause: () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = SpectrogramBackground, contentColor = Color.White, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val recording = s.recording && !s.paused
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PulseDot(if (recording) RecordRed else PausedAmber, pulsing = recording)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when { s.paused -> "Paused"; s.recording -> "Recording"; else -> "Not recording" },
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                    Text(
                        "Up ${BoxFmt.uptime(s.uptimeS)} · ${s.totalCaptures} captures in total",
                        style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f),
                    )
                }
                Surface(shape = RoundedCornerShape(50), color = Color.White.copy(alpha = 0.10f)) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (link == "Wi-Fi") Icons.Outlined.Wifi else Icons.Outlined.Bluetooth, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(link, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    if (s.micOk) s.micName.ifBlank { "Microphone" } else "No microphone",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (s.micOk) Color.White.copy(alpha = 0.8f) else RecordRed,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    s.levelDb?.let { "%.0f dB".format(it) } ?: "–",
                    style = MaterialTheme.typography.labelMedium.merge(TabularNumbers), color = Color.White.copy(alpha = 0.8f),
                )
            }
            Spacer(Modifier.height(6.dp))
            LevelMeter(if (s.paused) null else s.levelDb, Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            FilledTonalButton(
                onClick = onPause,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color.White.copy(alpha = 0.12f), contentColor = Color.White),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(if (s.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (s.paused) "Resume recording" else "Pause recording")
            }
        }
    }
}

@Composable
private fun OfflineCard(state: BoxState, now: Long, onConnect: () -> Unit) {
    val r = state.remembered
    Surface(shape = RoundedCornerShape(20.dp), color = SpectrogramBackground, contentColor = Color.White, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = Color.White.copy(alpha = 0.10f), modifier = Modifier.size(40.dp)) {
                    Icon(if (r?.link == BoxLink.WIFI) Icons.Outlined.Wifi else Icons.Outlined.Bluetooth, null, Modifier.padding(9.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when (state.conn) { is BoxConn.Connecting -> "Connecting…"; is BoxConn.Lost -> "Connection lost"; else -> "Not connected" },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        r?.lastSyncMs?.takeIf { it > 0 }?.let { "Last synced ${Fmt.ago(it, now)}" } ?: "Not synced yet",
                        style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f),
                    )
                }
            }
            val msg = when (val c = state.conn) {
                is BoxConn.Failed -> c.message
                is BoxConn.Lost -> c.message
                is BoxConn.Connecting -> c.step
                else -> "${state.events.size} captures are saved on this phone and can be browsed without the box."
            }
            Spacer(Modifier.height(12.dp))
            Text(
                msg, style = MaterialTheme.typography.bodyMedium,
                color = if (state.conn is BoxConn.Failed || state.conn is BoxConn.Lost) Color(0xFFFFB4AB) else Color.White.copy(alpha = 0.8f),
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onConnect, enabled = state.conn !is BoxConn.Connecting, modifier = Modifier.fillMaxWidth()) {
                if (state.conn is BoxConn.Connecting) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(10.dp))
                    Text("Connecting")
                } else Text(if (state.conn is BoxConn.Lost) "Reconnect" else "Connect")
            }
        }
    }
}

@Composable
private fun Warning(icon: ImageVector, title: String, body: String) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(Modifier.padding(14.dp)) {
            Icon(icon, null)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(body, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Clock, position, storage and temperature in one strip. */
@Composable
private fun Vitals(s: BoxStatus, state: BoxState) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(Modifier.height(IntrinsicSize.Min).padding(vertical = 12.dp)) {
            val warn = MaterialTheme.colorScheme.error
            Vital(Icons.Outlined.Schedule, if (s.timeOk) "Synced" else "Not set", "Clock", Modifier.weight(1f), if (s.timeOk) null else warn)
            VDivider()
            Vital(
                Icons.Outlined.MyLocation, if (s.latitude != null) (if (s.locationSource == "phone") "From phone" else "Set") else "Unknown",
                "Position", Modifier.weight(1f), if (s.latitude == null) MaterialTheme.colorScheme.secondary else null,
            )
            VDivider()
            Vital(Icons.Outlined.SdStorage, s.diskFreeMb?.let { BoxFmt.disk(it) } ?: "–", "Free", Modifier.weight(1f), if ((s.diskFreeMb ?: Long.MAX_VALUE) < 1024) warn else null)
            VDivider()
            Vital(Icons.Outlined.Thermostat, s.cpuTempC?.let { "%.0f °C".format(it) } ?: "–", "CPU", Modifier.weight(1f), if ((s.cpuTempC ?: 0f) >= 75f) warn else null)
        }
    }
}

@Composable
private fun VDivider() = VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))

@Composable
private fun Vital(icon: ImageVector, value: String, label: String, modifier: Modifier, tint: Color? = null) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint ?: MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(6.dp))
        Text(value, style = MaterialTheme.typography.labelLarge.merge(TabularNumbers), color = tint ?: MaterialTheme.colorScheme.onSurface, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TodayTiles(t: TodayCounts) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CountTile("Captures", t.captures.toString(), Modifier.weight(1f))
        CountTile("Species", t.species.toString(), Modifier.weight(1f))
        CountTile("Threatened", t.threatened.toString(), Modifier.weight(1f), if (t.threatened > 0) MaterialTheme.colorScheme.error else null)
        CountTile("Unknown", t.unknown.toString(), Modifier.weight(1f))
    }
}

/** Entry to the day report, with a tiny chart of today's activity. */
@Composable
private fun ReportLink(events: List<BoxEvent>, onClick: () -> Unit) {
    val hours = remember(events) { DaySummary.fromEvents(events, LocalDate.now()).hourTotals }
    val bar = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surfaceContainerHighest
    Surface(onClick = onClick, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Outlined.Insights, null, Modifier.padding(9.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Day report", style = MaterialTheme.typography.titleSmall)
                Text("Who was heard, and when", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val max = (hours.maxOrNull() ?: 0).coerceAtLeast(1)
            Canvas(Modifier.size(width = 84.dp, height = 28.dp)) {
                val gap = 1.dp.toPx()
                val w = (size.width - gap * 23) / 24
                hours.forEachIndexed { h, v ->
                    val hh = if (v == 0) 2.dp.toPx() else size.height * (0.15f + 0.85f * v / max)
                    drawRoundRect(if (v == 0) empty else bar, Offset(h * (w + gap), size.height - hh), Size(w, hh), CornerRadius(1.dp.toPx()))
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun BoxSettingsSheet(s: BoxSettings, repo: BoxRepository, onDismiss: () -> Unit) {
    var threshold by remember { mutableFloatStateOf(s.threshold) }
    var unknown by remember { mutableStateOf(s.unknownSounds) }
    var watch by remember { mutableStateOf(s.watchList) }
    var adding by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
            Text("Box settings", style = MaterialTheme.typography.titleLarge)
            Text("Saved on the box and kept after a restart.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Minimum confidence", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(Fmt.percent(threshold), style = MaterialTheme.typography.titleSmall.merge(TabularNumbers), color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = threshold, onValueChange = { threshold = it }, valueRange = 0.1f..0.95f,
                onValueChangeFinished = { repo.updateSettings(threshold = threshold) },
            )
            Text(
                "Lower catches quieter and farther animals but makes more mistakes.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Keep unknown sounds", style = MaterialTheme.typography.titleSmall)
                    Text("Save loud sounds the box can't name, to check later.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = unknown, onCheckedChange = { unknown = it; repo.updateSettings(unknownSounds = it) })
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text("Watch list", style = MaterialTheme.typography.titleSmall)
            Text("The phone alerts you when the box hears one of these.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                watch.forEach { w ->
                    InputChip(
                        selected = false,
                        onClick = { watch = watch - w; repo.updateSettings(watchList = watch) },
                        label = { Text(w, fontStyle = FontStyle.Italic) },
                        trailingIcon = { Icon(Icons.Outlined.Close, "Remove $w", Modifier.size(16.dp)) },
                    )
                }
            }
            if (watch.isNotEmpty()) {
                TextButton(onClick = { watch = emptyList(); repo.updateSettings(watchList = emptyList()) }) { Text("Clear watch list") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = adding, onValueChange = { adding = it },
                    label = { Text("Scientific name") }, placeholder = { Text("Canis lupus") },
                    singleLine = true, modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = {
                        val n = adding.trim().replaceFirstChar { it.uppercase() }
                        if (n.isNotEmpty() && n !in watch) { watch = watch + n; repo.updateSettings(watchList = watch) }
                        adding = ""
                    },
                    enabled = adding.isNotBlank(),
                ) { Text("Add") }
            }
        }
    }
}

