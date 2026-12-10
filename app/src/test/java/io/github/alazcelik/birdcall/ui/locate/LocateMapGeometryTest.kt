package io.github.alazcelik.birdcall.ui.locate

import io.github.alazcelik.birdcall.data.Bearing
import io.github.alazcelik.birdcall.location.Fix
import io.github.alazcelik.birdcall.location.Geo
import io.github.alazcelik.birdcall.location.GpsFix
import io.github.alazcelik.birdcall.location.LatLon
import io.github.alazcelik.birdcall.location.Xy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow

class LocateMapGeometryTest {
    private val origin = LatLon(39.92, 32.85)

    private fun bearingAt(
        id: Long,
        dx: Double,
        dy: Double,
        bearingDeg: Double,
        ref: LatLon = origin,
    ): Bearing {
        val pos = Geo.fromLocal(ref, Xy(dx, dy))
        return Bearing(
            id = id,
            speciesIx = 1,
            entryId = 10L,
            timeMs = 1_780_000_000_000L + id * 1_000L,
            lat = pos.lat,
            lon = pos.lon,
            accuracyM = 5f,
            bearingDeg = bearingDeg,
            manual = false,
        )
    }

    private fun gpsAt(dx: Double, dy: Double, ref: LatLon = origin): GpsFix {
        val pos = Geo.fromLocal(ref, Xy(dx, dy))
        return GpsFix(pos.lat, pos.lon, 5f, 850.0, 1_780_000_000_000L)
    }

    @Test
    fun buildRaysEmptyListReturnsEmpty() {
        assertTrue(LocateMapGeometry.buildRays(emptyList(), Fix.Failed("Need 2")).isEmpty())
        assertTrue(
            LocateMapGeometry.buildRays(
                emptyList(),
                Fix.Ok(origin, spreadM = 20.0, baselineM = 50.0, warnings = emptyList()),
            ).isEmpty(),
        )
    }

    @Test
    fun buildRaysSingleUnlocatedBearingUsesMinimum300m() {
        val b = bearingAt(1L, 0.0, 0.0, 42.0)
        val rays = LocateMapGeometry.buildRays(listOf(b), Fix.Failed("Need 2"))
        assertEquals(1, rays.size)
        val ray = rays[0]
        assertEquals(1, ray.number)
        assertEquals(b, ray.bearing)
        assertEquals(LatLon(b.lat, b.lon), ray.origin)
        assertFalse(ray.pointsAway)
        assertEquals(300.0, ray.lengthM, 1e-6)
        assertEquals(300.0, Geo.distanceM(ray.origin, ray.end), 1e-2)
        assertEquals(0.0, Geo.turn(42.0, Geo.bearingDeg(ray.origin, ray.end)), 1e-3)
    }

    @Test
    fun buildRaysUnlocatedScalesWithPairwiseSpanAndCapsAt2000m() {
        val b1 = bearingAt(1L, -200.0, 0.0, 0.0)
        val b2 = bearingAt(2L, 200.0, 0.0, 0.0)
        val medium = LocateMapGeometry.buildRays(listOf(b1, b2), Fix.Failed("Parallel"))
        assertEquals(2, medium.size)
        assertEquals(1, medium[0].number)
        assertEquals(2, medium[1].number)
        assertEquals(800.0, medium[0].lengthM, 1.0)
        assertEquals(800.0, medium[1].lengthM, 1.0)

        val far1 = bearingAt(3L, -800.0, 0.0, 90.0)
        val far2 = bearingAt(4L, 800.0, 0.0, 90.0)
        val capped = LocateMapGeometry.buildRays(listOf(far1, far2), Fix.Failed("Parallel"))
        assertEquals(2_000.0, capped[0].lengthM, 1e-6)
        assertEquals(2_000.0, capped[1].lengthM, 1e-6)
    }

