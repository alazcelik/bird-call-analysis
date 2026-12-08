package io.github.alazcelik.birdcall.ui.locate

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.alazcelik.birdcall.data.Bearing
import io.github.alazcelik.birdcall.location.Fix
import io.github.alazcelik.birdcall.location.Geo
import io.github.alazcelik.birdcall.location.GpsFix
import io.github.alazcelik.birdcall.location.Heading
import io.github.alazcelik.birdcall.location.LatLon
import io.github.alazcelik.birdcall.ui.Fmt
import io.github.alazcelik.birdcall.ui.theme.TabularNumbers
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

private enum class MapMode { MAP, PLOT }

private const val TILE_MAP_MIN_ZOOM = 2.0

private fun isOnline(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}.getOrDefault(true)

@Composable
fun LocateMapCard(
    bearings: List<Bearing>,
    result: Fix,
    fix: GpsFix?,
    heading: Heading?,
    targetName: String,
    modifier: Modifier = Modifier,
) {
    if (bearings.isEmpty() && fix == null) return

    val ctx = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(MapMode.MAP) }
    var style by rememberSaveable { mutableStateOf(TileMapStyle.HYBRID) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val online = remember(ctx, mode, style, expanded) { isOnline(ctx) }
    val cycleStyle: () -> Unit = {
        style = TileMapStyle.entries[(style.ordinal + 1) % TileMapStyle.entries.size]
    }

    Column(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp)
                    .clip(RoundedCornerShape(20.dp)),
            ) {
                if (mode == MapMode.MAP) {
                    TileMapCanvas(
                        bearings = bearings,
                        result = result,
                        fix = fix,
                        heading = heading,
                        style = style,
                        online = online,
                        interactive = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    OfflinePlotCanvas(
                        bearings = bearings,
                        result = result,
                        fix = fix,
                        heading = heading,
                        interactive = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                ModeTogglePill(
                    mode = mode,
                    onSelect = { mode = it },
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                )

                Row(
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (mode == MapMode.MAP) {
                        LayerCyclePill(
                            label = style.label,
                            onClick = cycleStyle,
                        )
                    } else {
                        CompassRoseBadge()
                    }
                    OverlayIconButton(
                        icon = Icons.Outlined.OpenInFull,
                        contentDescription = "Expand map",
                        onClick = { expanded = true },
                    )
                }
            }
        }

        MapLegend(
            hasHeading = heading != null,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
    }

    if (expanded) {
        FullscreenMapDialog(
            bearings = bearings,
            result = result,
            fix = fix,
            heading = heading,
            targetName = targetName,
            online = online,
            mode = mode,
            onSelectMode = { mode = it },
            style = style,
            onCycleStyle = cycleStyle,
            onDismiss = { expanded = false },
        )
    }
}

@Composable
private fun FullscreenMapDialog(
    bearings: List<Bearing>,
    result: Fix,
    fix: GpsFix?,
    heading: Heading?,
    targetName: String,
    online: Boolean,
    mode: MapMode,
    onSelectMode: (MapMode) -> Unit,
    style: TileMapStyle,
    onCycleStyle: () -> Unit,
    onDismiss: () -> Unit,
) {
    val summary = remember(result, fix, bearings.size) {
        when {
            result is Fix.Ok && fix != null ->
                "${Fmt.distance(Geo.distanceM(fix.latLon, result.position))} · ±${max(5, result.spreadM.roundToInt())} m"
            result is Fix.Ok ->
                "±${max(5, result.spreadM.roundToInt())} m · ${bearings.size} bearing${if (bearings.size == 1) "" else "s"}"
            else ->
                "${bearings.size} bearing${if (bearings.size == 1) "" else "s"}"
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxSize()) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = targetName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ModeTogglePill(mode = mode, onSelect = onSelectMode, compact = true)
                        if (mode == MapMode.MAP) {
                            LayerCyclePill(label = style.label, onClick = onCycleStyle, compact = true)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Outlined.Close, "Close")
                        }
                    }
                }

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (mode == MapMode.MAP) {
                        TileMapCanvas(
                            bearings = bearings,
                            result = result,
                            fix = fix,
                            heading = heading,
                            style = style,
                            online = online,
                            interactive = true,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        OfflinePlotCanvas(
                            bearings = bearings,
                            result = result,
                            fix = fix,
                            heading = heading,
                            interactive = true,
                            modifier = Modifier.fillMaxSize(),
                        )
                        CompassRoseBadge(
                            modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                ) {
                    MapLegend(
                        hasHeading = heading != null,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TileMapCanvas(
    bearings: List<Bearing>,
    result: Fix,
    fix: GpsFix?,
    heading: Heading?,
    style: TileMapStyle,
    online: Boolean,
    interactive: Boolean,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val isDark = isSystemInDarkTheme()

    val plotBgColor = if (isDark) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerLowest
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val outline = MaterialTheme.colorScheme.outline
    val awayFg = MaterialTheme.colorScheme.surfaceContainerLowest

    val tileCache = remember(ctx) { TileCache.shared(ctx) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var tileRevision by remember { mutableIntStateOf(0) }

    val bounds = remember(bearings, result, fix) { LocateMapGeometry.computeBounds(bearings, result, fix) }
    val rays = remember(bearings, result) { LocateMapGeometry.buildRays(bearings, result) }
    var fitTrigger by remember { mutableIntStateOf(0) }
    val fitKey = remember(bearings, result, bearings.isEmpty() && fix != null) {
        Triple(bearings.map { it.id }, result, bearings.isEmpty() && fix != null)
    }

    BoxWithConstraints(modifier = modifier) {
        val widthPx = constraints.maxWidth.coerceAtLeast(1).toDouble()
        val heightPx = constraints.maxHeight.coerceAtLeast(1).toDouble()
        val tileSizePx = with(density) { 256.dp.toPx().toDouble() }
        val paddingPx = with(density) { (if (interactive) 56.dp else 40.dp).toPx().toDouble() }
        val maxZoom = style.maxTileZoom.toDouble().coerceAtLeast(TILE_MAP_MIN_ZOOM)

        fun wrapNx(nx: Double): Double = ((nx % 1.0) + 1.0) % 1.0

        fun clampNy(ny: Double, z: Double): Double {
            val worldPx = tileSizePx * 2.0.pow(z)
            val halfH = (heightPx / (2.0 * worldPx)).coerceAtMost(0.4999)
            return ny.coerceIn(halfH, 1.0 - halfH)
        }

        var centerNx by remember {
            mutableDoubleStateOf(
                bounds?.let { wrapNx(WebMercator.projectX(WebMercator.mercatorCenter(it).lon)) } ?: 0.5,
            )
        }
        var zoom by remember {
            mutableDoubleStateOf(
                bounds?.let {
                    WebMercator.fitZoom(it, widthPx, heightPx, tileSizePx, paddingPx)
                        .coerceIn(TILE_MAP_MIN_ZOOM, maxZoom)
                } ?: 15.0.coerceAtMost(maxZoom),
            )
        }
        var centerNy by remember {
            mutableDoubleStateOf(
                bounds?.let { clampNy(WebMercator.projectY(WebMercator.mercatorCenter(it).lat), zoom) } ?: 0.5,
            )
        }

        fun fitToBounds() {
            val b = bounds ?: return
            val c = WebMercator.mercatorCenter(b)
            val z = WebMercator.fitZoom(b, widthPx, heightPx, tileSizePx, paddingPx)
                .coerceIn(TILE_MAP_MIN_ZOOM, maxZoom)
            zoom = z
            centerNx = wrapNx(WebMercator.projectX(c.lon))
            centerNy = clampNy(WebMercator.projectY(c.lat), z)
        }

        LaunchedEffect(fitKey, fitTrigger, widthPx.toInt(), heightPx.toInt()) {
            fitToBounds()
        }

        LaunchedEffect(maxZoom) {
            if (zoom > maxZoom) {
                zoom = maxZoom
                centerNy = clampNy(centerNy, maxZoom)
            }
        }

        fun applyTransform(centroid: Offset, pan: Offset, zoomChange: Float) {
            val oldZoom = zoom
            val zoomDelta = if (zoomChange > 0f && zoomChange.isFinite()) {
                ln(zoomChange.toDouble()) / ln(2.0)
            } else {
                0.0
            }
            val nextZoom = (oldZoom + zoomDelta).coerceIn(TILE_MAP_MIN_ZOOM, maxZoom)
            val worldPxOld = tileSizePx * 2.0.pow(oldZoom)
            val worldPxNew = tileSizePx * 2.0.pow(nextZoom)
            val wx = centerNx + (centroid.x.toDouble() - pan.x.toDouble() - widthPx / 2.0) / worldPxOld
            val wy = centerNy + (centroid.y.toDouble() - pan.y.toDouble() - heightPx / 2.0) / worldPxOld
            zoom = nextZoom
            centerNx = wrapNx(wx - (centroid.x.toDouble() - widthPx / 2.0) / worldPxNew)
            centerNy = clampNy(wy - (centroid.y.toDouble() - heightPx / 2.0) / worldPxNew, nextZoom)
        }

        val gestureModifier = Modifier
            .pointerInput(widthPx, heightPx, maxZoom, tileSizePx) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var panSum = Offset.Zero
                    var zoomSum = 1f
                    var pastTouchSlop = false

                    do {
                        val event = awaitPointerEvent()
                        val canceled = event.changes.any { it.isConsumed }
                        if (!canceled) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val pointerCount = event.changes.count { it.pressed }

                            if (!pastTouchSlop) {
                                zoomSum *= zoomChange
                                panSum += panChange
                                val centroidSize = event.calculateCentroidSize(useCurrent = false)
                                val zoomMotion = abs(1f - zoomSum) * centroidSize
                                val panMotion = panSum.getDistance()
                                if (pointerCount > 1 || zoomMotion > touchSlop || panMotion >= touchSlop * 0.75f) {
                                    pastTouchSlop = true
                                }
                            }

                            if (pastTouchSlop) {
                                val centroid = event.calculateCentroid(useCurrent = true)
                                if (centroid != Offset.Unspecified && (zoomChange != 1f || panChange != Offset.Zero)) {
                                    applyTransform(centroid, panChange, zoomChange)
                                }
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) {
                                        change.consume()
                                    }
                                }
                            }
                        }
                    } while (!canceled && event.changes.any { it.pressed })
                }
            }
            .pointerInput(widthPx, heightPx, maxZoom, tileSizePx) {
                detectTapGestures(
                    onDoubleTap = { tapOffset ->
                        val nextZoom = (zoom + 1.0).coerceIn(TILE_MAP_MIN_ZOOM, maxZoom)
                        if (nextZoom != zoom) {
                            val worldPxOld = tileSizePx * 2.0.pow(zoom)
                            val worldPxNew = tileSizePx * 2.0.pow(nextZoom)
                            val wx = centerNx + (tapOffset.x.toDouble() - widthPx / 2.0) / worldPxOld
                            val wy = centerNy + (tapOffset.y.toDouble() - heightPx / 2.0) / worldPxOld
                            zoom = nextZoom
                            centerNx = wrapNx(wx - (tapOffset.x.toDouble() - widthPx / 2.0) / worldPxNew)
                            centerNy = clampNy(wy - (tapOffset.y.toDouble() - heightPx / 2.0) / worldPxNew, nextZoom)
                        }
                    },
                )
            }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .then(gestureModifier),
        ) {
            if (tileRevision < 0 || size.width <= 1f || size.height <= 1f) return@Canvas

            val worldPx = tileSizePx * 2.0.pow(zoom)

            fun worldToScreen(nx: Double, ny: Double): Offset {
                var dx = nx - centerNx
                if (dx > 0.5) dx -= 1.0
                if (dx < -0.5) dx += 1.0
                return Offset(
                    x = (widthPx / 2.0 + dx * worldPx).toFloat(),
                    y = (heightPx / 2.0 + (ny - centerNy) * worldPx).toFloat(),
                )
            }

            // 1. Background & faint fallback grid
            val bg = if (style.darkBackground) Color(0xFF141B17) else plotBgColor
            drawRect(bg)

            val fallbackGridColor = outlineVariant.copy(alpha = if (style.darkBackground) 0.14f else 0.30f)
            val gridSpacingPx = 64.dp.toPx()
            val offX = (((widthPx / 2.0 - centerNx * worldPx) % gridSpacingPx) + gridSpacingPx) % gridSpacingPx
            val offY = (((heightPx / 2.0 - centerNy * worldPx) % gridSpacingPx) + gridSpacingPx) % gridSpacingPx
            var gx = offX.toFloat()
            while (gx <= size.width) {
                drawLine(fallbackGridColor, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1.dp.toPx())
                gx += gridSpacingPx
            }
            var gy = offY.toFloat()
            while (gy <= size.height) {
                drawLine(fallbackGridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1.dp.toPx())
                gy += gridSpacingPx
            }

            // 2. Raster tile layers
            val leftNx = centerNx - widthPx / (2.0 * worldPx)
            val rightNx = centerNx + widthPx / (2.0 * worldPx)
            val topNy = centerNy - heightPx / (2.0 * worldPx)
            val bottomNy = centerNy + heightPx / (2.0 * worldPx)

            for (layer in style.layers) {
                val tileZ = floor(zoom).toInt().coerceIn(layer.minZoom, layer.maxZoom)
                val n = 1 shl tileZ
                val tilePxAtZ = worldPx / n.toDouble()
                val txMin = floor(leftNx * n).toInt()
                val txMax = floor(rightNx * n).toInt()
                val tyMin = floor(topNy * n).toInt()
                val tyMax = floor(bottomNy * n).toInt()

                for (ty in tyMin..tyMax) {
                    if (ty !in 0 until n) continue
                    val top = heightPx / 2.0 + ((ty.toDouble() / n.toDouble()) - centerNy) * worldPx
                    val bottom = top + tilePxAtZ
                    val dstY = floor(top).toInt()
                    val dstH = (ceil(bottom).toInt() - dstY).coerceAtLeast(1)

                    for (tx in txMin..txMax) {
                        val left = widthPx / 2.0 + ((tx.toDouble() / n.toDouble()) - centerNx) * worldPx
                        val right = left + tilePxAtZ
                        val dstX = floor(left).toInt()
                        val dstW = (ceil(right).toInt() - dstX).coerceAtLeast(1)
                        val wrappedTx = ((tx % n) + n) % n
                        val key = TileKey(layer, tileZ, wrappedTx, ty)
                        val bmp = tileCache.getMemory(key)
                        if (bmp != null) {
                            drawImage(
                                image = bmp,
                                srcOffset = IntOffset.Zero,
                                srcSize = IntSize(bmp.width, bmp.height),
                                dstOffset = IntOffset(dstX, dstY),
                                dstSize = IntSize(dstW, dstH),
                                filterQuality = FilterQuality.Medium,
                            )
                        } else {
                            tileCache.request(key) {
                                mainHandler.post { tileRevision++ }
                            }
                            if (!layer.isOverlay) {
                                tileCache.findParentFallback(key)?.let { fb ->
                                    drawImage(
                                        image = fb.bitmap,
                                        srcOffset = IntOffset(fb.srcX, fb.srcY),
                                        srcSize = IntSize(fb.srcW, fb.srcH),
                                        dstOffset = IntOffset(dstX, dstY),
                                        dstSize = IntSize(dstW, dstH),
                                        filterQuality = FilterQuality.Medium,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. Vector overlays
            val centerLat = WebMercator.unproject(centerNx, centerNy).lat
            val pxPerM = (1.0 / WebMercator.metersPerPx(centerLat, zoom, tileSizePx).coerceAtLeast(1e-6)).toFloat()

            val casingColor = if (style.darkBackground) Color(0xBB0D1310) else Color.White.copy(alpha = 0.88f)
            val activeRayColor = if (style.darkBackground) Color(0xFFFFCA28) else Color(0xFF1F5B33)
            val awayRayColor = if (style.darkBackground) Color(0xFFB0BEC5) else Color(0xFF607D8B)
            val aimColor = if (style.darkBackground) Color(0xFF4FC3F7) else Color(0xFF0277BD)
            val uncertaintyColor = if (style.darkBackground) Color(0xFFFF5252) else Color(0xFFD32F2F)
            val pillBgColor = if (style.darkBackground) Color(0xEB141B17) else Color.White.copy(alpha = 0.94f)

            // 3a. GPS accuracy halo + heading cone + dashed aim line
            val youScreen = fix?.let { worldToScreen(WebMercator.projectX(it.lon), WebMercator.projectY(it.lat)) }
            if (fix != null && youScreen != null) {
                val accPx = max(10.dp.toPx(), fix.accuracyM * pxPerM)
                drawCircle(
                    color = tertiary.copy(alpha = if (style.darkBackground) 0.22f else 0.14f),
                    radius = accPx,
                    center = youScreen,
                )
                if (heading != null) {
                    val wedgeR = 52.dp.toPx()
                    drawArc(
                        color = (if (style.darkBackground) aimColor else tertiary).copy(alpha = 0.26f),
                        startAngle = heading.trueDeg.toFloat() - 90f - 14f,
                        sweepAngle = 28f,
                        useCenter = true,
                        topLeft = Offset(youScreen.x - wedgeR, youScreen.y - wedgeR),
                        size = Size(wedgeR * 2f, wedgeR * 2f),
                    )
                    val aimLenM = if (result is Fix.Ok) {
                        Geo.distanceM(fix.latLon, result.position).coerceIn(120.0, 1200.0)
                    } else {
                        250.0
                    }
                    val aimEnd = Geo.destination(fix.latLon, heading.trueDeg, aimLenM)
                    val aimEndScreen = worldToScreen(WebMercator.projectX(aimEnd.lon), WebMercator.projectY(aimEnd.lat))
                    val aimDash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                    drawLine(
                        color = casingColor,
                        start = youScreen,
                        end = aimEndScreen,
                        strokeWidth = 3.6.dp.toPx(),
                        cap = StrokeCap.Round,
                        pathEffect = aimDash,
                    )
                    drawLine(
                        color = aimColor.copy(alpha = 0.92f),
                        start = youScreen,
                        end = aimEndScreen,
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        pathEffect = aimDash,
                    )
                }
            }

            // 3b. Cased bearing rays + directional chevrons
            val rayDash = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))
            rays.forEach { ray ->
                val start = worldToScreen(WebMercator.projectX(ray.origin.lon), WebMercator.projectY(ray.origin.lat))
                val end = worldToScreen(WebMercator.projectX(ray.end.lon), WebMercator.projectY(ray.end.lat))
                val dash = if (ray.bearing.manual || ray.pointsAway) rayDash else null
                drawLine(
                    color = casingColor,
                    start = start,
                    end = end,
                    strokeWidth = 4.6.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = dash,
                )
                val rayColor = if (ray.pointsAway) awayRayColor else activeRayColor
                drawLine(
                    color = rayColor,
                    start = start,
                    end = end,
                    strokeWidth = 2.4.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = dash,
                )

                val dx = end.x - start.x
                val dy = end.y - start.y
                val segLenPx = hypot(dx, dy)
                if (segLenPx > 28.dp.toPx()) {
                    val clip = clipToRect(start, end, 0f, 0f, size.width, size.height)
                    if (clip != null) {
                        val (t0, t1) = clip
                        val t = when {
                            t0 == 0f && t1 == 1f ->
                                if (segLenPx < 120.dp.toPx()) (56.dp.toPx() / segLenPx).coerceAtMost(0.65f) else 0.48f
                            (t1 - t0) * segLenPx > 36.dp.toPx() ->
                                t0 + (t1 - t0) * 0.48f
                            else -> -1f
                        }
                        if (t > 0f) {
                            val ux = dx / segLenPx
                            val uy = dy / segLenPx
                            val px = -uy
                            val py = ux
                            val c = Offset(start.x + dx * t, start.y + dy * t)
                            val arrowSize = 5.dp.toPx()
                            val wingSpread = 4.2.dp.toPx()
                            val chevron = Path().apply {
                                moveTo(c.x - ux * arrowSize + px * wingSpread, c.y - uy * arrowSize + py * wingSpread)
                                lineTo(c.x + ux * arrowSize * 0.6f, c.y + uy * arrowSize * 0.6f)
                                lineTo(c.x - ux * arrowSize - px * wingSpread, c.y - uy * arrowSize - py * wingSpread)
                            }
                            drawPath(
                                path = chevron,
                                color = casingColor,
                                style = Stroke(width = 3.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                            drawPath(
                                path = chevron,
                                color = rayColor,
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }
                    }
                }
            }

            // 3c. Uncertainty circle + reticle + ±... m callout outside spreadR
            if (result is Fix.Ok) {
                val estScreen = worldToScreen(WebMercator.projectX(result.position.lon), WebMercator.projectY(result.position.lat))
                val spreadR = max(14.dp.toPx(), result.spreadM.toFloat() * pxPerM)
                drawCircle(
                    color = uncertaintyColor.copy(alpha = if (style.darkBackground) 0.22f else 0.16f),
                    radius = spreadR,
                    center = estScreen,
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.85f),
                    radius = spreadR,
                    center = estScreen,
                    style = Stroke(width = 3.6.dp.toPx()),
                )
                drawCircle(
                    color = uncertaintyColor,
                    radius = spreadR,
                    center = estScreen,
                    style = Stroke(width = 2.dp.toPx()),
                )

                val tickIn = 7.5.dp.toPx()
                val tickOut = 12.5.dp.toPx()
                drawLine(Color.White, Offset(estScreen.x, estScreen.y - tickIn), Offset(estScreen.x, estScreen.y - tickOut), strokeWidth = 3.2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(Color.White, Offset(estScreen.x, estScreen.y + tickIn), Offset(estScreen.x, estScreen.y + tickOut), strokeWidth = 3.2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(Color.White, Offset(estScreen.x - tickIn, estScreen.y), Offset(estScreen.x - tickOut, estScreen.y), strokeWidth = 3.2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(Color.White, Offset(estScreen.x + tickIn, estScreen.y), Offset(estScreen.x + tickOut, estScreen.y), strokeWidth = 3.2.dp.toPx(), cap = StrokeCap.Round)

                drawLine(uncertaintyColor, Offset(estScreen.x, estScreen.y - tickIn), Offset(estScreen.x, estScreen.y - tickOut), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(uncertaintyColor, Offset(estScreen.x, estScreen.y + tickIn), Offset(estScreen.x, estScreen.y + tickOut), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(uncertaintyColor, Offset(estScreen.x - tickIn, estScreen.y), Offset(estScreen.x - tickOut, estScreen.y), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(uncertaintyColor, Offset(estScreen.x + tickIn, estScreen.y), Offset(estScreen.x + tickOut, estScreen.y), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)

                drawCircle(Color.White, radius = 7.dp.toPx(), center = estScreen)
                drawCircle(uncertaintyColor, radius = 4.5.dp.toPx(), center = estScreen)

                if (estScreen.x in -40f..(size.width + 40f) && estScreen.y in -40f..(size.height + 40f)) {
                    val estLabel = "±${max(5, result.spreadM.roundToInt())} m"
                    val estLayout = measurer.measure(
                        estLabel,
                        TextStyle(
                            color = uncertaintyColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                    val hPad = 7.dp.toPx()
                    val vPad = 3.dp.toPx()
                    val pillW = estLayout.size.width + hPad * 2f
                    val pillH = estLayout.size.height + vPad * 2f
                    val safeTop = 52.dp.toPx()
                    val safeBottom = size.height - 56.dp.toPx()
                    val offsetFromCircle = max(16.dp.toPx(), spreadR + 5.dp.toPx())
                    val rawY = estScreen.y - offsetFromCircle - pillH
                    val preferredY = if (rawY >= safeTop) rawY else estScreen.y + offsetFromCircle
                    val pillY = preferredY.coerceIn(
                        safeTop,
                        max(safeTop, safeBottom - pillH),
                    )
                    val rightMargin = if (pillY > size.height - 130.dp.toPx()) 56.dp.toPx() else 10.dp.toPx()
                    val pillX = (estScreen.x - pillW / 2f).coerceIn(
                        10.dp.toPx(),
                        max(10.dp.toPx(), size.width - pillW - rightMargin),
                    )
                    drawRoundRect(
                        color = pillBgColor,
                        topLeft = Offset(pillX, pillY),
                        size = Size(pillW, pillH),
                        cornerRadius = CornerRadius(pillH / 2f),
                    )
                    drawRoundRect(
                        color = uncertaintyColor.copy(alpha = 0.55f),
                        topLeft = Offset(pillX, pillY),
                        size = Size(pillW, pillH),
                        cornerRadius = CornerRadius(pillH / 2f),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    drawText(estLayout, topLeft = Offset(pillX + hPad, pillY + vPad))
                }
            }

            // 3d. Your blue dot
            if (youScreen != null) {
                drawCircle(Color.White, radius = 9.dp.toPx(), center = youScreen)
                drawCircle(tertiary, radius = 6.5.dp.toPx(), center = youScreen)
            }

            // 3e. Numbered observer pins
            val pinRadius = 11.dp.toPx()
            val pinStroke = 2.dp.toPx()
            rays.forEach { ray ->
                val pinCenter = worldToScreen(WebMercator.projectX(ray.origin.lon), WebMercator.projectY(ray.origin.lat))
                val pinFill = if (ray.pointsAway) outline else primary
                val pinTextColor = if (ray.pointsAway) awayFg else onPrimary
                drawCircle(pinFill, radius = pinRadius, center = pinCenter)
                drawCircle(Color.White, radius = pinRadius, center = pinCenter, style = Stroke(width = pinStroke))
                val labelLayout = measurer.measure(
                    ray.number.toString(),
                    TextStyle(
                        color = pinTextColor,
                        fontSize = 11.dp.toSp(),
                        fontWeight = FontWeight.Bold,
                    ),
                )
                drawText(
                    labelLayout,
                    topLeft = Offset(
                        pinCenter.x - labelLayout.size.width / 2f,
                        pinCenter.y - labelLayout.size.height / 2f,
                    ),
                )
            }
        }

        // Bottom-start overlay: live scale bar + attribution pill
        val centerLat = WebMercator.unproject(centerNx, centerNy).lat
        val metersPerPx = WebMercator.metersPerPx(centerLat, zoom, tileSizePx).coerceAtLeast(1e-6)
        val visibleWidthM = widthPx * metersPerPx
        val barM = LocateMapGeometry.niceScaleBarM(visibleWidthM)
        val barPx = (barM / metersPerPx).toFloat().coerceIn(18f, max(18f, widthPx.toFloat() * 0.42f))
        val barWidthDp = with(density) { barPx.toDp() }
        val overlayPad = if (interactive) 12.dp else 10.dp

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = overlayPad, bottom = overlayPad, end = overlayPad + 48.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ScaleBarPill(
                barWidthDp = barWidthDp,
                label = LocateMapGeometry.formatMeters(barM),
            )
            AttributionPill(
                text = if (online) style.attribution else "${style.attribution} · Offline",
            )
        }

        // Bottom-end overlay: compact vertical control stack (+, -, Fit)
        MapControlStack(
            canZoomIn = zoom < maxZoom - 0.01,
            canZoomOut = zoom > TILE_MAP_MIN_ZOOM + 0.01,
            canFit = bounds != null,
            onZoomIn = {
                val nextZoom = (zoom + 1.0).coerceIn(TILE_MAP_MIN_ZOOM, maxZoom)
                zoom = nextZoom
                centerNy = clampNy(centerNy, nextZoom)
            },
            onZoomOut = {
                val nextZoom = (zoom - 1.0).coerceIn(TILE_MAP_MIN_ZOOM, maxZoom)
                zoom = nextZoom
                centerNy = clampNy(centerNy, nextZoom)
            },
            onFit = { fitTrigger++ },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(overlayPad),
        )
    }
}

@Composable
private fun OfflinePlotCanvas(
    bearings: List<Bearing>,
    result: Fix,
    fix: GpsFix?,
    heading: Heading?,
    interactive: Boolean,
    modifier: Modifier = Modifier,
) {
    val isDark = isSystemInDarkTheme()
    val bgColor = if (isDark) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerLowest
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f)
    val ringColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val errorColor = MaterialTheme.colorScheme.error
    val outline = MaterialTheme.colorScheme.outline
    val awayFg = MaterialTheme.colorScheme.surfaceContainerLowest
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val surfaceColor = MaterialTheme.colorScheme.surface
    val haloColor = if (isDark) surfaceColor else Color.White
    val aimColor = if (isDark) Color(0xFF4FC3F7) else Color(0xFF0288D1)

    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val rays = remember(bearings, result) { LocateMapGeometry.buildRays(bearings, result) }

    var userZoom by remember { mutableFloatStateOf(1f) }
    var userPanX by remember { mutableFloatStateOf(0f) }
    var userPanY by remember { mutableFloatStateOf(0f) }

    BoxWithConstraints(modifier = modifier) {
        val widthPx = constraints.maxWidth.coerceAtLeast(1).toFloat()
        val heightPx = constraints.maxHeight.coerceAtLeast(1).toFloat()
        val aspectRatio = (widthPx / heightPx).toDouble()
        val vp = remember(bearings, result, fix, aspectRatio) {
            LocateMapGeometry.computePlotViewport(bearings, result, fix, aspectRatio)
        }
        val pxPerM = (widthPx / (2.0 * vp.halfWidthM)).toFloat() * userZoom
        val viewCenterX = vp.centerX - userPanX / pxPerM
        val viewCenterY = vp.centerY + userPanY / pxPerM

        val gestureModifier = if (interactive) {
            Modifier.pointerInput(widthPx, heightPx) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val nextZoom = (userZoom * zoom).coerceIn(0.5f, 6f)
                    val scaleChange = nextZoom / userZoom
                    val maxPan = max(widthPx, heightPx) * nextZoom * 1.5f
                    val cx = centroid.x - widthPx / 2f
                    val cy = centroid.y - heightPx / 2f
                    userPanX = (userPanX * scaleChange + cx * (1f - scaleChange) + pan.x).coerceIn(-maxPan, maxPan)
                    userPanY = (userPanY * scaleChange + cy * (1f - scaleChange) + pan.y).coerceIn(-maxPan, maxPan)
                    userZoom = nextZoom
                }
            }
        } else {
            Modifier
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .then(gestureModifier),
        ) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas

            fun toScreen(lat: Double, lon: Double): Offset {
                val p = Geo.toLocal(vp.ref, LatLon(lat, lon))
                return Offset(
                    x = size.width / 2f + ((p.x - viewCenterX).toFloat() * pxPerM),
                    y = size.height / 2f - ((p.y - viewCenterY).toFloat() * pxPerM),
                )
            }

            // 1. Paper/terrain background
            drawRect(bgColor)

            // 2. Metric grid
            val visibleSpanM = minOf(vp.halfWidthM, vp.halfHeightM) * 2.0 / userZoom
            val gridStep = LocateMapGeometry.niceGridStepM(visibleSpanM).toDouble().coerceAtLeast(1.0)
            val visHalfW = (size.width / 2f) / pxPerM
            val visHalfH = (size.height / 2f) / pxPerM
            val minX = viewCenterX - visHalfW
            val maxX = viewCenterX + visHalfW
            val minY = viewCenterY - visHalfH
            val maxY = viewCenterY + visHalfH

            var gx = floor(minX / gridStep) * gridStep
            while (gx <= maxX) {
                val sx = size.width / 2f + ((gx - viewCenterX).toFloat() * pxPerM)
                drawLine(gridColor, Offset(sx, 0f), Offset(sx, size.height), strokeWidth = 1.dp.toPx())
                gx += gridStep
            }
            var gy = floor(minY / gridStep) * gridStep
            while (gy <= maxY) {
                val sy = size.height / 2f - ((gy - viewCenterY).toFloat() * pxPerM)
                drawLine(gridColor, Offset(0f, sy), Offset(size.width, sy), strokeWidth = 1.dp.toPx())
                gy += gridStep
            }

            // 3. Concentric range rings
            val ringCenterLatLon = when {
                result is Fix.Ok -> result.position
                fix != null && (bearings.isEmpty() || Geo.distanceM(fix.latLon, vp.ref) <= 10_000.0) -> fix.latLon
                else -> vp.ref
            }
            val ringCenter = toScreen(ringCenterLatLon.lat, ringCenterLatLon.lon)
            val ringDash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))
            val safeLabelLeft = 14.dp.toPx()
            val safeLabelRight = size.width - 14.dp.toPx()
            val safeLabelTop = 50.dp.toPx()
            val safeLabelBottom = size.height - 44.dp.toPx()
            val topLeftBlockRight = 130.dp.toPx()
            val topRightBlockLeft = size.width - 110.dp.toPx()
            val topBlockBottom = 56.dp.toPx()
            val youScreen = fix?.let { toScreen(it.lat, it.lon) }
            val occupiedPts = buildList {
                rays.forEach { add(toScreen(it.origin.lat, it.origin.lon)) }
                youScreen?.let { add(it) }
                if (result is Fix.Ok) add(toScreen(result.position.lat, result.position.lon))
            }
            val minPinClearance = 16.dp.toPx()

            for (k in 1..3) {
                val rM = (k * gridStep).toInt()
                val rPx = rM * pxPerM
                if (rPx < 8.dp.toPx()) continue
                drawCircle(
                    color = ringColor,
                    radius = rPx,
                    center = ringCenter,
                    style = Stroke(width = 1.dp.toPx(), pathEffect = ringDash),
                )
                if (rPx > 32.dp.toPx()) {
                    val labelLayout = measurer.measure(
                        LocateMapGeometry.formatMeters(rM),
                        TextStyle(
                            color = mutedText.copy(alpha = 0.85f),
                            fontSize = 10.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                    val lw = labelLayout.size.width.toFloat()
                    val lh = labelLayout.size.height.toFloat()
                    val candidates = listOf(
                        Offset(ringCenter.x + rPx * 0.7071f, ringCenter.y - rPx * 0.7071f),
                        Offset(ringCenter.x + rPx, ringCenter.y),
                        Offset(ringCenter.x + rPx * 0.7071f, ringCenter.y + rPx * 0.7071f),
                        Offset(ringCenter.x + rPx * 0.3827f, ringCenter.y + rPx * 0.9239f),
                        Offset(ringCenter.x, ringCenter.y + rPx),
                        Offset(ringCenter.x - rPx * 0.7071f, ringCenter.y + rPx * 0.7071f),
                        Offset(ringCenter.x - rPx, ringCenter.y),
                        Offset(ringCenter.x - rPx * 0.7071f, ringCenter.y - rPx * 0.7071f),
                    )
                    val chosen = candidates.firstNotNullOfOrNull { anchor ->
                        val lx = anchor.x - lw / 2f
                        val ly = anchor.y - lh / 2f
                        val inBounds = lx >= safeLabelLeft && lx + lw <= safeLabelRight &&
                            ly >= safeLabelTop && ly + lh <= safeLabelBottom
                        val hitsTopLeft = lx < topLeftBlockRight && ly < topBlockBottom
                        val hitsTopRight = lx + lw > topRightBlockLeft && ly < topBlockBottom
                        val hitsPoint = occupiedPts.any { pt ->
                            val cx = pt.x.coerceIn(lx, lx + lw)
                            val cy = pt.y.coerceIn(ly, ly + lh)
                            hypot(pt.x - cx, pt.y - cy) < minPinClearance
                        }
                        if (inBounds && !hitsTopLeft && !hitsTopRight && !hitsPoint) Offset(lx, ly) else null
                    }
                    if (chosen != null) {
                        drawRoundRect(
                            color = bgColor.copy(alpha = 0.82f),
                            topLeft = Offset(chosen.x - 3.dp.toPx(), chosen.y - 1.dp.toPx()),
                            size = Size(lw + 6.dp.toPx(), lh + 2.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx()),
                        )
                        drawText(labelLayout, topLeft = chosen)
                    }
                }
            }

            // 4. GPS accuracy halo & live heading cone
            if (fix != null && youScreen != null) {
                val accPx = max(10.dp.toPx(), fix.accuracyM * pxPerM)
                drawCircle(tertiary.copy(alpha = 0.14f), radius = accPx, center = youScreen)
                if (heading != null) {
                    val wedgeR = 52.dp.toPx()
                    drawArc(
                        color = tertiary.copy(alpha = 0.22f),
                        startAngle = heading.trueDeg.toFloat() - 90f - 14f,
                        sweepAngle = 28f,
                        useCenter = true,
                        topLeft = Offset(youScreen.x - wedgeR, youScreen.y - wedgeR),
                        size = Size(wedgeR * 2f, wedgeR * 2f),
                    )
                    val aimLenM = if (result is Fix.Ok) {
                        Geo.distanceM(fix.latLon, result.position).coerceIn(120.0, 1200.0)
                    } else {
                        250.0
                    }
                    val aimEnd = Geo.destination(fix.latLon, heading.trueDeg, aimLenM)
                    val aimEndScreen = toScreen(aimEnd.lat, aimEnd.lon)
                    drawLine(
                        color = aimColor.copy(alpha = 0.85f),
                        start = youScreen,
                        end = aimEndScreen,
                        strokeWidth = 1.8.dp.toPx(),
                        cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
                    )
                }
            }

            // 5. Bearing rays & directional chevrons
            val rayDash = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))
            rays.forEach { ray ->
                val start = toScreen(ray.origin.lat, ray.origin.lon)
                val end = toScreen(ray.end.lat, ray.end.lon)
                drawLine(
                    color = bgColor.copy(alpha = 0.8f),
                    start = start,
                    end = end,
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                val rayColor = if (ray.pointsAway) outline.copy(alpha = 0.75f) else primary.copy(alpha = 0.85f)
                drawLine(
                    color = rayColor,
                    start = start,
                    end = end,
                    strokeWidth = 2.2.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = if (ray.bearing.manual || ray.pointsAway) rayDash else null,
                )

                val dx = end.x - start.x
                val dy = end.y - start.y
                val segLenPx = hypot(dx, dy)
                if (segLenPx > 28.dp.toPx()) {
                    val clip = clipToRect(start, end, 0f, 0f, size.width, size.height)
                    if (clip != null) {
                        val (t0, t1) = clip
                        val t = when {
                            t0 == 0f && t1 == 1f ->
                                if (segLenPx < 120.dp.toPx()) (56.dp.toPx() / segLenPx).coerceAtMost(0.65f) else 0.48f
                            (t1 - t0) * segLenPx > 36.dp.toPx() ->
                                t0 + (t1 - t0) * 0.48f
                            else -> -1f
                        }
                        if (t > 0f) {
                            val ux = dx / segLenPx
                            val uy = dy / segLenPx
                            val px = -uy
                            val py = ux
                            val c = Offset(start.x + dx * t, start.y + dy * t)
                            val arrowSize = 5.dp.toPx()
                            val wingSpread = 4.2.dp.toPx()
                            val chevron = Path().apply {
                                moveTo(c.x - ux * arrowSize + px * wingSpread, c.y - uy * arrowSize + py * wingSpread)
                                lineTo(c.x + ux * arrowSize * 0.6f, c.y + uy * arrowSize * 0.6f)
                                lineTo(c.x - ux * arrowSize - px * wingSpread, c.y - uy * arrowSize - py * wingSpread)
                            }
                            drawPath(
                                path = chevron,
                                color = rayColor,
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }
                    }
                }
            }

            // 6. Estimated position uncertainty & reticle
            if (result is Fix.Ok) {
                val estScreen = toScreen(result.position.lat, result.position.lon)
                val spreadR = max(14.dp.toPx(), result.spreadM.toFloat() * pxPerM)
                drawCircle(errorColor.copy(alpha = 0.16f), radius = spreadR, center = estScreen)
                drawCircle(errorColor, radius = spreadR, center = estScreen, style = Stroke(width = 1.8.dp.toPx()))

                val tickIn = 7.5.dp.toPx()
                val tickOut = 12.5.dp.toPx()
                drawLine(errorColor, Offset(estScreen.x, estScreen.y - tickIn), Offset(estScreen.x, estScreen.y - tickOut), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                drawLine(errorColor, Offset(estScreen.x, estScreen.y + tickIn), Offset(estScreen.x, estScreen.y + tickOut), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                drawLine(errorColor, Offset(estScreen.x - tickIn, estScreen.y), Offset(estScreen.x - tickOut, estScreen.y), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                drawLine(errorColor, Offset(estScreen.x + tickIn, estScreen.y), Offset(estScreen.x + tickOut, estScreen.y), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)

                drawCircle(haloColor, radius = 6.5.dp.toPx(), center = estScreen)
                drawCircle(errorColor, radius = 4.5.dp.toPx(), center = estScreen)

                if (estScreen.x in -40f..(size.width + 40f) && estScreen.y in -40f..(size.height + 40f)) {
                    val estLabel = "±${max(5, result.spreadM.roundToInt())} m"
                    val estLayout = measurer.measure(
                        estLabel,
                        TextStyle(
                            color = errorColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                    val hPad = 7.dp.toPx()
                    val vPad = 3.dp.toPx()
                    val pillW = estLayout.size.width + hPad * 2f
                    val pillH = estLayout.size.height + vPad * 2f
                    val safeTop = 48.dp.toPx()
                    val safeBottom = size.height - 42.dp.toPx()
                    val offsetFromCircle = max(16.dp.toPx(), spreadR + 5.dp.toPx())
                    val rawY = estScreen.y - offsetFromCircle - pillH
                    val preferredY = if (rawY >= safeTop) rawY else estScreen.y + offsetFromCircle
                    val pillX = (estScreen.x - pillW / 2f).coerceIn(
                        10.dp.toPx(),
                        max(10.dp.toPx(), size.width - pillW - 10.dp.toPx()),
                    )
                    val pillY = preferredY.coerceIn(
                        safeTop,
                        max(safeTop, safeBottom - pillH),
                    )
                    drawRoundRect(
                        color = surfaceColor.copy(alpha = 0.92f),
                        topLeft = Offset(pillX, pillY),
                        size = Size(pillW, pillH),
                        cornerRadius = CornerRadius(pillH / 2f),
                    )
                    drawRoundRect(
                        color = errorColor.copy(alpha = 0.45f),
                        topLeft = Offset(pillX, pillY),
                        size = Size(pillW, pillH),
                        cornerRadius = CornerRadius(pillH / 2f),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    drawText(estLayout, topLeft = Offset(pillX + hPad, pillY + vPad))
                }
            }

            // 7. Your blue dot
            if (youScreen != null) {
                drawCircle(haloColor, radius = 9.dp.toPx(), center = youScreen)
                drawCircle(tertiary, radius = 6.5.dp.toPx(), center = youScreen)
            }

            // 8. Numbered observer pins
            val pinRadius = 11.dp.toPx()
            val pinStroke = 2.dp.toPx()
            rays.forEach { ray ->
                val pinCenter = toScreen(ray.origin.lat, ray.origin.lon)
                val pinFill = if (ray.pointsAway) outline else primary
                val pinTextColor = if (ray.pointsAway) awayFg else onPrimary
                drawCircle(pinFill, radius = pinRadius, center = pinCenter)
                drawCircle(haloColor, radius = pinRadius, center = pinCenter, style = Stroke(width = pinStroke))
                val labelLayout = measurer.measure(
                    ray.number.toString(),
                    TextStyle(
                        color = pinTextColor,
                        fontSize = 11.dp.toSp(),
                        fontWeight = FontWeight.Bold,
                    ),
                )
                drawText(
                    labelLayout,
                    topLeft = Offset(
                        pinCenter.x - labelLayout.size.width / 2f,
                        pinCenter.y - labelLayout.size.height / 2f,
                    ),
                )
            }
        }

        // 9. Scale bar pill
        val visibleWidthM = (vp.halfWidthM * 2.0) / userZoom
        val barM = LocateMapGeometry.niceScaleBarM(visibleWidthM)
        val barWidthDp = with(density) { (barM * pxPerM).coerceIn(18f, max(18f, widthPx * 0.45f)).toDp() }
        ScaleBarPill(
            barWidthDp = barWidthDp,
            label = LocateMapGeometry.formatMeters(barM),
            modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
        )

        if (interactive && (abs(userZoom - 1f) > 0.02f || abs(userPanX) > 2f || abs(userPanY) > 2f)) {
            OverlayIconButton(
                icon = Icons.Outlined.CenterFocusStrong,
                contentDescription = "Reset view",
                onClick = {
                    userZoom = 1f
                    userPanX = 0f
                    userPanY = 0f
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
            )
        }
    }
}

private fun clipToRect(p0: Offset, p1: Offset, left: Float, top: Float, right: Float, bottom: Float): Pair<Float, Float>? {
    val dx = p1.x - p0.x
    val dy = p1.y - p0.y
    var t0 = 0f
    var t1 = 1f
    val p = floatArrayOf(-dx, dx, -dy, dy)
    val q = floatArrayOf(p0.x - left, right - p0.x, p0.y - top, bottom - p0.y)
    for (i in 0..3) {
        if (p[i] == 0f) {
            if (q[i] < 0f) return null
        } else {
            val r = q[i] / p[i]
            if (p[i] < 0f) {
                if (r > t1) return null
                if (r > t0) t0 = r
            } else {
                if (r < t0) return null
                if (r < t1) t1 = r
            }
        }
    }
    return t0 to t1
}

@Composable
private fun ModeTogglePill(
    mode: MapMode,
    onSelect: (MapMode) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        shadowElevation = if (compact) 0.dp else 3.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(MapMode.MAP to "Map", MapMode.PLOT to "Plot").forEach { (m, label) ->
                val selected = mode == m
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                        .clickable { onSelect(m) }
                        .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
private fun LayerCyclePill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Surface(
        modifier = modifier,
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        shadowElevation = if (compact) 0.dp else 3.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun OverlayIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.size(36.dp),
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        shadowElevation = 3.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun AttributionPill(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.84f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun MapControlStack(
    canZoomIn: Boolean,
    canZoomOut: Boolean,
    canFit: Boolean,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onFit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        shadowElevation = 3.dp,
        border = BorderStroke(1.dp, dividerColor),
    ) {
        Column(
            modifier = Modifier.clip(RoundedCornerShape(18.dp)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MapControlButton(
                icon = Icons.Outlined.Add,
                contentDescription = "Zoom in",
                enabled = canZoomIn,
                onClick = onZoomIn,
            )
            HorizontalDivider(modifier = Modifier.width(24.dp), color = dividerColor)
            MapControlButton(
                icon = Icons.Outlined.Remove,
                contentDescription = "Zoom out",
                enabled = canZoomOut,
                onClick = onZoomOut,
            )
            HorizontalDivider(modifier = Modifier.width(24.dp), color = dividerColor)
            MapControlButton(
                icon = Icons.Outlined.CenterFocusStrong,
                contentDescription = "Fit bearings",
                enabled = canFit,
                onClick = onFit,
            )
        }
    }
}

@Composable
private fun MapControlButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
            },
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun CompassRoseBadge(modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val errorColor = MaterialTheme.colorScheme.error
    val outline = MaterialTheme.colorScheme.outline
    Surface(
        modifier = modifier.size(36.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Canvas(Modifier.fillMaxSize().padding(2.dp)) {
            val cx = size.width / 2f
            val nLayout = measurer.measure(
                "N",
                TextStyle(
                    color = errorColor,
                    fontSize = 8.dp.toSp(),
                    lineHeight = 9.dp.toSp(),
                    fontWeight = FontWeight.Bold,
                ),
            )
            drawText(nLayout, topLeft = Offset(cx - nLayout.size.width / 2f, 0.5.dp.toPx()))

            val tipY = 10.5.dp.toPx()
            val midY = 19.dp.toPx()
            val tailY = 27.5.dp.toPx()
            val wingX = 4.2.dp.toPx()
            val northLeft = Path().apply {
                moveTo(cx, tipY)
                lineTo(cx - wingX, midY)
                lineTo(cx, midY)
                close()
            }
            val northRight = Path().apply {
                moveTo(cx, tipY)
                lineTo(cx + wingX, midY)
                lineTo(cx, midY)
                close()
            }
            val southTail = Path().apply {
                moveTo(cx - wingX, midY)
                lineTo(cx, tailY)
                lineTo(cx + wingX, midY)
                close()
            }
            drawPath(northLeft, errorColor)
            drawPath(northRight, errorColor.copy(alpha = 0.6f))
            drawPath(southTail, outline.copy(alpha = 0.45f))

            // Subtle E/W ticks
            val tickLen = 2.dp.toPx()
            drawLine(outline.copy(alpha = 0.5f), Offset(1.dp.toPx(), midY), Offset(1.dp.toPx() + tickLen, midY), strokeWidth = 1.dp.toPx())
            drawLine(outline.copy(alpha = 0.5f), Offset(size.width - 1.dp.toPx() - tickLen, midY), Offset(size.width - 1.dp.toPx(), midY), strokeWidth = 1.dp.toPx())
        }
    }
}

@Composable
private fun ScaleBarPill(
    barWidthDp: Dp,
    label: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            val barColor = MaterialTheme.colorScheme.onSurface
            Canvas(Modifier.width(barWidthDp).height(7.dp)) {
                val stroke = 1.5.dp.toPx()
                val bottomY = size.height - stroke / 2f
                drawLine(barColor, Offset(0f, 0f), Offset(0f, size.height), strokeWidth = stroke)
                drawLine(barColor, Offset(size.width, 0f), Offset(size.width, size.height), strokeWidth = stroke)
                drawLine(barColor, Offset(0f, bottomY), Offset(size.width, bottomY), strokeWidth = stroke)
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.merge(TabularNumbers),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun MapLegend(hasHeading: Boolean, modifier: Modifier = Modifier) {
    val bearingsColor = MaterialTheme.colorScheme.primary
    val youColor = MaterialTheme.colorScheme.tertiary
    val estimateColor = MaterialTheme.colorScheme.error
    val aimColor = if (isSystemInDarkTheme()) Color(0xFF4FC3F7) else Color(0xFF0288D1)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendSwatch(bearingsColor, "Bearings")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(12.dp)) {
                drawCircle(youColor.copy(alpha = 0.25f), radius = size.minDimension / 2f)
                drawCircle(Color.White, radius = size.minDimension * 0.36f)
                drawCircle(youColor, radius = size.minDimension * 0.27f)
            }
            Spacer(Modifier.width(4.dp))
            Text("You", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LegendSwatch(estimateColor, "Estimate")
        if (hasHeading) {
            LegendSwatch(aimColor, "Aim")
        }
    }
}

@Composable
private fun LegendSwatch(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(10.dp)) { drawCircle(color) }
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
