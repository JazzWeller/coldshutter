package app.coldshutter.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The app's own keyboard. Android's usual ones, Google's included, are separate closed programs that see every
 * key pressed. This one is a handful of buttons inside our own window.
 */
@SuppressLint("ViewConstructor")
class Keypad(
    context: Context,
    private val enter: String,
    private val onText: (String) -> Unit,
    private val onDelete: () -> Unit,
    private val onEnter: () -> Unit,
) : LinearLayout(context) {
    private enum class Page { LETTERS, NUMBERS, SYMBOLS }

    private var page = Page.LETTERS
    private var capitals = false

    init {
        orientation = VERTICAL
        setBackgroundColor(Ink.BLUE)
        setPadding(context.dp(3), context.dp(6), context.dp(3), context.dp(6))
        build()
    }

    private fun build() {
        removeAllViews()
        val rows = when (page) {
            Page.LETTERS -> listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            Page.NUMBERS -> listOf("1234567890", "@#$&-+()/", "*\"':;!?")
            Page.SYMBOLS -> listOf("~`|^={}[]", "%_\\<>€£¥", "•°§©÷×¿")
        }
        addRow(rows[0].map(::character))
        addRow(rows[1].map(::character))
        val left = when (page) {
            Page.LETTERS -> key(if (capitals) "SHIFT" else "Shift", 1.5f) { capitals = !capitals; build() }
            Page.NUMBERS -> key("#+=", 1.5f) { page = Page.SYMBOLS; build() }
            Page.SYMBOLS -> key("123", 1.5f) { page = Page.NUMBERS; build() }
        }
        addRow(listOf(left) + rows[2].map(::character) + key("Del", 1.5f, repeats = true) { onDelete() })
        val swap = if (page == Page.LETTERS) key("123", 1.5f) { page = Page.NUMBERS; build() } else key("abc", 1.5f) { page = Page.LETTERS; build() }
        addRow(listOf(swap, key(",") { onText(",") }, key("space", 4f) { onText(" ") }, key(".") { onText(".") }, key(enter, 2f) { onEnter() }))
    }

    private fun character(c: Char): TextView {
        val shown = if (capitals && page == Page.LETTERS) c.uppercase() else c.toString()
        return key(shown) {
            onText(shown)
            if (capitals && page == Page.LETTERS) { capitals = false; build() }
        }
    }

    private fun addRow(keys: List<TextView>) {
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER }
        keys.forEach { row.addView(it) }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(54)))
    }

    /** Fires when touched rather than when released, so fast typing with two thumbs works. */
    @SuppressLint("ClickableViewAccessibility")
    private fun key(label: String, weight: Float = 1f, repeats: Boolean = false, press: () -> Unit) = context.text(label, if (label.length > 1) 14f else 21f).apply {
        gravity = Gravity.CENTER
        val resting = GradientDrawable().apply { setColor(Ink.DEEP); cornerRadius = context.dp(4).toFloat() }
        background = resting
        layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply { setMargins(context.dp(2), context.dp(3), context.dp(2), context.dp(3)) }
        val again = object : Runnable { override fun run() { press(); postDelayed(this, 60) } }
        setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resting.setColor(Ink.LINE)
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    press()
                    if (repeats) postDelayed(again, 400)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    resting.setColor(Ink.DEEP)
                    removeCallbacks(again)
                }
            }
            true
        }
        // For screen readers and switch access, which click instead of touching.
        setOnClickListener { press() }
    }
}
