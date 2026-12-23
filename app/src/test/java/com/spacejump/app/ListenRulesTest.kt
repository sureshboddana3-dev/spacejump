package com.spacejump.app

import com.spacejump.app.speech.ListenRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenRulesTest {
    @Test fun silenceNeverChangesLanguage() {
        assertFalse(ListenRules.countsAsUnheard(voiceStarted = false, jarvisSpeaking = false))
        assertFalse(ListenRules.countsAsUnheard(voiceStarted = true, jarvisSpeaking = true))
        assertTrue(ListenRules.countsAsUnheard(voiceStarted = true, jarvisSpeaking = false))
    }

    @Test fun googleRecognizerComesFirst() {
        val other = "com.maker.voice" to "A"
        val google = "com.google.android.tts" to "B"
        assertEquals(google, ListenRules.preferred(listOf(other, google)))
        assertNull(ListenRules.preferred(listOf(other)))
    }
}
