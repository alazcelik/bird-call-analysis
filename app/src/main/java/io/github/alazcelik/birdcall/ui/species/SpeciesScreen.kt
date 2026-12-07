package io.github.alazcelik.birdcall.ui.species

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Hearing
import androidx.compose.material.icons.outlined.LocationSearching
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.ModelState
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.Iucn
import io.github.alazcelik.birdcall.data.LogEntry
import io.github.alazcelik.birdcall.data.SoundGroup
import io.github.alazcelik.birdcall.data.Species
import io.github.alazcelik.birdcall.location.LatLon
import io.github.alazcelik.birdcall.ml.SpeciesModels
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.EmptyState
import io.github.alazcelik.birdcall.ui.components.IucnBadge
import io.github.alazcelik.birdcall.ui.components.SpeciesTitle
import io.github.alazcelik.birdcall.ui.components.Tag
import io.github.alazcelik.birdcall.ui.components.bg
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class Row(val species: Species, val expected: Float?, val heard: Int, val lastHeard: Long?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeciesScreen(onLocate: (Int) -> Unit) {
    val ctx = LocalContext.current
    val c = ctx.container
    val catalog by c.catalog.collectAsStateWithLifecycle()
    val models by c.models.collectAsStateWithLifecycle()
    val fix by c.location.fix.collectAsStateWithLifecycle()
    val settings by c.settings.settings.collectAsStateWithLifecycle()
    val logFlow = remember { c.log.entries() }
    val log by logFlow.collectAsStateWithLifecycle(emptyList())

    val locGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    DisposableEffect(locGranted) {
        val held = locGranted && c.location.acquire()
        onDispose { if (held) c.location.release() }
    }

    // Recompute the expected list only when we've moved a few km (geo-model works on ~1° cells anyway).
    val place = fix?.let { LatLon((it.lat * 20).roundToInt() / 20.0, (it.lon * 20).roundToInt() / 20.0) }
    val expected by produceState<FloatArray?>(null, place, models) {
        value = if (place != null && models is ModelState.Ready) withContext(Dispatchers.Default) { c.expectedAt(fix) } else null
    }

    var query by rememberSaveable { mutableStateOf("") }
    var onlyExpected by rememberSaveable { mutableStateOf(true) }
    var onlyThreatened by rememberSaveable { mutableStateOf(false) }
    var onlyHeard by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Row?>(null) }

    val heardBy = remember(log) { log.groupBy { it.speciesIx } }
    val all = remember(catalog, expected, heardBy, settings.includeOtherAnimals) {
        val cat = catalog ?: return@remember emptyList()
        cat.all.asSequence()
            .filter { it.group == SoundGroup.BIRD || (settings.includeOtherAnimals && it.group.isAnimal) }
            .map { s ->
                val h: List<LogEntry> = heardBy[s.ix].orEmpty()
                Row(s, expected?.let { e -> if (s.geoIx in e.indices) e[s.geoIx] else null }, h.size, h.maxOfOrNull { it.lastMs })
            }
            .toList()
    }
    val useExpected = onlyExpected && expected != null
    val visible = remember(all, query, useExpected, onlyThreatened, onlyHeard) {
        val q = query.trim().lowercase()
        all.asSequence()
            .filter { !useExpected || (it.expected ?: 0f) >= SpeciesModels.EXPECTED_MIN }
            .filter { !onlyThreatened || it.species.iucn.isThreatened }
            .filter { !onlyHeard || it.heard > 0 }
            .filter { q.isEmpty() || it.species.displayName.lowercase().contains(q) || it.species.scientific.lowercase().contains(q) || it.species.commonEn.lowercase().contains(q) }
            .sortedWith(
                if (useExpected) compareByDescending<Row> { it.species.iucn.isThreatened }.thenByDescending { it.expected ?: 0f }
                else compareByDescending<Row> { it.heard }.thenBy { it.species.displayName }
            )
            .toList()
    }
    val expectedCount = remember(all) { all.count { (it.expected ?: 0f) >= SpeciesModels.EXPECTED_MIN } }
    val expectedThreatened = remember(all) { all.filter { (it.expected ?: 0f) >= SpeciesModels.EXPECTED_MIN && it.species.iucn.isThreatened } }

    Scaffold(topBar = { TopAppBar(title = { Text("Species") }) }, contentWindowInsets = WindowInsets(0)) { pad ->
        LazyColumn(contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = 24.dp)) {
            item {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    placeholder = { Text("Search ${"%,d".format(all.size)} species") },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = useExpected, enabled = expected != null,
                        onClick = { onlyExpected = !onlyExpected }, label = { Text("Expected here now") },
                    )
                    FilterChip(
                        selected = onlyThreatened, onClick = { onlyThreatened = !onlyThreatened }, label = { Text("Threatened") },
                        leadingIcon = { Icon(Icons.Outlined.WarningAmber, null, Modifier.size(16.dp)) },
                    )
                    FilterChip(
                        selected = onlyHeard, onClick = { onlyHeard = !onlyHeard }, label = { Text("Heard by me") },
                        leadingIcon = { Icon(Icons.Outlined.Hearing, null, Modifier.size(16.dp)) },
                    )
                }
            }
            item {
                if (expected != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Around you this week", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text(
                                "$expectedCount species expected · ${expectedThreatened.size} threatened",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            if (expectedThreatened.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    expectedThreatened.sortedByDescending { it.expected }.take(5).joinToString(" · ") { it.species.displayName },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                } else {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.LocationSearching, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "With a GPS fix, this list shows which species to expect here this week.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (catalog != null && visible.isEmpty()) {
                item { EmptyState(Icons.Outlined.Search, "No species match", "Try another name or turn off a filter.") }
            }
            items(visible, key = { it.species.ix }) { r ->
                SpeciesRow(r) { selected = r }
                HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            }
        }
    }

    selected?.let { r ->
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            SpeciesSheet(r, onLocate = { selected = null; onLocate(r.species.ix) })
        }
    }
}

