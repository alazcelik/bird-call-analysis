package io.github.alazcelik.birdcall.ui.box

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.box.BoxEvent
import io.github.alazcelik.birdcall.box.CaptureKind
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.EmptyState
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

enum class CaptureFilter(val label: String) {
    ALL("All"), THREATENED("Threatened"), BIRDS("Birds"), OTHER("Other animals"), UNKNOWN("Unknown"), THREATS("Threats");

    fun matches(e: BoxEvent): Boolean = when (this) {
        ALL -> true
        THREATENED -> e.threatened
        BIRDS -> e.isBird
        OTHER -> e.kind == CaptureKind.SPECIES && !e.isBird
        UNKNOWN -> e.kind == CaptureKind.UNKNOWN
        THREATS -> e.kind == CaptureKind.THREAT
    }
}

/** Every capture as a photo grid, grouped by day (sticky) and hour. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BoxGalleryScreen(onBack: () -> Unit, onOpenCapture: (Long) -> Unit) {
    val repo = LocalContext.current.container.box
    val state by repo.state.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(CaptureFilter.ALL) }
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(15_000); value = System.currentTimeMillis() } }
    val visible = remember(state.events, filter) { state.events.filter(filter::matches) }
    val zone = ZoneId.systemDefault()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text("Captures")
                        Text(
                            (state.info?.name ?: state.remembered?.name ?: "BirdBox") +
                                when { state.syncing -> " · syncing…"; state.connected -> " · live"; else -> " · saved on this phone" },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (state.connected) IconButton(onClick = { repo.syncNow() }, enabled = !state.syncing) { Icon(Icons.Outlined.Sync, "Sync now") }
                },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        LazyColumn(contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = 24.dp)) {
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CaptureFilter.entries.forEach { f ->
                        FilterChip(
                            selected = filter == f, onClick = { filter = f }, label = { Text(f.label) },
                            leadingIcon = if (f == CaptureFilter.THREATENED || f == CaptureFilter.THREATS) ({ Icon(Icons.Outlined.WarningAmber, null, Modifier.size(16.dp)) }) else null,
                        )
                    }
                }
            }
            item {
                val species = visible.filter { it.kind == CaptureKind.SPECIES }.map { it.scientific }.distinct().size
                Text(
                    "${visible.size} captures · $species species",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (visible.isEmpty()) item {
                EmptyState(
                    Icons.Outlined.GraphicEq,
                    if (state.events.isEmpty()) "No captures yet" else "Nothing here",
                    if (state.events.isEmpty()) "Connect to the box to copy its captures to this phone." else "Try another filter.",
                )
            }
            visible.groupBy { Fmt.localDate(it.firstMs) }.forEach { (day, ofDay) ->
                stickyHeader(key = "d$day") {
                    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "${Fmt.dayLabel(day)} · ${ofDay.size}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                ofDay.groupBy { Instant.ofEpochMilli(it.firstMs).atZone(zone).hour }.forEach { (hour, ofHour) ->
                    item(key = "h$day-$hour") { HourLabel(hour, ofHour.size) }
                    ofHour.chunked(2).forEach { pair ->
                        item(key = "r${pair.first().id}") {
                            Row(
                                Modifier.padding(horizontal = 16.dp, vertical = 5.dp).animateItem(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                pair.forEach { e ->
                                    CaptureCard(
                                        e, state.connected, onClick = { onOpenCapture(e.id) },
                                        fresh = isFresh(state, e.id, now), modifier = Modifier.weight(1f),
                                    )
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HourLabel(hour: Int, count: Int) {
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "%02d:00".format(hour),
            style = MaterialTheme.typography.labelMedium.merge(TabularNumbers),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(Modifier.weight(1f).padding(horizontal = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            if (count == 1) "1 capture" else "$count captures",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
