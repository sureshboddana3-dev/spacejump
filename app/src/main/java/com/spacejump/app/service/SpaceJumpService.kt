// Changed for the private build of Jarvis (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.service

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.spacejump.app.R
import com.spacejump.app.agent.Pilot
import com.spacejump.app.agent.AgentStatus
import com.spacejump.app.agent.AppMatch
import com.spacejump.app.agent.Hearing
import com.spacejump.app.data.AppSettings
import com.spacejump.app.data.MemoryStore
import com.spacejump.app.model.ApiKeys
import com.spacejump.app.data.SecretStore
import com.spacejump.app.model.BackedUpPlanner
import com.spacejump.app.model.ModelPlanner
import com.spacejump.app.phone.AccessibilityPhone
import com.spacejump.app.phone.PaymentApps
import com.spacejump.app.phone.PaymentPolicy
import android.view.accessibility.AccessibilityWindowInfo
import com.spacejump.app.speech.Listening
import com.spacejump.app.speech.SpeechListener
import com.spacejump.app.stt.ModelListener
import com.spacejump.app.stt.SttEngine
import com.spacejump.app.stt.SpeechModels
import com.spacejump.app.ui.MainActivity
import com.spacejump.app.ui.StatusOverlay
import com.spacejump.app.ui.TypeBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The accessibility service: it reads and drives the screen, draws the status pill, and while
 * a session runs, listens and hands what it hears to the agent loop.
 */
