package io.github.alazcelik.birdcall.ui.log

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.audio.SpectrogramBuilder
import io.github.alazcelik.birdcall.audio.Wav
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.LogEntry
import io.github.alazcelik.birdcall.data.ReviewStatus
import io.github.alazcelik.birdcall.data.SoundGroup
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.IucnBadge
import io.github.alazcelik.birdcall.ui.components.SpectrogramColors
import io.github.alazcelik.birdcall.ui.components.Tag
import io.github.alazcelik.birdcall.ui.components.bg
import io.github.alazcelik.birdcall.ui.theme.SpectrogramBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntryScreen(id: Long, onBack: () -> Unit, onLocate: (speciesIx: Int, entryId: Long) -> Unit) {
    val ctx = LocalContext.current
    val c = ctx.container
    val flow = remember(id) { c.log.entry(id) }
    val entry by flow.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                title = { Text("Record") },
                actions = {
                    entry?.clipPath?.let { path ->
                        IconButton(onClick = { shareClip(ctx, File(path), entry!!) }) { Icon(Icons.Outlined.Share, "Share sound clip") }
                    }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Outlined.DeleteOutline, "Delete record") }
                },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        val e = entry ?: return@Scaffold
        var note by remember(e.id) { mutableStateOf(e.note) }
        // Save notes after typing pauses, one write at a time, touching only the note column.
        LaunchedEffect(e.id, note) {
            if (note != e.note) {
                delay(400)
                withContext(Dispatchers.IO) { c.log.setNote(e.id, note) }
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Header(e) }
            if (e.threatened) item { ThreatenedNotice(e) }
            item { ClipCard(e.clipPath) }
            item { Facts(e, ctx) }
            item {
                Text("Review", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ReviewStatus.entries.forEachIndexed { i, s ->
                        SegmentedButton(
                            selected = e.status == s,
                            onClick = { scope.launch(Dispatchers.IO) { c.log.setStatus(e.id, s) } },
                            shape = SegmentedButtonDefaults.itemShape(i, ReviewStatus.entries.size),
                        ) {
                            Text(when (s) { ReviewStatus.UNREVIEWED -> "Unreviewed"; ReviewStatus.CONFIRMED -> "Confirmed"; ReviewStatus.REJECTED -> "Wrong ID" })
                        }
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Field notes") },
                    placeholder = { Text("Behaviour, habitat, number of birds…") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (e.group.isAnimal) {
                item {
                    Button(onClick = { onLocate(e.speciesIx, e.id) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.Explore, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Locate this bird with compass bearings")
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this record?") },
            text = { Text("The record and its sound clip will be removed.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch(Dispatchers.IO) { c.log.delete(id); withContext(Dispatchers.Main) { onBack() } }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Header(e: LogEntry) {
    Column(Modifier.padding(top = 4.dp)) {
        Text(e.commonName, style = MaterialTheme.typography.headlineSmall)
        if (e.group != SoundGroup.NOISE) {
            Text(e.scientific, style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (e.group.isAnimal) IucnBadge(e.iucn, expanded = true)
            Tag(e.group.label)
            if (e.possible) Tag("Possible")
            if (e.unusual) Tag("Unusual here", MaterialTheme.colorScheme.secondary)
        }
    }
}

@Composable
private fun ThreatenedNotice(e: LogEntry) {
    Card(colors = CardDefaults.cardColors(containerColor = e.iucn.bg.copy(alpha = 0.14f))) {
        Row(Modifier.padding(14.dp)) {
            Icon(Icons.Outlined.Shield, null, tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(12.dp))
            Text(
                "${e.iucn.label} species on the IUCN Red List. Listen to the clip to confirm before reporting. " +
                    "Share exact locations only with conservation authorities.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun ClipCard(path: String?) {
    val file = path?.let { File(it) }?.takeIf { it.exists() }
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = SpectrogramBackground)) {
        if (file == null) {
            Text(
                "No sound clip saved (clips are skipped when human voices are detected, or when clip saving is off).",
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp),
            )
            return@Card
        }
        val bitmap by produceState<Bitmap?>(null, file) {
            value = withContext(Dispatchers.Default) {
                val (samples, rate) = Wav.read(file)
                val b = SpectrogramBuilder(rate)
                val cols = (0 until samples.size / 256 - 2).map { i -> b.column(samples.copyOfRange(i * 256, i * 256 + 512)) }
                SpectrogramColors.bitmap(cols)
            }
        }
        var playing by remember { mutableStateOf(false) }
        var progress by remember { mutableFloatStateOf(0f) }
        var ready by remember { mutableStateOf(false) }
        val player = remember(file) { MediaPlayer() }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(player, lifecycle) {
            ready = runCatching { player.setDataSource(file.path); player.prepare() }.isSuccess
            player.setOnCompletionListener { playing = false; progress = 0f }
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP && playing) { player.pause(); playing = false }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                player.release()
            }
        }
        LaunchedEffect(playing) {
            while (playing) {
                progress = player.currentPosition.toFloat() / player.duration.coerceAtLeast(1)
                delay(30)
            }
        }
        Box(Modifier.fillMaxWidth().height(150.dp)) {
            bitmap?.let {
                Image(
                    it.asImageBitmap(), "Spectrogram of the clip", contentScale = ContentScale.FillBounds,
                    filterQuality = FilterQuality.Low, modifier = Modifier.fillMaxSize(),
                )
            }
            Canvas(Modifier.fillMaxSize()) {
                if (playing || progress > 0f) {
                    val x = size.width * progress
                    drawLine(Color.White, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), strokeWidth = 2.dp.toPx())
                }
            }
            FilledIconButton(
                enabled = ready,
                onClick = {
                    if (playing) { player.pause(); playing = false } else { player.start(); playing = true }
                },
                shape = CircleShape,
                // Stay visible on the dark spectrogram when the clip cannot be played.
                colors = IconButtonDefaults.filledIconButtonColors(
                    disabledContainerColor = Color.White.copy(alpha = 0.16f),
                    disabledContentColor = Color.White.copy(alpha = 0.45f),
                ),
                modifier = Modifier.align(Alignment.BottomStart).padding(12.dp).size(48.dp),
            ) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play") }
            Text(
                "3 s · 0–12 kHz",
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun Facts(e: LogEntry, ctx: Context) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Fact("First heard", Fmt.dateTime(e.firstMs))
            if (e.lastMs > e.firstMs) Fact("Last heard", Fmt.timeSec(e.lastMs))
            Fact("Detections", "${e.calls} × 3-second windows")
            Fact(
                "Best confidence",
                Fmt.percent(e.confidence) + if (e.possible) " (below the normal threshold, logged because it is threatened)" else "",
            )
            e.geoProb?.let {
                Fact(
                    "Expected here",
                    if (e.unusual) "Unusual for this place and season (${(it * 100).roundToInt()}% occurrence score)"
                    else "Yes (${(it * 100).roundToInt()}% occurrence score)",
                )
            }
            if (e.lat != null && e.lon != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Fact("Location", "${Fmt.coords(e.lat, e.lon)}\n±${e.accuracyM?.roundToInt() ?: "?"} m", Modifier.weight(1f))
                    OutlinedButton(onClick = { openMap(ctx, e.lat, e.lon, e.commonName) }) {
                        Icon(Icons.Outlined.Map, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Map")
                    }
                }
            } else {
                Fact("Location", "No GPS fix at the time")
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(vertical = 10.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

fun openMap(ctx: Context, lat: Double, lon: Double, label: String) {
    val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(label)})")
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, uri))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(ctx, "No map app installed. Try an offline map app such as Organic Maps or OsmAnd.", Toast.LENGTH_LONG).show()
    }
}

private fun shareClip(ctx: Context, file: File, e: LogEntry) {
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "audio/wav"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "${e.commonName} (${e.scientific}) – ${Fmt.dateTime(e.firstMs)}")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "Share sound clip"))
}
