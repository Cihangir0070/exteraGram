/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.os.Bundle
import android.view.View
import com.cdsoftware.ultimate.config.chatLockHidePreview
import com.cdsoftware.ultimate.extras.Automation
import com.cdsoftware.ultimate.extras.ChatLock
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.DialogsActivity

/** Sohbet kilidi settings: PIN, hidden previews and the list of locked chats. */
class ChatLockActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_PIN = 1
        const val ID_PREVIEW = 2
        const val ID_ADD = 3
        const val ID_CHAT_BASE = 100
    }

    private var chats: List<Long> = emptyList()

    override fun getTitle(): String = "Sohbet kilidi"

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(ID_PIN, if (ChatLock.hasPin()) "PIN'i değiştir" else "PIN oluştur", R.drawable.msg_secret,
            subtext = "Parmak izi ya da yüz tanıma yoksa veya çalışmazsa PIN sorulur", searchable = false))
        items.add(uCheck(ID_PREVIEW, "Sohbet listesinde son mesajı gizle", chatLockHidePreview, searchable = false))
        items.add(UItem.asShadow())

        val prefix = "${currentAccount}_"
        chats = ChatLock.lockedKeys().filter { it.startsWith(prefix) }.mapNotNull { it.removePrefix(prefix).toLongOrNull() }
        items.add(UItem.asHeader("Kilitli sohbetler"))
        chats.forEachIndexed { i, did ->
            items.add(uButton(ID_CHAT_BASE + i, Automation.dialogTitle(currentAccount, did), R.drawable.msg_secret, searchable = false))
        }
        items.add(uButton(ID_ADD, "Sohbet kilitle", R.drawable.msg_add, accent = true, searchable = false))
        items.add(UItem.asShadow("Kilitli bir sohbet parmak izi, yüz tanıma ya da PIN olmadan açılmaz. Açtıktan sonra çıkarsan 2 dakika boyunca tekrar sorulmaz. Kilidi kaldırmak için sohbete dokun."))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when {
            item.id == ID_PIN -> {
                val change = { ChatLock.createPin(this) { listView.adapter.update(true) } }
                if (ChatLock.hasPin()) ChatLock.verify(this, change) {} else change()
            }
            item.id == ID_PREVIEW -> toggleBooleanSettingAndRefresh(item) {
                chatLockHidePreview = it
                refreshChatList()
            }
            item.id == ID_ADD -> {
                if (!ChatLock.hasPin()) {
                    ChatLock.createPin(this) { listView.adapter.update(true); pickChat() }
                } else {
                    pickChat()
                }
            }
            item.id >= ID_CHAT_BASE -> {
                val did = chats.getOrNull(item.id - ID_CHAT_BASE) ?: return
                AlertDialog.Builder(parentActivity)
                    .setTitle(Automation.dialogTitle(currentAccount, did))
                    .setMessage("Bu sohbetin kilidi kaldırılsın mı?")
                    .setPositiveButton("Kaldır") { _, _ ->
                        ChatLock.verify(this, {
                            ChatLock.setLocked(currentAccount, did, false)
                            refreshChatList()
                            listView.adapter.update(true)
                        }) {}
                    }
                    .setNegativeButton("Vazgeç", null)
                    .show()
            }
        }
    }

    private fun pickChat() {
        val args = Bundle().apply {
            putBoolean("onlySelect", true)
            putBoolean("checkCanWrite", false)
            putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_DEFAULT)
        }
        val picker = DialogsActivity(args)
        picker.setDelegate { fragment, dids, _, _, _, _, _, _ ->
            val did = dids.firstOrNull()?.dialogId ?: return@setDelegate true
            fragment.finishFragment()
            ChatLock.setLocked(currentAccount, did, true)
            refreshChatList()
            listView.adapter.update(true)
            true
        }
        presentFragment(picker)
    }

    private fun refreshChatList() {
        MessagesController.getInstance(currentAccount)
        NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.dialogsNeedReload)
    }
}