class SpaceJumpService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SpaceJumpService? = null
            private set

        private const val CHANNEL = "session"
        private const val RESULTS = "results"
        private const val NOTIFICATION_ID = 1
        private const val RESULT_ID = 2
        /** A typed command waits this long, so the type bar is gone before the screen is read. */
        private const val TYPE_SETTLE_MS = 250L
        private const val ACTION_STOP = "com.spacejump.app.STOP_SESSION"
        private const val IDLE_STOP_MS = 5 * 60_000L
        /** The banner warns this long before the idle stop. */
        private const val IDLE_WARN_MS = 30_000L
    }

    private var scope: CoroutineScope? = null
    private var pilot: Pilot? = null
    private lateinit var payments: PaymentPolicy
    private var disabling = false
    private var phone: AccessibilityPhone? = null
    private var speech: Listening? = null
    private var speaker: Speaker? = null
    private var knownApps: List<AppMatch.App> = emptyList()
    private var overlay: StatusOverlay? = null
    private var typeBar: TypeBar? = null
    private var activity: SessionActivity? = null
    /** The Telugu-not-set-up line is spoken once a session, not every time. */
    private var teluguWarned = false

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            stopSession()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (com.spacejump.app.BuildConfig.DEBUG) SessionBus.echo = { android.util.Log.i("Jarvis", it) }
        disabling = false
        payments = PaymentApps.policy(this)
        instance = this
        SessionBus.serviceConnected.value = true
        registerReceiver(stopReceiver, IntentFilter(ACTION_STOP), Context.RECEIVER_NOT_EXPORTED)
        if (protectedAppVisible()) turnOffAccess()
    }

    // Only inspect package identities while idle. Never start a voice session for detection.
    private fun protectedAppVisible(): Boolean =
        payments.protects(rootInActiveWindow?.packageName?.toString()) || windows.any {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && payments.protects(it.root?.packageName?.toString())
        }

    /** Saves what the app in front shows to accessibility, [delayMs] from now, as a file in Downloads. */
    fun saveScreenDump(delayMs: Long, done: (String) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        main.postDelayed({
            val message = try {
                val saved = ScreenDump.save(this) { payments.protects(it) }
                "Saved \u201C${saved.name}\u201D in Downloads (${saved.views} views)" +
                    if (saved.skipped.isNotEmpty()) ". A payment app on screen was left out" else ""
            } catch (e: Exception) {
                "Couldn't save the screen (${e.message})"
            }
            SessionBus.add(message)
            done(message)
        }, delayMs)
    }

    fun reloadPaymentApps() {
        if (disabling) return
        stopSession()
        payments = PaymentApps.policy(this)
        if (protectedAppVisible()) turnOffAccess()
    }

    fun turnOffAccess() {
        if (disabling) return
        disabling = true
        phone?.invalidate()
        try {
            disableSelf()
        } finally {
            stopSession()
            instance = null
            SessionBus.serviceConnected.value = false
            SessionBus.add("Jarvis accessibility switch-off requested")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (disabling || !::payments.isInitialized || event == null) return
        val changed = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        if (payments.protects(event.packageName?.toString()) || (changed && protectedAppVisible())) {
            turnOffAccess()
            return
        }
        phone?.noteEvent()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        stopSession()
        try {
            unregisterReceiver(stopReceiver)
        } catch (e: IllegalArgumentException) {
            // It was never registered.
        }
        instance = null
        SessionBus.serviceConnected.value = false
        super.onDestroy()
    }

    /** Starts listening and acting. Returns a problem to show the user, or null when it started. */
    fun startSession(): String? {
        if (pilot != null) return null
        if (disabling) return "Turn on accessibility after leaving the excluded app"
        payments = PaymentApps.policy(this)
        if (protectedAppVisible()) {
            turnOffAccess()
            return "Close excluded apps before starting Jarvis"
        }
        val hands = AccessibilityPhone(this, payments, ::stopSession, ::turnOffAccess)
        val secrets = SecretStore(this)
        val settings = AppSettings(this)
        // The one brain: the user's own free Google AI Studio key. Without it the app says so
        // plainly here, before it starts listening, instead of failing later on the first command.
        val key = secrets.geminiKey
        if (key.isBlank()) {
            return "Add your free Google AI Studio key in Settings first: open aistudio.google.com, tap Get API key, create one and paste it there. Jarvis can't think without it."
        }
        val main = ModelPlanner(settings.brainModel, key)

        startForegroundNotice()

        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = sessionScope
        val bar = TypeBar(this) { text -> submitTyped(text) }
        typeBar = bar
        val statusOverlay = StatusOverlay(
            this,
            onStop = { pilot?.stop() },
            onCancel = { pilot?.cancelCountdown() },
            onApprove = { pilot?.approve() },
            onResume = { pilot?.resume() },
            onKeyboard = { bar.toggle() },
        )
        overlay = statusOverlay
        statusOverlay.show()
        hands.aside = { away ->
            statusOverlay.stepAside(away)
            bar.stepAside(away)
        }

        val voice = Speaker(
            this, settings.language,
            onSpeaking = { text -> speech?.speaking = text },
            onVoices = { telugu ->
                pilot?.speaksTelugu = telugu
                if (!telugu) SessionBus.add("This phone has no Telugu voice, so replies are in English")
            },
        )
        speaker = voice

        phone = hands
        // One model, one host: there is no backup to race against.
        val planner = BackedUpPlanner(main, null, note = { SessionBus.add(it) }, race = false)
        val agent = Pilot(
            phone = hands,
            planner = planner,
            scope = sessionScope,
            onStatus = { status ->
                SessionBus.status.value = status
                statusOverlay.update(status)
            },
            log = { SessionBus.add(it) },
            selfPkg = packageName,
            onStep = { what, detail -> SessionBus.step(what, detail) },
            speak = { text -> voice.say(text) },
            askFirst = settings.askFirst,
            memory = MemoryStore.of(this),
            onGoalEnd = { title, lines -> notifyResult(title, lines) },
        )
        pilot = agent

        val activity = SessionActivity(SystemClock.elapsedRealtime())
        this.activity = activity
        fun heardSpeech() {
            activity.speech(SystemClock.elapsedRealtime())
            statusOverlay.keepScreenOn(true)
        }

        fun phoneListener(): SpeechListener = SpeechListener(
            context = this,
            language = settings.language,
            onPartial = { text ->
                heardSpeech()
                SessionBus.heard.value = text
                com.spacejump.app.agent.Diagnostics.onHeard(text)
                statusOverlay.updateHeard(text)
                agent.onHeard(text, final = false)
            },
            onFinal = { text, others ->
                if (text.isNotBlank()) {
                    heardSpeech()
                    SessionBus.heard.value = text
                    com.spacejump.app.agent.Diagnostics.onHeard(text)
                    statusOverlay.updateHeard(text)
                }
                agent.onHeard(text, final = true, alsoHeard = others)
            },
            onProblem = { problem ->
                SessionBus.add(problem)
                statusOverlay.update(AgentStatus(com.spacejump.app.agent.Phase.ERROR, "Speech", problem))
            },
            onNote = { note -> SessionBus.add(note) },
            choose = { guesses -> Hearing.pick(guesses, knownApps) },
            onBargeIn = {
                voice.quiet()
                SessionBus.add("You spoke over me, so I stopped talking")
            },
            onVoice = {
                // While a video or music plays, its own sound would pause the work: wait for words instead.
                val audio = getSystemService(AudioManager::class.java)
                if (audio?.isMusicActive != true) {
                    heardSpeech()
                    agent.onVoice()
                }
            },
            onSpeechEnd = { activity.speechEnded(SystemClock.elapsedRealtime()) },
        )

        val onPartialWords = { text: String ->
            heardSpeech()
            SessionBus.heard.value = text
            com.spacejump.app.agent.Diagnostics.onHeard(text)
            statusOverlay.updateHeard(text)
            agent.onHeard(text, final = false)
        }
        val useModels = SpeechModels.inUse(this)
        SessionBus.add(
            if (useModels) {
                "Listening with the on-device speech models: " +
                    listOfNotNull(SttEngine.englishEntry(this)?.label, SttEngine.teluguEntry(this)?.label).joinToString(" and ")
            } else {
                "Listening with the phone's recognizer. Download the on-device speech models in Settings to use them instead"
            }
        )
        if (useModels) {
            SessionBus.add("Speech stays on this phone: the downloaded models hear you, and no recording leaves the phone")
        }
        // Telugu asked for but not hearable: one plain line, spoken once, instead of failing quietly.
        val wantsTelugu = SpeechModels.wantsTelugu(settings.language)
        val teluguReady = SpeechModels.teluguReady(this)
        if (wantsTelugu && !teluguReady) {
            val why = if (useModels) {
                "The Telugu speech model isn't on this phone yet, so I can only hear English. " +
                    "Settings, On-device speech, downloads it (about 137 MB)."
            } else {
                "Telugu: the phone's own recognizer may not hear it. In Settings, On-device speech, " +
                    "download the English and Telugu models so Jarvis hears Telugu on the phone."
            }
            SessionBus.add(why)
            if (!teluguWarned) {
                teluguWarned = true
                voice.say("Telugu isn't set up on this phone yet. I'll try my best in English.")
            }
        }
        val listener: Listening = if (useModels) ModelListener(
            context = this,
            language = settings.language,
            englishOnly = settings.language == "en-IN",
            onPartial = onPartialWords,
            onFinal = { text, others ->
                if (text.isNotBlank()) {
                    heardSpeech()
                    SessionBus.heard.value = text
                    com.spacejump.app.agent.Diagnostics.onHeard(text)
                    statusOverlay.updateHeard(text)
                }
                agent.onHeard(text, final = true, alsoHeard = others)
            },
            onProblem = { problem ->
                SessionBus.add(problem)
                statusOverlay.update(AgentStatus(com.spacejump.app.agent.Phase.ERROR, "Speech", problem))
            },
            onNote = { note -> SessionBus.add(note) },
            onBargeIn = {
                voice.quiet()
                SessionBus.add("You spoke over me, so I stopped talking")
            },
            onVoice = {
                val audio = getSystemService(AudioManager::class.java)
                if (audio?.isMusicActive != true) {
                    heardSpeech()
                    agent.onVoice()
                }
            },
            onSpeechEnd = { activity.speechEnded(SystemClock.elapsedRealtime()) },
            onGiveUp = { reason ->
                // The models can't be used right now: carry on with the phone's recognizer.
                SessionBus.add("$reason, so I'm listening with the phone's recognizer instead")
                if (scope === sessionScope) {
                    speech?.stop()
                    val phone = phoneListener()
                    speech = phone
                    phone.bias = Hearing.biasing(knownApps)
                    phone.start()
                }
            },
        ) else phoneListener()
        speech = listener
        listener.start()
        sessionScope.launch {
            knownApps = hands.installedApps()
            // Says plainly whether the phone lets Jarvis see its apps: a spoken app name can only be
            // found when the list is there.
            SessionBus.add(
                if (knownApps.isEmpty()) {
                    "Jarvis can't see the apps on this phone, so a spoken app name can't be found"
                } else {
                    "Jarvis can see ${knownApps.size} apps on this phone"
                }
            )
            speech?.bias = Hearing.biasing(knownApps)
            (speech as? ModelListener)?.apps = knownApps.map { it.label }
        }

        SessionBus.timeline.value = emptyList()
        sessionScope.launch { planner.warm() }
        sessionScope.launch {
            var warned = false
            while (true) {
                delay(5_000)
                val now = SystemClock.elapsedRealtime()
                if (agent.busy) activity.working(now)
                statusOverlay.keepScreenOn(activity.keepScreenOn(now))
                // A task waiting for the user's part keeps the session, for as long as it waits.
                val quiet = activity.quietTime(now, agent.busy || agent.waitingOnUser)
                if (quiet > IDLE_STOP_MS) {
                    SessionBus.add("No speech for 5 minutes, so the session stopped")
                    stopSession()
                    break
                }
                if (quiet > IDLE_STOP_MS - IDLE_WARN_MS) {
                    if (!warned) {
                        warned = true
                        statusOverlay.update(
                            AgentStatus(com.spacejump.app.agent.Phase.LISTENING, "Still listening?", "I'll stop in 30 seconds if I hear nothing")
                        )
                    }
                } else if (warned) {
                    warned = false
                    statusOverlay.update(SessionBus.status.value)
                }
            }
        }

        voice.say("I'm listening.")
        SessionBus.running.value = true
        SessionBus.add("Session started with ${main.name}")
        SessionBus.add("Key: Google AI Studio ${ApiKeys.describe(key, ApiKeys.Kind.GOOGLE)}")
        return null
    }

    /**
     * A command typed in Jarvis's own screen or the type bar. Starts a session first when none
     * is running. Returns a problem to show, or null when the command was taken.
     */
    fun submitTyped(text: String): String? {
        val command = text.trim()
        if (command.isEmpty()) return null
        if (pilot == null) startSession()?.let { return it }
        val agent = pilot ?: return "Jarvis couldn't start"
        activity?.speech(SystemClock.elapsedRealtime())
        overlay?.keepScreenOn(true)
        SessionBus.heard.value = command
        overlay?.updateHeard(command)
        scope?.launch {
            delay(TYPE_SETTLE_MS)
            agent.onTyped(command)
        }
        return null
    }

    /** Tells the user how a goal with several steps ended, even when they're in another app. */
    private fun notifyResult(title: String, lines: List<String>) {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(RESULTS, getString(R.string.results_channel), NotificationManager.IMPORTANCE_DEFAULT)
            )
            val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(this, RESULTS)
                .setSmallIcon(R.drawable.ic_stat_spacejump)
                .setContentTitle(title)
                .setContentText(lines.firstOrNull().orEmpty())
                .setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n")))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            manager.notify(RESULT_ID, notification)
        } catch (e: Exception) {
            SessionBus.add("Couldn't show the result notification: ${e.message}")
        }
    }

    fun stopSession() {
        if (pilot == null) return
        typeBar?.hide()
        typeBar = null
        activity = null
        speech?.stop()
        speech = null
        speaker?.shutdown()
        speaker = null
        pilot?.shutdown()
        pilot = null
        phone?.invalidate()
        phone = null
        scope?.cancel()
        scope = null
        overlay?.hide()
        overlay = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        SessionBus.running.value = false
        SessionBus.status.value = AgentStatus.idle
        SessionBus.heard.value = ""
        com.spacejump.app.agent.Diagnostics.reset()
        SessionBus.add("Session stopped")
    }

    private fun startForegroundNotice() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getBroadcast(
            this, 1, Intent(ACTION_STOP).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_spacejump)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            SessionBus.add("Couldn't show the session notification: ${e.message}")
        }
    }
}
