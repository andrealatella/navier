package com.navier.app.source

import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.SourceId
import com.navier.app.core.Workers
import com.navier.app.engine.Flow
import com.navier.app.geo.Geo
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement

enum class MeteoField(val unit: String, val top: Double) {
    CAPE("J/kg", 3_000.0),
    SHEAR("m/s", 30.0),
}

class MeteoNode(
    val cape: DoubleArray,
    val shear: DoubleArray,
    val flowSpeed: DoubleArray,
    val flowBearing: DoubleArray,
    val windSpeed: DoubleArray = DoubleArray(0),
    val windBearing: DoubleArray = DoubleArray(0),
) {
    fun value(field: MeteoField, hour: Int): Double =
        (if (field == MeteoField.CAPE) cape else shear).getOrElse(hour) { 0.0 }
}

class MeteoGrid(val times: LongArray, val cols: Int, val rows: Int, private val nodes: List<MeteoNode>) {
    val west = Config.ITALY_W
    val south = Config.ITALY_S
    val step = Config.METEO_STEP_DEG
    val east = west + (cols - 1) * step
    val north = south + (rows - 1) * step

    fun hourIndex(now: Long): Int = times.indices.minByOrNull { abs(times[it] - now) } ?: 0

    private fun timeWeights(now: Long): Triple<Int, Int, Double> {
        if (times.size <= 1 || now <= times.first()) return Triple(0, 0, 0.0)
        if (now >= times.last()) return Triple(times.lastIndex, times.lastIndex, 0.0)
        var hi = times.indexOfFirst { it >= now }
        if (hi <= 0) return Triple(0, 0, 0.0)
        val lo = hi - 1
        val span = (times[hi] - times[lo]).toDouble().coerceAtLeast(1.0)
        return Triple(lo, hi, ((now - times[lo]) / span).coerceIn(0.0, 1.0))
    }

    private fun bilinearScalar(p: LonLat, now: Long, read: (MeteoNode, Int) -> Double?): Double? {
        if (nodes.isEmpty() || cols < 1 || rows < 1) return null
        val (h0, h1, ft) = timeWeights(now)
        val x = ((p.lon - west) / step).coerceIn(0.0, (cols - 1).toDouble())
        val y = ((p.lat - south) / step).coerceIn(0.0, (rows - 1).toDouble())
        val c0 = x.toInt().coerceAtMost((cols - 2).coerceAtLeast(0))
        val r0 = y.toInt().coerceAtMost((rows - 2).coerceAtLeast(0))
        val c1 = (c0 + 1).coerceAtMost(cols - 1)
        val r1 = (r0 + 1).coerceAtMost(rows - 1)
        val fx = (x - c0).coerceIn(0.0, 1.0)
        val fy = (y - r0).coerceIn(0.0, 1.0)
        fun sample(c: Int, r: Int): Double? {
            val node = nodes.getOrNull(r * cols + c) ?: return null
            val v0 = read(node, h0) ?: return null
            if (h0 == h1) return v0
            val v1 = read(node, h1) ?: return v0
            return v0 + (v1 - v0) * ft
        }
        val a = sample(c0, r0) ?: return null
        val b = sample(c1, r0) ?: a
        val c = sample(c0, r1) ?: a
        val d = sample(c1, r1) ?: b
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy
    }

    private fun bilinearFlow(
        p: LonLat,
        now: Long,
        speedOf: (MeteoNode, Int) -> Double?,
        bearingOf: (MeteoNode, Int) -> Double?,
    ): Flow? {
        if (nodes.isEmpty() || cols < 1 || rows < 1) return null
        val (h0, h1, ft) = timeWeights(now)
        val x = ((p.lon - west) / step).coerceIn(0.0, (cols - 1).toDouble())
        val y = ((p.lat - south) / step).coerceIn(0.0, (rows - 1).toDouble())
        val c0 = x.toInt().coerceAtMost((cols - 2).coerceAtLeast(0))
        val r0 = y.toInt().coerceAtMost((rows - 2).coerceAtLeast(0))
        val c1 = (c0 + 1).coerceAtMost(cols - 1)
        val r1 = (r0 + 1).coerceAtMost(rows - 1)
        val fx = (x - c0).coerceIn(0.0, 1.0)
        val fy = (y - r0).coerceIn(0.0, 1.0)
        fun uvAt(node: MeteoNode, h: Int): Pair<Double, Double>? {
            val s = speedOf(node, h) ?: return null
            val brg = bearingOf(node, h) ?: return null
            val rad = Geo.rad(brg)
            return (s * sin(rad)) to (s * cos(rad))
        }
        fun sample(c: Int, r: Int): Pair<Double, Double>? {
            val node = nodes.getOrNull(r * cols + c) ?: return null
            val v0 = uvAt(node, h0) ?: return null
            if (h0 == h1) return v0
            val v1 = uvAt(node, h1) ?: return v0
            return (v0.first + (v1.first - v0.first) * ft) to (v0.second + (v1.second - v0.second) * ft)
        }
        val a = sample(c0, r0) ?: return null
        val b = sample(c1, r0) ?: a
        val c = sample(c0, r1) ?: a
        val d = sample(c1, r1) ?: b
        val u = (a.first * (1 - fx) + b.first * fx) * (1 - fy) + (c.first * (1 - fx) + d.first * fx) * fy
        val v = (a.second * (1 - fx) + b.second * fx) * (1 - fy) + (c.second * (1 - fx) + d.second * fx) * fy
        val speed = hypot(u, v)
        val bearing = if (speed < 1e-6) 0.0 else (Geo.deg(atan2(u, v)) + 360.0) % 360.0
        return Flow(speed, bearing)
    }

