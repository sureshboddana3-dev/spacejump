// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.spacejump.app.BuildConfig
import com.spacejump.app.R
import com.spacejump.app.data.AppSettings
import com.spacejump.app.data.MemoryStore
import com.spacejump.app.model.ApiKeys
import com.spacejump.app.stt.SpeechModels
import com.spacejump.app.stt.SttPrefs
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.spacejump.app.data.SecretStore
import com.spacejump.app.service.SessionBus
import com.spacejump.app.service.SpaceJumpService
import com.spacejump.app.phone.PaymentApps
import com.spacejump.app.phone.PaymentPolicy

class SettingsActivity : AppCompatActivity() {

    private lateinit var settings: AppSettings
    private lateinit var secrets: SecretStore
    private lateinit var setupRows: LinearLayout
    private lateinit var modelRows: LinearLayout
    private lateinit var assistantRows: LinearLayout
    private lateinit var helpRows: LinearLayout

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        settings = AppSettings(this)
        secrets = SecretStore(this)
        setupRows = findViewById(R.id.setup_rows)
        modelRows = findViewById(R.id.model_rows)
        assistantRows = findViewById(R.id.assistant_rows)
        helpRows = findViewById(R.id.help_rows)
        findViewById<ImageButton>(R.id.back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.version).text = "SpaceJump ${BuildConfig.VERSION_NAME}"
        // The speech download keeps going in the background; its row follows it here.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                SpeechModels.state.collect { render() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun chooseExcludedApps() {
        val automatic = PaymentPolicy(PaymentApps.automatic(this))
        val selected = PaymentApps.extra(this).toMutableSet()
        val apps = packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .filter { it.first != packageName && !automatic.protects(it.first) }
            .sortedBy { it.second.lowercase() }
        MaterialAlertDialogBuilder(this)
            .setTitle("Turn off SpaceJump access when I open…")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(),
                BooleanArray(apps.size) { apps[it].first in selected }) { _, i, checked ->
                if (checked) selected.add(apps[i].first) else selected.remove(apps[i].first)
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton(if (SessionBus.running.value) "Save and stop session" else "Save") { _, _ ->
                PaymentApps.save(this, selected)
                SpaceJumpService.instance?.reloadPaymentApps()
            }.show()
    }

    private fun render() {
        setupRows.removeAllViews()
        val accessibility = Setup.accessibilityOn()
        val mic = Setup.micAllowed(this)
        val key = secrets.geminiKey
        setupRows.addView(row("Accessibility", if (accessibility) "On" else "Turn on", done = accessibility) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        setupRows.addView(row("Excluded apps", "Choose apps") { chooseExcludedApps() })
        setupRows.addView(row("Microphone", if (mic) "Allowed" else "Allow", done = mic) {
            if (mic) openAppSettings() else askMic.launch(Manifest.permission.RECORD_AUDIO)
        })
        setupRows.addView(row("Google AI Studio key", when {
            key.isBlank() -> "Add"
            ApiKeys.wrongService(key, ApiKeys.Kind.GOOGLE) -> "Check: not a Google key"
            else -> "Saved"
        }, done = key.isNotBlank()) {
            editBrainKey()
        })
        setupRows.addView(speechRow())

        modelRows.removeAllViews()
        modelRows.addView(row("Model", Names.model(settings.brainModel)) { pickModel() })
        modelRows.addView(row("Speech language", Names.language(settings.language)) { pickLanguage() })

        assistantRows.removeAllViews()
        assistantRows.addView(row("Before sending or calling", if (settings.askFirst) "Ask me" else "3-second countdown") {
            pickConfirmStyle()
        })
        assistantRows.addView(row("What I remember", "${MemoryStore.of(this).all.size} things") {
            startActivity(Intent(this, MemoryActivity::class.java))
        })

        helpRows.removeAllViews()
        helpRows.addView(row("Session log", "For bug reports") { showLog() })
        helpRows.addView(row("Save screen dump", "Any app, in 6 s") { saveScreenDump() })
        helpRows.addView(row("Report a problem", "GitHub") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ManiraM-1/spacejump/issues/new/choose")))
        })
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun row(title: String, value: String, done: Boolean? = null, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_row)
            minimumHeight = dp(58)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        }
        if (done != null) {
            val badge = FrameLayout(this).apply {
                background = ContextCompat.getDrawable(this@SettingsActivity, if (done) R.drawable.bg_check else R.drawable.bg_todo)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) }
            }
            if (done) badge.addView(ImageView(this).apply { setImageResource(R.drawable.ic_check) })
            row.addView(badge)
        }
        row.addView(TextView(this).apply {
            text = title
            setTextAppearance(R.style.RowTitle)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = value
            setTextAppearance(R.style.RowValue)
            if (done == false) setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.amber))
        })
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(10) }
        })
        return row
    }

    private fun input(hint: String, password: Boolean): EditText = EditText(this).apply {
        this.hint = hint
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or (if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
    }

    private fun padded(view: View): View = FrameLayout(this).apply {
        setPadding(dp(24), dp(8), dp(24), 0)
        addView(view)
    }

    /** On-device speech: download the models, follow the download, or switch them on and off. */
    private fun speechRow(): View {
        val language = settings.language
        val missing = SpeechModels.missingMb(this, language)
        val state = SpeechModels.state.value
        val value = when {
            state is SpeechModels.State.Downloading -> "Downloading ${state.percent}%"
            missing > 0 && state is SpeechModels.State.Failed -> "Try again · ${state.reason.take(30)}"
            missing > 0 -> "Download · $missing MB"
            SpeechModels.inUse(this) -> "On"
            else -> "Off · phone recognizer"
        }
        val ready = missing == 0 && SpeechModels.inUse(this)
        return row("On-device speech", value, done = ready) {
            when {
                SpeechModels.downloading -> MaterialAlertDialogBuilder(this)
                    .setTitle("Stop the download?")
                    .setPositiveButton("Stop") { _, _ -> SpeechModels.cancel() }
                    .setNegativeButton("Keep going", null)
                    .show()
                missing > 0 -> offerSpeechDownload()
                else -> {
                    val prefs = SttPrefs(this)
                    prefs.useModels = !prefs.useModels
                    toast(if (prefs.useModels) "On-device speech on" else "Using the phone's recognizer")
                    render()
                }
            }
        }
    }

    private fun offerSpeechDownload() {
        val mb = SpeechModels.missingMb(this, settings.language)
        MaterialAlertDialogBuilder(this)
            .setTitle("Download on-device speech?")
            .setMessage(
                "SpaceJump will hear you with free models that run on this phone, in English and Telugu. " +
                    "If you also save a Google AI Studio key, Gemini hears each command too. " +
                    "It's a one-time download of about $mb MB, best on Wi-Fi. " +
                    "Until it finishes, the phone's own recognizer is used."
            )
            .setPositiveButton("Download") { _, _ ->
                SpeechModels.download(this, settings.language)
                render()
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    /**
     * The user's own free Google AI Studio key. It is the app's only brain: nothing works without
     * it, and it is stored encrypted on this phone.
     */
    private fun editBrainKey() {
        val field = input("AQ.… or AIza…", password = true)
        MaterialAlertDialogBuilder(this)
            .setTitle("Google AI Studio key")
            .setMessage(
                "Get a free key at aistudio.google.com: Get API key, then Create API key, then Copy. New keys start with AQ. " +
                    "It is the only service this app talks to. Speech is heard on the phone, so no recording is sent; what is sent is the words of your command and the text of the screen. No picture of your screen ever leaves the phone. " +
                    "On the free tier Google may use what's sent to improve its products. " +
                    "The key is stored encrypted on this phone." +
                    if (secrets.geminiKey.isNotBlank()) "\n\nSaved key: ${ApiKeys.describe(secrets.geminiKey, ApiKeys.Kind.GOOGLE)}" else ""
            )
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ ->
                val value = ApiKeys.clean(field.text.toString())
                if (value.isNotEmpty()) secrets.geminiKey = value
                when {
                    secrets.geminiKey.isBlank() -> toast("Paste your Google AI Studio key first")
                    ApiKeys.kind(secrets.geminiKey) != ApiKeys.Kind.GOOGLE ->
                        toast("Saved, but Google AI Studio keys start with AQ. or AIza. Check you copied the whole key")
                    else -> toast("Key saved")
                }
                render()
            }
            .setNeutralButton("Remove") { _, _ ->
                secrets.geminiKey = ""
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickModel() {
        val ids = Names.modelIds
        val labels = ids.map { Names.model(it) } + "Custom model ID…"
        MaterialAlertDialogBuilder(this)
            .setTitle("Model")
            .setSingleChoiceItems(labels.toTypedArray(), ids.indexOf(settings.brainModel)) { dialog, which ->
                dialog.dismiss()
                if (which == ids.size) {
                    customModel()
                } else {
                    settings.brainModel = ids[which]
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun customModel() {
        val field = input("gemini-…", password = false)
        MaterialAlertDialogBuilder(this)
            .setTitle("Model ID")
            .setMessage("Any model Google AI Studio offers that takes text. Only generativelanguage.googleapis.com is ever contacted.")
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ ->
                val id = field.text.toString().trim()
                if (id.isEmpty()) toast("Type a model ID") else {
                    settings.brainModel = id
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A picker line, with an optional smaller grey note under it. */
    private fun choice(name: String, note: String?, color: Int): CharSequence {
        if (note == null) return name
        val b = SpannableStringBuilder(name).append('\n')
        val start = b.length
        b.append(note)
        b.setSpan(RelativeSizeSpan(0.85f), start, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.setSpan(ForegroundColorSpan(color), start, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return b
    }

    private fun pickConfirmStyle() {
        val choices = arrayOf("Ask me, and wait for my yes", "3-second countdown I can cancel")
        MaterialAlertDialogBuilder(this)
            .setTitle("Before sending, calling, posting or deleting")
            .setSingleChoiceItems(choices, if (settings.askFirst) 0 else 1) { dialog, which ->
                settings.askFirst = which == 0
                if (SessionBus.running.value) toast("Applies from the next session")
                dialog.dismiss()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickLanguage() {
        val codes = Names.languages.keys.toList()
        val secondary = ContextCompat.getColor(this, R.color.text_secondary)
        val labels: Array<CharSequence> = Names.languages.map { (code, name) -> choice(name, Names.languageNotes[code], secondary) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Speech language")
            .setSingleChoiceItems(labels, codes.indexOf(settings.language).coerceAtLeast(0)) { dialog, which ->
                settings.language = codes[which]
                dialog.dismiss()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showLog() {
        val text = SessionBus.log.value.joinToString("\n").ifEmpty { "Nothing yet. Start a session first." }
        val view = TextView(this).apply {
            this.text = text
            setTextIsSelectable(true)
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.text_secondary))
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Session log")
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("Copy") { _, _ ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SpaceJump log", text))
                toast("Copied")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /**
     * For an app that hides its screen from SpaceJump: the user opens it within 6 seconds, and
     * what it shows to accessibility is saved as a text file in Downloads, to share for a fix.
     */
    private fun saveScreenDump() {
        val service = SpaceJumpService.instance
        if (service == null) {
            toast("Turn on SpaceJump's Accessibility switch first")
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Save screen dump")
            .setMessage(
                "After you tap Start, open the app and screen you want, like Swiggy's home or search. " +
                    "In 6 seconds SpaceJump saves what that screen shows it as a text file in Downloads. " +
                    "It can include text on that screen. It stays on your phone until you share it."
            )
            .setPositiveButton("Start") { _, _ ->
                toast("Open the app now. Saving in 6 seconds")
                service.saveScreenDump(6_000) { message -> Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
