package io.github.alazcelik.birdcall.ui.box

import android.graphics.Bitmap
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.alazcelik.birdcall.box.BoxEvent
import io.github.alazcelik.birdcall.box.CaptureKind
import io.github.alazcelik.birdcall.box.Verdict
import io.github.alazcelik.birdcall.container
import io.github.alazcelik.birdcall.data.Iucn
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.components.IucnBadge
import io.github.alazcelik.birdcall.ui.components.SpectrogramColors
import io.github.alazcelik.birdcall.ui.components.bg
import io.github.alazcelik.birdcall.ui.theme.SpectrogramBackground
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import kotlin.math.roundToInt

internal val RecordRed = Color(0xFFE5483D)
internal val PausedAmber = Color(0xFFE3B341)
internal val OkGreen = Color(0xFF7CC48A)

internal object BoxFmt {
    fun uptime(s: Long): String = when {
        s >= 86_400 -> "${s / 86_400} d ${(s % 86_400) / 3600} h"
        s >= 3600 -> "${s / 3600} h ${(s % 3600) / 60} min"
        else -> "${(s / 60).coerceAtLeast(1)} min"
    }

    fun disk(mb: Long): String = if (mb >= 1024) "%.1f GB".format(mb / 1024.0) else "$mb MB"

    fun seconds(s: Float): String = if (s >= 60) "${(s / 60).toInt()} min ${(s % 60).roundToInt()} s" else "${s.roundToInt()} s"

    fun callType(t: String): String = when (t.lowercase()) {
        "song" -> "Song"
        "call" -> "Call"
        "flight" -> "Flight call"
        "alarm" -> "Alarm call"
        "begging" -> "Begging call"
        "drumming" -> "Drumming"
        else -> t.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    fun group(g: String): String = when (g) {
        "bird" -> "Bird"
        "mammal" -> "Mammal"
        "amphibian" -> "Amphibian"
        "insect" -> "Insect"
        "noise" -> "Sound"
        else -> "Unknown"
    }
}

/** Accent colour for a capture: IUCN colour if threatened, red for threat sounds, blue for watch list. */
@Composable
internal fun BoxEvent.accent(): Color? = when {
    kind == CaptureKind.THREAT -> MaterialTheme.colorScheme.error
    threatened -> iucn.bg
    watch -> MaterialTheme.colorScheme.tertiary
    else -> null
}

internal fun BoxEvent.subtitle(): String = when (kind) {
    CaptureKind.UNKNOWN -> "Not recognised"
    CaptureKind.THREAT -> "Possible threat"
    CaptureKind.SPECIES -> scientific
}

/** Loads a capture's spectrogram from the cache or the box. */
@Composable
internal fun rememberThumb(e: BoxEvent, connected: Boolean): Bitmap? {
    val repo = LocalContext.current.container.box
    val bmp by produceState<Bitmap?>(null, e.id, e.clip, connected) {
        if (e.clip) value = repo.thumbnail(e.id)
    }
    return bmp
}

/** Spectrogram "photo" of a capture, or a quiet placeholder. */
@Composable
internal fun Spectro(bitmap: Bitmap?, modifier: Modifier = Modifier, hasClip: Boolean = true) {
    Box(modifier.background(SpectrogramBackground)) {
        if (bitmap != null) {
            Image(
                bitmap.asImageBitmap(), null, contentScale = ContentScale.FillBounds,
                filterQuality = FilterQuality.Low, modifier = Modifier.matchParentSize(),
            )
        } else {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.GraphicEq, null, tint = Color.White.copy(alpha = 0.28f), modifier = Modifier.size(28.dp))
                if (!hasClip) Text("No clip", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.4f))
            }
        }
    }
}

