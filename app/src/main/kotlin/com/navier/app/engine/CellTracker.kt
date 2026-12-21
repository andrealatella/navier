package com.navier.app.engine

import com.navier.app.core.Cell
import com.navier.app.core.Cluster
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Motion
import com.navier.app.core.Trend
import com.navier.app.geo.Geo
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class Flow(val speedMs: Double, val bearingDeg: Double)

class CellTracker {
    private class Blob(val center: LonLat, val areaKm2: Double, val maxDbz: Double, val outline: List<LonLat>)

    private class Track(
        val id: Int,
        val born: Long,
        var last: Long,
        var center: LonLat,
        var area: Double,
        var outline: List<LonLat>,
    ) {
        var misses = 0
        var east: Double? = null
        var north = 0.0
        val dbz = ArrayDeque<Pair<Long, Double>>()
        val severity = ArrayDeque<Pair<Long, Int>>()
    }

    private val tracks = LinkedHashMap<Int, Track>()
    private var nextId = 1

    fun reset() = tracks.clear()

    fun update(
        t: Long,
        grid: EchoGrid,
        clusters: List<Cluster> = emptyList(),
        capeAt: (LonLat) -> Double? = { null },
        flowAt: (LonLat) -> Flow? = { null },
        windAt: (LonLat) -> Flow? = { null },
        shearAt: (LonLat) -> Double? = { null },
        user: LonLat? = null,
        now: Long = t,
    ): List<Cell> {
        val matched = match(t, segment(grid))
        val alive = HashSet<Int>()
        val cells = matched.map { (track, blob) ->
            advance(track, t, blob)
            track.dbz.push(t to blob.maxDbz, 6)
            alive += track.id
            snapshot(track, t, blob, clusters, capeAt, flowAt, windAt, shearAt, user, now)
        }
        tracks.values.removeAll { track ->
            if (track.id in alive) {
                track.misses = 0
                false
            } else {
                ++track.misses > Config.TRACK_MAX_MISSES
            }
        }
        return cells.sortedByDescending { it.severity }
    }

    fun severityDrop(id: Int?, windowS: Double): Double? {
        val history = tracks[id ?: return null]?.severity ?: return null
        if (history.size < 2) return null
        val (now, current) = history.last()
        val peak = history.filter { (now - it.first) / 1000.0 <= windowS }.maxOf { it.second }
        return if (peak <= 0) null else (peak - current) / peak.toDouble()
    }

    private fun <T> ArrayDeque<T>.push(value: T, limit: Int) {
        addLast(value)
        while (size > limit) removeFirst()
    }

    private fun segment(grid: EchoGrid): List<Blob> {
        val w = grid.frame.width
        val h = grid.frame.height
        val values = grid.halfDbz
        val threshold = (Config.DBZ_ENVELOPE * 2).toInt()
        val labels = IntArray(w * h)
        var queue = IntArray(4096)
        var label = 0
        val blobs = ArrayList<Blob>()
        for (start in values.indices) {
            if (labels[start] != 0 || (values[start].toInt() and 0xFF) < threshold) continue
            label++
            labels[start] = label
            queue[0] = start
            var head = 0
            var tail = 1
            var peak = 0
            var mass = 0.0
            var massX = 0.0
            var massY = 0.0
            var coreCount = 0
            var coreMass = 0.0
            var coreX = 0.0
            var coreY = 0.0
            val coreThreshold = (Config.DBZ_CORE * 2).toInt()
            while (head < tail) {
                val at = queue[head++]
                val x = at % w
                val y = at / w
                val v = values[at].toInt() and 0xFF
                if (v > peak) peak = v
                mass += v
                massX += v * x.toDouble()
                massY += v * y.toDouble()
                if (v >= coreThreshold) {
                    coreCount++
                    val wgt = (v - threshold).toDouble().let { it * it }
                    coreMass += wgt
                    coreX += wgt * x.toDouble()
                    coreY += wgt * y.toDouble()
                }
                if (tail + 4 > queue.size) queue = queue.copyOf(queue.size * 2)
                for (side in 0..3) {
                    val next = when (side) {
                        0 -> if (x > 0) at - 1 else continue
                        1 -> if (x < w - 1) at + 1 else continue
                        2 -> if (y > 0) at - w else continue
                        else -> if (y < h - 1) at + w else continue
                    }
                    if (labels[next] == 0 && (values[next].toInt() and 0xFF) >= threshold) {
                        labels[next] = label
                        queue[tail++] = next
                    }
                }
            }
            if (peak < coreThreshold || coreMass <= 0.0) continue
            val useCore = coreCount >= CORE_MIN_PIXELS
            val cx = if (useCore) coreX / coreMass else massX / mass
            val cy = if (useCore) coreY / coreMass else massY / mass
            val center = LonLat(
                Geo.lonOf(grid.frame.left + (cx + 0.5) * grid.frame.pixel),
                Geo.latOf(grid.frame.top - (cy + 0.5) * grid.frame.pixel),
            )
            val shrink = cos(Geo.rad(center.lat))
            val area = tail * grid.frame.pixel * grid.frame.pixel * shrink * shrink / 1e6
            if (area < Config.MIN_AREA_KM2) continue
            blobs += Blob(center, area, peak / 2.0, outline(labels, label, start, grid.frame))
        }
        return blobs
    }

