/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.view.View
import com.cdsoftware.ultimate.extras.FollowList
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ChatObject
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter

/**
 * Ölü kanalları temizle: Telegram's own list of the channels and groups you have been
 * inactive in longest; leave many at once, optionally keeping public ones in the follow list.
 */
class ChannelCleanupActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_KEEP = 1
        const val ID_ALL = 2
        const val ID_OLD = 3
        const val ID_LEAVE = 4
        const val ID_BASE = 100
    }

    private class Row(val chat: TLRPC.Chat, val date: Int)

    private var rows: List<Row> = emptyList()
    private val selected = HashSet<Long>()
    private var loading = true
    private var keepPublic = true
    private var leaving = false

    override fun getTitle(): String = "Ölü kanalları temizle"

    override fun onFragmentCreate(): Boolean {
        load()
        return super.onFragmentCreate()
    }

    private fun update() {
        if (fragmentView != null) listView.adapter.update(true)
    }

    private fun load() {
        loading = true
        ConnectionsManager.getInstance(currentAccount).sendRequest(TLRPC.TL_channels_getInactiveChannels()) { res, _ ->
            AndroidUtilities.runOnUIThread {
                loading = false
                val r = res as? TLRPC.TL_messages_inactiveChats
                if (r != null) {
                    val mc = MessagesController.getInstance(currentAccount)
                    mc.putUsers(r.users, false)
                    mc.putChats(r.chats, false)
                    val n = minOf(r.chats.size, r.dates.size)
                    rows = (0 until n).map { Row(r.chats[it], r.dates[it]) }
                }
                update()
            }
        }
    }

    private fun joinedCount(): Int {
        val mc = MessagesController.getInstance(currentAccount)
        return mc.allDialogs.count { d ->
            d.id < 0 && mc.getChat(-d.id)?.let { ChatObject.isChannel(it) && !it.left } == true
        }
    }

    private fun ago(date: Int): String {
        val days = (ConnectionsManager.getInstance(currentAccount).currentTime - date) / 86400
        return when {
            days < 1 -> "bugün"
            days < 30 -> "$days gün önce"
            days < 365 -> "${days / 30} ay önce"
            else -> "${days / 365} yıl önce"
        }
    }

    private fun canLeave(c: TLRPC.Chat) = !c.creator

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val mc = MessagesController.getInstance(currentAccount)
        val limit = if (UserConfig.getInstance(currentAccount).isPremium) mc.channelsLimitPremium else mc.channelsLimitDefault
        items.add(UItem.asHeader("Üye olduğun kanal ve gruplar: ${joinedCount()} / $limit"))
        items.add(uCheck(ID_KEEP, "Herkese açık olanları takip listesine al", keepPublic,
            subtext = "Çıksan da üye olmadan okumaya devam edersin", searchable = false))
        items.add(uButton(ID_ALL, "Hepsini seç", R.drawable.msg_select, searchable = false))
        items.add(uButton(ID_OLD, "3 aydan uzun sessiz olanları seç", R.drawable.msg_recent, searchable = false))
        items.add(UItem.asShadow())

        if (loading) {
            items.add(UItem.asShadow("Telegram'dan liste alınıyor…"))
            return
        }
        items.add(UItem.asHeader("En uzun süredir sessiz olanlar (${rows.size})"))
        rows.forEachIndexed { i, r ->
            val pub = if (ChatObject.getPublicUsername(r.chat) != null) " · açık" else " · gizli"
            val mine = if (!canLeave(r.chat)) " · senin (çıkılmaz)" else ""
            items.add(uCheck(ID_BASE + i, r.chat.title ?: "?", r.chat.id in selected,
                subtext = "Son etkinlik: ${ago(r.date)}$pub$mine", searchable = false))
        }
        if (rows.isEmpty()) {
            items.add(UItem.asShadow("Telegram sessiz kanal bulamadı."))
        } else {
            items.add(UItem.asShadow("Liste Telegram'ın kendi “en az etkileşim” sıralaması. “Gizli” kanallardan çıkarsan tekrar girmek için davet linki gerekir."))
            items.add(uButton(ID_LEAVE, if (leaving) "Çıkılıyor…" else "Seçilenlerden çık (${selected.size})",
                R.drawable.msg_leave, red = true, searchable = false))
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (leaving) return
        when {
            item.id == ID_KEEP -> { keepPublic = !keepPublic; update() }
            item.id == ID_ALL -> {
                if (selected.size == rows.count { canLeave(it.chat) }) selected.clear()
                else rows.filter { canLeave(it.chat) }.forEach { selected.add(it.chat.id) }
                update()
            }
            item.id == ID_OLD -> {
                val cutoff = ConnectionsManager.getInstance(currentAccount).currentTime - 90 * 86400
                rows.filter { canLeave(it.chat) && it.date < cutoff }.forEach { selected.add(it.chat.id) }
                update()
            }
            item.id == ID_LEAVE -> confirmLeave()
            item.id >= ID_BASE -> {
                val r = rows.getOrNull(item.id - ID_BASE) ?: return
                if (!canLeave(r.chat)) return
                if (!selected.remove(r.chat.id)) selected.add(r.chat.id)
                update()
            }
        }
    }

    private fun confirmLeave() {
        val chosen = rows.filter { it.chat.id in selected && canLeave(it.chat) }.map { it.chat }
        if (chosen.isEmpty()) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, "Önce çıkılacak kanalları seç").show(); return
        }
        val pub = chosen.count { ChatObject.getPublicUsername(it) != null }
        val msg = buildString {
            append("${chosen.size} kanal/gruptan çıkılacak.")
            if (keepPublic && pub > 0) append("\n\n$pub tanesi herkese açık; takip listesine alınacak, okumaya devam edebilirsin.")
            val priv = chosen.size - pub
            if (priv > 0) append("\n\n$priv tanesi gizli; tekrar girmek için davet linki gerekir.")
        }
        AlertDialog.Builder(parentActivity)
            .setTitle("Emin misin?")
            .setMessage(msg)
            .setPositiveButton("Çık") { _, _ -> leave(chosen) }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun leave(chats: List<TLRPC.Chat>) {
        leaving = true
        update()
        val mc = MessagesController.getInstance(currentAccount)
        val me = mc.getUser(UserConfig.getInstance(currentAccount).clientUserId)
        chats.forEachIndexed { i, chat ->
            // spaced out so Telegram does not slow us down
            AndroidUtilities.runOnUIThread({
                if (keepPublic) FollowList.add(chat)
                mc.deleteParticipantFromChat(chat.id, me)
                if (i == chats.size - 1) {
                    leaving = false
                    selected.clear()
                    rows = rows.filter { r -> chats.none { it.id == r.chat.id } }
                    update()
                    BulletinFactory.of(this).createSimpleBulletin(R.raw.done, "${chats.size} kanal/gruptan çıkıldı").show()
                }
            }, i * 700L)
        }
    }
}
