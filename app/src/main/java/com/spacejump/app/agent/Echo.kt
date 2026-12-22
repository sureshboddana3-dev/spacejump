package com.spacejump.app.agent

/**
 * While Jarvis speaks, the microphone also hears its voice. Words that are mostly what it is
 * saying are its own echo; anything else is the user talking over it, who should be heard.
 */
object Echo {
    private const val SHARE = 0.6

    fun isEcho(heard: String, spoken: String): Boolean {
        val words = Words.of(heard)
        if (words.isEmpty()) return true
        val said = Words.of(spoken).toSet()
        if (said.isEmpty()) return false
        val shared = words.count { it in said }
        return shared >= SHARE * words.size
    }

    /** A delayed echo needs a phrase match. Keep fresh short commands like "stop" usable. */
    fun isDelayedEcho(heard: String, spoken: String): Boolean {
        val words = Words.of(heard)
        val said = Words.of(spoken)
        return words.isNotEmpty() && (words == said || (words.size >= 3 && Words.containsPhrase(said, words)))
    }

    /** Two replies that say nearly the same thing, so the second needn't be spoken. */
    fun sameMessage(a: String, b: String): Boolean {
        val x = Words.of(a).toSet()
        val y = Words.of(b).toSet()
        if (x.isEmpty() || y.isEmpty()) return false
        val common = x.intersect(y).size
        return common >= 0.7 * minOf(x.size, y.size)
    }
}
