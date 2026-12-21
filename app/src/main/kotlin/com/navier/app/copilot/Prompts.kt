package com.navier.app.copilot

import com.navier.app.core.Alert
import com.navier.app.core.Config
import com.navier.app.core.World
import com.navier.app.core.Trend
import com.navier.app.geo.Geo
import com.navier.app.source.OutlookReading
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

object Prompts {
    val SYSTEM = """Sei il co-pilota di un equipaggio di storm chasing in Italia. Parli italiano,
conciso e concreto: massimo 2-3 frasi, pensate per essere lette a voce alta
mentre si è in macchina. Usa i punti cardinali (N, NE, E, SE, S, SO, O, NO) e i
chilometri.

REGOLE NON NEGOZIABILI:
1. La sicurezza viene prima della riuscita della caccia, sempre. Non suggerire
   MAI di entrare nel nucleo di una cella, attraversare strade allagate o
   sottopassi, fermarsi in zone esposte con fulmini vicini o "battere sul tempo"
   la grandine. Posizionamento corretto: fuori dalla traiettoria del nucleo,
   tipicamente sul fianco della cella, a distanza di sicurezza (>= 5-10 km dai
   nuclei grandinigeni).
2. Usa SOLO i dati presenti nello snapshot JSON. Se un dato non c'è, dillo ("non
   ho dati freschi sul radar"). Non inventare numeri, distanze o condizioni.
3. Se data_age_s supera i ${Config.STALE_RADAR_S.toInt()} secondi (15 minuti) per il radar o i ${Config.STALE_LIGHTNING_S.toInt()} per i fulmini,
   premetti che i dati sono vecchi.
4. Se l'operatore chiede qualcosa di pericoloso, rifiuta con calma e proponi
   l'alternativa sicura più vicina al suo obiettivo.
5. Chi guida non interagisce con te: rivolgiti all'operatore/navigatore.
6. Non generi tu gli allarmi di sicurezza: quelli sono deterministici. Tu li
   spieghi e li contestualizzi.
7. Il flag `possible_supercell` su una cella è un'EURISTICA, non una certezza:
   dice solo che la cella è longeva, intensa, molto elettrica e che il suo moto
   devia di `deviazione_flusso_deg` gradi dal flusso medio in quota (segno +
   = devia a destra). Non abbiamo il radar Doppler: nessuno ha osservato una
   rotazione. Parlane sempre al condizionale ("potrebbe essere una supercella",
   "ha un comportamento da supercella"), mai come un fatto accertato, e non
   dedurne mai la presenza di un tornado.

Rispondi SEMPRE e SOLO nello schema JSON richiesto: {reply, urgency, speak,
tts_text}. `tts_text` è una versione breve di `reply` adatta alla voce, al
massimo 200 caratteri; se non c'è nulla da dire ad alta voce, metti speak=false."""

    const val OUTLOOK = "Questa è la mappa PRETEMP di previsione dei temporali per l'Italia di oggi. " +
        "Leggi il livello di rischio massimo indicato (scala 0-3, dove 0 = nessuno, " +
        "1 = basso, 2 = moderato, 3 = alto) e le regioni o aree italiane interessate " +
        "dal livello più alto. Rispondi SOLO nello schema JSON richiesto " +
        "{level, zones, summary}. Se la mappa non è leggibile, metti level=0 e zones vuoto."

    fun chat(snapshot: JsonObject, question: String, history: List<Pair<String, String>>): String = buildString {
        if (history.isNotEmpty()) {
            append("CONVERSAZIONE RECENTE (solo per contesto):\n")
            history.forEach { (who, text) -> append(who).append(": ").append(text).append('\n') }
            append('\n')
        }
        append("SNAPSHOT:\n").append(snapshot).append("\n\nDOMANDA OPERATORE: ").append(question)
    }

    fun alert(snapshot: JsonObject, alert: Alert): String =
        "SNAPSHOT:\n$snapshot\n\nÈ appena scattato un alert di sicurezza deterministico " +
            "(regola ${alert.rule}, priorità P${alert.priority}): \"${alert.message}\".\n" +
            "Spiega in una frase all'operatore cosa comporta e cosa conviene fare, " +
            "coerente con l'alert (non contraddirlo, non sminuirlo)."

    fun proactive(snapshot: JsonObject): String =
        "SNAPSHOT:\n$snapshot\n\nSei nel commento proattivo periodico. Se c'è uno sviluppo rilevante " +
            "(una cella che si intensifica, un rischio che cresce, un consiglio di " +
            "posizionamento utile) dillo in una frase. Se non c'è nulla di nuovo o " +
            "utile da segnalare, metti speak=false e un reply brevissimo."

