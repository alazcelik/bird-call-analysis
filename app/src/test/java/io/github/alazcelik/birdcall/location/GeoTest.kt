package io.github.alazcelik.birdcall.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class GeoTest {
    private val ref = LatLon(39.92, 32.85)

    @Test
    fun toLocalAndFromLocalRoundTrip() {
        val p = LatLon(39.9231, 32.8467)
        val back = Geo.fromLocal(ref, Geo.toLocal(ref, p))
        assertEquals(p.lat, back.lat, 1e-9)
        assertEquals(p.lon, back.lon, 1e-9)
    }

    @Test
    fun toLocalAxesPointEastAndNorth() {
        val north = Geo.toLocal(ref, LatLon(ref.lat + 0.001, ref.lon))
        val east = Geo.toLocal(ref, LatLon(ref.lat, ref.lon + 0.001))
        assertEquals(0.0, north.x, 1e-9)
        assertTrue(north.y > 100)
        assertTrue(east.x > 70)
        assertEquals(0.0, east.y, 1e-9)
    }

    @Test
    fun localOffsetMatchesHaversineDistance() {
        val p = Geo.fromLocal(ref, Xy(300.0, -400.0))
        assertEquals(500.0, Geo.distanceM(ref, p), 0.5)
    }

    @Test
    fun oneDegreeOfLatitudeIsAbout111km() {
        val expected = 6_371_008.8 * PI / 180 // ≈ 111 195 m
        assertEquals(expected, Geo.distanceM(LatLon(0.0, 0.0), LatLon(1.0, 0.0)), 1.0)
        assertEquals(expected, Geo.distanceM(LatLon(0.0, 0.0), LatLon(0.0, 1.0)), 1.0)
        assertEquals(0.0, Geo.distanceM(ref, ref), 1e-9)
    }

    @Test
    fun bearingDueNorthEastSouthWest() {
        assertEquals(0.0, Geo.bearingDeg(ref, LatLon(ref.lat + 0.01, ref.lon)), 1e-6)
        assertEquals(180.0, Geo.bearingDeg(ref, LatLon(ref.lat - 0.01, ref.lon)), 1e-6)
        assertEquals(90.0, Geo.bearingDeg(LatLon(0.0, 0.0), LatLon(0.0, 0.01)), 1e-6)
        assertEquals(270.0, Geo.bearingDeg(LatLon(0.0, 0.0), LatLon(0.0, -0.01)), 1e-6)
        // Mid-latitude east is within a hair of 90 degrees for short distances.
        assertEquals(90.0, Geo.bearingDeg(ref, LatLon(ref.lat, ref.lon + 0.001)), 0.01)
    }

    @Test
    fun bearingIsAlwaysInZeroTo360() {
        for (dLat in listOf(-0.01, 0.0, 0.01)) for (dLon in listOf(-0.01, 0.0, 0.01)) {
            if (dLat == 0.0 && dLon == 0.0) continue
            val b = Geo.bearingDeg(ref, LatLon(ref.lat + dLat, ref.lon + dLon))
            assertTrue("bearing $b", b >= 0.0 && b < 360.0)
        }
    }

    @Test
    fun turnGivesSmallestSignedDifference() {
        assertEquals(20.0, Geo.turn(350.0, 10.0), 1e-9)
        assertEquals(-20.0, Geo.turn(10.0, 350.0), 1e-9)
        assertEquals(90.0, Geo.turn(0.0, 90.0), 1e-9)
        assertEquals(-90.0, Geo.turn(0.0, 270.0), 1e-9)
        assertEquals(0.0, Geo.turn(123.0, 123.0), 1e-9)
        assertEquals(180.0, kotlin.math.abs(Geo.turn(0.0, 180.0)), 1e-9)
    }

    @Test
    fun destinationZeroDistanceReturnsOrigin() {
        assertEquals(ref, Geo.destination(ref, 0.0, 0.0))
        assertEquals(ref, Geo.destination(ref, 137.5, 0.0))
    }

    @Test
    fun destinationCardinalDirections() {
        val d = 500.0
        val north = Geo.destination(ref, 0.0, d)
        val east = Geo.destination(ref, 90.0, d)
        val south = Geo.destination(ref, 180.0, d)
        val west = Geo.destination(ref, 270.0, d)

        assertTrue(north.lat > ref.lat)
        assertEquals(ref.lon, north.lon, 1e-9)
        assertTrue(south.lat < ref.lat)
        assertEquals(ref.lon, south.lon, 1e-9)
        assertTrue(east.lon > ref.lon)
        assertTrue(west.lon < ref.lon)

        assertEquals(d, Geo.distanceM(ref, north), 1e-3)
        assertEquals(d, Geo.distanceM(ref, east), 1e-3)
        assertEquals(d, Geo.distanceM(ref, south), 1e-3)
        assertEquals(d, Geo.distanceM(ref, west), 1e-3)

        assertEquals(0.0, Geo.bearingDeg(ref, north), 1e-4)
        assertEquals(90.0, Geo.bearingDeg(ref, east), 1e-3)
        assertEquals(180.0, Geo.bearingDeg(ref, south), 1e-4)
        assertEquals(270.0, Geo.bearingDeg(ref, west), 1e-3)
    }

    @Test
    fun destinationRoundTripDistanceAndBearingAtMidLatitude() {
        for (bearing in listOf(0.0, 37.5, 90.0, 142.0, 180.0, 228.3, 270.0, 319.7)) {
            for (dist in listOf(25.0, 450.0, 3_500.0)) {
                val dest = Geo.destination(ref, bearing, dist)
                assertEquals("dist for $bearing / $dist", dist, Geo.distanceM(ref, dest), 1e-3)
                val gotBearing = Geo.bearingDeg(ref, dest)
                assertEquals("bearing for $bearing / $dist", 0.0, Geo.turn(bearing, gotBearing), 1e-4)
            }
        }
    }

    @Test
    fun destinationWrapsAcrossAntimeridian() {
        val nearEast = LatLon(0.0, 179.999)
        val crossedEast = Geo.destination(nearEast, 90.0, 500.0)
        assertTrue("lon=${crossedEast.lon}", crossedEast.lon in -180.0..-179.99)
        assertEquals(0.0, crossedEast.lat, 1e-9)
        assertEquals(500.0, Geo.distanceM(nearEast, crossedEast), 1e-3)

        val nearWest = LatLon(0.0, -179.999)
        val crossedWest = Geo.destination(nearWest, 270.0, 500.0)
        assertTrue("lon=${crossedWest.lon}", crossedWest.lon in 179.99..180.0)
        assertEquals(0.0, crossedWest.lat, 1e-9)
        assertEquals(500.0, Geo.distanceM(nearWest, crossedWest), 1e-3)
    }

    @Test
    fun isBearingAwayPointingTowardOppositeAndSamePoint() {
        val target = Geo.destination(ref, 45.0, 300.0)
        assertFalse(Geo.isBearingAway(ref, 45.0, target))
        assertFalse(Geo.isBearingAway(ref, 355.0, target))
        assertTrue(Geo.isBearingAway(ref, 225.0, target))
        assertTrue(Geo.isBearingAway(ref, 180.0, target))
        assertFalse(Geo.isBearingAway(ref, 180.0, ref))
    }

    @Test
    fun isBearingAwayBoundaryAt89And91Degrees() {
        val eq = LatLon(0.0, 0.0)
        val eastTarget = Geo.destination(eq, 90.0, 200.0)
        assertFalse(Geo.isBearingAway(eq, 1.0, eastTarget))
        assertFalse(Geo.isBearingAway(eq, 179.0, eastTarget))
        assertFalse(Geo.isBearingAway(eq, 0.0, eastTarget))
        assertTrue(Geo.isBearingAway(eq, 359.0, eastTarget))
        assertTrue(Geo.isBearingAway(eq, 181.0, eastTarget))
    }
}