/** Small dark pill laid over a spectrogram. */
@Composable
internal fun OverlayPill(text: String, modifier: Modifier = Modifier, color: Color = Color.Black.copy(alpha = 0.55f), content: Color = Color.White) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall.merge(TabularNumbers),
        fontWeight = FontWeight.SemiBold,
        color = content,
        maxLines = 1,
        modifier = modifier.background(color, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

internal val Verdict.icon: ImageVector?
    get() = when (this) {
        Verdict.CONFIRMED -> Icons.Outlined.CheckCircle
        Verdict.LIKELY -> Icons.Outlined.Done
        Verdict.DISPUTED -> Icons.Outlined.RemoveCircleOutline
        Verdict.PENDING -> Icons.Outlined.HourglassEmpty
        Verdict.NOT_CHECKABLE -> null
    }

@Composable
internal fun Verdict.color(): Color = when (this) {
    Verdict.CONFIRMED -> MaterialTheme.colorScheme.primary
    Verdict.LIKELY -> MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
    Verdict.DISPUTED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Camera-trap style card: the spectrogram as the photo, then what and when. */
@Composable
internal fun CaptureCard(
    e: BoxEvent,
    connected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fresh: Boolean = false,
    showDate: Boolean = false,
) {
    val accent = e.accent()
    val border = when {
        accent != null -> BorderStroke(1.5.dp, accent)
        fresh -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        else -> null
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = accent?.copy(alpha = 0.10f) ?: MaterialTheme.colorScheme.surfaceContainerLow,
        border = border,
        modifier = modifier,
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1.6f)) {
                Spectro(rememberThumb(e, connected), Modifier.matchParentSize(), e.clip)
                OverlayPill(
                    if (showDate) "${Fmt.dayLabel(Fmt.localDate(e.firstMs))} ${Fmt.time(e.firstMs)}" else Fmt.time(e.firstMs),
                    Modifier.align(Alignment.TopStart).padding(7.dp),
                )
                Row(Modifier.align(Alignment.TopEnd).padding(7.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (fresh) OverlayPill("NEW", color = MaterialTheme.colorScheme.primary, content = MaterialTheme.colorScheme.onPrimary)
                    if (e.threatened) IucnBadge(e.iucn)
                }
                when (e.kind) {
                    CaptureKind.THREAT -> Surface(
                        shape = CircleShape, color = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
                        modifier = Modifier.align(Alignment.BottomStart).padding(7.dp).size(24.dp),
                    ) { Icon(Icons.Outlined.WarningAmber, "Possible threat", Modifier.padding(4.dp)) }
                    CaptureKind.UNKNOWN -> Surface(
                        shape = CircleShape, color = Color.White.copy(alpha = 0.18f), contentColor = Color.White,
                        modifier = Modifier.align(Alignment.BottomStart).padding(7.dp).size(24.dp),
                    ) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, "Unknown sound", Modifier.padding(4.dp)) }
                    else -> if (e.watch) Surface(
                        shape = CircleShape, color = MaterialTheme.colorScheme.tertiary, contentColor = MaterialTheme.colorScheme.onTertiary,
                        modifier = Modifier.align(Alignment.BottomStart).padding(7.dp).size(24.dp),
                    ) { Icon(Icons.Outlined.Visibility, "On the watch list", Modifier.padding(4.dp)) }
                }
                if (e.clip && e.clipS > 0) OverlayPill(BoxFmt.seconds(e.clipS), Modifier.align(Alignment.BottomEnd).padding(7.dp))
            }
            Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 10.dp)) {
                Text(
                    e.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (e.kind == CaptureKind.THREAT) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    e.subtitle(),
                    style = MaterialTheme.typography.bodySmall,
                    fontStyle = if (e.kind == CaptureKind.SPECIES) FontStyle.Italic else FontStyle.Normal,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    val hasConf = e.confidence > 0f
                    if (hasConf) Text(Fmt.percent(e.confidence), style = MaterialTheme.typography.labelLarge.merge(TabularNumbers))
                    val extra = listOfNotNull(e.callType.takeIf { it.isNotBlank() }?.let { BoxFmt.callType(it) }, "${e.detections}×")
                    Text(
                        (if (hasConf) "  ·  " else "") + extra.joinToString("  ·  "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (e.kind == CaptureKind.SPECIES) e.verdict.icon?.let {
                        val tint = if (e.verdict == Verdict.PENDING) MaterialTheme.colorScheme.outline else e.verdict.color()
                        Icon(it, "Second opinion: ${e.verdict.label}", Modifier.size(16.dp), tint = tint)
                    }
                }
            }
        }
    }
}

