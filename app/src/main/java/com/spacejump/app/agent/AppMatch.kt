// Changed for the private build of Jarvis (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.agent

/**
 * Finds an installed app from the name the user said. Speech gets app names wrong in every
 * direction: an English recognizer hears "yutub", "watsapp" or "instgram"; the Telugu model
 * writes the same names in Telugu letters ("యూట్యూబ్"); and people say a part of a name
 * ("play store", "hotstar") or another name for the app entirely ("gpay", "tez").
 *
 * So a name is tried several ways, cheapest first: exactly as said, then by how it sounds, then
 * by its consonants (which is how a Telugu spelling and a Latin one meet), then word by word
 * against the parts of each label.
 */
object AppMatch {

    data class App(val label: String, val pkg: String)

    sealed interface Result {
        data class Found(val app: App) : Result
        data class Unsure(val choices: List<App>) : Result
        data object None : Result
    }

    /** Other names people use for common apps, by package, because their labels differ by phone. */
    private val aliases = mapOf(
        "com.google.android.apps.nbu.paisa.user" to setOf("googlepay", "gpay", "gpe", "tez"),
        "com.android.vending" to setOf("playstore", "googleplay", "googleplaystore", "play"),
        "com.google.android.apps.maps" to setOf("googlemaps", "googlemap", "maps", "map"),
        "com.whatsapp" to setOf("whatsapp", "watsapp", "whatsup", "watsap", "whatsap"),
        "com.whatsapp.w4b" to setOf("whatsappbusiness", "wabusiness"),
        "com.phonepe.app" to setOf("phonepe", "phonepay", "phonepay"),
        "net.one97.paytm" to setOf("paytm", "paytym"),
        "com.google.android.youtube" to setOf("youtube", "yt"),
        "com.google.android.dialer" to setOf("phone", "dialer", "phoneapp"),
        "com.google.android.apps.photos" to setOf("photos", "googlephotos"),
        "com.google.android.gm" to setOf("gmail", "mail", "googlemail"),
        "com.google.android.apps.youtube.music" to setOf("youtubemusic", "ytmusic", "music"),
        "com.instagram.android" to setOf("instagram", "insta", "ig", "instgram"),
        "com.facebook.katana" to setOf("facebook", "fb"),
        "com.facebook.orca" to setOf("messenger", "facebookmessenger"),
        "org.telegram.messenger" to setOf("telegram", "tg"),
        "com.twitter.android" to setOf("twitter", "x", "xapp"),
        "com.google.android.apps.docs" to setOf("drive", "googledrive"),
        "com.google.android.apps.nbu.files" to setOf("files", "filemanager"),
        "com.android.chrome" to setOf("chrome", "browser", "googlechrome"),
        "com.google.android.googlequicksearchbox" to setOf("google", "search", "assistant"),
        "com.hotstar.android" to setOf("hotstar", "disneyhotstar", "disneyplushotstar"),
        "com.netflix.mediaclient" to setOf("netflix"),
        "com.amazon.avod.thirdpartyclient" to setOf("primevideo", "amazonprime"),
        "com.spotify.music" to setOf("spotify"),
        "com.truecaller" to setOf("truecaller"),
        "com.linkedin.android" to setOf("linkedin"),
        "com.google.android.apps.meetings" to setOf("meet", "googlemeet"),
        "us.zoom.videomeetings" to setOf("zoom"),
        "com.microsoft.teams" to setOf("teams", "msteams"),
        "com.google.android.calendar" to setOf("calendar", "googlecalendar"),
        "com.google.android.keep" to setOf("keep", "notes", "googlenotes"),
        "com.google.android.apps.messaging" to setOf("messages", "sms", "googlesms"),
        "in.amazon.mShop.android.shopping" to setOf("amazon", "amazonindia"),
        "com.flipkart.android" to setOf("flipkart", "fk"),
        "com.myntra.android" to setOf("myntra"),
        "com.meesho.supply" to setOf("meesho"),
        "com.application.zomato" to setOf("zomato"),
        "in.swiggy.android" to setOf("swiggy"),
        "com.bookmyshow" to setOf("bookmyshow", "bms"),
        "com.ubercab" to setOf("uber"),
        "com.olacabs.customer" to setOf("ola", "olacabs"),
        "com.rapido.passenger" to setOf("rapido"),
        "cris.org.in.prs.ima" to setOf("irctc", "irctcrailconnect"),
        "in.org.npci.upiapp" to setOf("bhim", "bhimupi"),
        "com.google.android.apps.wellbeing" to setOf("wellbeing", "digitalwellbeing"),
        "com.android.settings" to setOf("settings", "phone settings"),
        "com.android.camera" to setOf("camera"),
        "com.google.android.apps.gallery" to setOf("gallery"),
    )

