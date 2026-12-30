package app.coldshutter.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.widget.TextView

/** Shows a passphrase as dots while it is typed. The letters stay in one array that can be wiped. */
@SuppressLint("ViewConstructor")
class SecretField(context: Context) : TextView(context) {
    private val letters = CharArray(256)
    private var count = 0

    var shown = false
        set(value) { field = value; refresh() }

    init {
        textSize = 22f
        setTextColor(Ink.PAPER)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = context.dp(72)
    }

    fun type(words: String) {
        for (c in words) if (count < letters.size) letters[count++] = c
        refresh()
    }

    fun delete() {
        if (count > 0) letters[--count] = ' '
        refresh()
    }

    /** What has been typed so far. The caller should wipe it. */
    fun copy(): CharArray = letters.copyOf(count)

    fun wipe() {
        letters.fill(' ')
        count = 0
        refresh()
    }

    private fun refresh() = if (shown) setText(letters, 0, count) else setText("•".repeat(count))
}
