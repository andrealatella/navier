package com.navier.app

import com.navier.app.core.Cell
import com.navier.app.core.LonLat
import com.navier.app.core.Motion
import com.navier.app.core.Route
import com.navier.app.core.UserPosition
import com.navier.app.core.World
import com.navier.app.geo.Geo
import com.navier.app.route.Goal
import com.navier.app.route.Hazard
import com.navier.app.route.Planner
import com.navier.app.route.RoadRouter
import com.navier.app.route.Router
import com.navier.app.route.Scout
import com.navier.app.route.Track
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

fun storm(
    id: Int = 18, at: LonLat = LonLat(10.0, 45.0), motion: Motion? = Motion(40.0, 90.0), radiusKm: Double = 6.0, severity: Int = 70, t: Long = 0,
) = Cell(
    id = id, t = t, outline = Geo.circle(at, radiusKm, 24), center = at, areaKm2 = Math.PI * radiusKm * radiusKm, maxDbz = 58.0, motion = motion, severity = severity,
)

class StraightRoads(var kmh: Double = 60.0, var motorwayNear: LonLat? = null) : Router {
    val calls = ArrayList<Triple<LonLat, LonLat, LonLat?>>()
    var down = false
    var detourMin = 0.0

    override suspend fun route(start: LonLat, end: LonLat, via: LonLat?): Track {
        calls += Triple(start, end, via)
        if (down) error("offline")
        val path = listOfNotNull(start, via, end)
        val length = path.zipWithNext { a, b -> Geo.distanceKm(a, b) }.sum()
        return Track("test", length, length / kmh * 60 + if (via == null) 0.0 else detourMin, path, via, motorwayNear?.let { Geo.distanceKm(it, end) < 1 } == true)
    }
}

class RouteTest {
    private val origin = LonLat(10.0, 45.0)
    private fun off(bearing: Double, km: Double) = Geo.destination(origin, bearing, km)
    private fun world(user: LonLat, vararg cells: Cell) = World(cells = cells.toList(), user = UserPosition(user.lat, user.lon))

    @Test
    fun roadsAreJudgedWhereTheCellWillBe() {
        val cell = storm(motion = Motion(60.0, 90.0))
        val ahead = listOf(Geo.destination(off(90.0, 30.0), 0.0, 30.0), Geo.destination(off(90.0, 30.0), 180.0, 30.0))
        val behind = listOf(off(0.0, 30.0), off(180.0, 30.0))
        assertEquals(listOf(18), Hazard.along(ahead, 60.0, listOf(cell), 0).cells)
        assertTrue(Hazard.along(behind, 60.0, listOf(cell), 0).clear)
        assertEquals(listOf(18), Hazard.along(behind, 60.0, listOf(cell.copy(motion = null)), 0).cells)
    }

    @Test
    fun aFasterDriveThanEstimatedIsStillChecked() {
        val cell = storm(motion = Motion(60.0, 90.0))
        val road = listOf(Geo.destination(off(90.0, 20.0), 0.0, 40.0), Geo.destination(off(90.0, 20.0), 180.0, 20.0))
        assertEquals(listOf(18), Hazard.along(road, 60.0, listOf(cell), 0).cells)
        assertTrue(Hazard.along(road, 60.0, listOf(cell.copy(motion = Motion(60.0, 270.0))), 0).clear)
    }

    @Test
    fun leavingTheCellIsNotADangerButCrossingItIs() {
        val cell = storm(motion = null)
        val inside = off(0.0, 4.0)
        assertTrue(Hazard.along(listOf(inside, off(0.0, 40.0)), 40.0, listOf(cell), 0).clear)
        assertFalse(Hazard.along(listOf(inside, off(180.0, 40.0)), 40.0, listOf(cell), 0).clear)
        assertTrue(Hazard.along(listOf(inside, off(0.0, 5.0)), 2.0, listOf(cell), 0).atEnd)
    }

