package dev.shelf.tv.ui

import android.speech.SpeechRecognizer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRulesTest {
    private val started = Listening()
    private val heard = Listening(ready = true, heard = "the mat")

    private fun step(now: Listening, event: SpeechEvent, permitted: Boolean = true) = speechStep(now, event, permitted)

    @Test fun theServiceElseAnotherScreenElseNoButton() {
        assertEquals(SpeakWay.SERVICE, speakWay(recognitionService = true, voiceScreens = 0))
        assertEquals(SpeakWay.SERVICE, speakWay(recognitionService = true, voiceScreens = 2))
        assertEquals(SpeakWay.ACTIVITY, speakWay(recognitionService = false, voiceScreens = 1))
        assertEquals(SpeakWay.NONE, speakWay(recognitionService = false, voiceScreens = 0))
    }

    @Test fun whatIsHeardShowsWhileItListens() {
        assertEquals(SpeechStep(Listening(ready = true)), step(started, SpeechEvent.Ready))
        assertEquals(SpeechStep(Listening(ready = true, heard = "the")), step(started, SpeechEvent.Partial("the")))
        assertEquals(SpeechStep(heard), step(heard, SpeechEvent.Partial("")))
        assertEquals(SpeechStep(heard), step(heard, SpeechEvent.Ready))
    }

    @Test fun theFinalWordsAreSearched() {
        assertEquals(SpeechStep(null, search = "The Matrix"), step(heard, SpeechEvent.Final(" The Matrix ")))
        assertEquals(SpeechStep(null, search = "the mat"), step(heard, SpeechEvent.Final("")))
        assertEquals(SpeechStep(null, line = NOTHING_HEARD), step(started, SpeechEvent.Final("  ")))
    }

    @Test fun wordsThatWereHeardAreSearchedWhateverEndsTheListening() {
        for (error in 0..15) assertEquals("error $error", SpeechStep(null, search = "the mat"), step(heard, SpeechEvent.Failed(error)))
        assertEquals(SpeechStep(null, search = "the mat"), step(heard, SpeechEvent.Failed(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS), permitted = false))
        assertEquals(SpeechStep(null, line = NOTHING_HEARD), step(Listening(ready = true, heard = " "), SpeechEvent.Failed(SpeechRecognizer.ERROR_NO_MATCH)))
    }

    @Test fun anErrorBeforeAnyWordIsOneLine() {
        fun line(error: Int, permitted: Boolean = true) = step(started, SpeechEvent.Failed(error), permitted)
            .also { assertNull(it.listening); assertNull(it.search) }.line
        assertEquals(NOTHING_HEARD, line(SpeechRecognizer.ERROR_NO_MATCH))
        assertEquals(NOTHING_HEARD, line(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertEquals(VOICE_OFFLINE, line(SpeechRecognizer.ERROR_NETWORK))
        assertEquals(VOICE_OFFLINE, line(SpeechRecognizer.ERROR_NETWORK_TIMEOUT))
        assertEquals(VOICE_OFFLINE, line(SpeechRecognizer.ERROR_SERVER))
        assertEquals(VOICE_BUSY, line(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertEquals(VOICE_BUSY, line(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS))
        assertEquals(MIC_NOT_ALLOWED, line(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, permitted = false))
        assertEquals(MIC_REFUSED, line(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertEquals(MIC_FAILED, line(SpeechRecognizer.ERROR_AUDIO))
        assertEquals(VOICE_STOPPED, line(SpeechRecognizer.ERROR_CLIENT))
        assertEquals(VOICE_STOPPED, line(99))
    }

    @Test fun aServiceThatGoesQuietIsGivenUpOn() {
        assertEquals(SpeechStep(null, line = VOICE_SILENT), step(started, SpeechEvent.Silent))
        assertEquals(SpeechStep(null, search = "the mat"), step(heard, SpeechEvent.Silent))
    }

    private fun field(text: String, start: Int, end: Int = start) = TextFieldValue(text, TextRange(start, end))

    @Test fun enteringTheFieldSelectsAllOfIt() {
        assertEquals(field("dune", 0, 4), fieldAfter(field("dune", 2), FieldAct.ENTER, placed = true))
        assertEquals(field("", 0), fieldAfter(field("", 0), FieldAct.ENTER, placed = false))
    }

    @Test fun okSelectsAllUnlessTheCursorWasPut() {
        assertEquals(field("dune", 0, 4), fieldAfter(field("dune", 4), FieldAct.OK, placed = false))
        assertEquals(field("dune", 2), fieldAfter(field("dune", 2), FieldAct.OK, placed = true))
    }

    @Test fun theSelectionAKeyboardTakesOnItsWayUpIsGivenBack() {
        val all = field("dune", 0, 4)
        assertTrue(keyboardTookSelection(all, field("dune", 4), 40))
        assertTrue(keyboardTookSelection(field("dune", 2), field("dune", 4), 40))
        // Later the move is the person's; so is typing, and a cursor put anywhere else.
        assertFalse(keyboardTookSelection(all, field("dune", 4), KEYBOARD_UP_MS))
        assertFalse(keyboardTookSelection(all, field("d", 1), 40))
        assertFalse(keyboardTookSelection(all, field("dune", 0), 40))
        assertFalse(keyboardTookSelection(field("dune", 4), field("dune", 4), 40))
    }

    @Test fun leftAndRightKeepTheWords() {
        assertEquals(field("dune", 0), cursorMoved(field("dune", 0, 4), -1))
        assertEquals(field("dune", 4), cursorMoved(field("dune", 0, 4), 1))
        assertEquals(field("dune", 3), cursorMoved(field("dune", 4), -1))
        assertEquals(field("dune", 3), cursorMoved(field("dune", 2), 1))
        // Past either end the key is the focus's (Right goes to Speak).
        assertNull(cursorMoved(field("dune", 0), -1))
        assertNull(cursorMoved(field("dune", 4), 1))
        assertNull(cursorMoved(field("", 0), 1))
        // A character of two halves is stepped over whole.
        assertEquals(field("a\uD83C\uDFAC", 1), cursorMoved(field("a\uD83C\uDFAC", 3), -1))
    }
}
