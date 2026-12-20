package io.github.alazcelik.birdcall.ui.box

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothDisabled
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.box.BoxConn
import io.github.alazcelik.birdcall.box.BoxDiscovery
import io.github.alazcelik.birdcall.box.BoxLink
import io.github.alazcelik.birdcall.box.BoxTarget
import io.github.alazcelik.birdcall.box.FoundDevice
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.ui.components.SectionHeader
import io.github.alazcelik.birdcall.ui.components.SpectrogramColors
import io.github.alazcelik.birdcall.ui.theme.SpectrogramBackground
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Find a box over Bluetooth (or Wi-Fi) and pair with the code on its screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoxConnectScreen(onBack: (() -> Unit)?, onConnected: () -> Unit) {
    val ctx = LocalContext.current
    val repo = ctx.container.box
    val disc = repo.discovery
    val state by repo.state.collectAsStateWithLifecycle()
    val devices by disc.devices.collectAsStateWithLifecycle()
    val scanning by disc.scanning.collectAsStateWithLifecycle()

    var permitted by remember { mutableStateOf(BoxDiscovery.hasPermissions(ctx)) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var btOn by remember { mutableStateOf(disc.enabled) }
    var target by remember { mutableStateOf<BoxTarget?>(null) }

    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = BoxDiscovery.hasPermissions(ctx)
        denied = !permitted
        if (permitted && disc.enabled) disc.start()
    }
    val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        btOn = disc.enabled
        if (btOn && permitted) disc.start()
    }

    DisposableEffect(permitted, btOn) {
        if (permitted && btOn) disc.start()
        onDispose { disc.stop() }
    }
    // Once paired, leave this screen.
    var wasConnecting by remember { mutableStateOf(false) }
    LaunchedEffect(state.conn) {
        if (state.conn is BoxConn.Connecting) wasConnecting = true
        if (state.conn == BoxConn.Connected && wasConnecting) { target = null; onConnected() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (onBack != null) "Connect a box" else "Box") },
                navigationIcon = { if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        val boxes = devices.filter { it.isBox }
        val others = devices.filterNot { it.isBox }
        var showOthers by rememberSaveable { mutableStateOf(false) }
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 32.dp)) {
            item { Hero() }
            item { Steps() }
            item {
                SectionHeader("Nearby", action = {
                    if (scanning) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Searching…", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    } else if (permitted && btOn) {
                        TextButton(onClick = { disc.start() }) {
                            Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Scan again")
                        }
                    }
                })
            }
            when {
                !disc.supported && devices.isEmpty() -> item {
                    Notice(Icons.Outlined.BluetoothDisabled, "No Bluetooth on this phone", "You can still connect over Wi-Fi below.")
                }
                !permitted -> item {
                    Notice(
                        Icons.Outlined.Bluetooth, "Allow nearby devices",
                        if (denied) "Without this permission the app can't find or talk to the box over Bluetooth. You can allow it in the app's settings, or use Wi-Fi below."
                        else "The app looks for boxes nearby and connects to them over Bluetooth. It does not use this to find your location.",
                        action = if (denied) "Open settings" else "Allow",
                        onAction = {
                            if (denied) ctx.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
                            ) else askPermissions.launch(BoxDiscovery.permissions())
                        },
                    )
                }
                !btOn && devices.isEmpty() -> item {
                    Notice(
                        Icons.Outlined.BluetoothDisabled, "Bluetooth is off", "Turn it on to find the box.",
                        action = "Turn on",
                        onAction = { runCatching { enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } },
                    )
                }
                else -> {
                    if (boxes.isEmpty()) item {
                        Text(
                            if (scanning) "Looking for boxes… Keep the phone within a few metres of the box."
                            else if (others.isNotEmpty()) "No device named BirdBox. If your box uses the Pi's own name (its hostname), pick it below."
                            else "No box found. Check that it is switched on and its screen shows a code, then scan again.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    items(boxes, key = { it.address }) { d -> DeviceRow(d) { target = BoxTarget(BoxLink.BLUETOOTH, d.address, d.name) } }
                    if (others.isNotEmpty()) {
                        item {
                            TextButton(onClick = { showOthers = !showOthers }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text("Other devices (${others.size})")
                                Icon(if (showOthers || boxes.isEmpty()) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                            }
                        }
                        if (showOthers || boxes.isEmpty()) items(others, key = { it.address }) { d ->
                            DeviceRow(d) { target = BoxTarget(BoxLink.BLUETOOTH, d.address, d.name) }
                        }
                    }
                }
            }
            item { SectionHeader("Or over Wi-Fi") }
            item { WifiCard(onConnect = { host -> target = BoxTarget(BoxLink.WIFI, host, host) }) }
        }
    }

    target?.let { t ->
        val remembered = state.remembered?.takeIf { it.address == t.address }
        CodeDialog(
            boxName = t.name,
            initial = remembered?.code ?: "",
            conn = state.conn,
            onDismiss = { target = null; repo.clearFailure() },
            onConnect = { code -> repo.connect(t, code) },
        )
    }
}

