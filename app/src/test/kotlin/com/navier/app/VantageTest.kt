package com.navier.app

import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Motion
import com.navier.app.core.Route
import com.navier.app.core.UserPosition
import com.navier.app.core.Vista
import com.navier.app.core.World
import com.navier.app.geo.Geo
import com.navier.app.geo.Relief
import com.navier.app.geo.TileRange
import com.navier.app.route.Briefing
import com.navier.app.route.Goal
import com.navier.app.route.Planner
import com.navier.app.route.Router
import com.navier.app.route.Scout
import com.navier.app.route.Stop
import com.navier.app.route.Track
import com.navier.app.source.Ground
import com.navier.app.ui.Format
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sinh
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun relief(points: List<LonLat>, height: (LonLat) -> Double): Relief {
    val range = TileRange.around(points, Config.ELEVATION_ZOOM)
    val width = range.columns * Relief.TILE
    val scale = (1 shl range.zoom).toDouble() * Relief.TILE
    return Relief(range, FloatArray(width * range.rows * Relief.TILE) { i ->
        val x = (range.left * Relief.TILE + i % width + 0.5) / scale
        val y = (range.top * Relief.TILE + i / width + 0.5) / scale
        height(LonLat(x * 360 - 180, Geo.deg(atan(sinh(PI * (1 - 2 * y)))))).toFloat()
    })
}

private class HillRoads(val minutes: (LonLat) -> Double = { 25.0 }) : Router {
    val calls = ArrayList<LonLat>()
    var asked = 0
    var down = false

    override suspend fun route(start: LonLat, end: LonLat, via: LonLat?): Track {
        calls += end
        return Track("test", 10.0, minutes(end), listOf(start, Geo.destination(end, 90.0, 4.0), end), via)
    }

    override suspend fun reach(start: LonLat, points: List<LonLat>): List<Stop> {
        asked++
        if (down) error("offline")
        return points.map { Stop(it, minutes(it)) }
    }
}

private val origin = LonLat(10.0, 45.0)
private val box = (0 until 360 step 45).map { Geo.destination(origin, it.toDouble(), 24.0) }

private fun north(p: LonLat) = (p.lat - origin.lat) * Geo.KM_PER_DEG

private fun east(p: LonLat) = (p.lon - origin.lon) * Geo.KM_PER_DEG * cos(Geo.rad(origin.lat))

private fun wall(p: LonLat) = 100 + 500 * exp(-((north(p) + 8) / 0.8).let { it * it })

private val flat by lazy { relief(box) { 100.0 } }
private val ridge by lazy { relief(box, ::wall) }
private val ridgeAndHill by lazy { relief(box) { p -> wall(p) + 800 * exp(-(hypot(north(p) + 17, east(p) - 4) / 4).let { it * it }) } }

class VantageTest {
    private val user = Geo.destination(origin, 180.0, 40.0)
    private val still = storm(motion = null)

    private fun scout(roads: Router, relief: Relief?) = Scout(roads, Ground { relief })
    private fun world(vararg cells: Cell) = World(cells = cells.toList(), user = UserPosition(user.lat, user.lon))

    @Test
    fun terrariumColoursBecomeMetres() {
        assertEquals(0f, Relief.terrarium(0x800000), 0.001f)
        assertEquals(612.5f, Relief.terrarium(0x826480), 0.001f)
        assertEquals(0f, Relief.terrarium(0x7FF000), 0.001f)
    }

    @Test
    fun heightsAreReadWhereTheyAre() {
        val slope = relief(box) { 1000 + 10 * north(it) }
        for (p in listOf(origin, Geo.destination(origin, 30.0, 12.0), Geo.destination(origin, 250.0, 20.0))) {
            assertEquals(1000 + 10 * north(p), slope.elevationM(p), 0.5)
        }
        assertEquals(1000.0, slope.meanM(origin, 4.0), 1.0)
    }

