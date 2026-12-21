package com.navier.app

import com.navier.app.core.Cell
import com.navier.app.core.HydroLevel
import com.navier.app.core.LonLat
import com.navier.app.core.Motion
import com.navier.app.core.UserPosition
import com.navier.app.core.World
import com.navier.app.engine.AlertEngine
import com.navier.app.geo.Geo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertsTest {
    private val user = UserPosition(45.0, 9.0)
    private val near = LonLat(9.05, 45.02)
    private val engine = AlertEngine()

    private fun cell(
        id: Int = 1, dbz: Double = 50.0, severity: Int = 30, eta: Double? = null, cape: Double? = null,
        poh: Double? = null, jump: Boolean = false, at: LonLat = near,
    ) = Cell(
        id = id, t = 0, outline = emptyList(), center = at, areaKm2 = 100.0, maxDbz = dbz, severity = severity,
        etaMin = eta, cape = cape, poh = poh, jump = jump, motion = Motion(40.0, 90.0),
    )

    private fun world(vararg cells: Cell) = World(cells = cells.toList(), user = user)

    private fun rules(world: World, t: Long = 0) = engine.evaluate(world, t).active.map { it.rule }

    private fun fired(world: World, seconds: Long) = engine.evaluate(world, seconds * 1000).fired.map { it.rule }

    @Test
    fun nearbyLightningUsesHysteresis() {
        assertEquals(listOf("LIGHTNING_NEAR"), fired(World(user = user, nearestStrikeKm = 4.0), 0))
        assertTrue("LIGHTNING_NEAR" in rules(World(user = user, nearestStrikeKm = 7.0), 10_000))
        assertTrue("LIGHTNING_NEAR" !in rules(World(user = user, nearestStrikeKm = 9.0), 20_000))
        assertTrue("LIGHTNING_NEAR" !in rules(World(user = user, nearestStrikeKm = 7.0), 30_000))
    }

    @Test
    fun cooldownSilencesRepeats() {
        val close = World(user = user, nearestStrikeKm = 3.0)
        val far = World(user = user, nearestStrikeKm = 30.0)
        assertEquals(1, fired(close, 0).size)
        assertTrue(fired(far, 10).isEmpty())
        assertTrue(fired(close, 60).isEmpty())
        assertTrue(fired(far, 100).isEmpty())
        assertEquals(1, fired(close, 400).size)
    }

    @Test
    fun strongCellOverheadIsUrgentEvenWithoutMotion() {
        val wide = cell(severity = 60, dbz = 62.0, poh = 0.9, at = LonLat(9.6, 45.0)).copy(outline = box(8.9), motion = null)
        val active = engine.evaluate(world(wide), 0).active
        assertTrue("sopra di te" in active.single { it.rule == "CELL_OVERHEAD" }.title)
        assertTrue("HAIL_RISK" in active.map { it.rule })
        assertTrue("CELL_OVERHEAD" in rules(world(wide.copy(outline = box(9.04))), 60_000))
        assertTrue("CELL_OVERHEAD" !in rules(world(wide.copy(outline = box(9.1))), 120_000))
        assertTrue(AlertEngine().evaluate(world(wide.copy(outline = box(9.1))), 0).active.none { it.rule == "CELL_OVERHEAD" || it.rule == "HAIL_RISK" })
        assertTrue(AlertEngine().evaluate(world(wide.copy(severity = 40)), 0).active.none { it.rule == "CELL_OVERHEAD" })
    }

    @Test
    fun arrivalRaisesItsOwnAlert() {
        val coming = cell(severity = 60, eta = 5.0).copy(outline = box(9.2))
        assertTrue("CELL_INBOUND" in fired(world(coming), 0))
        val arrived = coming.copy(outline = box(8.9), etaMin = 0.0)
        assertTrue("CELL_OVERHEAD" in fired(world(arrived), 60))
        assertTrue("CELL_INBOUND" !in rules(world(arrived), 70_000))
    }

    private fun box(west: Double) =
        listOf(LonLat(west, 44.9), LonLat(west + 1, 44.9), LonLat(west + 1, 45.1), LonLat(west, 45.1))

    @Test
    fun inboundCellIsUrgent() {
        val alert = engine.evaluate(world(cell(severity = 60, eta = 12.0)), 0).active.single { it.rule == "CELL_INBOUND" }
        assertEquals(1, alert.priority)
        assertTrue("12 minuti" in alert.message)
        assertTrue("CELL_INBOUND" !in AlertEngine().evaluate(world(cell(severity = 60, eta = 25.0)), 0).active.map { it.rule })
        assertTrue("CELL_INBOUND" !in AlertEngine().evaluate(world(cell(severity = 40, eta = 5.0)), 0).active.map { it.rule })
    }

    @Test
    fun hailNeedsConfirmationAndProximity() {
        fun hail(cell: Cell) = AlertEngine().evaluate(world(cell), 0).active.firstOrNull { it.rule == "HAIL_RISK" }
        assertEquals(2, hail(cell(dbz = 56.0, jump = true))?.priority)
        assertEquals(1, hail(cell(dbz = 61.0, cape = 2000.0))?.priority)
        assertTrue("75%" in checkNotNull(hail(cell(dbz = 56.0, poh = 0.75))).message)
        assertEquals(null, hail(cell(dbz = 56.0)))
        assertEquals(null, hail(cell(dbz = 56.0, poh = 0.3)))
        assertEquals(null, hail(cell(dbz = 61.0, jump = true, at = LonLat(12.0, 45.0))))
    }

    @Test
    fun floodFollowsRainOrOfficialWarning() {
        assertTrue("FLASH_FLOOD" in rules(World(user = user, sriMmh = 35.0)))
        assertTrue("FLASH_FLOOD" in AlertEngine().evaluate(World(user = user, hydroLevel = HydroLevel.ORANGE), 0).active.map { it.rule })
        assertTrue(AlertEngine().evaluate(World(user = user, sriMmh = 10.0, hydroLevel = HydroLevel.YELLOW), 0).active.isEmpty())
        val warmRain = cell(severity = 32, dbz = 47.0, eta = 10.0).copy(sriMmh = 45.0, outline = box(9.2))
        assertTrue("CELL_INBOUND" in AlertEngine().evaluate(world(warmRain), 0).active.map { it.rule })
    }

    @Test
    fun staleDataIsReported() {
        assertTrue("DATA_STALE" in rules(World(user = user, radarAgeS = 1500.0, lightningAgeS = 5.0)))
        assertTrue("DATA_STALE" in AlertEngine().evaluate(World(user = user, radarAgeS = 600.0, lightningAgeS = 200.0), 0).active.map { it.rule })
    }

    @Test
    fun usualRadarDelayIsNotReported() {
        for (minutes in 7..14) {
            assertTrue(fired(World(user = user, radarAgeS = minutes * 60.0, lightningAgeS = 5.0), minutes * 600L).isEmpty())
        }
    }

    @Test
    fun longRadarDelayIsReportedOnce() {
        fun at(minute: Int, delay: Int) = fired(World(user = user, radarAgeS = (delay + minute % 5) * 60.0 + 30, lightningAgeS = 5.0), minute * 60L)
        assertEquals(listOf("DATA_STALE"), (0 until 40).flatMap { at(it, 12) })
        assertTrue((40 until 60).flatMap { at(it, 5) }.isEmpty())
        assertEquals(listOf("DATA_STALE"), (60 until 80).flatMap { at(it, 12) })
    }

    @Test
    fun lightningStalenessDoesNotDragFreshRadarIntoStaleAlert() {
        val active1 = engine.evaluate(World(user = user, radarAgeS = 660.0, lightningAgeS = 200.0), 0).active.single { it.rule == "DATA_STALE" }
        assertTrue("fulmini" in active1.message && "radar" !in active1.message)
        val active2 = engine.evaluate(World(user = user, radarAgeS = 670.0, lightningAgeS = 210.0), 10_000).active.single { it.rule == "DATA_STALE" }
        assertTrue("fulmini" in active2.message && "radar" !in active2.message)
        assertTrue("DATA_STALE" !in rules(World(user = user, radarAgeS = 680.0, lightningAgeS = 5.0), 20_000))
    }

    @Test
    fun newStrongCellIsAnnouncedOnce() {
        assertTrue("NEW_STRONG_CELL" in fired(world(cell(id = 4, severity = 70)), 0))
        assertTrue("NEW_STRONG_CELL" !in fired(world(cell(id = 4, severity = 72)), 600))
    }

    @Test
    fun secondStrongCellIsNotSwallowedDuringPersistOrCooldown() {
        val c4 = cell(id = 4, severity = 70)
        val c5 = cell(id = 5, severity = 75)
        assertTrue("NEW_STRONG_CELL" in fired(world(c4), 0))
        assertTrue("NEW_STRONG_CELL" !in fired(world(c4, c5), 10))
        assertTrue("NEW_STRONG_CELL" !in fired(world(c4, c5), 60))
        val later = engine.evaluate(world(c4, c5), 200_000).fired.single { it.rule == "NEW_STRONG_CELL" }
        assertTrue("5" in later.title)
    }

    @Test
    fun weakeningTargetIsReported() {
        val world = world(cell(id = 2)).copy(targetId = 2, targetDrop = 0.4)
        val alert = engine.evaluate(world, 0).active.single { it.rule == "CELL_WEAKENING" }
        assertTrue("si sta indebolendo" in alert.title)
        assertTrue("CELL_WEAKENING" !in AlertEngine().evaluate(world.copy(targetDrop = 0.1), 0).active.map { it.rule })
    }

    @Test
    fun inboundEscapePrefersCloserSideAndAvoidsOtherCells() {
        val base = LonLat(8.8, 45.0)
        fun inbound(at: LonLat = base, supercell: Boolean = false, deviation: Double? = null) = cell(
            id = 1, severity = 65, eta = 10.0, at = at,
        ).copy(motion = Motion(40.0, 90.0), supercell = supercell, deviationDeg = deviation)

        fun alertFor(u: UserPosition, vararg cells: Cell) =
            AlertEngine().evaluate(World(cells = cells.toList(), user = u), 0).active.single { it.rule == "CELL_INBOUND" }

        val southUser = UserPosition(44.97, 9.0)
        val southAlert = alertFor(southUser, inbound())
        assertTrue(southAlert.message, "verso S," in southAlert.message)
        assertTrue(southAlert.speech, "verso sud." in southAlert.speech)

        val northUser = UserPosition(45.03, 9.0)
        val northAlert = alertFor(northUser, inbound())
        assertTrue(northAlert.message, "verso N," in northAlert.message)
        assertTrue(northAlert.speech, "verso nord." in northAlert.speech)

        val blockerSouth = cell(id = 2, severity = 60, dbz = 58.0, at = Geo.destination(southUser.point, 180.0, 10.0))
            .copy(motion = null)
        val detoured = alertFor(southUser, inbound(), blockerSouth)
        assertTrue(detoured.message, "verso N," in detoured.message)

        val centerUser = UserPosition(45.0, 9.0)
        assertTrue("verso S," in alertFor(centerUser, inbound(supercell = true, deviation = 35.0)).message)
        assertTrue("verso N," in alertFor(centerUser, inbound(supercell = true, deviation = -35.0)).message)

        val drivingNE = UserPosition(45.0, 9.0, speedKmh = 60.0, headingDeg = 45.0)
        val drivingSE = UserPosition(45.0, 9.0, speedKmh = 60.0, headingDeg = 135.0)
        assertTrue("verso N," in alertFor(drivingNE, inbound()).message)
        assertTrue("verso S," in alertFor(drivingSE, inbound()).message)
    }
}
