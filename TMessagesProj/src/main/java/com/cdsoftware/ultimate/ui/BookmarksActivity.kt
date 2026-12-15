/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.os.Bundle
import android.view.View
import com.cdsoftware.ultimate.extras.Bookmarks
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ChatActivity
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Yer imleri: saved messages with tags; tap opens the message, long press edits. */
class BookmarksActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_TAG_FILTER = 1
        const val ID_ITEM_BASE = 1000
    }

    private var tagFilter: String? = null
    private var shown: List<Bookmarks.Item> = emptyList()
    private val dateFormat = SimpleDateFormat("d MMM yyyy", Locale("tr"))

    override fun getTitle(): String = "Yer imleri"

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val all = Bookmarks.all()
        val tags = all.map { it.tag }.filter { it.isNotBlank() }.distinct().sorted()
        if (tagFilter != null && tagFilter !in tags) tagFilter = null
        shown = if (tagFilter == null) all else all.filter { it.tag == tagFilter }

        if (tags.isNotEmpty()) {
            items.add(uButton(ID_TAG_FILTER, "Etiket", R.drawable.msg_fave, value = tagFilter?.let { "#$it" } ?: "Tümü", searchable = false))
            items.add(UItem.asShadow())
        }
        if (shown.isEmpty()) {
            items.add(UItem.asShadow("Henüz yer imi yok. Bir sohbette mesaja uzun bas → \"Yer imi ekle\". İstersen etiket de verebilirsin."))
            return
        }
        items.add(UItem.asHeader("${shown.size} yer imi"))
        shown.forEachIndexed { i, b ->
            val sub = buildString {
                append(b.chatTitle)
                if (b.messageDate > 0) append(" · ").append(dateFormat.format(Date(b.messageDate * 1000L)))
                if (b.tag.isNotBlank()) append(" · #").append(b.tag)
            }
            items.add(uButton(ID_ITEM_BASE + i, b.preview, subtext = sub, searchable = false))
        }
        items.add(UItem.asShadow("Dokun: mesaja git · Uzun bas: etiketi değiştir veya sil"))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when {
            item.id == ID_TAG_FILTER -> {
                val tags = Bookmarks.tags()
                val labels = listOf("Tümü") + tags.map { "#$it" }
                AlertDialog.Builder(parentActivity)
                    .setTitle("Etikete göre göster")
                    .setItems(labels.toTypedArray<CharSequence>()) { _, which ->
                        tagFilter = if (which == 0) null else tags[which - 1]
                        listView.adapter.update(true)
                    }
                    .show()
            }
            item.id >= ID_ITEM_BASE -> shown.getOrNull(item.id - ID_ITEM_BASE)?.let { open(it) }
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        val b = shown.getOrNull(item.id - ID_ITEM_BASE) ?: return false
        AlertDialog.Builder(parentActivity)
            .setTitle(b.chatTitle)
            .setItems(arrayOf<CharSequence>("Etiketi değiştir", "Sil")) { _, which ->
                if (which == 0) {
                    Bookmarks.askTag(this, b.tag, Bookmarks.tags()) { tag ->
                        Bookmarks.setTag(b, tag)
                        listView.adapter.update(true)
                    }
                } else {
                    Bookmarks.remove(b)
                    listView.adapter.update(true)
                }
            }
            .show()
        return true
    }

    private fun open(b: Bookmarks.Item) {
        if (b.account != currentAccount) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, "Bu yer imi başka bir hesaba ait. O hesaba geçip tekrar aç.").show()
            return
        }
        val args = Bundle()
        if (b.dialogId > 0) args.putLong("user_id", b.dialogId) else args.putLong("chat_id", -b.dialogId)
        args.putInt("message_id", b.messageId)
        presentFragment(ChatActivity(args))
    }
}
