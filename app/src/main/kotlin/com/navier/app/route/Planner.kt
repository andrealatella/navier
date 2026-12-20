package com.navier.app.route

import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Route
import com.navier.app.core.World
import com.navier.app.geo.Geo
import com.navier.app.ui.Format
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException

class Goal(val cellId: Int? = null, val point: LonLat? = null, val intercept: Boolean = true) {
    var meetAt: Long? = null
    var side: Int? = null
}

class Intercept(val point: LonLat, val projected: Boolean, val away: Double?, val side: Int?, val note: String)

object Planner {
    fun intercept(cell: Cell, user: LonLat?, at: Long = cell.t + HORIZON_MS, side: Int? = null): Intercept {
        val motion = cell.motion
        if (motion == null || !cell.moving) {
            val state = if (motion == null) "Moto non ancora noto" else "Cella quasi ferma"
            if (user == null) return Intercept(cell.center, false, null, null, "$state: tieni la distanza.")
            val away = Geo.bearing(cell.center, user)
            val offset = offsetKm(cell, away)
            return Intercept(
                Geo.destination(cell.center, away, offset), false, away, null,
                "$state: ti porto a ${offset.roundToInt()} km dal nucleo, dal tuo lato.",
            )
        }
        val lateral = user?.let { lateralKm(cell, it) } ?: -1.0
        val chosen = side?.takeIf { abs(lateral) < SIDE_SWITCH_KM } ?: if (lateral > 0) -1 else 1
        val flank = motion.bearingDeg + 90 * chosen
        val offset = offsetKm(cell, flank)
        return Intercept(
            Geo.destination(cell.centerAt(at), flank, offset), true, flank, chosen,
            "Fianco ${Geo.compass(flank)}, a ${offset.roundToInt()} km dal nucleo, dove sarà alle ${Format.clock(at)}.",
        )
    }

    fun offsetKm(cell: Cell, bearing: Double) = max(Config.INTERCEPT_OFFSET_KM, cell.reachKm(bearing) + Config.INTERCEPT_EDGE_KM)

    private fun lateralKm(cell: Cell, user: LonLat): Double {
        val bearing = Geo.rad(cell.motion?.bearingDeg ?: 0.0)
        val east = (user.lon - cell.center.lon) * cos(Geo.rad(cell.center.lat))
        val north = user.lat - cell.center.lat
        return (sin(bearing) * north - cos(bearing) * east) * Geo.KM_PER_DEG
    }

    fun meeting(now: Long, planned: Long?, travelMin: Double): Long {
        val left = planned?.let { (it - now) / 60_000.0 }
        if (left != null && left > min(Config.INTERCEPT_HORIZON_MIN, travelMin)) return planned
        val horizon = (travelMin + 10).coerceIn(Config.INTERCEPT_HORIZON_MIN, Config.INTERCEPT_HORIZON_MAX_MIN)
        return now + (horizon * 60_000).toLong()
    }

    fun navigation(route: Route): String {
        val target = String.format(Locale.ROOT, "google.navigation:q=%.6f,%.6f&mode=d", route.destination.lat, route.destination.lon)
        return route.via?.let { target + String.format(Locale.ROOT, "&waypoints=%.6f,%.6f", it.lat, it.lon) } ?: target
    }

    fun mapsLink(route: Route): String {
        val target = String.format(
            Locale.ROOT, "https://www.google.com/maps/dir/?api=1&destination=%.6f,%.6f&travelmode=driving", route.destination.lat, route.destination.lon,
        )
        return route.via?.let { target + String.format(Locale.ROOT, "&waypoints=%.6f,%.6f", it.lat, it.lon) } ?: target
    }

    private const val HORIZON_MS = (Config.INTERCEPT_HORIZON_MIN * 60_000).toLong()
    private const val SIDE_SWITCH_KM = 3.0
}

