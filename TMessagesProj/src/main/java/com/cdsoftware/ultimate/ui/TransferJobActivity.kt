/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.view.View
import com.cdsoftware.ultimate.transfer.ChannelTransferEngine
import com.cdsoftware.ultimate.transfer.ChannelTransferEngine.Status
import com.cdsoftware.ultimate.transfer.TransferPlan.Kind
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter

/** One transfer job: start/pause, filters, options, delete. */
class TransferJobActivity(private val jobId: String) : BasePreferencesActivity(), NotificationCenter.NotificationCenterDelegate {

    private companion object {
        const val ID_STATUS = 1
        const val ID_START = 2
        const val ID_DROP_AUTHOR = 3
        const val ID_SILENT = 4
        const val ID_RESET = 5
        const val ID_DELETE = 6
        const val ID_KIND_BASE = 100
        val KIND_NAMES = mapOf(
            Kind.TEXT to "Yazı",
            Kind.PHOTO to "Fotoğraf",
            Kind.VIDEO to "Video",
            Kind.DOCUMENT to "Dosya / belge",
            Kind.AUDIO to "Müzik",
            Kind.VOICE to "Sesli mesaj",
            Kind.ROUND to "Görüntülü mesaj",
            Kind.STICKER to "Çıkartma",
            Kind.GIF to "GIF",
            Kind.OTHER to "Diğer (anket, konum, kişi...)",
        )
    }

    private val engine get() = ChannelTransferEngine.get()
    private val job get() = engine.jobs().firstOrNull { it.id == jobId }

    override fun getTitle(): String = "Aktarma"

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
        val j = job ?: return
        val running = j.status == Status.RUNNING
        items.add(uButton(ID_STATUS, statusText(j), R.drawable.msg_info, searchable = false))
        items.add(
            uButton(
                ID_START,
                if (running) "Duraklat" else if (j.status == Status.DONE) "Yeni mesajları aktar" else "Başlat",
                if (running) R.drawable.msg_round_pause_m else R.drawable.msg_round_play_m,
                accent = !running, searchable = false,
            )
        )
        items.add(UItem.asShadow("Uygulama açıkken çalışır. Kapatırsan kaldığı yeri hatırlar; tekrar Başlat'a basman yeter."))

        items.add(UItem.asHeader("Aktarılacak türler"))
        Kind.entries.forEachIndexed { i, k ->
            items.add(uCheck(ID_KIND_BASE + i, KIND_NAMES[k] ?: k.name, j.filter.kinds.contains(k), searchable = false))
        }
        items.add(UItem.asShadow())

        items.add(UItem.asHeader("Seçenekler"))
        items.add(uCheck(ID_DROP_AUTHOR, "Kaynak adını gizle", j.dropAuthor, subtext = "Mesajlar \"iletildi\" etiketi olmadan gönderilir", searchable = false))
        items.add(uCheck(ID_SILENT, "Sessiz gönder", j.silent, subtext = "Hedefte bildirim sesi çıkmaz", searchable = false))
        items.add(uButton(ID_RESET, "Baştan başla", R.drawable.msg_retry, searchable = false))
        items.add(uButton(ID_DELETE, "Aktarmayı sil", R.drawable.msg_delete, red = true, searchable = false))
        items.add(UItem.asShadow("Aynı kaynak ve hedef için yeni bir aktarma, öncekinin kaldığı yerden devam eder; aynı mesaj iki kez gönderilmez."))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val j = job ?: return
        val editable = j.status != Status.RUNNING
        when {
            item.id == ID_START -> if (j.status == Status.RUNNING) engine.pause(j) else engine.start(j)
            item.id == ID_DROP_AUTHOR && editable -> toggleBooleanSettingAndRefresh(item) { j.dropAuthor = it; engine.pause(j) }
            item.id == ID_SILENT && editable -> toggleBooleanSettingAndRefresh(item) { j.silent = it; engine.pause(j) }
            item.id == ID_RESET && editable -> confirm("Baştan başlatılsın mı?", "Kaynaktaki en eski mesajdan itibaren tekrar aktarılır; daha önce gönderilenler ikinci kez gönderilebilir.") {
                j.lastId = 0
                j.sent = 0
                engine.pause(j)
            }
            item.id == ID_DELETE -> confirm("Aktarma silinsin mi?", "Hedefe gönderilmiş mesajlar silinmez; yalnızca bu aktarma listeden kalkar.") {
                engine.remove(j)
                finishFragment()
            }
            item.id >= ID_KIND_BASE && editable -> {
                val kind = Kind.entries.getOrNull(item.id - ID_KIND_BASE) ?: return
                toggleBooleanSettingAndRefresh(item) { on ->
                    if (on) j.filter.kinds.add(kind) else j.filter.kinds.remove(kind)
                    engine.pause(j)
                }
            }
            !editable -> showRunningHint()
        }
    }

    private fun showRunningHint() {
        AlertDialog.Builder(parentActivity)
            .setTitle("Önce duraklat")
            .setMessage("Ayarları değiştirmek için aktarmayı duraklat.")
            .setPositiveButton("Tamam", null)
            .show()
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        AlertDialog.Builder(parentActivity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Evet") { _, _ -> action() }
            .setNegativeButton("Vazgeç", null)
            .show()
    }
}
