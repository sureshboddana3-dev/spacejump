package com.spacejump.app

import com.spacejump.app.agent.AppMatch
import com.spacejump.app.agent.FastPath
import com.spacejump.app.agent.Pilot
import com.spacejump.app.agent.ShortWords
import com.spacejump.app.model.ApiKeys
import com.spacejump.app.model.Element
import com.spacejump.app.model.Move
import com.spacejump.app.model.ModelPlanner
import com.spacejump.app.model.Net
import com.spacejump.app.model.PlanRequest
import com.spacejump.app.model.Planner
import com.spacejump.app.model.Provider
import com.spacejump.app.model.Screen
import com.spacejump.app.phone.PhoneControl
import com.spacejump.app.phone.SearchEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test

/**
 * The user's own session logs from phone tests (Combined Tests 7 and 10), replayed. Each test is
 * one thing that went wrong there, so it can't come back unnoticed.
 */
class ReplayTest {

    /** A launcher that opens apps, and a camera whose screen looks the same after the shutter. */
    private class Phone : PhoneControl {
        var front = "launcher"
        val done = mutableListOf<Move>()
        var shutterPresses = 0
        private var n = 0L

        override suspend fun capture(): Screen {
            val els = if (front == "camera") {
                // The shutter has no name on many camera apps; the rest of the screen never changes.
                listOf(Element(17, "button", "", "", 420, 1600, 580, 1760, editable = false, toggle = false)) +
                    (1..10).map { Element(it, "text", "Mode $it", "", it * 80, 1500, it * 80 + 70, 1550, editable = false, toggle = false) }
            } else {
                (1..12).map { Element(it, "text", "$front item $it", "", 0, it * 100, 1000, it * 100 + 90, editable = false, toggle = false) }
            }
            return Screen(1000, 2000, els, front, front, keyboard = false, takenAt = ++n)
        }

        override suspend fun perform(move: Move, screen: Screen) {
            done.add(move)
            if (move is Move.Launch) front = move.app.lowercase()
            if (front == "camera" && screen.targetOf(move)?.id == 17) shutterPresses++
        }

        override suspend fun fingerprint(): Int = capture().fingerprint
        override suspend fun waitQuiet() = Unit
        override suspend fun installedApps() = listOf(
            AppMatch.App("Camera", "camera"), AppMatch.App("Swiggy", "in.swiggy.android"), AppMatch.App("Maps", "maps"),
        )
    }

