package com.spacejump.app.agent

import com.spacejump.app.model.Element

/**
 * "Tap Profile", "open Settings", "Profile click cheyyi": when exactly one control on the screen
 * has that name, it is tapped at once, without asking the model. Anything less certain returns
 * nothing, and the model decides as before.
 */
object ScreenTap {

    /** [opens] is true for "open X", which may also mean an installed app. */
    data class Ask(val name: String, val opens: Boolean)

    private val tapVerbs = setOf("tap", "click", "klik", "pres")
    private val teluguTap = setOf("tap", "click", "klik", "pres", "noku", "nokandi")
    private val teluguOpen = setOf("open", "opan", "opn")
    private val teluguDo = setOf("cheyi", "chey", "cheyandi", "cheyu", "cheyara")
    private val extras = setOf("please", "the", "on", "button", "buton", "option", "icon", "tab", "ni", "nu", "meda", "konchem", "andi")
    private val vague = setOf("it", "this", "that", "here", "there", "one", "idi", "adi", "dini", "dani")
    private val joining = setOf("and", "then", "after", "mariyu", "tarvata")

    fun parse(text: String): Ask? {
        // Words as said (for matching names on screen) beside their rough Latin spelling (for verbs).
        var said = Words.of(text)
        fun key(w: String) = Telugu.loose(w)
        while (said.isNotEmpty() && key(said.first()) in extras) said = said.drop(1)
        while (said.isNotEmpty() && key(said.last()) in extras) said = said.dropLast(1)
        if (said.size < 2 || said.size > 8) return null
        val keys = said.map(::key)
        if (keys.any { it in joining }) return null
        val first = keys.first()
        val last = keys.last()
        val before = keys[keys.size - 2]
        val (from, to, opens) = when {
            first in tapVerbs -> Triple(1, said.size, false)
            first == "open" -> Triple(1, said.size, true)
            last in teluguDo && before in teluguTap -> Triple(0, said.size - 2, false)
            last in teluguDo && before in teluguOpen -> Triple(0, said.size - 2, true)
            last == "noku" || last == "nokandi" -> Triple(0, said.size - 1, false)
            else -> return null
        }
        var name = said.subList(from, to)
        while (name.isNotEmpty() && key(name.first()) in extras) name = name.drop(1)
        while (name.isNotEmpty() && key(name.last()) in extras) name = name.dropLast(1)
        if (name.isEmpty() || name.size > 4 || name.all { key(it) in vague }) return null
        return Ask(name.joinToString(" "), opens)
    }

    private val state = Regex("\\[(on|off)]")
    private val parts = Regex(" · |\\. ")

    private fun labels(e: Element): List<List<String>> {
        val name = e.name.replace(state, "").trim()
        return (listOf(name) + name.split(parts)).map { Words.of(it) }.filter { it.isNotEmpty() }
    }

    /** The one control called [name], or null when there is none or more than one. */
    fun find(name: String, elements: List<Element>): Element? {
        val want = Words.of(name)
        if (want.isEmpty()) return null
        val controls = elements.filter { !it.editable && it.role != "text" && it.role != "image" }
        val exact = controls.filter { e -> labels(e).any { it == want } }
        if (exact.isNotEmpty()) return exact.singleOrNull()
        // A Telugu spelling of an English label, compared by consonants.
        if (!Telugu.has(name)) return null
        val shape = Telugu.skeleton(want.joinToString(""))
        if (shape.length < 3) return null
        return controls.filter { e -> labels(e).any { Telugu.skeleton(it.joinToString("")) == shape } }.singleOrNull()
    }
}
