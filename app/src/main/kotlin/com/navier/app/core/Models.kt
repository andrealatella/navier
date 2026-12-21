package com.navier.app.core

import com.navier.app.geo.Geo
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

@Serializable
data class LonLat(val lon: Double, val lat: Double)

@Serializable
data class Strike(val t: Long, val lat: Double, val lon: Double)

@Serializable
enum class PositionSource { GPS, MANUAL }

@Serializable
data class UserPosition(
    val lat: Double,
    val lon: Double,
    val speedKmh: Double? = null,
    val headingDeg: Double? = null,
    val source: PositionSource = PositionSource.MANUAL,
    val t: Long = 0,
) {
    val point get() = LonLat(lon, lat)
}

@Serializable
data class Motion(val speedKmh: Double, val bearingDeg: Double)

@Serializable
enum class Trend { UP, STEADY, DOWN }

@Serializable
data class Cell(
    val id: Int,
    val t: Long,
    val outline: List<LonLat>,
    val center: LonLat,
    val areaKm2: Double,
    val maxDbz: Double,
    val motion: Motion? = null,
    val severity: Int = 0,
    val strikesPerMin: Double = 0.0,
    val cape: Double? = null,
    val poh: Double? = null,
    val sriMmh: Double? = null,
    val deviationDeg: Double? = null,
    val inflowSide: Int? = null,
    val trend: Trend = Trend.STEADY,
    val etaMin: Double? = null,
    val jump: Boolean = false,
    val supercell: Boolean = false,
    val history: List<Int> = emptyList(),
) {
    val moving get() = motion != null && motion.speedKmh >= Config.CELL_STEADY_KMH

    val preferredFlank: Int?
        get() = when {
            !moving -> null
            supercell && deviationDeg != null && deviationDeg != 0.0 -> if (deviationDeg > 0) 1 else -1
            else -> inflowSide
        }

    private val radiusKm get() = sqrt(areaKm2 / PI)

    fun alongKm(p: LonLat): Double {
        val bearing = Geo.rad(motion?.bearingDeg ?: 0.0)
        val east = (p.lon - center.lon) * cos(Geo.rad(center.lat))
        val north = p.lat - center.lat
        return (sin(bearing) * east + cos(bearing) * north) * Geo.KM_PER_DEG
    }

    fun lateralKm(p: LonLat): Double {
        val bearing = Geo.rad(motion?.bearingDeg ?: 0.0)
        val east = (p.lon - center.lon) * cos(Geo.rad(center.lat))
        val north = p.lat - center.lat
        return (sin(bearing) * north - cos(bearing) * east) * Geo.KM_PER_DEG
    }

    fun edgeKm(p: LonLat): Double = if (outline.size > 2) Geo.distanceToRingKm(p, outline) else Double.MAX_VALUE

    fun gapKm(p: LonLat): Double =
        if (outline.size > 2) Geo.distanceToRingKm(p, outline) else (Geo.distanceKm(center, p) - radiusKm).coerceAtLeast(0.0)

    fun reachKm(bearing: Double): Double =
        if (outline.size < 3) radiusKm
        else outline.maxOf { Geo.distanceKm(center, it) * cos(Geo.rad(Geo.bearing(center, it) - bearing)) }.coerceAtLeast(0.0)

    fun driftKm(at: Long): Double = if (motion == null || !moving) 0.0 else motion.speedKmh * (at - t).coerceAtLeast(0) / 3_600_000.0

    fun centerAt(at: Long): LonLat = if (motion == null) center else Geo.destination(center, motion.bearingDeg, driftKm(at))

    fun cone(horizonMin: Int): List<LonLat> {
        val m = motion ?: return emptyList()
        if (m.speedKmh < 1.0) return emptyList()
        val half = if (horizonMin <= 30) Config.CONE_HALF_30_DEG else Config.CONE_HALF_60_DEG
        val radius = m.speedKmh * horizonMin / 60.0 * Config.CONE_SPEED_MARGIN + Config.CONE_RADIAL_PAD_KM
        val ring = ArrayList<LonLat>(11)
        ring += center
        for (k in 0..8) ring += Geo.destination(center, m.bearingDeg - half + 2 * half * k / 8, radius)
        ring += center
        return ring
    }

    fun reaches(point: LonLat): Boolean {
        val m = motion ?: return false
        if (!moving) return false
        if (Geo.inRing(point, cone(60)) || Geo.inRing(point, cone(30))) return true
        val ahead = alongKm(point)
        if (ahead < 0.0 || ahead > reachKm(m.bearingDeg) + m.speedKmh) return false
        val lateral = lateralKm(point)
        val sideBearing = m.bearingDeg + if (lateral > 0.0) -90.0 else 90.0
        return abs(lateral) <= reachKm(sideBearing)
    }
}