    /** Words people add after an app's name that aren't part of it. */
    private val trailing = setOf("app", "apps", "application", "map", "please", "bro", "now", "ni", "nu", "yap", "yaap")

    fun find(said: String, apps: List<App>): Result {
        val words = Words.of(Telugu.toLatin(said))
        if (words.isEmpty() || apps.isEmpty()) return Result.None
        val tries = buildList {
            add(words)
            var w = words
            while (w.size > 1 && w.last() in trailing) {
                w = w.dropLast(1)
                add(w)
            }
        }
        // Exactly as said: "youtube", "insta" for Instagram, "gpay".
        for (t in tries) exact(t.joinToString(""), apps)?.let { return it }
        // By how it sounds: "watsapp", "yutube", "phonepay".
        for (t in tries) {
            val r = closest(t.joinToString(""), apps)
            if (r != Result.None) return r
        }
        // By its consonants, which is how a Telugu spelling and a Latin one meet: "యూట్యూబ్",
        // "yutyub" and "youtube" all come out as "Vtb".
        for (t in tries) {
            val r = bySkeleton(t.joinToString(""), apps)
            if (r != Result.None) return r
        }
        // Word by word, so a part of a label or an extra word still lands: "open the play store".
        for (t in tries) {
            val r = byWord(t, apps)
            if (r != Result.None) return r
        }
        return Result.None
    }

    /** Every name an app answers to: its label, the names people use for it, and the parts of both. */
    private fun names(app: App): List<String> = listOf(app.label) + aliases[app.pkg].orEmpty()

    /** An English app name written in Telugu script: compare the consonants only. */
    private fun bySkeleton(want: String, apps: List<App>): Result {
        val w = Telugu.skeleton(want)
        if (w.length < 3) return Result.None
        val same = apps.filter { app -> names(app).any { Telugu.skeleton(it) == w } }.distinctBy { it.pkg }
        val near = same.ifEmpty {
            if (w.length < 5) emptyList()
            else apps.filter { app -> names(app).any { distance(Telugu.skeleton(it), w) <= 1 } }.distinctBy { it.pkg }
        }
        return when (near.size) {
            0 -> Result.None
            1 -> Result.Found(near.first())
            else -> Result.Unsure(shortest(near).take(3))
        }
    }

    /**
     * Every word of what was said against the words of each app's name: "play store" finds
     * Play Store, and "google pay" does not, because "pay" is not part of any name it has.
     */
    private fun byWord(words: List<String>, apps: List<App>): Result {
        val wanted = words.filter { it.length >= 3 && it !in stopWords }.distinct()
        if (wanted.isEmpty()) return Result.None
        val scored = apps.mapNotNull { app ->
            val parts = names(app).flatMap { Words.of(it) }.filter { it.length >= 2 }.distinct()
            var score = 0
            for (w in wanted) {
                val sw = sound(w)
                val kw = Telugu.skeleton(w)
                val hit = parts.any { p ->
                    p == w || sound(p) == sw || (kw.length >= 3 && Telugu.skeleton(p) == kw)
                }
                // One word that is not part of the name means this is not the app meant.
                if (!hit) return@mapNotNull null
                score++
            }
            app to score
        }
        if (scored.isEmpty()) return Result.None
        val top = scored.maxOf { it.second }
        val best = scored.filter { it.second == top }.map { it.first }.distinctBy { it.pkg }
        if (best.size == 1) return Result.Found(best.first())
        // "play" fits Play Store and Play Games: the shorter name is the one meant.
        val shortest = shortest(best)
        val head = squash(shortest.first().label)
        return if (best.all { squash(it.label).startsWith(head) }) Result.Found(shortest.first())
        else Result.Unsure(shortest.take(3))
    }

    /** Words in a spoken name that belong to no app label. */
    private val stopWords = setOf("the", "and", "my", "please", "app", "apps", "application", "on", "in", "for", "to", "of", "open", "launch", "start")

