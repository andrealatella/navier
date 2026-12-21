package com.navier.app

import com.navier.app.core.LonLat
import com.navier.app.core.Strike
import com.navier.app.engine.LightningAnalyzer
import com.navier.app.geo.Geo
import com.navier.app.source.BlitzortungCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LightningTest {
    private val place = LonLat(9.0, 45.0)

    @Test
    fun denseBurstBecomesOneCluster() {
        val strikes = Synthetic.burst(20, place, 0) + Strike(0, 44.0, 6.0) + Strike(0, 46.0, 18.0)
        val cluster = LightningAnalyzer().analyze(strikes, 0).single()
        assertEquals(20, cluster.count)
        assertEquals(9.0, cluster.center.lon, 0.1)
        assertEquals(45.0, cluster.center.lat, 0.1)
    }

    @Test
    fun clusterIdIsStable() {
        val analyzer = LightningAnalyzer()
        val a = analyzer.analyze(Synthetic.burst(20, place, 0), 0).single()
        val b = analyzer.analyze(Synthetic.burst(20, LonLat(9.01, 45.01), 10_000), 10_000).single()
        assertEquals(a.id, b.id)
    }

    @Test
    fun splittingClusterDoesNotShareState() {
        val analyzer = LightningAnalyzer()
        val original = analyzer.analyze(Synthetic.burst(10, place, 0, spread = 0.005), 0).single()
        val near = LonLat(9.01, 45.0)
        val split = LonLat(9.11, 45.0)
        val clusters = analyzer.analyze(
            Synthetic.burst(10, split, 10_000, spread = 0.005) + Synthetic.burst(10, near, 10_000, spread = 0.005),
            10_000,
        )
        assertEquals(2, clusters.size)
        assertEquals(2, clusters.map { it.id }.toSet().size)
        assertEquals(original.id, clusters.minBy { it.center.lon }.id)
    }

    @Test
    fun jumpNeedsHistoryAndDoubledRate() {
        assertFalse(LightningAnalyzer().analyze(Synthetic.burst(60, place, 0), 0).single().jump)
        val analyzer = LightningAnalyzer()
        for (minute in 0L..3L) {
            val t = minute * MINUTE
            assertFalse(analyzer.analyze(Synthetic.burst(8, place, t), t).single().jump)
        }
        assertTrue(analyzer.analyze(Synthetic.burst(60, place, 4 * MINUTE), 4 * MINUTE).single().jump)
    }

    @Test
    fun rapidTicksDoNotTriggerPrematureJumpOrCorruptBaseline() {
        val analyzer = LightningAnalyzer()
        for (tick in 0L..10L) {
            val t = tick * 10_000L
            assertFalse(analyzer.analyze(Synthetic.burst(8, place, t), t).single().jump)
        }
        assertFalse(analyzer.analyze(Synthetic.burst(60, place, 110_000L), 110_000L).single().jump)

        val steady = LightningAnalyzer()
        for (minute in 0L..4L) {
            for (sec in 0L until 60L step 10L) {
                val t = minute * MINUTE + sec * 1_000L
                assertFalse(steady.analyze(Synthetic.burst(8, place, t), t).single().jump)
            }
        }
        for (sec in 0L until 50L step 10L) {
            val t = 5 * MINUTE + sec * 1_000L
            assertTrue(steady.analyze(Synthetic.burst(24, place, t), t).single().jump)
        }
    }

    @Test
    fun recordedMessagesDecode() {
        val strikes = Synthetic.resource("blitzortung_raw_sample.txt").decodeToString().lines()
            .filter { it.isNotBlank() }
            .mapNotNull { BlitzortungCodec.parse(it) }
        assertEquals(12, strikes.size)
        assertTrue(strikes.all { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 && it.t > 1_600_000_000_000 })
        assertTrue(strikes.none(BlitzortungCodec::inItaly))
        assertEquals(null, BlitzortungCodec.parse("garbage"))
    }

    @Test
    fun clusteringIsIsotropicInKilometres() {
        fun pair(bearing: Double, km: Double): Int {
            val other = Geo.destination(place, bearing, km)
            val strikes = List(6) { Strike(0, place.lat, place.lon) } + List(6) { Strike(0, other.lat, other.lon) }
            return LightningAnalyzer().analyze(strikes, 0).size
        }
        assertEquals(1, pair(90.0, 5.8))
        assertEquals(1, pair(0.0, 5.8))
        assertEquals(2, pair(90.0, 6.5))
        assertEquals(2, pair(0.0, 6.5))
    }
}