    private fun outline(labels: IntArray, label: Int, start: Int, frame: GridFrame): List<LonLat> {
        val w = frame.width
        val h = frame.height
        fun inside(x: Int, y: Int) = x in 0 until w && y in 0 until h && labels[y * w + x] == label
        val originX = start % w
        val originY = start / w
        var x = originX
        var y = originY
        var dx = 1
        var dy = 0
        val ring = ArrayList<DoubleArray>()
        do {
            ring += doubleArrayOf(frame.left + x * frame.pixel, frame.top - y * frame.pixel)
            x += dx
            y += dy
            val onLeft = when {
                dx == 1 -> inside(x, y - 1)
                dx == -1 -> inside(x - 1, y)
                dy == 1 -> inside(x, y)
                else -> inside(x - 1, y - 1)
            }
            val onRight = when {
                dx == 1 -> inside(x, y)
                dx == -1 -> inside(x - 1, y - 1)
                dy == 1 -> inside(x - 1, y)
                else -> inside(x, y - 1)
            }
            val turn = dx
            if (!onRight) {
                dx = -dy
                dy = turn
            } else if (onLeft) {
                dx = dy
                dy = -turn
            }
        } while (x != originX || y != originY)
        ring += ring.first()
        return Geo.round(Geo.simplify(ring, Config.SIMPLIFY_M), 2).map { LonLat(Geo.lonOf(it[0]), Geo.latOf(it[1])) }
    }

    private fun match(t: Long, blobs: List<Blob>): List<Pair<Track, Blob>> {
        if (blobs.isEmpty()) return emptyList()
        val known = tracks.values.toList()
        val taken = HashSet<Int>()
        val pairs = ArrayList<Pair<Track, Blob>>()
        if (known.isNotEmpty()) {
            val cost = Array(known.size) { i ->
                val track = known[i]
                val hours = max((t - track.last) / 3_600_000.0, 1e-6)
                val gate = Config.TRACK_GATE_KMH * hours
                val predicted = predict(track, hours, gate)
                val trackRadius = sqrt(track.area / Math.PI)
                DoubleArray(blobs.size) { j ->
                    val blob = blobs[j]
                    val rawDist = Geo.distanceKm(track.center, blob.center)
                    val predDist = Geo.distanceKm(predicted, blob.center)
                    val bestDist = min(rawDist, predDist)
                    val blobRadius = sqrt(blob.areaKm2 / Math.PI)
                    val maxSpan = gate + max(trackRadius, blobRadius)
                    val matched = bestDist <= gate ||
                        (rawDist <= maxSpan && overlaps(track.outline, blob.outline, track.center, blob.center))
                    if (matched) predDist else FORBIDDEN
                }
            }
            Assignment.solve(cost).forEachIndexed { i, j ->
                if (j >= 0 && cost[i][j] < FORBIDDEN) {
                    pairs += known[i] to blobs[j]
                    taken += j
                }
            }
        }
        blobs.forEachIndexed { j, blob ->
            if (j !in taken) {
                val track = Track(nextId++, t, t, blob.center, blob.areaKm2, blob.outline)
                tracks[track.id] = track
                pairs += track to blob
            }
        }
        return pairs
    }

