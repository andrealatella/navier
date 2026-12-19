package com.navier.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.navier.app.core.Alert
import com.navier.app.core.ChatKind
import java.util.Locale
import java.util.PriorityQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class Speaker(context: Context, private val enabled: () -> Boolean, private val rate: () -> Float) {
    private class Line(val priority: Int, val order: Long, val text: String)

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()
    private val queue = PriorityQueue(compareBy<Line> { it.priority }.thenBy { it.order })
    private var order = 0L
    private var ready = false
    private var current: Line? = null

    private val availability = MutableStateFlow(true)
    val available: StateFlow<Boolean> = availability

    private val engine: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        main.post { onReady(status) }
    }

    private fun onReady(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            availability.value = false
            return
        }
        val language = engine.setLanguage(Locale.ITALY)
        availability.value = language >= TextToSpeech.LANG_AVAILABLE
        engine.setAudioAttributes(attributes)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit

            override fun onDone(id: String?) {
                main.post { finished(id) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                main.post { finished(id) }
            }

            override fun onStop(id: String?, interrupted: Boolean) {
                main.post { finished(id) }
            }
        })
        ready = true
        advance()
    }

    fun alert(alert: Alert) = say(alert.speech, if (alert.priority == 1) URGENT else NORMAL, interrupt = alert.priority == 1)

    fun copilot(text: String, kind: ChatKind) = say(text, if (kind == ChatKind.PROACTIVE) BACKGROUND else NORMAL)

    fun say(text: String, priority: Int = NORMAL, interrupt: Boolean = false) {
        main.post {
            if (!enabled() || text.isBlank()) return@post
            if (interrupt && current?.priority != URGENT) silence()
            queue += Line(priority, ++order, text)
            advance()
        }
    }

    fun hush() {
        main.post { silence() }
    }

    private fun silence() {
        queue.removeAll { it.priority != URGENT }
        current = null
        if (ready) engine.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    private fun advance() {
        if (!ready || current != null) return
        val line = queue.poll()
        if (line == null) {
            audio.abandonAudioFocusRequest(focus)
            return
        }
        current = line
        audio.requestAudioFocus(focus)
        engine.setSpeechRate(rate())
        if (engine.speak(line.text, TextToSpeech.QUEUE_FLUSH, null, line.order.toString()) != TextToSpeech.SUCCESS) {
            current = null
        }
    }

    private fun finished(id: String?) {
        if (current?.order?.toString() != id) return
        current = null
        advance()
    }

    private companion object {
        const val URGENT = 0
        const val NORMAL = 1
        const val BACKGROUND = 2
    }
}