    @Test
    fun buildRaysWithFixOkHandlesForwardAndAwayBearings() {
        val bird = origin
        val pos1 = Geo.fromLocal(bird, Xy(-150.0, -100.0))
        val pos2 = Geo.fromLocal(bird, Xy(200.0, -50.0))
        val pos3 = Geo.fromLocal(bird, Xy(0.0, 300.0))

        val b1 = bearingAt(1L, -150.0, -100.0, Geo.bearingDeg(pos1, bird))
        val b2 = bearingAt(2L, 200.0, -50.0, Geo.bearingDeg(pos2, bird))
        val b3 = bearingAt(3L, 0.0, 300.0, 0.0) // North, away from bird to the south

        val result = Fix.Ok(bird, spreadM = 40.0, baselineM = 350.0, warnings = emptyList())
        val rays = LocateMapGeometry.buildRays(listOf(b1, b2, b3), result)
        assertEquals(3, rays.size)

        assertEquals(1, rays[0].number)
        assertFalse(rays[0].pointsAway)
        val expected1 = Geo.distanceM(pos1, bird) * 1.25 + 40.0
        assertEquals(expected1, rays[0].lengthM, 1e-3)

        assertEquals(2, rays[1].number)
        assertFalse(rays[1].pointsAway)
        val expected2 = Geo.distanceM(pos2, bird) * 1.25 + 40.0
        assertEquals(expected2, rays[1].lengthM, 1e-3)

        assertEquals(3, rays[2].number)
        assertTrue(rays[2].pointsAway)
        assertEquals(350.0 * 1.2, rays[2].lengthM, 1e-6)
    }

    @Test
    fun buildRaysWithFixOkClampsMinAndMaxLengths() {
        val bird = origin
        val close = bearingAt(1L, 0.0, -10.0, 0.0)
        val veryFar = bearingAt(2L, -5_000.0, 0.0, 90.0)
        val away = bearingAt(3L, 0.0, 100.0, 0.0)

        val smallFix = Fix.Ok(bird, spreadM = 5.0, baselineM = 20.0, warnings = emptyList())
        val smallRays = LocateMapGeometry.buildRays(listOf(close, veryFar, away), smallFix)
        assertEquals(200.0, smallRays[0].lengthM, 1e-6)
        assertEquals(5_000.0, smallRays[1].lengthM, 1e-6)
        assertEquals(120.0, smallRays[2].lengthM, 1e-6)

        val bigFix = Fix.Ok(bird, spreadM = 5.0, baselineM = 2_000.0, warnings = emptyList())
        val bigAway = LocateMapGeometry.buildRays(listOf(away), bigFix)
        assertEquals(1_500.0, bigAway[0].lengthM, 1e-6)
    }

    @Test
    fun computeBoundsReturnsNullWhenEmpty() {
        assertNull(LocateMapGeometry.computeBounds(emptyList(), Fix.Failed("No bearings"), null))
    }

    @Test
    fun computeBoundsSinglePointEnforcesMinimumSpan() {
        val fix = gpsAt(0.0, 0.0)
        val bounds = LocateMapGeometry.computeBounds(emptyList(), Fix.Failed("No bearings"), fix)
        assertNotNull(bounds)
        bounds!!
        assertEquals(fix.lat, bounds.center.lat, 1e-7)
        assertEquals(fix.lon, bounds.center.lon, 1e-7)

        val halfNs = Geo.distanceM(bounds.center, LatLon(bounds.ne.lat, bounds.center.lon))
        val halfEw = Geo.distanceM(bounds.center, LatLon(bounds.center.lat, bounds.ne.lon))
        assertTrue("halfNs=$halfNs", halfNs >= 59.9)
        assertTrue("halfEw=$halfEw", halfEw >= 59.9)

        // Single bearing due north has zero raw lon span, so E/W min span must still be >= 60 m.
        val northBearing = bearingAt(1L, 0.0, 0.0, 0.0)
        val bearingBounds = LocateMapGeometry.computeBounds(listOf(northBearing), Fix.Failed("Need 2"), null)!!
        val bHalfEw = Geo.distanceM(bearingBounds.center, LatLon(bearingBounds.center.lat, bearingBounds.ne.lon))
        assertTrue("bHalfEw=$bHalfEw", bHalfEw >= 59.9)
    }

