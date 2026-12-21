package com.navier.app

import com.navier.app.copilot.Budget
import com.navier.app.copilot.Snapshot
import com.navier.app.core.Alert
import com.navier.app.core.Cell
import com.navier.app.core.ChatKind
import com.navier.app.core.ChatMessage
import com.navier.app.core.ChatRole
import com.navier.app.core.Config
import com.navier.app.core.HydroLevel
import com.navier.app.core.LonLat
import com.navier.app.core.Motion
import com.navier.app.core.Strike
import com.navier.app.core.Trend
import com.navier.app.core.UserPosition
import com.navier.app.core.World
import com.navier.app.route.Planner
import com.navier.app.session.ChatEvent
import com.navier.app.session.ReportBuilder
import com.navier.app.session.SessionEvent
import com.navier.app.session.StrikesEvent
import com.navier.app.session.WorldEvent
import com.navier.app.source.BulletinParser
import com.navier.app.source.MeteoMath
import com.navier.app.source.Net
import com.navier.app.source.PretempParser
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServicesTest {
    private fun cell(id: Int, severity: Int = 82, motion: Motion? = Motion(35.0, 110.0), dbz: Double = 58.0, supercell: Boolean = false) = Cell(
        id = id, t = 0, outline = emptyList(), center = LonLat(8.62, 44.71), areaKm2 = 120.0, maxDbz = dbz,
        motion = motion, severity = severity, strikesPerMin = 41.0, trend = Trend.UP, supercell = supercell,
    )

    @Test
    fun interceptStaysOnTheUserSide() {
        val storm = cell(3, motion = Motion(40.0, 90.0))
        val north = Planner.intercept(storm, LonLat(8.62, 45.2))
        val south = Planner.intercept(storm, LonLat(8.62, 44.2))
        assertTrue(north.projected && north.point.lat > storm.center.lat)
        assertTrue(south.projected && south.point.lat < storm.center.lat)
        val still = Planner.intercept(cell(3, motion = null), null)
        assertFalse(still.projected)
        assertEquals(LonLat(8.62, 44.71), still.point)
    }

    @Test
    fun snapshotIsCompact() {
        val world = World(
            t = 1_783_957_320_000, cells = (1..11).map { cell(it, severity = it * 5) }, user = UserPosition(44.5, 8.62, 74.0, 315.0),
            radarAgeS = 140.0, lightningAgeS = 3.0, cape = 2100.0, hydroLevel = HydroLevel.ORANGE, targetId = 11,
        )
        val snapshot = Snapshot.build(world, null, 25.0)
        val cells = snapshot.getValue("cells").jsonArray.map { it.jsonObject }
        assertTrue(snapshot.toString().encodeToByteArray().size < 2048)
        assertEquals(listOf(55, 50, 45, 40, 35, 30), cells.map { it.getValue("severity").jsonPrimitive.int })
        assertEquals("N", cells.first().getValue("bearing").jsonPrimitive.content)
        assertEquals("E", cells.first().getValue("motion").jsonObject.getValue("verso").jsonPrimitive.content)
        assertEquals("arancione", snapshot.getValue("meteo_local").jsonObject.getValue("allerta_dpc").jsonPrimitive.content)
        val bare = Snapshot.build(World(cells = listOf(cell(1))), null, null)
        assertFalse("user" in bare || "target" in bare || "meteo_local" in bare)
        assertFalse("dist_km" in bare.getValue("cells").jsonArray.first().jsonObject)
    }

    @Test
    fun budgetRespectsLimitsAndBackoff() {
        var saved = "" to 0
        val budget = Budget({ saved }, { day, count -> saved = day to count })
        val noon = Instant.parse("2026-07-13T12:00:00Z").toEpochMilli()
        assertTrue(budget.proactiveReady(noon))
        budget.record(noon)
        assertEquals("2026-07-13" to 1, saved)
        assertFalse(budget.proactiveReady(noon + 20_000))
        assertTrue(budget.proactiveReady(noon + Config.COPILOT_INTERVAL_MS))
        budget.rest(noon, 60_000)
        assertFalse(budget.allows(noon + 30_000))
        assertTrue(budget.allows(noon + 61_000))
        budget.rest(noon, null)
        assertFalse(budget.allows(noon + 299_000))
        assertTrue(budget.allows(noon + 301_000))
        saved = "2026-07-13" to Config.COPILOT_DAILY_LIMIT
        assertFalse(budget.allows(noon))
        assertTrue(budget.allows(Instant.parse("2026-07-14T09:00:00Z").toEpochMilli()))
    }

    @Test
    fun budgetCountsBackToBackCallsBeforeAsyncPersist() {
        val writes = ArrayList<Pair<String, Int>>()
        val budget = Budget({ "" to 0 }, { day, count -> writes += day to count })
        val noon = Instant.parse("2026-07-13T12:00:00Z").toEpochMilli()
        budget.record(noon)
        budget.record(noon + 100)
        assertEquals(2, budget.used(noon + 200))
        assertEquals(listOf("2026-07-13" to 1, "2026-07-13" to 2), writes)
    }

    @Test
    fun reportSummarisesTheSession() {
        fun alert(id: String, rule: String, priority: Int) = Alert(id, rule, priority, "t", "m", "s")
        val events = listOf<SessionEvent>(
            WorldEvent(0, World(cells = listOf(cell(1, 60, dbz = 52.0), cell(2, 40, dbz = 47.0)), user = UserPosition(45.0, 9.0), alerts = listOf(alert("a1", "HAIL_RISK", 2)))),
            StrikesEvent(30_000, listOf(Strike(30_000, 45.02, 9.0))),
            WorldEvent(60_000, World(cells = listOf(cell(1, 85, dbz = 61.0, supercell = true)), user = UserPosition(45.0, 9.02), alerts = listOf(alert("a1", "HAIL_RISK", 2), alert("a2", "LIGHTNING_NEAR", 1)))),
            ChatEvent(61_000, ChatMessage(1, ChatRole.ASSISTANT, ChatKind.CHAT, "ok")),
        ).map { Net.json.decodeFromString(SessionEvent.serializer(), Net.json.encodeToString(SessionEvent.serializer(), it)) }
        val report = ReportBuilder.build("session_x", events.asSequence())
        assertEquals(61, report.durationS)
        assertEquals(2, report.cellsSeen)
        assertEquals(2, report.peakCells)
        assertEquals(61.0, report.maxDbz, 0.0)
        assertEquals(1, report.maxDbzCell)
        assertEquals(listOf(1), report.supercells)
        assertEquals(1, report.strikes)
        assertEquals(1, report.copilotReplies)
        assertEquals(1.57, report.distanceKm, 0.1)
        assertEquals(2.2, report.nearestStrikeKm ?: 0.0, 0.1)
        assertEquals(listOf(1, 2).size, report.alerts.size)
    }

    @Test
    fun pretempPicksTheNewestMap() {
        val html = """<img alt="a" src="https://www.pretemp.it/rails/active_storage/blobs/redirect/x/18_12_2026.png">
            <img class="map" alt="b" src="/rails/active_storage/blobs/redirect/y/19_12_2026.jpg"><img src="/logo.png">"""
        val (day, url) = checkNotNull(PretempParser.newest(html))
        assertEquals(LocalDate.of(2026, 12, 19), day)
        assertEquals("https://www.pretemp.it/rails/active_storage/blobs/redirect/y/19_12_2026.jpg", url)
        assertEquals(null, PretempParser.newest("<html></html>"))
    }

    @Test
    fun bulletinDecodesTopology() {
        val topology = """{"type":"Topology","transform":{"scale":[0.1,0.1],"translate":[9.0,45.0]},
            "arcs":[[[0,0],[10,0],[0,10]],[[10,10],[-10,0],[0,-10]]],
            "objects":{"x":{"type":"GeometryCollection","geometries":[{"type":"Polygon","arcs":[[0,1]],
            "properties":{"Nome zona":"Zona A","Rappresentata nella mappa":"MODERATA CRITICITA' / ALLERTA ARANCIONE",
            "Per rischio idraulico":"ASSENZA","Per rischio idrogeologico":"ORDINARIA / ALLERTA GIALLA"}}]}}}"""
        val bulletin = BulletinParser.parse("p", topology)
        assertEquals(HydroLevel.ORANGE, bulletin.zones.single().shown)
        assertEquals(HydroLevel.YELLOW, bulletin.hydroAt(LonLat(9.5, 45.5)))
        assertEquals(null, bulletin.hydroAt(LonLat(11.0, 45.5)))
    }

    @Test
    fun windMathMatchesReference() {
        assertEquals(20.0, MeteoMath.shear(20.0, 270.0, 0.0, 0.0), 1e-9)
        assertEquals(30.0, MeteoMath.shear(20.0, 270.0, 10.0, 90.0), 1e-9)
        assertEquals(0.0, MeteoMath.shear(null, 270.0, 10.0, 90.0), 0.0)
        val flow = checkNotNull(MeteoMath.meanFlow(10.0, 270.0, 20.0, 270.0))
        assertEquals(15.0, flow.speedMs, 1e-9)
        assertEquals(90.0, flow.bearingDeg, 1e-9)
        val wind = checkNotNull(MeteoMath.surfaceWind(6.0, 135.0))
        assertEquals(6.0, wind.speedMs, 1e-9)
        assertEquals(315.0, wind.bearingDeg, 1e-9)
        assertEquals(null, MeteoMath.surfaceWind(null, 135.0))
    }
}
