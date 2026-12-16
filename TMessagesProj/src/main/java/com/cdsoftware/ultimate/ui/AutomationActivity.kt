/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.os.Bundle
import android.view.View
import com.cdsoftware.ultimate.extras.Automation
import com.cdsoftware.ultimate.extras.Automation.Action
import com.cdsoftware.ultimate.extras.Automation.Kind
import com.cdsoftware.ultimate.extras.Automation.Rule
import com.cdsoftware.ultimate.extras.Automation.Trigger
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.DialogsActivity

/** Otomasyon: list of rules with on/off switches. */
class AutomationActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_ADD = 1
        const val ID_RULE_BASE = 100
    }

    private var shown: List<Rule> = emptyList()

    override fun getTitle(): String = "Otomasyon"

    override fun onResume() {
        super.onResume()
        if (fragmentView != null) listView.adapter.update(true)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        shown = Automation.rules()
        items.add(uButton(ID_ADD, "Kural ekle", R.drawable.msg_add, accent = true, searchable = false))
        items.add(UItem.asShadow("Örnek: \"Fıkıh kanalına PDF gelirse → Kayıtlı Mesajlar'a ilet ve telefona indir\" ya da \"Her gün 02:00'de → bütün kanalları okundu yap\"."))
        if (shown.isNotEmpty()) {
            items.add(UItem.asHeader("Kurallar"))
            shown.forEachIndexed { i, r ->
                items.add(uCheck(ID_RULE_BASE + i, r.name, r.enabled, subtext = r.describe() + if (r.runs > 0) " · ${r.runs} kez çalıştı" else "", searchable = false))
            }
            items.add(UItem.asShadow("Dokun: aç/kapat · Uzun bas: düzenle veya sil. Kurallar Montegram açıkken ya da arka planda bağlıyken çalışır."))
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id == ID_ADD) {
            presentFragment(RuleEditActivity(null))
            return
        }
        val r = shown.getOrNull(item.id - ID_RULE_BASE) ?: return
        toggleBooleanSettingAndRefresh(item) { v ->
            r.enabled = v
            Automation.save(shown)
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        val r = shown.getOrNull(item.id - ID_RULE_BASE) ?: return false
        AlertDialog.Builder(parentActivity)
            .setTitle(r.name)
            .setItems(arrayOf<CharSequence>("Düzenle", "Sil")) { _, which ->
                if (which == 0) presentFragment(RuleEditActivity(r.id))
                else {
                    Automation.save(shown.filter { it.id != r.id })
                    listView.adapter.update(true)
                }
            }
            .show()
        return true
    }
}

/** Editing one rule: trigger, conditions and actions. */
class RuleEditActivity(private val ruleId: String?) : BasePreferencesActivity() {

    private companion object {
        const val ID_NAME = 1
        const val ID_TRIGGER = 2
        const val ID_SOURCES = 3
        const val ID_WORDS = 4
        const val ID_KIND = 5
        const val ID_TIME = 6
        const val ID_FORWARD_TO = 7
        const val ID_SAVE = 8
        const val ID_ACTION_BASE = 50
    }

    private lateinit var rule: Rule

    override fun onFragmentCreate(): Boolean {
        rule = Automation.rules().firstOrNull { it.id == ruleId }?.copy(
            sources = HashSet(Automation.rules().first { it.id == ruleId }.sources),
            actions = LinkedHashSet(Automation.rules().first { it.id == ruleId }.actions),
        ) ?: Rule(account = currentAccount)
        return super.onFragmentCreate()
    }

