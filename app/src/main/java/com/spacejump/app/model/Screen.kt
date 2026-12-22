// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.model

data class Element(
    val id: Int,
    val role: String,
    val name: String,
    val ref: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val editable: Boolean,
    val toggle: Boolean,
    val pkg: String = "",
) {
    val cx: Int get() = (left + right) / 2
    val cy: Int get() = (top + bottom) / 2
    val area: Long get() = (right - left).toLong() * (bottom - top)

    fun contains(x: Int, y: Int) = x in left..right && y in top..bottom
}

/**
 * One reading of the screen: what accessibility reports, as text.
 *
 * There is deliberately no picture here. The private build cannot capture the screen at all (the
 * accessibility service has canTakeScreenshot="false" and no screenshot code is left), so a screen
 * has nowhere to carry an image and no request can contain one. See MODIFICATIONS.md.
 */
class Screen(
    val widthPx: Int,
    val heightPx: Int,
    val elements: List<Element>,
    val appLabel: String,
    val pkg: String,
    val keyboard: Boolean,
    val takenAt: Long,
    val pkgs: List<String> = listOf(pkg),
    /** What the reading found when an app hides its views, for the session log. */
    val hiddenNote: String? = null,
) {
    val fingerprint: Int = (listOf(pkg) + elements.map { "${it.role}:${it.left},${it.top},${it.right},${it.bottom}" }).hashCode()

    /** Like [fingerprint], but also changes when text on screen changes, such as a typed word or a result. */
    val contentPrint: Int = (listOf(pkg) + elements.map { "${it.role}:${it.name.take(60)}:${it.left},${it.top},${it.right},${it.bottom}" }).hashCode()

    fun element(id: Int): Element? = elements.firstOrNull { it.id == id }

    /**
     * The same screen as [other]: the same views with the same text, on the same app. An app that
     * hides its views gives the same (empty) list on every page, so a hidden screen is never
     * treated as the same place twice; the mission hands back instead of guessing.
     */
    fun samePlace(other: Screen): Boolean = contentPrint == other.contentPrint

    /** How many elements have a name or label the model can read. */
    val namedCount: Int get() = elements.count { it.name.isNotBlank() || it.ref.isNotBlank() }

    fun elementAt(x: Int, y: Int): Element? = elements.filter { it.contains(x, y) }.minByOrNull { it.area }

    fun gx(px: Int): Int = if (widthPx > 0) px * 1000 / widthPx else 0
    fun gy(py: Int): Int = if (heightPx > 0) py * 1000 / heightPx else 0
    fun px(gx: Int): Int = gx * widthPx / 1000
    fun py(gy: Int): Int = gy * heightPx / 1000

    fun pointOf(move: Move): Pair<Int, Int>? = when (move) {
        is Move.Tap -> element(move.id)?.let { it.cx to it.cy }
        is Move.TapAt -> px(move.gx) to py(move.gy)
        else -> null
    }

    fun targetOf(move: Move): Element? = pointOf(move)?.let { (x, y) ->
        if (move is Move.Tap) element(move.id) else elementAt(x, y)
    }
}

data class PlanRequest(
    val goal: String,
    val speaking: Boolean,
    val history: List<Pair<Move, String>>,
    val screen: Screen,
    /** Installed apps whose names are closest to the goal's words. */
    val apps: List<String> = emptyList(),
    /** Short summaries of tasks finished a little earlier in this session, oldest first. */
    val earlier: List<String> = emptyList(),
    /** The user asked about SpaceJump's own work: the answer needs no moves. */
    val askOnly: Boolean = false,
    /** The plan the model gave earlier in this task. */
    val plan: String? = null,
    /** What was done the last time the task was on this exact screen, when it has been here before. */
    val beenHere: String? = null,
    /** Every app on the phone, sent only when the user asks about their apps. */
    val allApps: List<String> = emptyList(),
    /** The speech recognizer's other guesses for the latest sentence. */
    val alsoHeard: List<String> = emptyList(),
    /** The phone can't speak Telugu, so replies must be in English. */
    val englishOnly: Boolean = false,
    /** What the user told SpaceJump before that bears on this goal, in plain lines. */
    val memory: List<String> = emptyList(),
    /** The goal's steps, when it has several parts, and which one is being worked on. */
    val steps: List<String> = emptyList(),
    val stepAt: Int = 0,
    /** The goal was typed, not spoken, so it has no speech recognition mistakes. */
    val typed: Boolean = false,
    /** SpaceJump may suggest things to remember from this task. */
    val learning: Boolean = false,
    /** The last steps changed nothing: the stronger model is asked first. */
    val stuck: Boolean = false,
    /** The last step worked but left the screen looking the same: is the request already done? */
    val doneCheck: Boolean = false,
)
