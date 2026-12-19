package com.navier.app.engine

import com.navier.app.core.LonLat
import com.navier.app.geo.Geo
import com.navier.app.geo.Raster
import com.navier.app.geo.TransverseMercator
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt

class GridFrame(val width: Int, val height: Int, val left: Double, val top: Double, val pixel: Double) {
    val west get() = Geo.lonOf(left)
    val east get() = Geo.lonOf(left + width * pixel)
    val north get() = Geo.latOf(top)
    val south get() = Geo.latOf(top - height * pixel)
}

class EchoGrid(val frame: GridFrame, val halfDbz: ByteArray)

class RadarFrame(
    val t: Long,
    val grid: GridFrame,
    val shade: ByteArray,
    val maxDbz: Double,
    val strongPixels: Int,
)

object DpcProjection {
    val transverse = TransverseMercator(42.0, 12.5)
}

class RadarWarp(
    private val width: Int,
    private val height: Int,
    private val x0: Double,
    private val y0: Double,
    private val px: Double,
) {
    val frame: GridFrame
    private val lookup: IntArray

    init {
        val projection = DpcProjection.transverse
        val out = DoubleArray(2)
        fun mercator(col: Double, row: Double): DoubleArray {
            projection.inverse(x0 + col * px, y0 - row * px, out)
            return doubleArrayOf(Geo.mercatorX(out[0]), Geo.mercatorY(out[1]))
        }
        val edge = (0..64).flatMap { k ->
            val c = width * k / 64.0
            val r = height * k / 64.0
            listOf(mercator(c, 0.0), mercator(c, height.toDouble()), mercator(0.0, r), mercator(width.toDouble(), r))
        }
        val left = edge.minOf { it[0] }
        val top = edge.maxOf { it[1] }
        val a = mercator(0.0, 0.0)
        val b = mercator(width.toDouble(), height.toDouble())
        val pixel = hypot(b[0] - a[0], b[1] - a[1]) / hypot(width.toDouble(), height.toDouble())
        val w = floor((edge.maxOf { it[0] } - left) / pixel + 0.5).toInt()
        val h = floor((top - edge.minOf { it[1] }) / pixel + 0.5).toInt()
        frame = GridFrame(w, h, left, top, pixel)
        lookup = buildLookup(projection)
    }

    private fun buildLookup(projection: TransverseMercator): IntArray {
        val w = frame.width
        val h = frame.height
        val cols = (w - 1) / STEP + 2
        val rows = (h - 1) / STEP + 2
        val nodeX = DoubleArray(cols * rows)
        val nodeY = DoubleArray(cols * rows)
        val out = DoubleArray(2)
        for (r in 0 until rows) for (c in 0 until cols) {
            val lon = Geo.lonOf(frame.left + (c * STEP + 0.5) * frame.pixel)
            val lat = Geo.latOf(frame.top - (r * STEP + 0.5) * frame.pixel)
            projection.forward(lon, lat, out)
            nodeX[r * cols + c] = (out[0] - x0) / px
            nodeY[r * cols + c] = (y0 - out[1]) / px
        }
        val table = IntArray(w * h)
        for (y in 0 until h) {
            val r = y / STEP
            val fy = (y % STEP) / STEP.toDouble()
            for (x in 0 until w) {
                val i = r * cols + x / STEP
                val fx = (x % STEP) / STEP.toDouble()
                val sx = mix(mix(nodeX[i], nodeX[i + 1], fx), mix(nodeX[i + cols], nodeX[i + cols + 1], fx), fy)
                val sy = mix(mix(nodeY[i], nodeY[i + 1], fx), mix(nodeY[i + cols], nodeY[i + cols + 1], fx), fy)
                val col = floor(sx).toInt()
                val row = floor(sy).toInt()
                table[y * w + x] = if (col in 0 until width && row in 0 until height) row * width + col else -1
            }
        }
        return table
    }

    private fun mix(a: Double, b: Double, t: Double) = a + (b - a) * t

    fun matches(r: Raster) =
        r.width == width && r.height == height && r.originX == x0 && r.originY == y0 && r.pixel == px

    fun warp(raster: Raster): EchoGrid {
        val out = ByteArray(lookup.size)
        for (i in lookup.indices) {
            val source = lookup[i]
            if (source < 0) continue
            val v = raster.values[source]
            if (v >= MIN_DBZ) out[i] = (v * 2f).roundToInt().coerceAtMost(255).toByte()
        }
        return EchoGrid(frame, out)
    }

    companion object {
        private const val STEP = 16
        private const val MIN_DBZ = 10f

        fun of(r: Raster) = RadarWarp(r.width, r.height, r.originX, r.originY, r.pixel)
    }
}

