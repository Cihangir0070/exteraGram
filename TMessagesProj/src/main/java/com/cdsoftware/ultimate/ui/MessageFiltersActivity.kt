/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.cdsoftware.ultimate.config.filterBlockedUsers
import com.cdsoftware.ultimate.config.filterInPrivate
import com.cdsoftware.ultimate.config.filterWords
import com.cdsoftware.ultimate.config.regexFiltersEnabled
import com.cdsoftware.ultimate.filters.MessageFilter
import com.cdsoftware.ultimate.filters.WordFilter
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter

/** Mesaj filtreleri: hide messages by words / regex, and group messages from people you blocked. */
class MessageFiltersActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_ENABLED = 1
        const val ID_WORDS = 2
        const val ID_BLOCKED = 3
        const val ID_PRIVATE = 4
    }

    override fun getTitle(): String = "Mesaj filtreleri"

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uCheck(ID_ENABLED, "Filtreleri kullan", regexFiltersEnabled, subtext = "Eşleşen mesajlar sohbette gösterilmez"))
        items.add(UItem.asShadow())
        if (!regexFiltersEnabled) return

        val count = WordFilter.parse(filterWords).size()
        items.add(UItem.asHeader("Kurallar"))
        items.add(
            uButton(
                ID_WORDS, "Gizlenecek kelimeler", R.drawable.msg_edit,
                value = if (count > 0) "$count kural" else "Yok",
                searchable = false,
            )
        )
        items.add(uCheck(ID_BLOCKED, "Engellediklerimin grup mesajlarını gizle", filterBlockedUsers))
        items.add(uCheck(ID_PRIVATE, "Özel sohbetlerde de uygula", filterInPrivate))
        items.add(
            UItem.asShadow(
                "Her satıra bir kelime yaz; büyük-küçük harf fark etmez. Gelişmiş kullanım için satırı \"re:\" ile " +
                    "başlatıp düzenli ifade yazabilirsin. Kendi mesajların hiçbir zaman gizlenmez. Mesajlar silinmez, " +
                    "yalnızca bu telefonda görünmez; filtreyi kapatınca geri gelir. Değişiklik sohbeti yeniden açınca uygulanır."
            )
        )
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            ID_ENABLED -> {
                regexFiltersEnabled = !regexFiltersEnabled
                MessageFilter.invalidate()
                listView.adapter.update(true)
            }
            ID_BLOCKED -> toggleBooleanSettingAndRefresh(item) { filterBlockedUsers = it }
            ID_PRIVATE -> toggleBooleanSettingAndRefresh(item) { filterInPrivate = it }
            ID_WORDS -> editWords()
        }
    }

    private fun editWords() {
        val activity = parentActivity ?: return
        val editText = EditTextBoldCursor(activity).apply {
            lineYFix = true
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            setText(filterWords)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourceProvider))
            setHintColor(Theme.getColor(Theme.key_dialogTextHint, resourceProvider))
            setHintText("reklam\nindirim kodu\nre:bit\\.ly/\\S+")
            gravity = Gravity.TOP or Gravity.START
            minLines = 5
            maxLines = 12
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setCursorColor(Theme.getColor(Theme.key_dialogInputFieldActivated, resourceProvider))
            setLineColors(
                Theme.getColor(Theme.key_dialogInputField, resourceProvider),
                Theme.getColor(Theme.key_dialogInputFieldActivated, resourceProvider),
                Theme.getColor(Theme.key_text_RedRegular, resourceProvider)
            )
            background = null
            setPadding(0, AndroidUtilities.dp(6f), 0, AndroidUtilities.dp(6f))
            setSelection(text?.length ?: 0)
        }
        val container = FrameLayout(activity)
        container.addView(
            editText,
            LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT.toFloat(), Gravity.TOP or Gravity.START, 24f, 12f, 24f, 0f)
        )
        AlertDialog.Builder(activity)
            .setTitle("Gizlenecek kelimeler")
            .setView(container)
            .setPositiveButton("Kaydet") { _, _ ->
                val value = editText.text?.toString().orEmpty().trim()
                filterWords = value
                MessageFilter.invalidate()
                listView.adapter.update(true)
                val bad = WordFilter.parse(value).invalidPatterns()
                if (bad.isNotEmpty()) {
                    BulletinFactory.of(this).createSimpleBulletin(R.raw.error, "Hatalı ifade yok sayıldı: ${bad.first()}").show()
                }
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }
}
