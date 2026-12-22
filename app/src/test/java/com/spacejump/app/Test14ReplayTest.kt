package com.spacejump.app

import com.spacejump.app.agent.AppMatch
import com.spacejump.app.agent.Pilot
import com.spacejump.app.model.BackedUpPlanner
import com.spacejump.app.model.Brains
import com.spacejump.app.model.Brief
import com.spacejump.app.model.Element
import com.spacejump.app.model.Move
import com.spacejump.app.model.PlanRequest
import com.spacejump.app.model.Planner
import com.spacejump.app.model.Models
import com.spacejump.app.model.Provider
import com.spacejump.app.model.Screen
import com.spacejump.app.phone.PhoneControl
import com.spacejump.app.stt.Repeats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Combined Test 14 session log, replayed: each test is one thing that went wrong there. */
class Test14ReplayTest {

    private val deepseek = "deepseek-v4.1-flash-1214"
    private val gpt = "gpt-6.1-terra"
    private val lite = "gemini-3.5-flash-lite"

    /** The private build has one brain: Google's free Flash-Lite, and nothing to race against. */
    @Test fun theGoogleKeyIsTheOnlyBrain() {
        val one = Brains.pick("AQ.test", lite)!!
        assertEquals(Brains.Brain(lite, Provider.GEMINI), one.main)
        assertNull(one.backup)
        assertFalse("nothing to race", one.race)

        assertEquals(Brains.Brain(Models.BRAIN, Provider.GEMINI), Brains.pick("AQ.test")!!.main)
        assertNull("no key, no brain", Brains.pick("", lite))
    }

    private class Timed(override val name: String, private val waitMs: Long) : Planner {
        var asked = 0
        override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
            asked++
            delay(waitMs)
            onMove(Move.Finish(name))
        }
    }

    private val anyRequest = PlanRequest("x", false, emptyList(), Screen(1000, 2000, emptyList(), "Home", "launcher", false, 1L))

    /** Test 14: every slow step was sent to both models, doubling the paid calls. Without racing, only one is asked. */
    @Test fun aSlowPaidStepIsNotSentTwice() = runBlocking {
        val main = Timed(deepseek, 1800)
        val backup = Timed(gpt, 10)
        val moves = mutableListOf<Move>()
        BackedUpPlanner(main, backup, race = false).plan(anyRequest) { moves.add(it) }
        assertEquals(listOf<Move>(Move.Finish(deepseek)), moves)
        assertEquals(0, backup.asked)
    }

    /** Test 14: the overlay showed "Open camera. Open camera. Open camera." The phrase is kept once. */
    @Test fun aRepeatedPhraseIsShownOnce() {
        assertEquals("Open camera.", Repeats.collapse("Open camera. Open camera. Open camera."))
        assertEquals("open camera", Repeats.collapse("open camera open camera"))
        assertEquals("Search for biryani on Swiggy.", Repeats.collapse("Search for biryani on Swiggy. Search for biryani on Swiggy."))
        assertEquals("take a picture", Repeats.collapse("take a picture take a picture take a picture take a picture"))
        assertEquals("the", Repeats.collapse("the the the the the"))
        // People do say a word twice.
        assertEquals("no no stop", Repeats.collapse("no no stop"))
        assertEquals("very very spicy biryani", Repeats.collapse("very very spicy biryani"))
        assertEquals("open WhatsApp and send hi to mom", Repeats.collapse("open WhatsApp and send hi to mom"))
        assertEquals("", Repeats.collapse("  "))
    }

    /** A camera whose screen looks the same after the shutter. */
    private class Camera : PhoneControl {
        var presses = 0
        private var n = 0L
        override suspend fun capture(): Screen {
            val els = listOf(Element(17, "button", "", "", 420, 1600, 580, 1760, editable = false, toggle = false)) +
                (1..10).map { Element(it, "text", "Mode $it", "", it * 80, 1500, it * 80 + 70, 1550, editable = false, toggle = false) }
            return Screen(1000, 2000, els, "Camera", "camera", keyboard = false, takenAt = ++n)
        }
        override suspend fun perform(move: Move, screen: Screen) {
            if (screen.targetOf(move)?.id == 17) presses++
        }
        override suspend fun fingerprint(): Int = capture().fingerprint
        override suspend fun waitQuiet() = Unit
        override suspend fun installedApps() = listOf(AppMatch.App("Camera", "camera"))
    }

    /**
     * Test 14, 12:04: the photo was taken, but the camera looked the same afterwards, so SpaceJump
     * said "I kept coming back to the same screen". Now it asks the model once whether the task is
     * done, and the model, seeing the shutter press worked, finishes.
     */
    @Test fun aScreenThatLooksTheSameAfterAWorkingStepIsCheckedForDone() = runBlocking {
        val phone = Camera()
        val requests = mutableListOf<PlanRequest>()
        val planner = object : Planner {
            override val name = "script"
            override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
                requests.add(request)
                onMove(if (request.doneCheck) Move.Finish("Took the photo") else Move.Tap(17))
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val logs = mutableListOf<String>()
        val pilot = Pilot(
            phone = phone, planner = planner, scope = scope, onStatus = {}, log = { logs.add(it) },
            selfPkg = "com.spacejump.app", clock = { System.nanoTime() / 1_000_000 }, speak = {},
        )
        try {
            pilot.onHeard("press the shutter button", final = true)
            repeat(400) { if (logs.any { it.startsWith("Done") || it.startsWith("Gave up") || it.contains("stopped") }) return@repeat; delay(10) }
            assertTrue(logs.joinToString("\n"), logs.any { it.startsWith("Done") })
            assertEquals("one press for one photo", 1, phone.presses)
            assertTrue(requests.any { it.doneCheck })
            assertTrue(Brief.extras(requests.first { it.doneCheck }).any { it.startsWith("DONE CHECK") })
        } finally {
            pilot.shutdown()
            scope.cancel()
        }
    }
}