    @Test
    fun ridgesHideTheLowerPartOfTheStorm() {
        val from = Geo.destination(origin, 180.0, 12.0)
        assertTrue(flat.hiddenM(from, origin, 100.0) < 20)
        assertEquals(1500.0, ridge.hiddenM(from, origin, 100.0), 150.0)
        assertTrue(ridge.hiddenM(Geo.destination(origin, 180.0, 8.0), origin, 100.0) < 20)
        assertTrue(ridge.hiddenM(Geo.destination(origin, 180.0, 4.0), origin, 100.0) < 20)
    }

    @Test
    fun roadsUnderTheMountainAreTunnels() {
        val above = Geo.destination(origin, 180.0, 8.0)
        assertTrue(ridge.steepest(listOf(Geo.destination(origin, 180.0, 12.0), above), 1.5) > Config.TUNNEL_GRADE)
        assertTrue(ridge.steepest(listOf(Geo.destination(above, 90.0, 8.0), above), 1.5) < 0.02)
        assertEquals(0.0, flat.steepest(listOf(origin, origin), 1.5), 0.0)
    }

    @Test
    fun openCountryKeepsTheUsualPoint() = runTest {
        val roads = HillRoads()
        val usual = Scout(roads).plan(Goal(cellId = 18), world(still), 0)
        assertNull(usual.vista)
        val route = scout(roads, flat).plan(Goal(cellId = 18), world(still), 0)
        assertEquals(usual.destination, route.destination)
        assertEquals(false, route.vista?.chosen)
        assertEquals(0, roads.asked)
        assertEquals("Vista libera verso la cella, a 100 m di quota.", Format.vista(checkNotNull(route.vista)))
    }

    @Test
    fun aCoveredPointIsTradedForAnOpenOne() = runTest {
        val goal = Goal(cellId = 18)
        val route = scout(HillRoads(), ridgeAndHill).plan(goal, world(still), 0)
        val vista = checkNotNull(route.vista)
        assertTrue(vista.chosen)
        assertTrue(vista.open >= Config.VANTAGE_OPEN)
        assertTrue(vista.elevationM > 400)
        assertTrue(Geo.distanceKm(origin, route.destination) >= 11)
        assertEquals(route.destination, goal.perch?.point)
        assertTrue(checkNotNull(route.note).contains("a ${Math.round(Geo.distanceKm(origin, route.destination))} km dal nucleo"))
    }

    @Test
    fun theHillMustBeWorthTheDrive() = runTest {
        val usual = Planner.intercept(still, user).point
        val slow = HillRoads { if (Geo.distanceKm(it, usual) < 0.1) 25.0 else 40.0 }
        val route = scout(slow, ridgeAndHill).plan(Goal(cellId = 18), world(still), 0)
        assertEquals(usual, route.destination)
        assertEquals(false, route.vista?.chosen)
        assertTrue(Format.vista(checkNotNull(route.vista)).startsWith("Vista coperta, a "))
    }

    @Test
    fun theHillMustNotMakeYouLate() = runTest {
        val moving = storm(at = Geo.destination(origin, 270.0, 20.0), motion = Motion(40.0, 90.0))
        val usual = Planner.intercept(moving, user).point
        fun roads(direct: Double, hill: Double) = HillRoads { if (Geo.distanceKm(it, usual) < 0.1) direct else hill }
        val early = scout(roads(25.0, 33.0), ridgeAndHill).plan(Goal(cellId = 18), world(moving), 0, 20.0)
        assertEquals(true, early.vista?.chosen)
        assertFalse(early.late(0))
        val tight = scout(roads(35.0, 43.0), ridgeAndHill).plan(Goal(cellId = 18), world(moving), 0, 20.0)
        assertEquals(usual, tight.destination)
    }

    @Test
    fun theSpotHoldsWhileTheCellBehaves() = runTest {
        val roads = HillRoads()
        val goal = Goal(cellId = 18)
        val scout = scout(roads, ridgeAndHill)
        val first = scout.plan(goal, world(still), 0)
        roads.calls.clear()
        val second = scout.plan(goal, world(still.copy(center = Geo.destination(origin, 270.0, 0.5))), 5 * MINUTE)
        assertEquals(first.destination, second.destination)
        assertEquals(listOf(first.destination), roads.calls)
        assertEquals(1, roads.asked)
        val gone = Geo.destination(origin, 270.0, 25.0)
        val third = scout.plan(goal, world(storm(at = gone, motion = null)), 10 * MINUTE)
        assertTrue(Geo.distanceKm(first.destination, third.destination) > 5)
    }

