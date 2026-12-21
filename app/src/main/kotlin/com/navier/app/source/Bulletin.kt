package com.navier.app.source

import com.navier.app.core.Config
import com.navier.app.core.HydroLevel
import com.navier.app.core.LonLat
import com.navier.app.core.SourceId
import com.navier.app.core.Workers
import com.navier.app.geo.Geo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

class AlertZone(
    val name: String,
    val shown: HydroLevel,
    val hydro: HydroLevel,
    val thunderstorms: HydroLevel,
    val polygons: List<List<List<LonLat>>>,
) {
    private val outer = polygons.mapNotNull { it.firstOrNull() }
    private val west = outer.minOfOrNull { ring -> ring.minOf { it.lon } } ?: 0.0
    private val east = outer.maxOfOrNull { ring -> ring.maxOf { it.lon } } ?: 0.0
    private val south = outer.minOfOrNull { ring -> ring.minOf { it.lat } } ?: 0.0
    private val north = outer.maxOfOrNull { ring -> ring.maxOf { it.lat } } ?: 0.0

    fun contains(p: LonLat) =
        p.lon in west..east && p.lat in south..north && outer.any { Geo.inRing(p, it) }
}

class Bulletin(val issued: String, val zones: List<AlertZone>) {
    val alerted = zones.filter { it.shown != HydroLevel.GREEN }

    fun hydroAt(p: LonLat): HydroLevel? = zones.firstOrNull { it.contains(p) }?.hydro
}

object BulletinParser {
    @Serializable
    private data class Topology(
        val arcs: List<List<List<Double>>>,
        val transform: Transform? = null,
        val objects: Map<String, Collection>,
    )

    @Serializable
    private data class Transform(val scale: List<Double>, val translate: List<Double>)

    @Serializable
    private data class Collection(val geometries: List<Geometry> = emptyList())

    @Serializable
    private data class Geometry(val type: String? = null, val arcs: JsonArray? = null, val properties: Properties = Properties())

    @Serializable
    private data class Properties(
        @SerialName("Nome zona") val name: String = "",
        @SerialName("Rappresentata nella mappa") val shown: String? = null,
        @SerialName("Per rischio idraulico") val hydraulic: String? = null,
        @SerialName("Per rischio idrogeologico") val hydrogeological: String? = null,
        @SerialName("Per rischio temporali") val thunderstorms: String? = null,
    )

    private val COMMIT = Regex("/commit/([0-9a-f]{40})")
    private val STAMP = Regex("topojson/(\\d{8}_\\d{4})_(?:today|tomorrow)\\.json")

    fun commitShas(atom: String): List<String> =
        COMMIT.findAll(atom).map { it.groupValues[1] }.distinct().toList()

    fun stamp(patch: String): String? =
        STAMP.findAll(patch).map { it.groupValues[1] }.maxOrNull()

    fun level(text: String?): HydroLevel {
        val t = text.orEmpty().uppercase()
        return when {
            "ROSSA" in t -> HydroLevel.RED
            "ARANCIONE" in t -> HydroLevel.ORANGE
            "GIALLA" in t -> HydroLevel.YELLOW
            else -> HydroLevel.GREEN
        }
    }

    fun parse(issued: String, text: String): Bulletin {
        val topology = Net.json.decodeFromString<Topology>(text)
        val arcs = topology.arcs.map { decodeArc(it, topology.transform) }
        val zones = topology.objects.values.flatMap { it.geometries }.mapNotNull { geometry ->
            val shape = geometry.arcs ?: return@mapNotNull null
            val polygons = when (geometry.type) {
                "Polygon" -> listOf(polygon(shape, arcs))
                "MultiPolygon" -> shape.map { polygon(it as JsonArray, arcs) }
                else -> return@mapNotNull null
            }
            val p = geometry.properties
            AlertZone(
                name = p.name,
                shown = level(p.shown),
                hydro = maxOf(level(p.hydraulic), level(p.hydrogeological)),
                thunderstorms = level(p.thunderstorms),
                polygons = polygons,
            )
        }
        require(zones.isNotEmpty()) { "bollettino vuoto" }
        return Bulletin(issued, zones)
    }

    private fun decodeArc(points: List<List<Double>>, transform: Transform?): List<LonLat> {
        if (transform == null) return points.map { LonLat(it[0], it[1]) }
        var x = 0.0
        var y = 0.0
        return points.map {
            x += it[0]
            y += it[1]
            LonLat(x * transform.scale[0] + transform.translate[0], y * transform.scale[1] + transform.translate[1])
        }
    }

    private fun polygon(rings: JsonArray, arcs: List<List<LonLat>>) = rings.map { ring(it, arcs) }

    private fun ring(indices: JsonElement, arcs: List<List<LonLat>>): List<LonLat> {
        val points = ArrayList<LonLat>()
        for (element in indices as JsonArray) {
            val index = element.jsonPrimitive.int
            val arc = if (index >= 0) arcs[index] else arcs[index.inv()].asReversed()
            points += if (points.isEmpty()) arc else arc.drop(1)
        }
        return points
    }
}

class BulletinSource(
    private val health: HealthBoard,
    private val wakeup: Wakeup,
    private val onBulletin: suspend (Bulletin) -> Unit,
) {
    private var current: String? = null

    suspend fun run() {
        var checked = 0L
        while (true) {
            if (System.currentTimeMillis() - checked >= Config.BULLETIN_REFRESH_MS) {
                try {
                    val issued = newest() ?: error("nessun bollettino")
                    if (issued != current) {
                        val text = Net.text("$RAW/files/topojson/${issued}_today.json")
                        onBulletin(withContext(Workers.heavy) { BulletinParser.parse(issued, text) })
                        current = issued
                    }
                    checked = System.currentTimeMillis()
                    health.ok(SourceId.BULLETIN)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    health.degraded(SourceId.BULLETIN, e)
                }
            }
            wakeup.pause(Config.BULLETIN_RETRY_MS)
        }
    }

    private suspend fun newest(): String? {
        val atom = Net.text("$WEB/commits/master/files/topojson.atom")
        val headers = mapOf("Range" to "bytes=0-${PATCH_HEAD_BYTES - 1}")
        for (sha in BulletinParser.commitShas(atom).take(MAX_COMMITS)) {
            val patch = Net.text("$WEB/commit/$sha.patch", headers = headers, maxBytes = PATCH_HEAD_BYTES)
            BulletinParser.stamp(patch)?.let { return it }
        }
        return null
    }

    private companion object {
        const val REPO = "pcm-dpc/DPC-Bollettini-Criticita-Idrogeologica-Idraulica"
        const val WEB = "https://github.com/$REPO"
        const val RAW = "https://raw.githubusercontent.com/$REPO/master"
        const val PATCH_HEAD_BYTES = 2_048
        const val MAX_COMMITS = 4
    }
}
