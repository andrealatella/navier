package com.navier.app.geo

import com.navier.app.core.LonLat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.tan

data class TileRange(val zoom: Int, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val columns get() = right - left + 1
    val rows get() = bottom - top + 1

    companion object {
        fun around(points: List<LonLat>, zoom: Int): TileRange {
            val x = points.map { floor(column(it.lon, zoom)).toInt() }
            val y = points.map { floor(row(it.lat, zoom)).toInt() }
            return TileRange(zoom, x.min(), y.min(), x.max(), y.max())
        }

        fun column(lon: Double, zoom: Int) = (lon + 180) / 360 * (1 shl zoom)

        fun row(lat: Double, zoom: Int) = (1 - ln(tan(PI / 4 + Geo.rad(lat) / 2)) / PI) / 2 * (1 shl zoom)
    }
}

class Relief(val range: TileRange, private val heights: FloatArray) {
    private val width = range.columns * TILE
    private val height = range.rows * TILE

    init {
        require(heights.size == width * height)
    }

    private fun x(p: LonLat) = (TileRange.column(p.lon, range.zoom) - range.left) * TILE - 0.5

    private fun y(p: LonLat) = (TileRange.row(p.lat, range.zoom) - range.top) * TILE - 0.5

    private fun sample(x: Double, y: Double): Double {
        val cx = x.coerceIn(0.0, width - 1.001)
        val cy = y.coerceIn(0.0, height - 1.001)
        val i = cx.toInt()
        val j = cy.toInt()
        val fx = cx - i
        val fy = cy - j
        val at = j * width + i
        return (heights[at] * (1 - fx) + heights[at + 1] * fx) * (1 - fy) + (heights[at + width] * (1 - fx) + heights[at + width + 1] * fx) * fy
    }

    fun elevationM(p: LonLat) = sample(x(p), y(p))

    fun meanM(center: LonLat, radiusKm: Double): Double {
        val around = listOf(0.5, 1.0).flatMap { ring -> (0 until 360 step 45).map { Geo.destination(center, it.toDouble(), radiusKm * ring) } }
        return (around + center).map(::elevationM).average()
    }

    fun hiddenM(from: LonLat, to: LonLat, groundM: Double): Double {
        val far = Geo.distanceKm(from, to)
        val ax = x(from)
        val ay = y(from)
        val dx = x(to) - ax
        val dy = y(to) - ay
        val eye = sample(ax, ay) + EYE_M
        var slope = Double.NEGATIVE_INFINITY
        var km = NEAR_KM
        while (km < far) {
            val f = km / far
            slope = max(slope, (sample(ax + dx * f, ay + dy * f) - dropM(km) - eye) / km)
            km += STEP_KM
        }
        return (eye + slope * far + dropM(far) - groundM).coerceAtLeast(0.0)
    }

    fun steepest(path: List<LonLat>, lengthKm: Double): Double {
        var worst = 0.0
        var walked = 0.0
        var since = 0.0
        var before = elevationM(path.last())
        for (i in path.size - 1 downTo 1) {
            val a = path[i]
            val b = path[i - 1]
            val length = Geo.distanceKm(a, b)
            var along = GRADE_KM - since
            while (along <= length) {
                val f = along / length
                val here = elevationM(LonLat(a.lon + (b.lon - a.lon) * f, a.lat + (b.lat - a.lat) * f))
                worst = max(worst, abs(here - before) / (GRADE_KM * 1000))
                before = here
                walked += GRADE_KM
                if (walked >= lengthKm) return worst
                along += GRADE_KM
            }
            since = length - (along - GRADE_KM)
        }
        return worst
    }

    companion object {
        const val TILE = 256
        private const val EYE_M = 2.0
        private const val NEAR_KM = 0.1
        private const val STEP_KM = 0.08
        private const val GRADE_KM = 0.25
        private const val REFRACTION = 7.0 / 6.0

        private fun dropM(km: Double) = km * km / (2 * REFRACTION * Geo.EARTH_KM) * 1000

        fun terrarium(pixel: Int): Float =
            ((pixel shr 16 and 0xFF) * 256f + (pixel shr 8 and 0xFF) + (pixel and 0xFF) / 256f - 32768f).coerceAtLeast(0f)
    }
}