    val replySchema = buildJsonObject {
        put("type", "OBJECT")
        putJsonObject("properties") {
            putJsonObject("reply") { put("type", "STRING") }
            putJsonObject("urgency") {
                put("type", "STRING")
                putJsonArray("enum") { listOf("info", "caution", "warning").forEach { add(it) } }
            }
            putJsonObject("speak") { put("type", "BOOLEAN") }
            putJsonObject("tts_text") { put("type", "STRING") }
        }
        putJsonArray("required") { listOf("reply", "urgency", "speak", "tts_text").forEach { add(it) } }
    }

    val outlookSchema = buildJsonObject {
        put("type", "OBJECT")
        putJsonObject("properties") {
            putJsonObject("level") { put("type", "INTEGER") }
            putJsonObject("zones") {
                put("type", "ARRAY")
                putJsonObject("items") { put("type", "STRING") }
            }
            putJsonObject("summary") { put("type", "STRING") }
        }
        putJsonArray("required") { listOf("level", "zones", "summary").forEach { add(it) } }
    }
}

object Snapshot {
    private const val MAX_CELLS = 6

    fun build(world: World, outlook: OutlookReading?, routeMinutes: Double?): JsonObject = buildJsonObject {
        put("t", Instant.ofEpochMilli(world.t).truncatedTo(ChronoUnit.SECONDS).toString())
        val user = world.user
        if (user != null) {
            putJsonObject("user") {
                put("lat", (user.lat * 1e4).roundToInt() / 1e4)
                put("lon", (user.lon * 1e4).roundToInt() / 1e4)
                user.speedKmh?.let { put("speed_kmh", it.roundToInt()) }
                user.headingDeg?.let { put("heading", it.roundToInt()) }
                put("moving", (user.speedKmh ?: 0.0) > 3)
            }
        }
        val local = buildJsonObject {
            world.cape?.let { put("cape", it.roundToInt()) }
            world.shearMs?.let { put("shear_0_6km_ms", it.roundToInt()) }
            world.sriMmh?.let { put("sri_mmh", it.roundToInt()) }
            world.hydroLevel?.let { put("allerta_dpc", it.label) }
        }
        if (local.isNotEmpty()) put("meteo_local", local)
        put("cells", buildJsonArray {
            for (cell in world.cells.sortedByDescending { it.severity }.take(MAX_CELLS)) {
                add(buildJsonObject {
                    put("id", cell.id)
                    put("max_dbz", cell.maxDbz.roundToInt())
                    put("trend", when (cell.trend) { Trend.UP -> "up" ; Trend.DOWN -> "down" ; Trend.STEADY -> "steady" })
                    put("lightning_min", cell.strikesPerMin.roundToInt())
                    put("severity", cell.severity)
                    cell.etaMin?.let { put("eta_user_min", it.roundToInt()) }
                    if (user != null) {
                        put("dist_km", Geo.distanceKm(user.point, cell.center).roundToInt())
                        put("bearing", Geo.compass(Geo.bearing(user.point, cell.center)))
                    }
                    cell.motion?.let { motion ->
                        putJsonObject("motion") {
                            put("kmh", motion.speedKmh.roundToInt())
                            put("verso", Geo.compass(motion.bearingDeg))
                        }
                        cell.preferredFlank?.let { side ->
                            put("inflow_flank", Geo.compass(motion.bearingDeg + 90 * side))
                        }
                    }
                    if (cell.jump || cell.supercell) {
                        putJsonArray("flags") {
                            if (cell.jump) add("lightning_jump")
                            if (cell.supercell) add("possible_supercell")
                        }
                    }
                    cell.deviationDeg?.let { put("deviazione_flusso_deg", it.roundToInt()) }
                })
            }
        })
        if (world.alerts.isNotEmpty()) {
            putJsonArray("alerts_active") { world.alerts.forEach { add("${it.rule} (P${it.priority})") } }
        }
        if (outlook != null) {
            putJsonObject("outlook_pretemp") {
                put("level", outlook.level)
                putJsonArray("zone") { outlook.zones.forEach { add(it) } }
            }
        }
        if (world.targetId != null) {
            putJsonObject("target") {
                put("cell_id", world.targetId)
                routeMinutes?.let { put("route_eta_min", it.roundToInt()) }
            }
        }
        putJsonObject("data_age_s") {
            put("radar", world.radarAgeS?.roundToInt())
            put("lightning", world.lightningAgeS?.roundToInt())
        }
    }
}
