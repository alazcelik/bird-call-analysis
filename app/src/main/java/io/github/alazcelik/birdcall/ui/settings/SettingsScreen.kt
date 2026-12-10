package io.github.alazcelik.birdcall.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.BuildConfig
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.AppSettings
import io.github.alazcelik.birdcall.data.LocationFilter
import io.github.alazcelik.birdcall.data.NameStyle
import io.github.alazcelik.birdcall.ui.components.SectionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = ctx.container
    val s by c.settings.settings.collectAsStateWithLifecycle()
    fun set(f: (AppSettings) -> AppSettings) = c.settings.update(f)
    val storage by produceState(0L) { value = withContext(Dispatchers.IO) { c.log.storageBytes() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        LazyColumn(contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = 32.dp)) {
            item { Header("Detection") }
            item {
                var local by remember(s.threshold) { mutableFloatStateOf(s.threshold) }
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("Minimum confidence: ${(local * 100).roundToInt()}%", style = MaterialTheme.typography.bodyLarge)
                    Slider(
                        value = local, onValueChange = { local = it },
                        onValueChangeFinished = { set { it.copy(threshold = local) } },
                        valueRange = 0.25f..0.9f, steps = 12,
                    )
                    Text(
                        "Lower finds more distant and quieter birds but logs more mistakes. 50% is a good start.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                Toggle(
                    "Extra sensitive to threatened species",
                    "Log CR, EN and VU species from ${(s.threshold * 60).roundToInt()}% confidence, marked \"Possible\"",
                    s.threatenedBoost,
                ) { v -> set { it.copy(threatenedBoost = v) } }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Species not expected here", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Uses your GPS position and the time of year",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val opts = listOf(LocationFilter.OFF to "Ignore", LocationFilter.MARK to "Mark", LocationFilter.HIDE to "Don't log")
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        opts.forEachIndexed { i, (v, label) ->
                            SegmentedButton(
                                selected = s.locationFilter == v, onClick = { set { it.copy(locationFilter = v) } },
                                shape = SegmentedButtonDefaults.itemShape(i, opts.size),
                            ) { Text(label) }
                        }
                    }
                }
            }
            item {
                Toggle("Other animals", "Also log frogs, insects and mammals", s.includeOtherAnimals) { v -> set { it.copy(includeOtherAnimals = v) } }
            }
            item {
                Toggle("Noise and threats", "Log gunshots, chainsaws, engines, sirens and other human sounds", s.logNoise) { v -> set { it.copy(logNoise = v) } }
            }

            item { Header("Sound clips") }
            item {
                Toggle("Save a clip with each record", "3 seconds of the best detection, about 190 KB each", s.saveClips) { v -> set { it.copy(saveClips = v) } }
            }
            item {
                Toggle("Skip clips with people talking", "Protects privacy: no clip is saved while a human voice is detected", s.skipHumanClips) { v -> set { it.copy(skipHumanClips = v) } }
            }

            item { Header("Alerts") }
            item {
                Toggle("Threatened species", "Notify and vibrate when a CR, EN or VU species is heard", s.alertThreatened) { v -> set { it.copy(alertThreatened = v) } }
            }
            item {
                Toggle("Gunshots and chainsaws", "Notify on sounds that may mean poaching or logging", s.alertThreatSounds) { v -> set { it.copy(alertThreatSounds = v) } }
            }

            item { Header("Species names") }
            item {
                val opts = listOf(NameStyle.DEVICE_LANGUAGE to "Phone language", NameStyle.ENGLISH to "English", NameStyle.SCIENTIFIC to "Scientific")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    opts.forEachIndexed { i, (v, label) ->
                        SegmentedButton(
                            selected = s.nameStyle == v, onClick = { set { it.copy(nameStyle = v) } },
                            shape = SegmentedButtonDefaults.itemShape(i, opts.size),
                        ) { Text(label) }
                    }
                }
            }

            item { Header("About") }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    About("Version", BuildConfig.VERSION_NAME)
                    About("Storage used", "%.1f MB of records and clips".format(storage / 1e6))
                    About(
                        "Species recognition",
                        "BirdNET+ V3.0 Global 10K models by the BirdNET team (K. Lisa Yang Center for Conservation Bioacoustics, " +
                            "Cornell Lab of Ornithology, and Chemnitz University of Technology), Apache License 2.0. " +
                            "This app is independent and not endorsed by BirdNET.",
                    )
                    About(
                        "Red List status",
                        "Global IUCN Red List categories collected from Wikidata, iNaturalist and GBIF. National red lists may differ.",
                    )
                    About(
                        "Responsible use",
                        "Locations of threatened species are sensitive. Share them only with conservation authorities. " +
                            "Predictions can be wrong: verify by ear before reporting.",
                    )
                }
            }
        }
    }
}

@Composable
private fun Header(text: String) = SectionHeader(text, Modifier.padding(horizontal = 16.dp))

@Composable
private fun Toggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.padding(horizontal = 0.dp),
    )
}

@Composable
private fun About(label: String, text: String) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
