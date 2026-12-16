/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.os.Bundle
import android.view.View
import com.cdsoftware.ultimate.extras.Automation
import com.cdsoftware.ultimate.extras.BookExport
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MediaController
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.DialogsActivity
import java.io.File

/** Kanaldan kitap: pick a chat, choose options, get a PDF and/or EPUB in Downloads. */
class BookExportActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_SOURCE = 1
        const val ID_TITLE = 2
        const val ID_PHOTOS = 3
        const val ID_COUNT = 4
        const val ID_PDF = 5
        const val ID_EPUB = 6
        const val ID_START = 7
    }

    private var dialogId = 0L
    private var title = ""
    private var photos = true
    private var count = 0
    private var pdf = true
    private var epub = true
    private var running: BookExport? = null
    private var status = ""

    override fun getTitle(): String = "Kanaldan kitap"

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(ID_SOURCE, "Kaynak sohbet", R.drawable.msg_channel,
            value = if (dialogId == 0L) "Seç" else Automation.dialogTitle(currentAccount, dialogId), searchable = false))
        items.add(uButton(ID_TITLE, "Kitap adı", R.drawable.msg_edit, value = title.ifBlank { "—" }, searchable = false))
        items.add(uButton(ID_COUNT, "Kaç gönderi", R.drawable.msg_list, value = if (count <= 0) "Tamamı" else "Son $count", searchable = false))
        items.add(uCheck(ID_PHOTOS, "Fotoğrafları da koy", photos, searchable = false))
        items.add(uCheck(ID_PDF, "PDF (A5, sayfa numaralı)", pdf, searchable = false))
        items.add(uCheck(ID_EPUB, "EPUB (tıklanabilir içindekiler)", epub, searchable = false))
        items.add(UItem.asShadow("Her gönderi bir bölüm olur; ilk satırı başlık olur. Gönderiler eskiden yeniye sıralanır. Kitap İndirilenler klasörüne kaydedilir. Fotoğraf indirme, Wi-Fi ve mobil veri sınırı ayarlarına uyar."))
        items.add(uButton(ID_START, if (running != null) "İptal et" else "Kitabı hazırla",
            if (running != null) R.drawable.msg_cancel else R.drawable.msg_download,
            accent = running == null, red = running != null, searchable = false))
        if (status.isNotEmpty()) items.add(UItem.asShadow(status))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (running != null && item.id != ID_START) return
        when (item.id) {
            ID_SOURCE -> pickChat()
            ID_TITLE -> TextPrompt.show(this, "Kitap adı", title, "Kitap adı", multiline = false) {
                title = it.trim(); refresh()
            }
            ID_COUNT -> {
                val labels = COUNT_CHOICES.map { if (it <= 0) "Tamamı" else "Son $it gönderi" }.toTypedArray()
                AlertDialog.Builder(parentActivity)
                    .setTitle("Kaç gönderi")
                    .setItems(labels) { _, which -> count = COUNT_CHOICES[which]; refresh() }
                    .show()
            }
            ID_PHOTOS -> { photos = !photos; refresh() }
            ID_PDF -> { pdf = !pdf; refresh() }
            ID_EPUB -> { epub = !epub; refresh() }
            ID_START -> if (running != null) {
                running?.cancelled = true
            } else {
                start()
            }
        }
    }

    private fun refresh() { if (fragmentView != null) listView.adapter.update(true) }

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
            dialogId = did
            if (title.isBlank()) title = Automation.dialogTitle(currentAccount, did)
            refresh()
            true
        }
        presentFragment(picker)
    }

    private fun start() {
        if (dialogId == 0L) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, "Önce kaynak sohbeti seç").show(); return
        }
        if (!pdf && !epub) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, "PDF ya da EPUB'dan en az birini seç").show(); return
        }
        val name = title.ifBlank { Automation.dialogTitle(currentAccount, dialogId) }
        status = "Başlıyor…"
        running = BookExport(currentAccount, dialogId, name, photos, count, pdf, epub, object : BookExport.Progress {
            override fun update(text: String) = AndroidUtilities.runOnUIThread {
                status = text; refresh()
            }

            override fun done(files: List<File>, error: String?) = AndroidUtilities.runOnUIThread {
                running = null
                if (error != null) {
                    status = "Hata: $error"; refresh(); return@runOnUIThread
                }
                val ctx = parentActivity ?: return@runOnUIThread
                files.forEach { f ->
                    val mime = if (f.name.endsWith(".pdf")) "application/pdf" else "application/epub+zip"
                    MediaController.saveFile(f.absolutePath, ctx, 2, f.name, mime)
                }
                status = "Hazır: " + files.joinToString(", ") { it.name } + " — İndirilenler klasörüne kaydedildi."
                refresh()
                BulletinFactory.of(this@BookExportActivity).createSimpleBulletin(R.raw.done, "Kitap İndirilenler'e kaydedildi").show()
            }
        }).also { it.start() }
        refresh()
    }

    override fun onFragmentDestroy() {
        running?.cancelled = true
        super.onFragmentDestroy()
    }
}
