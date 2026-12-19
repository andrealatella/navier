package com.navier.app.source

import com.navier.app.core.Config
import com.navier.app.core.SourceId
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

@Serializable
data class OutlookReading(val level: Int = 0, val zones: List<String> = emptyList(), val summary: String = "")

class OutlookMap(val day: LocalDate, val url: String, val image: ByteArray, val reading: OutlookReading? = null) {
    fun with(reading: OutlookReading) = OutlookMap(day, url, image, reading)
}

object PretempParser {
    private val MAP = Regex("""<img[^>]+src=["']([^"']+/(\d{2})_(\d{2})_(\d{4})\.(?:png|jpe?g|webp))["']""", RegexOption.IGNORE_CASE)

    fun newest(html: String): Pair<LocalDate, String>? = MAP.findAll(html).mapNotNull { match ->
        val (url, day, month, year) = match.destructured
        runCatching { LocalDate.of(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()?.let { it to absolute(url) }
    }.maxByOrNull { it.first }

    private fun absolute(url: String) = when {
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> "${OutlookSource.HOME}$url"
        else -> url.replaceFirst("http://", "https://")
    }
}

class OutlookSource(
    private val health: HealthBoard,
    private val wakeup: Wakeup,
    private val onMap: suspend (OutlookMap) -> Unit,
) {
    suspend fun run() {
        var checked = 0L
        var shown: String? = null
        while (true) {
            if (System.currentTimeMillis() - checked >= Config.OUTLOOK_REFRESH_MS) {
                try {
                    val (day, url) = PretempParser.newest(Net.text(HOME)) ?: error("mappa non trovata")
                    if (url != shown) {
                        onMap(OutlookMap(day, url, Net.bytes(url)))
                        shown = url
                    }
                    checked = System.currentTimeMillis()
                    val today = LocalDate.now(ZoneId.of("Europe/Rome"))
                    health.ok(SourceId.OUTLOOK, if (day < today) "Ultima mappa del ${day.dayOfMonth}/${day.monthValue}" else "")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    health.degraded(SourceId.OUTLOOK, e)
                }
            }
            wakeup.pause(Config.OUTLOOK_RETRY_MS)
        }
    }

    companion object {
        const val HOME = "https://www.pretemp.it"
        const val ESTOFEX = "https://www.estofex.org"
    }
}
