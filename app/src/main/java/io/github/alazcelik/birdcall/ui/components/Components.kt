package io.github.alazcelik.birdcall.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.LocationSearching
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.alazcelik.birdcall.data.Iucn
import io.github.alazcelik.birdcall.location.GpsFix
import io.github.alazcelik.birdcall.ui.theme.SpectrogramBackground
import kotlinx.coroutines.flow.SharedFlow
import kotlin.math.roundToInt

val Iucn.bg get() = Color(color)
val Iucn.fg get() = Color(onColor)

/** IUCN Red List category chip in the official Red List colours. */
@Composable
fun IucnBadge(iucn: Iucn, modifier: Modifier = Modifier, expanded: Boolean = false) {
    Surface(color = iucn.bg, contentColor = iucn.fg, shape = RoundedCornerShape(4.dp), modifier = modifier) {
        Text(
            text = if (expanded) "${iucn.code} · ${iucn.label}" else iucn.code,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

/** Small outlined tag ("Possible", "Unusual here"). */
@Composable
fun Tag(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, icon: ImageVector? = null) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = Color.Transparent,
        contentColor = color,
        border = androidx.compose.foundation.BorderStroke(1.dp, color.copy(alpha = 0.5f)),
    ) {
        Row(Modifier.padding(horizontal = 5.dp, vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(12.dp))
                Spacer(Modifier.width(3.dp))
            }
            Text(text, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
fun ConfidenceBar(value: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Box(
        modifier
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(value.coerceIn(0f, 1f))
                .clip(RoundedCornerShape(2.dp))
                .background(color)
        )
    }
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
        )
        action?.invoke()
    }
}

@Composable
fun SpeciesTitle(name: String, scientific: String, iucn: Iucn?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (iucn != null && iucn != Iucn.NE) {
                Spacer(Modifier.width(8.dp))
                IucnBadge(iucn)
            }
        }
        if (scientific.isNotBlank() && scientific != name) {
            Text(
                scientific,
                style = MaterialTheme.typography.bodySmall,
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
fun GpsStatus(fix: GpsFix?, permitted: Boolean, modifier: Modifier = Modifier) {
    val (icon, text, color) = when {
        !permitted -> Triple(Icons.Outlined.LocationOff, "No location", MaterialTheme.colorScheme.error)
        fix == null || fix.ageMs() > 60_000 -> Triple(Icons.Outlined.LocationSearching, "Finding GPS", MaterialTheme.colorScheme.onSurfaceVariant)
        else -> Triple(
            Icons.Outlined.LocationOn, "±${fix.accuracyM.roundToInt()} m",
            if (fix.accuracyM <= 25) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
        )
    }
    Row(modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(18.dp), tint = color)
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** Colour map for spectrograms: night → forest → lichen → pale gold. */
object SpectrogramColors {
    private val stops = listOf(
        0f to 0xFF0E1410.toInt(),
        0.35f to 0xFF1E4630.toInt(),
        0.6f to 0xFF4E8A4F.toInt(),
        0.8f to 0xFFD9C25A.toInt(),
        1f to 0xFFFFF8DC.toInt(),
    )
    val lut = IntArray(256) { i ->
        val v = i / 255f
        val hi = stops.indexOfFirst { it.first >= v }.coerceAtLeast(1)
        val (p0, c0) = stops[hi - 1]
        val (p1, c1) = stops[hi]
        val t = ((v - p0) / (p1 - p0)).coerceIn(0f, 1f)
        fun ch(c: Int, s: Int) = (c shr s) and 0xFF
        fun mix(s: Int) = (ch(c0, s) + (ch(c1, s) - ch(c0, s)) * t).roundToInt()
        (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    fun color(db: Float, floor: Float, range: Float = 48f): Int =
        lut[(((db - floor) / range).coerceIn(0f, 1f) * 255).toInt()]

    /** Static spectrogram of a list of columns (for saved clips). */
    fun bitmap(columns: List<FloatArray>): Bitmap? {
        if (columns.isEmpty()) return null
        val h = columns[0].size
        val all = columns.flatMap { it.asIterable() }.sorted()
        val floor = all[(all.size * 0.2).toInt()]
        val bmp = Bitmap.createBitmap(columns.size, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(h)
        columns.forEachIndexed { x, c ->
            for (y in 0 until h) px[y] = color(c[h - 1 - y], floor)
            bmp.setPixels(px, 0, 1, x, 0, 1, h)
        }
        return bmp
    }
}

/** Live scrolling spectrogram (0–12 kHz), fed column by column from the listening service. */
@Composable
fun LiveSpectrogram(columns: SharedFlow<FloatArray>, modifier: Modifier = Modifier, height: Dp = 180.dp) {
    val w = 360
    val h = 192
    val bitmap = remember { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF0E1410.toInt()) } }
    val image = remember { bitmap.asImageBitmap() }
    var cursor by remember { mutableIntStateOf(0) }
    var frame by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(columns, lifecycle) {
        var floor = -100f
        val px = IntArray(h)
        // Only draw while visible; the service keeps listening in the background regardless.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        columns.collect { c ->
            // Track the background level so quiet and loud places both look right.
            val sorted = c.copyOf().also { it.sort() }
            floor += 0.03f * (sorted[sorted.size / 5] - floor)
            for (y in 0 until h) {
                val bin = ((h - 1 - y).toLong() * c.size / h).toInt()
                px[y] = SpectrogramColors.color(c[bin], floor + 3f)
            }
            bitmap.setPixels(px, 0, 1, cursor, 0, 1, h)
            cursor = (cursor + 1) % w
            frame++
        }
        }
    }
    Box(modifier.fillMaxWidth().height(height).background(SpectrogramBackground)) {
        Canvas(Modifier.matchParentSize()) {
            frame // redraw whenever a column arrives
            val dh = size.height.roundToInt()
            val split = ((w - cursor) * size.width / w).roundToInt()
            drawImage(image, IntOffset(cursor, 0), IntSize(w - cursor, h), IntOffset.Zero, IntSize(split, dh), filterQuality = FilterQuality.Low)
            if (cursor > 0) {
                drawImage(image, IntOffset.Zero, IntSize(cursor, h), IntOffset(split, 0), IntSize(size.width.roundToInt() - split, dh), filterQuality = FilterQuality.Low)
            }
        }
        // Frequency scale
        Column(Modifier.matchParentSize().padding(start = 6.dp, top = 4.dp, bottom = 4.dp), verticalArrangement = Arrangement.SpaceBetween) {
            listOf("12 kHz", "8", "4", "0").forEach {
                Text(it, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.55f))
            }
        }
    }
}