@Serializable
data class Cluster(val id: Int, val center: LonLat, val count: Int, val rate: Double, val jump: Boolean = false)

@Serializable
data class Alert(
    val id: String,
    val rule: String,
    val priority: Int,
    val title: String,
    val message: String,
    val speech: String,
    val at: LonLat? = null,
    val created: Long = 0,
)

@Serializable
enum class HydroLevel(val label: String) { GREEN("verde"), YELLOW("giallo"), ORANGE("arancione"), RED("rosso") }

@Serializable
data class World(
    val t: Long = 0,
    val cells: List<Cell> = emptyList(),
    val clusters: List<Cluster> = emptyList(),
    val user: UserPosition? = null,
    val nearestStrikeKm: Double? = null,
    val radarAgeS: Double? = null,
    val lightningAgeS: Double? = null,
    val cape: Double? = null,
    val shearMs: Double? = null,
    val sriMmh: Double? = null,
    val hydroLevel: HydroLevel? = null,
    val targetId: Int? = null,
    val targetDrop: Double? = null,
    val alerts: List<Alert> = emptyList(),
    val radarAt: Long? = null,
) {
    fun cell(id: Int?) = if (id == null) null else cells.firstOrNull { it.id == id }
}

enum class SourceId(val label: String) {
    RADAR("Radar DPC"),
    RAINVIEWER("RainViewer"),
    PRODUCTS("Grandine e pioggia"),
    LIGHTNING("Fulmini"),
    METEO("CAPE e shear"),
    BULLETIN("Allerte DPC"),
    OUTLOOK("PRETEMP"),
}

enum class HealthState { STARTING, OK, DEGRADED, OFF }

data class Health(val state: HealthState = HealthState.STARTING, val detail: String = "", val lastEvent: Long? = null)

data class Vista(val elevationM: Double, val hiddenM: Double, val open: Double, val chosen: Boolean = false)

data class Route(
    val provider: String,
    val distanceKm: Double,
    val durationMin: Double,
    val path: List<LonLat>,
    val destination: LonLat,
    val cellId: Int? = null,
    val intercept: Boolean = false,
    val note: String? = null,
    val crossedCells: List<Int> = emptyList(),
    val exposureMin: Double = 0.0,
    val exposureAt: Long? = null,
    val via: LonLat? = null,
    val meetAt: Long? = null,
    val vista: Vista? = null,
) {
    val exposed get() = exposureMin >= Config.HAZARD_MIN_MINUTES

    fun arrival(now: Long) = now + (durationMin * 60_000).toLong()

    fun late(now: Long) = meetAt != null && arrival(now) - meetAt > Config.INTERCEPT_LATE_MIN * 60_000
}

data class RouteState(val loading: Boolean = false, val route: Route? = null, val error: String? = null, val request: Int = 0)

@Serializable
enum class ChatRole { USER, ASSISTANT, SYSTEM }

@Serializable
enum class ChatKind { CHAT, VOICE, ALERT, PROACTIVE, SYSTEM }

@Serializable
enum class Urgency { INFO, CAUTION, WARNING }

@Serializable
data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val kind: ChatKind,
    val text: String,
    val urgency: Urgency = Urgency.INFO,
    val t: Long = 0,
)
