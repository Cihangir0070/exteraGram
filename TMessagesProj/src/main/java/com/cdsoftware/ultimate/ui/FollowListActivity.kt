/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.os.Bundle
import android.view.View
import com.cdsoftware.ultimate.extras.FollowList
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ChatActivity
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter

/** Takip listesi: public channels read without joining (not counted in the 500 limit). */
class FollowListActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_ADD = 1
        const val ID_CLEANUP = 2
        const val ID_BASE = 100
    }

    private var entries: List<FollowList.Entry> = emptyList()
    private var refreshing = false

    override fun getTitle(): String = "Takip listesi"

    override fun onFragmentCreate(): Boolean {
        refresh()
        return super.onFragmentCreate()
    }

    override fun onResume() {
        super.onResume()
        update()
    }

    private fun update() {
        if (fragmentView != null) listView.adapter.update(true)
    }

    private fun refresh() {
        if (refreshing) return
        refreshing = true
        FollowList.refresh(currentAccount) {
            refreshing = false
            update()
        }
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(ID_ADD, "Kanal ekle", R.drawable.msg_add, accent = true,
            subtext = "@kullanıcıadı ya da t.me/... linki", searchable = false))
        items.add(uButton(ID_CLEANUP, "Ölü kanalları temizle", R.drawable.msg_clear,
            subtext = "Uzun süredir sessiz kanal ve gruplardan toplu çık", searchable = false))
        items.add(UItem.asShadow())

        entries = FollowList.all().sortedWith(compareByDescending<FollowList.Entry> { it.unread }.thenBy { it.title.lowercase() })
        items.add(UItem.asHeader(if (refreshing) "Takip ettiklerin (yenileniyor…)" else "Takip ettiklerin (${entries.size})"))
        entries.forEachIndexed { i, e ->
            items.add(uButton(ID_BASE + i, e.title, R.drawable.msg_channel,
                value = if (e.unread > 0) "${e.unread} yeni" else "@${e.username}", searchable = false))
        }
        items.add(UItem.asShadow("Buradaki kanallara üye olmadan bakarsın; Telegram'ın 500 kanal sınırına sayılmazlar. Sadece herkese açık (@kullanıcıadı olan) kanal ve gruplar eklenebilir. Kaldırmak için basılı tut."))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when {
            item.id == ID_ADD -> TextPrompt.show(this, "Kanal ekle", "", "@kanal ya da t.me/kanal", multiline = false) { text ->
                if (text.isBlank()) return@show
                FollowList.addByName(currentAccount, text) { chat, error ->
                    if (chat == null) {
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.error, error ?: "Eklenemedi").show()
                    } else {
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.done, "${chat.title} takip listesine eklendi").show()
                        refresh()
                    }
                    update()
                }
            }
            item.id == ID_CLEANUP -> presentFragment(ChannelCleanupActivity())
            item.id >= ID_BASE -> {
                val e = entries.getOrNull(item.id - ID_BASE) ?: return
                FollowList.ensureLoaded(currentAccount, e) { ok ->
                    if (!ok) {
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.error, "@${e.username} açılamadı (kanal kapanmış ya da adı değişmiş olabilir)").show()
                        return@ensureLoaded
                    }
                    FollowList.markSeen(e.id)
                    presentFragment(ChatActivity(Bundle().apply { putLong("chat_id", e.id) }))
                }
            }
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        val e = entries.getOrNull(item.id - ID_BASE) ?: return false
        AlertDialog.Builder(parentActivity)
            .setTitle(e.title)
            .setMessage("Takip listesinden kaldırılsın mı?")
            .setPositiveButton("Kaldır") { _, _ -> FollowList.remove(e.id); update() }
            .setNegativeButton("Vazgeç", null)
            .show()
        return true
    }
}
