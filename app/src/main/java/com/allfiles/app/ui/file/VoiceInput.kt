package com.allfiles.app.ui.file

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/** What the in-app voice typing is doing. */
enum class VoiceState { IDLE, LISTENING, THINKING }

/**
 * Voice typing inside the app (Android's speech recognizer), so the words appear while the user speaks and the
 * message can be sent by itself when they stop. [onPartial] gets the text so far; [onFinal] the final text
 * (empty when nothing was understood); [onError] a string resource to show.
 */
@Stable
class VoiceInput internal constructor(private val context: Context) {
    var state by mutableStateOf(VoiceState.IDLE)
        private set

    private var recognizer: SpeechRecognizer? = null
    private var onPartial: (String) -> Unit = {}
    private var onFinal: (String) -> Unit = {}
    private var onError: (Int) -> Unit = {}

    /** False when the phone has no speech recognizer the app can use (then the system voice screen is used). */
    val available: Boolean get() = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

    fun hasPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start(language: String, onPartial: (String) -> Unit, onFinal: (String) -> Unit, onError: (Int) -> Unit) {
        stop()
        this.onPartial = onPartial
        this.onFinal = onFinal
        this.onError = onError
        val r = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        if (r == null) { onError(com.allfiles.app.R.string.ai_chat_voice_unavailable); return }
        recognizer = r
        r.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, speechTag(language))
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // "Finished talking" after a short pause.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        state = VoiceState.LISTENING
        runCatching { r.startListening(intent) }.onFailure {
            Log.w("AllFiles", "Voice: couldn't start", it)
            finish()
            onError(com.allfiles.app.R.string.ai_chat_voice_unavailable)
        }
    }

    /** Stops listening and keeps what was heard so far (it arrives through onFinal). */
    fun stopListening() {
        if (state == VoiceState.LISTENING) {
            state = VoiceState.THINKING
            runCatching { recognizer?.stopListening() }
        }
    }

    /** Cancels everything; nothing more arrives. */
    fun stop() {
        runCatching { recognizer?.cancel() }
        finish()
    }

    private fun finish() {
        runCatching { recognizer?.destroy() }
        recognizer = null
        state = VoiceState.IDLE
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { state = VoiceState.THINKING }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            best(partialResults)?.let { if (it.isNotBlank()) onPartial(it) }
        }

        override fun onResults(results: Bundle?) {
            val text = best(results).orEmpty()
            finish()
            onFinal(text)
        }

        override fun onError(error: Int) {
            finish()
            when (error) {
                // Nothing (understandable) was said: not worth an alarming message.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onFinal("")
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> onError(com.allfiles.app.R.string.voice_permission_needed)
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> onError(com.allfiles.app.R.string.voice_no_internet)
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                    onError(com.allfiles.app.R.string.voice_language_missing)
                else -> onError(com.allfiles.app.R.string.ai_chat_voice_unavailable)
            }
        }
    }

    private fun best(b: Bundle?): String? = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    companion object {
        fun speechTag(language: String) = if (language == "he") "he-IL" else "en-US"
    }
}

@Composable
fun rememberVoiceInput(): VoiceInput {
    val context = LocalContext.current
    val voice = remember { VoiceInput(context.applicationContext) }
    DisposableEffect(voice) { onDispose { voice.stop() } }
    return voice
}