    private fun shortest(apps: List<App>) = apps.sortedBy { it.label.length }

    /** The installed apps whose names are nearest to any word or pair of words in [text]. */
    fun nearest(text: String, apps: List<App>, limit: Int): List<App> {
        val words = Words.of(Telugu.toLatin(text))
        if (words.isEmpty()) return emptyList()
        val grams = buildList {
            for (n in 1..3) for (i in 0..words.size - n) add(words.subList(i, i + n).joinToString(""))
        }.filter { it.length >= 3 }.distinct()
        return apps.mapNotNull { app ->
            val have = sound(app.label)
            if (have.length < 2) return@mapNotNull null
            val best = grams.minOf { g ->
                val bySound = ratio(sound(g), have)
                val gk = Telugu.skeleton(g)
                val hk = Telugu.skeleton(app.label)
                val byShape = if (gk.length >= 2 && hk.length >= 2) distance(gk, hk).toDouble() / maxOf(gk.length, hk.length) else 1.0
                minOf(bySound, byShape)
            }
            if (best <= 0.4) app to best else null
        }.sortedWith(compareBy({ it.second }, { it.first.label.length })).take(limit).map { it.first }
    }

    private fun exact(want: String, apps: List<App>): Result? {
        if (want.isEmpty()) return null
        apps.firstOrNull { aliases[it.pkg]?.contains(want) == true }?.let { return Result.Found(it) }
        val ranked = apps.mapNotNull { app ->
            val have = squash(app.label)
            val score = when {
                have == want -> 0
                have.startsWith(want) && want.length >= 3 -> 1
                want.startsWith(have) && have.length >= 3 && want.length - have.length <= 3 -> 2
                have.contains(want) && want.length >= 4 -> 3
                else -> null
            }
            score?.let { it to app }
        }
        val bestScore = ranked.minOfOrNull { it.first } ?: return null
        val top = ranked.filter { it.first == bestScore }.map { it.second }.distinctBy { it.pkg }.sortedBy { it.label.length }
        if (bestScore == 0) return Result.Found(top.first())
        val shortest = squash(top.first().label)
        // "youtub" fits both YouTube and YouTube Music: the shorter one is the one meant.
        return if (top.all { squash(it.label).startsWith(shortest) }) Result.Found(top.first()) else Result.Unsure(top.take(3))
    }

    private fun closest(want: String, apps: List<App>): Result {
        val w = sound(want)
        if (w.length < 4) return Result.None
        val scored = apps.mapNotNull { app ->
            val have = sound(app.label)
            if (have.isEmpty()) return@mapNotNull null
            val d = distance(w, have)
            if (d <= allowed(maxOf(w.length, have.length))) app to d else null
        }.sortedBy { it.second }
        if (scored.isEmpty()) return Result.None
        val best = scored.first()
        val ties = scored.filter { it.second == best.second }.map { it.first }.distinctBy { it.pkg }
        return if (ties.size == 1) Result.Found(best.first()) else Result.Unsure(shortest(ties).take(3))
    }

    /** Letters that may differ: none on short names, about one in four on long ones. */
    private fun allowed(length: Int): Int = if (length < 6) 0 else length / 4

    private fun ratio(a: String, b: String): Double =
        if (a.isEmpty() || b.isEmpty()) 1.0 else distance(a, b).toDouble() / maxOf(a.length, b.length)

    fun squash(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** A rough spelling-by-sound, so "ee" and "i", or "w" and "v", count as the same. */
    fun sound(s: String): String {
        var t = squash(s)
        for ((from, to) in digraphs) t = t.replace(from, to)
        for ((from, to) in singles) t = t.replace(from, to)
        val out = StringBuilder()
        for (c in t) if (out.isEmpty() || out.last() != c) out.append(c)
        return out.toString()
    }

    private val digraphs = listOf(
        "ch" to "c", "sh" to "s", "th" to "t", "dh" to "d", "bh" to "b", "kh" to "k", "gh" to "g",
        "ph" to "f", "ck" to "k", "ee" to "i", "ea" to "i", "oo" to "u", "ou" to "u",
    )
    private val singles = listOf("w" to "v", "y" to "i", "z" to "s", "q" to "k")

    /** How many letters must change to turn [a] into [b]. */
    fun distance(a: String, b: String): Int {
        if (a == b) return 0
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev
            prev = cur
            cur = t
        }
        return prev[b.length]
    }
}
