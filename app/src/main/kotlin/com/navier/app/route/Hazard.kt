package com.navier.app.route

import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.geo.Geo
import kotlin.math.ceil

data class Danger(val minutes: Map<Int, Double> = emptyMap(), val firstCell: Int? = null, val firstAt: Long = 0, val atEnd: Boolean = false, val soonest: Long? = null) {
    val total get() = minutes.values.sum()
    val clear get() = total < Config.HAZARD_MIN_MINUTES
    val cells get() = minutes.filterValues { it >= Config.HAZARD_MIN_MINUTES }.keys.sorted()
}

object Hazard {
    private const val STEP_KM = 0.6
    private const val DWELL_STEP_MIN = 3.0
    private val DETOUR_GAPS_KM = listOf(5.0, 12.0)
    private val PACES = listOf(1.0, 0.65, 0.8, 1.15)

    private class Sample(val point: LonLat, val minute: Double, val weight: Double, val parked: Boolean)

    fun threats(cells: List<Cell>, targetId: Int?) = cells.filter { it.id == targetId || it.severity >= Config.HAZARD_SEV || it.maxDbz >= Config.HAZARD_DBZ }

    fun along(path: List<LonLat>, durationMin: Double, threats: List<Cell>, now: Long, horizonMin: Double = Config.HAZARD_HORIZON_MIN, marginKm: Double = Config.HAZARD_MARGIN_KM): Danger {
        if (path.isEmpty() || threats.isEmpty()) return Danger()
        val drives = PACES.map { cross(samples(path, durationMin * it, horizonMin), threats, now, marginKm) }
        return drives.maxBy { it.total }.copy(soonest = drives.filterNot { it.clear }.minOfOrNull { it.firstAt })
    }

    private fun cross(samples: List<Sample>, threats: List<Cell>, now: Long, marginKm: Double): Danger {
        val minutes = HashMap<Int, Double>()
        var firstCell: Int? = null
        var firstAt = Long.MAX_VALUE
        var atEnd = false
        for (cell in threats) {
            var leaving = true
            var last = 0.0
            val reach = farthestKm(cell) + marginKm
            for (sample in samples) {
                val at = now + (sample.minute * 60_000).toLong()
                val seen = cell.motion?.let { Geo.destination(sample.point, it.bearingDeg + 180, cell.driftKm(at)) } ?: sample.point
                val distance = Geo.distanceKm(cell.center, seen)
                val near = distance <= reach && cell.gapKm(seen) <= marginKm
                if (!near || distance < last - 0.05 || sample.parked) leaving = false
                last = distance
                if (!near || leaving) continue
                minutes[cell.id] = (minutes[cell.id] ?: 0.0) + sample.weight
                if (sample.parked) atEnd = true
                if (at < firstAt) {
                    firstAt = at
                    firstCell = cell.id
                }
            }
        }
        return Danger(minutes, firstCell, firstAt, atEnd)
    }

    private fun farthestKm(cell: Cell) = if (cell.outline.size < 3) cell.reachKm(0.0) else cell.outline.maxOf { Geo.distanceKm(cell.center, it) }

    private fun samples(path: List<LonLat>, durationMin: Double, horizonMin: Double): List<Sample> {
        val lengths = path.zipWithNext { a, b -> Geo.distanceKm(a, b) }
        val total = lengths.sum()
        val pace = if (total > 0) durationMin / total else 0.0
        val out = ArrayList<Sample>()
        var done = 0.0
        var next = 0.0
        lengths.forEachIndexed { i, length ->
            while (next <= done + length && length > 0) {
                val f = (next - done) / length
                val a = path[i]
                val b = path[i + 1]
                out += Sample(LonLat(a.lon + (b.lon - a.lon) * f, a.lat + (b.lat - a.lat) * f), next * pace, STEP_KM * pace, false)
                next += STEP_KM
            }
            done += length
        }
        for (k in 1..ceil(Config.HAZARD_DWELL_MIN / DWELL_STEP_MIN).toInt()) {
            out += Sample(path.last(), durationMin + k * DWELL_STEP_MIN, DWELL_STEP_MIN, true)
        }
        return out.filter { it.minute <= horizonMin }
    }

    fun detours(start: LonLat, end: LonLat, durationMin: Double, cell: Cell, at: Long, threats: List<Cell>, now: Long): List<LonLat> {
        val center = cell.centerAt(at)
        val pace = durationMin / Geo.distanceKm(start, end).coerceAtLeast(1.0)
        return DETOUR_GAPS_KM.flatMap { gap -> (0 until 360 step 30).map { side -> Geo.destination(center, side.toDouble(), cell.reachKm(side.toDouble()) + gap) } }
            .filter { Geo.distanceKm(start, it) > 2 * Config.STEER_HANDOFF_KM && Geo.distanceKm(end, it) > Config.STEER_HANDOFF_KM }
            .map { via ->
                val length = Geo.distanceKm(start, via) + Geo.distanceKm(via, end)
                Triple(via, along(listOf(start, via, end), length * pace, threats, now, Double.MAX_VALUE, Config.HAZARD_DETOUR_MARGIN_KM).total, length)
            }
            .sortedWith(compareBy({ it.second }, { it.third }))
            .map { it.first }
    }
}
