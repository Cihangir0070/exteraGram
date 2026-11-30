/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.os.Bundle
import android.view.View
import com.cdsoftware.ultimate.config.ghostPolicy
import com.cdsoftware.ultimate.config.ghostRuleDialogs
import com.cdsoftware.ultimate.config.setGhostDialogRule
import com.cdsoftware.ultimate.privacy.GhostPolicy.Packet
import com.cdsoftware.ultimate.privacy.GhostPolicy.Rule
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.messenger.UserObject
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.DialogsActivity

internal fun dialogTitle(account: Int, dialogId: Long): String {
    val mc = MessagesController.getInstance(account)
    return if (dialogId < 0) mc.getChat(-dialogId)?.title ?: "Sohbet $dialogId"
    else mc.getUser(dialogId)?.let { UserObject.getUserName(it) } ?: "Kişi $dialogId"
}

/** Per-chat Ghost Mode rules: list of chats with a rule, and "add chat". */
class GhostRulesActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_ADD = 1
        const val ID_DIALOG_BASE = 1000
    }

    private var dialogs: List<Long> = emptyList()

    override fun getTitle(): String = "Kişiye özel kurallar"

    override fun onResume() {
        super.onResume()
        if (fragmentView != null) listView.adapter.update(true)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(ID_ADD, "Sohbet ekle", R.drawable.msg_add, accent = true, searchable = false))
        items.add(
            UItem.asShadow(
                "Bir kişi, grup veya kanal için Ghost Mode'dan bağımsız kural koy. Örneğin Ghost Mode açıkken " +
                    "ailene okundu bilgisi gitsin, ya da Ghost Mode kapalıyken bir grupta \"yazıyor\" görünmesin."
            )
        )
        dialogs = ghostRuleDialogs()
        if (dialogs.isNotEmpty()) {
            items.add(UItem.asHeader("Kuralı olan sohbetler"))
            dialogs.forEachIndexed { i, did ->
                items.add(uButton(ID_DIALOG_BASE + i, dialogTitle(currentAccount, did), R.drawable.msg_secret, searchable = false))
            }
            items.add(UItem.asShadow())
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id == ID_ADD) {
            val args = Bundle().apply {
                putBoolean("onlySelect", true)
                putBoolean("checkCanWrite", false)
                putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_DEFAULT)
            }
            val picker = DialogsActivity(args)
            picker.setDelegate { fragment, dids, _, _, _, _, _, _ ->
                val did = dids.firstOrNull()?.dialogId ?: return@setDelegate true
                fragment.finishFragment()
                presentFragment(GhostDialogRuleActivity(did))
                true
            }
            presentFragment(picker)
            return
        }
        val did = dialogs.getOrNull(item.id - ID_DIALOG_BASE) ?: return
        presentFragment(GhostDialogRuleActivity(did))
    }
}

/** Rules for one chat. ONLINE is account-wide in Telegram, so it is not offered here. */
class GhostDialogRuleActivity(private val dialogId: Long) : BasePreferencesActivity() {

    private val packets = listOf(
        Packet.READ to "Okundu bilgisi",
        Packet.TYPING to "\"Yazıyor\" göstergesi",
        Packet.RECORDING to "Ses / görüntü kaydı göstergesi",
        Packet.UPLOAD to "Dosya yükleme göstergesi",
        Packet.STORY_VIEW to "Hikâye görüntüleme",
    )

    override fun getTitle(): String = dialogTitle(currentAccount, dialogId)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader("Bu sohbet için"))
        val policy = ghostPolicy()
        packets.forEachIndexed { i, (packet, label) ->
            items.add(uButton(i + 1, label, R.drawable.msg_secret, value = ruleText(policy.getDialogRule(dialogId, packet)), searchable = false))
        }
        items.add(
            UItem.asShadow(
                "Varsayılan: Ghost Mode ayarı neyse o uygulanır. Her zaman gönder / gizle: Ghost Mode açık da olsa kapalı da olsa bu sohbette böyle davranır."
            )
        )
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val (packet, label) = packets.getOrNull(item.id - 1) ?: return
        val choices = arrayOf(Rule.INHERIT, Rule.SEND, Rule.HIDE)
        AlertDialog.Builder(parentActivity)
            .setTitle(label)
            .setItems(choices.map { ruleText(it) }.toTypedArray<CharSequence>()) { _, which ->
                setGhostDialogRule(dialogId, packet, choices[which])
                listView.adapter.update(true)
            }
            .show()
    }

    private fun ruleText(rule: Rule?): String = when (rule) {
        Rule.SEND -> "Her zaman gönder"
        Rule.HIDE -> "Her zaman gizle"
        else -> "Varsayılan"
    }
}
