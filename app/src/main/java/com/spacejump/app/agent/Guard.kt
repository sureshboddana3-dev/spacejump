package com.spacejump.app.agent

import com.spacejump.app.model.Element
import com.spacejump.app.model.Move
import com.spacejump.app.model.Screen

/**
 * Decides, without the model, when a move needs the countdown before it runs: anything that
 * spends money, sends something to other people, or destroys data.
 */
object Guard {
    private val money = listOf(
        "pay", "pay now", "buy", "buy now", "purchase", "checkout", "check out", "place order", "confirm order",
        "transfer", "send money", "donate", "subscribe", "recharge", "proceed to pay", "book now",
        "confirm booking", "upgrade", "add money",
    ).map { Words.of(it) }

    private val outgoing = listOf(
        "send", "post", "publish", "tweet", "reply", "comment", "submit", "upload", "share post",
    ).map { Words.of(it) }

    /**
     * The words that make typing-then-submit a send. "Submit" is not one of them: an ordinary form
     * (an employee ID, a booking reference) has a Submit button, and typing into it is what the
     * user asked for. A tap on Submit after a message was typed is still a send: see [tapRisk].
     */
    private val sending = listOf(
        "send", "post", "publish", "tweet", "reply", "comment", "upload", "share post",
    ).map { Words.of(it) }

    /** Starting a call reaches another person, like sending a message. */
    private val calling = listOf(
        "call", "voice call", "video call", "audio call", "dial", "start call", "call now",
    ).map { Words.of(it) }

    private val destructive = listOf(
        "delete", "remove", "uninstall", "erase", "clear all", "clear data", "reset", "block",
        "unfollow", "sign out", "log out", "logout", "deactivate", "discard",
    ).map { Words.of(it) }

