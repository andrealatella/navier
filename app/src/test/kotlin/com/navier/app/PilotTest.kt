package com.navier.app

import com.navier.app.core.Cell
import com.navier.app.core.LonLat
import com.navier.app.core.Motion
import com.navier.app.core.PositionSource
import com.navier.app.core.Route
import com.navier.app.core.UserPosition
import com.navier.app.core.World
import com.navier.app.geo.Geo
import com.navier.app.route.Briefing
import com.navier.app.route.Goal
import com.navier.app.route.Pilot
import com.navier.app.route.RouteDesk
import com.navier.app.route.Scout
import com.navier.app.route.Steering
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PilotTest {
    private val origin = LonLat(10.0, 45.0)

    private inner class Drive(private val test: TestScope) {
        val roads = StraightRoads()
        val sent = ArrayList<Route>()
        val spoken = ArrayList<String>()
        var automatic = true
        var canSend = true
        var user = Geo.destination(origin, 0.0, 50.0)
        val world = MutableStateFlow(World())
        private val scout = Scout(roads)
        val now get() = test.testScheduler.currentTime
        val desk = RouteDesk(test.backgroundScope, scout, { world.value }, { now })
        val pilot = Pilot(
            test.backgroundScope, desk, scout, world, { now }, { canSend }, { automatic }, { sent += it },
            { text, _ ->
                spoken += text
                delay(4_000)
            },
            StandardTestDispatcher(test.testScheduler),
        )

        fun move(to: LonLat) {
            user = to
            world.value = world.value.copy(user = position())
            test.runCurrent()
        }

        fun position() = UserPosition(user.lat, user.lon, source = PositionSource.GPS, t = now)

        fun radar(vararg cells: Cell) {
            world.value = World(t = now, cells = cells.map { it.copy(t = now) }, user = position(), radarAt = now + 1)
            test.runCurrent()
        }

        fun begin(goal: Goal, vararg cells: Cell) {
            pilot.start()
            radar(*cells)
            desk.aim(goal)
            test.runCurrent()
            pilot.depart(checkNotNull(desk.state.value.route))
            test.runCurrent()
        }

        fun pass(minutes: Int) {
            test.advanceTimeBy(minutes * MINUTE)
            test.runCurrent()
        }

        val proposal get() = pilot.escort.value?.proposal
    }

    private fun route(to: LonLat, minutes: Double = 30.0, exposure: Double = 0.0) =
        Route("test", 10.0, minutes, listOf(origin, to), to, exposureMin = exposure, crossedCells = if (exposure > 1) listOf(18) else emptyList())

    @Test
    fun rulesForChangingDestination() {
        val old = route(origin)
        val near = route(Geo.destination(origin, 90.0, 2.5))
        val far = route(Geo.destination(origin, 90.0, 3.5))
        val change = Steering.Verdict.Change(false)
        fun judge(current: Route, next: Route, minutes: Int = 20, arrived: Boolean = false) = Steering.judge(minutes * MINUTE, 0, current, next, arrived)
        assertEquals(change, judge(old, far))
        assertEquals(Steering.Verdict.Keep, judge(old, near))
        assertEquals(Steering.Verdict.Wait(10 * MINUTE), judge(old, far, minutes = 6))
        assertEquals(Steering.Verdict.Keep, judge(old.copy(durationMin = 4.0), far))
        assertEquals(change, judge(old.copy(durationMin = 0.5), far, arrived = true))
        assertEquals(Steering.Verdict.Keep, judge(old, far.copy(exposureMin = 5.0)))
        val exposed = route(origin, 4.0, 8.0)
        assertEquals(Steering.Verdict.Change(true), judge(exposed, near, minutes = 1))
        assertEquals(Steering.Verdict.Change(true), judge(exposed.copy(exposureAt = 15 * MINUTE), near, minutes = 1))
        assertEquals(Steering.Verdict.Wait(10 * MINUTE), judge(exposed.copy(exposureAt = 50 * MINUTE), near, minutes = 1))
        assertEquals(Steering.Verdict.Wait(4 * MINUTE), judge(exposed.copy(exposureAt = 24 * MINUTE), near, minutes = 1))
        assertEquals(Steering.Verdict.Change(true), judge(exposed.copy(exposureAt = 50 * MINUTE), near, minutes = 10))
        assertEquals(Steering.Verdict.Trapped, judge(exposed, near.copy(exposureMin = 7.0)))
        assertEquals(Steering.Verdict.Wait(30 * MINUTE), judge(exposed.copy(exposureAt = 50 * MINUTE), near.copy(exposureMin = 7.0)))
    }

    @Test
    fun speechSaysWhatChanged() {
        val before = storm(motion = Motion(40.0, 45.0))
        fun speech(after: Cell, extra: Double) = Briefing.change(before, after, route(origin, 20.0), route(origin, 20.0 + extra), danger = false, arrived = false).speech
        assertEquals("La cella 18 ha girato a est, nuovo percorso, 4 minuti in più.", speech(storm(motion = Motion(40.0, 90.0)), 4.0))
        assertEquals("La cella 18 ha accelerato, nuovo percorso, 1 minuto in meno.", speech(storm(motion = Motion(60.0, 50.0)), -1.0))
        assertEquals("La cella 18 prosegue verso nord est, nuovo percorso, stesso tempo.", speech(storm(motion = Motion(40.0, 45.0)), 0.2))
        assertTrue(speech(storm(motion = Motion(60.0, 50.0)), -87.0).endsWith("1 ora e 27 minuti in meno."))
        assertTrue(speech(storm(motion = Motion(60.0, 50.0)), 120.0).endsWith("2 ore in più."))
        val late = Briefing.change(before, before, route(origin, 20.0), route(origin, 40.0), danger = false, arrived = false, late = true)
        assertTrue(late.speech.endsWith("20 minuti in più. Arriveresti dopo la cella."))
        val danger = Briefing.change(before, before, route(origin, 20.0, 5.0), route(origin, 26.0), danger = true, arrived = false)
        assertEquals("Attenzione, la strada passa nella cella 18. Nuovo percorso per evitarlo, 6 minuti in più.", danger.speech)
    }

    @Test
    fun turningCellMovesMapsOnceAfterTheCountdown() = runTest {
        val drive = Drive(this)
        drive.begin(Goal(cellId = 18), storm())
        drive.pass(5)
        drive.radar(storm(at = storm().centerAt(5 * MINUTE)))
        assertNull(drive.proposal)
        drive.pass(6)
        drive.radar(storm(at = storm().centerAt(11 * MINUTE), motion = Motion(40.0, 45.0)))
        val offered = checkNotNull(drive.proposal)
        assertTrue(offered.auto)
        assertNull(offered.deadline)
        assertEquals(1, drive.spoken.size)
        advanceTimeBy(4_001)
        assertNotNull(drive.proposal?.deadline)
        advanceTimeBy(9_900)
        assertTrue(drive.sent.isEmpty())
        advanceTimeBy(200)
        assertEquals(1, drive.sent.size)
        assertNull(drive.proposal)
        assertEquals(drive.sent.single().destination, drive.pilot.escort.value?.route?.destination)
        drive.pass(2)
        drive.radar(storm(at = storm().centerAt(14 * MINUTE), motion = Motion(40.0, 0.0)))
        advanceTimeBy(30_000)
        assertEquals(1, drive.sent.size)
    }

    @Test
    fun earlyChangeWaitsForTheInterval() = runTest {
        val drive = Drive(this)
        drive.begin(Goal(cellId = 18), storm())
        drive.pass(4)
        drive.radar(storm(motion = Motion(40.0, 30.0)))
        assertNull(drive.proposal)
        drive.pass(5)
        assertNull(drive.proposal)
        drive.move(drive.user)
        drive.pass(1)
        assertNotNull(drive.proposal)
    }

    @Test
    fun cancelKeepsMapsWhereItIs() = runTest {
        val drive = Drive(this)
        drive.begin(Goal(cellId = 18), storm())
        drive.pass(11)
        drive.radar(storm(motion = Motion(40.0, 30.0)))
        advanceTimeBy(8_000)
        drive.pilot.refuse()
        drive.pass(1)
        assertNull(drive.proposal)
        assertTrue(drive.sent.isEmpty())
        drive.pass(4)
        drive.radar(storm(motion = Motion(40.0, 30.0)))
        assertNull(drive.proposal)
    }

    @Test
    fun manualModeWaitsForTheTap() = runTest {
        val drive = Drive(this).apply { automatic = false }
        drive.begin(Goal(cellId = 18), storm())
        drive.pass(11)
        drive.radar(storm(motion = Motion(40.0, 30.0)))
        drive.pass(4)
        assertTrue(drive.sent.isEmpty())
        assertEquals(false, drive.proposal?.auto)
        assertTrue(drive.spoken.single().endsWith("Tocca per confermare."))
        drive.radar(storm(motion = Motion(40.0, 30.0)))
        assertEquals(1, drive.spoken.size)
        drive.pilot.accept()
        runCurrent()
        assertEquals(1, drive.sent.size)
    }

    @Test
    fun withoutOverlayTheChangeNeedsATap() = runTest {
        val drive = Drive(this).apply { canSend = false }
        drive.begin(Goal(cellId = 18), storm())
        drive.pass(11)
        drive.radar(storm(motion = Motion(40.0, 30.0)))
        drive.pass(1)
        assertTrue(drive.sent.isEmpty())
        assertEquals(false, drive.proposal?.auto)
    }

    @Test
    fun dangerOverridesTheIntervalAndAddsAStop() = runTest {
        val drive = Drive(this)
        drive.user = Geo.destination(origin, 0.0, 27.0)
        val target = Geo.destination(origin, 180.0, 40.0)
        drive.begin(Goal(point = target), storm(at = Geo.destination(origin, 270.0, 80.0), motion = null))
        assertNull(drive.desk.state.value.route?.via)
        drive.pass(2)
        drive.radar(storm(motion = null))
        val offered = checkNotNull(drive.proposal)
        assertTrue(offered.danger)
        assertTrue(drive.spoken.single().startsWith("Attenzione, la strada passa nella cella 18."))
        advanceTimeBy(15_000)
        assertNotNull(drive.sent.single().via)
        assertEquals(target, drive.sent.single().destination)
    }

    @Test
    fun distantDangerWaitsForTheInterval() = runTest {
        val drive = Drive(this)
        drive.user = Geo.destination(origin, 0.0, 52.0)
        drive.begin(Goal(point = Geo.destination(origin, 180.0, 40.0)), storm(at = Geo.destination(origin, 270.0, 80.0), motion = null))
        drive.pass(2)
        drive.radar(storm(motion = null))
        assertNull(drive.proposal)
        drive.pass(7)
        drive.move(drive.user)
        assertTrue(drive.sent.isEmpty())
        drive.pass(2)
        assertTrue(drive.sent.single().via != null)
    }

    @Test
    fun stopIsDroppedBeforeMapsReachesIt() = runTest {
        val drive = Drive(this)
        val target = Geo.destination(origin, 180.0, 40.0)
        drive.begin(Goal(point = target), storm(motion = null))
        val via = checkNotNull(drive.pilot.escort.value?.route?.via)
        drive.move(Geo.destination(via, 0.0, 4.0))
        assertTrue(drive.sent.isEmpty())
        drive.move(Geo.destination(via, 0.0, 1.2))
        assertNull(drive.sent.single().via)
        assertEquals(target, drive.sent.single().destination)
        assertNull(drive.pilot.escort.value?.route?.via)
        drive.move(Geo.destination(via, 0.0, 0.5))
        assertEquals(1, drive.sent.size)
    }

    @Test
    fun noSafeRoadIsSpokenNotDriven() = runTest {
        val drive = Drive(this)
        drive.user = Geo.destination(origin, 0.0, 30.0)
        val target = Geo.destination(origin, 0.0, 10.0)
        drive.begin(Goal(point = target), storm(at = Geo.destination(origin, 270.0, 150.0), motion = null))
        drive.pass(1)
        drive.radar(storm(at = target, motion = null))
        drive.pass(1)
        assertNull(drive.proposal)
        assertTrue(drive.sent.isEmpty())
        assertTrue(drive.spoken.single().contains("non trovo un giro sicuro"))
    }

    @Test
    fun lostCellIsAnnouncedOnce() = runTest {
        val drive = Drive(this)
        drive.begin(Goal(cellId = 18), storm())
        repeat(5) {
            drive.pass(5)
            drive.radar()
        }
        drive.pass(1)
        assertEquals(listOf("La cella 18 non è più sul radar. Maps resta sulla meta attuale."), drive.spoken)
        assertTrue(drive.sent.isEmpty())
    }

    @Test
    fun offlineRoutingRetriesAndStopsWithTheChase() = runTest {
        val drive = Drive(this)
        drive.begin(Goal(cellId = 18), storm())
        drive.pass(11)
        drive.roads.down = true
        drive.radar(storm(motion = Motion(40.0, 30.0)))
        assertNull(drive.proposal)
        drive.roads.down = false
        advanceTimeBy(31_000)
        assertNotNull(drive.proposal)
        drive.pilot.release()
        advanceTimeBy(30_000)
        assertTrue(drive.sent.isEmpty())
        assertNull(drive.pilot.escort.value)
    }

    @Test
    fun routeFollowsEveryRadarBeforeDeparture() = runTest {
        val drive = Drive(this)
        drive.pilot.start()
        drive.radar(storm())
        drive.desk.aim(Goal(cellId = 18))
        runCurrent()
        val first = checkNotNull(drive.desk.state.value.route)
        val request = drive.desk.state.value.request
        drive.pass(5)
        drive.radar(storm(motion = Motion(40.0, 30.0)))
        val second = checkNotNull(drive.desk.state.value.route)
        assertTrue(Geo.distanceKm(first.destination, second.destination) > 3)
        assertEquals(request, drive.desk.state.value.request)
        assertFalse(drive.desk.state.value.loading)
        assertTrue(drive.spoken.isEmpty())
    }
}
