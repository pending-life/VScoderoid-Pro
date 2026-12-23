package com.vscoderoid.pro

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * The one calm full-screen page for setup and for every "waiting" state (starting the IDE, errors).
 * Layout never jumps: the logo, one big percentage, a slim bar, one stable step line and one detail line.
 */
class SetupScreen(ctx: Context) : FrameLayout(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val logo = ImageView(ctx).apply { setImageResource(R.mipmap.ic_apk); scaleType = ImageView.ScaleType.FIT_CENTER }
    private val name = text(24f, "#FFFFFF", "sans-serif-medium")
    private val sub = text(14f, "#8B949E", "sans-serif")
    private val percent = text(44f, "#FFFFFF", "sans-serif-light")
    private val bar = Bar(ctx)
    private val step = text(15f, "#E6EDF3", "sans-serif-medium")
    private val detail = text(13f, "#8B949E", "sans-serif").apply { minLines = 2; maxLines = 3 }
    private val button = Button(ctx).apply {
        isAllCaps = false; textSize = 15f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(Color.parseColor("#1F6FEB")) }
        setPadding(dp(28), 0, dp(28), 0); visibility = GONE
    }
    private val modeChoices = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; visibility = GONE
    }

    private fun text(sp: Float, color: String, family: String) = TextView(context).apply {
        textSize = sp; setTextColor(Color.parseColor(color)); gravity = Gravity.CENTER
        typeface = Typeface.create(family, Typeface.NORMAL); includeFontPadding = false
    }

    init {
        setBackgroundColor(Color.parseColor("#1E1E1E"))
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        col.addView(logo, LinearLayout.LayoutParams(dp(96), dp(96)))
        col.addView(name, lp(top = 20)); name.text = "VScoderoid Pro"
        col.addView(sub, lp(top = 6)); sub.text = "Your code workspace is getting ready"
        col.addView(percent, lp(top = 44))
        col.addView(bar, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(14) })
        col.addView(step, lp(top = 22))
        col.addView(detail, lp(top = 8))
        col.addView(modeChoices, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
        col.addView(button, LinearLayout.LayoutParams(-2, dp(48)).apply { topMargin = dp(24) })
        addView(col, LayoutParams(-1, -2, Gravity.CENTER).apply { leftMargin = dp(32); rightMargin = dp(32) })
    }

    private fun lp(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    /** Real progress: [fraction] 0..1 (shown with one decimal), [stepLine] and [detailLine] stay put between updates. */
    fun showProgress(fraction: Float, stepLine: String, detailLine: String) {
        percent.visibility = VISIBLE; percent.text = String.format(Locale.US, "%.1f%%", (fraction * 100f).coerceIn(0f, 100f))
        bar.visibility = VISIBLE; bar.setFraction(fraction)
        if (step.text != stepLine) step.text = stepLine
        if (detail.text != detailLine) detail.text = detailLine
        sub.text = "Your code workspace is getting ready"
        button.visibility = GONE
        modeChoices.visibility = GONE
    }

    /** Waiting without a number (starting the IDE) or an error with a button. */
    fun showMessage(title: String, message: String, buttonLabel: String?, indeterminate: Boolean, onButton: (() -> Unit)?) {
        percent.visibility = GONE
        bar.visibility = VISIBLE
        if (indeterminate) bar.setIndeterminate() else bar.setFraction(0f)
        step.text = title; detail.text = message
        sub.text = ""
        if (buttonLabel != null) { button.text = buttonLabel; button.visibility = VISIBLE; button.setOnClickListener { onButton?.invoke() } }
        else button.visibility = GONE
        modeChoices.visibility = GONE
    }

    /** Two explicit workspace modes; SAF always means mirror+sync, FSA always means direct paths. */
    fun showWorkspaceModes(onSaf: () -> Unit, onFsa: () -> Unit) {
        percent.visibility = GONE; bar.stop(); bar.visibility = GONE
        step.text = "Choose Workspace Mode"
        detail.text = "Select how VScoderoid should access your project files."
        sub.text = ""
        button.visibility = GONE
        modeChoices.removeAllViews()
        modeChoices.addView(modeCard("SAF", "Storage Access Framework SyncMirror", onSaf))
        modeChoices.addView(modeCard("FSA", "Full Storage Access No SyncMirror", onFsa), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        modeChoices.visibility = VISIBLE
    }

    private fun modeCard(titleText: String, subtitleText: String, action: () -> Unit): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#252526"))
                setStroke(dp(1), Color.parseColor("#454545"))
            }
            isClickable = true; isFocusable = true; setOnClickListener { action() }
        }
        val titleView = TextView(context).apply {
            text = titleText; textSize = 22f; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val subtitleView = TextView(context).apply {
            text = subtitleText; textSize = 13f; setTextColor(Color.parseColor("#B8B8B8"))
            setPadding(0, dp(4), 0, 0)
        }
        card.addView(titleView); card.addView(subtitleView)
        return card
    }

    override fun onDetachedFromWindow() { bar.stop(); super.onDetachedFromWindow() }

    /** Slim rounded bar; the filled part has a soft blue gradient. */
    private class Bar(ctx: Context) : View(ctx) {
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2D333B") }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        private var frac = 0f
        private var indet = false
        private var phase = 0f
        private var anim: ValueAnimator? = null

        fun setFraction(f: Float) { indet = false; stop(); frac = f.coerceIn(0f, 1f); invalidate() }
        fun setIndeterminate() {
            if (indet) return
            indet = true
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1400; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
                addUpdateListener { phase = it.animatedValue as Float; invalidate() }; start()
            }
        }
        fun stop() { anim?.cancel(); anim = null }

        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val w = width.toFloat(); val rad = h / 2
            r.set(0f, 0f, w, h); c.drawRoundRect(r, rad, rad, track)
            val (a, b) = if (indet) { val seg = w * 0.32f; val x = -seg + (w + seg) * phase; x.coerceAtLeast(0f) to (x + seg).coerceAtMost(w) }
                         else 0f to w * frac
            if (b - a < 1f) return
            fill.shader = LinearGradient(a, 0f, maxOf(b, a + 1f), 0f, Color.parseColor("#1F6FEB"), Color.parseColor("#4DB5FF"), Shader.TileMode.CLAMP)
            r.set(a, 0f, b, h); c.drawRoundRect(r, rad, rad, fill)
        }
    }
}
