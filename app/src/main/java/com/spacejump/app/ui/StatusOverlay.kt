package com.spacejump.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.spacejump.app.R
import com.spacejump.app.agent.AgentStatus
import com.spacejump.app.agent.Approval
import com.spacejump.app.agent.Phase
import com.spacejump.app.agent.StepProgress

/**
 * The floating banner at the top of the screen while a session runs. It has four looks:
 * - a pill that says what Jarvis is doing, with a step bar when the goal has several steps;
 * - a card that asks before a step that sends, calls, pays or deletes, with No and Send;
 * - a card that hands a part of the task over ("Your turn"), with Stop and Carry on;
 * - the older amber countdown pill, for people who turned asking off.
 */
class StatusOverlay(
    private val context: Context,
    private val onStop: () -> Unit,
    private val onCancel: () -> Unit,
    private val onApprove: () -> Unit = {},
    private val onResume: () -> Unit = {},
    /** Opens the type bar. Null hides the keyboard button. */
    private val onKeyboard: (() -> Unit)? = null,
) {
    private enum class Look { PILL, COUNTDOWN, ASK, YOUR_TURN }

    private val wm = context.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private lateinit var row: LinearLayout
    private lateinit var icon: ImageView
    private lateinit var label: TextView
    private lateinit var detail: TextView
    private lateinit var heard: TextView
    private lateinit var keyboard: TextView
    private lateinit var button: TextView
    private lateinit var steps: LinearLayout
    private lateinit var card: LinearLayout
    private lateinit var cardTitle: TextView
    private lateinit var cardWhere: TextView
    private lateinit var cardBody: TextView
    private lateinit var cardList: TextView
    private lateinit var no: TextView
    private lateinit var yes: TextView
    private lateinit var hint: TextView
    private var look = Look.PILL

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()
    private fun color(hex: String) = Color.parseColor(hex)

    private fun shape(fill: String, stroke: String?, radius: Int, oval: Boolean = false) = GradientDrawable().apply {
        shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        if (!oval) cornerRadius = dp(radius).toFloat()
        setColor(color(fill))
        if (stroke != null) setStroke(dp(1), color(stroke))
    }

    fun show() {
        if (root != null) return
        icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_voice)
            background = shape(LIME, null, 0, oval = true)
            setPadding(dp(7), dp(7), dp(7), dp(7))
        }
        label = text(15f, TEXT, bold = true)
        detail = text(12f, MUTED, bold = false)
        heard = text(12f, SECONDARY, bold = false)
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(detail)
            addView(heard)
        }
        keyboard = TextView(context).apply {
            text = "\u2328"
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(color(SECONDARY))
            background = shape(LINE, null, 0, oval = true)
            contentDescription = "Type instead"
            visibility = if (onKeyboard == null) View.GONE else View.VISIBLE
            setOnClickListener { onKeyboard?.invoke() }
        }
        button = pillButton().apply {
            setOnClickListener { if (look == Look.COUNTDOWN) onCancel() else onStop() }
        }
        row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LinearLayout.LayoutParams(dp(32), dp(32)))
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            })
            addView(keyboard, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(8) })
            addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        steps = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        card = buildCard()
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(row)
            addView(steps, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply {
                topMargin = dp(10)
                marginStart = dp(8)
                marginEnd = dp(8)
                bottomMargin = dp(2)
            })
            addView(card)
        }
        val params = WindowManager.LayoutParams(
            (context.resources.displayMetrics.widthPixels * 0.92).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(34)
        }
        wm.addView(box, params)
        root = box
        update(AgentStatus.listening)
        updateHeard("")
    }

    private fun buildCard(): LinearLayout {
        cardTitle = text(17f, AMBER, bold = true)
        cardWhere = text(13f, "#E9E2C2", bold = true)
        cardBody = text(15f, TEXT, bold = false).apply { maxLines = 4 }
        cardList = text(13f, SECONDARY, bold = false).apply {
            maxLines = 8
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        no = cardButton()
        yes = cardButton()
        no.setOnClickListener { if (look == Look.ASK) onCancel() else onStop() }
        yes.setOnClickListener { if (look == Look.ASK) onApprove() else onResume() }
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(no, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
            addView(yes, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(6) })
        }
        hint = text(11f, "#B3A97F", bold = false).apply { gravity = Gravity.CENTER }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(8), dp(6), dp(8), dp(4))
            addView(cardTitle)
            addView(cardWhere, margins(top = 6))
            addView(cardBody, margins(top = 12))
            addView(cardList, margins(top = 10))
            addView(buttons, margins(top = 16))
            addView(hint, margins(top = 10))
        }
    }

    private fun margins(top: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top) }

    fun keepScreenOn(enabled: Boolean) {
        root?.keepScreenOn = enabled
    }

    /** Out of the way while Jarvis touches the screen, so the app under it takes the touch. */
    fun stepAside(away: Boolean) = StepAside.set(wm, root, away)

    fun hide() {
        keepScreenOn(false)
        root?.let { wm.removeView(it) }
        root = null
    }

    fun update(status: AgentStatus) {
        val box = root ?: return
        val approval = status.approval
        look = when {
            approval != null -> Look.ASK
            status.canResume -> Look.YOUR_TURN
            status.phase == Phase.CONFIRMING -> Look.COUNTDOWN
            else -> Look.PILL
        }
        when (look) {
            Look.ASK -> if (approval != null) showAsk(box, approval)
            Look.YOUR_TURN -> showYourTurn(box, status)
            Look.COUNTDOWN -> showCountdown(box, status)
            Look.PILL -> showPill(box, status)
        }
        showSteps(if (look == Look.PILL) status.progress else null)
        heard.visibility = if (look != Look.PILL || heard.text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun showPill(box: LinearLayout, status: AgentStatus) {
        val progress = status.progress
        box.background = shape(SURFACE, LINE, if (progress != null) 26 else 30)
        row.visibility = View.VISIBLE
        card.visibility = View.GONE
        icon.visibility = View.VISIBLE
        label.text = progress?.label ?: status.label
        label.setTextColor(
            color(
                when (status.phase) {
                    Phase.ERROR -> ERROR
                    Phase.DONE -> LIME
                    else -> TEXT
                }
            )
        )
        detail.setTextColor(color(MUTED))
        detail.text = if (progress != null) {
            listOf(progress.current, status.label).filter { it.isNotEmpty() }.joinToString("  \u00B7  ")
        } else {
            status.detail
        }
        detail.visibility = if (detail.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        keyboard.visibility = if (onKeyboard == null) View.GONE else View.VISIBLE
        button.text = "Stop"
        button.setTextColor(color(ERROR))
        button.background = shape(STOP_BG, null, 18)
    }

    private fun showCountdown(box: LinearLayout, status: AgentStatus) {
        box.background = shape(AMBER_BG, AMBER_LINE, 22)
        row.visibility = View.VISIBLE
        card.visibility = View.GONE
        icon.visibility = View.GONE
        keyboard.visibility = View.GONE
        label.text = (if (status.detail.startsWith("Send")) "Sending in " else "Going ahead in ") + "${status.countdown ?: 3}…"
        label.setTextColor(color(AMBER))
        detail.setTextColor(color("#D9CFA6"))
        detail.text = status.detail
        detail.visibility = if (status.detail.isEmpty()) View.GONE else View.VISIBLE
        button.text = "Cancel"
        button.setTextColor(color("#1E1A10"))
        button.background = shape(AMBER, null, 18)
    }

    private fun showAsk(box: LinearLayout, a: Approval) {
        box.background = shape(AMBER_BG, AMBER_LINE, 24)
        row.visibility = View.GONE
        card.visibility = View.VISIBLE
        cardTitle.text = a.title
        cardWhere.text = a.where?.let { "TO  $it" }.orEmpty()
        cardWhere.visibility = if (a.where == null) View.GONE else View.VISIBLE
        val body = a.body?.let { "\u201C$it\u201D" } ?: a.warning
        cardBody.text = body.orEmpty()
        cardBody.setTextColor(color(TEXT))
        cardBody.background = shape("#2A2414", null, 14)
        cardBody.setPadding(dp(14), dp(12), dp(14), dp(12))
        cardBody.visibility = if (body == null) View.GONE else View.VISIBLE
        cardList.visibility = View.GONE
        styleButton(no, "No", fill = "#2E2715", ink = "#E9E2C2", stroke = AMBER_LINE)
        styleButton(yes, a.yesLabel, fill = AMBER, ink = "#1E1A10", stroke = null)
        hint.text = "Say \u201Cyes\u201D or \u201Cno\u201D"
    }

    private fun showYourTurn(box: LinearLayout, status: AgentStatus) {
        box.background = shape(SURFACE, LINE, 24)
        row.visibility = View.GONE
        card.visibility = View.VISIBLE
        cardTitle.text = status.label
        cardWhere.visibility = View.GONE
        cardBody.text = status.detail
        cardBody.setTextColor(color(SECONDARY))
        cardBody.background = null
        cardBody.setPadding(0, 0, 0, 0)
        cardBody.visibility = if (status.detail.isEmpty()) View.GONE else View.VISIBLE
        cardList.text = status.checklist.joinToString("\n") { (step, done) -> (if (done) "\u2713  " else "\u25CB  ") + step }
        cardList.visibility = if (status.checklist.isEmpty()) View.GONE else View.VISIBLE
        styleButton(no, "Stop", fill = STOP_BG, ink = ERROR, stroke = null)
        styleButton(yes, "Carry on", fill = LIME, ink = BG, stroke = null)
        hint.text = "Or say \u201Ccarry on\u201D when you're done"
    }

    private fun showSteps(progress: StepProgress?) {
        if (progress == null || progress.total < 2) {
            steps.visibility = View.GONE
            return
        }
        steps.visibility = View.VISIBLE
        steps.removeAllViews()
        for (i in 0 until progress.total) {
            val fill = when {
                i < progress.at -> LIME
                i == progress.at -> AMBER
                else -> LINE
            }
            steps.addView(
                View(context).apply { background = shape(fill, null, 2) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i > 0) marginStart = dp(6)
                },
            )
        }
    }

    fun updateHeard(text: String) {
        if (root == null) return
        heard.text = if (text.isEmpty()) "" else "\u201C$text\u201D"
        heard.visibility = if (text.isEmpty() || look != Look.PILL) View.GONE else View.VISIBLE
    }

    private fun styleButton(view: TextView, text: String, fill: String, ink: String, stroke: String?) {
        view.text = text
        view.setTextColor(color(ink))
        view.background = shape(fill, stroke, 21)
    }

    private fun pillButton() = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(dp(16), dp(8), dp(16), dp(8))
    }

    private fun cardButton() = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun text(size: Float, hex: String, bold: Boolean) = TextView(context).apply {
        textSize = size
        setTextColor(color(hex))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private companion object {
        const val BG = "#0B0C1A"
        const val SURFACE = "#F214162B"
        const val LINE = "#25284A"
        const val TEXT = "#F2F3FA"
        const val SECONDARY = "#A3A7C2"
        const val MUTED = "#8A8DAA"
        const val LIME = "#B6F24A"
        const val ERROR = "#FF8A8A"
        const val STOP_BG = "#2A1620"
        const val AMBER = "#FFD54F"
        const val AMBER_BG = "#F21E1A10"
        const val AMBER_LINE = "#4A3D12"
    }
}
