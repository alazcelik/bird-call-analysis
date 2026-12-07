package io.github.alazcelik.birdcall.location

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLon(val lat: Double, val lon: Double)
data class Xy(val x: Double, val y: Double) // metres, x = east, y = north

object Geo {
    private const val R = 6_371_008.8
    private fun rad(d: Double) = d * PI / 180
    private fun deg(r: Double) = r * 180 / PI

    fun toLocal(ref: LatLon, p: LatLon) = Xy(
        x = rad(p.lon - ref.lon) * R * cos(rad(ref.lat)),
        y = rad(p.lat - ref.lat) * R,
    )

    fun fromLocal(ref: LatLon, p: Xy) = LatLon(
        lat = ref.lat + deg(p.y / R),
        lon = ref.lon + deg(p.x / (R * cos(rad(ref.lat)))),
    )

    fun distanceM(a: LatLon, b: LatLon): Double {
        val dLat = rad(b.lat - a.lat)
        val dLon = rad(b.lon - a.lon)
        val h = sin(dLat / 2).let { it * it } + cos(rad(a.lat)) * cos(rad(b.lat)) * sin(dLon / 2).let { it * it }
        return 2 * R * asin(sqrt(h))
    }

    fun bearingDeg(a: LatLon, b: LatLon): Double {
        val y = sin(rad(b.lon - a.lon)) * cos(rad(b.lat))
        val x = cos(rad(a.lat)) * sin(rad(b.lat)) - sin(rad(a.lat)) * cos(rad(b.lat)) * cos(rad(b.lon - a.lon))
        return (deg(atan2(y, x)) + 360) % 360
    }

    /** Signed smallest difference target - heading in degrees, in (-180, 180]. */
    fun turn(heading: Double, target: Double): Double = ((target - heading + 540) % 360) - 180

    /** Forward geodesic point starting at [origin], travelling [distanceM] metres along [bearingDeg] (clockwise from true north). */
    fun destination(origin: LatLon, bearingDeg: Double, distanceM: Double): LatLon {
        if (distanceM == 0.0) return origin
        val phi1 = rad(origin.lat)
        val lam1 = rad(origin.lon)
        val theta = rad(bearingDeg)
        val delta = distanceM / R
        val sinPhi2 = sin(phi1) * cos(delta) + cos(phi1) * sin(delta) * cos(theta)
        val phi2 = asin(sinPhi2.coerceIn(-1.0, 1.0))
        val lam2 = lam1 + atan2(sin(theta) * sin(delta) * cos(phi1), cos(delta) - sin(phi1) * sin(phi2))
        val lonDeg = ((deg(lam2) + 540.0) % 360.0) - 180.0
        return LatLon(deg(phi2), lonDeg)
    }

    /** True when the bearing from [obs] points more than 90° away from [target]. */
    fun isBearingAway(obs: LatLon, bearingDeg: Double, target: LatLon): Boolean {
        if (distanceM(obs, target) < 1e-6) return false
        return abs(turn(bearingDeg, bearingDeg(obs, target))) > 90.0
    }
}

data class Observation(val pos: LatLon, val bearingDeg: Double, val weight: Double = 1.0)

sealed interface Fix {
    data class Ok(
        val position: LatLon,
        val spreadM: Double,
        val baselineM: Double,
        val warnings: List<String>,
    ) : Fix

    data class Failed(val reason: String) : Fix
}

/** Least-squares intersection of compass bearings taken from different positions. */
object Triangulation {
    private const val COMPASS_ERROR_RAD = 7.0 * PI / 180
    fun solve(observations: List<Observation>): Fix {
        if (observations.size < 2) return Fix.Failed("Take at least two bearings from different spots.")
        val ref = LatLon(observations.map { it.pos.lat }.average(), observations.map { it.pos.lon }.average())
        var a11 = 0.0; var a12 = 0.0; var a22 = 0.0; var b1 = 0.0; var b2 = 0.0
        val lines = observations.map { o ->
            val p = Geo.toLocal(ref, o.pos)
            val r = o.bearingDeg * PI / 180
            val dx = sin(r)
            val dy = cos(r)
            val m11 = 1 - dx * dx
            val m12 = -dx * dy
            val m22 = 1 - dy * dy
            a11 += o.weight * m11; a12 += o.weight * m12; a22 += o.weight * m22
            b1 += o.weight * (m11 * p.x + m12 * p.y)
            b2 += o.weight * (m12 * p.x + m22 * p.y)
            Triple(p, dx, dy)
        }
        val det = a11 * a22 - a12 * a12
        if (abs(det) < 1e-3) return Fix.Failed("The bearings are almost parallel. Walk sideways and take another one.")
        val x = (a22 * b1 - a12 * b2) / det
        val y = (a11 * b2 - a12 * b1) / det
        var sumSq = 0.0
        var behind = 0
        for ((p, dx, dy) in lines) {
            val vx = x - p.x
            val vy = y - p.y
            if (vx * dx + vy * dy < 0) behind++
            val perp = vx * dy - vy * dx
            sumSq += perp * perp
        }
        val pos0 = Geo.fromLocal(ref, Xy(x, y))
        // Phone compasses are good to roughly ±7°, so the error grows with distance to the bird.
        // Residuals only say something once there are 3+ bearings; with 2 lines they always meet exactly.
        val meanDist = observations.map { Geo.distanceM(it.pos, pos0) }.average()
        val angular = meanDist * COMPASS_ERROR_RAD
        val residual = if (lines.size >= 3) sqrt(sumSq / (lines.size - 2)) else 0.0
        val spread = maxOf(angular, residual)
        val baseline = lines.maxOf { (p, _, _) -> hypot(p.x, p.y) } * 2
        val pos = pos0
        val far = observations.maxOf { Geo.distanceM(it.pos, pos) }
        val warnings = buildList {
            if (behind > 0) add("$behind bearing(s) point away from the estimate. Check or delete them.")
            if (baseline < 15) add("Your positions are very close together. Spread out by 30 m or more.")
            if (far > 3000) add("The estimate is over 3 km away. The bearings are probably inaccurate.")
            if (observations.size == 2) add("Two bearings always cross somewhere. Take a third to check the estimate.")
        }
        return Fix.Ok(pos, spread, baseline, warnings)
    }
}
