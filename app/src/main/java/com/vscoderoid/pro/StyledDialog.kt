package com.vscoderoid.pro

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The one dialog look of the app, same as the editor's own message box: dark card with a thin border, blue info icon on the left of the
 * title, a close "x" at the top right, grey text, outlined buttons and one blue main button. Built from code, no theme needed.
 */
class StyledDialog(private val ctx: Context) {
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val serif = Typeface.create("serif", Typeface.NORMAL)

    private val dialog = Dialog(ctx)
    private var title = ""
    private var message: String? = null
    private var input: EditText? = null
    private var items: List<String> = emptyList()
    private var onItem: ((Int) -> Unit)? = null
    private var onItemLong: ((Int) -> Unit)? = null
    private class Btn(val label: String, val primary: Boolean, val onClick: (() -> Unit)?)
    private val buttons = mutableListOf<Btn>()

    val isShowing get() = dialog.isShowing
    val text: String get() = input?.text?.toString().orEmpty()

    fun title(t: String) = apply { title = t }
    fun message(m: String) = apply { message = m }
    fun input(hint: String) = apply {
        input = EditText(ctx).apply {
            this.hint = hint; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(Color.parseColor("#CCCCCC")); setHintTextColor(Color.parseColor("#6E7681")); typeface = serif; textSize = 15f
            background = box("#2B2B2B", "#454545", 4); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
    }
    fun items(list: List<String>, onClick: (Int) -> Unit, onLong: ((Int) -> Unit)? = null) = apply { items = list; onItem = onClick; onItemLong = onLong }
    fun button(label: String, primary: Boolean = false, onClick: (() -> Unit)? = null) = apply { buttons += Btn(label, primary, onClick) }

    private fun box(fill: String, stroke: String?, radius: Int, strokeDp: Int = 1) = GradientDrawable().apply {
        setColor(Color.parseColor(fill)); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(strokeDp), Color.parseColor(stroke))
    }
    private fun tv(t: String, sp: Float, color: String) = TextView(ctx).apply {
        text = t; textSize = sp; setTextColor(Color.parseColor(color)); typeface = serif; setLineSpacing(0f, 1.25f)
    }

    fun show(): StyledDialog {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = box("#1F1F1F", "#454545", 8)
            setPadding(dp(22), dp(20), dp(22), dp(20))
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(IconView(ctx, false), LinearLayout.LayoutParams(dp(26), dp(26)))
        head.addView(tv(title, 18f, "#CCCCCC").apply { setPadding(dp(14), 0, dp(8), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        val x = IconView(ctx, true).apply { setOnClickListener { dialog.dismiss() } }
        head.addView(x, LinearLayout.LayoutParams(dp(28), dp(28)))
        card.addView(head, LinearLayout.LayoutParams(-1, -2))

        message?.let { card.addView(tv(it, 15f, "#9D9D9D"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }) }
        input?.let { card.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }) }
        if (items.isNotEmpty()) {
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            items.forEachIndexed { i, label ->
                val row = tv(label, 16f, "#CCCCCC").apply {
                    setPadding(dp(12), dp(13), dp(12), dp(13)); isClickable = true
                    background = box("#262626", null, 4)
                    setOnClickListener { dialog.dismiss(); onItem?.invoke(i) }
                    onItemLong?.let { l -> setOnLongClickListener { dialog.dismiss(); l(i); true } }
                }
                col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (i == 0) 0 else 6) })
            }
            val maxH = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()
            val sv = object : ScrollView(ctx) {
                override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }.apply { addView(col) }
            card.addView(sv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        }
        if (buttons.isNotEmpty()) {
            val row = FlowRow(ctx, dp(8))
            buttons.forEach { b ->
                val t = TextView(ctx).apply {
                    text = b.label; textSize = 13f; typeface = serif; gravity = Gravity.CENTER
                    setTextColor(if (b.primary) Color.WHITE else Color.parseColor("#CCCCCC"))
                    background = if (b.primary) box("#0E6CC4", "#3794FF", 5, 2) else box("#1F1F1F", "#454545", 5)
                    setPadding(dp(14), 0, dp(14), 0); minHeight = dp(40); isClickable = true
                    setOnClickListener { dialog.dismiss(); b.onClick?.invoke() }
                }
                row.addView(t, ViewGroup.LayoutParams(-2, dp(40)))
            }
            card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        }

        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.55f); addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val w = minOf(ctx.resources.displayMetrics.widthPixels - dp(28), dp(520))
            setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
        return this
    }

    fun dismiss() = dialog.dismiss()

    /** Info circle (blue) or close cross (grey), drawn with lines so it is sharp at any size. */
    private class IconView(ctx: Context, private val close: Boolean) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val u = resources.displayMetrics.density
            p.strokeWidth = 1.6f * u
            if (close) {
                p.color = Color.parseColor("#9D9D9D")
                val m = w * 0.28f
                c.drawLine(m, m, w - m, h - m, p); c.drawLine(w - m, m, m, h - m, p)
            } else {
                p.color = Color.parseColor("#3794FF")
                c.drawCircle(w / 2, h / 2, w / 2 - p.strokeWidth, p)
                c.drawLine(w / 2, h * 0.46f, w / 2, h * 0.72f, p)
                p.style = Paint.Style.FILL; c.drawCircle(w / 2, h * 0.30f, 1.3f * u, p); p.style = Paint.Style.STROKE
            }
        }
    }

    /** Buttons in one row, right-aligned; when they do not fit they continue on the next line (narrow phones). */
    private class FlowRow(ctx: Context, private val gap: Int) : ViewGroup(ctx) {
        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val maxW = MeasureSpec.getSize(wSpec)
            var x = 0; var y = 0; var rowH = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(c.layoutParams.height, MeasureSpec.EXACTLY))
                if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
                x += c.measuredWidth + gap; rowH = maxOf(rowH, c.measuredHeight)
            }
            setMeasuredDimension(maxW, y + rowH)
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxW = r - l
            // group children into rows, then right-align every row
            val rows = mutableListOf<MutableList<View>>(mutableListOf())
            var x = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (x > 0 && x + c.measuredWidth > maxW) { rows += mutableListOf<View>(); x = 0 }
                rows.last().add(c); x += c.measuredWidth + gap
            }
            var y = 0
            for (row in rows) {
                val total = row.sumOf { it.measuredWidth } + gap * (row.size - 1)
                var cx = maxW - total
                val h = row.maxOf { it.measuredHeight }
                for (c in row) { c.layout(cx, y, cx + c.measuredWidth, y + c.measuredHeight); cx += c.measuredWidth + gap }
                y += h + gap
            }
        }
    }
}