    private fun predict(track: Track, hours: Double, gate: Double): LonLat {
        val motion = motionOf(track) ?: return track.center
        val step = (motion.speedKmh * hours).coerceAtMost(gate)
        return if (step < 0.1) track.center else Geo.destination(track.center, motion.bearingDeg, step)
    }

    private fun overlaps(a: List<LonLat>, b: List<LonLat>, centerA: LonLat, centerB: LonLat): Boolean {
        if (a.size < 3 || b.size < 3) return false
        return Geo.inRing(centerA, b) || Geo.inRing(centerB, a) ||
            a.any { Geo.inRing(it, b) } || b.any { Geo.inRing(it, a) }
    }

    private fun advance(track: Track, t: Long, blob: Blob) {
        val dtMs = t - track.last
        val hours = dtMs / 3_600_000.0
        if (hours > 0) {
            val rawRatio = max(track.area, blob.areaKm2) / min(track.area, blob.areaKm2).coerceAtLeast(1e-6)
            val ratio = rawRatio.pow(min(1.0, Config.RADAR_SLOT_MS.toDouble() / dtMs))
            val alpha = when {
                ratio <= Config.TRACK_AREA_STABLE -> 0.5
                ratio >= Config.TRACK_AREA_JUMP -> 0.0
                else -> 0.5 * (Config.TRACK_AREA_JUMP - ratio) / (Config.TRACK_AREA_JUMP - Config.TRACK_AREA_STABLE)
            }
            if (alpha > 0.0) {
                val lat = Geo.rad((blob.center.lat + track.center.lat) / 2)
                var east = (blob.center.lon - track.center.lon) * Geo.KM_PER_DEG * cos(lat) / hours
                var north = (blob.center.lat - track.center.lat) * Geo.KM_PER_DEG / hours
                val stepSpeed = hypot(east, north)
                if (stepSpeed > Config.TRACK_MAX_SPEED_KMH) {
                    val scale = Config.TRACK_MAX_SPEED_KMH / stepSpeed
                    east *= scale
                    north *= scale
                }
                val previous = track.east
                if (previous == null) {
                    track.east = east
                    track.north = north
                } else {
                    val impulse = hypot(east - previous, north - track.north)
                    val damped = if (impulse > Config.TRACK_IMPULSE_KMH) {
                        alpha * (Config.TRACK_IMPULSE_KMH / impulse).coerceAtLeast(0.2)
                    } else {
                        alpha
                    }
                    track.east = damped * east + (1.0 - damped) * previous
                    track.north = damped * north + (1.0 - damped) * track.north
                }
            }
        }
        track.last = t
        track.center = blob.center
        track.area = blob.areaKm2
        track.outline = blob.outline
    }

    private fun motionOf(track: Track): Motion? {
        val east = track.east ?: return null
        val speed = hypot(east, track.north)
        if (speed < 1.0) return Motion(speed, 0.0)
        return Motion(speed, (Geo.deg(atan2(east, track.north)) + 360.0) % 360.0)
    }

    private fun trendOf(track: Track, current: Double): Trend {
        if (track.dbz.size < 3) return Trend.STEADY
        val past = track.dbz.first().second
        return when {
            current - past >= 2.0 -> Trend.UP
            past - current >= 2.0 -> Trend.DOWN
            else -> Trend.STEADY
        }
    }