    @Test
    fun computeBoundsIncludesUncertaintyCircle() {
        val b1 = bearingAt(1L, -50.0, -50.0, 45.0)
        val b2 = bearingAt(2L, 50.0, -50.0, 315.0)
        val spreadM = 220.0
        val result = Fix.Ok(origin, spreadM = spreadM, baselineM = 100.0, warnings = emptyList())
        val bounds = LocateMapGeometry.computeBounds(listOf(b1, b2), result, null)!!

        for (deg in listOf(0.0, 90.0, 180.0, 270.0)) {
            val edge = Geo.destination(origin, deg, spreadM)
            assertTrue("lat ${edge.lat} in [${bounds.sw.lat}, ${bounds.ne.lat}]", edge.lat in bounds.sw.lat..bounds.ne.lat)
            assertTrue("lon ${edge.lon} in [${bounds.sw.lon}, ${bounds.ne.lon}]", edge.lon in bounds.sw.lon..bounds.ne.lon)
        }
    }

    @Test
    fun computeBoundsIgnoresFarAwayStaleFixAndKeepsNearbyFix() {
        val b1 = bearingAt(1L, -100.0, 0.0, 0.0)
        val b2 = bearingAt(2L, 100.0, 0.0, 315.0)
        val result = Fix.Ok(Geo.fromLocal(origin, Xy(0.0, 100.0)), spreadM = 20.0, baselineM = 200.0, warnings = emptyList())

        val baseline = LocateMapGeometry.computeBounds(listOf(b1, b2), result, null)!!
        val farStaleFix = gpsAt(25_000.0, 0.0)
        val withFarFix = LocateMapGeometry.computeBounds(listOf(b1, b2), result, farStaleFix)!!
        assertEquals(baseline, withFarFix)

        val nearbyFix = gpsAt(2_000.0, 0.0)
        val withNearbyFix = LocateMapGeometry.computeBounds(listOf(b1, b2), result, nearbyFix)!!
        assertTrue(withNearbyFix.ne.lon > baseline.ne.lon)
        assertTrue(nearbyFix.lon in withNearbyFix.sw.lon..withNearbyFix.ne.lon)
    }

    @Test
    fun estimateZoomIsMonotonicAndClamped() {
        val tiny = GeoBounds(origin, Geo.destination(origin, 45.0, 1.0))
        assertEquals(18f, LocateMapGeometry.estimateZoom(tiny), 1e-6f)

        val spans = listOf(100.0, 500.0, 2_000.0, 20_000.0, 200_000.0)
        val zooms = spans.map { m ->
            val ne = Geo.destination(Geo.destination(origin, 0.0, m), 90.0, m)
            LocateMapGeometry.estimateZoom(GeoBounds(origin, ne))
        }
        for (i in 0 until zooms.lastIndex) {
            assertTrue("zoom[$i]=${zooms[i]} should be >= zoom[${i + 1}]=${zooms[i + 1]}", zooms[i] >= zooms[i + 1])
            assertTrue(zooms[i] in 4f..18f)
        }
        assertTrue(zooms.last() in 4f..18f)

        val continental = GeoBounds(LatLon(-10.0, -20.0), LatLon(30.0, 40.0))
        assertEquals(4f, LocateMapGeometry.estimateZoom(continental), 1e-6f)
    }

    @Test
    fun computePlotViewportEmptyReturnsDefault() {
        val vp = LocateMapGeometry.computePlotViewport(emptyList(), Fix.Failed("None"), null, 1.5)
        assertEquals(LatLon(0.0, 0.0), vp.ref)
        assertEquals(0.0, vp.centerX, 1e-9)
        assertEquals(0.0, vp.centerY, 1e-9)
        assertEquals(75.0, vp.halfWidthM, 1e-9)
        assertEquals(50.0, vp.halfHeightM, 1e-9)
    }