    @Test
    fun weakCellsCountOnlyWhenFollowed() {
        val weak = storm(id = 4, severity = 25).copy(maxDbz = 44.0)
        val strong = storm(id = 5, severity = 55)
        assertEquals(listOf(5), Hazard.threats(listOf(weak, strong), null).map { it.id })
        assertEquals(listOf(4, 5), Hazard.threats(listOf(weak, strong), 4).map { it.id })
        assertEquals(listOf(4), Hazard.threats(listOf(weak.copy(maxDbz = 62.0)), null).map { it.id })
    }

    @Test
    fun meetingPointStaysOutsideLargeCells() {
        val wide = storm(radiusKm = 14.0)
        val spot = Planner.intercept(wide, off(0.0, 60.0))
        assertTrue(wide.copy(center = wide.centerAt(30 * MINUTE), outline = Geo.circle(wide.centerAt(30 * MINUTE), 14.0, 24)).gapKm(spot.point) > 4)
        val still = Planner.intercept(storm(motion = null), off(270.0, 40.0))
        assertEquals(11.0, Geo.distanceKm(origin, still.point), 0.3)
        assertEquals(270.0, Geo.bearing(origin, still.point), 1.0)
    }

    @Test
    fun meetingPointHoldsWhileTheCellBehaves() {
        val first = storm()
        val later = storm(at = first.centerAt(10 * MINUTE), t = 10 * MINUTE)
        val user = off(0.0, 50.0)
        val meetAt = Planner.meeting(0, null, 20.0)
        assertEquals(30 * MINUTE, meetAt)
        assertEquals(meetAt, Planner.meeting(10 * MINUTE, meetAt, 12.0))
        assertTrue(Geo.distanceKm(Planner.intercept(first, user, meetAt).point, Planner.intercept(later, user, meetAt).point) < 0.2)
        assertTrue(Planner.meeting(22 * MINUTE, meetAt, 12.0) > meetAt)
        assertEquals(meetAt, Planner.meeting(29 * MINUTE, meetAt, 0.0))
        assertTrue(Planner.meeting(30 * MINUTE, meetAt, 0.0) > meetAt)
    }

    @Test
    fun flankDoesNotFlipNearTheAxis() {
        val cell = storm()
        val north = Planner.intercept(cell, off(88.0, 40.0), side = null)
        val drift = Planner.intercept(cell, off(92.0, 40.0), side = north.side)
        assertEquals(north.side, drift.side)
        assertEquals(1, Planner.intercept(cell, off(120.0, 40.0), side = north.side).side)
    }

    @Test
    fun blockedRoadGetsAStopAroundTheCell() = runTest {
        val cell = storm(motion = null)
        val scout = Scout(StraightRoads())
        val route = scout.plan(Goal(point = off(90.0, 60.0)), world(off(270.0, 55.0), cell), 0)
        val via = checkNotNull(route.via)
        assertFalse(route.exposed)
        assertTrue(route.crossedCells.isEmpty())
        assertTrue(cell.gapKm(via) > 3)
        val open = scout.plan(Goal(point = off(0.0, 60.0)), world(Geo.destination(off(0.0, 60.0), 90.0, 60.0), cell), 0)
        assertNull(open.via)
    }

    @Test
    fun endlessDetoursAreNotOffered() = runTest {
        val roads = StraightRoads()
        val near = world(off(270.0, 35.0), storm(motion = null, radiusKm = 14.0))
        val quick = Scout(roads).plan(Goal(point = off(90.0, 45.0)), near, 0)
        assertFalse(quick.exposed)
        assertNotNull(quick.via)
        roads.detourMin = 40.0
        val slow = Scout(roads).plan(Goal(point = off(90.0, 45.0)), near, 0)
        assertTrue(slow.exposed)
        assertNull(slow.via)
    }

