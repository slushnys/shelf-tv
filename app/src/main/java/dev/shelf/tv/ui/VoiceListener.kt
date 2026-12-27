package dev.shelf.tv.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** From the cancel of a listening to letting its recogniser go. */
private const val RELEASE_MS = 500L

/**
 * Speak's listening, inside Shelf, through the TV's default speech service: a recogniser is made for one press and released
 * as soon as that listening is over, so the microphone is never left open. The audio is the service's; Shelf gets words.
 * Main thread only. [onWords]: the words to search.
 */
internal class VoiceListener(private val context: Context, private val onWords: (String) -> Unit) {
    /** The listening under way; null: none. */
    var listening by mutableStateOf<Listening?>(null)
        private set

    /** What the last try has to say; null: nothing. */
    var line by mutableStateOf<String?>(null)

    /** How loud the microphone hears, 0 to 1. Changes many times a second: read it in the draw phase only. */
    var level by mutableFloatStateOf(0f)
        private set

    /** Counts the listenings. */
    var session by mutableIntStateOf(0)
        private set

    private var recognizer: SpeechRecognizer? = null

    fun permitted(): Boolean = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start() {
        stop()
        line = null
        session++
        listening = Listening()
        Log.i("Shelf", "voice: listening")
        runCatching {
            val made = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = made
            made.setRecognitionListener(listenerOf(made))
            made.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
            )
        }.onFailure {
            Log.w("Shelf", "voice: ${it.javaClass.simpleName}")
            take(SpeechEvent.Failed(SpeechRecognizer.ERROR_CLIENT))
        }
    }

    /** Ends the listening under way, if there is one, and lets the recogniser go. */
    fun stop() {
        listening = null
        level = 0f
        val gone = recognizer ?: return
        recognizer = null
        // Cancel closes the microphone. destroy() waits a moment: at once, or alone, it unbinds before the cancel is there, and
        // the service ends without having been told (seen on Android 14). On Android 12 the service stays bound after either.
        runCatching { gone.cancel() }.onFailure { Log.w("Shelf", "voice: cancel ${it.javaClass.simpleName}") }
        Handler(Looper.getMainLooper()).postDelayed({
            // Some services throw on the unbind.
            runCatching { gone.destroy() }.onFailure { Log.w("Shelf", "voice: release ${it.javaClass.simpleName}") }
            Log.i("Shelf", "voice: released")
        }, RELEASE_MS)
    }

    fun take(event: SpeechEvent) {
        val now = listening ?: return
        val step = speechStep(now, event, permitted())
        if (step.listening == null) stop() else listening = step.listening
        line = step.line
        step.search?.let(onWords)
    }

    /** What [from] still says after it was let go is nobody's: every call checks that it is the one in use. */
    private fun listenerOf(from: SpeechRecognizer) = object : RecognitionListener {
        private fun tell(event: SpeechEvent) { if (recognizer === from) take(event) }
        private fun words(results: Bundle?) = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

        override fun onReadyForSpeech(params: Bundle?) { Log.i("Shelf", "voice: ready"); tell(SpeechEvent.Ready) }
        override fun onPartialResults(partialResults: Bundle?) = tell(SpeechEvent.Partial(words(partialResults)))
        override fun onResults(results: Bundle?) { Log.i("Shelf", "voice: results"); tell(SpeechEvent.Final(words(results))) }
        override fun onError(error: Int) { Log.i("Shelf", "voice: error $error"); tell(SpeechEvent.Failed(error)) }
        override fun onRmsChanged(rmsdB: Float) { if (recognizer === from) level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
        override fun onEndOfSpeech() { Log.i("Shelf", "voice: end of speech") }
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
