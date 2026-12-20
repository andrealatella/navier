package com.navier.app.route

import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Route
import com.navier.app.core.RouteState
import com.navier.app.core.World
import com.navier.app.source.Net
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

class Track(
    val provider: String,
    val distanceKm: Double,
    val durationMin: Double,
    val path: List<LonLat>,
    val via: LonLat? = null,
    val motorway: Boolean = false,
) {
    val end get() = path.last()
}

class Stop(val point: LonLat, val durationMin: Double, val road: String = "")

fun interface Router {
    suspend fun route(start: LonLat, end: LonLat, via: LonLat?): Track

    suspend fun route(start: LonLat, end: LonLat) = route(start, end, null)

    suspend fun reach(start: LonLat, points: List<LonLat>): List<Stop> = emptyList()
}

class RoadRouter(private val orsKey: () -> String) : Router {
    @Serializable
    private data class OsrmReply(val routes: List<OsrmRoute> = emptyList(), val waypoints: List<OsrmPoint> = emptyList())

    @Serializable
    private data class OsrmRoute(val distance: Double, val duration: Double, val geometry: Line, val legs: List<OsrmLeg> = emptyList())

    @Serializable
    private data class OsrmLeg(val steps: List<OsrmStep> = emptyList())

    @Serializable
    private data class OsrmStep(val name: String = "", val ref: String = "")

    @Serializable
    private data class OsrmPoint(val location: List<Double>, val name: String = "")

    @Serializable
    private data class Matrix(val durations: List<List<Double?>> = emptyList(), val destinations: List<OsrmPoint?> = emptyList())

    @Serializable
    private data class Line(val coordinates: List<List<Double>> = emptyList())

    @Serializable
    private data class OrsReply(val features: List<OrsFeature> = emptyList())

    @Serializable
    private data class OrsFeature(val geometry: Line, val properties: OrsProperties = OrsProperties())

    @Serializable
    private data class OrsProperties(
        val summary: OrsSummary = OrsSummary(),
        val segments: List<OrsSegment> = emptyList(),
        @SerialName("way_points") val marks: List<Int> = emptyList(),
    )

    @Serializable
    private data class OrsSummary(val distance: Double = 0.0, val duration: Double = 0.0)

    @Serializable
    private data class OrsSegment(val steps: List<OrsStep> = emptyList())

    @Serializable
    private data class OrsStep(val name: String = "")

    private val gate = Mutex()
    private var lastCall = 0L

    override suspend fun route(start: LonLat, end: LonLat, via: LonLat?): Track {
        val stops = listOfNotNull(start, via, end)
        return if (orsKey().isBlank()) osrm(stops) else ors(stops)
    }

    override suspend fun reach(start: LonLat, points: List<LonLat>): List<Stop> {
        val stops = listOf(start) + points
        if (orsKey().isBlank()) {
            val matrix = Net.json.decodeFromString<Matrix>(askOsrm("table", stops, "sources=0&annotations=duration"))
            return reached(matrix.durations.first().drop(1), matrix.destinations.drop(1))
        }
        val places = stops.joinToString(",", "[", "]") { "[${it.lon},${it.lat}]" }
        val ends = points.indices.joinToString(",", "[", "]") { "${it + 1}" }
        val body = """{"locations":$places,"sources":[0],"destinations":$ends,"metrics":["duration"]}"""
        val matrix = Net.json.decodeFromString<Matrix>(Net.post("${Config.ORS_URL}/v2/matrix/driving-car", body, mapOf("Authorization" to orsKey())))
        return reached(matrix.durations.first(), matrix.destinations)
    }

    private fun reached(durations: List<Double?>, ends: List<OsrmPoint?>) = durations.zip(ends).mapNotNull { (seconds, end) ->
        if (seconds == null || end == null) null else Stop(LonLat(end.location[0], end.location[1]), seconds / 60, end.name)
    }