    @Test
    fun theSpotStaysOutOfTheOtherStorms() = runTest {
        val quiet = scout(HillRoads(), ridgeAndHill).plan(Goal(cellId = 18), world(still), 0)
        val other = storm(id = 5, at = Geo.destination(quiet.destination, 90.0, 4.0), motion = null, radiusKm = 3.0)
        val route = scout(HillRoads(), ridgeAndHill).plan(Goal(cellId = 18), world(still, other), 0)
        assertTrue(other.gapKm(route.destination) > Config.HAZARD_MARGIN_KM)
    }

    @Test
    fun tunnelsAreNotViewpoints() = runTest {
        val summit = Geo.destination(Geo.destination(origin, 180.0, 14.0), 270.0, 4.0)
        val peak = relief(box) { p -> ridgeAndHill.elevationM(p) + 900 * exp(-(Geo.distanceKm(p, summit) / 1.5).let { it * it }) }
        val usual = Planner.intercept(still, user).point
        val roads = HillRoads { if (Geo.distanceKm(it, summit) < 2 || Geo.distanceKm(it, usual) < 0.1) 20.0 else 25.0 }
        val route = scout(roads, peak).plan(Goal(cellId = 18), world(still), 0)
        assertTrue(roads.calls.any { Geo.distanceKm(it, summit) < 2 })
        assertTrue(checkNotNull(route.vista).chosen)
        assertTrue(Geo.distanceKm(route.destination, summit) >= 2)
    }

    @Test
    fun withoutTerrainOrTableTheRouteIsTheUsualOne() = runTest {
        val usual = Planner.intercept(still, user).point
        val blind = Scout(HillRoads(), Ground { error("offline") }).plan(Goal(cellId = 18), world(still), 0)
        assertEquals(usual, blind.destination)
        assertNull(blind.vista)
        val slow = Scout(HillRoads(), Ground { delay(60_000); ridgeAndHill }).plan(Goal(cellId = 18), world(still), 0)
        assertEquals(usual, slow.destination)
        val noTable = scout(HillRoads().apply { down = true }, ridgeAndHill).plan(Goal(cellId = 18), world(still), 0)
        assertEquals(usual, noTable.destination)
        assertNotNull(noTable.vista)
    }

    @Test
    fun movingCellsAreWatchedFromTheirFlank() {
        val cell = storm(motion = Motion(40.0, 90.0))
        val spot = Planner.intercept(cell, user)
        val stand = checkNotNull(spot.stand)
        assertTrue(stand.holds(spot.point))
        val spots = stand.blocks().flatten()
        assertTrue(stand.blocks().size <= 90)
        assertTrue(spots.all { stand.holds(it) })
        val axis = cell.centerAt(30 * MINUTE)
        assertTrue(spots.all { abs(north(it) - north(axis)) >= stand.offsetKm - 0.1 })
        assertFalse(stand.holds(axis))
        assertFalse(stand.holds(Geo.destination(axis, 0.0, 12.0)))
    }

    @Test
    fun speechExplainsTheViewpoint() {
        val here = Route("test", 10.0, 20.0, listOf(origin, user), user)
        val hill = here.copy(vista = Vista(612.0, 50.0, 1.0, chosen = true))
        assertTrue(Briefing.change(still, still, here, hill, danger = false, arrived = false).speech.endsWith("Ti porto in un punto con la vista più aperta."))
        assertFalse(Briefing.change(still, still, hill, hill, danger = false, arrived = false).speech.contains("vista"))
        assertEquals("Punto scelto per la vista, a 610 m di quota: libera verso la cella.", Format.vista(checkNotNull(hill.vista)))
    }
}