    private fun supercell(track: Track, t: Long, motion: Motion?, rate: Double, flow: Flow?, shearMs: Double?): Double? {
        if ((t - track.born) / 1000.0 < Config.SUPERCELL_MIN_LIFE_S) return null
        if (motion == null || motion.speedKmh < Config.SUPERCELL_MIN_SPEED_KMH) return null
        if (rate < Config.SUPERCELL_LIGHTNING_MIN) return null
        if (shearMs != null && shearMs < Config.SUPERCELL_MIN_SHEAR_MS) return null
        val recent = track.dbz
            .filter { (t - it.first) / 1000.0 <= Config.SUPERCELL_DBZ_WINDOW_S }
            .map { it.second }
            .sorted()
        if (recent.size < 3) return null
        val middle = recent.size / 2
        val median = if (recent.size % 2 == 1) recent[middle] else (recent[middle - 1] + recent[middle]) / 2
        if (median < Config.SUPERCELL_DBZ_MIN) return null
        if (flow == null || flow.speedMs < Config.SUPERCELL_MIN_FLOW_MS) return null
        return Geo.signedDeviation(motion.bearingDeg, flow.bearingDeg)
            .takeIf { abs(it) in Config.SUPERCELL_DEVIATION_DEG..Config.SUPERCELL_MAX_DEVIATION_DEG }
    }

    private fun inflowSide(motion: Motion?, deviation: Double?, wind: Flow?): Int? {
        if (motion == null || motion.speedKmh < Config.CELL_STEADY_KMH) return null
        if (deviation != null && deviation != 0.0) return if (deviation > 0) 1 else -1
        if (wind == null) return null
        val cross = -wind.speedMs * sin(Geo.rad(wind.bearingDeg - motion.bearingDeg))
        return when {
            cross >= Config.INFLOW_MIN_MS -> 1
            cross <= -Config.INFLOW_MIN_MS -> -1
            else -> null
        }
    }

    private fun snapshot(
        track: Track,
        t: Long,
        blob: Blob,
        clusters: List<Cluster>,
        capeAt: (LonLat) -> Double?,
        flowAt: (LonLat) -> Flow?,
        windAt: (LonLat) -> Flow?,
        shearAt: (LonLat) -> Double?,
        user: LonLat?,
        now: Long,
    ): Cell {
        val motion = motionOf(track)
        val trend = trendOf(track, blob.maxDbz)
        val cape = capeAt(blob.center)
        val (rate, jump) = lightningFor(blob.center, blob.outline, blob.areaKm2, clusters)
        val severity = Severity.score(blob.maxDbz, rate, blob.areaKm2, trend, cape)
        track.severity.push(t to severity, 32)
        val deviation = supercell(track, t, motion, rate, flowAt(blob.center), shearAt(blob.center))
        val inflow = inflowSide(motion, deviation, windAt(blob.center))
        val cell = Cell(
            id = track.id,
            t = t,
            outline = blob.outline,
            center = blob.center,
            areaKm2 = blob.areaKm2,
            maxDbz = blob.maxDbz,
            motion = motion,
            severity = severity,
            strikesPerMin = rate,
            cape = cape,
            deviationDeg = deviation,
            inflowSide = inflow,
            trend = trend,
            jump = jump,
            supercell = deviation != null,
            history = track.severity.takeLast(16).map { it.second },
        )
        return cell.copy(etaMin = etaMinutes(cell, user, now))
    }

    companion object {
        private const val FORBIDDEN = 1e6
        private const val CORE_MIN_PIXELS = 10
        private const val CLUSTER_REACH_KM = 15.0
        private const val CLUSTER_EDGE_KM = 10.0

        private fun gapKm(p: LonLat, center: LonLat, outline: List<LonLat>, areaKm2: Double): Double =
            if (outline.size > 2) Geo.distanceToRingKm(p, outline)
            else (Geo.distanceKm(center, p) - sqrt(areaKm2 / Math.PI)).coerceAtLeast(0.0)

        fun lightningFor(center: LonLat, outline: List<LonLat>, areaKm2: Double, clusters: List<Cluster>): Pair<Double, Boolean> {
            if (clusters.isEmpty()) return 0.0 to false
            val inside = clusters.filter { gapKm(it.center, center, outline, areaKm2) == 0.0 }
            if (inside.isNotEmpty()) return inside.sumOf { it.rate } to inside.any { it.jump }
            val nearest = clusters.map { Triple(it, gapKm(it.center, center, outline, areaKm2), Geo.distanceKm(center, it.center)) }
                .filter { (_, gap, dist) -> gap <= CLUSTER_EDGE_KM || dist < CLUSTER_REACH_KM }
                .minWithOrNull(compareBy({ it.second }, { it.third }))
                ?.first ?: return 0.0 to false
            return nearest.rate to nearest.jump
        }

        fun etaMinutes(cell: Cell, user: LonLat?, now: Long): Double? {
            val motion = cell.motion ?: return null
            if (user == null || !cell.reaches(user)) return null
            val elapsed = (now - cell.t).coerceAtLeast(0) / 60_000.0
            return (cell.gapKm(user) / motion.speedKmh * 60.0 - elapsed).coerceAtLeast(0.0)
        }

        fun refresh(cells: List<Cell>, clusters: List<Cluster>, user: LonLat?, now: Long): List<Cell> =
            cells.map { cell ->
                val (rate, jump) = lightningFor(cell.center, cell.outline, cell.areaKm2, clusters)
                val severity = if (clusters.isEmpty() && cell.strikesPerMin == 0.0) cell.severity
                else Severity.score(cell.maxDbz, rate, cell.areaKm2, cell.trend, cell.cape)
                cell.copy(
                    strikesPerMin = rate,
                    jump = jump,
                    severity = severity,
                    etaMin = etaMinutes(cell, user, now),
                )
            }
    }
}

