package io.github.alazcelik.birdcall.ui.box

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.box.BoxEvent
import io.github.alazcelik.birdcall.box.CaptureKind
import io.github.alazcelik.birdcall.box.Verdict
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.Iucn
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.ConfidenceBar
import io.github.alazcelik.birdcall.ui.components.IucnBadge
import io.github.alazcelik.birdcall.ui.components.Tag
import io.github.alazcelik.birdcall.ui.components.bg
import io.github.alazcelik.birdcall.ui.theme.SpectrogramBackground
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoxCaptureScreen(id: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val repo = ctx.container.box
    val state by repo.state.collectAsStateWithLifecycle()
    val e = state.events.firstOrNull { it.id == id }
    var clipFile by remember(id) { mutableStateOf(repo.cachedClip(id)) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                title = { Text("Capture") },
                actions = {
                    val f = clipFile
                    if (f != null && e != null) IconButton(onClick = { shareClip(ctx, f, e) }) { Icon(Icons.Outlined.Share, "Share sound clip") }
                },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        if (e == null) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Text(if (state.syncing) "Copying captures from the box…" else "This capture is not on the phone.")
            }
            return@Scaffold
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Player(e, state.connected, clipFile, onDownloaded = { clipFile = it }) }
            item { Header(e) }
            when {
                e.kind == CaptureKind.THREAT -> item {
                    Notice(
                        Icons.Outlined.WarningAmber, MaterialTheme.colorScheme.error,
                        "Gunshots and chainsaws near the box can mean poaching or illegal logging. Listen to the clip; if it sounds right, " +
                            "note the time and tell a teacher or the forest authorities.",
                    )
                }
                e.threatened -> item {
                    Notice(
                        Icons.Outlined.Shield, e.iucn.bg,
                        "${e.iucn.label} species on the IUCN Red List. Listen to the clip to confirm before reporting. " +
                            "Share exact locations only with conservation authorities.",
                    )
                }
            }
            if (e.kind == CaptureKind.SPECIES) item { SecondOpinion(e) }
            if (e.callType.isNotBlank()) item { CallType(e) }
            item { Facts(e, state.info?.name ?: state.remembered?.name ?: "BirdBox", state.status?.latitude, state.status?.longitude) }
        }
    }
}