class TriangulationTest {
    private val bird = LatLon(40.0123, 30.4567)

    private fun observer(dx: Double, dy: Double): Observation {
        val pos = Geo.fromLocal(bird, Xy(dx, dy))
        return Observation(pos, Geo.bearingDeg(pos, bird))
    }

    @Test
    fun threeExactBearingsFindTheBird() {
        val obs = listOf(observer(-150.0, -100.0), observer(200.0, -50.0), observer(30.0, 280.0))
        val fix = Triangulation.solve(obs)
        assertTrue("expected Ok but was $fix", fix is Fix.Ok)
        fix as Fix.Ok
        assertTrue("error ${Geo.distanceM(fix.position, bird)} m", Geo.distanceM(fix.position, bird) < 2.0)
        assertTrue("warnings: ${fix.warnings}", fix.warnings.isEmpty())
        // Perfect bearings: the uncertainty is the assumed ±7° compass error over a few hundred metres.
        assertTrue("spread ${fix.spreadM}", fix.spreadM in 5.0..60.0)
        assertTrue(fix.baselineM > 15.0)
    }

    @Test
    fun weightsDoNotBreakAnExactSolution() {
        val obs = listOf(observer(-150.0, -100.0), observer(200.0, -50.0), observer(30.0, 280.0))
            .mapIndexed { i, o -> o.copy(weight = 1.0 + i) }
        val fix = Triangulation.solve(obs) as Fix.Ok
        assertTrue(Geo.distanceM(fix.position, bird) < 2.0)
    }

    @Test
    fun singleObservationFails() {
        assertTrue(Triangulation.solve(listOf(observer(100.0, 0.0))) is Fix.Failed)
        assertTrue(Triangulation.solve(emptyList()) is Fix.Failed)
    }

    @Test
    fun parallelBearingsFail() {
        val a = Observation(Geo.fromLocal(bird, Xy(0.0, 0.0)), 45.0)
        val b = Observation(Geo.fromLocal(bird, Xy(100.0, 0.0)), 45.0)
        assertTrue(Triangulation.solve(listOf(a, b)) is Fix.Failed)
        val c = Observation(Geo.fromLocal(bird, Xy(0.0, 0.0)), 0.0)
        val d = Observation(Geo.fromLocal(bird, Xy(50.0, 0.0)), 180.0) // anti-parallel is still parallel
        assertTrue(Triangulation.solve(listOf(c, d)) is Fix.Failed)
    }

    @Test
    fun bearingPointingAwayProducesWarning() {
        val good = listOf(observer(-150.0, -100.0), observer(200.0, -50.0), observer(30.0, 280.0))
        val away = observer(-120.0, 160.0).let { it.copy(bearingDeg = (it.bearingDeg + 180) % 360) }
        val fix = Triangulation.solve(good + away) as Fix.Ok
        assertTrue(Geo.distanceM(fix.position, bird) < 2.0)
        assertTrue("warnings: ${fix.warnings}", fix.warnings.any { it.contains("point away") })
    }

    @Test
    fun observersCloseTogetherProduceWarning() {
        // 12 m apart, bird 100 m away: bearings differ by ~7 degrees, solvable but baseline < 15 m.
        val obs = listOf(observer(-6.0, -100.0), observer(6.0, -100.0))
        val fix = Triangulation.solve(obs)
        assertTrue("expected Ok but was $fix", fix is Fix.Ok)
        fix as Fix.Ok
        assertTrue(fix.baselineM < 15.0)
        assertTrue("warnings: ${fix.warnings}", fix.warnings.any { it.contains("close together") })
    }
}