    private suspend fun askOsrm(service: String, stops: List<LonLat>, options: String): String {
        val points = stops.joinToString(";") { String.format(Locale.ROOT, "%.6f,%.6f", it.lon, it.lat) }
        return gate.withLock {
            delay((lastCall + CALL_GAP_MS - System.currentTimeMillis()).coerceIn(0, CALL_GAP_MS))
            try {
                Net.text("${Config.OSRM_URL}/$service/v1/driving/$points?$options")
            } finally {
                lastCall = System.currentTimeMillis()
            }
        }
    }

    private suspend fun osrm(stops: List<LonLat>): Track {
        val reply = Net.json.decodeFromString<OsrmReply>(askOsrm("route", stops, "overview=full&geometries=geojson&steps=true"))
        val route = reply.routes.firstOrNull() ?: error("nessuna rotta")
        val last = route.legs.lastOrNull()?.steps?.lastOrNull()
        return Track(
            "OSRM", route.distance / 1000, route.duration / 60, path(route.geometry),
            via = if (stops.size > 2) reply.waypoints.getOrNull(1)?.location?.let { LonLat(it[0], it[1]) } ?: stops[1] else null,
            motorway = last != null && motorway("${last.ref} ${last.name}"),
        )
    }

    private suspend fun ors(stops: List<LonLat>): Track {
        val body = stops.joinToString(",", """{"coordinates":[""", "]}") { "[${it.lon},${it.lat}]" }
        val text = Net.post("${Config.ORS_URL}/v2/directions/driving-car/geojson", body, mapOf("Authorization" to orsKey()))
        val feature = Net.json.decodeFromString<OrsReply>(text).features.firstOrNull() ?: error("nessuna rotta")
        val line = path(feature.geometry)
        return Track(
            "OpenRouteService", feature.properties.summary.distance / 1000, feature.properties.summary.duration / 60, line,
            via = if (stops.size > 2) feature.properties.marks.getOrNull(1)?.let(line::getOrNull) ?: stops[1] else null,
            motorway = feature.properties.segments.lastOrNull()?.steps?.takeLast(2).orEmpty().any { motorway(it.name) },
        )
    }

    private fun path(line: Line) = line.coordinates.map { LonLat(it[0], it[1]) }.ifEmpty { error("nessuna rotta") }

    companion object {
        private const val CALL_GAP_MS = 1_000L
        private val MOTORWAY = Regex("""\b(A|RA|T)\s?\d+(var)?\b|\bAutostrada\b|\bTangenziale\b""", RegexOption.IGNORE_CASE)

        fun motorway(road: String) = MOTORWAY.containsMatchIn(road)
    }
}

class RouteDesk(
    private val scope: CoroutineScope,
    private val scout: Scout,
    private val world: () -> World,
    private val now: () -> Long,
) {
    private val routeState = MutableStateFlow(RouteState())
    val state: StateFlow<RouteState> = routeState

    @Volatile
    var goal: Goal? = null
        private set
    private var job: Job? = null

    fun aim(next: Goal) {
        job?.cancel()
        goal = next
        val request = routeState.value.request + 1
        if (world().user == null) {
            routeState.value = RouteState(error = "Serve la tua posizione per calcolare la rotta.", request = request)
            return
        }
        routeState.value = RouteState(loading = true, route = routeState.value.route?.takeIf { it.cellId == next.cellId }, request = request)
        job = scope.launch {
            routeState.value = try {
                RouteState(route = scout.plan(next, world(), now()), request = request)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                RouteState(error = "Il servizio di routing non risponde. Riprova tra poco.", request = request)
            }
        }
    }

    fun clear() {
        job?.cancel()
        goal = null
        routeState.value = RouteState(request = routeState.value.request)
    }

    suspend fun refresh(): Boolean {
        val aimed = goal ?: return true
        val latest = world()
        val idle = routeState.value.loading || latest.user == null || aimed.cellId != null && latest.cell(aimed.cellId) == null
        if (idle) return true
        return try {
            val route = scout.plan(aimed, latest, now(), routeState.value.route?.durationMin)
            show(aimed, route)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    fun show(owner: Goal, route: Route) {
        if (goal === owner) routeState.update { it.copy(loading = false, route = route, error = null) }
    }
}
