package dev.shelf.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceInputTest {
    private val katniss = "com.google.android.katniss" to "com.google.android.apps.tvsearch.voice.voiceinput.VoiceInputActivity"
    private val tts = "com.google.android.tts" to "com.google.android.apps.speech.tts.googletts.service.GoogleTTSActivity"
    private val other = "com.vendor.voice" to "com.vendor.voice.InputActivity"

    @Test fun theTvVoiceInputElseAnyThatIsNotTextToSpeech() {
        assertEquals(katniss, voiceInput(listOf(tts, katniss)))
        assertEquals(katniss, voiceInput(listOf(katniss)))
        assertEquals(tts, voiceInput(listOf(tts)))
        assertEquals(other, voiceInput(listOf(tts, other)))
        assertNull(voiceInput(emptyList()))
    }
}
