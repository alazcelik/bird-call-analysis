package io.github.alazcelik.birdcall.ui.locate

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.Bearing
import io.github.alazcelik.birdcall.data.Iucn
import io.github.alazcelik.birdcall.location.Fix
import io.github.alazcelik.birdcall.location.Geo
import io.github.alazcelik.birdcall.location.GpsFix
import io.github.alazcelik.birdcall.location.Heading
import io.github.alazcelik.birdcall.location.LatLon
import io.github.alazcelik.birdcall.location.Observation
import io.github.alazcelik.birdcall.location.Triangulation
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.EmptyState
import io.github.alazcelik.birdcall.ui.components.IucnBadge
import io.github.alazcelik.birdcall.ui.components.SectionHeader
import io.github.alazcelik.birdcall.ui.log.openMap
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

private data class Target(val ix: Int, val name: String, val iucn: Iucn, val lastEntry: Long, val lastMs: Long)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocateScreen(initialSpecies: Int?, entryId: Long?, onBack: (() -> Unit)?) {
    val ctx = LocalContext.current
    val c = ctx.container
    val scope = rememberCoroutineScope()
    val logFlow = remember { c.log.entries() }
    val log by logFlow.collectAsStateWithLifecycle(emptyList())
    val fix by c.location.fix.collectAsStateWithLifecycle()
    val heading by c.compass.heading.collectAsStateWithLifecycle()

    val locGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    DisposableEffect(locGranted) {
        val held = locGranted && c.location.acquire()
        c.compass.acquire()
        onDispose {
            if (held) c.location.release()
            c.compass.release()
        }
    }

