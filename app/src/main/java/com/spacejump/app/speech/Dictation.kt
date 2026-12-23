package com.spacejump.app.speech

import com.spacejump.app.agent.Words

/** Whether the sentence so far sounds like the user is dictating text to be typed or sent. */
object Dictation {
    private val words = setOf("type", "write", "message", "reply", "టైప్", "రాయి", "రాయండి", "మెసేజ్")

    fun likely(text: String): Boolean = Words.of(text).any { it in words }
}
