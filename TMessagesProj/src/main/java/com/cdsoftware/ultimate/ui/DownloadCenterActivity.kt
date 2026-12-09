/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import com.cdsoftware.ultimate.config.downloadAutoRetry
import com.cdsoftware.ultimate.config.downloadMaxParallel
import com.cdsoftware.ultimate.config.downloadSkipDuplicates
import com.cdsoftware.ultimate.config.downloadTreeUri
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
        const val ID_PARALLEL = 2
        const val ID_RETRY = 3
        const val ID_SKIP_DUP = 4
        const val ID_FOLDER = 5
        const val ID_JOB_BASE = 1000
        const val REQ_TREE = 7311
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

        items.add(UItem.asHeader("İndirme ayarları"))
        items.add(uButton(ID_PARALLEL, "Aynı anda indirilecek dosya", R.drawable.msg_download, value = downloadMaxParallel.toString()))
        items.add(uButton(ID_RETRY, "Başarısız dosyayı yeniden dene", R.drawable.msg_retry, value = if (downloadAutoRetry == 0) "Kapalı" else "$downloadAutoRetry kez"))
        items.add(uCheck(ID_SKIP_DUP, "Daha önce kaydedilenleri atla", downloadSkipDuplicates, "İndirme yeniden başlatıldığında aynı dosya ikinci kez kaydedilmez"))
        items.add(uButton(ID_FOLDER, "Kayıt yeri", R.drawable.msg_folders, value = folderLabel()))
        items.add(UItem.asShadow("Kayıt yeri seçmezsen fotoğraf ve videolar Galeri'ye, dosyalar İndirilenler'e, müzikler Müzik klasörüne gider. Seçtiğin klasöre ise bütün türler kaydedilir."))
    }

    private fun folderLabel(): String {
        val uri = downloadTreeUri
        if (uri.isEmpty()) return "Galeri / İndirilenler"
        return try {
            DocumentsContract.getTreeDocumentId(Uri.parse(uri)).substringAfterLast(':').ifEmpty { "Seçilen klasör" }
        } catch (e: Exception) {
            "Seçilen klasör"
        }
    }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQ_TREE || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        try {
            parentActivity?.contentResolver?.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            downloadTreeUri = uri.toString()
        } catch (e: Exception) {
            downloadTreeUri = ""
        }
        if (fragmentView != null) listView.adapter.update(true)
    }

    private fun pickNumber(title: String, choices: IntArray, label: (Int) -> String, set: (Int) -> Unit) {
        AlertDialog.Builder(parentActivity)
            .setTitle(title)
            .setItems(choices.map(label).toTypedArray<CharSequence>()) { _, which ->
                set(choices[which])
                listView.adapter.update(true)
            }
            .show()
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            ID_PARALLEL -> {
                pickNumber("Aynı anda indirilecek dosya", intArrayOf(1, 2, 3, 4, 5, 6), { it.toString() }) { downloadMaxParallel = it }
                return
            }
            ID_RETRY -> {
                pickNumber("Yeniden deneme", intArrayOf(0, 1, 2, 3, 5), { if (it == 0) "Kapalı" else "$it kez" }) { downloadAutoRetry = it }
                return
            }
            ID_SKIP_DUP -> {
                toggleBooleanSettingAndRefresh(item) { downloadSkipDuplicates = it }
                return
            }
            ID_FOLDER -> {
                if (downloadTreeUri.isNotEmpty()) {
                    AlertDialog.Builder(parentActivity)
                        .setTitle("Kayıt yeri")
                        .setItems(arrayOf<CharSequence>("Başka klasör seç", "Galeri / İndirilenler'e dön")) { _, which ->
                            if (which == 0) openTreePicker() else {
                                downloadTreeUri = ""
                                listView.adapter.update(true)
                            }
                        }
                        .show()
                } else {
                    openTreePicker()
                }
                return
            }
        }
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

/** Opens the system folder picker for the download destination. */
private fun DownloadCenterActivity.openTreePicker() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    )
    try {
        startActivityForResult(intent, 7311)
    } catch (e: Exception) {
        AlertDialog.Builder(parentActivity).setTitle("Kayıt yeri").setMessage("Bu cihazda klasör seçici açılamadı.").setPositiveButton("Tamam", null).show()
    }
}

/** One download job: start / pause, kinds, date range, delete. */
class DownloadJobActivity(private val jobId: String) : BasePreferencesActivity(), NotificationCenter.NotificationCenterDelegate {

    private companion object {
        const val ID_STATUS = 1
        const val ID_START = 2
        const val ID_DATE = 3
        const val ID_DELETE = 4
        const val ID_FORGET = 5
        const val ID_LIMIT = 6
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
        items.add(uButton(ID_LIMIT, "Her türden kaç dosya", R.drawable.msg_download, value = countLabel(j.perKindLimit), searchable = false))
        items.add(UItem.asShadow())
        if (downloadSkipDuplicates) {
            items.add(uButton(ID_FORGET, "Kayıt geçmişini sıfırla", R.drawable.msg_reset, searchable = false))
            items.add(UItem.asShadow("Bu sohbetten daha önce kaydedilen dosyaların listesini unutur; sonraki indirmede hepsi yeniden kaydedilir."))
        }
        items.add(uButton(ID_DELETE, "İndirmeyi sil", R.drawable.msg_delete, red = true, searchable = false))
        items.add(UItem.asShadow("Silmek yalnızca bu listeyi temizler; kaydedilmiş dosyalar telefonunda kalır."))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val j = job ?: return
        val editable = j.status != Status.RUNNING
        when {
            item.id == ID_START -> if (j.status == Status.RUNNING) center.pause(j) else center.start(j)
            item.id == ID_FORGET && editable -> AlertDialog.Builder(parentActivity)
                .setTitle("Kayıt geçmişi sıfırlansın mı?")
                .setMessage("Sonraki indirmede bu sohbetin medyası baştan kaydedilir.")
                .setPositiveButton("Sıfırla") { _, _ -> center.forgetSaved(j); center.resetProgress(j) }
                .setNegativeButton("Vazgeç", null)
                .show()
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
            item.id == ID_LIMIT && editable -> AlertDialog.Builder(parentActivity)
                .setTitle("Her türden kaç dosya (en yeniler)")
                .setItems(COUNT_CHOICES.map { countLabel(it) }.toTypedArray<CharSequence>()) { _, which ->
                    j.perKindLimit = COUNT_CHOICES[which]
                    center.resetProgress(j)
                }
                .show()
            item.id >= ID_KIND_BASE && editable -> {
                val kind = Kind.entries.getOrNull(item.id - ID_KIND_BASE) ?: return
                toggleBooleanSettingAndRefresh(item) { on ->
                    if (on) {
                        j.kinds.add(kind)
                        j.cursors.remove(kind) // re-enabled kind is scanned again; saved files are skipped
                    } else {
                        j.kinds.remove(kind)
                    }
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
