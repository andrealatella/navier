package com.navier.app.engine

import com.navier.app.core.Cluster
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Strike
import com.navier.app.geo.Geo
import kotlin.math.floor

class LightningAnalyzer {
    private class State(val id: Int, var center: LonLat) {
        val rates = ArrayDeque<Double>()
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
        val labels = DensityScan.run(recent, Config.CLUSTER_EPS_DEG, Config.CLUSTER_MIN_SAMPLES)
        val next = ArrayList<State>()
        val groups = recent.indices.filter { labels[it] >= 0 }.groupBy { labels[it] }.toSortedMap()
        val clusters = groups.values.map { members ->
            val center = LonLat(members.map { recent[it].lon }.average(), members.map { recent[it].lat }.average())
            val rate = members.count { recent[it].t >= now - 60_000 }.toDouble()
            val state = adopt(center)
            val trailing = state.rates.toList()
            state.rates.addLast(rate)
            while (state.rates.size > 16) state.rates.removeFirst()
            state.center = center
            next += state
            Cluster(state.id, center, members.size, rate, isJump(rate, trailing))
        }
        states = next
        return clusters
    }

    private fun adopt(center: LonLat): State =
        states.map { it to Geo.distanceKm(center, it.center) }
            .filter { it.second < 10.0 }
            .minByOrNull { it.second }?.first ?: State(nextId++, center)

    private fun isJump(rate: Double, trailing: List<Double>): Boolean {
        if (rate < Config.JUMP_MIN_RATE || trailing.size < 3) return false
        val mean = trailing.average()
        return mean > 0 && rate >= Config.JUMP_FACTOR * mean
    }
}

object DensityScan {
    private const val NOISE = -1
    private const val UNSEEN = -2

    fun run(points: List<Strike>, eps: Double, minSamples: Int): IntArray {
        val buckets = HashMap<Long, MutableList<Int>>()
        fun key(x: Int, y: Int) = (x.toLong() shl 32) xor (y.toLong() and 0xFFFFFFFFL)
        fun slot(v: Double) = floor(v / eps).toInt()
        points.forEachIndexed { i, p -> buckets.getOrPut(key(slot(p.lon), slot(p.lat))) { ArrayList() } += i }

        fun neighbours(i: Int): List<Int> {
            val p = points[i]
            val found = ArrayList<Int>()
            for (x in slot(p.lon) - 1..slot(p.lon) + 1) for (y in slot(p.lat) - 1..slot(p.lat) + 1) {
                buckets[key(x, y)]?.forEach { j ->
                    val dx = points[j].lon - p.lon
                    val dy = points[j].lat - p.lat
                    if (dx * dx + dy * dy <= eps * eps) found += j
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