    @Test
    fun computePlotViewportCentersByBoundingBoxMidpointNotMean() {
        // 5 bearings clustered on the west (-300 m) and 1 bearing on the east (+300 m), all pointing due south.
        val cluster = listOf(
            bearingAt(1L, -300.0, -20.0, 180.0),
            bearingAt(2L, -300.0, -10.0, 180.0),
            bearingAt(3L, -300.0, 0.0, 180.0),
            bearingAt(4L, -300.0, 10.0, 180.0),
            bearingAt(5L, -300.0, 20.0, 180.0),
            bearingAt(6L, 300.0, 0.0, 180.0),
        )
        val vp = LocateMapGeometry.computePlotViewport(cluster, Fix.Failed("Parallel"), null, 1.0)
        val westX = Geo.toLocal(vp.ref, LatLon(cluster[0].lat, cluster[0].lon)).x
        val eastX = Geo.toLocal(vp.ref, LatLon(cluster[5].lat, cluster[5].lon)).x

        // Mean ref is skewed west, so bounding-box midpoint centerX must be strongly positive (not 0.0).
        assertTrue("centerX=${vp.centerX} should be > 150 m away from mean ref", vp.centerX > 150.0)
        assertEquals((westX + eastX) / 2.0, vp.centerX, 0.1)
        assertEquals(vp.centerX - westX, eastX - vp.centerX, 0.1)
        assertTrue(westX in (vp.centerX - vp.halfWidthM)..(vp.centerX + vp.halfWidthM))
        assertTrue(eastX in (vp.centerX - vp.halfWidthM)..(vp.centerX + vp.halfWidthM))
    }

    @Test
    fun computePlotViewportRespectsAspectRatioAndClampsExtremes() {
        val fix = gpsAt(0.0, 0.0)
        val wide = LocateMapGeometry.computePlotViewport(emptyList(), Fix.Failed("None"), fix, 2.0)
        assertEquals(2.0, wide.halfWidthM / wide.halfHeightM, 1e-9)
        assertTrue(wide.halfHeightM >= 35.0)

        val tall = LocateMapGeometry.computePlotViewport(emptyList(), Fix.Failed("None"), fix, 0.5)
        assertEquals(0.5, tall.halfWidthM / tall.halfHeightM, 1e-9)
        assertTrue(tall.halfWidthM >= 35.0)

        val tooNarrow = LocateMapGeometry.computePlotViewport(emptyList(), Fix.Failed("None"), fix, 0.1)
        assertEquals(0.4, tooNarrow.halfWidthM / tooNarrow.halfHeightM, 1e-9)

        val tooWide = LocateMapGeometry.computePlotViewport(emptyList(), Fix.Failed("None"), fix, 8.0)
        assertEquals(3.0, tooWide.halfWidthM / tooWide.halfHeightM, 1e-9)
    }

    @Test
    fun niceGridStepMEdgeCases() {
        assertEquals(10, LocateMapGeometry.niceGridStepM(0.0))
        assertEquals(10, LocateMapGeometry.niceGridStepM(-10.0))
        assertEquals(10, LocateMapGeometry.niceGridStepM(40.0))
        assertEquals(20, LocateMapGeometry.niceGridStepM(40.1))
        assertEquals(25, LocateMapGeometry.niceGridStepM(100.0))
        assertEquals(50, LocateMapGeometry.niceGridStepM(101.0))
        assertEquals(1000, LocateMapGeometry.niceGridStepM(4000.0))
        assertEquals(10000, LocateMapGeometry.niceGridStepM(40000.0))
        assertEquals(10000, LocateMapGeometry.niceGridStepM(100000.0))
    }

    @Test
    fun niceScaleBarMEdgeCases() {
        assertEquals(5, LocateMapGeometry.niceScaleBarM(0.0))
        assertEquals(5, LocateMapGeometry.niceScaleBarM(10.0))
        assertEquals(5, LocateMapGeometry.niceScaleBarM(16.0))
        assertEquals(25, LocateMapGeometry.niceScaleBarM(100.0))
        assertEquals(250, LocateMapGeometry.niceScaleBarM(1000.0))
        assertEquals(1000, LocateMapGeometry.niceScaleBarM(3125.0))
        assertEquals(10000, LocateMapGeometry.niceScaleBarM(50000.0))
    }

