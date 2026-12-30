package app.coldshutter.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Parcelable
import android.text.InputType
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.textclassifier.TextClassifier
import android.widget.EditText

/**
 * A text box with every outside connection cut: no system keyboard, clipboard, spell checker, autofill, smart
 * selection or saved state. Those are all other programs that would get to read what is written here.
 */
@SuppressLint("AppCompatCustomView", "ViewConstructor")
class SealedEdit(context: Context, start: String) : EditText(context) {
    private object NoMenu : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu) = false
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
        override fun onDestroyActionMode(mode: ActionMode) = Unit
    }

    init {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        showSoftInputOnFocus = false
        setTextClassifier(TextClassifier.NO_OP)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        isSaveEnabled = false
        isLongClickable = false
        customSelectionActionModeCallback = NoMenu
        customInsertionActionModeCallback = NoMenu
        background = null
        gravity = Gravity.TOP
        textSize = 18f
        setTextColor(Ink.PAPER)
        setHintTextColor(Ink.FADED)
        setLineSpacing(0f, 1.25f)
        setText(start)
        setSelection(start.length)
    }

    override fun onCheckIsTextEditor() = false
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = null
    override fun isSuggestionsEnabled() = false
    override fun onTextContextMenuItem(id: Int) = false // cut, copy, paste, share
    @SuppressLint("MissingSuperCall") // Saved state would hand the note to another process.
    override fun onSaveInstanceState(): Parcelable? = View.BaseSavedState.EMPTY_STATE

    fun type(words: String) {
        val from = minOf(selectionStart, selectionEnd).coerceAtLeast(0)
        val to = maxOf(selectionStart, selectionEnd).coerceAtLeast(0)
        text.replace(from, to, words)
        setSelection(from + words.length)
    }

    fun delete() {
        val from = minOf(selectionStart, selectionEnd)
        val to = maxOf(selectionStart, selectionEnd)
        if (from < to) text.delete(from, to)
        else if (from > 0) text.delete(Character.offsetByCodePoints(text, from, -1), from)
    }

    /** Overwrites the letters in memory before letting go of them. */
    fun forget() {
        text.replace(0, text.length, "\u0000".repeat(text.length))
        text.clear()
    }
}
