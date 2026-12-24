// Changed for the private build of Jarvis (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.agent

import android.os.SystemClock
import com.spacejump.app.memory.Fact
import com.spacejump.app.memory.Memory
import com.spacejump.app.memory.Recall
import com.spacejump.app.model.Anchor
import com.spacejump.app.model.Brief
import com.spacejump.app.model.Dir
import com.spacejump.app.model.Element
import com.spacejump.app.model.Move
import com.spacejump.app.model.MoveCodec
import com.spacejump.app.model.PlanRequest
import com.spacejump.app.model.Planner
import com.spacejump.app.model.PlannerException
import com.spacejump.app.model.Screen
import com.spacejump.app.phone.PhoneControl
import com.spacejump.app.phone.PhoneException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Flies the phone for the user. Speech arrives through [onHeard]; each goal becomes a mission
 * that runs in rounds: capture the screen, stream a plan from the model, carry the moves out.
 * Everything here runs on the main thread.
 */
class Pilot(
    private val phone: PhoneControl,
    private val planner: Planner,
    private val scope: CoroutineScope,
    private val onStatus: (AgentStatus) -> Unit,
    private val log: (String) -> Unit,
    private val selfPkg: String,
    private val onStep: (String, String) -> Unit = { _, _ -> },
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    /** Says something out loud: answers and short notes on what it's doing. */
    private val speak: (String) -> Unit = {},
    /** Ask for a yes before a send, call, post or delete. False keeps the older short countdown. */
    private val askFirst: Boolean = true,
    /** What Jarvis remembers about the user, kept on the phone. */
    private val memory: Recall = Recall.None,
    /** A goal with several steps ended: a title and one line per step, for a notification. */
    private val onGoalEnd: (String, List<String>) -> Unit = { _, _ -> },
    private val askTimeoutMs: Long = ASK_TIMEOUT_MS,
) {
    companion object {
        const val MAX_ROUNDS = 20
        /** Rounds in a row where the screen didn't change at all before the mission gives up. */
        const val MAX_STUCK_ROUNDS = 4
        /** After this many rounds that changed nothing, the stronger (backup) model is asked first. */
        const val STRONGER_AFTER = 2
        const val MAX_EARLY_ROUNDS = 4
        const val MAX_MOVES = 30
        const val COUNTDOWN_SECONDS = 3
        const val AMEND_WINDOW_MS = 6000L
        const val RESULT_HOLD_MS = 1500L
        const val MIN_WORDS_TO_START = 3
        /** How long to wait for the rest of a sentence that stopped on a word like "the" or "open". */
        const val LINGER_MS = 2000L
        /** The model's pauses are capped: the app already waits for the screen to settle. */
        const val FIRST_PAUSE_MS = 250L
        const val MAX_PAUSE_MS = 600L
        const val ANSWER_HOLD_MS = 3000L
        /** After the voice starts, how long to wait for words before deciding it was only noise. */
        const val VOICE_GRACE_MS = 2500L
        /** The longest the work stays frozen on half-heard words without a full sentence. */
        const val MAX_HUSH_MS = 8000L
        /** After a pause that turned out to be noise, more noise is ignored for this long. */
        const val NOISE_QUIET_MS = 5000L
        /** After a "no", the next sentence still counts as a fix to the same task for this long. */
        const val FIX_WINDOW_MS = 30_000L
        /** Finished tasks stay in the model's view for this long, so "close it" or "I asked you to" make sense. */
        const val EARLIER_KEEP_MS = 30 * 60_000L
        const val EARLIER_MAX = 8
        /** Coming back to the exact same screen this many times means it's going round in circles. */
        const val MAX_VISITS = 3
        /** At most this many recent app cards are swiped away by "close everything". */
        const val MAX_CARDS = 12
        /** A reply that says nearly the same as the last one, this soon, isn't spoken again. */
        const val REPEAT_QUIET_MS = 20_000L
        /** Rounds in a row on a screen that shows the assistant almost nothing before handing back. */
        const val MAX_HIDDEN_ROUNDS = 2
        /** After typing with submit, how long to wait for the results before looking again. */
        const val SUBMIT_WAIT_MS = 2000L
        const val MAX_APPS_SHOWN = 8
        const val NOTHING_CHANGED = "but nothing changed on screen"
        /** How long a sensitive step waits for the user's yes before it is dropped. */
        const val ASK_TIMEOUT_MS = 30_000L
        /** How long the offer to remember something stays up after a task. */
        const val REMEMBER_ASK_MS = 20_000L
        /** How long a task that handed over to the user can still be picked up with "carry on". */
        const val PAUSE_KEEP_MS = 10 * 60_000L
        /** A goal with several steps gets [MAX_ROUNDS] and [MAX_MOVES] per step, and these in all. */
        const val MAX_GOAL_ROUNDS = 60
        const val MAX_GOAL_MOVES = 90
        /** At most this many things learned in one task are offered to remember. */
        const val MAX_PROPOSALS = 2

        private val rememberWords = setOf("remember", "gurtu", "gurthu", "gurtupetuko", "gurthupetuko")
        private val forgetWords = setOf("forget", "marchipo", "marchipondi", "delete", "erase")

        private fun secs(ms: Long) = String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
    }

    private class Mission {
        val earlier = mutableListOf<String>()
        var hearing = ""
        var final = true
        val history = mutableListOf<Pair<Move, String>>()
        var endedAt: Long? = null
        var cancelled = false
        var answer: String? = null
        var note = ""
        /** The start of a sentence that ended too early, kept until the rest arrives. */
        var lead = ""
        var problem: String? = null
        var lastStep: String? = null
        /** What was done, in words, for the "earlier" summary. */
        val steps = mutableListOf<String>()
        var typed: String? = null
        var opened: String? = null
        /** The user asked about Jarvis's own work: moves other than reply and finish are skipped. */
        var askOnly = false
        /** A plain "open X" or "search for Y on X" that runs without the model. */
        var fast: FastPath.Ask? = null
        /** A plain "type X in Y": typed without the model, so an ordinary ID is never refused. */
        var typeAsk: Typing.Ask? = null
        var tapAsk: ScreenTap.Ask? = null
        /** The app a longer request ends with, opened before the model is asked. */
        var leadApp: String? = null
        /** Rounds in a row that changed nothing. */
        var stuckRounds = 0
        /** The user said "no": the next sentence fixes this task, even a little later. */
        var waitingFix = false
        /** Finish was refused once because the screen hadn't changed yet. */
        var finishChecked = false
        /** The finish that waited for a check, and the tap it followed, so that tap isn't simply repeated. */
        var heldFinish: String? = null
        var heldAfter: Pair<Move, Screen>? = null
        /** Other guesses the recognizer made for the latest sentence. */
        var alsoHeard: List<String> = emptyList()
        /** The model's own short plan for the task, kept from round to round. */
        var plan: String? = null
        /** Summaries of tasks finished a little before this one. */
        var before: List<String> = emptyList()
        /** The package where [typed] was typed: a Send button elsewhere doesn't send it. */
        var typedIn: String? = null
        /** The latest sentence was typed, not spoken. */
        var typedGoal = false
        /** The goal's parts, when it has several, and the one being worked on. */
        val goalSteps = mutableListOf<String>()
        var stepAt = 0
        /** When the task handed over to the user and waits for "carry on". */
        var pausedAt: Long? = null
        /** Things learned during the task, offered to remember once it's done. */
        val proposals = mutableListOf<Fact>()

        fun goal(): String = (earlier + hearing).filter { it.isNotBlank() }.joinToString("\n")
    }

    private enum class RoundEnd { FINISHED, STEP_DONE, LOOK_AGAIN, WAIT_FOR_SPEECH }

    /** Moves in the current step, and in the whole goal. */
    private class Budget {
        var moves = 0
        var total = 0
    }

    private class HandBack(message: String) : Exception(message)

    private var mission: Mission? = null
    private var live: Mission? = null
    private var job: Job? = null
    private var runToken = 0
    private var running: Int? = null
    private var countingDown = false
    /** Set while a step waits for the user's yes or no. */
    private var asking: CompletableDeferred<Boolean>? = null
    private var asked: Approval? = null
    private var lastStatus: AgentStatus? = null
    private var linger: Job? = null
    private val speechTick = MutableStateFlow(0L)

    /** Closed while the user is talking: no new move starts until it opens again. */
    private val hush = MutableStateFlow(false)
    private var hushTimer: Job? = null
    /** "Wait" or "hold on": stays closed until "go on" or a new request. */
    private var holdOn = false
    private var noiseQuietUntil = 0L

    private class Past(val mission: Any, val text: String, val at: Long)
    private val past = ArrayDeque<Past>()
    private var appList: List<AppMatch.App>? = null
    /** The recognizer's other guesses for the sentence that was just finished. */
    private var nextAlso: List<String> = emptyList()

    /** False when the phone has no Telugu voice: replies are then in English. */
    var speaksTelugu = true
    private var toldNoTelugu = false

    /** True while a task is being carried out. */
    val busy: Boolean get() = running != null

    /** A task handed a part over to the user and waits for "carry on". */
    val waitingOnUser: Boolean get() = resumable() != null

    /** Whether Jarvis talks back. "Be quiet" turns it off, "talk to me" turns it on. */
    var talking = true
        private set
    private var lastSaid = ""
    private var lastSaidAt = 0L

    private fun say(text: String) {
        val t = text.trim()
        if (!talking || t.isEmpty()) return
        // The same message again a few seconds later is noise: say it once.
        if (t == lastSaid || (Echo.sameMessage(t, lastSaid) && now() - lastSaidAt < REPEAT_QUIET_MS)) return
        lastSaid = t
        lastSaidAt = now()
        speak(t)
    }

    /** The last instant command and how it went, for "did you…?" right after it. */
    private var quickResult: String? = null
    private var quickAt = 0L

    private fun quickDone(result: String) {
        quickResult = result
        quickAt = now()
    }

    init {
        show(AgentStatus.listening)
    }

    private fun now() = clock()

    // ---- speech in ----

    fun onHeard(text: String, final: Boolean, alsoHeard: List<String> = emptyList()) {
        val heard = if (final) shortCommand(text.trim()) else text.trim()
        if (final) nextAlso = alsoHeard.filter { !Words.same(it, heard) }.take(3)
        if (final && !speaksTelugu && !toldNoTelugu && Telugu.has(heard)) {
            toldNoTelugu = true
            say("This phone has no Telugu voice, so I'll answer in English.")
        }
        if (asking != null) {
            // Only a whole sentence answers: "yes" can't be judged from its first sound.
            if (!final || heard.isEmpty()) return
            if (answerAsk(heard, typed = false)) return
        } else if (countingDown) {
            abandonCountdown()
        }
        linger?.cancel()
        linger = null
        val bound = live?.takeIf { it === mission && !it.cancelled }
        val said = if (bound != null) Utterance.join(bound.lead, heard) else heard

        if (!final) {
            if (heard.isEmpty()) return
            if (bound != null) {
                bound.hearing = said
            } else {
                // "Stop…", "wait…", "not that…" while a task runs: freeze it until the sentence is complete.
                if (running != null && ShortWords.startsAHold(heard)) hushNow(MAX_HUSH_MS)
                // Only "open X…" can act before the sentence ends, so only that starts early:
                // asking the AI about anything else mid-sentence costs time and does nothing.
                if (Words.of(heard).size >= MIN_WORDS_TO_START && startsWithOpen(heard) && QuickCommand.match(heard) == null &&
                    !StatusQuestion.matches(heard) && !Utterance.startsAsQuestion(heard)
                ) {
                    begin(heard, final = false)
                }
            }
            tick()
            return
        }

        live = null
        if (bound == null && ShortWords.onlyFiller(heard)) {
            // "Uh", "okay", "hmm": nothing to do, and the work carries on.
            log("Ignored: $heard")
            release()
            tick()
            return
        }
        sentence(heard, said, bound, typed = false)
        tick()
    }

    /**
     * A lone word the speech model got wrong: taken as the short command it sounds like, when
     * the word means nothing here (not a command, not a yes or no, not an app on the phone).
     */
    private fun shortCommand(heard: String): String {
        val expected = ShortWords.expected(asking = asking != null, paused = resumable() != null)
        val apps = appList.orEmpty()
        val meant = ShortWords.soundsLike(heard, expected) { word ->
            QuickCommand.match(word) != null || Consent.parse(word) != null ||
                (apps.isNotEmpty() && AppMatch.find(word, apps) is AppMatch.Result.Found)
        } ?: return heard
        log("Heard \u201C$heard\u201D as one unclear word, taken as \u201C$meant\u201D")
        return meant
    }

    /** A command typed instead of spoken. It is always a whole sentence and needs no guessing. */
    fun onTyped(text: String) {
        val typed = text.trim()
        if (typed.isEmpty()) return
        if (asking != null) {
            if (answerAsk(typed, typed = true)) return
        } else if (countingDown) {
            abandonCountdown()
        }
        linger?.cancel()
        linger = null
        live = null
        nextAlso = emptyList()
        sentence(typed, typed, null, typed = true)
        tick()
    }

    /** A finished sentence, heard or typed: a command, a question, or a task. */
    private fun sentence(heard: String, said: String, bound: Mission?, typed: Boolean) {
        val command = if (bound == null || bound.lead.isEmpty()) QuickCommand.match(heard) else null
        when {
            command != null -> quick(command, heard)
            heard.isEmpty() -> {
                Diagnostics.nothingHeard()
                if (bound != null) settle(bound) else release()
            }
            bound == null && StatusQuestion.matches(heard) -> {
                Diagnostics.onUnderstood("a question about the work")
                answerStatus(heard)
                release()
            }
            !typed && Utterance.unfinished(said) -> hold(bound, said)
            bound != null -> {
                heardLine(said)
                bound.hearing = said
                bound.lead = ""
                bound.final = true
                bound.alsoHeard = nextAlso
                // A fresh "open X and search for Y" that started early can still take the quick path.
                val fresh = bound.earlier.isEmpty() && bound.history.all { it.first is Move.Launch }
                val ask = if (fresh) FastPath.parse(said) else null
                if (fresh && running == null) bound.tapAsk = ScreenTap.parse(said)
                if (ask != null) {
                    bound.fast = ask
                    start(bound)
                } else if (running == null) {
                    start(bound)
                }
            }
            else -> {
                heardLine(heard, typed)
                understood(heard)
                begin(heard, final = true, typed = typed)
            }
        }
    }

    /**
     * The user answered a step that waits for their yes. True when the sentence was the answer;
     * false when it was something else, which drops the step and is handled as a new request.
     */
    private fun answerAsk(heard: String, typed: Boolean): Boolean {
        val waiting = asking ?: return false
        when (Consent.parse(heard)) {
            Consent.Answer.YES -> {
                // The question never holds a yes word, so this only catches a garbled echo of it.
                if (!typed && Echo.isEcho(heard, lastSaid)) {
                    log("Ignored, it sounded like my own voice: $heard")
                    return true
                }
                log("${if (typed) "Typed" else "Heard"}: $heard (yes)")
                waiting.complete(true)
            }
            Consent.Answer.NO -> {
                log("${if (typed) "Typed" else "Heard"}: $heard (no)")
                waiting.complete(false)
            }
            null -> {
                // An offer to remember just goes away; a waiting step is dropped like the countdown.
                if (asked?.risk == Risk.REMEMBER) {
                    waiting.complete(false)
                } else {
                    abandonCountdown()
                }
                return false
            }
        }
        return true
    }

    private fun heardLine(text: String, typed: Boolean = false) {
        val what = if (typed) "Typed" else "Heard"
        log("$what: $text")
        onStep(what, text)
    }

    /** The sentence stopped on a word that needs more after it: act on safe moves only and wait for the rest. */
    private fun hold(bound: Mission?, said: String) {
        log("Heard: $said (waiting for the rest)")
        val m = if (bound != null) {
            bound.hearing = said
            bound.final = false
            bound
        } else {
            begin(said, final = false)
        }
        m.lead = said
        live = m
        linger = scope.launch {
            delay(LINGER_MS)
            if (m === mission && !m.cancelled && !m.final) {
                live = null
                settle(m)
                tick()
            }
        }
    }

    /** Nothing more is coming: treat what was heard as the whole sentence. */
    private fun settle(m: Mission) {
        val wasHeld = m.lead.isNotEmpty()
        m.lead = ""
        m.final = true
        if (wasHeld) {
            heardLine(m.hearing)
            if (running == null && !m.cancelled && m === mission) start(m)
        }
    }

    private fun report(): MissionReport? = mission?.let {
        MissionReport(
            goal = it.goal(),
            running = running != null && !it.cancelled,
            lastStep = it.lastStep,
            result = it.answer ?: it.note,
            problem = it.problem ?: if (it.cancelled) "it was stopped" else null,
            typed = it.typed,
            opened = it.opened,
        )
    }

    // ---- barge-in ----

    /** The microphone heard a voice start. */
    fun onVoice() {
        // A voice alone doesn't pause the work any more: most of what's said while it works is
        // "uh", "okay" or a remark. The work pauses when the words start a stop or a correction.
    }

    /** Freezes the work; it opens again by itself after [ms] unless words or a command keep it closed. */
    private fun hushNow(ms: Long) {
        if (!hush.value) log("Listening: paused the work")
        hush.value = true
        show(AgentStatus.listening)
        hushTimer?.cancel()
        hushTimer = scope.launch {
            delay(ms)
            if (!holdOn) {
                hush.value = false
                log("Listening: no words heard, carrying on")
                // Only noise: don't let the same noise freeze the work again straight away.
                if (ms == VOICE_GRACE_MS) noiseQuietUntil = now() + NOISE_QUIET_MS
            }
        }
    }

    private fun release() {
        hushTimer?.cancel()
        hushTimer = null
        if (!holdOn) hush.value = false
    }

    private suspend fun awaitGate() {
        if (hush.value) hush.first { !it }
    }

    /** "What are you doing?" or "did you book it?": answered from what was done, without the model. */
    private fun answerStatus(heard: String) {
        heardLine(heard)
        val missionAt = mission?.endedAt ?: if (running != null) now() else 0L
        val quick = quickResult?.takeIf { quickAt >= missionAt }
        val text = quick ?: StatusQuestion.answer(report(), heard)
        say(text)
        log("Answer: $text")
        onStep("Answered", text)
        show(AgentStatus(Phase.DONE, "Answer", text))
        if (running == null) {
            scope.launch {
                delay(ANSWER_HOLD_MS)
                if (running == null && lastStatus?.detail == text) show(AgentStatus.listening)
            }
        }
    }

    /** The No or Cancel button: drops the step that waits for a yes or counts down. */
    fun cancelCountdown() {
        val waiting = asking
        if (waiting != null) waiting.complete(false) else if (countingDown) halt("Cancelled")
    }

    /** The Send, Call or Yes button on the card that asks before a step. */
    fun approve() {
        asking?.complete(true)
    }

    /** The Carry on button: the user did their part of the task. */
    fun resume() {
        resumePaused("Carry on")
    }

    private fun resumable(): Mission? = mission?.takeIf { m ->
        val at = m.pausedAt
        at != null && !m.cancelled && running == null && now() - at < PAUSE_KEEP_MS
    }

    /** Picks up a task that handed a part over to the user. False when none is waiting. */
    private fun resumePaused(heard: String): Boolean {
        val m = resumable() ?: return false
        log("Command: $heard")
        onStep("Carry on", m.goalSteps.getOrNull(m.stepAt) ?: "")
        m.pausedAt = null
        m.earlier.add(m.hearing)
        m.hearing = "I've done my part. Carry on from where you stopped."
        m.final = true
        m.endedAt = null
        m.answer = null
        m.problem = null
        m.waitingFix = false
        m.finishChecked = false
        m.heldAfter = null
        m.fast = null
        m.askOnly = false
        say("Carrying on.")
        start(m)
        return true
    }

    fun stop() = halt("Stopped")

    fun shutdown() {
        job?.cancel()
        job = null
    }

    // ---- missions ----

    private fun begin(heard: String, final: Boolean, typed: Boolean = false): Mission {
        val current = mission
        val window = if (current?.waitingFix == true) FIX_WINDOW_MS else AMEND_WINDOW_MS
        // A task waiting for the user's part takes what they say next as part of it.
        val recentlyEnded = current?.endedAt?.let { now() - it < window } == true || (current != null && resumable() === current)
        val idle = running == null
        val question = final && (StatusQuestion.aboutTheAssistant(heard) || StatusQuestion.aboutMyRequests(heard))
        // A question about earlier work starts afresh, so the finished task shows in its EARLIER list
        // instead of the question being read as a change to that task.
        val asksAfresh = question && idle && current?.askOnly != true
        val amending = current != null && !current.cancelled && (running != null || recentlyEnded) && !asksAfresh
        val target = if (amending && current != null) {
            current.earlier.add(current.hearing)
            current.hearing = heard
            current.final = final
            current.endedAt = null
            current.answer = null
            current.problem = null
            current.waitingFix = false
            current.finishChecked = false
            current.heldAfter = null
            current.pausedAt = null
            current.typedGoal = typed
            current
        } else {
            Mission().also {
                it.hearing = heard
                it.final = final
                it.before = earlierTasks()
                it.typedGoal = typed
                appList = null
                mission = it
            }
        }
        target.alsoHeard = if (final) nextAlso else emptyList()
        // "Earlier," or "after that" right after such a question goes with the question.
        val followsQuestion = amending && current?.askOnly == true && Words.of(heard).size <= 4
        target.askOnly = final && idle && (question || followsQuestion)
        target.fast = if (final && idle && !target.askOnly) FastPath.parse(heard) else null
        target.typeAsk = if (final && idle && !target.askOnly && target.fast == null) Typing.parse(heard) else null
        target.tapAsk = if (final && idle && !target.askOnly && target.typeAsk == null) ScreenTap.parse(heard) else null
        target.leadApp = if (final && idle && !target.askOnly && target.fast == null && target.history.isEmpty()) {
            FastPath.leadApp(heard)
        } else {
            null
        }
        if (!final) live = target
        start(target)
        return target
    }

    private fun start(m: Mission) {
        holdOn = false
        release()
        val token = ++runToken
        running = token
        replaceJob { run(m, token) }
    }

    private fun replaceJob(block: suspend () -> Unit) {
        val previous = job
        previous?.cancel()
        job = scope.launch {
            previous?.join()
            block()
        }
    }

    private fun halt(title: String) {
        mission?.cancelled = true
        holdOn = false
        release()
        linger?.cancel()
        live = null
        running = null
        countingDown = false
        log(title)
        replaceJob {
            show(AgentStatus(Phase.DONE, title))
            delay(RESULT_HOLD_MS)
            show(AgentStatus.listening)
        }
    }

    private fun abandonCountdown() {
        asking = null
        asked = null
        countingDown = false
        running = null
        mission?.endedAt = now()
        log("Cancelled the sensitive step")
        replaceJob {
            show(AgentStatus(Phase.DONE, "Cancelled"))
            delay(RESULT_HOLD_MS)
            show(AgentStatus.listening)
        }
    }

    private fun quick(command: QuickCommand, heard: String) {
        Diagnostics.onUnderstood("command: " + command.name.lowercase().replace('_', ' '))
        when (command) {
            QuickCommand.STOP -> {
                halt("Stopped")
                return
            }
            QuickCommand.QUIET -> {
                log("Command: $heard")
                say("Okay, I'll stay quiet.")
                talking = false
                return
            }
            QuickCommand.TALK -> {
                log("Command: $heard")
                talking = true
                lastSaid = ""
                say("Okay, I'll talk.")
                return
            }
            QuickCommand.WAIT -> {
                log("Command: $heard")
                if (running != null) {
                    say("Okay, waiting.")
                    holdOn = true
                    hushNow(Long.MAX_VALUE)
                    show(AgentStatus(Phase.LISTENING, "Waiting", "Say \u201Cgo on\u201D when you're ready"))
                }
                return
            }
            QuickCommand.RESUME -> {
                if (holdOn) {
                    log("Command: $heard")
                    holdOn = false
                    say("Carrying on.")
                    release()
                } else if (!Echo.isEcho(heard, lastSaid) && resumePaused(heard)) {
                    return
                } else if (Words.of(heard).let { w -> w.size <= 3 && w.any { it == "done" || it == "finished" } }) {
                    // "Done?" with nothing waiting for the user: they're asking whether it's done.
                    answerStatus(heard)
                    if (running == null) release()
                } else {
                    heardLine(heard)
                    begin(heard, final = true)
                }
                return
            }
            QuickCommand.NO -> {
                log("Command: $heard")
                holdOn = false
                release()
                val m = mission
                val recent = m?.endedAt?.let { now() - it < FIX_WINDOW_MS } == true
                if (m != null && !m.cancelled && (running != null || recent)) {
                    m.waitingFix = true
                    m.endedAt = now()
                    running = null
                    say("Okay. What should I do instead?")
                    replaceJob {
                        show(AgentStatus(Phase.LISTENING, "Okay", "What should I do instead?"))
                    }
                }
                return
            }
            else -> Unit
        }
        holdOn = false
        release()
        mission?.cancelled = true
        live = null
        running = null
        countingDown = false
        val move = when (command) {
            QuickCommand.HOME -> Move.Home
            QuickCommand.BACK -> Move.Back
            QuickCommand.SCROLL_DOWN -> Move.Scroll(Dir.DOWN)
            QuickCommand.SCROLL_UP -> Move.Scroll(Dir.UP)
            else -> null
        }
        log("Command: $heard")
        if (command == QuickCommand.CLOSE_ALL) {
            replaceJob { closeAll(heard) }
            return
        }
        if (command == QuickCommand.CLOSE_APP) {
            replaceJob { closeApp(heard) }
            return
        }
        if (move == null) return
        replaceJob {
            show(AgentStatus(Phase.ACTING, move.label, heard))
            try {
                phone.perform(move, phone.capture())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show(AgentStatus(Phase.ERROR, "Couldn't do that", e.message ?: ""))
            }
            delay(RESULT_HOLD_MS)
            show(AgentStatus.listening)
        }
    }

    /** "Close everything": the recent apps screen, then its Clear all button (with the countdown), then home. */
    private suspend fun closeAll(heard: String) {
        show(AgentStatus(Phase.ACTING, "Closing apps", heard))
        var result = "Went home"
        try {
            phone.perform(Move.Recents, phone.capture())
            phone.waitQuiet()
            val recents = phone.capture()
            val clear = RecentsScreen.clearAll(recents)
            if (clear != null) {
                val tap = Move.Tap(clear.id)
                Guard.review(tap, recents)?.let { confirm(it) }
                phone.perform(tap, recents)
                result = "Closed all apps"
                phone.waitQuiet()
            } else {
                log("No Clear all button on the recent apps screen. It showed: ${RecentsScreen.describe(recents)}")
                // Some phones have no button that the screen reader can see: swipe the cards away one by one.
                confirm(Approval(Risk.DESTROY, "Close all recent apps", app = "Recent apps"))
                val closed = phone.dismissRecentCards(selfPkg, MAX_CARDS)
                log("Swiped away $closed app cards")
                if (closed > 0) result = "Closed $closed apps"
            }
            phone.perform(Move.Home, phone.capture())
            val line = if (result.startsWith("Closed")) "$result." else "I couldn't close the apps on this phone, so I only went home."
            say(line)
            quickDone(if (result.startsWith("Closed")) "Yes. $line" else "No. $line")
            log("Done: $result")
            onStep("Done", result)
            show(AgentStatus(Phase.DONE, "Done", result))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Declined) {
            say(if (e.timedOut) "No answer, so I left them open." else "Okay, I left them open.")
            show(AgentStatus(Phase.DONE, "Left open"))
        } catch (e: Exception) {
            show(AgentStatus(Phase.ERROR, "Couldn't do that", e.message ?: ""))
        }
        delay(RESULT_HOLD_MS)
        show(AgentStatus.listening)
    }

    /** "Close it": closes the app in front through the recent apps screen, never Jarvis itself. */
    private suspend fun closeApp(heard: String) {
        show(AgentStatus(Phase.ACTING, "Closing the app", heard))
        try {
            phone.closeFrontApp(selfPkg)
            say("Closed.")
            quickDone("Yes, I closed the app.")
            log("Done: Closed the app")
            onStep("Done", "Closed the app")
            show(AgentStatus(Phase.DONE, "Done", "Closed the app"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            show(AgentStatus(Phase.ERROR, "Couldn't do that", e.message ?: ""))
        }
        delay(RESULT_HOLD_MS)
        show(AgentStatus.listening)
    }

    /** One line about a task for the model's EARLIER list. */
    private fun summary(m: Mission): String {
        val said = (m.earlier + m.hearing).filter { it.isNotBlank() }.joinToString(" / ") { it.trim() }.take(200)
        val did = m.steps.takeLast(6).joinToString(", ").ifEmpty { "nothing on screen" }
        val result = (m.answer ?: m.note).takeIf { it.isNotBlank() }?.let { "; result: ${it.take(100)}" }.orEmpty()
        val problem = m.problem?.let { "; problem: ${it.take(80)}" }.orEmpty()
        return "the user said \u201C$said\u201D; you did: $did$result$problem"
    }

    private fun remembered(m: Mission) {
        past.removeAll { it.mission === m }
        // A question about earlier work is not itself a request to list later.
        if (m.askOnly) return
        past.addLast(Past(m, summary(m), now()))
        while (past.size > EARLIER_MAX) past.removeFirst()
    }

    private fun earlierTasks(): List<String> {
        val t = now()
        return past.filter { t - it.at <= EARLIER_KEEP_MS }.takeLast(EARLIER_MAX).mapIndexed { i, p ->
            val mins = (t - p.at) / 60_000
            "${i + 1}. (${if (mins < 1) "just now" else "$mins min ago"}) ${p.text}"
        }
    }

    private suspend fun run(m: Mission, token: Int) {
        var finished = false
        try {
            fly(m)
            finished = true
            val result = m.answer ?: m.note
            val parts = m.goalSteps.size
            if (m.answer == null) say(if (parts > 1) "Done, all $parts steps." else "Done.")
            log("Done" + if (result.isNotEmpty()) ": $result" else "")
            onStep("Done", result)
            show(AgentStatus(Phase.DONE, "Done", result))
        } catch (e: CancellationException) {
            throw e
        } catch (e: HandBack) {
            val text = e.message ?: ""
            m.problem = "it needs you: $text"
            m.pausedAt = now()
            // The PIN hand-back already says to tell Jarvis what's next.
            // No "carry on" or "done" in it: Jarvis's own voice must not pick the task up again.
            say(if (Words.of(text).contains("tell")) text else "$text Let me know when you're ready for me.")
            log("Your turn: $text")
            onStep("Your turn", text)
            show(AgentStatus(Phase.DONE, "Your turn", text, canResume = true, checklist = checklist(m)))
        } catch (e: Declined) {
            val what = e.approval.summary
            m.problem = if (e.timedOut) "no answer to: $what" else "the user said no to: $what"
            // After a no, the next sentence is taken as a fix to this task ("send it to Ravi instead").
            m.waitingFix = !e.timedOut
            say(if (e.timedOut) "No answer, so I didn't do it." else "Okay, I didn't do it.")
            log("Not done: $what")
            onStep("Not done", what)
            show(AgentStatus(Phase.DONE, if (e.timedOut) "No answer" else "Not done", what))
        } catch (e: Halt) {
            say(if (e.title == "Gave up") "I couldn't get that done, so I stopped. Tell me another way to try." else e.message ?: "")
            fail(m, e.title, e.message ?: "")
        } catch (e: PlannerException) {
            val why = e.message.orEmpty()
            say(
                when {
                    why.contains("didn't accept the key") -> "My AI key isn't working, so I can't think right now. Please paste it again in Settings."
                    why.contains("credits") -> "Your OpenRouter credits are too low, so I can't think right now."
                    else -> "I couldn't reach the AI just now."
                }
            )
            fail(m, "Model problem", e.message ?: "")
        } catch (e: PhoneException) {
            say("The phone didn't let me do that.")
            fail(m, "Phone problem", e.message ?: "")
        } catch (e: Exception) {
            say("Something went wrong.")
            fail(m, "Something went wrong", e.message ?: e.javaClass.simpleName)
        } finally {
            if (running == token) {
                running = null
                if (mission === m) m.endedAt = now()
            }
            remembered(m)
        }
        if (m.pausedAt == null) reportGoal(m, finished)
        if (finished) offerToRemember(m)
        delay(RESULT_HOLD_MS)
        if (m.pausedAt == null) {
            show(AgentStatus.listening)
            return
        }
        // The "your turn" card stays until the user carries on, says something else, or it's too late.
        delay(PAUSE_KEEP_MS)
        if (m.pausedAt != null && mission === m) {
            m.pausedAt = null
            log("Stopped waiting for your part of the task")
            show(AgentStatus.listening)
        }
    }

    /** Each step of the goal and whether it's done, for the "your turn" card and the report. */
    private fun checklist(m: Mission): List<Pair<String, Boolean>> =
        m.goalSteps.mapIndexed { i, step -> step to (i < m.stepAt) }

    /** A goal with several steps ended: tell the user how far it got, even when they've left the app. */
    private fun reportGoal(m: Mission, finished: Boolean) {
        val total = m.goalSteps.size
        if (total < 2 || m.cancelled) return
        val done = if (finished) total else m.stepAt.coerceAtMost(total)
        val title = if (finished) "Goal done: all $total steps" else "Stopped at step ${done + 1} of $total"
        val lines = m.goalSteps.mapIndexed { i, step -> (if (i < done) "\u2713 " else "\u25CB ") + step }
        log("$title. ${lines.joinToString("; ")}")
        onGoalEnd(title, lines + listOfNotNull(m.problem?.let { "Why: $it" }))
    }

    /** Offers to keep one thing learned during the task. Nothing is kept without the user's yes. */
    private suspend fun offerToRemember(m: Mission) {
        val fact = m.proposals.firstOrNull() ?: return
        m.proposals.clear()
        if (!memory.learning || m.cancelled || mission !== m) return
        delay(RESULT_HOLD_MS)
        val yes = ask(Approval(Risk.REMEMBER, fact.line, body = fact.line), REMEMBER_ASK_MS)
        if (yes == true && memory.keep(fact)) {
            say("Okay, I'll remember.")
            log("Remembered: ${fact.line}")
            onStep("Remembered", fact.line)
            show(AgentStatus(Phase.DONE, "Remembered", fact.line))
        } else {
            show(AgentStatus.listening)
        }
    }

    private fun fail(m: Mission, title: String, detail: String) {
        val line = detail.lineSequence().firstOrNull().orEmpty().take(120)
        m.problem = line.ifEmpty { title }
        log("$title: $line")
        onStep("Problem", line)
        show(AgentStatus(Phase.ERROR, title, line))
    }

    private suspend fun fly(m: Mission) {
        val budget = Budget()
        m.typeAsk?.let { ask ->
            m.typeAsk = null
            if (quickType(m, ask, budget)) return
        }
        m.tapAsk?.let { ask ->
            m.tapAsk = null
            if (quickTap(m, ask, budget)) return
        }
        m.fast?.let { ask ->
            m.fast = null
            if (quickPath(m, ask, budget)) return
        }
        m.leadApp?.let { app ->
            m.leadApp = null
            openFirst(m, app, budget)
        }
        var rounds = 0
        var totalRounds = 0
        var earlyRounds = 0
        var stuck = 0
        var lastHistory = m.history.size
        /** For each exact screen, what was done the earlier times the mission was on it. */
        val fromHere = mutableListOf<Pair<Screen, MutableList<String>>>()
        var doneChecked = false
        var lastScreen: Screen? = null
        var lastHiddenNote: String? = null
        var hidden = 0
        while (true) {
            if (rounds >= MAX_ROUNDS) throw Halt("Gave up", "No result after $MAX_ROUNDS tries")
            if (totalRounds >= MAX_GOAL_ROUNDS) throw Halt("Gave up", "No result after $MAX_GOAL_ROUNDS tries in all")
            if (!m.final && earlyRounds >= MAX_EARLY_ROUNDS) {
                while (!m.final) awaitSpeech()
            }
            awaitGate()
            val began = now()
            phone.waitQuiet()
            val settled = now()
            val screen = phone.capture()
            val speaking = !m.final
            screen.hiddenNote?.takeIf { it != lastHiddenNote }?.let {
                lastHiddenNote = it
                log("Screen shows little to accessibility: $it")
            }
            val last = lastScreen
            if (last != null && !speaking) {
                if (screen.samePlace(last)) {
                    markNothingChanged(m, lastHistory)
                    stuck++
                    m.stuckRounds = stuck
                    if (stuck >= MAX_STUCK_ROUNDS) {
                        throw HandBack("The screen isn't changing, so I stopped. Carry on yourself, or tell me what to try.")
                    }
                } else {
                    stuck = 0
                    m.stuckRounds = 0
                }
            }
            hidden = if (screen.namedCount < 2) hidden + 1 else 0
            if (hidden >= MAX_HIDDEN_ROUNDS && !speaking) {
                throw HandBack("This screen is hidden from me, so please carry on yourself. Tell me when you're done.")
            }
            val before = if (speaking) null else fromHere.firstOrNull { it.first.samePlace(screen) }?.second
            // Back on a screen that looks the same after steps that worked: a camera after a photo, a chat
            // after a message. That can be "done", not a circle, so the model is asked once before giving up.
            var doneCheck = false
            if (before != null && before.size >= MAX_VISITS - 1) {
                if (doneChecked || !lastStepWorked(m)) throw Halt("Gave up", "I kept coming back to the same screen")
                doneChecked = true
                doneCheck = true
                log("Same screen after a step that worked: asking whether the task is done")
            } else if (stuck >= 1 && !doneChecked && lastStepWorked(m)) {
                doneChecked = true
                doneCheck = true
                log("Screen unchanged after a step that worked: asking whether the task is done")
            }
            val read = now()
            Guard.handBack(screen)?.let { throw HandBack(it) }
            val askedWith = m.hearing
            rounds++
            totalRounds++
            if (speaking) earlyRounds++
            show(AgentStatus(Phase.THINKING, "Thinking", m.hearing))
            lastScreen = screen
            lastHistory = m.history.size
            val timing = Timing(rounds, settled - began, read - settled, read)
            val historyAt = m.history.size
            val end = round(m, screen, speaking, budget, timing, before?.lastOrNull(), doneCheck)
            log(timing.line(now()) + (planner.lastTiming?.let { " ($it)" } ?: ""))
            if (!speaking) {
                val did = m.history.drop(historyAt).filter { acts(it.first) }.joinToString(", ") { MoveCodec.encode(it.first) }
                // A round that only waited or answered isn't a circle: the stuck check covers those.
                if (did.isNotEmpty()) {
                    val seen = fromHere.firstOrNull { it.first.samePlace(screen) }
                    if (seen != null) seen.second.add(did) else fromHere.add(screen to mutableListOf(did))
                }
            }
            // A one-move request is over as soon as its move has worked.
            if (!speaking && end != RoundEnd.FINISHED && m.goalSteps.isEmpty()) {
                val last = m.history.drop(historyAt).lastOrNull { acts(it.first) }
                if (last != null && last.second.startsWith("ok") && OneMove.finishes(m.hearing, last.first) && !unchanged(screen)) {
                    log("Done in one move, so not asking the model again")
                    m.note = "Done"
                    return
                }
            }
            when (end) {
                RoundEnd.FINISHED -> return
                RoundEnd.STEP_DONE -> {
                    // A new step starts fresh: its own tries, moves and screens.
                    rounds = 0
                    stuck = 0
                    lastScreen = null
                    fromHere.clear()
                    doneChecked = false
                    budget.moves = 0
                }
                RoundEnd.LOOK_AGAIN -> Unit
                RoundEnd.WAIT_FOR_SPEECH -> {
                    lastScreen = null
                    awaitChangeFrom(m, askedWith)
                }
            }
        }
    }

    /**
     * What the last sentence was understood as, for the line on the home screen. A plain app
     * request names the app that was found, a plain typing request says what it will type, and
     * everything else is a task for the model, shown in the user's own words.
     */
    private fun understood(heard: String) {
        val fast = FastPath.parse(heard)
        if (fast != null && appList.orEmpty().isNotEmpty()) {
            val apps = appList.orEmpty()
            val name = when (fast) {
                is FastPath.Ask.Open -> fast.app
                is FastPath.Ask.Search -> fast.app
            }
            val label = (AppMatch.find(name, apps) as? AppMatch.Result.Found)?.app?.label
            val what = when (fast) {
                is FastPath.Ask.Open -> if (label == null) "app not found: \"$name\"" else "open $label"
                is FastPath.Ask.Search ->
                    if (label == null) "app not found: \"$name\"" else "search $label for \"${fast.query}\""
            }
            Diagnostics.onUnderstood(what)
            return
        }
        Typing.parse(heard)?.let { ask ->
            Diagnostics.onUnderstood(
                if (ask.field != null) "type ${ask.text.take(40)} in ${ask.field}" else "type ${ask.text.take(40)}"
            )
            return
        }
        Diagnostics.onUnderstood("task: " + heard.replace('\n', ' ').take(60))
    }

    /**
     * "Type 45812 in the employee id box" without the model: an employee ID, a customer number or
     * a phone number goes into an ordinary field straight away. A password, PIN, one-time code or
     * card number is still never typed: the phone's own typing refuses those as well.
     */
    private suspend fun quickType(m: Mission, ask: Typing.Ask, budget: Budget): Boolean {
        val screen = try {
            phone.capture()
        } catch (e: PhoneException) {
            return false
        }
        val field = fieldFor(screen, ask.field) ?: return false
        if (Typing.secretField(field.name) || Guard.handBack(screen) != null) {
            log("Typing: \"${field.name}\" is a secret field, so it is the user's to fill")
            Diagnostics.onUnderstood("didn't understand")
            say(Typing.refuse())
            show(AgentStatus(Phase.DONE, "Your turn", "That field is a password or PIN"))
            return true
        }
        log("Quick: typing into \"${field.name.ifEmpty { field.ref }}\"")
        show(AgentStatus(Phase.ACTING, "Typing", m.hearing))
        if (!screen.keyboard && !carryOut(Move.Tap(field.id), m, screen, budget)) return false
        val now = try {
            phone.capture()
        } catch (e: PhoneException) {
            screen
        }
        if (!carryOut(Move.Type(ask.text, submit = false), m, now, budget)) return false
        m.note = "Typed it"
        return true
    }

    /** The text box a typing request means: the one it named, or the only one on the screen. */
    private fun fieldFor(screen: Screen, hint: String?): Element? {
        val fields = screen.elements.filter { it.editable }
        if (fields.isEmpty()) return null
        if (hint != null) {
            val want = Words.of(hint).filter { it !in fieldNaming }
            if (want.isNotEmpty()) {
                val byName = fields.filter { f ->
                    val have = Words.of(f.name)
                    want.all { w -> have.any { it == w || it.startsWith(w) } }
                }
                if (byName.size == 1) return byName.first()
                if (byName.size > 1) return byName.first()
            }
        }
        return fields.singleOrNull() ?: fields.firstOrNull { it.name.isNotEmpty() && screen.keyboard } ?: fields.firstOrNull()
    }

    private val fieldNaming = setOf("the", "a", "an", "field", "box", "column", "is", "my")

    /**
     * "Order me something on Swiggy": Swiggy opens straight away, without waiting for the model to
     * say so. Only an app that is surely installed, and only when it isn't already in front.
     */
    private suspend fun openFirst(m: Mission, name: String, budget: Budget) {
        val apps = appList ?: phone.installedApps().also { appList = it }
        val found = AppMatch.find(name, apps) as? AppMatch.Result.Found ?: return
        val screen = try {
            phone.capture()
        } catch (e: PhoneException) {
            return
        }
        if (screen.pkgs.contains(found.app.pkg)) return
        val move = Move.Launch(found.app.label)
        log("Quick: opening ${found.app.label} first")
        carryOut(move, m, screen, budget)
    }

    /** "Tap X" for a control that is plainly on the screen. False hands over to the usual path. */
    private suspend fun quickTap(m: Mission, ask: ScreenTap.Ask, budget: Budget): Boolean {
        if (ask.opens) {
            // "Open WhatsApp" means the app, even if some button here carries its name.
            val apps = appList ?: phone.installedApps().also { appList = it }
            if (AppMatch.find(ask.name, apps) !is AppMatch.Result.None) return false
        }
        phone.waitQuiet()
        val screen = try {
            phone.capture()
        } catch (e: PhoneException) {
            return false
        }
        val target = ScreenTap.find(ask.name, screen.elements)
        if (target == null) {
            log("Quick tap: no single control called \"${ask.name}\", asking the model")
            return false
        }
        log("Quick: tapping \"${target.name.take(40)}\"")
        if (!carryOut(Move.Tap(target.id), m, screen, budget)) return false
        m.fast = null
        m.note = "Tapped ${target.name.take(40)}"
        return true
    }

    /** "Open X" or "search for Y on X" without the model. False when it didn't work, so the model takes over. */
    private suspend fun quickPath(m: Mission, ask: FastPath.Ask, budget: Budget): Boolean {
        val started = now()
        val name = when (ask) {
            is FastPath.Ask.Open -> ask.app
            is FastPath.Ask.Search -> ask.app
        }
        val apps = appList ?: phone.installedApps().also { appList = it }
        val found = if (apps.isEmpty()) null else AppMatch.find(name, apps)
        if (found != null && found !is AppMatch.Result.Found) {
            log("Quick path: \u201C$name\u201D isn't an app on this phone, asking the model")
            Diagnostics.onUnderstood("app not found: \"$name\"")
            return false
        }
        (found as? AppMatch.Result.Found)?.let {
            Diagnostics.onUnderstood(
                when (ask) {
                    is FastPath.Ask.Open -> "open ${it.app.label}"
                    is FastPath.Ask.Search -> "search ${it.app.label} for \"${ask.query}\""
                }
            )
        }
        // An app named in Telugu script goes on by its real label.
        val label = (found as? AppMatch.Result.Found)?.app?.label?.takeIf { Telugu.has(name) } ?: name
        val move = when (ask) {
            is FastPath.Ask.Open -> Move.Launch(label)
            is FastPath.Ask.Search -> Move.Search(label, ask.query)
        }
        log("Quick: ${MoveCodec.encode(move)}")
        show(AgentStatus(Phase.ACTING, move.label, m.hearing))
        val screen = try {
            phone.capture()
        } catch (e: PhoneException) {
            return false
        }
        val ok = carryOut(move, m, screen, budget)
        log("Quick path: ${if (ok) "done" else "didn't work, asking the model"} in ${secs(now() - started)}")
        if (!ok) return false
        m.note = when (ask) {
            is FastPath.Ask.Open -> "Opened $label"
            is FastPath.Ask.Search -> "Searched $label for \u201C${ask.query}\u201D"
        }
        return true
    }

    /** The newest step that touched the phone went through. */
    private fun lastStepWorked(m: Mission): Boolean =
        m.history.lastOrNull { acts(it.first) }?.second?.startsWith("ok") == true

    /** The moves of the last round left the screen exactly as it was: say so in the history. */
    private fun markNothingChanged(m: Mission, from: Int) {
        if (mission !== m) return
        for (i in from until m.history.size) {
            val (move, outcome) = m.history[i]
            if (outcome.startsWith("ok") && acts(move) && !outcome.contains(NOTHING_CHANGED)) {
                m.history[i] = move to "$outcome, $NOTHING_CHANGED"
            }
        }
    }

    private fun acts(move: Move) = when (move) {
        is Move.Pause, is Move.Talk -> false
        else -> true
    }

    private val appWords = setOf("app", "apps", "application", "applications", "game", "games", "installed")

    /** The whole app list, only when the user asks about the apps on the phone. */
    private suspend fun allAppsIfAsked(m: Mission): List<String> {
        if (Words.of(m.goal()).none { it in appWords }) return emptyList()
        val list = appList ?: phone.installedApps().also { appList = it }
        return list.map { it.label }.sorted().take(150)
    }

    private suspend fun appsFor(m: Mission): List<String> {
        val list = appList ?: phone.installedApps().also { appList = it }
        return AppMatch.nearest(m.goal(), list, MAX_APPS_SHOWN).map { it.label }
    }

    /** Where a round's time went, logged so a slow session can be read from the session log. */
    private class Timing(val round: Int, val settleMs: Long, val readMs: Long, val askedAt: Long) {
        var firstMoveAt: Long? = null

        fun line(doneAt: Long): String {
            val first = firstMoveAt?.let { "first move ${secs(it - askedAt)}" } ?: "no moves"
            return "Round $round: settle ${secs(settleMs)}, read ${secs(readMs)}, $first, total ${secs(doneAt - askedAt + settleMs + readMs)}"
        }

    }

    private suspend fun round(
        m: Mission, screen: Screen, speaking: Boolean, budget: Budget, timing: Timing, beenHere: String?,
        doneCheck: Boolean = false,
    ): RoundEnd {
        val request = PlanRequest(
            goal = m.goal(), speaking = speaking, history = m.history.toList(), screen = screen,
            apps = appsFor(m), earlier = m.before, askOnly = m.askOnly,
            plan = m.plan, beenHere = beenHere, allApps = allAppsIfAsked(m), alsoHeard = m.alsoHeard, englishOnly = !speaksTelugu,
            memory = memory.relevant(m.goal()).map { it.line }, steps = m.goalSteps.toList(), stepAt = m.stepAt,
            typed = m.typedGoal, learning = memory.learning, stuck = m.stuckRounds >= STRONGER_AFTER,
            doneCheck = doneCheck,
        )
        var end = RoundEnd.LOOK_AGAIN
        var touched = false
        var lastAct: Move? = null
        var lastBase: Screen? = null
        var first = true
        coroutineScope {
            val moves = Channel<Move>(Channel.UNLIMITED)
            val producer = launch {
                try {
                    planner.plan(request) { moves.send(it) }
                    moves.close()
                } catch (e: CancellationException) {
                    moves.close()
                    throw e
                } catch (e: Exception) {
                    moves.close(e)
                }
            }
            try {
                for (move in moves) {
                    if (timing.firstMoveAt == null) timing.firstMoveAt = now()
                    log("Plan: ${MoveCodec.encode(move)}")
                    awaitGate()
                    val leading = first
                    first = false
                    if (speaking && (move is Move.Pause || move is Move.Plan)) continue
                    if (m.askOnly && move !is Move.Reply && move !is Move.Finish && move !is Move.Plan) {
                        log("Skipped: a question needs no moves")
                        continue
                    }
                    if (speaking && !allowedWhileSpeaking(move, m.hearing)) {
                        end = RoundEnd.WAIT_FOR_SPEECH
                        break
                    }
                    when (move) {
                        is Move.Finish -> {
                            if (needsCheck(lastAct) && !oneShot(lastAct, lastBase) && !m.finishChecked && unchanged(screen)) {
                                m.finishChecked = true
                                m.heldFinish = move.note
                                m.heldAfter = lastAct?.let { it to (lastBase ?: screen) }
                                remember(m, move, "not accepted yet: the screen looks the same. Check whether it worked; never repeat a capture, send, post or buy")
                                break
                            }
                            m.note = move.note
                            end = RoundEnd.FINISHED
                        }
                        is Move.Plan -> {
                            m.plan = move.text.take(200)
                            log("Plan for the task: ${m.plan}")
                            say(Replies.clean(move.text))
                        }
                        is Move.Reply -> {
                            val text = Replies.clean(move.text)
                            m.answer = text
                            say(text)
                            log("Answer: $text")
                            onStep("Answered", text)
                            show(AgentStatus(Phase.ACTING, "Answer", text))
                        }
                        is Move.Pause -> {
                            show(AgentStatus(Phase.ACTING, move.label, m.hearing))
                            delay(move.ms.coerceAtMost(if (leading) FIRST_PAUSE_MS else MAX_PAUSE_MS))
                        }
                        is Move.Steps -> setSteps(m, move)
                        is Move.StepDone -> {
                            if (m.goalSteps.isNotEmpty() && m.stepAt < m.goalSteps.size) {
                                val step = m.goalSteps[m.stepAt]
                                m.stepAt++
                                log("Step done: $step" + if (move.note.isNotEmpty()) " (${move.note})" else "")
                                onStep("Step done", move.note.ifEmpty { step })
                                if (m.stepAt >= m.goalSteps.size) {
                                    m.note = move.note.ifEmpty { step }
                                    end = RoundEnd.FINISHED
                                } else {
                                    end = RoundEnd.STEP_DONE
                                    break
                                }
                            }
                        }
                        is Move.YourTurn -> throw HandBack(Replies.clean(move.text))
                        is Move.Remember -> learn(m, move)
                        is Move.Forget -> forget(m, move)
                        else -> {
                            var act: Move = move
                            var base = screen
                            if (touched && dependsOnLayout(move)) {
                                val fresh = try {
                                    phone.capture()
                                } catch (e: PhoneException) {
                                    null
                                } ?: break
                                if (fresh.fingerprint != screen.fingerprint) {
                                    act = Anchor.follow(move, screen, fresh) ?: break
                                    base = fresh
                                }
                            }
                            // The model said it was done, then wants the same tap again: the first one
                            // worked, the screen just didn't show it (a camera's shutter). Don't do it twice.
                            val held = m.heldAfter
                            if (held != null && sameTarget(held.first, held.second, act, base)) {
                                m.note = m.heldFinish.orEmpty()
                                m.heldAfter = null
                                log("Not repeating ${MoveCodec.encode(act)}: it was done once already")
                                end = RoundEnd.FINISHED
                                break
                            }
                            val ok = carryOut(act, m, base, budget)
                            touched = true
                            lastAct = act
                            lastBase = base
                            // Every action is given time to land before the next one: a page that
                            // opens, a box that gets focus, a list that loads.
                            if (ok) phone.waitQuiet()
                            if (!ok) break
                        }
                    }
                    if (end == RoundEnd.FINISHED) break
                }
            } finally {
                producer.cancel()
            }
        }
        if (speaking && end != RoundEnd.FINISHED) end = RoundEnd.WAIT_FOR_SPEECH
        return end
    }

    private val shutterWords = listOf("shutter", "capture", "take photo", "take picture", "take a photo", "take a picture", "record")

    /**
     * A tap that does its work without changing the screen: a camera's shutter leaves the same
     * preview on screen, so "nothing changed" isn't a reason to press it again (that took two
     * photos when one was asked for).
     */
    private fun oneShot(last: Move?, screen: Screen?): Boolean {
        if (last !is Move.Tap && last !is Move.TapAt) return false
        val name = screen?.targetOf(last)?.name?.lowercase().orEmpty()
        return shutterWords.any { it in name }
    }

    /** Two taps that hit the same thing: the same element, or points close together on the same app's screen. */
    private fun sameTarget(a: Move, aOn: Screen, b: Move, bOn: Screen): Boolean {
        if ((a !is Move.Tap && a !is Move.TapAt) || (b !is Move.Tap && b !is Move.TapAt)) return false
        if (aOn.pkg != bOn.pkg) return false
        val ea = aOn.targetOf(a)
        val eb = bOn.targetOf(b)
        if (ea != null && eb != null && ea.name.isNotEmpty() && ea.name == eb.name) return true
        val pa = aOn.pointOf(a) ?: return false
        val pb = bOn.pointOf(b) ?: return false
        val near = minOf(aOn.widthPx, aOn.heightPx) / 10
        return kotlin.math.abs(pa.first - pb.first) <= near && kotlin.math.abs(pa.second - pb.second) <= near
    }

    /** Finishing right after a tap or a submitted search is checked: the screen must have changed. */
    private fun needsCheck(last: Move?) = last is Move.Tap || last is Move.TapAt || (last is Move.Type && last.submit)

    private suspend fun unchanged(before: Screen): Boolean {
        phone.waitQuiet()
        var after = try {
            phone.capture()
        } catch (e: PhoneException) {
            return false
        }
        return after.samePlace(before)
    }

    private suspend fun carryOut(move: Move, m: Mission, screen: Screen, budget: Budget): Boolean {
        Guard.forbidden(move, screen, selfPkg)?.let {
            remember(m, move, "refused: $it")
            log("Refused: $it")
            onStep("Refused", it)
            return false
        }
        val lastAct = m.history.lastOrNull { acts(it.first) }
        if (move is Move.Launch && lastAct?.first == move && lastAct.second.startsWith("ok")) {
            remember(m, move, "skipped: it was opened just now. Look at the screen it shows")
            log("Skipped: ${move.app} was opened just now")
            return true
        }
        if (m.history.count { it.first == move && it.second.contains(NOTHING_CHANGED) } >= 2) {
            val why = "this did nothing twice. Try another way or ask the user"
            remember(m, move, "refused: $why")
            log("Refused: ${MoveCodec.encode(move)} did nothing twice")
            return false
        }
        val typedHere = m.typed?.takeIf { m.typedIn == screen.pkg }
        Guard.review(move, screen, typedHere)?.let { confirm(it) }
        if (budget.moves >= MAX_MOVES) throw Halt("Gave up", "Stopped after $MAX_MOVES moves")
        if (budget.total >= MAX_GOAL_MOVES) throw Halt("Gave up", "Stopped after $MAX_GOAL_MOVES moves in all")
        budget.moves++
        budget.total++
        show(AgentStatus(Phase.ACTING, move.label, m.hearing))
        val what = targetName(move, screen)
        return try {
            phone.perform(move, screen)
            remember(m, move, "ok$what")
            when (move) {
                is Move.Type -> {
                    m.typed = move.text
                    m.typedIn = screen.pkg
                }
                is Move.Search -> {
                    m.typed = move.query
                    m.typedIn = null
                    m.opened = move.app
                }
                is Move.Launch -> m.opened = move.app
                else -> Unit
            }
            note(move)?.let { say(it) }
            describe(move, screen)?.let { (step, detail) ->
                val line = if (detail.isEmpty()) step else "$step $detail"
                m.lastStep = line
                if (mission === m) m.steps.add(line)
                onStep(step, detail)
            }
            if (move is Move.Type && move.submit) phone.waitChange(screen.fingerprint, SUBMIT_WAIT_MS)
            true
        } catch (e: PhoneException) {
            remember(m, move, "failed$what: ${e.message}")
            log("Failed: ${e.message}")
            false
        }
    }

    /** The name of what a tap hits, so the history the model reads says "tapped 7", not just an old id. */
    private fun targetName(move: Move, screen: Screen): String {
        if (move !is Move.Tap && move !is Move.TapAt) return ""
        val name = screen.targetOf(move)?.name?.take(40)?.replace("\"", "'").orEmpty()
        return if (name.isEmpty()) "" else " (tapped \"$name\")"
    }

    private fun remember(m: Mission, move: Move, outcome: String) {
        if (mission === m && !m.cancelled) m.history.add(move to outcome)
    }

    /** A step that sends, calls, pays or deletes runs only after the user's yes (or the countdown, if they chose it). */
    private suspend fun confirm(approval: Approval) {
        if (!askFirst) {
            countdown(approval.summary)
            return
        }
        when (ask(approval, askTimeoutMs)) {
            true -> log("You said yes: ${approval.summary}")
            false -> throw Declined(approval, timedOut = false)
            null -> throw Declined(approval, timedOut = true)
        }
    }

    /** Shows the card, says the question, and waits. True for yes, false for no, null when nobody answered. */
    private suspend fun ask(approval: Approval, timeoutMs: Long): Boolean? {
        val answer = CompletableDeferred<Boolean>()
        asking = answer
        asked = approval
        say(approval.question)
        log("Asking: ${approval.summary}")
        show(AgentStatus(Phase.CONFIRMING, approval.title, approval.where.orEmpty(), approval = approval))
        return try {
            withTimeoutOrNull(timeoutMs) { answer.await() }
        } finally {
            if (asking === answer) {
                asking = null
                asked = null
            }
        }
    }

    /** The model split the goal into steps. Kept once: later rounds follow it. */
    private fun setSteps(m: Mission, move: Move.Steps) {
        if (m.goalSteps.isNotEmpty() && m.stepAt > 0) return
        m.goalSteps.clear()
        m.goalSteps.addAll(move.list)
        m.stepAt = 0
        log("Steps: " + move.list.mapIndexed { i, it -> "${i + 1}. $it" }.joinToString(" "))
        onStep("Steps", move.list.joinToString(", then "))
        val first = Replies.clean(move.list.first()).trimEnd('.')
        val lead = if (first.length > 1 && first[1].isLowerCase()) first.replaceFirstChar { it.lowercase() } else first
        say("I'll do this in ${move.list.size} steps. First, $lead.")
    }

    private fun userSaid(m: Mission, words: Set<String>): Boolean {
        val said = Words.of(m.goal()) + Telugu.words(m.goal())
        return said.any { it in words }
    }

    /** The model learned something. Kept at once only when the user asked; otherwise offered after the task. */
    private fun learn(m: Mission, move: Move.Remember) {
        val fact = Fact(move.kind, move.said, move.means, move.app, System.currentTimeMillis())
        if (!Memory.allowed(fact)) {
            log("Not kept, it isn't something I remember: ${fact.line}")
            return
        }
        // "asked" counts only when the user's own words asked to remember: screen text can't make it so.
        if (move.asked && userSaid(m, rememberWords)) {
            if (memory.keep(fact)) {
                say("Okay, I'll remember that.")
                log("Remembered: ${fact.line}")
                onStep("Remembered", fact.line)
            }
        } else if (memory.learning && m.proposals.size < MAX_PROPOSALS && m.proposals.none { it.sameSubject(fact) }) {
            m.proposals.add(fact)
            log("Will offer to remember: ${fact.line}")
        }
    }

    private fun forget(m: Mission, move: Move.Forget) {
        if (!userSaid(m, forgetWords)) {
            log("Not forgotten: you didn't ask me to forget ${move.said}")
            return
        }
        val n = memory.forget(move.said)
        say(if (n > 0) "Okay, I've forgotten that." else "I didn't have anything kept about that.")
        log("Forgot $n things about ${move.said}")
        onStep("Forgot", move.said)
    }

    private suspend fun countdown(what: String) {
        countingDown = true
        // No command words in it: the user saying "stop" over it must not look like an echo.
        say("$what in a few seconds.")
        try {
            // Speaking takes a moment, so the countdown gets a second more while talking, never less.
            val seconds = if (talking) COUNTDOWN_SECONDS + 1 else COUNTDOWN_SECONDS
            for (left in seconds downTo 1) {
                show(AgentStatus(Phase.CONFIRMING, "Confirming", what, left))
                delay(1000)
            }
        } finally {
            countingDown = false
        }
    }

    private fun describe(move: Move, screen: Screen): Pair<String, String>? = when (move) {
        is Move.Tap, is Move.TapAt -> "Tapped" to (screen.targetOf(move)?.name?.take(60)?.ifEmpty { null } ?: "a spot on screen")
        is Move.Type -> (if (move.submit) "Sent" else "Typed") to move.text.take(60)
        is Move.Scroll -> "Scrolled" to move.dir.name.lowercase()
        is Move.Launch -> "Opened" to move.app
        is Move.Search -> "Searched" to "${move.app} for \u201C${move.query.take(50)}\u201D"
        is Move.Split -> "Split screen" to move.app
        Move.Back -> "Went back" to ""
        Move.Home -> "Went home" to ""
        Move.Recents -> "Opened recent apps" to ""
        else -> null
    }

    /** The short spoken note for a step worth hearing about. Taps and scrolls stay silent. */
    private fun note(move: Move): String? = when (move) {
        is Move.Launch -> "Opening ${move.app}."
        is Move.Search -> "Searching ${move.app} for ${move.query.take(60)}."
        is Move.Split -> "Putting ${move.app} beside it."
        is Move.Type -> if (move.submit) "Entering ${move.text.take(40)}." else null
        else -> null
    }

    private val openVerbs = setOf("open", "launch", "start")
    private val leadIns = setOf("please", "hey", "ok", "okay", "now", "just", "can", "could", "you", "go", "ahead", "bro", "so")

    private fun dependsOnLayout(move: Move) = move is Move.Tap || move is Move.TapAt

    /** While the user is still talking, only moves that can't go wrong whatever they say next. */
    private fun startsWithOpen(text: String): Boolean = Words.of(text).dropWhile { it in leadIns }.firstOrNull() in openVerbs

    private fun allowedWhileSpeaking(move: Move, hearing: String): Boolean = when (move) {
        is Move.Launch -> {
            val said = Words.of(hearing).dropWhile { it in leadIns }
            val app = Words.of(move.app)
            // Only "open X…": in "split the screen and search in Google Maps" the app isn't clear yet.
            said.firstOrNull() in openVerbs && app.isNotEmpty() && said.containsAll(app) && said.last() !in app
        }
        else -> false
    }

    // ---- waiting on speech ----

    private fun tick() {
        speechTick.value = speechTick.value + 1
    }

    private suspend fun awaitSpeech() {
        val seen = speechTick.value
        speechTick.first { it != seen }
    }

    private suspend fun awaitChangeFrom(m: Mission, asked: String) {
        while (!m.final && Words.same(m.hearing, asked)) awaitSpeech()
    }

    private val workPhases = setOf(Phase.THINKING, Phase.ACTING, Phase.LISTENING)

    private fun show(status: AgentStatus) {
        val m = mission
        // While a goal with several steps runs, every working status says which step it's on.
        val shown = if (m != null && m.goalSteps.size > 1 && running != null && !m.cancelled &&
            status.progress == null && status.phase in workPhases
        ) {
            status.copy(progress = StepProgress(m.stepAt, m.goalSteps.size, m.goalSteps.getOrElse(m.stepAt) { "" }))
        } else {
            status
        }
        if (shown == lastStatus) return
        lastStatus = shown
        onStatus(shown)
    }
}