    @Test
    fun formatMetersFormatsMetersAndKilometers() {
        assertEquals("0 m", LocateMapGeometry.formatMeters(0))
        assertEquals("5 m", LocateMapGeometry.formatMeters(5))
        assertEquals("250 m", LocateMapGeometry.formatMeters(250))
        assertEquals("999 m", LocateMapGeometry.formatMeters(999))
        assertEquals("1 km", LocateMapGeometry.formatMeters(1000))
        assertEquals("1.5 km", LocateMapGeometry.formatMeters(1500))
        assertEquals("2 km", LocateMapGeometry.formatMeters(2000))
        assertEquals("2.3 km", LocateMapGeometry.formatMeters(2300))
        assertEquals("10 km", LocateMapGeometry.formatMeters(10000))
    }

    @Test
    fun webMercatorProjectAndUnprojectRoundTrip() {
        // Equator / prime meridian
        assertEquals(0.5, WebMercator.projectX(0.0), 1e-12)
        assertEquals(0.5, WebMercator.projectY(0.0), 1e-12)
        val eq = WebMercator.unproject(0.5, 0.5)
        assertEquals(0.0, eq.lat, 1e-12)
        assertEquals(0.0, eq.lon, 1e-12)

        // Gölcük, Bolu (northern / eastern) and southern / western points
        val samples = listOf(
            LatLon(40.6075, 31.2905),     // Gölcük Bolu
            LatLon(-33.8688, 151.2093),   // Sydney
            LatLon(-33.4489, -70.6693),   // Santiago (southern & western)
            LatLon(64.1466, -21.9426),    // Reykjavik (northern & western)
        )
        for (pt in samples) {
            val nx = WebMercator.projectX(pt.lon)
            val ny = WebMercator.projectY(pt.lat)
            assertTrue("nx=$nx in [0,1]", nx in 0.0..1.0)
            assertTrue("ny=$ny in [0,1]", ny in 0.0..1.0)
            val roundTrip = WebMercator.unproject(nx, ny)
            assertEquals(pt.lat, roundTrip.lat, 1e-9)
            assertEquals(pt.lon, roundTrip.lon, 1e-9)
        }

        // Hemisphere signs relative to 0.5
        assertTrue(WebMercator.projectY(40.6075) < 0.5)
        assertTrue(WebMercator.projectY(-33.8688) > 0.5)
        assertTrue(WebMercator.projectX(31.2905) > 0.5)
        assertTrue(WebMercator.projectX(-70.6693) < 0.5)

        // Polar clamping beyond ±MAX_LAT
        assertEquals(0.0, WebMercator.projectY(WebMercator.MAX_LAT), 1e-9)
        assertEquals(WebMercator.projectY(WebMercator.MAX_LAT), WebMercator.projectY(90.0), 1e-12)
        assertEquals(1.0, WebMercator.projectY(-WebMercator.MAX_LAT), 1e-9)
        assertEquals(WebMercator.projectY(-WebMercator.MAX_LAT), WebMercator.projectY(-90.0), 1e-12)
        assertEquals(WebMercator.MAX_LAT, WebMercator.unproject(0.5, -0.5).lat, 1e-7)
        assertEquals(-WebMercator.MAX_LAT, WebMercator.unproject(0.5, 1.5).lat, 1e-7)
    }

    @Test
    fun webMercatorMetersPerPxAtEquatorAndMidLatitude() {
        val equatorZ0 = WebMercator.metersPerPx(lat = 0.0, zoom = 0.0, tileSizePx = 256.0)
        assertEquals(40_075_016.686 / 256.0, equatorZ0, 1e-6)

        val expectedBoluZ15 = (40_075_016.686 * cos(40.6 * PI / 180.0)) / (256.0 * 2.0.pow(15.0))
        val boluZ15 = WebMercator.metersPerPx(lat = 40.6, zoom = 15.0, tileSizePx = 256.0)
        assertEquals(expectedBoluZ15, boluZ15, 1e-6)

        // Doubling zoom-step halves metres per pixel; northern/southern symmetry
        assertEquals(boluZ15 / 2.0, WebMercator.metersPerPx(lat = 40.6, zoom = 16.0, tileSizePx = 256.0), 1e-9)
        assertEquals(boluZ15, WebMercator.metersPerPx(lat = -40.6, zoom = 15.0, tileSizePx = 256.0), 1e-9)
    }

