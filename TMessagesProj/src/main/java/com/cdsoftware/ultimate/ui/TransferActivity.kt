/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.os.Bundle
import android.view.View
import com.cdsoftware.ultimate.transfer.ChannelTransferEngine
import com.cdsoftware.ultimate.transfer.ChannelTransferEngine.Status
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.UserObject
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.DialogsActivity

/** Kanal Aktarma: list of transfer jobs and the "new transfer" flow. */
class TransferActivity : BasePreferencesActivity(), NotificationCenter.NotificationCenterDelegate {

    private companion object {
        const val ID_NEW = 1
        const val ID_JOB_BASE = 1000
    }

    override fun getTitle(): String = "Kanal Aktarma"

    override fun onFragmentCreate(): Boolean {
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.ultimateTransferChanged)
        return super.onFragmentCreate()
    }

    override fun onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.ultimateTransferChanged)
        super.onFragmentDestroy()
    }

    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        if (id == NotificationCenter.ultimateTransferChanged && fragmentView != null) listView.adapter.update(true)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(ID_NEW, "Yeni aktarma", R.drawable.msg_add, accent = true, searchable = false))
        items.add(
            UItem.asShadow(
                "Aktarmaya açık bir kanaldaki mesajları en eskiden başlayarak seçtiğin kanala veya konuya iletir. " +
                    "İçerik kaydetmesi kısıtlı kanallar aktarılamaz."
            )
        )
        val jobs = ChannelTransferEngine.get().jobs()
        if (jobs.isNotEmpty()) {
            items.add(UItem.asHeader("Aktarmalar"))
            jobs.forEachIndexed { i, job ->
                items.add(
                    uButton(
                        ID_JOB_BASE + i,
                        "${title(job.account, job.sourceId)} → ${title(job.account, job.targetId)}",
                        icon = R.drawable.msg_forward,
                        subtext = statusText(job),
                        searchable = false,
                    )
                )
            }
            items.add(UItem.asShadow())
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id == ID_NEW) {
            pickSource()
            return
        }
        val jobs = ChannelTransferEngine.get().jobs()
        val job = jobs.getOrNull(item.id - ID_JOB_BASE) ?: return
        presentFragment(TransferJobActivity(job.id))
    }

    private fun pickSource() {
        val args = Bundle().apply {
            putBoolean("onlySelect", true)
            putBoolean("checkCanWrite", false)
            putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_DEFAULT)
        }
        val picker = DialogsActivity(args)
        picker.setDelegate { fragment, dids, _, _, _, _, _, _ ->
            val source = dids.firstOrNull()?.dialogId ?: return@setDelegate true
            val chat = if (source < 0) messagesController.getChat(-source) else null
            if (chat != null && chat.noforwards) {
                fragment.finishFragment()
                AlertDialog.Builder(parentActivity)
                    .setTitle("Aktarılamaz")
                    .setMessage("Bu kanalda içerik kaydetme kısıtlı. Kanal sahibi aktarmaya izin vermediği için bu kanal kaynak olarak seçilemez.")
                    .setPositiveButton("Tamam", null)
                    .show()
                return@setDelegate true
            }
            fragment.finishFragment()
            pickTarget(source)
            true
        }
        presentFragment(picker)
    }

    private fun pickTarget(source: Long) {
        val args = Bundle().apply {
            putBoolean("onlySelect", true)
            putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_FORWARD)
        }
        val picker = DialogsActivity(args)
        picker.setDelegate { fragment, dids, _, _, _, _, _, _ ->
            val key = dids.firstOrNull() ?: return@setDelegate true
            fragment.finishFragment()
            val job = ChannelTransferEngine.get().create(currentAccount, source, key.dialogId, key.topicId)
            listView.adapter.update(true)
            presentFragment(TransferJobActivity(job.id))
            true
        }
        presentFragment(picker)
    }

    private fun title(account: Int, dialogId: Long): String {
        val mc = MessagesController.getInstance(account)
        return if (dialogId < 0) mc.getChat(-dialogId)?.title ?: "Kanal $dialogId"
        else mc.getUser(dialogId)?.let { UserObject.getUserName(it) } ?: "Sohbet $dialogId"
    }
}

internal fun statusText(job: ChannelTransferEngine.Job): String {
    val state = when (job.status) {
        Status.RUNNING -> "Çalışıyor"
        Status.PAUSED -> "Duraklatıldı"
        Status.DONE -> "Bitti"
        Status.ERROR -> "Hata: ${job.error ?: "bilinmiyor"}"
        null -> ""
    }
    val skipped = if (job.skipped > 0) " · ${job.skipped} atlandı" else ""
    return "$state · ${job.sent} mesaj aktarıldı$skipped"
}
