package com.spacejump.app

import com.spacejump.app.agent.Typing
import com.spacejump.app.agent.Utterance
import com.spacejump.app.speech.Dictation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationTest {
    @Test fun dictationIsRecognised() {
        assertTrue(Dictation.likely("type I am"))
        assertTrue(Dictation.likely("టైప్ చేయి నేను"))
        assertFalse(Dictation.likely("open YouTube"))
    }

    @Test fun sentencesAreLeftWholeForTheModel() {
        assertNull(Typing.parse("type I am on the way"))
        assertNull(Typing.parse("నేను రేపు వస్తాను అని టైప్ చేయి"))
        assertTrue(Utterance.unfinished("నేను రేపు వస్తాను అని"))
    }
}