    @Test
    fun aCellThatCannotBeReachedIsDeclared() = runTest {
        val scout = Scout(StraightRoads(kmh = 70.0))
        val far = storm(motion = Motion(86.0, 90.0))
        val late = scout.plan(Goal(cellId = 18), world(off(270.0, 90.0), far), 0)
        assertTrue(late.late(0))
        assertFalse(scout.plan(Goal(cellId = 18), world(off(90.0, 60.0), far), 0).late(0))
        assertFalse(scout.plan(Goal(cellId = 18), world(off(270.0, 90.0), far.copy(motion = null)), 0).late(0))
        assertFalse(scout.plan(Goal(point = off(90.0, 200.0)), world(origin), 0).late(0))
    }

    @Test
    fun goingToTheCentreIsAChoiceThatStaysVisible() = runTest {
        val route = Scout(StraightRoads()).plan(Goal(cellId = 18, intercept = false), world(off(0.0, 40.0), storm(motion = null)), 0)
        assertEquals(listOf(18), route.crossedCells)
        assertFalse(route.exposed)
        assertNull(route.via)
    }

    @Test
    fun meetingPointLeavesTheMotorway() = runTest {
        val roads = StraightRoads()
        val world = world(off(0.0, 50.0), storm())
        val usual = Scout(roads).plan(Goal(cellId = 18), world, 0)
        roads.motorwayNear = usual.destination
        val moved = Scout(roads).plan(Goal(cellId = 18), world, 0)
        assertEquals(2.5, Geo.distanceKm(usual.destination, moved.destination), 0.1)
        for (road in listOf("A1 Autostrada del Sole", "RA10 ", "A14var ", "Tangenziale Est")) assertTrue(road, RoadRouter.motorway(road))
        for (road in listOf("SP141 ", "SS36 Via Emilia", " Via Roma", " ")) assertFalse(road, RoadRouter.motorway(road))
    }

    @Test
    fun mapsReceivesDestinationAndStop() {
        val route = Route("test", 1.0, 1.0, emptyList(), LonLat(8.62, 44.71))
        assertEquals("google.navigation:q=44.710000,8.620000&mode=d", Planner.navigation(route))
        assertEquals("google.navigation:q=44.710000,8.620000&mode=d&waypoints=44.500000,8.100000", Planner.navigation(route.copy(via = LonLat(8.1, 44.5))))
        assertTrue("destination=44.710000,8.620000" in Planner.mapsLink(route))
    }

    @Test
    fun interceptPrefersInflowFlankWhenSafeAndFallsBackWhenBlockedOrFar() = runTest {
        val supercell = storm(motion = Motion(40.0, 90.0)).copy(supercell = true, deviationDeg = 35.0)
        val aheadNorth = Geo.destination(off(90.0, 35.0), 0.0, 6.0)
        val inflowGoal = Goal(cellId = 18)
        val inflowRoute = Scout(StraightRoads()).plan(inflowGoal, world(aheadNorth, supercell), 0)
        assertEquals(1, inflowGoal.side)
        assertTrue(inflowRoute.destination.lat < supercell.center.lat)
        assertFalse(inflowRoute.exposed)
        assertTrue(checkNotNull(inflowRoute.note).contains("lato afflusso"))

        val farNorth = off(0.0, 35.0)
        val fallbackGoal = Goal(cellId = 18)
        val fallbackRoute = Scout(StraightRoads()).plan(fallbackGoal, world(farNorth, supercell), 0)
        assertEquals(-1, fallbackGoal.side)
        assertTrue(fallbackRoute.destination.lat > supercell.center.lat)
        assertFalse(fallbackRoute.exposed)
        assertTrue(checkNotNull(fallbackRoute.note).contains("lato precipitazioni"))
        assertTrue(checkNotNull(fallbackRoute.note).contains("afflusso a S"))

        val windInflow = storm(motion = Motion(40.0, 90.0)).copy(inflowSide = -1)
        val spot = Planner.intercept(windInflow, off(180.0, 20.0))
        assertEquals(-1, spot.side)
        assertTrue(spot.note(11.0).contains("lato afflusso"))
    }
}
