package com.navier.app.source

import com.navier.app.core.Config
import com.navier.app.core.SourceId
import com.navier.app.core.Strike
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

object BlitzortungCodec {
    @Serializable
    private data class Message(val time: Long, val lat: Double, val lon: Double)

    fun decompress(text: String): String {
        if (text.isEmpty()) return ""
        val table = HashMap<Int, String>()
        var head = text[0]
        var previous = head.toString()
        val out = StringBuilder(text.length * 3).append(head)
        var next = 256
        for (i in 1 until text.length) {
            val code = text[i].code
            val entry = if (code < 256) text[i].toString() else table[code] ?: (previous + head)
            out.append(entry)
            head = entry[0]
            table[next++] = previous + head
            previous = entry
        }
        return out.toString()
    }

    fun parse(raw: String): Strike? = try {
        val message = Net.json.decodeFromString<Message>(decompress(raw))
        Strike(message.time / 1_000_000, message.lat, message.lon)
    } catch (_: IllegalArgumentException) {
        null
    }

    fun inItaly(strike: Strike) =
        strike.lat in Config.ITALY_S..Config.ITALY_N && strike.lon in Config.ITALY_W..Config.ITALY_E
}

class BlitzortungSource(
    private val health: HealthBoard,
    private val wakeup: Wakeup,
    private val onHeartbeat: (Long) -> Unit,
    private val onStrikes: suspend (List<Strike>) -> Unit,
) {
    private var server = 0

    suspend fun run() {
        var backoff = 1_000L
        while (true) {
            try {
                listen { backoff = 1_000L }
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                health.degraded(SourceId.LIGHTNING, "Il server non risponde")
            } catch (e: Exception) {
                health.degraded(SourceId.LIGHTNING, e)
            }
            server++
            wakeup.pause(backoff + Random.nextLong(backoff))
            backoff = (backoff * 2).coerceAtMost(30_000L)
        }
    }

    private suspend fun listen(onConnected: () -> Unit) {
        val inbox = Channel<String>(Channel.UNLIMITED)
        val request = Request.Builder().url(SERVERS[server % SERVERS.size]).build()
        val socket = Net.client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"a":111}""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                inbox.trySend(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                inbox.trySend(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                inbox.close(IOException("chiusura $code"))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                inbox.close(IOException(t))
            }
        })
        try {
            var announced = false
            while (true) {
                val batch = arrayListOf(withTimeout(RECEIVE_TIMEOUT_MS) { inbox.receive() })
                while (true) batch += inbox.tryReceive().getOrNull() ?: break
                onHeartbeat(System.currentTimeMillis())
                if (!announced) {
                    announced = true
                    onConnected()
                    health.ok(SourceId.LIGHTNING)
                }
                val strikes = batch.mapNotNull(BlitzortungCodec::parse).filter(BlitzortungCodec::inItaly)
                if (strikes.isNotEmpty()) onStrikes(strikes)
            }
        } finally {
            socket.cancel()
        }
    }

    private companion object {
        val SERVERS = arrayOf("wss://ws1.blitzortung.org", "wss://ws7.blitzortung.org", "wss://ws8.blitzortung.org")
        const val RECEIVE_TIMEOUT_MS = 90_000L
    }
}
