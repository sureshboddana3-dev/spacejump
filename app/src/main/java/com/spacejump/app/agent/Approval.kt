package com.spacejump.app.agent

/** Why a step waits for the user's yes. */
enum class Risk { SEND, POST, CALL, MONEY, DESTROY, SENSITIVE, REMEMBER }

/**
 * One step that needs the user's yes before it runs, described the way the user sees it:
 * what it does, to whom, in which app, and what it sends.
 */
data class Approval(
    val risk: Risk,
    /** The button that would be tapped, or the text that would be sent. */
    val target: String,
    val to: String? = null,
    val app: String? = null,
    /** The message itself, when the step sends one. */
    val body: String? = null,
) {
    val title: String
        get() = when (risk) {
            Risk.SEND -> "Send this message?"
            Risk.POST -> "Post this?"
            Risk.CALL -> "Start this call?"
            Risk.REMEMBER -> "Remember this?"
            Risk.MONEY, Risk.DESTROY, Risk.SENSITIVE -> "Tap \u201C${target.take(30)}\u201D?"
        }

    /** A plain warning under the title, for steps that can't be taken back. */
    val warning: String?
        get() = when (risk) {
            Risk.MONEY -> "This may spend money."
            Risk.DESTROY -> "This can't be undone."
            else -> null
        }

    val yesLabel: String
        get() = when (risk) {
            Risk.SEND -> "Send"
            Risk.POST -> "Post"
            Risk.CALL -> "Call"
            Risk.REMEMBER -> "Remember"
            else -> "Yes"
        }

    /** "Amma · WhatsApp": who and where, for the card. */
    val where: String?
        get() = listOfNotNull(to, app).joinToString("  \u00B7  ").ifEmpty { null }

    /** The short line used by the countdown and the session log: Send “hi”, Tap “Pay now”. */
    val summary: String
        get() = when {
            risk == Risk.REMEMBER -> "Remember: ${body.orEmpty().take(60)}"
            body != null && target == body -> "Send \u201C${body.take(40)}\u201D"
            else -> "Tap \u201C${target.take(40)}\u201D"
        }

    /**
     * What Jarvis says out loud. It holds no word that could count as a yes, so the
     * microphone hearing Jarvis's own voice can never approve the step.
     */
    val question: String
        get() {
            val who = to?.let { " $it" }.orEmpty()
            return when (risk) {
                Risk.SEND -> if (to != null) "Ready to message$who. Should I?" else "The message is ready. Should I?"
                Risk.POST -> "Ready to post this. Should I?"
                Risk.CALL -> if (to != null) "Ready to ring$who. Should I?" else "Ready to start the call. Should I?"
                Risk.REMEMBER -> "Should I keep that in mind for next time?"
                Risk.MONEY -> "This step may spend money. Should I?"
                Risk.DESTROY -> "This can't be undone. Should I?"
                Risk.SENSITIVE -> "This step needs your word. Should I?"
            }
        }
}