    val targets = remember(log) {
        log.filter { it.group.isAnimal }
            .groupBy { it.speciesIx }
            .map { (ix, es) -> es.maxBy { it.lastMs }.let { last -> Target(ix, last.commonName, last.iucn, last.id, last.lastMs) } }
            // Threatened species first, most recently heard first: that is usually the bird to go after.
            .sortedWith(compareByDescending<Target> { it.iucn.isThreatened }.thenByDescending { it.lastMs })
    }
    var targetIx by rememberSaveable { mutableStateOf(initialSpecies) }
    val target = targets.firstOrNull { it.ix == targetIx } ?: targets.firstOrNull()
    val bearingsFlow = remember(target?.ix) { target?.let { c.log.bearings(it.ix) } }
    val allBearings by (bearingsFlow ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsStateWithLifecycle(emptyList())
    // Birds move: only combine bearings from the same outing (within 3 h of the newest one).
    val bearings = remember(allBearings) {
        val newest = allBearings.maxOfOrNull { it.timeMs } ?: 0L
        allBearings.filter { newest - it.timeMs <= 3 * 3_600_000L }
    }
    val result = remember(bearings) { Triangulation.solve(bearings.map { Observation(LatLon(it.lat, it.lon), it.bearingDeg) }) }
    var manualDialog by remember { mutableStateOf(false) }

    fun addBearing(deg: Double, manual: Boolean) {
        val t = target ?: return
        val f = c.location.current(20_000)
        if (f == null) {
            Toast.makeText(ctx, "Waiting for a GPS fix. Stand in the open and try again.", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch(Dispatchers.IO) {
            c.log.addBearing(Bearing(0, t.ix, entryId ?: t.lastEntry, System.currentTimeMillis(), f.lat, f.lon, f.accuracyM, deg, manual))
        }
        Toast.makeText(ctx, "Bearing ${deg.roundToInt()}° saved", Toast.LENGTH_SHORT).show()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Locate") },
                navigationIcon = { onBack?.let { IconButton(onClick = it) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { pad ->
        if (targets.isEmpty()) {
            Box(Modifier.padding(top = pad.calculateTopPadding())) {
                EmptyState(
                    Icons.Outlined.Explore, "Nothing to locate yet",
                    "Species you hear appear here. Then take compass bearings toward the calls from two or more spots, and the app works out where the bird is.",
                )
            }
            return@Scaffold
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { TargetPicker(targets, target!!) { targetIx = it } }
            item { CompassCard(heading, fix, c.compass.available) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { heading?.let { addBearing(it.trueDeg, false) } },
                        enabled = heading != null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.MyLocation, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Take bearing")
                    }
                    OutlinedButton(onClick = { manualDialog = true }) {
                        Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Manual")
                    }
                }
                Text(
                    "Point the phone at the calling bird and tap Take bearing. Walk 30–100 m to the side and repeat. Two or more bearings give a position.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            item { ResultCard(result, bearings.size, fix, heading, target!!.name) }
            item { PlotCard(bearings, result, fix) }
            if (bearings.isNotEmpty()) {
                item { SectionHeader("Bearings") }
                items(bearings, key = { it.id }) { b ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${b.bearingDeg.roundToInt()}° ${Fmt.cardinal(b.bearingDeg)}" + if (b.manual) " · manual" else "",
                                style = MaterialTheme.typography.titleSmall.merge(TabularNumbers),
                            )
                            Text(
                                "${Fmt.time(b.timeMs)} · ${Fmt.coords(b.lat, b.lon)} ±${b.accuracyM.roundToInt()} m",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { scope.launch(Dispatchers.IO) { c.log.deleteBearing(b.id) } }) {
                            Icon(Icons.Outlined.DeleteOutline, "Delete bearing")
                        }
                    }
                }
            }
        }
    }

    if (manualDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { manualDialog = false },
            title = { Text("Enter a bearing") },
            text = {
                Column {
                    Text("Degrees from true north (0–359), e.g. from a hand-held compass.", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = text, onValueChange = { v -> text = v.filter { it.isDigit() || it == '.' }.take(5) },
                        suffix = { Text("°") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
            },
            confirmButton = {
                val v = text.toDoubleOrNull()
                TextButton(enabled = v != null && v >= 0 && v < 360, onClick = { manualDialog = false; addBearing(v!!, true) }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { manualDialog = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TargetPicker(targets: List<Target>, target: Target, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            value = target.name, onValueChange = {}, readOnly = true, label = { Text("Bird to locate") },
            leadingIcon = if (target.iucn != Iucn.NE) ({ IucnBadge(target.iucn, Modifier.padding(start = 12.dp)) }) else null,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            targets.forEach { t ->
                DropdownMenuItem(
                    text = { Text(t.name) },
                    trailingIcon = { if (t.iucn != Iucn.NE) IucnBadge(t.iucn) },
                    onClick = { open = false; onPick(t.ix) },
                )
            }
        }
    }
}

@Composable
private fun CompassCard(heading: Heading?, fix: GpsFix?, available: Boolean) {
    val measurer = rememberTextMeasurer()
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline
    val onSurface = MaterialTheme.colorScheme.onSurface
    val red = MaterialTheme.colorScheme.error
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(132.dp)) {
                val r = size.minDimension / 2
                val center = Offset(size.width / 2, size.height / 2)
                drawCircle(outline.copy(alpha = 0.4f), r - 2, center, style = Stroke(2.dp.toPx()))
                val h = heading?.trueDeg ?: 0.0
                rotate(-h.toFloat(), center) {
                    for (d in 0 until 360 step 15) {
                        val a = d * PI / 180
                        val len = if (d % 90 == 0) 12.dp.toPx() else if (d % 45 == 0) 8.dp.toPx() else 5.dp.toPx()
                        val o = Offset(center.x + (r - 4) * sin(a).toFloat(), center.y - (r - 4) * cos(a).toFloat())
                        val i = Offset(center.x + (r - 4 - len) * sin(a).toFloat(), center.y - (r - 4 - len) * cos(a).toFloat())
                        drawLine(if (d == 0) red else outline, i, o, strokeWidth = if (d % 90 == 0) 2.5f.dp.toPx() else 1.dp.toPx())
                    }
                    listOf("N" to 0, "E" to 90, "S" to 180, "W" to 270).forEach { (l, d) ->
                        val a = d * PI / 180
                        val p = Offset(center.x + (r - 26.dp.toPx()) * sin(a).toFloat(), center.y - (r - 26.dp.toPx()) * cos(a).toFloat())
                        label(measurer, l, p, if (l == "N") red else onSurface)
                    }
                }
                // Fixed pointer: where the phone points.
                val tip = Offset(center.x, center.y - r + 14.dp.toPx())
                val path = Path().apply {
                    moveTo(tip.x, tip.y)
                    lineTo(center.x - 9.dp.toPx(), center.y + 6.dp.toPx())
                    lineTo(center.x, center.y)
                    lineTo(center.x + 9.dp.toPx(), center.y + 6.dp.toPx())
                    close()
                }
                drawPath(path, primary)
            }
            Spacer(Modifier.width(16.dp))
            Column {
                if (heading == null) {
                    Text(if (available) "—" else "No compass", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        if (available) "Waiting for the compass…" else "This phone has no compass. Use Manual with a hand compass.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        "${heading.trueDeg.roundToInt()}° ${Fmt.cardinal(heading.trueDeg)}",
                        style = MaterialTheme.typography.headlineMedium.merge(TabularNumbers),
                    )
                    Text(
                        if (heading.upright) "Phone upright: the back camera points at the target"
                        else "Phone flat: the top edge points at the target",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!heading.declinationApplied) {
                        Text(
                            "No GPS fix yet: showing magnetic north, which can differ from true north by several degrees.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (heading.needsCalibration) {
                        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.WarningAmber, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.width(4.dp))
                            Text("Calibrate: move the phone in a figure 8", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                Text(
                    fix?.let { "GPS ±${it.accuracyM.roundToInt()} m" } ?: "Waiting for GPS…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

private fun DrawScope.label(m: TextMeasurer, text: String, center: Offset, color: Color) {
    val layout = m.measure(text, TextStyle(color = color, fontSize = 13.sp))
    drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f))
}

@Composable
private fun ResultCard(result: Fix, count: Int, fix: GpsFix?, heading: Heading?, name: String) {
    val ctx = LocalContext.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (result is Fix.Ok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            when (result) {
                is Fix.Failed -> {
                    Text(if (count == 0) "No bearings yet" else "$count bearing${if (count == 1) "" else "s"}", style = MaterialTheme.typography.titleMedium)
                    Text(result.reason, style = MaterialTheme.typography.bodyMedium)
                }
                is Fix.Ok -> {
                    val pos = result.position
                    Text("Estimated position", style = MaterialTheme.typography.labelLarge)
                    Text(Fmt.coords(pos.lat, pos.lon), style = MaterialTheme.typography.titleLarge.merge(TabularNumbers))
                    Text(
                        "Roughly ±${max(5, result.spreadM.roundToInt())} m · $count bearings",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    result.warnings.forEach {
                        Row(Modifier.padding(top = 6.dp)) {
                            Icon(Icons.Outlined.WarningAmber, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.width(6.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (fix != null) {
                        val d = Geo.distanceM(fix.latLon, pos)
                        val b = Geo.bearingDeg(fix.latLon, pos)
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val rel = heading?.let { Geo.turn(it.trueDeg, b) }
                            GuidanceArrow(rel?.toFloat() ?: b.toFloat(), Modifier.size(56.dp))
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(Fmt.distance(d), style = MaterialTheme.typography.headlineSmall.merge(TabularNumbers))
                                Text(
                                    when {
                                        rel == null -> "at ${b.roundToInt()}° ${Fmt.cardinal(b)}"
                                        abs(rel) < 10 -> "straight ahead"
                                        rel > 0 -> "turn right ${rel.roundToInt()}°"
                                        else -> "turn left ${(-rel).roundToInt()}°"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { openMap(ctx, pos.lat, pos.lon, name) }) {
                            Icon(Icons.Outlined.Map, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Map")
                        }
                        OutlinedButton(onClick = {
                            ctx.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Position", Fmt.coords(pos.lat, pos.lon)))
                            Toast.makeText(ctx, "Coordinates copied", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Copy")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuidanceArrow(angle: Float, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        rotate(angle) {
            val w = size.width
            val h = size.height
            val p = Path().apply {
                moveTo(w / 2, 0f)
                lineTo(w * 0.85f, h * 0.55f)
                lineTo(w * 0.6f, h * 0.55f)
                lineTo(w * 0.6f, h)
                lineTo(w * 0.4f, h)
                lineTo(w * 0.4f, h * 0.55f)
                lineTo(w * 0.15f, h * 0.55f)
                close()
            }
            drawPath(p, color)
        }
    }
}

/** Local map-free plot: you, bearing lines and the estimate, north up, with a scale bar. */
@Composable
private fun PlotCard(bearings: List<Bearing>, result: Fix, fix: GpsFix?) {
    if (bearings.isEmpty()) return
    val measurer = rememberTextMeasurer()
    val line = MaterialTheme.colorScheme.primary
    val you = MaterialTheme.colorScheme.tertiary
    val est = MaterialTheme.colorScheme.error
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(1.2f).padding(12.dp)) {
            val pts = buildList {
                bearings.forEach { add(LatLon(it.lat, it.lon)) }
                fix?.let { add(it.latLon) }
                (result as? Fix.Ok)?.let { add(it.position) }
            }
            val ref = LatLon(pts.map { it.lat }.average(), pts.map { it.lon }.average())
            val local = pts.map { Geo.toLocal(ref, it) }
            val span = max(40.0, local.maxOf { max(abs(it.x), abs(it.y)) }) * 1.3
            val scale = (minOf(size.width, size.height) / 2 / span).toFloat()
            fun toScreen(lat: Double, lon: Double): Offset {
                val p = Geo.toLocal(ref, LatLon(lat, lon))
                return Offset(size.width / 2 + p.x.toFloat() * scale, size.height / 2 - p.y.toFloat() * scale)
            }
            bearings.forEach { b ->
                val o = toScreen(b.lat, b.lon)
                val a = b.bearingDeg * PI / 180
                val len = (span * 3 * scale).toFloat()
                drawLine(line.copy(alpha = 0.7f), o, Offset(o.x + sin(a).toFloat() * len, o.y - cos(a).toFloat() * len), strokeWidth = 2.dp.toPx())
                drawCircle(line, 5.dp.toPx(), o)
            }
            fix?.let { drawCircle(you, 7.dp.toPx(), toScreen(it.lat, it.lon), style = Stroke(2.5f.dp.toPx())) }
            (result as? Fix.Ok)?.let {
                val p = toScreen(it.position.lat, it.position.lon)
                val r = max(8.dp.toPx(), (it.spreadM * scale).toFloat())
                drawCircle(est.copy(alpha = 0.18f), r, p)
                drawCircle(est, r, p, style = Stroke(2.dp.toPx()))
                drawCircle(est, 4.dp.toPx(), p)
            }
            // Scale bar and north
            val nice = listOf(10, 20, 50, 100, 200, 500, 1000, 2000, 5000).firstOrNull { it * scale > size.width / 6 } ?: 5000
            val y = size.height - 4.dp.toPx()
            drawLine(muted, Offset(0f, y), Offset(nice * scale, y), strokeWidth = 2.dp.toPx())
            label(measurer, if (nice >= 1000) "${nice / 1000} km" else "$nice m", Offset(nice * scale / 2, y - 10.dp.toPx()), muted)
            label(measurer, "N ↑", Offset(size.width - 14.dp.toPx(), 10.dp.toPx()), muted)
        }
    }
    Row(Modifier.padding(top = 6.dp, start = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Legend(line, "Bearings"); Legend(you, "You"); Legend(est, "Estimate")
    }
}

@Composable
private fun Legend(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(10.dp)) { drawCircle(color) }
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
