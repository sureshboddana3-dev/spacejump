// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.model

enum class Dir { UP, DOWN, LEFT, RIGHT }

/** What a remembered fact is about. */
enum class FactKind { PERSON, APP, HABIT }

sealed interface Move {
    /** A move that only talks or keeps track: it never touches the phone. */
    sealed interface Talk : Move

    /** [to] is who a sensitive move reaches, as the model read it from the screen. It is only shown to the user. */
    data class Tap(val id: Int, val sensitive: Boolean = false, val to: String? = null) : Move
    data class TapAt(val gx: Int, val gy: Int, val sensitive: Boolean = false, val to: String? = null) : Move
    data class Type(val text: String, val submit: Boolean = false, val sensitive: Boolean = false, val to: String? = null) : Move
    data class Scroll(val dir: Dir) : Move
    data class Launch(val app: String) : Move
    /** Open an app straight on its search results, for apps that support a search link. */
    data class Search(val app: String, val query: String) : Move
    data class Split(val app: String) : Move
    data object Back : Move
    data object Home : Move
    data object Recents : Move
    data class Pause(val ms: Long) : Move
    /** The model's short plan for the task, said out loud and kept for later rounds. */
    data class Plan(val text: String) : Talk
    data class Reply(val text: String) : Talk
    data class Finish(val note: String) : Talk
    /** A goal with several parts, split into steps that are done in order. */
    data class Steps(val list: List<String>) : Talk
    /** The current step is done; the next one starts. */
    data class StepDone(val note: String) : Talk
    /** A part only the user can do: SpaceJump waits until they say "carry on". */
    data class YourTurn(val text: String) : Talk
    /** Something about the user worth keeping, like who "Amma" is in WhatsApp. [asked]: the user said to remember it. */
    data class Remember(val kind: FactKind, val said: String, val means: String, val app: String?, val asked: Boolean) : Talk
    /** The user asked to forget what was kept about [said]. */
    data class Forget(val said: String) : Talk

    val markedSensitive: Boolean
        get() = when (this) {
            is Tap -> sensitive
            is TapAt -> sensitive
            is Type -> sensitive
            else -> false
        }

    /** Who a sensitive move reaches, when the model said so. */
    val recipient: String?
        get() = when (this) {
            is Tap -> to
            is TapAt -> to
            is Type -> to
            else -> null
        }?.trim()?.takeIf { it.isNotEmpty() }?.take(40)

    val label: String
        get() = when (this) {
            is Tap, is TapAt -> "Tapping"
            is Type -> if (submit) "Typing and sending" else "Typing"
            is Scroll -> "Scrolling"
            is Launch -> "Opening $app"
            is Search -> "Searching $app"
            is Split -> "Splitting screen with $app"
            Back -> "Going back"
            Home -> "Going home"
            Recents -> "Opening recent apps"
            is Pause -> "Waiting"
            is Plan -> "Planning"
            is Reply -> "Answer"
            is Finish -> "Done"
            is Steps -> "Planning"
            is StepDone -> "Next step"
            is YourTurn -> "Your turn"
            is Remember -> "Remembering"
            is Forget -> "Forgetting"
        }
}
