package com.navier.app.engine

import com.navier.app.core.Cluster
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Strike
import com.navier.app.geo.Geo
import kotlin.math.cos
import kotlin.math.floor

class LightningAnalyzer {
    private class State(val id: Int, var center: LonLat, var slot: Long, var currentRate: Double) {
        val history = ArrayDeque<Pair<Long, Double>>()

        fun record(now: Long, rate: Double): Boolean {
            val bucket = Math.floorDiv(now, Config.JUMP_SLOT_MS)
            if (bucket > slot) {
                history.addLast(slot to currentRate)
                while (history.isNotEmpty() && bucket - history.first().first > Config.JUMP_HISTORY_SLOTS) {
                    history.removeFirst()
                }
                slot = bucket
            }
            currentRate = rate
            if (rate < Config.JUMP_MIN_RATE || history.size < Config.JUMP_MIN_SLOTS) return false
            val mean = history.map { it.second }.average()
            return mean > 0 && rate >= Config.JUMP_FACTOR * mean
        }
    }

    private var states = emptyList<State>()
    private var nextId = 1

    fun reset() {
        states = emptyList()
    }

    fun analyze(strikes: List<Strike>, now: Long): List<Cluster> {
        val recent = strikes.filter { now - it.t <= Config.CLUSTER_WINDOW_MS }
        if (recent.size < Config.CLUSTER_MIN_SAMPLES) {
            states = emptyList()
            return emptyList()
        }
        val labels = DensityScan.run(recent, Config.CLUSTER_EPS_KM, Config.CLUSTER_MIN_SAMPLES)
        val groups = recent.indices.filter { labels[it] >= 0 }.groupBy { labels[it] }.toSortedMap()
        val candidates = groups.values.map { members ->
            val center = LonLat(members.map { recent[it].lon }.average(), members.map { recent[it].lat }.average())
            val rate = members.count { recent[it].t >= now - 60_000 }.toDouble()
            Triple(center, members.size, rate)
        }
        val matched = adoptAll(candidates.map { it.first })
        val next = ArrayList<State>(candidates.size)
        val bucket = Math.floorDiv(now, Config.JUMP_SLOT_MS)
        val clusters = candidates.mapIndexed { i, (center, count, rate) ->
            val state = matched[i] ?: State(nextId++, center, bucket, rate)
            val jump = state.record(now, rate)
            state.center = center
            next += state
            Cluster(state.id, center, count, rate, jump)
        }
        states = next
        return clusters
    }

    private fun adoptAll(centers: List<LonLat>): Array<State?> {
        val result = arrayOfNulls<State>(centers.size)
        val pairs = ArrayList<Triple<Int, Int, Double>>()
        for (i in centers.indices) for (j in states.indices) {
            val d = Geo.distanceKm(centers[i], states[j].center)
            if (d < 10.0) pairs += Triple(i, j, d)
        }
        pairs.sortBy { it.third }
        val used = BooleanArray(states.size)
        for ((i, j, _) in pairs) {
            if (result[i] == null && !used[j]) {
                result[i] = states[j]
                used[j] = true
            }
        }
        return result
    }
}

object DensityScan {
    private const val NOISE = -1
    private const val UNSEEN = -2

    fun run(points: List<Strike>, epsKm: Double, minSamples: Int): IntArray {
        if (points.isEmpty()) return IntArray(0)
        val cosLat = DoubleArray(points.size) { cos(Geo.rad(points[it].lat)) }
        val dLat = epsKm / Geo.KM_PER_DEG
        val dLon = epsKm / (Geo.KM_PER_DEG * cosLat.min().coerceAtLeast(0.01))
        val eps2 = epsKm * epsKm
        val buckets = HashMap<Long, MutableList<Int>>()
        fun key(x: Int, y: Int) = (x.toLong() shl 32) xor (y.toLong() and 0xFFFFFFFFL)
        fun slotX(lon: Double) = floor(lon / dLon).toInt()
        fun slotY(lat: Double) = floor(lat / dLat).toInt()
        points.forEachIndexed { i, p -> buckets.getOrPut(key(slotX(p.lon), slotY(p.lat))) { ArrayList() } += i }

        fun neighbours(i: Int): List<Int> {
            val p = points[i]
            val sx = slotX(p.lon)
            val sy = slotY(p.lat)
            val found = ArrayList<Int>()
            for (x in sx - 1..sx + 1) for (y in sy - 1..sy + 1) {
                buckets[key(x, y)]?.forEach { j ->
                    val q = points[j]
                    val dx = (q.lon - p.lon) * Geo.KM_PER_DEG * ((cosLat[i] + cosLat[j]) * 0.5)
                    val dy = (q.lat - p.lat) * Geo.KM_PER_DEG
                    if (dx * dx + dy * dy <= eps2) found += j
                }
            }
            return found
        }

        val labels = IntArray(points.size) { UNSEEN }
        var cluster = -1
        for (i in points.indices) {
            if (labels[i] != UNSEEN) continue
            val seed = neighbours(i)
            if (seed.size < minSamples) {
                labels[i] = NOISE
                continue
            }
            cluster++
            labels[i] = cluster
            val queue = ArrayDeque(seed)
            while (queue.isNotEmpty()) {
                val j = queue.removeFirst()
                if (labels[j] == NOISE) labels[j] = cluster
                if (labels[j] != UNSEEN) continue
                labels[j] = cluster
                val around = neighbours(j)
                if (around.size >= minSamples) queue += around
            }
        }
        return labels
    }
}