    fun cape(p: LonLat, now: Long): Double? = bilinearScalar(p, now) { n, h -> n.cape.getOrNull(h) }

    fun shear(p: LonLat, now: Long): Double? = bilinearScalar(p, now) { n, h -> n.shear.getOrNull(h) }

    fun flow(p: LonLat, now: Long): Flow? = bilinearFlow(p, now, { n, h -> n.flowSpeed.getOrNull(h) }, { n, h -> n.flowBearing.getOrNull(h) })

    fun surfaceWind(p: LonLat, now: Long): Flow? = bilinearFlow(p, now, { n, h -> n.windSpeed.getOrNull(h) }, { n, h -> n.windBearing.getOrNull(h) })

    fun peak(field: MeteoField, hour: Int): Double = nodes.maxOfOrNull { it.value(field, hour) } ?: 0.0

    fun interpolate(field: MeteoField, hour: Int, lon: Double, lat: Double): Double {
        val x = ((lon - west) / step).coerceIn(0.0, cols - 1.0)
        val y = ((lat - south) / step).coerceIn(0.0, rows - 1.0)
        val c = x.toInt().coerceAtMost(cols - 2)
        val r = y.toInt().coerceAtMost(rows - 2)
        val fx = ease(x - c)
        val fy = ease(y - r)
        fun at(dc: Int, dr: Int) = nodes[(r + dr) * cols + c + dc].value(field, hour)
        val low = at(0, 0) * (1 - fx) + at(1, 0) * fx
        val high = at(0, 1) * (1 - fx) + at(1, 1) * fx
        return low * (1 - fy) + high * fy
    }

    private fun ease(t: Double) = t * t * (3 - 2 * t)
}

object MeteoMath {
    private fun vector(speed: Double, from: Double): DoubleArray {
        val r = Geo.rad(from)
        return doubleArrayOf(-speed * sin(r), -speed * cos(r))
    }

    fun shear(speedHigh: Double?, dirHigh: Double?, speedLow: Double?, dirLow: Double?): Double {
        if (speedHigh == null || dirHigh == null || speedLow == null || dirLow == null) return 0.0
        val high = vector(speedHigh, dirHigh)
        val low = vector(speedLow, dirLow)
        return hypot(high[0] - low[0], high[1] - low[1])
    }

    fun meanFlow(speed700: Double?, dir700: Double?, speed500: Double?, dir500: Double?): Flow? {
        if (speed700 == null || dir700 == null || speed500 == null || dir500 == null) return null
        val a = vector(speed700, dir700)
        val b = vector(speed500, dir500)
        val u = (a[0] + b[0]) / 2
        val v = (a[1] + b[1]) / 2
        return Flow(hypot(u, v), (Geo.deg(atan2(u, v)) + 360.0) % 360.0)
    }

    fun surfaceWind(speed10: Double?, dir10: Double?): Flow? {
        if (speed10 == null || dir10 == null) return null
        return Flow(speed10, ((dir10 + 180.0) % 360.0 + 360.0) % 360.0)
    }
}