object Severity {
    private fun norm(x: Double, lo: Double, hi: Double) = ((x - lo) / (hi - lo)).coerceIn(0.0, 1.0)

    fun score(maxDbz: Double, rate: Double, areaKm2: Double, trend: Trend, cape: Double?): Int {
        val bonus = when (trend) {
            Trend.UP -> 1.0
            Trend.STEADY -> 0.5
            Trend.DOWN -> 0.0
        }
        val total = Config.SEV_W_DBZ * norm(maxDbz, Config.SEV_DBZ_LO, Config.SEV_DBZ_HI) +
            Config.SEV_W_LIGHTNING * norm(rate, 0.0, Config.SEV_LIGHTNING_HI) +
            Config.SEV_W_AREA * norm(areaKm2, Config.SEV_AREA_LO, Config.SEV_AREA_HI) +
            Config.SEV_W_TREND * bonus +
            Config.SEV_W_CAPE * norm(cape ?: 0.0, Config.SEV_CAPE_LO, Config.SEV_CAPE_HI)
        return total.coerceIn(0.0, 100.0).roundToInt()
    }
}

object Assignment {
    fun solve(cost: Array<DoubleArray>): IntArray {
        val rows = cost.size
        val cols = cost[0].size
        if (rows > cols) {
            val flipped = solve(Array(cols) { j -> DoubleArray(rows) { i -> cost[i][j] } })
            val result = IntArray(rows) { -1 }
            flipped.forEachIndexed { j, i -> if (i >= 0) result[i] = j }
            return result
        }
        val u = DoubleArray(rows + 1)
        val v = DoubleArray(cols + 1)
        val owner = IntArray(cols + 1)
        val way = IntArray(cols + 1)
        for (i in 1..rows) {
            owner[0] = i
            var j0 = 0
            val low = DoubleArray(cols + 1) { Double.MAX_VALUE }
            val used = BooleanArray(cols + 1)
            do {
                used[j0] = true
                val i0 = owner[j0]
                var delta = Double.MAX_VALUE
                var j1 = 0
                for (j in 1..cols) {
                    if (used[j]) continue
                    val c = cost[i0 - 1][j - 1] - u[i0] - v[j]
                    if (c < low[j]) {
                        low[j] = c
                        way[j] = j0
                    }
                    if (low[j] < delta) {
                        delta = low[j]
                        j1 = j
                    }
                }
                for (j in 0..cols) {
                    if (used[j]) {
                        u[owner[j]] += delta
                        v[j] -= delta
                    } else {
                        low[j] -= delta
                    }
                }
                j0 = j1
            } while (owner[j0] != 0)
            do {
                val j1 = way[j0]
                owner[j0] = owner[j1]
                j0 = j1
            } while (j0 != 0)
        }
        val result = IntArray(rows) { -1 }
        for (j in 1..cols) if (owner[j] > 0) result[owner[j] - 1] = j - 1
        return result
    }
}