    @Test
    fun webMercatorFitZoomAndMercatorCenter() {
        val bounds = GeoBounds(sw = LatLon(40.55, 31.20), ne = LatLon(40.66, 31.38))
        val widthPx = 1080.0
        val heightPx = 900.0
        val tileSizePx = 256.0
        val paddingPx = 40.0

        val zoom = WebMercator.fitZoom(bounds, widthPx, heightPx, tileSizePx, paddingPx)
        assertTrue("zoom=$zoom should be inside (2, 18)", zoom > 2.0 && zoom < 18.0)

        val worldPx = tileSizePx * 2.0.pow(zoom)
        val spanPxX = abs(WebMercator.projectX(bounds.ne.lon) - WebMercator.projectX(bounds.sw.lon)) * worldPx
        val spanPxY = abs(WebMercator.projectY(bounds.sw.lat) - WebMercator.projectY(bounds.ne.lat)) * worldPx
        val availW = widthPx - paddingPx * 2.0
        val availH = heightPx - paddingPx * 2.0
        assertTrue(spanPxX <= availW + 1e-6)
        assertTrue(spanPxY <= availH + 1e-6)
        assertEquals(1.0, maxOf(spanPxX / availW, spanPxY / availH), 1e-9)

        // Clamping extremes
        val tiny = GeoBounds(LatLon(40.6075, 31.2905), LatLon(40.6075001, 31.2905001))
        assertEquals(18.0, WebMercator.fitZoom(tiny, widthPx, heightPx, tileSizePx, paddingPx), 1e-9)
        val global = GeoBounds(LatLon(-80.0, -170.0), LatLon(80.0, 170.0))
        assertEquals(2.0, WebMercator.fitZoom(global, 300.0, 300.0, tileSizePx, 20.0), 1e-9)

        // Mercator center: symmetric bounds -> (0, 0); high-latitude bounds shift northward vs arithmetic mean
        val sym = WebMercator.mercatorCenter(GeoBounds(LatLon(-10.0, -20.0), LatLon(10.0, 20.0)))
        assertEquals(0.0, sym.lat, 1e-9)
        assertEquals(0.0, sym.lon, 1e-9)

        val highLatBounds = GeoBounds(LatLon(40.0, 30.0), LatLon(70.0, 32.0))
        val mc = WebMercator.mercatorCenter(highLatBounds)
        assertEquals(31.0, mc.lon, 1e-9)
        assertTrue("Mercator center lat=${mc.lat} should exceed arithmetic midpoint 55.0", mc.lat > 55.0)
        assertEquals(
            (WebMercator.projectY(40.0) + WebMercator.projectY(70.0)) / 2.0,
            WebMercator.projectY(mc.lat),
            1e-9,
        )
    }

    @Test
    fun tileLayerTileUrlsMatchProviderCoordinateOrder() {
        val z = 14
        val x = 9616
        val y = 6168

        assertEquals(
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/14/6168/9616",
            TileLayer.ESRI_IMAGERY.tileUrl(z, x, y),
        )
        assertEquals(
            "https://server.arcgisonline.com/ArcGIS/rest/services/Reference/World_Transportation/MapServer/tile/14/6168/9616",
            TileLayer.ESRI_TRANSPORT.tileUrl(z, x, y),
        )
        assertEquals(
            "https://server.arcgisonline.com/ArcGIS/rest/services/Reference/World_Boundaries_and_Places/MapServer/tile/14/6168/9616",
            TileLayer.ESRI_LABELS.tileUrl(z, x, y),
        )
        assertEquals(
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/14/6168/9616",
            TileLayer.ESRI_TOPO.tileUrl(z, x, y),
        )
        assertEquals(
            "https://tile.opentopomap.org/14/9616/6168.png",
            TileLayer.OPEN_TOPO.tileUrl(z, x, y),
        )
        assertEquals(
            "https://tile.openstreetmap.org/14/9616/6168.png",
            TileLayer.OSM_STANDARD.tileUrl(z, x, y),
        )
    }
}
