package com.navier.app.copilot

import com.navier.app.core.Alert
import com.navier.app.core.ChatKind
import com.navier.app.core.ChatMessage
import com.navier.app.core.ChatRole
import com.navier.app.core.Config
import com.navier.app.core.Prefs
import com.navier.app.core.Urgency
import com.navier.app.core.World
import com.navier.app.source.HttpFailure
import com.navier.app.source.Net
import com.navier.app.source.OutlookMap
import com.navier.app.source.OutlookReading
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.PriorityQueue
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class CopilotStatus(val ready: Boolean = false, val busy: Boolean = false, val callsToday: Int = 0, val restingUntil: Long? = null)

@Serializable
data class CopilotReply(
    val reply: String = "",
    val urgency: String = "info",
    val speak: Boolean = true,
    @SerialName("tts_text") val speech: String = "",
)

class QuotaExceeded(val retryAfterMs: Long?) : Exception()

class GeminiClient {
    @Serializable
    private data class Reply(val candidates: List<Candidate> = emptyList())

    @Serializable
    private data class Candidate(val content: Content = Content())

    @Serializable
    private data class Content(val parts: List<Part> = emptyList())

    @Serializable
    private data class Part(val text: String? = null)

    suspend fun reply(prefs: Prefs, prompt: String): CopilotReply {
        val body = request(prompt, Prompts.replySchema, Config.COPILOT_TEMPERATURE, system = Prompts.SYSTEM)
        return Net.json.decodeFromString(call(prefs, body))
    }

    suspend fun readOutlook(prefs: Prefs, map: OutlookMap): OutlookReading {
        val type = if (map.url.endsWith(".png", true)) "image/png" else if (map.url.endsWith(".webp", true)) "image/webp" else "image/jpeg"
        val body = request(Prompts.OUTLOOK, Prompts.outlookSchema, 0.0, image = type to map.image)
        return Net.json.decodeFromString(call(prefs, body))
    }

    private fun request(
        prompt: String,
        schema: JsonObject,
        temperature: Double,
        system: String? = null,
        image: Pair<String, ByteArray>? = null,
    ) = buildJsonObject {
        if (system != null) {
            putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", system) } } }
        }
        putJsonArray("contents") {
            addJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                    if (image != null) addJsonObject {
                        putJsonObject("inlineData") {
                            put("mimeType", image.first)
                            put("data", Base64.getEncoder().encodeToString(image.second))
                        }
                    }
                    addJsonObject { put("text", prompt) }
                }
            }
        }
        putJsonObject("generationConfig") {
            put("responseMimeType", "application/json")
            put("responseSchema", schema)
            put("temperature", temperature)
            put("maxOutputTokens", Config.COPILOT_MAX_TOKENS)
        }
    }

    private suspend fun call(prefs: Prefs, body: JsonObject): String {
        val url = "${Config.GEMINI_URL}/${prefs.geminiModel}:generateContent"
        val text = try {
            Net.post(url, body.toString(), mapOf("x-goog-api-key" to prefs.geminiKey))
        } catch (e: HttpFailure) {
            if (e.code == 429) throw QuotaExceeded(RETRY.find(e.detail)?.groupValues?.get(1)?.toDoubleOrNull()?.let { (it * 1000).roundToLong() })
            throw e
        }
        return Net.json.decodeFromString<Reply>(text).candidates.firstOrNull()?.content?.parts
            ?.mapNotNull { it.text }?.joinToString("")?.takeIf { it.isNotBlank() } ?: error("risposta vuota")
    }

    private companion object {
        val RETRY = Regex("retryDelay\"?\\s*[:=]\\s*\"?(\\d+(?:\\.\\d+)?)s")
    }
}

class Budget(private val load: () -> Pair<String, Int>, private val save: (String, Int) -> Unit) {
    @Volatile
    var restingUntil: Long? = null
        private set
    private var lastCall: Long? = null
    private var localDay = ""
    private var localCount = 0

    @Synchronized
    fun used(now: Long): Int {
        val today = dayOf(now)
        val stored = load().let { (day, count) -> if (day == today) count else 0 }
        val local = if (localDay == today) localCount else 0
        return maxOf(stored, local)
    }