class OpenMeteoSource(
    private val health: HealthBoard,
    private val wakeup: Wakeup,
    private val cacheDir: File? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val onGrid: suspend (MeteoGrid) -> Unit,
) {
    @Serializable
    private data class Location(val hourly: Hourly = Hourly())

    @Serializable
    private data class Hourly(
        val time: List<String> = emptyList(),
        val cape: List<Double?> = emptyList(),
        @SerialName("wind_speed_500hPa") val speed500: List<Double?> = emptyList(),
        @SerialName("wind_direction_500hPa") val dir500: List<Double?> = emptyList(),
        @SerialName("wind_speed_700hPa") val speed700: List<Double?> = emptyList(),
        @SerialName("wind_direction_700hPa") val dir700: List<Double?> = emptyList(),
        @SerialName("wind_speed_10m") val speed10: List<Double?> = emptyList(),
        @SerialName("wind_direction_10m") val dir10: List<Double?> = emptyList(),
    )

    private val cacheFile get() = cacheDir?.let { File(it, CACHE_NAME) }

    suspend fun run() {
        var refreshed = 0L
        val cached = withContext(Workers.heavy) { loadCache() }
        if (cached != null) {
            val (savedAt, grid) = cached
            val current = now()
            if (grid.times.isNotEmpty() && current <= grid.times.last()) {
                onGrid(grid)
                refreshed = savedAt
                if (current - savedAt < Config.METEO_REFRESH_MS) health.ok(SourceId.METEO)
            }
        }
        while (true) {
            val current = now()
            if (current - refreshed >= Config.METEO_REFRESH_MS) {
                try {
                    val text = download()
                    val grid = withContext(Workers.heavy) {
                        parse(text).also { saveCache(current, text) }
                    }
                    onGrid(grid)
                    refreshed = current
                    health.ok(SourceId.METEO)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    health.degraded(SourceId.METEO, e)
                }
            }
            wakeup.pause(Config.METEO_RETRY_MS)
        }
    }

    private suspend fun download(): String {
        val points = gridPoints()
        val url = Config.OPENMETEO_URL +
            "?latitude=" + points.joinToString(",") { it.first.toString() } +
            "&longitude=" + points.joinToString(",") { it.second.toString() } +
            "&hourly=cape,wind_speed_500hPa,wind_direction_500hPa,wind_speed_10m,wind_direction_10m," +
            "wind_speed_700hPa,wind_direction_700hPa" +
            "&models=${Config.OPENMETEO_MODEL}&wind_speed_unit=ms&forecast_days=2&timezone=UTC"
        return Net.text(url)
    }

    internal fun loadCache(): Pair<Long, MeteoGrid>? {
        val file = cacheFile?.takeIf { it.isFile } ?: return null
        return runCatching {
            val raw = file.readText()
            val cut = raw.indexOf('\n')
            if (cut <= 0) return null
            val savedAt = raw.substring(0, cut).toLong()
            savedAt to parse(raw.substring(cut + 1))
        }.getOrNull()
    }

    internal fun saveCache(savedAt: Long, text: String) {
        val dir = cacheDir ?: return
        val target = File(dir, CACHE_NAME)
        try {
            dir.mkdirs()
            val draft = File.createTempFile("meteo", null, dir)
            draft.writeText("$savedAt\n$text")
            if (!draft.renameTo(target)) {
                target.delete()
                if (!draft.renameTo(target)) draft.delete()
            }
        } catch (_: IOException) {
        }
    }

    internal fun parse(text: String): MeteoGrid = parse(text, COLS, ROWS)

    companion object {
        private const val CACHE_NAME = "icon2i.json"
        private val COLS = ((Config.ITALY_E - Config.ITALY_W) / Config.METEO_STEP_DEG).toInt() + 1
        private val ROWS = ((Config.ITALY_N - Config.ITALY_S) / Config.METEO_STEP_DEG).toInt() + 1

        private fun gridPoints(): List<Pair<Double, Double>> = (0 until ROWS).flatMap { r ->
            (0 until COLS).map { c -> (Config.ITALY_S + r * Config.METEO_STEP_DEG) to (Config.ITALY_W + c * Config.METEO_STEP_DEG) }
        }

        internal fun parse(text: String, cols: Int, rows: Int): MeteoGrid {
            val locations = (Net.json.parseToJsonElement(text) as JsonArray)
                .map { Net.json.decodeFromJsonElement<Location>(it).hourly }
            require(locations.size == cols * rows) { "griglia incompleta" }
            val start = locations.first().time.map { LocalDateTime.parse(it).toInstant(ZoneOffset.UTC).toEpochMilli() }
            require(start.isNotEmpty()) { "griglia vuota" }
            val nodes = locations.map { h ->
                val hours = start.indices
                val flows = hours.map {
                    MeteoMath.meanFlow(h.speed700.getOrNull(it), h.dir700.getOrNull(it), h.speed500.getOrNull(it), h.dir500.getOrNull(it))
                }
                val winds = hours.map { MeteoMath.surfaceWind(h.speed10.getOrNull(it), h.dir10.getOrNull(it)) }
                MeteoNode(
                    cape = DoubleArray(start.size) { h.cape.getOrNull(it) ?: 0.0 },
                    shear = DoubleArray(start.size) {
                        MeteoMath.shear(h.speed500.getOrNull(it), h.dir500.getOrNull(it), h.speed10.getOrNull(it), h.dir10.getOrNull(it))
                    },
                    flowSpeed = DoubleArray(start.size) { flows[it]?.speedMs ?: 0.0 },
                    flowBearing = DoubleArray(start.size) { flows[it]?.bearingDeg ?: 0.0 },
                    windSpeed = DoubleArray(start.size) { winds[it]?.speedMs ?: 0.0 },
                    windBearing = DoubleArray(start.size) { winds[it]?.bearingDeg ?: 0.0 },
                )
            }
            return MeteoGrid(start.toLongArray(), cols, rows, nodes)
        }
    }
}
