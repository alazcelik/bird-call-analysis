package io.github.alazcelik.birdcall.ui.log

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.Export
import io.github.alazcelik.birdcall.data.LogEntry
import io.github.alazcelik.birdcall.data.ReviewStatus
import io.github.alazcelik.birdcall.data.Species
import io.github.alazcelik.birdcall.data.SoundGroup
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.EmptyState
import io.github.alazcelik.birdcall.ui.components.SpeciesTitle
import io.github.alazcelik.birdcall.ui.components.Tag
import io.github.alazcelik.birdcall.ui.components.bg
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LogFilter(val label: String) {
    ALL("All"), THREATENED("Threatened"), BIRDS("Birds"), OTHER("Other animals"), NOISE("Noise & threats"), UNREVIEWED("To review")
}

private fun LogEntry.matches(f: LogFilter) = when (f) {
    LogFilter.ALL -> true
    LogFilter.THREATENED -> threatened
    LogFilter.BIRDS -> group == SoundGroup.BIRD
    LogFilter.OTHER -> group.isAnimal && group != SoundGroup.BIRD
    LogFilter.NOISE -> group == SoundGroup.NOISE
    LogFilter.UNREVIEWED -> status == ReviewStatus.UNREVIEWED
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LogScreen(onOpenEntry: (Long) -> Unit) {
    val ctx = LocalContext.current
    val c = ctx.container
    val flow = remember { c.log.entries() }
    val entries by flow.collectAsStateWithLifecycle(emptyList())
    var filter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val visible = remember(entries, filter, query) {
        val q = query.trim().lowercase()
        entries.filter { it.matches(filter) && (q.isEmpty() || it.commonName.lowercase().contains(q) || it.scientific.lowercase().contains(q)) }
    }

    fun write(uri: Uri?, text: () -> String) {
        uri ?: return
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(text().toByteArray()) } }.isSuccess
            }
            Toast.makeText(ctx, if (ok) "Exported ${visible.size} records" else "Export failed", Toast.LENGTH_SHORT).show()
        }
    }
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> write(uri) { Export.csv(visible) } }
    val geoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/geo+json")) { uri -> write(uri) { Export.geoJson(visible) } }

    Scaffold(
        topBar = {
            if (searching) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Close search") }
                    },
                    title = {
                        TextField(
                            value = query, onValueChange = { query = it },
                            placeholder = { Text("Search species") }, singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    },
                    actions = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } },
                )
            } else {
                TopAppBar(
                    title = { Text("Field log") },
                    actions = {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Outlined.Search, "Search") }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            val stamp = java.time.LocalDate.now().toString()
                            DropdownMenuItem(
                                text = { Text("Export CSV") }, leadingIcon = { Icon(Icons.Outlined.FileDownload, null) },
                                onClick = { menu = false; csvLauncher.launch("bird-log-$stamp.csv") },
                            )
                            DropdownMenuItem(
                                text = { Text("Export GeoJSON (map)") }, leadingIcon = { Icon(Icons.Outlined.Place, null) },
                                onClick = { menu = false; geoLauncher.launch("bird-log-$stamp.geojson") },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Delete all records") }, leadingIcon = { Icon(Icons.Outlined.DeleteSweep, null) },
                                onClick = { menu = false; confirmDelete = true },
                            )
                        }
                    },
                )
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        LazyColumn(contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = 24.dp)) {
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LogFilter.entries.forEach { f ->
                        FilterChip(
                            selected = filter == f, onClick = { filter = f }, label = { Text(f.label) },
                            leadingIcon = if (f == LogFilter.THREATENED) ({ Icon(Icons.Outlined.WarningAmber, null, Modifier.size(16.dp)) }) else null,
                        )
                    }
                }
            }
            item {
                val species = visible.map { it.speciesIx }.distinct().size
                val threatened = visible.filter { it.threatened && it.status != ReviewStatus.REJECTED }.map { it.speciesIx }.distinct().size
                Text(
                    "${visible.size} records · $species species · $threatened threatened",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (visible.isEmpty()) {
                item {
                    EmptyState(
                        Icons.AutoMirrored.Outlined.MenuBook,
                        if (entries.isEmpty()) "Your field log is empty" else "No matching records",
                        if (entries.isEmpty()) "Everything the app hears while listening is saved here with time, place and a sound clip."
                        else "Try another filter or search.",
                    )
                }
            }
            visible.groupBy { Fmt.localDate(it.firstMs) }.forEach { (day, rows) ->
                stickyHeader(key = "h$day") {
                    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "${Fmt.dayLabel(day)} · ${rows.size}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                items(rows, key = { it.id }) { e ->
                    LogRow(e, onClick = { onOpenEntry(e.id) })
                    HorizontalDivider(Modifier.padding(start = 76.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete all records?") },
            text = { Text("All ${entries.size} records, sound clips and bearings will be removed from this phone. Export them first if you need them.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch(Dispatchers.IO) { c.log.deleteAll() }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LogRow(e: LogEntry, onClick: () -> Unit) {
    val threatSound = e.group == SoundGroup.NOISE && e.commonName in Species.THREAT_SOUNDS
    val accent = when {
        e.threatened -> e.iucn.bg
        threatSound -> MaterialTheme.colorScheme.error
        else -> null
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(accent?.copy(alpha = 0.08f) ?: Color.Transparent)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(accent ?: Color.Transparent))
        Column(Modifier.width(56.dp).padding(start = 12.dp, top = 14.dp)) {
            Text(Fmt.time(e.firstMs), style = MaterialTheme.typography.labelLarge.merge(TabularNumbers))
            if (e.lastMs - e.firstMs > 60_000) {
                Text(
                    "${(e.lastMs - e.firstMs) / 60_000} min",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Column(Modifier.weight(1f).padding(start = 8.dp, top = 12.dp, bottom = 12.dp, end = 8.dp)) {
            SpeciesTitle(
                e.commonName, if (e.group == SoundGroup.NOISE) "" else e.scientific,
                if (e.group.isAnimal) e.iucn else null,
            )
            Row(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${e.calls}×",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (e.hasLocation) Icon(Icons.Outlined.Place, "Has location", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (threatSound) Tag("Possible threat", MaterialTheme.colorScheme.error, Icons.Outlined.WarningAmber)
                if (e.possible) Tag("Possible")
                if (e.unusual) Tag("Unusual here", MaterialTheme.colorScheme.secondary)
                when (e.status) {
                    ReviewStatus.CONFIRMED -> Icon(Icons.Outlined.CheckCircle, "Confirmed", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    ReviewStatus.REJECTED -> Tag("Rejected", MaterialTheme.colorScheme.error)
                    else -> {}
                }
            }
        }
        Text(
            Fmt.percent(e.confidence),
            style = MaterialTheme.typography.titleSmall.merge(TabularNumbers),
            modifier = Modifier.padding(top = 14.dp, end = 16.dp),
            color = if (e.status == ReviewStatus.REJECTED) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
        )
    }
}