class Scout(private val router: Router) {
    suspend fun plan(goal: Goal, world: World, now: Long, travelMin: Double? = null): Route {
        val start = checkNotNull(world.user) { "posizione assente" }.point
        val cell = world.cell(goal.cellId)
        val spot = when {
            cell == null -> null
            goal.intercept -> {
                val meetAt = Planner.meeting(now, goal.meetAt, travelMin ?: (Geo.distanceKm(start, cell.center) * Config.ROAD_MIN_PER_KM))
                goal.meetAt = meetAt
                Planner.intercept(cell, start, meetAt, goal.side).also { goal.side = it.side ?: goal.side }
            }
            else -> null
        }
        val aim = spot?.point ?: goal.point ?: checkNotNull(cell) { "cella assente" }.center
        val avoid = avoided(goal, world)
        var track = router.route(start, aim)
        var danger = Hazard.along(track.path, track.durationMin, avoid, now)
        if (spot?.away != null) for (push in PUSH_KM) {
            if (!track.motorway && !danger.atEnd) break
            val next = attempt { router.route(start, Geo.destination(spot.point, spot.away, push)) } ?: break
            track = next
            danger = Hazard.along(next.path, next.durationMin, avoid, now)
        }
        return around(start, track, danger, avoid, now).route(goal, world, now, spot)
    }

    suspend fun recheck(route: Route, goal: Goal, world: World, now: Long): Route {
        val start = checkNotNull(world.user) { "posizione assente" }.point
        val track = router.route(start, route.destination, route.via)
        val danger = Hazard.along(track.path, track.durationMin, avoided(goal, world), now)
        return route.copy(
            provider = track.provider, distanceKm = track.distanceKm, durationMin = track.durationMin, path = track.path,
            crossedCells = crossed(track, world, goal, now), exposureMin = danger.total, exposureAt = danger.soonest,
        )
    }

    private fun avoided(goal: Goal, world: World): List<Cell> =
        Hazard.threats(world.cells, goal.cellId).filter { goal.intercept || it.id != goal.cellId }

    private fun crossed(track: Track, world: World, goal: Goal, now: Long, horizonMin: Double = Config.HAZARD_HORIZON_MIN) =
        Hazard.along(track.path, track.durationMin, Hazard.threats(world.cells, goal.cellId), now, horizonMin).cells

    private class Choice(val track: Track, val danger: Danger, val horizonMin: Double = Config.HAZARD_HORIZON_MIN)

    private suspend fun around(start: LonLat, direct: Track, danger: Danger, avoid: List<Cell>, now: Long): Choice {
        var best = Choice(direct, danger)
        var safest: Choice? = null
        val obstacle = avoid.firstOrNull { it.id == danger.firstCell }
        if (danger.clear || obstacle == null) return best
        for (via in Hazard.detours(start, direct.end, direct.durationMin, obstacle, danger.firstAt, avoid, now).take(Config.DETOUR_TRIES)) {
            val track = attempt { router.route(start, direct.end, via) } ?: continue
            val extra = track.durationMin - direct.durationMin
            if (extra > Config.DETOUR_EXTRA_MIN) continue
            val horizon = Config.HAZARD_HORIZON_MIN + max(0.0, extra)
            val next = Hazard.along(track.path, track.durationMin, avoid, now, horizon)
            if (next.total < best.danger.total && next.total <= danger.total / 2) best = Choice(track, next, horizon)
            if (!Hazard.along(track.path, track.durationMin, avoid, now, horizon, Config.HAZARD_DETOUR_MARGIN_KM).clear) continue
            if (safest == null || track.durationMin < safest.track.durationMin) safest = Choice(track, next, horizon)
            if (extra <= Config.DETOUR_QUICK_MIN) break
        }
        return safest ?: best
    }

    private fun Choice.route(goal: Goal, world: World, now: Long, spot: Intercept?) = Route(
        provider = track.provider, distanceKm = track.distanceKm, durationMin = track.durationMin, path = track.path, destination = track.end,
        cellId = goal.cellId, intercept = spot != null, note = spot?.note,
        crossedCells = crossed(track, world, goal, now, horizonMin), exposureMin = danger.total, exposureAt = danger.soonest, via = track.via,
        meetAt = goal.meetAt.takeIf { spot?.projected == true },
    )

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {
        val PUSH_KM = listOf(2.5, 5.0)
    }
}
