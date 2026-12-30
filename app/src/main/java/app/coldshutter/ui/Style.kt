package app.coldshutter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView

/**
 * Colors from cyanotype, the blueprint process: paper coated with a yellow-green emulsion that turns deep blue
 * once light has fixed it. Blue means sealed. Yellow appears only while the vault is open and light could get in.
 */
object Ink {
    const val DEEP = 0xFF0B2239.toInt()
    const val BLUE = 0xFF143A60.toInt()
    const val LINE = 0xFF2A5078.toInt()
    const val PAPER = 0xFFEEF3F1.toInt()
    const val FADED = 0xFFA9BFD0.toInt()
    const val EMULSION = 0xFFDDE07A.toInt()
    const val ALARM = 0xFFF2AC94.toInt()
}

fun Context.dp(value: Int) = (value * resources.displayMetrics.density).toInt()

private val medium: Typeface = Typeface.create(Typeface.SANS_SERIF, 500, false)

fun Context.text(words: CharSequence, size: Float = 16f, color: Int = Ink.PAPER, bold: Boolean = false) = TextView(this).apply {
    text = words
    textSize = size
    setTextColor(color)
    if (bold) typeface = medium
    setLineSpacing(0f, 1.15f)
}

fun Context.title(words: String) = text(words, 30f, bold = true).apply { setPadding(0, dp(28), 0, dp(8)) }

/** A main action. While the vault is open these are yellow, otherwise paper white. */
fun Context.button(words: String, fill: Int = Ink.PAPER, onTap: () -> Unit) = text(words, 17f, Ink.DEEP, bold = true).apply {
    gravity = Gravity.CENTER
    minHeight = dp(52)
    setPadding(dp(20), 0, dp(20), 0)
    background = tappable(GradientDrawable().apply { setColor(fill); cornerRadius = dp(4).toFloat() }, 0x33000000)
    onTap(onTap)
}

/** A lesser action: just words. */
fun Context.link(words: String, color: Int = Ink.PAPER, onTap: () -> Unit) = text(words, 17f, color).apply {
    gravity = Gravity.CENTER
    minHeight = dp(52)
    setPadding(dp(16), 0, dp(16), 0)
    background = tappable(null, 0x33FFFFFF)
    onTap(onTap)
}

private fun tappable(shape: GradientDrawable?, glow: Int) =
    RippleDrawable(ColorStateList.valueOf(glow), shape, if (shape == null) GradientDrawable().apply { setColor(-1) } else null)

fun View.onTap(action: () -> Unit) {
    isFocusable = true
    setOnClickListener { action() }
}

fun Context.column(vararg children: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    children.forEach { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
}

/** Children side by side. Any marked with [wide] share the leftover width. */
fun Context.across(vararg children: View) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    children.forEach { addView(it, it.layoutParams ?: LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
}

/** Takes up no room. A plain View would grow to fill whatever space is left. */
fun Context.nothing() = Space(this)

fun <V : View> V.wide() = apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }

/** A screen: something scrolling that fills the space, and something fixed underneath. */
fun Context.screen(top: View, bottom: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(top); setPadding(dp(20), 0, dp(20), dp(20)); clipToPadding = false }
    addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    addView(bottom, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
}

fun Context.footer(vararg children: View) = across(*children).apply { setPadding(dp(20), dp(12), dp(20), dp(12)) }

/** A line in a list. [state] draws a tick, a cross, or nothing. */
class Row(context: Context, state: Boolean?, label: String, detail: String, onTap: (() -> Unit)? = null) : LinearLayout(context) {
    private val mark = Mark(context, state)
    private val words = context.text(detail, 14f, Ink.FADED)

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(64)
        setPadding(0, context.dp(10), 0, context.dp(10))
        if (state != null) addView(mark, LayoutParams(context.dp(18), context.dp(18)).apply { marginEnd = context.dp(16) })
        addView(context.column(context.text(label, 17f), words), LayoutParams(0, WRAP_CONTENT, 1f))
        if (onTap != null) { onTap(onTap); background = tappable(null, 0x22FFFFFF) }
    }

    fun update(state: Boolean, detail: String) {
        mark.state = state
        mark.invalidate()
        if (words.text.toString() != detail) words.text = detail
        words.setTextColor(if (state) Ink.FADED else Ink.ALARM)
    }
}

/** A tick or a cross, drawn by hand so it doesn't depend on the phone's fonts. */
private class Mark(context: Context, var state: Boolean?) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = context.dp(2).toFloat() }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        pen.color = if (state == true) Ink.PAPER else Ink.ALARM
        if (state == true) {
            canvas.drawLine(w * .1f, h * .55f, w * .4f, h * .85f, pen)
            canvas.drawLine(w * .4f, h * .85f, w * .9f, h * .2f, pen)
        } else {
            canvas.drawLine(w * .15f, h * .15f, w * .85f, h * .85f, pen)
            canvas.drawLine(w * .85f, h * .15f, w * .15f, h * .85f, pen)
        }
    }
}

/** The yellow line across the top while the vault is open. It shrinks to nothing as the automatic lock gets closer. */
class OpenLine(context: Context) : View(context) {
    private val paint = Paint().apply { color = Ink.EMULSION }

    /** 1 is just touched, 0 is about to lock, null is locked. */
    var left: Float? = null
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        left?.let { canvas.drawRect(0f, 0f, width * it, height.toFloat(), paint) }
    }
}
