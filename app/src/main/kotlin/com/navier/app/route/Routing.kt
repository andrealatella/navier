package com.navier.app.route

import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Route
import com.navier.app.core.RouteState
import com.navier.app.core.World
import com.navier.app.geo.Geo
import com.navier.app.source.Net
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

class Intercept(val point: LonLat, val projected: Boolean, val note: String)

object Planner {
    fun intercept(cell: Cell, user: LonLat?): Intercept {
        val motion = cell.motion
        if (motion == null || motion.speedKmh < 1.0) {
            return Intercept(cell.center, false, "Cella ferma: rotta verso la posizione attuale, tieni la distanza.")
        }
        val ahead = Geo.destination(cell.center, motion.bearingDeg, motion.speedKmh * Config.INTERCEPT_HORIZON_MIN / 60.0)
        val flank = if (user != null && side(cell, user) > 0) motion.bearingDeg - 90 else motion.bearingDeg + 90
        val note = "Fianco ${Geo.compass(flank)}, a ${Config.INTERCEPT_OFFSET_KM.roundToInt()} km dal nucleo, " +
            "dove sarà tra ${Config.INTERCEPT_HORIZON_MIN.roundToInt()} minuti."
        return Intercept(Geo.destination(ahead, flank, Config.INTERCEPT_OFFSET_KM), true, note)
    }

    private fun side(cell: Cell, user: LonLat): Double {
        val bearing = Geo.rad(cell.motion?.bearingDeg ?: 0.0)
        val east = (user.lon - cell.center.lon) * cos(Geo.rad(cell.center.lat))
        val north = user.lat - cell.center.lat
        return sin(bearing) * north - cos(bearing) * east
    }

    fun crossed(path: List<LonLat>, cells: List<Cell>): List<Int> {
        val step = maxOf(1, path.size / 200)
        val samples = path.filterIndexed { i, _ -> i % step == 0 }
        return cells.filter { cell ->
            val cones = listOf(cell.cone(30), cell.cone(60)).filter { it.isNotEmpty() }
            samples.any { p -> cones.any { Geo.inRing(p, it) } }
        }.map { it.id }.sorted()
    }

    fun mapsLink(p: LonLat): String =
        String.format(Locale.ROOT, "https://www.google.com/maps/dir/?api=1&destination=%.6f,%.6f&travelmode=driving", p.lat, p.lon)
}

class RouteDesk(private val scope: CoroutineScope, private val orsKey: () -> String) {
    @Serializable
    private data class OsrmReply(val code: String = "", val routes: List<OsrmRoute> = emptyList())

    @Serializable
    private data class OsrmRoute(val distance: Double, val duration: Double, val geometry: Line)

    @Serializable
    private data class Line(val coordinates: List<List<Double>> = emptyList())

    @Serializable
    private data class OrsReply(val features: List<OrsFeature> = emptyList())

    @Serializable
    private data class OrsFeature(val geometry: Line, val properties: OrsProperties = OrsProperties())

    @Serializable
    private data class OrsProperties(val summary: OrsSummary = OrsSummary())

    @Serializable
    private data class OrsSummary(val distance: Double = 0.0, val duration: Double = 0.0)

    private val routeState = MutableStateFlow(RouteState())
    val state: StateFlow<RouteState> = routeState
    private var job: Job? = null

    fun toCell(world: World, cell: Cell, intercept: Boolean) {
        val plan = if (intercept) Planner.intercept(cell, world.user?.point) else null
        plan(world, plan?.point ?: cell.center, cell.id, plan?.projected == true, plan?.note)
    }

    fun toPoint(world: World, point: LonLat) = plan(world, point, null, false, null)

    fun clear() {
        job?.cancel()
        routeState.value = RouteState()
    }

    private fun plan(world: World, destination: LonLat, cellId: Int?, intercept: Boolean, note: String?) {
        job?.cancel()
        val start = world.user?.point
        if (start == null) {
            routeState.value = RouteState(error = "Serve la tua posizione per calcolare la rotta.")
            return
        }
        routeState.value = RouteState(loading = true, route = routeState.value.route?.takeIf { it.cellId == cellId })
        job = scope.launch {
            routeState.value = try {
                val base = if (orsKey().isBlank()) osrm(start, destination) else ors(start, destination)
                RouteState(
                    route = base.copy(
                        cellId = cellId,
                        intercept = intercept,
                        note = note,
                        crossedCells = Planner.crossed(base.path, world.cells),
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                RouteState(error = "Il servizio di routing non risponde. Riprova tra poco.")
            }
        }
    }

    private suspend fun osrm(start: LonLat, end: LonLat): Route {
        val points = String.format(Locale.ROOT, "%.6f,%.6f;%.6f,%.6f", start.lon, start.lat, end.lon, end.lat)
        val url = "${Config.OSRM_URL}/route/v1/driving/$points?overview=full&geometries=geojson&steps=false"
        val reply = Net.json.decodeFromString<OsrmReply>(Net.text(url))
        val route = reply.routes.firstOrNull() ?: error("nessuna rotta")
        return Route("OSRM", route.distance / 1000, route.duration / 60, path(route.geometry), end)
    }

    private suspend fun ors(start: LonLat, end: LonLat): Route {
        val body = """{"coordinates":[[${start.lon},${start.lat}],[${end.lon},${end.lat}]]}"""
        val text = Net.post("${Config.ORS_URL}/v2/directions/driving-car/geojson", body, mapOf("Authorization" to orsKey()))
        val feature = Net.json.decodeFromString<OrsReply>(text).features.firstOrNull() ?: error("nessuna rotta")
        val summary = feature.properties.summary
        return Route("OpenRouteService", summary.distance / 1000, summary.duration / 60, path(feature.geometry), end)
    }

    private fun path(line: Line) = line.coordinates.map { LonLat(it[0], it[1]) }
}