    override fun getTitle(): String = if (ruleId == null) "Yeni kural" else "Kuralı düzenle"

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(ID_NAME, "Kural adı", R.drawable.msg_edit, value = rule.name, searchable = false))
        items.add(UItem.asHeader("Eğer"))
        items.add(uButton(ID_TRIGGER, "Ne zaman", R.drawable.msg_recent,
            value = if (rule.trigger == Trigger.DAILY) "Her gün belli saatte" else "Yeni mesaj gelince", searchable = false))
        if (rule.trigger == Trigger.NEW_MESSAGE) {
            items.add(uButton(ID_SOURCES, "Hangi sohbetlerde", R.drawable.msg_groups,
                value = if (rule.sources.isEmpty()) "Hepsi" else "${rule.sources.size} sohbet", searchable = false))
            items.add(uButton(ID_KIND, "Mesaj türü", R.drawable.msg_media, value = rule.kind.label, searchable = false))
            items.add(uButton(ID_WORDS, "İçinde geçen kelimeler", R.drawable.msg_search,
                value = if (rule.words.isBlank()) "Şart yok" else rule.words.lines().size.toString() + " kelime", searchable = false))
        } else {
            items.add(uButton(ID_TIME, "Saat", R.drawable.msg_calendar2, value = "%02d:%02d".format(rule.hour, rule.minute), searchable = false))
        }
        items.add(UItem.asShadow())

        items.add(UItem.asHeader("O zaman"))
        val available = if (rule.trigger == Trigger.DAILY) listOf(Action.MARK_READ, Action.NOTIFY) else Action.values().toList()
        available.forEach { a ->
            val label = if (rule.trigger == Trigger.DAILY && a == Action.MARK_READ) "Bütün kanal ve grupları okundu yap" else a.label
            items.add(uCheck(ID_ACTION_BASE + a.ordinal, label, a in rule.actions, searchable = false))
        }
        if (rule.trigger == Trigger.NEW_MESSAGE && Action.FORWARD in rule.actions) {
            items.add(uButton(ID_FORWARD_TO, "İletilecek sohbet", R.drawable.msg_forward,
                value = if (rule.forwardTo == 0L) "Seç" else Automation.dialogTitle(currentAccount, rule.forwardTo), searchable = false))
        }
        items.add(UItem.asShadow("İçerik kaydetmesi kısıtlı (korumalı) sohbetlerden iletme yapılamaz; Telegram buna izin vermez."))
        items.add(uButton(ID_SAVE, "Kaydet", R.drawable.msg_select, accent = true, searchable = false))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when {
            item.id == ID_NAME -> TextPrompt.show(this, "Kural adı", rule.name, "Fıkıh PDF'leri", multiline = false) {
                if (it.isNotBlank()) rule.name = it
                listView.adapter.update(true)
            }
            item.id == ID_TRIGGER -> AlertDialog.Builder(parentActivity)
                .setTitle("Ne zaman")
                .setItems(arrayOf<CharSequence>("Yeni mesaj gelince", "Her gün belli saatte")) { _, w ->
                    rule.trigger = if (w == 0) Trigger.NEW_MESSAGE else Trigger.DAILY
                    if (rule.trigger == Trigger.DAILY) rule.actions.retainAll(setOf(Action.MARK_READ, Action.NOTIFY))
                    listView.adapter.update(true)
                }.show()
            item.id == ID_SOURCES -> AlertDialog.Builder(parentActivity)
                .setTitle("Hangi sohbetlerde")
                .setItems(arrayOf<CharSequence>("Sohbet ekle", "Hepsi (seçimi temizle)") + rule.sources.map { "✕ " + Automation.dialogTitle(currentAccount, it) }) { _, w ->
                    when (w) {
                        0 -> pickDialog { rule.sources.add(it) }
                        1 -> rule.sources.clear()
                        else -> rule.sources.remove(rule.sources.toList()[w - 2])
                    }
                    listView.adapter.update(true)
                }.show()
            item.id == ID_KIND -> AlertDialog.Builder(parentActivity)
                .setTitle("Mesaj türü")
                .setItems(Kind.values().map { it.label }.toTypedArray<CharSequence>()) { _, w ->
                    rule.kind = Kind.values()[w]
                    listView.adapter.update(true)
                }.show()
            item.id == ID_WORDS -> TextPrompt.show(this, "İçinde geçen kelimeler", rule.words, "Her satıra bir kelime\nre:düzenli ifade") {
                rule.words = it
                listView.adapter.update(true)
            }
            item.id == ID_TIME -> TextPrompt.show(this, "Saat (SS:DD)", "%02d:%02d".format(rule.hour, rule.minute), "02:00", multiline = false) { v ->
                val parts = v.split(":", ".")
                val h = parts.getOrNull(0)?.trim()?.toIntOrNull()
                val m = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                if (h != null && h in 0..23 && m in 0..59) {
                    rule.hour = h; rule.minute = m
                }
                listView.adapter.update(true)
            }
            item.id == ID_FORWARD_TO -> pickDialog { rule.forwardTo = it; listView.adapter.update(true) }
            item.id >= ID_ACTION_BASE -> {
                val a = Action.values().getOrNull(item.id - ID_ACTION_BASE) ?: return
                if (a in rule.actions) rule.actions.remove(a) else rule.actions.add(a)
                listView.adapter.update(true)
                if (a == Action.FORWARD && a in rule.actions && rule.forwardTo == 0L) pickDialog { rule.forwardTo = it; listView.adapter.update(true) }
            }
            item.id == ID_SAVE -> {
                if (rule.actions.isEmpty()) {
                    AlertDialog.Builder(parentActivity).setTitle("Eylem seç").setMessage("Kural bir şey yapsın diye en az bir eylem işaretle.")
                        .setPositiveButton("Tamam", null).show()
                    return
                }
                rule.account = currentAccount
                val list = Automation.rules().toMutableList()
                val i = list.indexOfFirst { it.id == rule.id }
                if (i >= 0) list[i] = rule else list.add(rule)
                Automation.save(list)
                finishFragment()
            }
        }
    }

    private fun pickDialog(done: (Long) -> Unit) {
        val args = Bundle().apply {
            putBoolean("onlySelect", true)
            putBoolean("checkCanWrite", false)
            putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_DEFAULT)
        }
        val picker = DialogsActivity(args)
        picker.setDelegate { fragment, dids, _, _, _, _, _, _ ->
            val id = dids.firstOrNull()?.dialogId ?: return@setDelegate true
            fragment.finishFragment()
            done(id)
            listView.adapter.update(true)
            true
        }
        presentFragment(picker)
    }
}
