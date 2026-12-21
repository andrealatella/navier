package com.navier.app.route

import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Route
import com.navier.app.core.Vista
import com.navier.app.core.World
import com.navier.app.geo.Geo
import com.navier.app.source.Ground
import com.navier.app.ui.Format
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

class Goal(val cellId: Int? = null, val point: LonLat? = null, val intercept: Boolean = true) {
    var meetAt: Long? = null
    var side: Int? = null
    var perch: Perch? = null
}

class Intercept(val point: LonLat, val projected: Boolean, val side: Int?, val stand: Stand?, val note: (Double) -> String)

object Planner {
    fun intercept(
        cell: Cell,
        user: LonLat?,
        at: Long = cell.t + HORIZON_MS,
        side: Int? = null,
        preferInflow: Boolean = true,
    ): Intercept {
        val motion = cell.motion
        if (motion == null || !cell.moving) {
            val state = if (motion == null) "Moto non ancora noto" else "Cella quasi ferma"
            if (user == null) return Intercept(cell.center, false, null, null) { "$state: tieni la distanza." }
            val away = Geo.bearing(cell.center, user)
            val stand = Stand(cell, at, away, offsetKm(cell, away))
            return Intercept(stand.spot(0.0, 0.0), false, null, stand) { km -> "$state: ti porto a ${km.roundToInt()} km dal nucleo, dal tuo lato." }
        }
        val lateral = user?.let { cell.lateralKm(it) } ?: -1.0
        val userSide = if (lateral > 0) -1 else 1
        val inflow = cell.preferredFlank
        val chosen = when {
            preferInflow && inflow != null -> inflow
            else -> side?.takeIf { abs(lateral) < SIDE_SWITCH_KM } ?: userSide
        }
        val flank = motion.bearingDeg + 90 * chosen
        val stand = Stand(cell, at, flank, offsetKm(cell, flank))
        return Intercept(stand.spot(0.0, 0.0), true, chosen, stand) { km ->
            val tag = when {
                inflow == null -> ""
                chosen == inflow -> " (lato afflusso)"
                else -> " (lato precipitazioni; afflusso a ${Geo.compass(motion.bearingDeg + 90 * inflow)})"
            }
            "Fianco ${Geo.compass(flank)}$tag, a ${km.roundToInt()} km dal nucleo, dove sarà alle ${Format.clock(at)}."
        }
    }

