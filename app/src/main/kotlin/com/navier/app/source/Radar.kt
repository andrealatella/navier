package com.navier.app.source

import com.navier.app.core.Config
import com.navier.app.core.SourceId
import com.navier.app.core.Workers
import com.navier.app.engine.EchoGrid
import com.navier.app.engine.ProductGrid
import com.navier.app.engine.RadarFrame
import com.navier.app.engine.RadarShader
import com.navier.app.engine.RadarWarp
import com.navier.app.geo.GeoTiff
import com.navier.app.geo.Raster
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

object DpcApi {
    @Serializable
    private data class Latest(val lastProducts: List<Product> = emptyList())

    @Serializable
    private data class Product(val time: Long)

    @Serializable
    private data class Download(val key: String = "", val url: String? = null)

    class File(val key: String, val url: String, val t: Long)

    suspend fun latest(product: String): Long? =
        Net.json.decodeFromString<Latest>(Net.text("${Config.DPC_API}/findLastProductByType?type=$product"))
            .lastProducts.firstOrNull()?.time

    suspend fun locate(product: String, t: Long): File? {
        val body = """{"productType":"$product","productDate":$t}"""
        val download = Net.json.decodeFromString<Download>(Net.post("${Config.DPC_API}/downloadProduct", body))
        val url = download.url ?: return null
        return File(download.key, url, timeOf(download.key) ?: t)
    }

    private fun timeOf(key: String): Long? = try {
        SimpleDateFormat("dd-MM-yyyy-HH-mm", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse(key.substringAfterLast('/').removeSuffix(".tif"))?.time
    } catch (_: ParseException) {
        null
    }
}

class DpcRadarSource(
    private val health: HealthBoard,
    private val wakeup: Wakeup,
    private val history: () -> Int,
    private val pollMs: Long = Config.RADAR_POLL_MS,
    private val probe: suspend () -> Long? = { DpcApi.latest("VMI") },
    private val onFrame: suspend (RadarFrame) -> Unit,
    private val onEcho: suspend (Long, EchoGrid, Boolean) -> Unit,
) {
    private val known = HashSet<Long>()
    private var warp: RadarWarp? = null
    private val downloads = Semaphore(4)

    suspend fun run() {
        var primed = false
        while (true) {
            try {
                if (!primed) {
                    backfill()
                    primed = true
                } else {
                    val latest = probe()
                    if (latest != null && latest !in known) {
                        fetch(latest)?.let { (t, echo) -> onEcho(t, echo, true) }
                    }
                }
                health.ok(SourceId.RADAR)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                health.degraded(SourceId.RADAR, e)
            }
            wakeup.pause(pollMs)
        }
    }

    private suspend fun backfill() = coroutineScope {
        val latest = probe() ?: error("nessun prodotto")
        val failure = AtomicReference<Exception>()
        val jobs = (0 until history()).map { latest - it * Config.RADAR_SLOT_MS }.map { slot ->
            async {
                downloads.withPermit {
                    try {
                        fetch(slot)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure.set(e)
                        null
                    }
                }
            }
        }
        var held: Pair<Long, EchoGrid>? = null
        for (job in jobs.asReversed()) {
            val next = job.await() ?: continue
            held?.let { (t, echo) -> onEcho(t, echo, false) }
            held = next
        }
        val (t, echo) = held ?: throw failure.get() ?: IllegalStateException("nessuna immagine")
        onEcho(t, echo, true)
    }

    private suspend fun fetch(slot: Long): Pair<Long, EchoGrid>? {
        val file = DpcApi.locate("VMI", slot) ?: return null
        synchronized(known) { if (!known.add(file.t)) return null }
        return try {
            val bytes = Net.bytes(file.url)
            withContext(Workers.heavy) {
                val raster = GeoTiff.decode(bytes)
                val echo = warpFor(raster).warp(raster)
                onFrame(RadarShader.render(file.t, echo))
                file.t to echo
            }
        } catch (e: Throwable) {
            synchronized(known) { known.remove(file.t) }
            throw e
        }
    }

    private fun warpFor(raster: Raster): RadarWarp = synchronized(this) {
        warp?.takeIf { it.matches(raster) } ?: RadarWarp.of(raster).also { warp = it }
    }
}

class DpcProductsSource(
    private val health: HealthBoard,
    private val wakeup: Wakeup,
    private val needsHail: () -> Boolean,
    private val needsRain: () -> Boolean,
    private val pollMs: Long = Config.RADAR_POLL_MS,
    private val probe: suspend (String) -> Long? = DpcApi::latest,
    private val onHail: suspend (ProductGrid) -> Unit,
    private val onRain: suspend (ProductGrid) -> Unit,
) {
    private val last = HashMap<String, Long>()

    suspend fun run() {
        while (true) {
            try {
                if (needsHail()) fetch("POH")?.let { onHail(it) }
                if (needsRain()) fetch("SRI")?.let { onRain(it) }
                health.ok(SourceId.PRODUCTS, if (last.isEmpty()) "In attesa di celle o posizione" else "")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                health.degraded(SourceId.PRODUCTS, e)
            }
            wakeup.pause(pollMs)
        }
    }

    private suspend fun fetch(product: String): ProductGrid? {
        val latest = probe(product) ?: return null
        if (last[product] == latest) return null
        val file = DpcApi.locate(product, latest) ?: return null
        val bytes = Net.bytes(file.url)
        val grid = withContext(Workers.heavy) { ProductGrid(GeoTiff.decode(bytes), file.t) }
        last[product] = latest
        return grid
    }
}

class TileFrame(val t: Long, val template: String)

class RainViewerSource(
    private val health: HealthBoard,
    private val wakeup: Wakeup,
    private val history: () -> Int,
    private val onFrames: suspend (List<TileFrame>) -> Unit,
) {
    @Serializable
    private data class Maps(val host: String = "", val radar: RadarMaps = RadarMaps())

    @Serializable
    private data class RadarMaps(val past: List<Past> = emptyList())

    @Serializable
    private data class Past(val time: Long, val path: String)

    suspend fun run() {
        while (true) {
            try {
                val maps = Net.json.decodeFromString<Maps>(Net.text(Config.RAINVIEWER_MAPS))
                val frames = maps.radar.past.takeLast(history()).map {
                    TileFrame(it.time * 1000, "${maps.host}${it.path}/512/{z}/{x}/{y}/2/1_1.png")
                }
                if (frames.isEmpty()) error("nessun frame")
                onFrames(frames)
                health.ok(SourceId.RAINVIEWER)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                health.degraded(SourceId.RAINVIEWER, e)
            }
            wakeup.pause(Config.RAINVIEWER_POLL_MS)
        }
    }
}
