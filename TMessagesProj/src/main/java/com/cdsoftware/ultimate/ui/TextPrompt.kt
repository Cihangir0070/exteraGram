/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import org.telegram.messenger.AndroidUtilities
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper

/** One text field in a dialog, used by the small Montegram editors. */
internal object TextPrompt {

    fun show(
        fragment: BaseFragment,
        title: String,
        initial: String,
        hint: String,
        multiline: Boolean = true,
        numeric: Boolean = false,
        extraButton: Pair<String, () -> Unit>? = null,
        done: (String) -> Unit,
    ) {
        val activity = fragment.parentActivity ?: return
        val rp = fragment.resourceProvider
        val edit = EditTextBoldCursor(activity).apply {
            lineYFix = true
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            setText(initial)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
            setHintColor(Theme.getColor(Theme.key_dialogTextHint, rp))
            setHintText(hint)
            gravity = Gravity.TOP or Gravity.START
            inputType = when {
                numeric -> InputType.TYPE_CLASS_NUMBER
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (multiline) {
                minLines = 3
                maxLines = 12
            } else {
                setSingleLine(true)
            }
            setCursorColor(Theme.getColor(Theme.key_dialogInputFieldActivated, rp))
            setLineColors(
                Theme.getColor(Theme.key_dialogInputField, rp),
                Theme.getColor(Theme.key_dialogInputFieldActivated, rp),
                Theme.getColor(Theme.key_text_RedRegular, rp)
            )
            background = null
            setPadding(0, AndroidUtilities.dp(6f), 0, AndroidUtilities.dp(6f))
            setSelection(text?.length ?: 0)
        }
        val box = FrameLayout(activity)
        box.addView(
            edit,
            LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT.toFloat(), Gravity.TOP or Gravity.START, 24f, 12f, 24f, 0f)
        )
        val builder = AlertDialog.Builder(activity, rp)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Kaydet") { _, _ -> done(edit.text?.toString().orEmpty().trim()) }
            .setNegativeButton("Vazgeç", null)
        extraButton?.let { (label, action) -> builder.setNeutralButton(label) { _, _ -> action() } }
        builder.show()
        AndroidUtilities.runOnUIThread({ edit.requestFocus(); AndroidUtilities.showKeyboard(edit) }, 200)
    }
}
