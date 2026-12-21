package com.navier.app

import com.navier.app.Synthetic.Blob
import com.navier.app.core.Cell
import com.navier.app.core.Cluster
import com.navier.app.core.Config
import com.navier.app.engine.CellTracker
import com.navier.app.engine.Flow
import com.navier.app.geo.Geo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerTest {
    private fun storm(
        frames: Int = 12,
        peak: Double = 58.0,
        rate: Double = 40.0,
        flow: Flow? = Flow(15.0, 50.0),
    ): Cell {
        val tracker = CellTracker()
        var clusters = emptyList<Cluster>()
        var last: Cell? = null
        for (k in 0 until frames) {
            last = tracker.update(
                t = k * 5 * MINUTE,
                grid = Synthetic.echo(Blob(60.0 + 5 * k, 90.0, peak)),
                clusters = clusters,
                flowAt = { flow },
            ).single()
            clusters = listOf(Cluster(1, last.center, 200, rate))
        }
        return checkNotNull(last)
    }

    @Test
    fun cellKeepsItsIdentity() {
        val tracker = CellTracker()
        val echo = Synthetic.echo(Blob(90.0, 90.0, 58.0))
        val first = tracker.update(0, echo).single()
        assertTrue(first.maxDbz >= 55)
        assertTrue(first.center.lon in 8.5..9.2 && first.center.lat in 45.0..45.8)
        assertEquals(first.id, tracker.update(5 * MINUTE, echo).single().id)
    }

    @Test
    fun weakOrTinyEchoIsIgnored() {
        assertTrue(CellTracker().update(0, Synthetic.echo(Blob(90.0, 90.0, 42.0))).isEmpty())
        assertTrue(CellTracker().update(0, Synthetic.echo(Blob(90.0, 90.0, 60.0, 2.0))).isEmpty())
    }

    @Test
    fun movingCellHasMotionAndCones() {
        val cell = storm(frames = 5)
        assertEquals(1, cell.id)
        assertEquals(90.0, checkNotNull(cell.motion).bearingDeg, 5.0)
        assertTrue(cell.cone(30).isNotEmpty() && cell.cone(60).isNotEmpty())
        val ahead = Geo.destination(cell.center, 90.0, 20.0)
        val expectedGap = cell.gapKm(ahead)
        assertTrue(expectedGap > 5.0 && expectedGap < 15.0)
        val eta = checkNotNull(CellTracker.etaMinutes(cell, ahead, cell.t))
        assertEquals(expectedGap / checkNotNull(cell.motion).speedKmh * 60, eta, 0.1)
        assertEquals(eta - 4, checkNotNull(CellTracker.etaMinutes(cell, ahead, cell.t + 4 * MINUTE)), 0.1)
        assertNull(CellTracker.etaMinutes(cell, Geo.destination(cell.center, 270.0, 10.0), cell.t))
    }

    @Test
    fun mergingCellsKeepAnExistingIdentity() {
        val tracker = CellTracker()
        val born = tracker.update(0, Synthetic.echo(Blob(55.0, 90.0, 57.0, 15.0), Blob(125.0, 90.0, 55.0)))
        assertEquals(2, born.size)
        val merged = (1..5).asSequence().map { k ->
            tracker.update(k * 5 * MINUTE, Synthetic.echo(Blob(55.0 + 8 * k, 90.0, 57.0, 15.0), Blob(125.0 - 6 * k, 90.0, 55.0)))
        }.first { it.size == 1 }
        assertTrue(merged.single().id in born.map { it.id })
    }

    @Test
    fun cellDiesAfterRepeatedMisses() {
        val tracker = CellTracker()
        val echo = Synthetic.echo(Blob(90.0, 90.0, 58.0))
        val id = tracker.update(0, echo).single().id
        for (k in 1..Config.TRACK_MAX_MISSES + 1) assertTrue(tracker.update(k * 5 * MINUTE, Synthetic.echo()).isEmpty())
        assertTrue(tracker.update((Config.TRACK_MAX_MISSES + 3) * 5 * MINUTE, echo).single().id != id)
    }

    @Test
    fun deviatingLongLivedStormIsFlagged() {
        val right = storm()
        assertTrue(right.supercell)
        assertTrue(checkNotNull(right.deviationDeg) > 25)
        val left = storm(flow = Flow(15.0, 130.0))
        assertTrue(left.supercell)
        assertTrue(checkNotNull(left.deviationDeg) < -25)
    }

    @Test
    fun ordinaryStormsAreNotFlagged() {
        val young = storm(frames = 6)
        assertFalse(young.supercell)
        assertNull(young.deviationDeg)
        assertFalse(storm(flow = Flow(15.0, 90.0)).supercell)
        assertFalse(storm(rate = 2.0).supercell)
        assertFalse(storm(peak = 50.0).supercell)
        assertFalse(storm(flow = Flow(1.0, 50.0)).supercell)
        assertFalse(storm(flow = null).supercell)
        assertFalse(storm(flow = Flow(15.0, 270.0)).supercell)
        assertFalse(storm(flow = Flow(15.0, 330.0)).supercell)
    }

    @Test
    fun signedDeviationWrapsAroundNorth() {
        assertEquals(40.0, Geo.signedDeviation(90.0, 50.0), 1e-9)
        assertEquals(-40.0, Geo.signedDeviation(50.0, 90.0), 1e-9)
        assertEquals(20.0, Geo.signedDeviation(10.0, 350.0), 1e-9)
        assertEquals(-20.0, Geo.signedDeviation(350.0, 10.0), 1e-9)
        assertEquals(-180.0, Geo.signedDeviation(7.0, 187.0), 1e-9)
    }

    @Test
    fun weakeningTargetReportsItsDrop() {
        val tracker = CellTracker()
        val id = tracker.update(0, Synthetic.echo(Blob(90.0, 90.0, 64.0))).single().id
        assertNull(tracker.severityDrop(id, 900.0))
        tracker.update(5 * MINUTE, Synthetic.echo(Blob(90.0, 90.0, 47.0)))
        assertTrue(checkNotNull(tracker.severityDrop(id, 900.0)) > 0.3)
        assertNotNull(tracker.severityDrop(id, 900.0))
    }

    @Test
    fun mergeAndSplitDoNotCorruptMotion() {
        val tracker = CellTracker()
        var steady: Cell? = null
        for (k in 0 until 4) {
            steady = tracker.update(k * 5 * MINUTE, Synthetic.echo(Blob(60.0 + 5 * k, 90.0, 58.0, 12.0))).single()
        }
        val before = checkNotNull(checkNotNull(steady).motion)
        assertEquals(90.0, before.bearingDeg, 3.0)

        val merged = tracker.update(
            4 * 5 * MINUTE,
            Synthetic.echo(Blob(80.0, 90.0, 58.0, 12.0), Blob(80.0, 72.0, 58.0, 15.0)),
        ).single()
        assertEquals(before.bearingDeg, checkNotNull(merged.motion).bearingDeg, 5.0)
        assertEquals(before.speedKmh, checkNotNull(merged.motion).speedKmh, 5.0)

        val split = tracker.update(5 * 5 * MINUTE, Synthetic.echo(Blob(85.0, 90.0, 58.0, 12.0))).single()
        assertEquals(before.bearingDeg, checkNotNull(split.motion).bearingDeg, 5.0)
        assertEquals(before.speedKmh, checkNotNull(split.motion).speedKmh, 5.0)
    }

    @Test
    fun inflowSideFollowsSupercellDeviationAndSurfaceWind() {
        assertEquals(1, storm(flow = Flow(15.0, 50.0)).inflowSide)
        assertEquals(-1, storm(flow = Flow(15.0, 130.0)).inflowSide)

        fun ordinaryWithWind(wind: Flow?): Cell {
            val tracker = CellTracker()
            var last: Cell? = null
            for (k in 0 until 4) {
                last = tracker.update(
                    t = k * 5 * MINUTE,
                    grid = Synthetic.echo(Blob(60.0 + 5 * k, 90.0, 56.0)),
                    windAt = { wind },
                ).single()
            }
            return checkNotNull(last)
        }

        assertEquals(1, ordinaryWithWind(Flow(5.0, 315.0)).inflowSide)
        assertEquals(-1, ordinaryWithWind(Flow(5.0, 225.0)).inflowSide)
        assertNull(ordinaryWithWind(Flow(1.5, 0.0)).inflowSide)
        assertNull(ordinaryWithWind(Flow(6.0, 270.0)).inflowSide)
    }

    @Test
    fun largeCellKeepsIdentityAcrossCentroidShift() {
        val tracker = CellTracker()
        val first = tracker.update(0, Synthetic.echo(Blob(70.0, 90.0, 58.0, 22.0))).single()
        val shifted = tracker.update(5 * MINUTE, Synthetic.echo(Blob(89.0, 90.0, 58.0, 22.0))).single()
        assertTrue(Geo.distanceKm(first.center, shifted.center) > 12.0)
        assertEquals(first.id, shifted.id)
    }

    @Test
    fun largeCellAssociatesEdgeAndMultipleClusters() {
        val cell = CellTracker().update(0, Synthetic.echo(Blob(90.0, 90.0, 60.0, 26.0))).single()
        val eastFlank = Geo.destination(cell.center, 90.0, 17.0)
        val westCore = Geo.destination(cell.center, 270.0, 5.0)
        val (rate, jump) = CellTracker.lightningFor(
            cell.center, cell.outline, cell.areaKm2,
            listOf(Cluster(1, westCore, 40, 12.0, false), Cluster(2, eastFlank, 50, 18.0, true)),
        )
        assertEquals(30.0, rate, 0.1)
        assertTrue(jump)

        val justOutside = Geo.destination(cell.center, 90.0, cell.reachKm(90.0) + 5.0)
        val (edgeRate, _) = CellTracker.lightningFor(
            cell.center, cell.outline, cell.areaKm2,
            listOf(Cluster(3, justOutside, 25, 9.0, false)),
        )
        assertEquals(9.0, edgeRate, 0.1)
    }

    @Test
    fun wideCellReachesOffAxisUserAndUsesLeadingEdgeEta() {
        val wide = storm(radiusKm = 12.0, motion = com.navier.app.core.Motion(60.0, 90.0))
        val offAxisClose = Geo.destination(Geo.destination(wide.center, 90.0, 15.0), 0.0, 9.0)
        assertTrue(wide.reaches(offAxisClose))
        val ahead = Geo.destination(wide.center, 90.0, 22.0)
        assertEquals(10.0, checkNotNull(CellTracker.etaMinutes(wide, ahead, 0)), 0.5)
    }
}
