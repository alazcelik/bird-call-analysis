package io.github.alazcelik.birdcall.ui.box

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.box.DaySummary
import io.github.alazcelik.birdcall.box.SpeciesDay
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.Iucn
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.EmptyState
import io.github.alazcelik.birdcall.ui.components.IucnBadge
import io.github.alazcelik.birdcall.ui.components.SectionHeader
import io.github.alazcelik.birdcall.ui.components.bg
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoxReportScreen(onBack: () -> Unit) {
    val repo = LocalContext.current.container.box
    val state by repo.state.collectAsStateWithLifecycle()
    var dayStr by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val day = LocalDate.parse(dayStr)
    var picking by remember { mutableStateOf(false) }
    // Box report when connected, else computed from cached captures; recomputed as captures arrive.
    val report by produceState<Pair<DaySummary, Boolean>?>(null, dayStr, state.connected, state.events.size) {
        value = repo.summary(day)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text("Day report")
                        Text(
                            state.info?.name ?: state.remembered?.name ?: "BirdBox",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 32.dp)) {
            item {
                Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { dayStr = day.minusDays(1).toString() }) { Icon(Icons.Outlined.ChevronLeft, "Previous day") }
                        TextButton(onClick = { picking = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Outlined.CalendarMonth, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                Fmt.dayLabel(day).let { if (it == "Today" || it == "Yesterday") "$it, ${DateTimeFormatter.ofPattern("d MMMM", Locale.getDefault()).format(day)}" else it },
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                        IconButton(onClick = { dayStr = day.plusDays(1).toString() }, enabled = day < LocalDate.now()) { Icon(Icons.Outlined.ChevronRight, "Next day") }
                    }
                }
            }
            val r = report
            if (r == null) {
                item { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                return@LazyColumn
            }
            val (s, fromBox) = r
            item {
                Text(
                    if (fromBox) "From the box" else "From captures saved on this phone",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp, start = 4.dp),
                )
            }
            item {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CountTile("Captures", (s.captures + s.unknown + s.threats).toString(), Modifier.weight(1f))
                    CountTile("Species", s.species.size.toString(), Modifier.weight(1f))
                    val threatened = s.species.count { it.iucn.isThreatened }
                    CountTile("Threatened", threatened.toString(), Modifier.weight(1f), if (threatened > 0) MaterialTheme.colorScheme.error else null)
                    CountTile("Unknown", s.unknown.toString(), Modifier.weight(1f))
                }
            }
            if (s.species.isEmpty() && s.unknown == 0 && s.threats == 0) {
                item { EmptyState(Icons.Outlined.Insights, "Nothing recorded", "The box kept no captures on this day.") }
                return@LazyColumn
            }
            item { SectionHeader("Activity") }
            item { ActivityChart(s.hourTotals) }
            item { SectionHeader("Species · ${s.species.size}") }
            item { HourAxis(Modifier.padding(bottom = 4.dp)) }
            val max = s.species.maxOfOrNull { it.hours.maxOrNull() ?: 0 } ?: 1
            items(s.species, key = { it.scientific }) { sp -> SpeciesActivity(sp, max) }
            if (s.callTypes.isNotEmpty()) {
                item { SectionHeader("Call types") }
                item { CallTypes(s.callTypes) }
            }
            if (s.unknown > 0 || s.threats > 0) {
                item { SectionHeader("Other sounds") }
                item {
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            if (s.unknown > 0) OtherRow("Unknown sounds", s.unknown, "Loud sounds the box could not name")
                            if (s.threats > 0) OtherRow("Possible threats", s.threats, "Gunshots, chainsaws and similar", MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    if (picking) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= System.currentTimeMillis()
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { dayStr = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                    picking = false
                }) { Text("Show") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(pickerState) }
    }
}

/** Captures per hour across the day. */
@Composable
private fun ActivityChart(hours: IntArray) {
    val max = (hours.maxOrNull() ?: 0).coerceAtLeast(1)
    val peak = hours.indices.maxByOrNull { hours[it] } ?: 0
    val bar = MaterialTheme.colorScheme.primary
    val dim = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    val empty = MaterialTheme.colorScheme.surfaceContainerHighest
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            if (hours[peak] > 0) {
                Text(
                    "Busiest %02d:00–%02d:00 · %d captures".format(peak, (peak + 1) % 24, hours[peak]),
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(12.dp))
            }
            Canvas(Modifier.fillMaxWidth().height(84.dp)) {
                val gap = 3.dp.toPx()
                val w = (size.width - gap * 23) / 24
                hours.forEachIndexed { h, v ->
                    val hh = if (v == 0) 3.dp.toPx() else size.height * (0.08f + 0.92f * v / max)
                    drawRoundRect(
                        when { v == 0 -> empty; h == peak -> bar; else -> dim },
                        Offset(h * (w + gap), size.height - hh), Size(w, hh), CornerRadius(2.dp.toPx()),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            HourAxis()
        }
    }
}

@Composable
private fun SpeciesActivity(sp: SpeciesDay, max: Int) {
    val threatened = sp.iucn.isThreatened
    Column(Modifier.padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(sp.common.ifBlank { sp.scientific }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (sp.iucn != Iucn.NE && sp.iucnCode.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        IucnBadge(sp.iucn)
                    }
                }
                Text(
                    sp.scientific + if (sp.group != "bird") " · ${BoxFmt.group(sp.group)}" else "",
                    style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${sp.captures}", style = MaterialTheme.typography.titleMedium.merge(TabularNumbers))
                Text("best ${Fmt.percent(sp.best)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(6.dp))
        HourStrip(sp.hours, max, color = if (threatened) sp.iucn.bg else MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun CallTypes(types: Map<String, Int>) {
    val total = types.values.sum().coerceAtLeast(1)
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            types.entries.sortedByDescending { it.value }.forEach { (t, n) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(BoxFmt.callType(t), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(104.dp))
                    io.github.alazcelik.birdcall.ui.components.ConfidenceBar(
                        n.toFloat() / total, Modifier.weight(1f), color = MaterialTheme.colorScheme.secondary,
                    )
                    Text("$n", style = MaterialTheme.typography.labelLarge.merge(TabularNumbers), modifier = Modifier.width(40.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
            }
        }
    }
}

@Composable
private fun OtherRow(title: String, n: Int, body: String, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = color)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("$n", style = MaterialTheme.typography.titleMedium.merge(TabularNumbers), color = color)
    }
}
