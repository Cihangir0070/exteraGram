/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.extras

import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.messenger.UserObject
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper

/**
 * Mesaj yer imleri: messages saved locally with an optional tag, listed under
 * Ayarlar → Montegram → Yer imleri. Only a pointer (chat, message id) and a short
 * preview are kept on this phone; nothing is sent anywhere.
 */
object Bookmarks {

    data class Item(
        val account: Int,
        val dialogId: Long,
        val messageId: Int,
        val preview: String,
        val chatTitle: String,
        val tag: String,
        val messageDate: Int,
        val added: Long,
    ) {
        val key get() = "${account}_${dialogId}_$messageId"
    }

    private const val PREFS = "montegram_bookmarks"
    private const val MAX = 2000

    private fun prefs() = ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<Item> {
        val raw = prefs().getString("items", "[]") ?: "[]"
        val out = ArrayList<Item>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out += Item(
                    o.optInt("a"), o.optLong("d"), o.optInt("m"), o.optString("p"), o.optString("c"),
                    o.optString("t"), o.optInt("md"), o.optLong("ad"),
                )
            }
        } catch (e: Throwable) {
            FileLog.e(e)
        }
        return out.sortedByDescending { it.added }
    }

    @Synchronized
    private fun write(items: List<Item>) {
        val arr = JSONArray()
        for (it in items.take(MAX)) {
            arr.put(
                JSONObject().put("a", it.account).put("d", it.dialogId).put("m", it.messageId).put("p", it.preview)
                    .put("c", it.chatTitle).put("t", it.tag).put("md", it.messageDate).put("ad", it.added)
            )
        }
        prefs().edit().putString("items", arr.toString()).apply()
    }

    fun tags(): List<String> = all().map { it.tag }.filter { it.isNotBlank() }.distinct().sorted()

    @JvmStatic
    fun isBookmarked(account: Int, m: MessageObject?): Boolean {
        if (m == null) return false
        val key = "${account}_${m.dialogId}_${m.id}"
        return all().any { it.key == key }
    }

    fun remove(item: Item) = write(all().filter { it.key != item.key })

    fun setTag(item: Item, tag: String) = write(all().map { if (it.key == item.key) it.copy(tag = tag.trim()) else it })

    /** Chat menu entry: add (asking for an optional tag) or remove the bookmark. */
    @JvmStatic
    fun toggleFromChat(fragment: BaseFragment, account: Int, m: MessageObject?) {
        if (m == null || m.id <= 0) return
        val key = "${account}_${m.dialogId}_${m.id}"
        val existing = all().firstOrNull { it.key == key }
        if (existing != null) {
            remove(existing)
            BulletinFactory.of(fragment).createSimpleBulletin(R.raw.info, "Yer iminden çıkarıldı").show()
            return
        }
        askTag(fragment, "", tags()) { tag ->
            val item = Item(
                account, m.dialogId, m.id, preview(m), chatTitle(account, m.dialogId), tag,
                m.messageOwner?.date ?: 0, System.currentTimeMillis(),
            )
            write(listOf(item) + all())
            BulletinFactory.of(fragment).createSimpleBulletin(
                R.raw.saved_messages,
                if (tag.isBlank()) "Yer imine eklendi" else "Yer imine eklendi · #$tag"
            ).show()
        }
    }

    /** Small dialog for a tag; existing tags are offered as quick choices. */
    fun askTag(fragment: BaseFragment, current: String, known: List<String>, done: (String) -> Unit) {
        val activity = fragment.parentActivity ?: return
        val edit = EditTextBoldCursor(activity).apply {
            lineYFix = true
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            setText(current)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack))
            setHintColor(Theme.getColor(Theme.key_dialogTextHint))
            setHintText("Etiket (isteğe bağlı): ders, önemli, iş…")
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            setCursorColor(Theme.getColor(Theme.key_dialogInputFieldActivated))
            setLineColors(
                Theme.getColor(Theme.key_dialogInputField),
                Theme.getColor(Theme.key_dialogInputFieldActivated),
                Theme.getColor(Theme.key_text_RedRegular)
            )
            background = null
            setPadding(0, AndroidUtilities.dp(6f), 0, AndroidUtilities.dp(6f))
        }
        val box = FrameLayout(activity)
        box.addView(edit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT.toFloat(), Gravity.TOP or Gravity.START, 24f, 8f, 24f, 0f))
        val builder = AlertDialog.Builder(activity)
            .setTitle("Yer imi")
            .setView(box)
            .setPositiveButton("Kaydet") { _, _ -> done(edit.text?.toString().orEmpty().trim().removePrefix("#")) }
            .setNegativeButton("Vazgeç", null)
        if (known.isNotEmpty()) {
            builder.setNeutralButton("Etiketler") { _, _ ->
                AlertDialog.Builder(activity)
                    .setTitle("Etiket seç")
                    .setItems(known.map { "#$it" }.toTypedArray<CharSequence>()) { _, which -> done(known[which]) }
                    .show()
            }
        }
        builder.show()
        AndroidUtilities.runOnUIThread({ edit.requestFocus(); AndroidUtilities.showKeyboard(edit) }, 200)
    }

    private fun preview(m: MessageObject): String {
        val text = m.messageOwner?.message?.takeIf { it.isNotBlank() }
            ?: when {
                m.isPhoto -> "📷 Fotoğraf"
                m.isVideo -> "🎬 Video"
                m.isMusic -> "🎵 Müzik"
                m.isVoice -> "🎤 Sesli mesaj"
                m.document != null -> "📄 " + (m.documentName ?: "Dosya")
                else -> "Mesaj"
            }
        return text.replace('\n', ' ').take(200)
    }

    private fun chatTitle(account: Int, dialogId: Long): String {
        val mc = MessagesController.getInstance(account)
        return if (dialogId > 0) mc.getUser(dialogId)?.let { UserObject.getUserName(it) } ?: "Sohbet"
        else mc.getChat(-dialogId)?.title ?: "Sohbet"
    }
}
