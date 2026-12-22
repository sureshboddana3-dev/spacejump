package com.spacejump.app

import com.spacejump.app.model.Models
import com.spacejump.app.model.Provider
import com.spacejump.app.model.freeLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one brain: Google AI Studio's free Flash-Lite. */
class FreeBrainTest {
    @Test
    fun freeLimitSaysWhatHappenedAndWhenToRetry() {
        assertEquals(
            "gemini-3.5-flash-lite: the free Google AI Studio limit is used up for now (try again in about 30 s)",
            freeLimit(Provider.GEMINI, "gemini-3.5-flash-lite", 30),
        )
        assertTrue(freeLimit(Provider.GEMINI, "m", null).endsWith("(per minute or per day)"))
    }

    @Test
    fun theOnlyBrainIsGooglesFreeModelOnOneAddress() {
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", Provider.GEMINI.url)
        assertEquals("gemini-3.5-flash-lite", Models.BRAIN)
        assertEquals(1, Provider.values().size)
    }
}
