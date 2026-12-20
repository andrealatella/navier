package com.navier.app.route

import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Vista
import com.navier.app.geo.Geo
import com.navier.app.geo.Relief
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class Perch(val point: LonLat, val vista: Vista)

class Stand(private val cell: Cell, private val at: Long, val away: Double, val offsetKm: Double) {
    val center = cell.centerAt(at)

    val targets: List<LonLat> = run {
        val width = min(Config.VANTAGE_WIDTH_KM, cell.reachKm(away + 90))
        listOf(-Config.VANTAGE_BEFORE_MIN, 0.0, Config.VANTAGE_AFTER_MIN).map { cell.centerAt(at + (it * 60_000).toLong()) }.distinct()
            .flatMap { middle -> listOf(-width, 0.0, width).map { Geo.destination(middle, away + 90, it) } }
    }

    fun spot(depthKm: Double, sideKm: Double) = Geo.destination(Geo.destination(center, away, offsetKm + depthKm), away + 90, sideKm)

    fun holds(point: LonLat): Boolean {
        val far = Geo.distanceKm(center, point)
        val angle = Geo.rad(Geo.bearing(center, point) - away)
        return far * cos(angle) in offsetKm - SLACK_KM..offsetKm + Config.VANTAGE_DEPTH_KM + SLACK_KM && abs(far * sin(angle)) <= Config.VANTAGE_SIDE_KM + SLACK_KM
    }

    fun blocks(): List<List<LonLat>> = steps(0.0, Config.VANTAGE_DEPTH_KM)
        .flatMap { depth -> steps(-Config.VANTAGE_SIDE_KM, Config.VANTAGE_SIDE_KM).map { side -> depth to side } }
        .groupBy({ (depth, side) -> (depth / Config.VANTAGE_BLOCK_KM).toInt() to ((side + Config.VANTAGE_SIDE_KM) / Config.VANTAGE_BLOCK_KM).toInt() }, { (depth, side) -> spot(depth, side) })
        .values.toList()

    fun frame(): List<LonLat> {
        val edge = Config.VANTAGE_SIDE_KM + SLACK_KM
        val corners = listOf(-SLACK_KM, Config.VANTAGE_DEPTH_KM + SLACK_KM).flatMap { depth -> listOf(spot(depth, -edge), spot(depth, edge)) }
        return corners + targets.flatMap { target -> listOf(0.0, 90.0, 180.0, 270.0).map { Geo.destination(target, it, GROUND_KM) } }
    }

    private fun steps(from: Double, to: Double) = generateSequence(from) { it + STEP_KM }.takeWhile { it <= to }

    companion object {
        const val GROUND_KM = 4.0
        private const val STEP_KM = 0.5
        private const val SLACK_KM = 1.0
    }
}

class Lookout(private val relief: Relief, stand: Stand) {
    private val targets = stand.targets.map { it to relief.meanM(it, Stand.GROUND_KM) }

    fun from(point: LonLat): Vista {
        val hidden = targets.map { (target, ground) -> relief.hiddenM(point, target, ground) }
        val open = hidden.map { 1 - ((it - Config.VANTAGE_CLEAR_M) / (Config.VANTAGE_BLIND_M - Config.VANTAGE_CLEAR_M)).coerceIn(0.0, 1.0) }
        return Vista(relief.elevationM(point), hidden.average(), open.average())
    }

    fun tunnel(path: List<LonLat>) = relief.steepest(path, Config.TUNNEL_CHECK_KM) > Config.TUNNEL_GRADE
}