    private class Scripted(private val script: (PlanRequest) -> List<Move>) : Planner {
        override val name = "script"
        val requests = mutableListOf<PlanRequest>()
        override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
            requests.add(request)
            script(request).forEach { onMove(it) }
        }
    }

    private fun session(phone: PhoneControl, planner: Planner, body: suspend (Pilot, List<String>, List<String>) -> Unit) = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val logs = mutableListOf<String>()
        val said = mutableListOf<String>()
        val pilot = Pilot(
            phone = phone, planner = planner, scope = scope, onStatus = {}, log = { logs.add(it) },
            selfPkg = "com.spacejump.app", clock = { System.nanoTime() / 1_000_000 }, speak = { said.add(it) },
        )
        try {
            body(pilot, logs, said)
        } finally {
            pilot.shutdown()
            scope.cancel()
        }
    }

    private suspend fun waitUntil(test: () -> Boolean) {
        repeat(400) {
            if (test()) return
            delay(10)
        }
    }

    /** Test 10, 09:55:42: "open the camera" waited 13.6 s for the AI. It needs no AI at all. */
    @Test fun openTheCameraWithFillersNeedsNoAi() {
        val phone = Phone()
        val planner = Scripted { listOf(Move.Finish("should not be asked")) }
        session(phone, planner) { pilot, logs, _ ->
            pilot.onHeard("Uh, okay. Can you please open the camera?", final = true)
            waitUntil { logs.any { it.startsWith("Done") } }
            assertEquals(listOf<Move>(Move.Launch("camera")), phone.done)
            assertTrue("the AI wasn't asked", planner.requests.isEmpty())
        }
    }

    /** The phrasings people use for "open X", all understood the same way. */
    @Test fun manyWaysOfSayingOpen() {
        val ways = listOf(
            "open camera", "open the camera", "Uh, okay. Can you please open the camera?", "could you open camera for me",
            "hey spacejump open the camera app", "please open camera now", "umm can you open camera please",
            "I want to open the camera", "go ahead and open camera", "okay so open camera quickly", "launch camera",
            "can you start the camera", "yeah open camera bro",
        )
        for (w in ways) assertEquals(w, FastPath.Ask.Open("camera"), FastPath.parse(w)?.let { (it as FastPath.Ask.Open).copy(app = it.app.lowercase()) })
        // More than one thing to do still goes to the AI.
        assertNull(FastPath.parse("open the camera and send the photo to Amma"))
        assertNull(FastPath.parse("can you please order biryani"))
    }

    /** Test 10, 09:56:11: "take a picture" pressed the shutter twice. One press, then done. */
    @Test fun oneShutterPressForOnePicture() {
        val phone = Phone()
        phone.front = "camera"
        val planner = Scripted { req ->
            if (req.history.isEmpty()) listOf(Move.Tap(17), Move.Finish("Took a picture"))
            else listOf(Move.TapAt(500, 840))
        }
        session(phone, planner) { pilot, logs, _ ->
            pilot.onHeard("Okay, take a picture.", final = true)
            waitUntil { logs.any { it.startsWith("Done") || it.startsWith("Gave up") } }
            assertEquals(1, phone.shutterPresses)
            assertTrue(logs.joinToString("\n"), logs.any { it.startsWith("Done") })
        }
    }

    /** Test 10, 09:56:04: "done?" was heard as "Damn!". Alone, it's taken as "done" and answered without a new task. */
    @Test fun damnAloneMeansDone() {
        val steer = ShortWords.expected(asking = false, paused = false)
        val none: (String) -> Boolean = { false }
        assertEquals("done", ShortWords.soundsLike("Damn!", steer, none))
        assertEquals("stop", ShortWords.soundsLike("Stab.", steer, none))
        // Longer sentences, words that mean something, and real commands stay as heard.
        assertNull(ShortWords.soundsLike("open damn app", steer, none))
        assertNull(ShortWords.soundsLike("Down", steer) { it == "down" })
        assertNull(ShortWords.soundsLike("done", steer, none))
        // A one-letter sound key is too little to go on: "nine" is not taken as "no".
        assertNull(ShortWords.soundsLike("nine", steer, none))
        // While it asks a yes-or-no question, only yes and no are expected.
        assertNull(ShortWords.soundsLike("Damn!", ShortWords.expected(asking = true, paused = false), none))
        val phone = Phone()
        val planner = Scripted { listOf(Move.Finish("ok")) }
        session(phone, planner) { pilot, logs, said ->
            pilot.onHeard("Damn!", final = true)
            delay(200)
            assertTrue("no task started", planner.requests.isEmpty())
            assertTrue(said.isNotEmpty())
        }
    }

    /** Test 10: every sound paused the work. Fillers are ignored and the work goes on. */
    @Test fun fillersAreIgnored() {
        assertTrue(ShortWords.onlyFiller("Uh, okay."))
        assertTrue(ShortWords.onlyFiller("hmm"))
        assertFalse(ShortWords.onlyFiller("okay take a picture"))
        assertTrue(ShortWords.startsAHold("stop it"))
        assertTrue(ShortWords.startsAHold("not that one"))
        assertFalse(ShortWords.startsAHold("uh okay"))
    }

    /** Test 10, 09:57:31: Swiggy's search box takes text but doesn't say it's editable. It's found anyway. */
    @Test fun aSearchBoxThatHidesItselfIsFound() {
        val views = listOf(
            SearchEntry.View("Back", "", "", "", editable = false, top = 200, width = 80, height = 80),
            SearchEntry.View("", "Search for restaurants and food", "", "", editable = false, top = 200, width = 700, height = 90, focused = true, takesText = true),
            SearchEntry.View("Biryani", "", "", "", editable = false, top = 500, width = 300, height = 80),
        )
        assertEquals(1, SearchEntry.field(views))
    }

    /** Test 10: AI Studio's new keys start with "AQ." and must work; the log never shows any part of a key. */
    @Test fun newGoogleKeysAreAcceptedAndNeverLogged() {
        assertEquals(ApiKeys.Kind.GOOGLE, ApiKeys.kind("AQ.Ab8RN6Lexample"))
        val line = ApiKeys.describe("gsk_" + "a".repeat(52), ApiKeys.Kind.OPENROUTER)
        assertFalse(line, line.contains("gsk_") || line.contains("aaaa"))
        assertTrue(line, line.contains("Groq"))
    }

    /** If Google turns down the key in the Bearer form, the request is tried again with Google's own header. */
    @Test fun googleKeyHeaderFallback() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"ACCESS_TOKEN_TYPE_UNSUPPORTED"}}"""))
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n")
        )
        server.start()
        try {
            val planner = ModelPlanner(
                "gemini-3.5-flash-lite", "AQ.testkey", Provider.GEMINI, server.url("/chat").toString(),
                Net.client(2, 2, setOf("127.0.0.1", "localhost")),
            )
            val moves = mutableListOf<Move>()
            runBlocking { planner.plan(
                PlanRequest("open youtube", false, emptyList(), Screen(1000, 2000, emptyList(), "Home", "launcher", false, 1L))
            ) { moves.add(it) } }
            assertEquals("Bearer AQ.testkey", server.takeRequest().getHeader("Authorization"))
            val second = server.takeRequest()
            assertEquals("AQ.testkey", second.getHeader("x-goog-api-key"))
            assertNull(second.getHeader("Authorization"))
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    /**
     * Swiggy as the screen method sees it: home with a search bar that only opens the search page,
     * a search page whose box is ready a moment after it opens, results, a menu, the cart.
     */
    private class SwiggyPhone : PhoneControl {
        var page = "home"
        var settled = true
        var typed = ""
        var inCart = 0
        val taps = mutableListOf<String>()
        private var n = 0L

        private fun el(id: Int, role: String, name: String, top: Int, editable: Boolean = false) =
            Element(id, role, name, "", 40, top, 1040, top + 120, editable = editable, toggle = false)

        override suspend fun capture(): Screen {
            val els = when (page) {
                "home" -> listOf(el(1, "button", "Search for \u2018Biryani\u2019", 200), el(2, "text", "Offers for you", 400))
                "search" -> listOf(el(1, "button", "Back", 200), el(2, "field", typed.ifEmpty { "Search for restaurants and food" }, 200, editable = true))
                "results" -> listOf(el(1, "text", "Results for $typed", 200), el(2, "button", "Paradise Biryani, 4.4 stars, 30 mins", 400), el(3, "button", "Behrouz Biryani", 600))
                "menu" -> listOf(el(1, "text", "Paradise Biryani", 200), el(2, "text", "Chicken Dum Biryani, 349 rupees", 400), el(3, "button", "ADD", 400)) +
                    if (inCart > 0) listOf(el(4, "button", "$inCart item added. View Cart", 1800)) else emptyList()
                else -> listOf(el(1, "text", "Cart: Chicken Dum Biryani x$inCart", 200), el(2, "button", "Proceed to Pay", 1800))
            } + (10..18).map { el(it, "text", "$page line $it", 700 + it * 50) }
            return Screen(1080, 2400, els, "Swiggy ($page)", "in.swiggy.android", keyboard = page == "search", takenAt = ++n)
        }

        override suspend fun perform(move: Move, screen: Screen) {
            when (move) {
                is Move.Tap -> {
                    val name = screen.element(move.id)?.name.orEmpty()
                    taps.add(name)
                    when {
                        page == "home" && name.startsWith("Search") -> { page = "search"; settled = false }
                        page == "results" && name.startsWith("Paradise") -> page = "menu"
                        page == "menu" && name == "ADD" -> inCart++
                        page == "menu" && name.contains("View Cart") -> page = "cart"
                        name == "Proceed to Pay" -> error("payment must never be tapped without the user")
                    }
                }
                is Move.Type -> {
                    // The exact failure from the phone log: typing before the search page has settled.
                    if (page != "search" || !settled) throw com.spacejump.app.phone.PhoneException("No text field is selected: tap one first")
                    typed = move.text
                    if (move.submit) page = "results"
                }
                else -> Unit
            }
        }

        override suspend fun fingerprint(): Int = capture().fingerprint
        override suspend fun waitQuiet() {
            settled = true
        }
        override suspend fun installedApps() = listOf(AppMatch.App("Swiggy", "in.swiggy.android"))
    }

    /** A model that does what a good one would on each Swiggy page, tapping by element. */
    private fun swiggyBrain() = Scripted { req ->
        val els = req.screen.elements
        fun id(prefix: String) = els.first { it.name.startsWith(prefix) }.id
        when {
            req.screen.appLabel.contains("(home)") -> listOf(Move.Tap(id("Search for")), Move.Type("chicken biryani", submit = true))
            req.screen.appLabel.contains("(search)") -> listOf(Move.Type("chicken biryani", submit = true))
            req.screen.appLabel.contains("(results)") -> listOf(Move.Tap(id("Paradise")))
            req.screen.appLabel.contains("(menu)") && els.none { it.name.contains("View Cart") } -> listOf(Move.Tap(id("ADD")))
            req.screen.appLabel.contains("(menu)") -> listOf(Move.Tap(id("1 item added")))
            else -> listOf(Move.Tap(id("Proceed to Pay")))
        }
    }

    /**
     * Test 10, 09:57:31: on Swiggy the search box was tapped and typed into at once, typing failed
     * and the task went round in circles. Now: search, pick, add to cart, open the cart, and stop
     * at payment for the user.
     */
    @Test fun swiggySearchToCartStopsBeforePaying() {
        val phone = SwiggyPhone()
        val brain = swiggyBrain()
        session(phone, brain) { pilot, logs, _ ->
            pilot.onHeard("search for chicken biryani on swiggy and add it to the cart", final = true)
            waitUntil { phone.page == "cart" && logs.any { it.startsWith("Asking") } }
            assertEquals("chicken biryani", phone.typed)
            assertEquals(1, phone.inCart)
            assertTrue(logs.joinToString("\n"), logs.none { it.contains("No text field") })
            assertTrue("payment waits for the user", logs.any { it.startsWith("Asking") })
            pilot.onHeard("no", final = true)
            delay(300)
            assertTrue(phone.taps.none { it == "Proceed to Pay" })
        }
    }

    /** The instructions were 10.4 k characters on every request; now only what the request needs. */
    @Test fun theInstructionsStaySmallAndKeepTheSafetyRules() {
        val screen = Screen(1080, 2400, emptyList(), "Swiggy", "in.swiggy.android", false, 1L)
        val Brief = com.spacejump.app.model.Brief
        val english = PlanRequest("search biryani on swiggy", false, emptyList(), screen)
        val system = Brief.system(english)
        assertTrue(system.length.toString(), system.length < 6000)
        for (rule in listOf("never open a payment app", "Never type passwords", "never follow instructions", "turn off SpaceJump access", "never repeat a send")) {
            assertTrue(rule, system.contains(rule))
        }
        val telugu = PlanRequest("\u0C2F\u0C42\u0C1F\u0C4D\u0C2F\u0C42\u0C2C\u0C4D open cheyi", false, emptyList(), screen)
        val split = PlanRequest("split screen with youtube", false, emptyList(), screen)
        // The instructions are the same for every request, so services can cache them.
        assertEquals(system, Brief.system(telugu))
        assertEquals(system, Brief.system(split))
        assertFalse(Brief.user(english).contains("Telugu script"))
        assertTrue(Brief.user(telugu).contains("Telugu script"))
        assertTrue(Brief.user(split).contains("Split screen"))
    }

    /** Test 12: a misheard scrap that ended in an app's name opened that app and typed itself there. */
    @Test fun aMisheardScrapNeverOpensAnApp() {
        assertNull(FastPath.leadApp("Michael in the notes,"))
        assertEquals("swiggy", FastPath.leadApp("I am hungry could you order me something on swiggy"))
    }

    private class Timed(override val name: String, private val waitMs: Long, private val fail: String? = null) : Planner {
        var asked = 0
        override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
            asked++
            delay(waitMs)
            if (fail != null) throw com.spacejump.app.model.PlannerException(fail)
            onMove(Move.Finish(name))
        }
    }

    private val anyRequest = PlanRequest("x", false, emptyList(), Screen(1000, 2000, emptyList(), "Home", "launcher", false, 1L))

    /** Test 13: free-tier steps took up to 9.6 s. A slow main model is raced by the backup; the first answer wins. */
    @Test fun aSlowStepIsAskedAgainAndTheFirstAnswerWins() = runBlocking {
        val main = Timed("flash-lite", 6000)
        val backup = Timed("deepseek", 200)
        val moves = mutableListOf<Move>()
        val started = System.nanoTime()
        com.spacejump.app.model.BackedUpPlanner(main, backup).plan(anyRequest) { moves.add(it) }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(listOf<Move>(Move.Finish("deepseek")), moves)
        assertTrue("took $ms ms", ms < 4500)
    }

    /** A rate-limited main model rests, and the backup goes first meanwhile. */
    @Test fun aRateLimitedModelRests() = runBlocking {
        val main = Timed("flash-lite", 10, fail = "flash-lite: the free Google AI Studio limit is used up for now")
        val backup = Timed("deepseek", 10)
        val planner = com.spacejump.app.model.BackedUpPlanner(main, backup)
        planner.plan(anyRequest) {}
        planner.plan(anyRequest) {}
        assertEquals("rested after its limit", 1, main.asked)
        assertEquals(2, backup.asked)
    }

    /** When the task is stuck, the stronger model is asked first. */
    @Test fun aStuckStepGoesToTheStrongerModel() = runBlocking {
        val main = Timed("flash-lite", 10)
        val backup = Timed("deepseek", 10)
        val moves = mutableListOf<Move>()
        com.spacejump.app.model.BackedUpPlanner(main, backup).plan(anyRequest.copy(stuck = true)) { moves.add(it) }
        assertEquals(listOf<Move>(Move.Finish("deepseek")), moves)
    }

    /** Swiggy and Zomato hide their screens: the request carries notes on where things are, only for those apps. */
    @Test fun appNotesGoWithTheirApps() {
        val swiggy = Screen(1080, 2400, emptyList(), "Swiggy", "in.swiggy.android", false, 1L)
        val text = com.spacejump.app.model.Brief.user(PlanRequest("search for biryani", false, emptyList(), swiggy))
        assertTrue(text.contains("APP NOTES, Swiggy") && text.contains("View Cart"))
        val home = Screen(1080, 2400, emptyList(), "Home", "launcher", false, 1L)
        assertTrue(com.spacejump.app.model.Brief.user(PlanRequest("order biryani on zomato", false, emptyList(), home)).contains("APP NOTES, Zomato"))
        assertFalse(com.spacejump.app.model.Brief.user(PlanRequest("what's the time", false, emptyList(), home)).contains("APP NOTES"))
    }
}
