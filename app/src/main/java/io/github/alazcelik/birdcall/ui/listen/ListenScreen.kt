package io.github.alazcelik.birdcall.ui.listen

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.ModelState
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.SoundGroup
import io.github.alazcelik.birdcall.engine.ListeningService
import io.github.alazcelik.birdcall.engine.LiveSpecies
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.ConfidenceBar
import io.github.alazcelik.birdcall.ui.components.EmptyState
import io.github.alazcelik.birdcall.ui.components.GpsStatus
import io.github.alazcelik.birdcall.ui.components.LiveSpectrogram
import io.github.alazcelik.birdcall.ui.components.SectionHeader
import io.github.alazcelik.birdcall.ui.components.SpeciesTitle
import io.github.alazcelik.birdcall.ui.components.Tag
import io.github.alazcelik.birdcall.ui.components.bg
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import kotlinx.coroutines.delay

private val RecordRed = Color(0xFFB3261E)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListenScreen(onOpenEntry: (Long) -> Unit, onOpenLog: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val c = ctx.container
    val live by c.live.state.collectAsStateWithLifecycle()
    val models by c.models.collectAsStateWithLifecycle()
    val fix by c.location.fix.collectAsStateWithLifecycle()

    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    var micGranted by remember { mutableStateOf(granted(Manifest.permission.RECORD_AUDIO)) }
    var locGranted by remember { mutableStateOf(granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)) }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        micGranted = result[Manifest.permission.RECORD_AUDIO] ?: micGranted
        locGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (micGranted) ListeningService.start(ctx)
    }

    DisposableEffect(locGranted) {
        val held = locGranted && c.location.acquire()
        onDispose { if (held) c.location.release() }
    }

    val now by produceState(System.currentTimeMillis()) {
        while (true) { value = System.currentTimeMillis(); delay(1000) }
    }

    fun toggle() {
        if (live.running) { ListeningService.stop(ctx); return }
        val needed = buildList {
            if (!micGranted) add(Manifest.permission.RECORD_AUDIO)
            if (!locGranted) { add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION) }
            if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) ListeningService.start(ctx) else permissions.launch(needed.toTypedArray())
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Listen") },
                actions = {
                    GpsStatus(fix, locGranted)
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, "Settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 24.dp),
        ) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0E1410)),
                ) {
                    Box {
                        LiveSpectrogram(c.live.spectrogram, height = 176.dp)
                        if (!live.running) {
                            Text(
                                "Spectrogram appears when listening",
                                color = Color.White.copy(alpha = 0.6f),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                    }
                }
            }
            item {
                RecordControl(
                    running = live.running,
                    elapsed = if (live.running) now - live.startedMs else 0,
                    detail = when {
                        live.running && live.windowsAnalysed > 0 ->
                            "${live.micRate / 1000} kHz ${live.micSource} mic · ${live.lastInferenceMs} ms per window"
                        live.running -> "Starting the microphone…"
                        else -> "Recognises nearly 9,000 bird species on this phone. No internet needed."
                    },
                    enabled = models is ModelState.Ready || live.running,
                    onToggle = ::toggle,
                )
            }
            when (val m = models) {
                is ModelState.Loading -> item {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(m.message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                is ModelState.Failed -> item { ErrorCard("Species model could not be loaded: ${m.message}") }
                else -> {}
            }
            live.error?.let { item { ErrorCard(it) } }
            if (!micGranted && !live.running) {
                item {
                    OutlinedCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Mic, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "The app needs the microphone to hear birds, and location to record where. Audio is analysed on the phone and never uploaded.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
            item { Stats(species = live.heard.size, threatened = live.threatenedCount, records = live.records) }
            item {
                SectionHeader("Heard this session", action = {
                    TextButton(onClick = onOpenLog) {
                        Text("Field log")
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(16.dp))
                    }
                })
            }
            if (live.heard.isEmpty()) {
                item {
                    EmptyState(
                        Icons.Outlined.GraphicEq,
                        if (live.running) "Listening…" else "Nothing heard yet",
                        if (live.running) "Every species the phone recognises appears here and is saved to the field log."
                        else "Start listening. Hold the phone still with the microphone facing the habitat.",
                    )
                }
            }
            items(live.heard, key = { it.species.ix }) { s ->
                HeardRow(s, now, onClick = { onOpenEntry(s.entryId) })
            }
        }
    }
}

@Composable
private fun RecordControl(running: Boolean, elapsed: Long, detail: String, enabled: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(84.dp)) {
            if (running) {
                val pulse = rememberInfiniteTransition(label = "pulse")
                val scale by pulse.animateFloat(1f, 1.18f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "scale")
                Box(
                    Modifier.size(72.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale } // draw-phase only: no recomposition per frame
                        .clip(CircleShape).background(RecordRed.copy(alpha = 0.18f))
                )
            }
            Surface(
                onClick = onToggle,
                enabled = enabled,
                shape = CircleShape,
                color = if (running) RecordRed else MaterialTheme.colorScheme.primary,
                contentColor = Color.White,
                shadowElevation = 3.dp,
                modifier = Modifier.size(68.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        if (running) Icons.Rounded.Stop else Icons.Rounded.Mic,
                        if (running) "Stop listening" else "Start listening",
                        Modifier.size(32.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (running) Fmt.elapsed(elapsed) else "Start listening",
                style = MaterialTheme.typography.headlineSmall.merge(TabularNumbers),
            )
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Stats(species: Int, threatened: Int, records: Int) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatTile("Species", species.toString(), Modifier.weight(1f))
        StatTile(
            "Threatened", threatened.toString(), Modifier.weight(1f),
            highlight = if (threatened > 0) MaterialTheme.colorScheme.error else null,
        )
        StatTile("Records", records.toString(), Modifier.weight(1f))
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier, highlight: Color? = null) {
    Surface(
        modifier = modifier.fillMaxHeight(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.headlineSmall.merge(TabularNumbers),
                color = highlight ?: MaterialTheme.colorScheme.onSurface,
            )
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ErrorCard(text: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(10.dp))
            Text(text, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun HeardRow(s: LiveSpecies, now: Long, onClick: () -> Unit) {
    val sp = s.species
    val threatened = sp.iucn.isThreatened
    val threatSound = sp.isThreatSound
    val accent = when {
        threatened -> sp.iucn.bg
        threatSound -> MaterialTheme.colorScheme.error
        else -> null
    }
    val fresh = now - s.lastMs < 6_000
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = accent?.copy(alpha = 0.10f) ?: MaterialTheme.colorScheme.surfaceContainerLow,
        border = accent?.let { BorderStroke(1.dp, it.copy(alpha = 0.7f)) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            if (accent != null) Box(Modifier.width(5.dp).fillMaxHeight().background(accent))
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SpeciesTitle(
                        sp.displayName, if (sp.group == SoundGroup.NOISE) "" else sp.scientific,
                        if (sp.group.isAnimal) sp.iucn else null, Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(Fmt.percent(s.confidence), style = MaterialTheme.typography.titleMedium.merge(TabularNumbers))
                        Text(
                            if (fresh) "now" else Fmt.ago(s.lastMs, now),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (fresh) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (fresh) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                ConfidenceBar(s.confidence, Modifier.fillMaxWidth(), color = accent ?: MaterialTheme.colorScheme.primary)
                val tags = buildList {
                    if (threatened) add(sp.iucn.label)
                    if (threatSound) add("Possible threat")
                    if (s.possible) add("Possible")
                    if (s.unusual) add("Unusual here")
                }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${s.detections}× detected",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    tags.forEach { t ->
                        Tag(
                            t, color = when {
                                t == "Unusual here" -> MaterialTheme.colorScheme.secondary
                                threatSound -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            icon = if (t == "Possible threat") Icons.Outlined.WarningAmber else if (t == "Unusual here") Icons.Outlined.Place else null,
                        )
                    }
                }
            }
        }
    }
}
