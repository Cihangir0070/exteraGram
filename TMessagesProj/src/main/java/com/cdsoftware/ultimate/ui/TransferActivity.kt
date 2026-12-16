/*
 * Montegram — based on exteraGram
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

    /** Sources picked so far for the transfer being set up: dialog id → source topic (0 = all). */
    private val pendingSources = LinkedHashMap<Long, Int>()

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
                    "Kaynak ve hedefi listeden ya da bağlantıyla (t.me/kanal, t.me/+davet, t.me/kanal/konu) seçebilirsin; " +
                    "konulu gruplarda konuları hedefte aynen oluşturarak klonlayabilirsin. Birden fazla kaynak seçersen hepsi aynı anda " +
                    "aynı hedefe aktarılır. İçerik kaydetmesi kısıtlı kanallar yalnızca kişisel arşivine (Kayıtlı Mesajlar veya " +
                    "en fazla 5 üyeli kendi gizli kanalın) indirilip yüklenerek aktarılır."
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
            pendingSources.clear()
            chooseHow("Kaynak", { pickSource() }) { sourceByLink() }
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
            fragment.finishFragment()
            addSource(source, 0)
            true
        }
        presentFragment(picker)
    }

    /** Adds a source and asks whether to add another one or go on to the target. */
    private fun addSource(source: Long, sourceTopic: Int) {
        pendingSources[source] = sourceTopic
        val names = pendingSources.keys.joinToString("\n") { "• " + title(currentAccount, it) + if (isProtected(it)) " 🔒" else "" }
        val protectedNote = if (pendingSources.keys.any { isProtected(it) })
            "\n\n🔒 Korumalı kaynak: mesajlar indirilip yeniden yüklenir. Hedef yalnızca kişisel arşivin olabilir: " +
                "Kayıtlı Mesajlar ya da senin kurduğun, en fazla 5 üyeli gizli bir kanal veya grup." else ""
        AlertDialog.Builder(parentActivity)
            .setTitle("Kaynaklar (${pendingSources.size})")
            .setMessage("$names\n\nBaşka kaynak eklersen hepsi aynı anda aynı hedefe aktarılır.$protectedNote")
            .setPositiveButton("Hedefi seç") { _, _ -> chooseTarget() }
            .setNeutralButton("Kaynak ekle") { _, _ -> chooseHow("Kaynak", { pickSource() }) { sourceByLink() } }
            .setNegativeButton("Vazgeç") { _, _ -> pendingSources.clear() }
            .show()
    }

    /** "From the chat list" or "by link". */
    private fun chooseHow(what: String, fromList: () -> Unit, byLink: () -> Unit) {
        AlertDialog.Builder(parentActivity)
            .setTitle("$what nasıl seçilsin?")
            .setItems(arrayOf<CharSequence>("Sohbet listesinden", "Bağlantı ile (t.me/…, @ad, davet linki)")) { _, which ->
                if (which == 0) fromList() else byLink()
            }
            .show()
    }

    private fun chooseTarget() {
        if (pendingSources.isEmpty()) return
        chooseHow("Hedef", { pickTarget() }) { targetByLink() }
    }

    private fun sourceByLink() {
        TransferLinks.askText(this, "Kaynak bağlantısı", "t.me/kanal veya t.me/kanal/konuNo") { text ->
            if (text.isEmpty()) return@askText
            TransferLinks.resolve(currentAccount, text) { target, error ->
                if (target == null) {
                    showError(error ?: "Bağlantı çözülemedi.")
                    return@resolve
                }
                addSource(target.dialogId, target.topicId)
            }
        }
    }

    private fun targetByLink() {
        TransferLinks.askText(this, "Hedef bağlantısı", "t.me/kanal veya t.me/grup/konuNo") { text ->
            if (text.isEmpty()) return@askText
            TransferLinks.resolve(currentAccount, text) { target, error ->
                if (target == null) {
                    showError(error ?: "Bağlantı çözülemedi.")
                    return@resolve
                }
                createJobs(target.dialogId, target.topicId.toLong())
            }
        }
    }

    /** One job per picked source, all into the same target; several sources form one group. */
    private fun createJobs(target: Long, targetTopic: Long) {
        val engine = ChannelTransferEngine.get()
        val created = pendingSources.filterKeys { it != target }.map { (source, sourceTopic) ->
            engine.create(currentAccount, source, sourceTopic, target, targetTopic)
        }
        pendingSources.clear()
        if (created.isEmpty()) {
            showError("Kaynak ile hedef aynı olamaz.")
            return
        }
        if (created.size > 1) engine.setBatch(created)
        if (fragmentView != null) listView.adapter.update(true)
        presentFragment(TransferJobActivity(created.last().id))
    }

    private fun isProtected(dialogId: Long): Boolean =
        dialogId < 0 && messagesController.getChat(-dialogId)?.noforwards == true

    private fun showError(message: String) {
        val activity = parentActivity ?: return
        AlertDialog.Builder(activity)
            .setTitle("Seçilemedi")
            .setMessage(message)
            .setPositiveButton("Tamam", null)
            .show()
    }

    private fun pickTarget() {
        val args = Bundle().apply {
            putBoolean("onlySelect", true)
            putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_FORWARD)
        }
        val picker = DialogsActivity(args)
        picker.setDelegate { fragment, dids, _, _, _, _, _, _ ->
            val key = dids.firstOrNull() ?: return@setDelegate true
            fragment.finishFragment()
            createJobs(key.dialogId, key.topicId)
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
        Status.RUNNING -> if (job.note.isNullOrBlank()) "Çalışıyor" else "Bekliyor"
        Status.PAUSED -> "Duraklatıldı"
        Status.DONE -> if (job.note.isNullOrBlank()) "Bitti" else "Bitti (ayrıntı için dokun)"
        Status.ERROR -> "Hata (ayrıntı için dokun)"
        null -> ""
    }
    val skipped = if (job.skipped > 0) " · ${job.skipped} atlandı" else ""
    val data = if (job.bytesMoved > 0) " · " + com.cdsoftware.ultimate.net.NetGuard.formatBytes(job.bytesMoved) + " veri" else ""
    val live = if (job.live) " · 🔴 canlı" else ""
    return "$state · ${job.sent} mesaj aktarıldı$skipped$data$live"
}
