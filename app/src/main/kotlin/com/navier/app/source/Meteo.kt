package com.navier.app.source

import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.SourceId
import com.navier.app.engine.Flow
import com.navier.app.geo.Geo
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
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

    private fun nearest(p: LonLat): MeteoNode? {
        val col = ((p.lon - west) / step).roundToInt().coerceIn(0, cols - 1)
        val row = ((p.lat - south) / step).roundToInt().coerceIn(0, rows - 1)
        return nodes.getOrNull(row * cols + col)
    }

    fun cape(p: LonLat, now: Long): Double? = nearest(p)?.cape?.getOrNull(hourIndex(now))

    fun shear(p: LonLat, now: Long): Double? = nearest(p)?.shear?.getOrNull(hourIndex(now))

    fun flow(p: LonLat, now: Long): Flow? {
        val node = nearest(p) ?: return null
        val i = hourIndex(now)
        return Flow(node.flowSpeed.getOrNull(i) ?: return null, node.flowBearing[i])
    }

    fun surfaceWind(p: LonLat, now: Long): Flow? {
        val node = nearest(p) ?: return null
        val i = hourIndex(now)
        return Flow(node.windSpeed.getOrNull(i) ?: return null, node.windBearing.getOrNull(i) ?: return null)
    }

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

    suspend fun run() {
        var refreshed = 0L
        while (true) {
            if (System.currentTimeMillis() - refreshed >= Config.METEO_REFRESH_MS) {
                try {
                    onGrid(fetch())
                    refreshed = System.currentTimeMillis()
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

    private suspend fun fetch(): MeteoGrid {
        val cols = ((Config.ITALY_E - Config.ITALY_W) / Config.METEO_STEP_DEG).toInt() + 1
        val rows = ((Config.ITALY_N - Config.ITALY_S) / Config.METEO_STEP_DEG).toInt() + 1
        val points = (0 until rows).flatMap { r ->
            (0 until cols).map { c -> (Config.ITALY_S + r * Config.METEO_STEP_DEG) to (Config.ITALY_W + c * Config.METEO_STEP_DEG) }
        }
        val url = Config.OPENMETEO_URL +
            "?latitude=" + points.joinToString(",") { it.first.toString() } +
            "&longitude=" + points.joinToString(",") { it.second.toString() } +
            "&hourly=cape,wind_speed_500hPa,wind_direction_500hPa,wind_speed_10m,wind_direction_10m," +
            "wind_speed_700hPa,wind_direction_700hPa" +
            "&models=${Config.OPENMETEO_MODEL}&wind_speed_unit=ms&forecast_days=2&timezone=UTC"
        val locations = (Net.json.parseToJsonElement(Net.text(url)) as JsonArray)
            .map { Net.json.decodeFromJsonElement<Location>(it).hourly }
        require(locations.size == points.size) { "griglia incompleta" }
        val start = locations.first().time.map { LocalDateTime.parse(it).toInstant(ZoneOffset.UTC).toEpochMilli() }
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
