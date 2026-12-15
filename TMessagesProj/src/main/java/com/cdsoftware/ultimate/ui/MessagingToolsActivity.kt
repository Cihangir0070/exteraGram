/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.view.View
import com.cdsoftware.ultimate.config.awayEnabled
import com.cdsoftware.ultimate.config.awayIntervalHours
import com.cdsoftware.ultimate.config.awayOnlyContacts
import com.cdsoftware.ultimate.config.awayText
import com.cdsoftware.ultimate.config.keywordAlertWords
import com.cdsoftware.ultimate.config.keywordAlertsEnabled
import com.cdsoftware.ultimate.config.keywordAlertsInMuted
import com.cdsoftware.ultimate.extras.IncomingWatcher
import com.cdsoftware.ultimate.extras.Templates
import com.cdsoftware.ultimate.filters.WordFilter
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter

/** Kelime uyarıları, Uzaktayım modu and Mesaj şablonları on one screen. */
class MessagingToolsActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_KW_ON = 1
        const val ID_KW_WORDS = 2
        const val ID_KW_MUTED = 3
        const val ID_AWAY_ON = 10
        const val ID_AWAY_TEXT = 11
        const val ID_AWAY_CONTACTS = 12
        const val ID_AWAY_HOURS = 13
        const val ID_TPL_ADD = 20
        const val ID_TPL_BASE = 100
        val HOUR_CHOICES = intArrayOf(1, 3, 6, 12, 24)
    }

    override fun getTitle(): String = "Mesaj araçları"

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        // --- Kelime uyarıları
        items.add(UItem.asHeader("Kelime uyarıları"))
        items.add(uCheck(ID_KW_ON, "Kelime uyarıları", keywordAlertsEnabled,
            subtext = "İzlediğin kelimeler herhangi bir sohbette geçince ayrı bildirim gelir"))
        if (keywordAlertsEnabled) {
            val n = WordFilter.parse(keywordAlertWords).size()
            items.add(uButton(ID_KW_WORDS, "İzlenen kelimeler", R.drawable.msg_edit, value = if (n > 0) "$n kelime" else "Yok", searchable = false))
            items.add(uCheck(ID_KW_MUTED, "Sessizdeki sohbetlerde de uyar", keywordAlertsInMuted))
        }
        items.add(UItem.asShadow("Her satıra bir kelime yaz. Büyük-küçük harf fark etmez; gelişmiş kullanım için satırı \"re:\" ile başlatıp düzenli ifade yazabilirsin. Bildirime dokununca sohbet açılır."))

        // --- Uzaktayım
        items.add(UItem.asHeader("Uzaktayım modu"))
        items.add(uCheck(ID_AWAY_ON, "Otomatik yanıt", awayEnabled,
            subtext = "Özel mesaj atanlara aşağıdaki yazı kendiliğinden gönderilir"))
        if (awayEnabled) {
            items.add(uButton(ID_AWAY_TEXT, "Yanıt metni", R.drawable.msg_edit, subtext = awayText.ifBlank { "(boş)" }, searchable = false))
            items.add(uCheck(ID_AWAY_CONTACTS, "Sadece kişilerime yanıt ver", awayOnlyContacts))
            items.add(uButton(ID_AWAY_HOURS, "Aynı kişiye tekrar yanıt", R.drawable.msg_recent, value = "${awayIntervalHours} saatte bir", searchable = false))
        }
        items.add(UItem.asShadow("Botlara, gruplara, kanallara ve kendine yanıt gitmez. Bir kişiye seçtiğin süre içinde yalnızca bir kez gönderilir."))

        // --- Şablonlar
        items.add(UItem.asHeader("Mesaj şablonları"))
        Templates.list().forEachIndexed { i, t ->
            items.add(uButton(ID_TPL_BASE + i, t.replace('\n', ' ').let { if (it.length > 70) it.take(67) + "…" else it }, searchable = false))
        }
        items.add(uButton(ID_TPL_ADD, "Şablon ekle", R.drawable.msg_add, accent = true, searchable = false))
        items.add(UItem.asShadow("Sohbette boş mesaj kutusuna \"//\" yaz ya da gönder tuşuna uzun basıp \"Şablonlar\"ı seç. Bir şablona dokunarak düzenleyebilir, uzun basarak silebilirsin."))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when {
            item.id == ID_KW_ON -> { keywordAlertsEnabled = !keywordAlertsEnabled; listView.adapter.update(true) }
            item.id == ID_KW_MUTED -> toggleBooleanSettingAndRefresh(item) { keywordAlertsInMuted = it }
            item.id == ID_KW_WORDS -> TextPrompt.show(this, "İzlenen kelimeler", keywordAlertWords, "acil\nsınav sonucu\nre:\\bkampanya\\b") { v ->
                keywordAlertWords = v
                listView.adapter.update(true)
                val bad = WordFilter.parse(v).invalidPatterns()
                if (bad.isNotEmpty()) BulletinFactory.of(this).createSimpleBulletin(R.raw.error, "Hatalı ifade yok sayıldı: ${bad.first()}").show()
            }
            item.id == ID_AWAY_ON -> {
                awayEnabled = !awayEnabled
                if (awayEnabled) IncomingWatcher.resetAwayMemory() // everyone may get the reply again
                listView.adapter.update(true)
            }
            item.id == ID_AWAY_TEXT -> TextPrompt.show(this, "Yanıt metni", awayText, "Şu an müsait değilim…") { v ->
                if (v.isNotBlank()) awayText = v
                listView.adapter.update(true)
            }
            item.id == ID_AWAY_CONTACTS -> toggleBooleanSettingAndRefresh(item) { awayOnlyContacts = it }
            item.id == ID_AWAY_HOURS -> AlertDialog.Builder(parentActivity)
                .setTitle("Aynı kişiye tekrar yanıt")
                .setItems(HOUR_CHOICES.map { "$it saatte bir" }.toTypedArray<CharSequence>()) { _, which ->
                    awayIntervalHours = HOUR_CHOICES[which]
                    listView.adapter.update(true)
                }
                .show()
            item.id == ID_TPL_ADD -> TextPrompt.show(this, "Yeni şablon", "", "Merhaba, mesajın için teşekkürler…") { v ->
                if (v.isNotBlank()) Templates.save(Templates.list() + v)
                listView.adapter.update(true)
            }
            item.id >= ID_TPL_BASE -> {
                val i = item.id - ID_TPL_BASE
                val list = Templates.list()
                val current = list.getOrNull(i) ?: return
                TextPrompt.show(this, "Şablonu düzenle", current, "") { v ->
                    val updated = list.toMutableList()
                    if (v.isBlank()) updated.removeAt(i) else updated[i] = v
                    Templates.save(updated)
                    listView.adapter.update(true)
                }
            }
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        if (item.id < ID_TPL_BASE) return false
        val i = item.id - ID_TPL_BASE
        AlertDialog.Builder(parentActivity)
            .setTitle("Şablon silinsin mi?")
            .setPositiveButton("Sil") { _, _ ->
                Templates.save(Templates.list().toMutableList().also { if (i in it.indices) it.removeAt(i) })
                listView.adapter.update(true)
            }
            .setNegativeButton("Vazgeç", null)
            .show()
        return true
    }
}