    private val chatApps = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.instagram.android",
        "com.google.android.apps.messaging", "com.google.android.gm", "com.twitter.android",
        "com.facebook.orca", "com.facebook.katana", "com.linkedin.android", "com.discord",
        "com.snapchat.android", "com.microsoft.teams", "com.Slack",
    )

    private val moneyApps = setOf(
        "com.phonepe.app", "com.google.android.apps.nbu.paisa.user", "net.one97.paytm",
        "in.org.npci.upiapp", "in.amazon.mShop.android.shopping", "com.flipkart.android",
        "com.application.zomato", "in.swiggy.android", "com.myntra.android", "com.bigbasket.mobileapp",
    )

    private val moneyAppConfirm = listOf("proceed", "continue", "confirm", "next", "done").map { Words.of(it) }

    private const val LONGEST_BUTTON_NAME = 8

    private val pinScreens = listOf("upi pin", "mpin", "enter pin", "enter your pin", "atm pin", "transaction pin", "card pin")
        .map { Words.of(it) }

    /** A screen where the user must take over, such as a UPI or card PIN entry. */
    fun handBack(screen: Screen): String? {
        val all = screen.elements.flatMap { Words.of(it.name) + listOf("|") }
        return if (pinScreens.any { Words.containsPhrase(all, it) }) "Enter your PIN yourself. Then tell me what's next." else null
    }

    private val paymentScreens = listOf(
        "upi pin", "upi id", "upi payment", "pay via upi", "pay using upi", "enter cvv",
        "card number", "payment method", "select payment", "pay now", "confirm payment",
        "proceed to pay", "amount payable", "complete payment", "place order", "checkout",
        "యూపీఐ పిన్", "UPI పిన్", "యూపీఐ PIN", "ఇప్పుడే చెల్లించండి",
        "చెల్లింపు పద్ధతి", "చెల్లింపును నిర్ధారించండి", "కార్డ్ నంబర్",
    ).map { Words.of(it) }

    private val paymentTargets = money + listOf(
        "upi", "payment", "payments", "gpay", "google pay", "phonepe", "phone pe", "paytm",
        "bhim", "paynow", "send cash", "scan and pay",
        "చెల్లించండి", "చెల్లింపు", "డబ్బు పంపండి", "డబ్బులు పంపండి", "యూపీఐ",
        "గూగుల్ పే", "ఫోన్‌పే", "పేటీఎం",
    ).map { Words.of(it) }

    private fun labels(e: Element) = Words.of(e.name) + listOf("|") + Words.of(e.ref)

    fun paymentScreen(elements: List<Element>): Boolean = elements.any { e ->
        val words = labels(e)
        pinScreens.any { Words.containsPhrase(words, it) } ||
            paymentScreens.any { Words.containsPhrase(words, it) }
    }

    fun paymentAction(move: Move, screen: Screen): Boolean {
        if (paymentScreen(screen.elements)) return true
        val candidates = when (move) {
            is Move.Tap -> listOfNotNull(screen.element(move.id))
            is Move.TapAt -> screen.elements.filter { it.contains(screen.px(move.gx), screen.py(move.gy)) }
            is Move.Type -> if (move.submit) screen.elements else screen.elements.filter { it.editable }
            else -> emptyList()
        }
        return candidates.any { e ->
            val words = labels(e)
            paymentTargets.any { Words.containsPhrase(words, it) }
        }
    }

    /** Moves Jarvis never makes: changing itself, or turning off its own Accessibility access. */
    fun forbidden(move: Move, screen: Screen, selfPkg: String): String? {
        val touches = move is Move.Tap || move is Move.TapAt || move is Move.Type
        if (!touches) return null
        val target = screen.targetOf(move)
        if (screen.pkg == selfPkg || target?.pkg == selfPkg) return "Jarvis doesn't change its own settings"
        if (screen.pkg.contains("settings") || target?.pkg?.contains("settings") == true) {
            // The app is called Jarvis now; "spacejump" stays in the check so an older label is
            // refused too.
            val named = target?.name?.lowercase()?.filter { it.isLetter() }.orEmpty()
            if (target != null && (named.contains("jarvis") || named.contains("spacejump"))) {
                return "Jarvis doesn't change its own Accessibility access"
            }
        }
        return null
    }

    /** The short line for a step that needs the user's yes, or null when it can just run. */
    fun check(move: Move, screen: Screen): String? = review(move, screen)?.summary

    /**
     * Whether [move] needs the user's yes before it runs, and how to ask. [typed] is the text typed
     * a moment ago in the same app, shown as the message when a Send button is tapped.
     */
    fun review(move: Move, screen: Screen, typed: String? = null): Approval? {
        val app = screen.appLabel.substringBefore(" (").trim().ifEmpty { null }
        val to = move.recipient
        return when (move) {
            is Move.Type -> {
                if (!move.submit && !move.markedSensitive) return null
                if (!move.markedSensitive && !sendsOnSubmit(screen)) return null
                Approval(Risk.SEND, move.text, to, app, move.text)
            }
            is Move.Tap, is Move.TapAt -> {
                val target = screen.targetOf(move)
                val risk = target?.let { tapRisk(it, screen) } ?: if (move.markedSensitive) Risk.SENSITIVE else return null
                val name = target?.let { it.name.ifEmpty { it.ref } }?.take(40)?.ifEmpty { null } ?: "this"
                val body = if (risk == Risk.SEND || risk == Risk.POST) typed?.take(MAX_BODY) else null
                Approval(risk, name, to, app, body)
            }
            else -> null
        }
    }

    private const val MAX_BODY = 300

    private val posting = listOf("post", "publish", "tweet", "upload", "share post", "comment").map { Words.of(it) }

    private fun tapRisk(target: Element, screen: Screen): Risk? {
        if (target.editable || target.toggle) return null
        val nameWords = Words.of(target.name).takeIf { it.size <= LONGEST_BUTTON_NAME } ?: emptyList()
        val refWords = Words.of(target.ref)
        fun hits(group: List<List<String>>) = group.any { Words.containsPhrase(nameWords, it) || Words.containsPhrase(refWords, it) }
        return when {
            hits(money) -> Risk.MONEY
            hits(calling) -> Risk.CALL
            hits(posting) -> Risk.POST
            hits(outgoing) -> Risk.SEND
            hits(destructive) -> Risk.DESTROY
            (screen.pkg in moneyApps || target.pkg in moneyApps) && moneyAppConfirm.any { Words.containsPhrase(nameWords, it) } -> Risk.MONEY
            else -> null
        }
    }

    private fun sendsOnSubmit(screen: Screen): Boolean {
        if (screen.pkg in chatApps || screen.pkgs.any { it in chatApps }) return true
        return screen.elements.any { e ->
            val w = Words.of(e.name) + Words.of(e.ref)
            sending.any { Words.containsPhrase(w, it) } || money.any { Words.containsPhrase(w, it) }
        }
    }
}