object RadarShader {
    private val STOPS = arrayOf(
        doubleArrayOf(10.0, 0.0, 160.0, 220.0),
        doubleArrayOf(20.0, 0.0, 200.0, 90.0),
        doubleArrayOf(30.0, 240.0, 220.0, 40.0),
        doubleArrayOf(40.0, 245.0, 150.0, 30.0),
        doubleArrayOf(47.0, 230.0, 40.0, 40.0),
        doubleArrayOf(52.0, 170.0, 0.0, 60.0),
        doubleArrayOf(57.0, 220.0, 60.0, 220.0),
        doubleArrayOf(65.0, 255.0, 255.0, 255.0),
    )
    private const val EDGE_DBZ = 4.0
    private const val FULL_DBZ = 45.0
    private const val GAMMA = 0.85
    private const val MAX_ALPHA = 235.0
    private const val SIGMA = 1.1
    private const val REACH = 3
    private const val STRONG_HALF_DBZ = 70

    val palette = IntArray(256) { i ->
        val dbz = i / 255.0 * 64.0
        val alpha = ((dbz - EDGE_DBZ) / (FULL_DBZ - EDGE_DBZ)).coerceIn(0.0, 1.0).pow(GAMMA) * MAX_ALPHA
        (alpha.toInt() shl 24) or colorOf(dbz)
    }

    private val kernel: FloatArray = run {
        val raw = DoubleArray(2 * REACH + 1) { exp(-(it - REACH) * (it - REACH) / (2 * SIGMA * SIGMA)) }
        val sum = raw.sum()
        FloatArray(raw.size) { (raw[it] / sum).toFloat() }
    }

    private fun colorOf(dbz: Double): Int {
        val above = STOPS.indexOfFirst { it[0] >= dbz }
        val a = if (above < 0) STOPS.last() else STOPS[maxOf(0, above - 1)]
        val b = if (above < 0) STOPS.last() else STOPS[above]
        val t = if (b[0] == a[0]) 0.0 else (dbz - a[0]) / (b[0] - a[0])
        fun channel(i: Int) = (a[i] + (b[i] - a[i]) * t).roundToInt()
        return (channel(1) shl 16) or (channel(2) shl 8) or channel(3)
    }

    fun render(t: Long, echo: EchoGrid): RadarFrame {
        val w = echo.frame.width
        val h = echo.frame.height
        val source = echo.halfDbz
        val active = BooleanArray(h)
        val pass = FloatArray(w * h)
        val scale = (0.5 / 64.0 * 255.0).toFloat()
        var strong = 0
        var peak = 0
        for (y in 0 until h) {
            val base = y * w
            for (x in 0 until w) {
                val v = source[base + x].toInt() and 0xFF
                if (v == 0) continue
                active[y] = true
                if (v > peak) peak = v
                if (v >= STRONG_HALF_DBZ) strong++
                val scaled = v * scale
                for (k in maxOf(-REACH, -x)..minOf(REACH, w - 1 - x)) pass[base + x + k] += scaled * kernel[k + REACH]
            }
        }
        val shade = ByteArray(w * h)
        for (y in 0 until h) {
            val from = maxOf(0, y - REACH)
            val to = minOf(h - 1, y + REACH)
            if ((from..to).none { active[it] }) continue
            val base = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (s in from..to) sum += pass[s * w + x] * kernel[s - y + REACH]
                if (sum >= 1f) shade[base + x] = sum.toInt().coerceAtMost(255).toByte()
            }
        }
        return RadarFrame(t, echo.frame, shade, peak / 2.0, strong)
    }
}

class ProductGrid(private val raster: Raster, val t: Long) {
    private fun locate(p: LonLat): IntArray {
        val out = DoubleArray(2)
        DpcProjection.transverse.forward(p.lon, p.lat, out)
        return intArrayOf(
            floor((raster.originY - out[1]) / raster.pixel).toInt(),
            floor((out[0] - raster.originX) / raster.pixel).toInt(),
        )
    }

    fun maxWithin(p: LonLat, radiusKm: Double): Double? {
        val (row, col) = locate(p)
        val reach = maxOf(1, ceil(radiusKm * 1000 / raster.pixel).toInt())
        var best = NODATA
        for (r in maxOf(0, row - reach)..minOf(raster.height - 1, row + reach)) {
            for (c in maxOf(0, col - reach)..minOf(raster.width - 1, col + reach)) {
                best = maxOf(best, raster.values[r * raster.width + c])
            }
        }
        return best.takeIf { it > NODATA }?.toDouble()
    }

    private companion object {
        const val NODATA = -100f
    }
}
