package com.spacejump.app.agent

import com.spacejump.app.model.Move

/**
 * "Click Analytics" and "close YouTube" need one move. Once it has worked the task is over, so
 * the model isn't asked a second time: that saves a request from the free limit, and stops it
 * carrying on into things nobody asked for.
 */
object OneMove {
    private val fillers = setOf("ok", "okay", "please", "now", "just", "bro", "uh", "um", "hey")

    fun finishes(goal: String, move: Move): Boolean = when (move) {
        is Move.Tap, is Move.TapAt -> ScreenTap.parse(goal)?.opens == false
        Move.Home -> Words.of(goal).filter { it !in fillers }.let { it.size in 2..3 && it.first() == "close" }
        else -> false
    }
}
