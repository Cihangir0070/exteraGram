/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.extras

import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import com.cdsoftware.ultimate.config.messageTemplates
import org.json.JSONArray
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.ui.ActionBar.AlertDialog

/**
 * Mesaj şablonları: ready texts inserted into the message box.
 *
 * Two ways to use them in a chat: type "//" in an empty message box, or long press
 * the send button → "Şablonlar". Templates are edited in Ayarlar → Montegram.
 */
object Templates {

    const val TRIGGER = "//"

    fun list(): List<String> {
        val raw = messageTemplates
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
        } catch (e: Throwable) {
            FileLog.e(e)
            emptyList()
        }
    }

    fun save(items: List<String>) {
        val arr = JSONArray()
        items.filter { it.isNotBlank() }.forEach { arr.put(it) }
        messageTemplates = arr.toString()
    }

    @JvmStatic
    fun hasAny(): Boolean = list().isNotEmpty()

    /** Shows the templates and puts the chosen one into the message box at the cursor. */
    @JvmStatic
    fun pick(editText: EditText?) {
        val edit = editText ?: return
        val items = list()
        if (items.isEmpty()) return
        val labels = items.map { t -> t.replace('\n', ' ').let { if (it.length > 60) it.take(57) + "…" else it } }
        AlertDialog.Builder(edit.context)
            .setTitle("Şablonlar")
            .setItems(labels.toTypedArray<CharSequence>()) { _, which -> insert(edit, items[which]) }
            .show()
    }

    private fun insert(edit: EditText, text: String) {
        val e = edit.text ?: return
        val start = edit.selectionStart.coerceIn(0, e.length)
        val end = edit.selectionEnd.coerceIn(start, e.length)
        e.replace(start, end, text)
        edit.setSelection((start + text.length).coerceAtMost(edit.text.length))
        edit.requestFocus()
        AndroidUtilities.showKeyboard(edit)
    }

    /** Typing "//" into an empty box opens the template list (the "//" is removed). */
    @JvmStatic
    fun attachTrigger(editText: EditText?) {
        val edit = editText ?: return
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (s == null || s.toString() != TRIGGER || !hasAny()) return
                AndroidUtilities.runOnUIThread {
                    if (edit.text?.toString() == TRIGGER) {
                        edit.text?.clear()
                        pick(edit)
                    }
                }
            }
        })
    }
}
