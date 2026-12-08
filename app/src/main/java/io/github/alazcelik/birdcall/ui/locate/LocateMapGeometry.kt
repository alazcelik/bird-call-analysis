package io.github.alazcelik.birdcall.ui.locate

import io.github.alazcelik.birdcall.data.Bearing
import io.github.alazcelik.birdcall.location.Fix
import io.github.alazcelik.birdcall.location.Geo
import io.github.alazcelik.birdcall.location.GpsFix
import io.github.alazcelik.birdcall.location.LatLon
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh

data class GeoBounds(val sw: LatLon, val ne: LatLon) {
    val center: LatLon get() = LatLon((sw.lat + ne.lat) / 2.0, (sw.lon + ne.lon) / 2.0)
}

data class BearingRay(
    val bearing: Bearing,
    val number: Int, // 1-based index matching Bearings list
    val origin: LatLon,
    val end: LatLon,
    val lengthM: Double,
    val pointsAway: Boolean,
)

data class PlotViewport(
    val ref: LatLon,
    val centerX: Double,
    val centerY: Double,
    val halfWidthM: Double,
    val halfHeightM: Double,
)

object LocateMapGeometry {
    private val GRID_STEPS = listOf(10, 20, 25, 50, 100, 200, 250, 500, 1000, 2000, 5000, 10000)
    private val SCALE_BAR_STEPS = listOf(5, 10, 20, 25, 50, 100, 200, 250, 500, 1000, 2000, 5000, 10000)
    private val CARDINALS = doubleArrayOf(0.0, 90.0, 180.0, 270.0)
    private const val MAX_FIX_DISTANCE_M = 10_000.0

    fun buildRays(bearings: List<Bearing>, result: Fix): List<BearingRay> {
        if (bearings.isEmpty()) return emptyList()
        return if (result is Fix.Ok) {
            bearings.mapIndexed { index, b ->
                val origin = LatLon(b.lat, b.lon)
                val away = Geo.isBearingAway(origin, b.bearingDeg, result.position)
                val dist = Geo.distanceM(origin, result.position)
                val len = if (away) {
                    maxOf(120.0, result.baselineM * 1.2).coerceIn(120.0, 1_500.0)
                } else {
                    maxOf(200.0, dist * 1.25 + result.spreadM).coerceAtMost(5_000.0)
                }
                BearingRay(
                    bearing = b,
                    number = index + 1,
                    origin = origin,
                    end = Geo.destination(origin, b.bearingDeg, len),
                    lengthM = len,
                    pointsAway = away,
                )
            }
        } else {
            var maxSpan = 0.0
            for (i in bearings.indices) {
                val a = LatLon(bearings[i].lat, bearings[i].lon)
                for (j in i + 1 until bearings.size) {
                    val c = LatLon(bearings[j].lat, bearings[j].lon)
                    val d = Geo.distanceM(a, c)
                    if (d > maxSpan) maxSpan = d
                }
            }
            val len = maxOf(300.0, maxSpan * 2.0).coerceAtMost(2_000.0)
            bearings.mapIndexed { index, b ->
                val origin = LatLon(b.lat, b.lon)
                BearingRay(
                    bearing = b,
                    number = index + 1,
                    origin = origin,
                    end = Geo.destination(origin, b.bearingDeg, len),
                    lengthM = len,
                    pointsAway = false,
                )
            }
        }
    }

    fun computeBounds(bearings: List<Bearing>, result: Fix, fix: GpsFix?): GeoBounds? {
        val pts = anchorPoints(bearings, result, fix, unlocatedRayM = 250.0)
        if (pts.isEmpty()) return null

        val rawMinLat = pts.minOf { it.lat }
        val rawMaxLat = pts.maxOf { it.lat }
        val rawMinLon = pts.minOf { it.lon }
        val rawMaxLon = pts.maxOf { it.lon }

        val latPad = (rawMaxLat - rawMinLat) * 0.12
        val lonPad = (rawMaxLon - rawMinLon) * 0.12
        val center = LatLon((rawMinLat + rawMaxLat) / 2.0, (rawMinLon + rawMaxLon) / 2.0)

        val minLat = minOf(rawMinLat - latPad, Geo.destination(center, 180.0, 60.0).lat)
        val maxLat = maxOf(rawMaxLat + latPad, Geo.destination(center, 0.0, 60.0).lat)
        val minLon = minOf(rawMinLon - lonPad, Geo.destination(center, 270.0, 60.0).lon)
        val maxLon = maxOf(rawMaxLon + lonPad, Geo.destination(center, 90.0, 60.0).lon)

        return GeoBounds(sw = LatLon(minLat, minLon), ne = LatLon(maxLat, maxLon))
    }

    fun estimateZoom(bounds: GeoBounds): Float {
        val latSpan = maxOf(bounds.ne.lat - bounds.sw.lat, 1e-5)
        val lonSpan = maxOf(bounds.ne.lon - bounds.sw.lon, 1e-5)
        return minOf(ln(180.0 / latSpan) / ln(2.0), ln(360.0 / lonSpan) / ln(2.0)).toFloat().coerceIn(4f, 18f)
    }