@Composable
private fun Hero() {
    Surface(shape = RoundedCornerShape(20.dp), color = SpectrogramBackground, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Box {
            // A quiet "sound" motif along the bottom: rounded bars in the spectrogram colours.
            Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(52.dp)) {
                val n = 40
                val gap = 4.dp.toPx()
                val w = (size.width - gap * (n - 1)) / n
                for (i in 0 until n) {
                    val x = i.toFloat() / n
                    val env = (sin(x * PI * 3.2 + 0.6) * 0.5 + 0.5).toFloat() * (0.35f + 0.65f * abs(sin(x * PI).toFloat()))
                    val h = size.height * (0.12f + 0.88f * env)
                    val col = Color(SpectrogramColors.lut[(60 + (env * 170).toInt()).coerceAtMost(255)]).copy(alpha = 0.6f)
                    drawRoundRect(col, Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(w / 2))
                }
            }
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 72.dp)) {
                Surface(shape = CircleShape, color = Color.White.copy(alpha = 0.12f), contentColor = Color.White, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Outlined.Sensors, null, Modifier.padding(10.dp))
                }
                Spacer(Modifier.height(14.dp))
                Text("BirdBox", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Spacer(Modifier.height(4.dp))
                Text(
                    "A camera trap for sound. The box listens day and night and keeps every animal it hears. Connect to browse its captures.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.78f),
                )
            }
        }
    }
}

@Composable
private fun Steps() {
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(
            "Switch the box on. Its screen shows a 4-digit code.",
            "Pick it from the list below, or enter its address on Wi-Fi.",
            "Type the code. The phone remembers it for next time.",
        ).forEachIndexed { i, s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(24.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${i + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Spacer(Modifier.width(12.dp))
                Text(s, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun DeviceRow(d: FoundDevice, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (d.isBox) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent,
        border = if (d.isBox) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = CircleShape,
                color = if (d.isBox) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (d.isBox) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp),
            ) { Icon(if (d.isBox) Icons.Outlined.Sensors else Icons.Outlined.Bluetooth, null, Modifier.padding(9.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(d.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    listOfNotNull(if (d.bonded) "Paired" else null, d.address).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SignalBars(d.bars)
        }
    }
}

@Composable
private fun Notice(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, action: String? = null, onAction: () -> Unit = {}) {
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.padding(16.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (action != null) {
                    Spacer(Modifier.height(10.dp))
                    FilledTonalButton(onClick = onAction) { Text(action) }
                }
            }
        }
    }
}

@Composable
private fun WifiCard(onConnect: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var host by rememberSaveable { mutableStateOf("") }
    val valid = host.isNotBlank() && host.trim().none { it.isWhitespace() }
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column {
            Surface(onClick = { open = !open }, color = Color.Transparent) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Outlined.Wifi, null, Modifier.padding(9.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Connect over Wi-Fi", style = MaterialTheme.typography.titleSmall)
                        Text("When the phone and the box share a network", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            AnimatedVisibility(open) {
                Row(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = host, onValueChange = { host = it.trim() },
                        label = { Text("Box address") }, placeholder = { Text("192.168.1.50") },
                        supportingText = { Text("Shown on the box's screen") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { if (valid) onConnect(host.trim()) }),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    Button(onClick = { onConnect(host.trim()) }, enabled = valid, modifier = Modifier.padding(bottom = 18.dp)) { Text("Next") }
                }
            }
        }
    }
}

/** Four-digit code entry with large digit boxes. */
@Composable
internal fun CodeDialog(boxName: String, initial: String, conn: BoxConn, onDismiss: () -> Unit, onConnect: (String) -> Unit) {
    var code by remember { mutableStateOf(initial.filter { it.isDigit() }.take(4)) }
    val busy = conn is BoxConn.Connecting
    val failure = conn as? BoxConn.Failed
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.Sensors, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(12.dp))
                Text("Enter the code", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(6.dp))
                Text(
                    "It's on $boxName's screen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                val wrong = failure?.wrongCode == true
                BasicTextField(
                    value = code,
                    onValueChange = { v -> code = v.filter { it.isDigit() }.take(4) },
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (code.length == 4) onConnect(code) }),
                    textStyle = TextStyle(color = Color.Transparent),
                    modifier = Modifier.focusRequester(focus),
                    decorationBox = {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            repeat(4) { i ->
                                val ch = code.getOrNull(i)
                                val active = i == code.length && !busy
                                val stroke = when {
                                    wrong -> MaterialTheme.colorScheme.error
                                    active -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.outlineVariant
                                }
                                Box(
                                    Modifier.size(width = 52.dp, height = 62.dp)
                                        .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(12.dp))
                                        .border(if (active || wrong) 2.dp else 1.dp, stroke, RoundedCornerShape(12.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(ch?.toString() ?: "", fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    },
                )
                Spacer(Modifier.height(14.dp))
                Box(Modifier.heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                    when {
                        busy -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text((conn as BoxConn.Connecting).step, style = MaterialTheme.typography.bodyMedium)
                        }
                        failure != null -> Text(
                            failure.message, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { onConnect(code) }, enabled = code.length == 4 && !busy) { Text("Connect") }
                }
            }
        }
    }
}

