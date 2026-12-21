package com.navier.app.source

import com.navier.app.core.Config
import com.navier.app.core.Health
import com.navier.app.core.HealthState
import com.navier.app.core.SourceId
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

class HttpFailure(val code: Int, val detail: String) : IOException("HTTP $code")

object Net {
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", Config.USER_AGENT).build())
        }
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun bytes(url: String, headers: Map<String, String> = emptyMap(), maxBytes: Int? = null): ByteArray {
        val request = Request.Builder().url(url)
        headers.forEach { (name, value) -> request.header(name, value) }
        return execute(request.build(), maxBytes)
    }

    suspend fun text(url: String, headers: Map<String, String> = emptyMap(), maxBytes: Int? = null): String =
        bytes(url, headers, maxBytes).decodeToString()

    suspend fun post(url: String, body: String, headers: Map<String, String> = emptyMap()): String {
        val request = Request.Builder().url(url).post(body.toRequestBody(jsonType))
        headers.forEach { (name, value) -> request.header(name, value) }
        return execute(request.build()).decodeToString()
    }

    private suspend fun execute(request: Request, maxBytes: Int? = null): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        val body = if (!it.isSuccessful || maxBytes == null) {
                            it.body.bytes()
                        } else {
                            readUpTo(it.body.byteStream(), maxBytes)
                        }
                        if (!it.isSuccessful) throw HttpFailure(it.code, body.decodeToString())
                        body
                    }
                }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }

    private fun readUpTo(stream: java.io.InputStream, limit: Int): ByteArray = stream.use { input ->
        val out = ByteArray(limit)
        var done = 0
        while (done < limit) {
            val read = input.read(out, done, limit - done)
            if (read <= 0) break
            done += read
        }
        if (done == limit) out else out.copyOf(done)
    }
}

class Wakeup {
    private val signals = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun signal() {
        signals.tryEmit(Unit)
    }

    suspend fun pause(ms: Long) {
        withTimeoutOrNull(ms) { signals.first() }
    }
}

class HealthBoard {
    private val board = MutableStateFlow(SourceId.entries.associateWith { Health() })
    val state: StateFlow<Map<SourceId, Health>> = board

    fun ok(id: SourceId, detail: String = "") =
        board.update { it + (id to Health(HealthState.OK, detail, System.currentTimeMillis())) }

    fun degraded(id: SourceId, cause: Throwable) = degraded(id, describe(cause))

    fun degraded(id: SourceId, detail: String) =
        board.update { it + (id to Health(HealthState.DEGRADED, detail, it[id]?.lastEvent)) }

    fun off(id: SourceId, detail: String = "") = board.update { it + (id to Health(HealthState.OFF, detail)) }

    fun reset() {
        board.value = SourceId.entries.associateWith { Health() }
    }

    private fun describe(cause: Throwable) = when (cause) {
        is HttpFailure -> "Errore ${cause.code} dal server"
        is java.net.UnknownHostException, is java.net.ConnectException -> "Nessuna connessione"
        is java.net.SocketTimeoutException -> "Il server non risponde"
        is IOException -> "Connessione interrotta"
        else -> "Dato non leggibile"
    }
}
