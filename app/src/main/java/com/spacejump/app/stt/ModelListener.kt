// Changed for the private build of Jarvis (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.stt

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.spacejump.app.agent.Echo
import com.spacejump.app.speech.Listening
import com.spacejump.app.stt.core.Endpointer
import com.spacejump.app.stt.core.LanguagePick
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Listens with the downloaded on-device models instead of the phone's recognizer. It finds each
 * sentence by loudness; while you speak, the English model writes down what it has heard so far
 * (about every 0.6 s) so the words show up as you talk, and when you stop the models write the
 * whole sentence. If the models can't open, or keep failing or running slowly, [onGiveUp] hands
 * listening back to the phone's recognizer. Callbacks run on the main thread.
 */
class ModelListener(
    private val context: Context,
    private val language: String,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String, List<String>) -> Unit,
    private val onProblem: (String) -> Unit,
    private val onVoice: () -> Unit = {},
    private val onSpeechEnd: () -> Unit = {},
    private val onNote: (String) -> Unit = {},
    private val onBargeIn: () -> Unit = {},
    /** The models can't be used; the reason is in plain words. */
    private val onGiveUp: (String) -> Unit = {},
    private val englishOnly: Boolean = false,
) : Listening {

    @Volatile var apps: List<String> = emptyList()
    override var bias: List<String> = emptyList()

    private companion object {
        /** How often words are written down while you are still talking. */
        const val PARTIAL_EVERY_MS = 600L
        /** A sentence taking longer than this to write down counts as slow. */
        const val SLOW_MS = 4000L
        const val SLOW_OR_FAILED_LIMIT = 2
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Jarvis-stt") }
    private val endpointer = SttEngine.sentenceFinder(context)
    private var mic: MicFrames? = null
    @Volatile private var running = false
    @Volatile private var ready = false
    private val partialBusy = AtomicBoolean(false)
    private val troubles = AtomicInteger(0)

    // Audio of the sentence being spoken, for words-so-far; touched only on the mic thread.
    private val soFar = ArrayList<FloatArray>()
    private var lastPartialAt = 0L
    private var partialText = ""

    private var recentSpeech: String? = null
    private var recentUntil = 0L
    override var speaking: String? = null
        set(value) {
            if (field != null && field != value) {
                recentSpeech = field
                recentUntil = SystemClock.elapsedRealtime() + 1200L
            }
            field = value
        }

    /** Ignores Jarvis's own voice; other words while it speaks stop the voice. */
    private fun ownVoice(text: String): Boolean {
        if (SystemClock.elapsedRealtime() < recentUntil && Echo.isDelayedEcho(text, recentSpeech.orEmpty())) return true
        val now = speaking ?: return false
        if (Echo.isEcho(text, now)) return true
        speaking = null
        onBargeIn()
        return false
    }

    override fun start() {
        if (running) return
        running = true
        // Telugu asked for but not on the phone: say so in plain words instead of hearing only
        // English and failing silently on Telugu speech.
        if (language != "en-IN" && SttEngine.teluguEntry(context) == null) {
            onNote(
                "The Telugu speech model isn't on this phone yet, so I can only hear English. " +
                    "Settings, On-device speech, downloads it (about 137 MB)."
            )
        }
        worker.execute {
            try {
                val started = SystemClock.elapsedRealtime()
                // Open the models before the first sentence, so it isn't slow.
                SttEngine.englishEntry(context)?.let { if (language != "te-IN") SttEngine.get(context, it) }
                SttEngine.teluguEntry(context)?.let { if (language != "en-IN" || SttEngine.englishEntry(context) == null) SttEngine.get(context, it) }
                ready = true
                val ms = SystemClock.elapsedRealtime() - started
                main.post { if (running) onNote("On-device speech models ready in $ms ms (${SttEngine.nativeMb()} MB in use)") }
            } catch (e: Throwable) {
                giveUp("The speech models couldn't open (${e.message})")
            }
        }
        val frames = MicFrames(onFrame = ::frame, onFailure = { reason -> giveUp("The microphone stopped ($reason)") })
        try {
            frames.start()
            mic = frames
            val finder = if (endpointer is com.spacejump.app.stt.core.VadEndpointer) "voice detector" else "loudness"
            onNote("Listening with on-device models (${frames.description}, sentences found by $finder)")
        } catch (e: Exception) {
            running = false
            main.post { onGiveUp("The microphone couldn't open for the models (${e.message})") }
        }
    }

    private fun giveUp(reason: String) {
        main.post {
            if (!running) return@post
            stop()
            onGiveUp(reason)
        }
    }

    // Mic thread.
    private fun frame(audio: FloatArray) {
        if (!running) return
        val event = endpointer.feed(audio)
        if (endpointer.speaking) soFar.add(audio)
        when (event) {
            Endpointer.Event.VoiceStarted -> {
                lastPartialAt = SystemClock.elapsedRealtime()
                partialText = ""
                main.post { if (running && speaking == null) onVoice() }
            }
            Endpointer.Event.Dropped -> {
                soFar.clear()
                main.post { if (running) onSpeechEnd() }
            }
            is Endpointer.Event.Sentence -> {
                soFar.clear()
                main.post { if (running) onSpeechEnd() }
                worker.execute { transcribe(event.audio) }
            }
            null -> if (endpointer.speaking) maybePartial()
        }
    }

    /** Writes down the words so far, when the English model is free and not too much time has passed. */
    private fun maybePartial() {
        if (language == "te-IN" || !ready) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastPartialAt < PARTIAL_EVERY_MS) return
        if (!partialBusy.compareAndSet(false, true)) return
        lastPartialAt = now
        val audio = FloatArray(soFar.sumOf { it.size })
        var at = 0
        for (f in soFar) {
            f.copyInto(audio, at)
            at += f.size
        }
        worker.execute {
            try {
                val entry = SttEngine.englishEntry(context) ?: return@execute
                val text = Repeats.collapse(SttEngine.get(context, entry).transcribe(audio))
                if (text.isNotEmpty() && text != partialText) {
                    partialText = text
                    main.post { if (running && endpointer.speaking && speaking == null) onPartial(text) }
                }
            } catch (_: Throwable) {
            } finally {
                partialBusy.set(false)
            }
        }
    }

    // Worker thread.
    private fun transcribe(audio: FloatArray) {
        if (!running) return
        val started = SystemClock.elapsedRealtime()
        val heard = try {
            SttEngine.hear(context, language, audio)
        } catch (e: Throwable) {
            trouble("The speech model failed (${e.message})")
            main.post { if (running) understand("", null) }
            return
        }
        val ms = SystemClock.elapsedRealtime() - started
        if (ms > SLOW_MS) trouble("The speech models are too slow on this phone (${ms / 1000.0} s for one sentence)") else troubles.set(0)
        val seconds = "%.1f".format(audio.size / 16_000.0)
        main.post {
            if (!running) return@post
            val which = if (heard.picked == LanguagePick.Pick.TELUGU) "Telugu model" else "English model"
            onNote("$which: \u201C${heard.text.trim()}\u201D ($seconds s of speech, written in $ms ms" +
                (heard.english?.let { e -> heard.telugu?.let { t -> "; English ${e.ms} ms, Telugu ${t.ms} ms" } } ?: "") + ")" +
                (heard.other?.let { ", other model heard \u201C$it\u201D" } ?: ""))
            understand(heard.text.trim(), heard.other)
        }
    }

    /** Main thread. The on-device model's words go straight on: no recording is sent anywhere to hear them. */
    private fun understand(modelText: String, other: String?) {
        deliver(modelText, listOfNotNull(other))
    }

    /** Words that are safe and quick to act on at once, even from the on-device model. */
    private fun quick(text: String): Boolean {
        if (text.isBlank()) return false
        return com.spacejump.app.agent.QuickCommand.match(text) != null ||
            com.spacejump.app.agent.FastPath.parse(text) != null ||
            com.spacejump.app.agent.Consent.parse(text) != null ||
            com.spacejump.app.agent.ShortWords.onlyFiller(text)
    }

    private fun deliver(text: String, others: List<String>) {
        val t = Repeats.collapse(text)
        if (t.isEmpty()) {
            onFinal("", emptyList())
            return
        }
        if (ownVoice(t)) {
            onNote("Ignored while speaking: $t")
            return
        }
        onFinal(t, others.map { Repeats.collapse(it) }.filter { it.isNotEmpty() && it != t }.distinct())
    }

    private fun trouble(reason: String) {
        main.post { if (running) onNote(reason) }
        if (troubles.incrementAndGet() >= SLOW_OR_FAILED_LIMIT) giveUp(reason)
    }

    override fun stop() {
        if (!running) return
        running = false
        mic?.close()
        mic = null
        endpointer.reset()
        main.removeCallbacksAndMessages(null)
        // Give the memory back once listening ends.
        worker.execute { SttEngine.closeAll() }
        worker.shutdown()
    }
}