/** Live input level, drawn in the spectrogram colours (quiet = forest, loud = gold). */
@Composable
internal fun LevelMeter(db: Float?, modifier: Modifier = Modifier, segments: Int = 28, height: Dp = 10.dp) {
    val lit = db?.let { (((it + 90f) / 70f).coerceIn(0f, 1f) * segments).roundToInt() } ?: 0
    Canvas(modifier.height(height)) {
        val gap = 3.dp.toPx()
        val w = (size.width - gap * (segments - 1)) / segments
        for (i in 0 until segments) {
            val on = i < lit
            val c = if (on) Color(SpectrogramColors.lut[(70 + i * 185 / segments).coerceAtMost(255)]) else Color.White.copy(alpha = 0.10f)
            drawRoundRect(c, Offset(i * (w + gap), 0f), Size(w, size.height), CornerRadius(2.dp.toPx()))
        }
    }
}

/** Pulsing dot for "recording". */
@Composable
internal fun PulseDot(color: Color, pulsing: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(14.dp), contentAlignment = Alignment.Center) {
        if (pulsing) {
            val t = rememberInfiniteTransition(label = "dot")
            val a by t.animateFloat(0.45f, 0f, infiniteRepeatable(tween(1200), RepeatMode.Restart), label = "a")
            val s by t.animateFloat(0.6f, 1f, infiniteRepeatable(tween(1200), RepeatMode.Restart), label = "s")
            Box(Modifier.size(14.dp * s).clip(CircleShape).background(color.copy(alpha = a)))
        }
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
    }
}

/** Phone-style signal bars (0–4). */
@Composable
internal fun SignalBars(bars: Int?, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val off = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier.size(width = 18.dp, height = 14.dp)) {
        val gap = 2.dp.toPx()
        val w = (size.width - gap * 3) / 4
        for (i in 0 until 4) {
            val h = size.height * (i + 1) / 4
            drawRoundRect(
                if (bars != null && i < bars) color else off,
                Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(1.dp.toPx()),
            )
        }
    }
}

/** A number with a label, like the Listen screen's tiles. */
@Composable
internal fun CountTile(label: String, value: String, modifier: Modifier = Modifier, highlight: Color? = null) {
    Surface(modifier = modifier.fillMaxHeight(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            Text(value, style = MaterialTheme.typography.headlineSmall.merge(TabularNumbers), color = highlight ?: MaterialTheme.colorScheme.onSurface, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
        }
    }
}

/** 24 small cells, one per hour, shaded by activity. */
@Composable
internal fun HourStrip(hours: IntArray, max: Int, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, height: Dp = 12.dp) {
    val empty = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier.fillMaxWidth().height(height)) {
        val gap = 2.dp.toPx()
        val w = (size.width - gap * 23) / 24
        for (h in 0 until 24) {
            val v = hours.getOrElse(h) { 0 }
            val c = if (v == 0) empty else color.copy(alpha = 0.25f + 0.75f * (v.toFloat() / max.coerceAtLeast(1)).coerceIn(0f, 1f))
            drawRoundRect(c, Offset(h * (w + gap), 0f), Size(w, size.height), CornerRadius(2.dp.toPx()))
        }
    }
}

/** Hour labels (00, 06, 12, 18) aligned with [HourStrip] / the activity chart. */
@Composable
internal fun HourAxis(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth()) {
        listOf("00", "06", "12", "18").forEach {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
internal fun IucnOrNothing(iucn: Iucn) { if (iucn != Iucn.NE) IucnBadge(iucn) }

/** Lets a row (e.g. a horizontal list) run to the screen edges through the parent's padding. */
internal fun Modifier.bleed(horizontal: Dp) = layout { measurable, constraints ->
    val px = horizontal.roundToPx()
    val p = measurable.measure(constraints.offset(horizontal = 2 * px))
    layout(p.width - 2 * px, p.height) { p.place(-px, 0) }
}
