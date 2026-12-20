package com.navier.app.geo

import com.navier.app.core.LonLat
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

object Geo {
    const val EARTH_KM = 6371.0088
    const val KM_PER_DEG = 111.194
    private const val MERCATOR_R = 6378137.0
    private val CARDINALS = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
    private val SPOKEN = arrayOf("nord", "nord est", "est", "sud est", "sud", "sud ovest", "ovest", "nord ovest")

    fun rad(deg: Double) = deg * PI / 180.0
    fun deg(rad: Double) = rad * 180.0 / PI

    fun distanceKm(a: LonLat, b: LonLat): Double {
        val p1 = rad(a.lat)
        val p2 = rad(b.lat)
        val dp = sin(rad(b.lat - a.lat) / 2)
        val dl = sin(rad(b.lon - a.lon) / 2)
        return 2 * EARTH_KM * asin(min(1.0, sqrt(dp * dp + cos(p1) * cos(p2) * dl * dl)))
    }

    fun bearing(a: LonLat, b: LonLat): Double {
        val p1 = rad(a.lat)
        val p2 = rad(b.lat)
        val dl = rad(b.lon - a.lon)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (deg(atan2(y, x)) + 360.0) % 360.0
    }

    fun destination(from: LonLat, bearing: Double, distanceKm: Double): LonLat {
        val ang = distanceKm / EARTH_KM
        val br = rad(bearing)
        val p1 = rad(from.lat)
        val p2 = asin(sin(p1) * cos(ang) + cos(p1) * sin(ang) * cos(br))
        val l2 = rad(from.lon) + atan2(sin(br) * sin(ang) * cos(p1), cos(ang) - sin(p1) * sin(p2))
        return LonLat(deg(l2), deg(p2))
    }

    private fun octant(bearing: Double) = (((bearing % 360.0) + 360.0) % 360.0 / 45.0).roundToInt() % 8

    fun compass(bearing: Double): String = CARDINALS[octant(bearing)]

    fun spoken(bearing: Double): String = SPOKEN[octant(bearing)]

    fun signedDeviation(bearing: Double, reference: Double): Double =
        ((bearing - reference + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

    fun inRing(p: LonLat, ring: List<LonLat>): Boolean {
        if (ring.size < 3) return false
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a.lat > p.lat) != (b.lat > p.lat) &&
                p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon
            ) inside = !inside
            j = i
        }
        return inside
    }

    fun distanceToRingKm(p: LonLat, ring: List<LonLat>): Double {
        if (inRing(p, ring)) return 0.0
        val ky = KM_PER_DEG
        val kx = ky * cos(rad(p.lat))
        var best = Double.MAX_VALUE
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            val ax = (a.lon - p.lon) * kx
            val ay = (a.lat - p.lat) * ky
            val dx = (b.lon - a.lon) * kx
            val dy = (b.lat - a.lat) * ky
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
            best = minOf(best, hypot(ax + t * dx, ay + t * dy))
        }
        return best
    }

    fun circle(center: LonLat, radiusKm: Double, steps: Int = 72): List<LonLat> =
        (0..steps).map { destination(center, it * 360.0 / steps, radiusKm) }

    fun mercatorX(lon: Double) = rad(lon) * MERCATOR_R
    fun mercatorY(lat: Double) = ln(tan(PI / 4 + rad(lat) / 2)) * MERCATOR_R
    fun lonOf(x: Double) = deg(x / MERCATOR_R)
    fun latOf(y: Double) = deg(2 * atan(exp(y / MERCATOR_R)) - PI / 2)

    fun simplify(points: List<DoubleArray>, tolerance: Double): List<DoubleArray> {
        if (points.size < 4) return points
        val keep = BooleanArray(points.size)
        val closed = points.first().contentEquals(points.last())
        val last = points.size - 1
        keep[0] = true
        keep[last] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        if (closed) {
            val far = (1 until last).maxBy { hypot(points[it][0] - points[0][0], points[it][1] - points[0][1]) }
            keep[far] = true
            stack += 0 to far
            stack += far to last
        } else {
            stack += 0 to last
        }
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var worst = tolerance
            var index = -1
            for (i in a + 1 until b) {
                val d = segmentDistance(points[i], points[a], points[b])
                if (d > worst) {
                    worst = d
                    index = i
                }
            }
            if (index > 0) {
                keep[index] = true
                stack += a to index
                stack += index to b
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    private fun segmentDistance(p: DoubleArray, a: DoubleArray, b: DoubleArray): Double {
        val dx = b[0] - a[0]
        val dy = b[1] - a[1]
        val len = dx * dx + dy * dy
        val t = if (len == 0.0) 0.0 else (((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len).coerceIn(0.0, 1.0)
        return hypot(p[0] - (a[0] + t * dx), p[1] - (a[1] + t * dy))
    }

    fun round(ring: List<DoubleArray>, passes: Int): List<DoubleArray> {
        var current = ring
        repeat(passes) {
            val next = ArrayList<DoubleArray>(current.size * 2)
            for (i in 0 until current.size - 1) {
                val a = current[i]
                val b = current[i + 1]
                next += doubleArrayOf(a[0] * 0.75 + b[0] * 0.25, a[1] * 0.75 + b[1] * 0.25)
                next += doubleArrayOf(a[0] * 0.25 + b[0] * 0.75, a[1] * 0.25 + b[1] * 0.75)
            }
            next += next.first()
            current = next
        }
        return current
    }
}
