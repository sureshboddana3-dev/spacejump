// New in the private build of Jarvis (2026-12-22). See MODIFICATIONS.md.
package com.spacejump.app.agent

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The two lines the home screen shows so a command that does nothing explains itself: the words
 * the phone heard, and what Jarvis made of them. Nothing here leaves the phone, and nothing here
 * is kept beyond the next sentence.
 */
object Diagnostics {

    /** The words the phone heard, as they came out of the recognizer. */
    val heard = MutableStateFlow("")

    /** What Jarvis understood: the app, the command, the typing, or that it didn't catch it. */
    val understood = MutableStateFlow("")

    /** What is heard right now, mid-sentence included. */
    fun onHeard(text: String) {
        heard.value = text.trim()
    }

    /** What Jarvis took the last sentence to mean. */
    fun onUnderstood(what: String) {
        understood.value = what.trim()
    }

    /** Nothing was heard, or nothing came of it. */
    fun nothingHeard() {
        heard.value = ""
        understood.value = "didn't catch that"
    }

    fun reset() {
        heard.value = ""
        understood.value = ""
    }
}
