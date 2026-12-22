package com.spacejump.app.speech

/** Something that listens for the user's sentences during a session. */
interface Listening {
    /** What Jarvis is saying right now, or null when it is quiet. */
    var speaking: String?
    /** App names and command words to expect, where the listener can use them. */
    var bias: List<String>
    fun start()
    fun stop()
}
