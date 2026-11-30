/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import com.cdsoftware.ultimate.config.blockWatch
import com.cdsoftware.ultimate.contacts.BlockGuess.Verdict
import com.cdsoftware.ultimate.contacts.BlockWatch
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.UserObject
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.ProfileActivity

/** "Beni engelleyenler": people who show the signs of having blocked you. */
class BlockWatchActivity : BasePreferencesActivity(), NotificationCenter.NotificationCenterDelegate {

    private companion object {
        const val ID_ENABLED = 1
        const val ID_SCAN = 2
        const val ID_USER_BASE = 1000
    }

    private var shown: List<BlockWatch.Entry> = emptyList()

    override fun getTitle(): String = "Beni engelleyenler"

    override fun onFragmentCreate(): Boolean {
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.ultimateTransferChanged)
        return super.onFragmentCreate()
    }

    override fun onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.ultimateTransferChanged)
        BlockWatch.markOpened(currentAccount)
        super.onFragmentDestroy()
    }

    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        if (id == NotificationCenter.ultimateTransferChanged && fragmentView != null) listView.adapter.update(true)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uCheck(ID_ENABLED, "Otomatik takip", blockWatch, subtext = "Günde iki kez kişilerini arka planda kontrol eder"))
        val last = BlockWatch.lastScan(currentAccount)
        val scanText = when {
            BlockWatch.isScanning() -> "Taranıyor…"
            last == 0L -> "Henüz taranmadı"
            else -> "Son tarama: " + DateUtils.getRelativeTimeSpanString(last)
        }
        items.add(uButton(ID_SCAN, "Şimdi tara", R.drawable.msg_retry, subtext = scanText, accent = true, searchable = false))
        items.add(
            UItem.asShadow(
                "Telegram engellendiğini kimseye kesin olarak söylemez. Montengram şu işaretlere bakar: kişinin son görülmesi " +
                    "\"uzun zaman önce\" olur ve profil fotoğrafı kaybolur. Önceden görebildiğin biri birden böyle olursa " +
                    "\"Büyük ihtimalle engelledi\" yazar. Hiç kullanılmayan eski hesaplar da benzer görünebilir."
            )
        )

        shown = BlockWatch.results(currentAccount)
        val likely = shown.filter { it.verdict == Verdict.LIKELY }
        val possible = shown.filter { it.verdict == Verdict.POSSIBLE }
        if (likely.isNotEmpty()) {
            items.add(UItem.asHeader("Büyük ihtimalle engelledi (${likely.size})"))
            likely.forEach { items.add(userRow(it)) }
            items.add(UItem.asShadow())
        }
        if (possible.isNotEmpty()) {
            items.add(UItem.asHeader("Engellemiş olabilir (${possible.size})"))
            possible.forEach { items.add(userRow(it)) }
            items.add(UItem.asShadow("Bunları daha önce görünür hâlde görmedik; engel ya da kullanılmayan hesap olabilir."))
        }
        if (shown.isEmpty() && last != 0L && !BlockWatch.isScanning()) {
            items.add(UItem.asShadow("Şu an kimsede engelleme işareti yok."))
        }
    }

    private fun userRow(e: BlockWatch.Entry): UItem {
        val user = messagesController.getUser(e.userId)
        val name = user?.let { UserObject.getUserName(it) } ?: "Kişi ${e.userId}"
        val sub = buildString {
            user?.username?.let { append("@").append(it).append(" · ") }
            append(if (e.since > 0) "fark edildi: " + DateUtils.getRelativeTimeSpanString(e.since) else "")
        }
        return uButton(ID_USER_BASE + shown.indexOf(e), name, R.drawable.msg_block, subtext = sub, searchable = false)
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            ID_ENABLED -> toggleBooleanSettingAndRefresh(item) { blockWatch = it }
            ID_SCAN -> {
                BlockWatch.scan(currentAccount)
                listView.adapter.update(true)
            }
            else -> {
                val e = shown.getOrNull(item.id - ID_USER_BASE) ?: return
                presentFragment(ProfileActivity(Bundle().apply { putLong("user_id", e.userId) }))
            }
        }
    }
}
