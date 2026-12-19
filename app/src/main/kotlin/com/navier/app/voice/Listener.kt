package com.navier.app.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Hearing(val active: Boolean = false, val partial: String = "", val level: Float = 0f)

class Listener(private val context: Context, private val onHeard: (String?) -> Unit) : RecognitionListener {
    private val hearing = MutableStateFlow(Hearing())
    val state: StateFlow<Hearing> = hearing

    private var recognizer: SpeechRecognizer? = null

    fun available() = SpeechRecognizer.isRecognitionAvailable(context)

    fun toggle() {
        if (hearing.value.active) recognizer?.stopListening() else start()
    }

    private fun start() {
        if (!available()) {
            onHeard(null)
            return
        }
        hearing.value = Hearing(active = true)
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).also {
            it.setRecognitionListener(this)
            it.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
            )
        }
    }

    fun cancel() {
        recognizer?.destroy()
        recognizer = null
        hearing.value = Hearing()
    }

    private fun finish(text: String?) {
        cancel()
        onHeard(text?.takeIf { it.isNotBlank() })
    }

    private fun best(results: Bundle?) =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    override fun onResults(results: Bundle?) = finish(best(results))

    override fun onPartialResults(results: Bundle?) {
        best(results)?.let { hearing.value = hearing.value.copy(partial = it) }
    }

    override fun onRmsChanged(rms: Float) {
        hearing.value = hearing.value.copy(level = ((rms + 2f) / 12f).coerceIn(0f, 1f))
    }

    override fun onError(error: Int) = finish(null)

    override fun onReadyForSpeech(params: Bundle?) = Unit
    override fun onBeginningOfSpeech() = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEndOfSpeech() = Unit
    override fun onEvent(type: Int, params: Bundle?) = Unit
}