    fun offsetKm(cell: Cell, bearing: Double): Double {
        val motion = cell.motion?.takeIf { cell.moving }
        val speedExtra = if (motion != null) motion.speedKmh * 0.5 * Config.INTERCEPT_DRIFT_FACTOR else 0.0
        val severeExtra = if (motion != null && (cell.supercell || (cell.poh ?: 0.0) >= Config.HAIL_POH_MIN || cell.maxDbz >= Config.HAIL_DBZ_P2)) {
            Config.INTERCEPT_SEVERE_EXTRA_KM
        } else {
            0.0
        }
        val extra = (speedExtra + severeExtra).coerceAtMost(Config.INTERCEPT_EXTRA_MAX_KM)
        return max(Config.INTERCEPT_OFFSET_KM + extra, cell.reachKm(bearing) + Config.INTERCEPT_EDGE_KM + extra)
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

class Scout(private val router: Router, private val ground: Ground = Ground { null }) {
    private class Leg(val track: Track, val danger: Danger, val vista: Vista? = null)
    private class FlankPick(val spot: Intercept, val leg: Leg? = null, val choice: Choice? = null)

    suspend fun plan(goal: Goal, world: World, now: Long, travelMin: Double? = null): Route = coroutineScope {
        val start = checkNotNull(world.user) { "posizione assente" }.point
        val cell = world.cell(goal.cellId)
        val avoid = avoided(goal, world)
        var initialLeg: Leg? = null
        var initialChoice: Choice? = null
        val spot = when {
            cell == null -> null
            goal.intercept -> {
                val meetAt = Planner.meeting(now, goal.meetAt, travelMin ?: (Geo.distanceKm(start, cell.center) * Config.ROAD_MIN_PER_KM))
                goal.meetAt = meetAt
                val picked = chooseFlank(goal, cell, start, meetAt, avoid, now)
                initialLeg = picked.leg
                initialChoice = picked.choice
                picked.spot.also { goal.side = it.side ?: goal.side }
            }
            else -> null
        }
        val aim = spot?.point ?: goal.point ?: checkNotNull(cell) { "cella assente" }.center
        val leg = spot?.stand?.let { stand ->
            val lookout = async { withTimeoutOrNull(Config.VANTAGE_BUDGET_MS) { attempt { ground.around(stand.frame())?.let { Lookout(it, stand) } } } }
            keep(goal, stand, start, avoid, now, lookout) ?: search(goal, spot, stand, start, avoid, now, lookout, initialLeg)
        } ?: initialLeg ?: leg(start, aim, avoid, now)
        goal.perch = leg.vista?.takeIf { it.chosen }?.let { Perch(leg.track.end, it) }
        val choice = if (initialChoice != null && initialLeg != null && leg.track === initialLeg.track) initialChoice
        else around(start, leg.track, leg.danger, avoid, now)
        choice.route(goal, world, now, spot, leg.vista)
    }

    private suspend fun chooseFlank(
        goal: Goal,
        cell: Cell,
        start: LonLat,
        meetAt: Long,
        avoid: List<Cell>,
        now: Long,
    ): FlankPick {
        val preferred = Planner.intercept(cell, start, meetAt, goal.side, preferInflow = true)
        val userSide = if (cell.lateralKm(start) > 0) -1 else 1
        if (cell.preferredFlank == null || preferred.side == null || preferred.side == userSide) return FlankPick(preferred)

        val fallback = Planner.intercept(cell, start, meetAt, side = null, preferInflow = false)
        val inflowLeg = leg(start, preferred.point, avoid, now)
        val inflowChoice = around(start, inflowLeg.track, inflowLeg.danger, avoid, now)
        val userLeg = leg(start, fallback.point, avoid, now)
        val userChoice = around(start, userLeg.track, userLeg.danger, avoid, now)

        val inflowLate = preferred.projected && isLate(now, meetAt, inflowChoice.track.durationMin)
        val userLate = fallback.projected && isLate(now, meetAt, userChoice.track.durationMin)
        val extraLimit = when (goal.side) {
            preferred.side -> Config.INFLOW_EXTRA_MIN + INFLOW_HYSTERESIS_MIN
            fallback.side -> Config.INFLOW_EXTRA_MIN - INFLOW_HYSTERESIS_MIN
            else -> Config.INFLOW_EXTRA_MIN
        }
        val keepInflow = when {
            inflowChoice.danger.clear && !userChoice.danger.clear -> true
            !inflowChoice.danger.clear && userChoice.danger.clear -> false
            !inflowChoice.danger.clear -> inflowChoice.danger.total < userChoice.danger.total
            inflowLate && !userLate -> false
            else -> inflowChoice.track.durationMin - userChoice.track.durationMin <= extraLimit
        }
        return if (keepInflow) FlankPick(preferred, inflowLeg, inflowChoice) else FlankPick(fallback, userLeg, userChoice)
    }

    private fun isLate(now: Long, meetAt: Long, durationMin: Double) =
        now + (durationMin * 60_000).toLong() - meetAt > Config.INTERCEPT_LATE_MIN * 60_000

    private suspend fun leg(start: LonLat, end: LonLat, avoid: List<Cell>, now: Long): Leg {
        val track = router.route(start, end)
        return Leg(track, Hazard.along(track.path, track.durationMin, avoid, now))
    }

    private suspend fun keep(goal: Goal, stand: Stand, start: LonLat, avoid: List<Cell>, now: Long, lookout: Deferred<Lookout?>): Leg? {
        val perch = goal.perch?.takeIf { stand.holds(it.point) } ?: return null
        val vista = lookout.await()?.from(perch.point)?.copy(chosen = true) ?: perch.vista
        if (vista.open < Config.VANTAGE_KEEP) return null
        val leg = leg(start, perch.point, avoid, now)
        return if (leg.danger.atEnd) null else Leg(leg.track, leg.danger, vista)
    }

    private suspend fun search(
        goal: Goal,
        spot: Intercept,
        stand: Stand,
        start: LonLat,
        avoid: List<Cell>,
        now: Long,
        lookout: Deferred<Lookout?>,
        initial: Leg? = null,
    ): Leg {
        var base = initial ?: leg(start, spot.point, avoid, now)
        for (push in PUSH_KM) {
            if (!base.track.motorway && !base.danger.atEnd) break
            base = attempt { leg(start, stand.spot(push, 0.0), avoid, now) } ?: break
        }
        val view = lookout.await() ?: return base
        val vista = view.from(base.track.end)
        val left = goal.meetAt?.takeIf { spot.projected }?.let { (it - now) / 60_000.0 + Config.INTERCEPT_LATE_MIN - base.track.durationMin } ?: Config.VANTAGE_EXTRA_MIN
        val better = withTimeoutOrNull(Config.VANTAGE_BUDGET_MS) {
            attempt { climb(base, vista, view, stand, start, avoid, now, left.coerceIn(0.0, Config.VANTAGE_EXTRA_MIN)) }
        }
        return better ?: Leg(base.track, base.danger, vista)
    }

    private suspend fun climb(base: Leg, vista: Vista, view: Lookout, stand: Stand, start: LonLat, avoid: List<Cell>, now: Long, extraMin: Double): Leg? {
        if (vista.open >= Config.VANTAGE_OPEN) return null
        val needed = vista.open + Config.VANTAGE_GAIN
        val spots = stand.blocks().map { block -> block.map { it to view.from(it).open }.maxBy { it.second } }.filter { it.second >= needed }.map { it.first }
        if (spots.isEmpty()) return null
        val stops = router.reach(start, spots)
            .filter { stand.holds(it.point) && it.durationMin - base.track.durationMin <= extraMin && !RoadRouter.motorway(it.road) }
            .filter { view.from(it.point).open >= needed && Hazard.along(listOf(it.point), it.durationMin, avoid, now).clear }
            .sortedByDescending { stop ->
                view.from(stop.point).open - stop.durationMin * Config.VANTAGE_COST_PER_MIN - Geo.distanceKm(stand.center, stop.point) * Config.VANTAGE_COST_PER_KM
            }
            .toMutableList()
        repeat(Config.VANTAGE_TRIES) {
            val stop = stops.firstOrNull() ?: return null
            val leg = attempt { leg(start, stop.point, avoid, now) } ?: return null
            val risky = leg.danger.atEnd || !leg.danger.clear && leg.danger.total > base.danger.total
            if (!risky && !leg.track.motorway && !view.tunnel(leg.track.path)) return Leg(leg.track, leg.danger, view.from(leg.track.end).copy(chosen = true))
            stops.removeAll { Geo.distanceKm(it.point, stop.point) < Config.VANTAGE_BLOCK_KM }
        }
        return null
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

    private fun Choice.route(goal: Goal, world: World, now: Long, spot: Intercept?, vista: Vista?) = Route(
        provider = track.provider, distanceKm = track.distanceKm, durationMin = track.durationMin, path = track.path, destination = track.end,
        cellId = goal.cellId, intercept = spot != null, note = spot?.let { it.note(it.stand?.run { if (vista?.chosen == true) Geo.distanceKm(center, track.end) else offsetKm } ?: 0.0) },
        crossedCells = crossed(track, world, goal, now, horizonMin), exposureMin = danger.total, exposureAt = danger.soonest, via = track.via,
        meetAt = goal.meetAt.takeIf { spot?.projected == true }, vista = vista,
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
        const val INFLOW_HYSTERESIS_MIN = 3.0
    }
}