@Composable
private fun SpeciesRow(r: Row, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SpeciesTitle(r.species.displayName, r.species.scientific, r.species.iucn, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            if (r.heard > 0) Text("Heard ${r.heard}×", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            r.expected?.let {
                Text(
                    if (it >= SpeciesModels.EXPECTED_MIN) "${(it * 100).roundToInt()}% here" else "rare here",
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumbers),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SpeciesSheet(r: Row, onLocate: () -> Unit) {
    val s = r.species
    Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
        Text(s.displayName, style = MaterialTheme.typography.headlineSmall)
        if (s.displayName != s.commonEn) Text(s.commonEn, style = MaterialTheme.typography.bodyLarge)
        Text(s.scientific, style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IucnBadge(s.iucn, expanded = true)
            Tag(s.group.label)
        }
        Text(iucnExplanation(s.iucn), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        r.expected?.let {
            Text(
                if (it >= SpeciesModels.EXPECTED_MIN) "Expected at your location this week (occurrence score ${(it * 100).roundToInt()}%)."
                else "Not normally expected at your location this week. A detection here would be unusual: check it carefully.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(8.dp))
        }
        Text(
            if (r.heard > 0) "You've recorded it ${r.heard} time(s), last ${Fmt.dateTime(r.lastHeard!!)}." else "Not recorded by you yet.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (r.heard > 0) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onLocate, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Explore, null)
                Spacer(Modifier.width(8.dp))
                Text("Locate it")
            }
        }
    }
}

private fun iucnExplanation(i: Iucn) = when (i) {
    Iucn.CR -> "Extremely high risk of extinction in the wild. Every record matters."
    Iucn.EN -> "Very high risk of extinction in the wild."
    Iucn.VU -> "High risk of extinction in the wild."
    Iucn.NT -> "Close to qualifying as threatened."
    Iucn.LC -> "Widespread and abundant."
    Iucn.DD -> "Not enough data to assess its risk."
    Iucn.EW -> "Survives only in captivity. A wild record would be extraordinary."
    Iucn.EX -> "Listed as extinct."
    Iucn.NE -> "No global IUCN status found for this name. It may be unassessed, or listed under a different scientific name."
}
