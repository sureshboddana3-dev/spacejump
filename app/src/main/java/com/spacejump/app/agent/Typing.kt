// New in the private build of Jarvis (2026-12-22). See MODIFICATIONS.md.
package com.spacejump.app.agent

/**
 * "Type 45812 in the employee id field": what to type, and which field it belongs in, worked out
 * without the model, so an ordinary identifier goes in even when the model is being careful.
 *
 * The line Jarvis keeps is about the field, not about the text: a password, PIN, one-time code or
 * card number is never typed, and everything else the user asks for is, an employee ID, a
 * customer number, a phone number, a user name and an address included.
 */
object Typing {

    /** [text] goes into [field], when the request named one ("the employee id box"). */
    data class Ask(val text: String, val field: String?)

    private val verbs = setOf("type", "enter", "fill", "write", "insert", "paste")
    private val leadWords = setOf("please", "just", "now", "kindly", "can", "could", "you", "i", "want", "to", "need", "like", "let", "me")
    /** Words that end a Telugu request and carry nothing: "45812 type cheyyi". */
    private val afterVerb = setOf(
        "chey", "cheyi", "cheyyi", "cheyu", "cheyandi", "cheyara", "chesi", "ra", "andi", "please", "bro",
        "now", "just", "konchem", "oka", "sari",
    )

    /** Words that name the field rather than belong to the value. */
    private val fieldWords = setOf(
        "my", "the", "a", "an", "employee", "emp", "staff", "id", "userid", "user", "username", "user", "name",
        "phone", "mobile", "number", "no", "email", "mail", "reference", "ref", "customer", "roll", "reg",
        "registration", "account", "aadhaar", "aadhar", "pan", "code", "field", "box", "column", "is", "=",
    )
    private val boxWords = setOf("field", "box", "column", "bar")
    /** Requests that only look like typing: they send or search, and the model handles them. */
    private val notTyping = setOf(
        "message", "messages", "send", "search", "mail", "comment", "post", "reply", "tweet", "status",
        "story", "caption", "review", "question", "ask",
    )
    private val teluguVerbs = setOf(
        "type", "typechey", "typecheyi", "typecheyandi", "typecheyu", "taip", "taipu", "taipchey", "taipcheyi",
        "rayi", "raayi", "rayandi", "nimpu", "nimpandi", "petu", "petandi",
    )

    /** The typing request in [goal], or null when it isn't plainly one. */
    fun parse(goal: String): Ask? {
        val all = Words.of(goal)
        if (all.isEmpty()) return null
        if (Telugu.has(goal)) return telugu(goal)
        val at = all.indexOfFirst { it in verbs }
        if (at < 0) return null
        val before = all.take(at)
        val after = all.drop(at + 1)
        if (before.size > 5) return null
        // "employee id 45812 type cheyyi": the verb is last, so what comes before it is the value.
        if (after.isEmpty()) return build(before)
        // "type 45812", "please type 45812": only politeness before the verb.
        if (before.all { it in leadWords || it in fieldWords }) return build(after)
        // "employee id 45812 type cheyyi": the Telugu verb ending adds nothing.
        val tail = after.filter { it !in afterVerb }
        if (tail.isEmpty()) return build(before)
        // The verb sits in the middle: the value is split around it.
        return build(before + tail)
    }

    /** Telugu puts the verb last: "employee id 45812 type cheyyi". */
    private fun telugu(goal: String): Ask? {
        val loose = Telugu.words(goal)
        if (loose.isEmpty()) return null
        val at = loose.indexOfLast { it in teluguVerbs }
        if (at < 0) return null
        val before = loose.take(at).filter { it !in leadWords }
        val after = loose.drop(at + 1).filter { it !in leadWords }
        // The verb is last, or the words after it are the value ("type cheyyi 45812").
        // Words here are rough Latin spellings, so only a number is safe to type from them.
        return build(if (before.isNotEmpty()) before else after)?.takeIf { a -> !Telugu.has(goal) || a.text.any { it.isDigit() } }
    }

    private fun build(words: List<String>): Ask? {
        var rest = words.filter { it.isNotEmpty() }
        if (rest.isEmpty()) return null
        // A field named at the end: "... in the employee id field".
        var field: String? = null
        val at = rest.indexOfLast { it == "in" || it == "into" || it == "on" || it == "inside" }
        // Only when what follows really names a box: "I am on the way" is all text.
        if (at > 0 && at < rest.lastIndex &&
            rest.drop(at + 1).let { tail -> tail.all { it in fieldWords || it in boxWords } || tail.last() in boxWords }
        ) {
            field = rest.drop(at + 1).joinToString(" ")
            rest = rest.take(at)
        }
        // The field named at the front: "employee id 45812".
        val named = mutableListOf<String>()
        while (rest.isNotEmpty() && rest.first() in fieldWords) {
            named += rest.first()
            rest = rest.drop(1)
        }
        if (field == null && named.isNotEmpty()) field = named.joinToString(" ")
        // A number with a name in front of it: "employi aidi 45812", where the name is the field.
        if (field == null) {
            val firstDigit = rest.indexOfFirst { w -> w.any { it.isDigit() } }
            if (firstDigit in 1..3 && rest.take(firstDigit).all { w -> w.all { !it.isDigit() } }) {
                field = rest.take(firstDigit).joinToString(" ")
                rest = rest.drop(firstDigit)
            }
        }
        val text = rest.joinToString(" ").trim()
        if (text.isEmpty()) return null
        // Only identifiers and single words skip the model. Sentences go to it, which keeps them whole.
        if (text.none { it.isDigit() } && Words.of(text).size > 1) return null
        if (Words.of(text).any { it in notTyping }) return null
        return Ask(text, field)
    }

    /** Words that make a field a secret, wherever they appear in its name. */
    private val secret = setOf(
        "password", "passwords", "passcode", "passwd", "pwd", "otp", "cvv", "cvc", "mpin", "upin",
        "pin", "pins",
    )

    /**
     * Whether [name] is a field Jarvis must not type into: a password, a PIN, a one-time code or a
     * card number. A postal PIN code is not a secret, and an employee ID never is.
     */
    fun secretField(name: String, password: Boolean = false): Boolean {
        if (password) return true
        val w = Words.of(name)
        if (w.isEmpty()) return false
        val s = w.joinToString(" ")
        if (w.any { it in secret }) {
            // "pin code" and "postal pin" are addresses; "upi pin" and "atm pin" are secrets.
            val address = w.contains("code") || w.contains("postal") || w.contains("zip") || w.contains("pincode")
            if (!(w.contains("pin") && address)) return true
        }
        if (s.contains("one time") || s.contains("security code") || s.contains("verification code")) return true
        if (s.contains("card number") || s.contains("card no") || s.contains("debit card") || s.contains("credit card")) return true
        return false
    }

    /** The plain words Jarvis says when the field it was asked to fill is a secret one. */
    fun refuse(): String = "That looks like a password or PIN field, so please type it yourself. Then tell me what's next."
}