/** Big spectrogram with play/pause; downloads the clip from the box first if needed. */
@Composable
private fun Player(e: BoxEvent, connected: Boolean, file: File?, onDownloaded: (File) -> Unit) {
    val ctx = LocalContext.current
    val repo = ctx.container.box
    val scope = rememberCoroutineScope()
    val bitmap = rememberThumb(e, connected)
    var downloading by remember { mutableStateOf(false) }
    var justDownloaded by remember { mutableStateOf(false) }
    var downloaded by remember { mutableFloatStateOf(0f) }
    var playing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    val player = remember(file) { file?.let { f -> runCatching { MediaPlayer().apply { setDataSource(f.path); prepare() } }.getOrNull() } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        player?.setOnCompletionListener { playing = false; progress = 0f }
        val observer = LifecycleEventObserver { _, ev -> if (ev == Lifecycle.Event.ON_STOP && playing) { player?.pause(); playing = false } }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); player?.release() }
    }
    LaunchedEffect(playing, player) {
        while (playing && player != null) {
            progress = player.currentPosition.toFloat() / player.duration.coerceAtLeast(1)
            delay(30)
        }
    }
    // Start playing as soon as a download finishes.
    LaunchedEffect(player) {
        if (player != null && justDownloaded) { justDownloaded = false; player.start(); playing = true }
    }
    fun play() {
        val p = player
        if (p != null) {
            if (playing) { p.pause(); playing = false } else { p.start(); playing = true }
            return
        }
        if (downloading) return
        downloading = true
        downloaded = 0f
        scope.launch {
            try {
                val f = repo.clip(e.id) { downloaded = it }
                justDownloaded = true
                onDownloaded(f)
            } catch (ex: Exception) {
                Toast.makeText(ctx, ex.message ?: "Could not download the clip", Toast.LENGTH_SHORT).show()
            } finally {
                downloading = false
            }
        }
    }

    val canPlay = e.clip && (file != null || connected)
    Surface(shape = RoundedCornerShape(16.dp), color = SpectrogramBackground, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().aspectRatio(2.1f)) {
            Spectro(bitmap, Modifier.matchParentSize(), e.clip)
            Canvas(Modifier.matchParentSize()) {
                if (playing || progress > 0f) {
                    val x = size.width * progress
                    drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                }
            }
            Column(Modifier.matchParentSize().padding(start = 6.dp, top = 4.dp, bottom = 4.dp), verticalArrangement = Arrangement.SpaceBetween) {
                listOf("12 kHz", "8", "4", "0").forEach {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.55f))
                }
            }
            Box(Modifier.align(Alignment.BottomStart).padding(12.dp).size(52.dp), contentAlignment = Alignment.Center) {
                if (downloading) {
                    CircularProgressIndicator(
                        progress = { downloaded }, modifier = Modifier.fillMaxSize(), color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.2f), strokeWidth = 3.dp,
                    )
                }
                FilledIconButton(
                    enabled = canPlay && !downloading,
                    onClick = ::play,
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        disabledContainerColor = Color.White.copy(alpha = 0.16f),
                        disabledContentColor = Color.White.copy(alpha = 0.45f),
                    ),
                    modifier = Modifier.size(if (downloading) 40.dp else 48.dp),
                ) {
                    Icon(
                        if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        when { playing -> "Pause"; file == null -> "Download and play"; else -> "Play" },
                    )
                }
            }
            val label = when {
                !e.clip -> "No clip saved"
                downloading -> "Downloading ${(downloaded * 100).roundToInt()}%"
                file == null && !connected -> "Connect to the box to play"
                else -> "${BoxFmt.seconds(e.clipS)} · 0–12 kHz"
            }
            Row(Modifier.align(Alignment.BottomEnd).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (file == null && !connected && e.clip) {
                    Icon(Icons.Outlined.CloudOff, null, Modifier.size(14.dp), tint = Color.White.copy(alpha = 0.7f))
                    Spacer(Modifier.width(4.dp))
                }
                OverlayPill(label)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(e: BoxEvent) {
    Column(Modifier.padding(top = 4.dp)) {
        Text(
            e.displayName, style = MaterialTheme.typography.headlineSmall,
            color = if (e.kind == CaptureKind.THREAT) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        if (e.kind == CaptureKind.SPECIES && e.scientific.isNotBlank() && e.scientific != e.common) {
            Text(e.scientific, style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(
            Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (e.kind == CaptureKind.SPECIES) {
                if (e.iucnCode.isNotBlank() && e.iucn != Iucn.NE) IucnBadge(e.iucn, expanded = true)
                Tag(BoxFmt.group(e.group))
            }
            if (e.kind == CaptureKind.THREAT) Tag("Possible threat", MaterialTheme.colorScheme.error, Icons.Outlined.WarningAmber)
            if (e.kind == CaptureKind.UNKNOWN) Tag("Not recognised")
            if (e.watch) Tag("Watch list", MaterialTheme.colorScheme.tertiary, Icons.Outlined.Visibility)
            if (e.possible) Tag("Possible")
            if (e.unusual) Tag("Unusual here", MaterialTheme.colorScheme.secondary, Icons.Outlined.Place)
        }
    }
}

@Composable
private fun Notice(icon: ImageVector, tint: Color, text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = tint.copy(alpha = 0.14f))) {
        Row(Modifier.padding(14.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The second model's check: verdict and its own top guesses. */
@Composable
private fun SecondOpinion(e: BoxEvent) {
    val v = e.verdict
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp)) {
            Text("SECOND OPINION", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = v.color().copy(alpha = 0.14f), contentColor = v.color(), modifier = Modifier.size(36.dp)) {
                    v.icon?.let { Icon(it, null, Modifier.padding(8.dp)) }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(v.label, style = MaterialTheme.typography.titleMedium, color = v.color())
                    Text(
                        when (v) {
                            Verdict.CONFIRMED -> "Perch, a second sound model on the box, agrees."
                            Verdict.LIKELY -> "Perch has this species among its top guesses."
                            Verdict.DISPUTED -> "Perch hears something else. Listen before trusting this one."
                            Verdict.NOT_CHECKABLE -> "Perch does not know this species, so it could not check."
                            Verdict.PENDING -> "Perch has not checked this capture yet."
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val guesses = e.perchGuesses
            if (guesses.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text("Perch's top guesses", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                guesses.take(4).forEach { (name, p) ->
                    val match = name.equals(e.common, ignoreCase = true) || name.equals(e.scientific, ignoreCase = true)
                    Column(Modifier.padding(top = 8.dp)) {
                        Row {
                            Text(
                                name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                                color = if (match) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(Fmt.percent(p), style = MaterialTheme.typography.labelLarge.merge(TabularNumbers))
                        }
                        Spacer(Modifier.height(4.dp))
                        ConfidenceBar(p, Modifier.fillMaxWidth(), color = if (match) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
    }
}

@Composable
private fun CallType(e: BoxEvent) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("CALL TYPE", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Text(BoxFmt.callType(e.callType), style = MaterialTheme.typography.titleMedium)
            }
            e.callTypeProb?.let {
                Text(Fmt.percent(it), style = MaterialTheme.typography.titleMedium.merge(TabularNumbers), color = MaterialTheme.colorScheme.secondary)
            }
        }
    }
}

@Composable
private fun Facts(e: BoxEvent, boxName: String, lat: Double?, lon: Double?) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            val span = ((e.lastMs - e.firstMs) / 1000).coerceAtLeast(0)
            Fact("Heard", "${Fmt.dayLabel(Fmt.localDate(e.firstMs))}, ${Fmt.timeSec(e.firstMs)}" + if (span > 0) " – ${Fmt.timeSec(e.lastMs)}" else "")
            if (span > 0) Fact("Duration", BoxFmt.seconds(span.toFloat()))
            Fact("Detections", "${e.detections} × 3-second windows")
            if (e.confidence > 0f) Fact("Best confidence", Fmt.percent(e.confidence) + if (e.possible) " (below the normal threshold, kept because it is threatened)" else "")
            e.geoProb?.let {
                Fact(
                    "Expected here",
                    if (e.unusual) "Unusual for this place and season (${(it * 100).roundToInt()}% occurrence score)"
                    else "Yes (${(it * 100).roundToInt()}% occurrence score)",
                )
            }
            Fact("Clip", if (e.clip) "${BoxFmt.seconds(e.clipS)}, WebM/Opus" else "Not saved")
            Fact("Recorded by", boxName + if (lat != null && lon != null) " · ${Fmt.coords(lat, lon)}" else "")
            Fact("Capture", "#${e.id}")
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Column(Modifier.padding(vertical = 10.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

private fun shareClip(ctx: Context, file: File, e: BoxEvent) {
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "audio/webm"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(
            Intent.EXTRA_SUBJECT,
            e.displayName + (if (e.kind == CaptureKind.SPECIES && e.scientific.isNotBlank()) " (${e.scientific})" else "") + " – ${Fmt.dateTime(e.firstMs)}",
        )
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "Share sound clip"))
}