    fun computePlotViewport(bearings: List<Bearing>, result: Fix, fix: GpsFix?, aspectRatio: Double): PlotViewport {
        val ar = if (aspectRatio.isNaN()) 1.0 else aspectRatio.coerceIn(0.4, 3.0)
        val pts = anchorPoints(bearings, result, fix, unlocatedRayM = 200.0)
        if (pts.isEmpty()) {
            return PlotViewport(LatLon(0.0, 0.0), 0.0, 0.0, 50.0 * ar, 50.0)
        }
        val ref = LatLon(pts.map { it.lat }.average(), pts.map { it.lon }.average())
        val local = pts.map { Geo.toLocal(ref, it) }
        val minX = local.minOf { it.x }
        val maxX = local.maxOf { it.x }
        val minY = local.minOf { it.y }
        val maxY = local.maxOf { it.y }

        val centerX = (minX + maxX) / 2.0
        val centerY = (minY + maxY) / 2.0
        var hw = maxOf(35.0, ((maxX - minX) / 2.0) * 1.28)
        var hh = maxOf(35.0, ((maxY - minY) / 2.0) * 1.28)
        if (hw / hh < ar) {
            hw = hh * ar
        } else {
            hh = hw / ar
        }
        return PlotViewport(ref, centerX, centerY, hw, hh)
    }

    fun niceGridStepM(visibleSpanM: Double): Int =
        GRID_STEPS.firstOrNull { it >= visibleSpanM / 4.0 } ?: 10000

    fun niceScaleBarM(visibleWidthM: Double): Int =
        SCALE_BAR_STEPS.lastOrNull { it <= visibleWidthM * 0.32 } ?: 5

    fun formatMeters(meters: Int): String = when {
        meters < 1000 -> "$meters m"
        meters % 1000 == 0 -> "${meters / 1000} km"
        else -> "%.1f km".format(Locale.ROOT, meters / 1000.0)
    }

    private fun anchorPoints(
        bearings: List<Bearing>,
        result: Fix,
        fix: GpsFix?,
        unlocatedRayM: Double,
    ): List<LatLon> = buildList {
        bearings.forEach { add(LatLon(it.lat, it.lon)) }
        if (result is Fix.Ok) {
            add(result.position)
            val radius = maxOf(15.0, result.spreadM)
            for (deg in CARDINALS) {
                add(Geo.destination(result.position, deg, radius))
            }
        } else if (bearings.isNotEmpty()) {
            bearings.forEach { b ->
                add(Geo.destination(LatLon(b.lat, b.lon), b.bearingDeg, unlocatedRayM))
            }
        }
        if (fix != null) {
            if (bearings.isEmpty()) {
                add(fix.latLon)
            } else {
                val anchorRef = LatLon(map { it.lat }.average(), map { it.lon }.average())
                if (Geo.distanceM(fix.latLon, anchorRef) <= MAX_FIX_DISTANCE_M) {
                    add(fix.latLon)
                }
            }
        }
    }
}

object WebMercator {
    const val MAX_LAT = 85.05112878
    private const val EARTH_CIRCUMFERENCE_M = 40_075_016.686

    /** Normalized world X in [0, 1]. */
    fun projectX(lon: Double): Double = (lon + 180.0) / 360.0

    /** Normalized world Y in [0, 1] (0 = north, 1 = south). */
    fun projectY(lat: Double): Double {
        val clamped = lat.coerceIn(-MAX_LAT, MAX_LAT)
        val sinLat = sin(clamped * PI / 180.0)
        return 0.5 - ln((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * PI)
    }

    fun unproject(nx: Double, ny: Double): LatLon {
        val lon = ((nx * 360.0 - 180.0 + 540.0) % 360.0) - 180.0
        val n = PI * (1.0 - 2.0 * ny.coerceIn(0.0, 1.0))
        val lat = atan(sinh(n)) * 180.0 / PI
        return LatLon(lat, lon)
    }

    /** Metres represented by 1 screen pixel at [lat], continuous [zoom], and logical [tileSizePx]. */
    fun metersPerPx(lat: Double, zoom: Double, tileSizePx: Double): Double {
        val worldPx = tileSizePx * 2.0.pow(zoom)
        return (EARTH_CIRCUMFERENCE_M * cos(lat.coerceIn(-MAX_LAT, MAX_LAT) * PI / 180.0)) / worldPx
    }

    /** Exact continuous zoom that fits [bounds] inside [widthPx] x [heightPx] with [paddingPx] margin. */
    fun fitZoom(bounds: GeoBounds, widthPx: Double, heightPx: Double, tileSizePx: Double, paddingPx: Double): Double {
        val spanNx = abs(projectX(bounds.ne.lon) - projectX(bounds.sw.lon)).coerceAtLeast(1e-7)
        val spanNy = abs(projectY(bounds.sw.lat) - projectY(bounds.ne.lat)).coerceAtLeast(1e-7)
        val availW = maxOf(64.0, widthPx - paddingPx * 2.0)
        val availH = maxOf(64.0, heightPx - paddingPx * 2.0)
        val zx = ln(availW / (spanNx * tileSizePx)) / ln(2.0)
        val zy = ln(availH / (spanNy * tileSizePx)) / ln(2.0)
        return minOf(zx, zy).coerceIn(2.0, 18.0)
    }

    /** Visual center LatLon in Mercator space for [bounds]. */
    fun mercatorCenter(bounds: GeoBounds): LatLon {
        val cx = (projectX(bounds.sw.lon) + projectX(bounds.ne.lon)) / 2.0
        val cy = (projectY(bounds.sw.lat) + projectY(bounds.ne.lat)) / 2.0
        return unproject(cx, cy)
    }
}