    @Synchronized
    fun allows(now: Long): Boolean {
        restingUntil?.let { if (now < it) return false else restingUntil = null }
        return used(now) < Config.COPILOT_DAILY_LIMIT
    }

    @Synchronized
    fun proactiveReady(now: Long) = allows(now) && (lastCall?.let { now - it >= Config.COPILOT_INTERVAL_MS } ?: true)

    @Synchronized
    fun record(now: Long) {
        val today = dayOf(now)
        val next = used(now) + 1
        localDay = today
        localCount = next
        save(today, next)
        lastCall = now
    }

    @Synchronized
    fun rest(now: Long, retryAfterMs: Long?) {
        restingUntil = now + (retryAfterMs?.takeIf { it > 0 } ?: DEFAULT_REST_MS)
    }

    private fun dayOf(now: Long) = Instant.ofEpochMilli(now).atOffset(ZoneOffset.ofHours(-8)).toLocalDate().toString()

    private companion object {
        const val DEFAULT_REST_MS = 300_000L
    }
}

class Copilot(
    private val scope: CoroutineScope,
    private val prefs: StateFlow<Prefs>,
    private val world: StateFlow<World>,
    private val live: () -> Boolean,
    private val outlook: () -> OutlookReading?,
    private val routeMinutes: () -> Double?,
    private val budget: Budget,
    private val speak: (String, ChatKind) -> Unit,
    private val onMessage: (ChatMessage) -> Unit,
) {
    private class Request(val priority: Int, val order: Long, val kind: ChatKind, val question: String = "", val alert: Alert? = null)

    private val client = GeminiClient()
    private val log = MutableStateFlow(emptyList<ChatMessage>())
    private val statusState = MutableStateFlow(CopilotStatus())
    val messages: StateFlow<List<ChatMessage>> = log
    val status: StateFlow<CopilotStatus> = statusState

    private val queue = PriorityQueue(compareBy<Request> { it.priority }.thenBy { it.order })
    private val ready = Channel<Unit>(Channel.UNLIMITED)
    private val history = ArrayDeque<Pair<String, String>>()
    private val commented = HashMap<String, Long>()
    private var order = System.currentTimeMillis()
    private var lastSituation: List<Any>? = null
    private var lastProactive = ""

    @Volatile
    private var busy = false

    fun start() {
        scope.launch { prefs.collect { publish() } }
        scope.launch {
            for (signal in ready) {
                val request = synchronized(queue) { queue.poll() } ?: continue
                handle(request)
            }
        }
        scope.launch {
            while (true) {
                delay(Config.COPILOT_INTERVAL_MS)
                considerProactive()
            }
        }
    }

    fun ask(question: String, voice: Boolean = false) {
        val text = question.trim()
        if (text.isEmpty()) return
        post(ChatRole.USER, if (voice) ChatKind.VOICE else ChatKind.CHAT, text)
        if (prefs.value.geminiKey.isBlank()) {
            system("Per parlare con il co-pilota aggiungi la tua chiave Gemini nelle impostazioni.")
            if (voice) speak("Co-pilota non disponibile.", ChatKind.SYSTEM)
            return
        }
        enqueue(0, ChatKind.CHAT, question = text)
    }

    fun notUnderstood() {
        speak("Non ho capito, puoi ripetere?", ChatKind.SYSTEM)
    }

    fun onAlert(alert: Alert) {
        if (prefs.value.geminiKey.isBlank() || alert.priority > 2 || alert.rule in SILENT_RULES) return
        val now = System.currentTimeMillis()
        if (now - (commented[alert.rule] ?: 0) < COMMENT_GAP_MS) return
        commented[alert.rule] = now
        enqueue(1, ChatKind.ALERT, alert = alert)
    }

    suspend fun read(map: OutlookMap): OutlookReading? {
        val now = System.currentTimeMillis()
        if (prefs.value.geminiKey.isBlank() || !budget.allows(now)) return null
        return try {
            client.readOutlook(prefs.value, map).also { budget.record(now) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            publish()
        }
    }

    private fun enqueue(priority: Int, kind: ChatKind, question: String = "", alert: Alert? = null) {
        synchronized(queue) { queue += Request(priority, ++order, kind, question, alert) }
        ready.trySend(Unit)
    }

    private fun considerProactive() {
        if (!live() || !prefs.value.proactive || prefs.value.geminiKey.isBlank()) return
        if (!budget.proactiveReady(System.currentTimeMillis())) return
        val now = world.value
        val situation = now.cells.sortedBy { it.id }.map { listOf(it.id, it.severity / 10, it.trend, it.jump) } + (now.user != null)
        if (now.cells.isEmpty() || situation == lastSituation) return
        lastSituation = situation
        enqueue(2, ChatKind.PROACTIVE)
    }

    private suspend fun handle(request: Request) {
        val now = System.currentTimeMillis()
        val chatting = request.kind == ChatKind.CHAT
        if (!budget.allows(now)) {
            publish()
            if (chatting) system(restMessage())
            return
        }
        val snapshot = Snapshot.build(world.value, outlook(), routeMinutes())
        val prompt = when (request.kind) {
            ChatKind.ALERT -> Prompts.alert(snapshot, request.alert ?: return)
            ChatKind.PROACTIVE -> Prompts.proactive(snapshot)
            else -> Prompts.chat(snapshot, if (live()) request.question else "${request.question}\n$ARCHIVED", history.toList())
        }
        busy = true
        publish()
        val reply = try {
            client.reply(prefs.value, prompt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: QuotaExceeded) {
            budget.rest(now, e.retryAfterMs)
            if (chatting) system(restMessage())
            return
        } catch (e: HttpFailure) {
            if (chatting) system(
                when (e.code) {
                    400, 401, 403 -> "La chiave Gemini non è valida. Controllala nelle impostazioni."
                    404 -> "Il modello Gemini indicato non esiste. Controllalo nelle impostazioni."
                    else -> UNREACHABLE
                },
            )
            return
        } catch (_: Exception) {
            if (chatting) system(UNREACHABLE)
            return
        } finally {
            busy = false
            publish()
        }
        budget.record(now)
        publish()
        val text = reply.reply.trim()
        if (text.isEmpty()) return
        if (request.kind == ChatKind.PROACTIVE) {
            if (!reply.speak || text == lastProactive) return
            lastProactive = text
        }
        if (chatting) {
            history += "Operatore" to request.question
            history += "Tu" to text
            while (history.size > 4) history.removeFirst()
        }
        val urgency = when (reply.urgency) {
            "warning" -> Urgency.WARNING
            "caution" -> Urgency.CAUTION
            else -> Urgency.INFO
        }
        post(ChatRole.ASSISTANT, request.kind, text, urgency)
        if (reply.speak) speak(reply.speech.ifBlank { text.take(200) }, request.kind)
    }

    private fun restMessage() =
        if (budget.restingUntil != null) "Co-pilota a riposo: quota momentaneamente esaurita. Riprova tra poco."
        else "Co-pilota a riposo: quota giornaliera esaurita. Torna operativo domani."

    private fun system(text: String) = post(ChatRole.SYSTEM, ChatKind.SYSTEM, text)

    private fun post(role: ChatRole, kind: ChatKind, text: String, urgency: Urgency = Urgency.INFO) {
        val message = synchronized(queue) { ChatMessage(++order, role, kind, text, urgency, System.currentTimeMillis()) }
        log.update { (it + message).takeLast(60) }
        onMessage(message)
    }

    private fun publish() {
        val now = System.currentTimeMillis()
        statusState.value = CopilotStatus(
            ready = prefs.value.geminiKey.isNotBlank(),
            busy = busy,
            callsToday = budget.used(now),
            restingUntil = budget.restingUntil,
        )
    }

    private companion object {
        val SILENT_RULES = setOf("DATA_STALE", "LIGHTNING_JUMP")
        const val COMMENT_GAP_MS = 600_000L
        const val ARCHIVED = "(I dati sono una registrazione di un evento passato, non la situazione attuale: dillo nella risposta.)"
        const val UNREACHABLE = "Non riesco a contattare il co-pilota in questo momento."
    }
}
