package dev.shelf.tv.ui

import android.speech.SpeechRecognizer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

// What Speak and the search field decide, kept pure so it is unit tested; VoiceListener holds the recogniser.

// ---------------------------------------------------------------- how Speak listens

/** [SERVICE]: inside Shelf, through the speech service. [ACTIVITY]: another app's voice screen. [NONE]: no Speak button. */
enum class SpeakWay { SERVICE, ACTIVITY, NONE }

fun speakWay(recognitionService: Boolean, voiceScreens: Int): SpeakWay = when {
    recognitionService -> SpeakWay.SERVICE
    voiceScreens > 0 -> SpeakWay.ACTIVITY
    else -> SpeakWay.NONE
}

// ---------------------------------------------------------------- one listening

/** A listening under way: [ready] once the microphone is open, [heard] the words so far. */
data class Listening(val ready: Boolean = false, val heard: String = "")

/** What the recogniser tells of a listening. */
sealed interface SpeechEvent {
    data object Ready : SpeechEvent
    data class Partial(val words: String) : SpeechEvent
    data class Final(val words: String) : SpeechEvent
    data class Failed(val error: Int) : SpeechEvent
    /** Nothing more came for too long. */
    data object Silent : SpeechEvent
}

/** What an event leaves. [listening]: null once it is over. [search]: the new words. [line]: what to say. No [search]: the old words stay. */
data class SpeechStep(val listening: Listening?, val search: String? = null, val line: String? = null)

/** A service that has not opened the microphone by now will not; one that has, and says nothing more, is done for. */
const val VOICE_START_MS = 8_000L
const val VOICE_QUIET_MS = 12_000L

const val NOTHING_HEARD = "Nothing heard. Press Speak and try again."
const val VOICE_OFFLINE = "Voice search has no connection. Check the network."
const val VOICE_BUSY = "The speech service is busy. Try again in a moment."
/** Android asks again after a first no or Back, but never after a refusal for good, and Shelf cannot always tell which it was: true for both. */
const val MIC_NOT_ALLOWED =
    "Speak needs the microphone: press it again, or allow it in the TV's Settings, under Apps. The keyboard's microphone still works."
const val MIC_REFUSED = "The TV's speech service may not use the microphone. The keyboard's microphone still works."
const val MIC_FAILED = "The microphone could not be opened."
const val VOICE_SILENT = "The speech service did not answer. Press Speak to try again."
const val VOICE_STOPPED = "Voice search stopped. Press Speak to try again."

/** [permitted]: Shelf itself has the microphone permission. */
fun speechStep(now: Listening, event: SpeechEvent, permitted: Boolean): SpeechStep {
    /** Over: with [words] to search, else with [line]. */
    fun over(words: String, line: String) =
        if (words.isNotBlank()) SpeechStep(null, search = words.trim()) else SpeechStep(null, line = line)
    return when (event) {
        SpeechEvent.Ready -> SpeechStep(now.copy(ready = true))
        is SpeechEvent.Partial -> SpeechStep(if (event.words.isBlank()) now else Listening(ready = true, heard = event.words))
        // A final answer without words after words were heard: those are what was on screen, and they are searched.
        is SpeechEvent.Final -> over(event.words.ifBlank { now.heard }, NOTHING_HEARD)
        SpeechEvent.Silent -> over(now.heard, VOICE_SILENT)
        // Words that were on screen are never thrown away: only the person's own Stop, Back or leaving does that.
        is SpeechEvent.Failed -> over(now.heard, speechError(event.error, permitted))
    }
}

private fun speechError(error: Int, permitted: Boolean): String = when (error) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> NOTHING_HEARD
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> VOICE_OFFLINE
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> VOICE_BUSY
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> if (permitted) MIC_REFUSED else MIC_NOT_ALLOWED
    SpeechRecognizer.ERROR_AUDIO -> MIC_FAILED
    else -> VOICE_STOPPED
}

// ---------------------------------------------------------------- the field

/** What brings the words of the search field up for replacing. */
enum class FieldAct {
    /** The field got the focus, or a search was finished from it. */
    ENTER,
    /** OK on the field: the keyboard comes up. */
    OK,
}

/** [words] with nothing selected. */
fun cursorAtEnd(words: String): TextFieldValue = TextFieldValue(words, TextRange(words.length))

/** All of [words] selected: the first letter typed or phrase spoken replaces them, one Delete clears them. */
fun allSelected(words: String): TextFieldValue = TextFieldValue(words, TextRange(0, words.length))

/** The field after [act]. [placed]: the person has moved the cursor since entering, so OK leaves it where it is. */
fun fieldAfter(field: TextFieldValue, act: FieldAct, placed: Boolean): TextFieldValue =
    if (act == FieldAct.OK && placed) field else allSelected(field.text)

/** A keyboard is up, or not coming, by now. */
const val KEYBOARD_UP_MS = 2_000L

/**
 * A keyboard that comes up puts the cursor at the end of the words, over the selection the field has just been given.
 * [next] is that: only the cursor, gone to the end, [sinceMs] after the field was entered or OK'd. Later it is the person's.
 */
fun keyboardTookSelection(field: TextFieldValue, next: TextFieldValue, sinceMs: Long): Boolean =
    sinceMs < KEYBOARD_UP_MS && next.text == field.text && next.selection != field.selection &&
        next.selection == TextRange(field.text.length)

/**
 * The field after Left ([step] -1) or Right (1): the words stay and the cursor moves, from a selection to its end on that
 * side. Null: it cannot go further, and the key is the focus's.
 */
fun cursorMoved(field: TextFieldValue, step: Int): TextFieldValue? {
    val at = field.selection
    val to = when {
        !at.collapsed -> if (step < 0) at.min else at.max
        step < 0 -> if (at.start > 0) field.text.offsetByCodePoints(at.start, -1) else return null
        else -> if (at.start < field.text.length) field.text.offsetByCodePoints(at.start, 1) else return null
    }
    return TextFieldValue(field.text, TextRange(to))
}
