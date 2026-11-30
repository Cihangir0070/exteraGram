/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.os.Bundle
import android.view.View
import com.cdsoftware.ultimate.download.DownloadCenter
import com.cdsoftware.ultimate.download.DownloadCenter.Status
import com.cdsoftware.ultimate.download.DownloadPlan.Kind
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.DialogsActivity

internal fun downloadStatus(job: DownloadCenter.Job): String {
    val state = when (job.status) {
        Status.RUNNING -> "İndiriliyor" + (job.current?.let { ": $it" } ?: "")
        Status.PAUSED -> "Duraklatıldı"
        Status.DONE -> "Bitti"
        Status.ERROR -> "Hata: ${job.error ?: "bilinmiyor"}"
        null -> ""
    }
    val failed = if (job.failed > 0) " · ${job.failed} başarısız" else ""
    return "$state · ${job.saved} dosya kaydedildi$failed"
}

/** İndirme Merkezi: list of download jobs and "new download". */
class DownloadCenterActivity : BasePreferencesActivity(), NotificationCenter.NotificationCenterDelegate {

    private companion object {
        const val ID_NEW = 1
        const val ID_JOB_BASE = 1000
    }

    override fun getTitle(): String = "İndirme Merkezi"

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
        items.add(uButton(ID_NEW, "Sohbetten toplu indir", R.drawable.msg_download, accent = true, searchable = false))
        items.add(
            UItem.asShadow(
                "Bir sohbetteki fotoğraf, video, dosya ve müzikleri indirip telefonuna kaydeder: fotoğraf ve videolar " +
                    "Galeri'ye, dosyalar İndirilenler'e, müzikler Müzik klasörüne. İçerik kaydetmesi kısıtlı sohbetler hariç."
            )
        )
        val jobs = DownloadCenter.get().jobs()
        if (jobs.isNotEmpty()) {
            items.add(UItem.asHeader("İndirmeler"))
            jobs.forEachIndexed { i, job ->
                items.add(uButton(ID_JOB_BASE + i, dialogTitle(job.account, job.dialogId), R.drawable.msg_download, subtext = downloadStatus(job), searchable = false))
            }
            items.add(UItem.asShadow())
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id == ID_NEW) {
            val args = Bundle().apply {
                putBoolean("onlySelect", true)
                putBoolean("checkCanWrite", false)
                putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_DEFAULT)
            }
            val picker = DialogsActivity(args)
            picker.setDelegate { fragment, dids, _, _, _, _, _, _ ->
                val did = dids.firstOrNull()?.dialogId ?: return@setDelegate true
                fragment.finishFragment()
                val chat = if (did < 0) messagesController.getChat(-did) else null
                if (chat != null && chat.noforwards) {
                    AlertDialog.Builder(parentActivity)
                        .setTitle("İndirilemez")
                        .setMessage("Bu sohbette içerik kaydetme kısıtlı. Sohbet sahibi izin vermediği için medyası toplu indirilemez.")
                        .setPositiveButton("Tamam", null)
                        .show()
                    return@setDelegate true
                }
                val job = DownloadCenter.get().create(currentAccount, did)
                presentFragment(DownloadJobActivity(job.id))
                true
            }
            presentFragment(picker)
            return
        }
        val job = DownloadCenter.get().jobs().getOrNull(item.id - ID_JOB_BASE) ?: return
        presentFragment(DownloadJobActivity(job.id))
    }
}

/** One download job: start / pause, kinds, date range, delete. */
class DownloadJobActivity(private val jobId: String) : BasePreferencesActivity(), NotificationCenter.NotificationCenterDelegate {

    private companion object {
        const val ID_STATUS = 1
        const val ID_START = 2
        const val ID_DATE = 3
        const val ID_DELETE = 4
        const val ID_KIND_BASE = 100
        val KIND_NAMES = mapOf(Kind.PHOTO to "Fotoğraflar", Kind.VIDEO to "Videolar", Kind.DOCUMENT to "Dosyalar", Kind.AUDIO to "Müzikler")
        val DATE_CHOICES = intArrayOf(0, 1, 7, 30, 90, 365)
    }

    private val center get() = DownloadCenter.get()
    private val job get() = center.jobs().firstOrNull { it.id == jobId }

    override fun getTitle(): String = job?.let { dialogTitle(it.account, it.dialogId) } ?: "İndirme"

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
        items.add(uButton(ID_STATUS, downloadStatus(j), R.drawable.msg_info, searchable = false))
        items.add(
            uButton(
                ID_START,
                if (running) "Duraklat" else if (j.status == Status.DONE) "Yeni medyayı indir" else "Başlat",
                if (running) R.drawable.msg_round_pause_m else R.drawable.msg_round_play_m,
                accent = !running, searchable = false,
            )
        )
        items.add(UItem.asShadow("En yeni medyadan geriye doğru indirir. Arka planda da sürer; durdurursan kaldığı yerden devam eder."))

        items.add(UItem.asHeader("İndirilecekler"))
        Kind.entries.forEachIndexed { i, k ->
            items.add(uCheck(ID_KIND_BASE + i, KIND_NAMES[k] ?: k.name, j.kinds.contains(k), searchable = false))
        }
        items.add(uButton(ID_DATE, "Tarih", R.drawable.msg_calendar2, value = dateText(j.fromDate), searchable = false))
        items.add(UItem.asShadow())
        items.add(uButton(ID_DELETE, "İndirmeyi sil", R.drawable.msg_delete, red = true, searchable = false))
        items.add(UItem.asShadow("Silmek yalnızca bu listeyi temizler; kaydedilmiş dosyalar telefonunda kalır."))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val j = job ?: return
        val editable = j.status != Status.RUNNING
        when {
            item.id == ID_START -> if (j.status == Status.RUNNING) center.pause(j) else center.start(j)
            item.id == ID_DELETE -> AlertDialog.Builder(parentActivity)
                .setTitle("İndirme silinsin mi?")
                .setMessage("Kaydedilmiş dosyalar silinmez.")
                .setPositiveButton("Sil") { _, _ -> center.remove(j); finishFragment() }
                .setNegativeButton("Vazgeç", null)
                .show()
            item.id == ID_DATE && editable -> AlertDialog.Builder(parentActivity)
                .setTitle("Tarih")
                .setItems(DATE_CHOICES.map { if (it == 0) "Hepsi" else "Son $it gün" }.toTypedArray<CharSequence>()) { _, which ->
                    val days = DATE_CHOICES[which]
                    j.fromDate = if (days == 0) 0 else (System.currentTimeMillis() / 1000 - days * 86400L).toInt()
                    center.resetProgress(j)
                }
                .show()
            item.id >= ID_KIND_BASE && editable -> {
                val kind = Kind.entries.getOrNull(item.id - ID_KIND_BASE) ?: return
                toggleBooleanSettingAndRefresh(item) { on ->
                    if (on) j.kinds.add(kind) else j.kinds.remove(kind)
                    center.pause(j)
                }
            }
            !editable -> AlertDialog.Builder(parentActivity)
                .setTitle("Önce duraklat")
                .setMessage("Ayarları değiştirmek için indirmeyi duraklat.")
                .setPositiveButton("Tamam", null)
                .show()
        }
    }

    private fun dateText(fromDate: Int): String {
        if (fromDate <= 0) return "Hepsi"
        val days = ((System.currentTimeMillis() / 1000 - fromDate) / 86400L).coerceAtLeast(0)
        return "Son $days gün"
    }
}
