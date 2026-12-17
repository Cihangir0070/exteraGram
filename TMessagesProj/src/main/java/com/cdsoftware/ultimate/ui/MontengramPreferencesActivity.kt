/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.view.View
import com.cdsoftware.ultimate.config.autoTranslateIncoming
import com.cdsoftware.ultimate.config.cleanTrackingParams
import com.cdsoftware.ultimate.config.keepSelfDestructMedia
import com.cdsoftware.ultimate.config.selfDestructToGallery
import com.cdsoftware.ultimate.config.selfDestructOnArrival
import com.cdsoftware.ultimate.config.netWifiOnly
import com.cdsoftware.ultimate.config.mobileDailyLimitMb
import com.cdsoftware.ultimate.net.NetGuard
import com.cdsoftware.ultimate.config.noAds
import com.cdsoftware.ultimate.config.replyInTheirLanguage
import com.cdsoftware.ultimate.config.unlockProtectedContent
import com.cdsoftware.ultimate.translate.AutoTranslate
import com.cdsoftware.ultimate.config.ghostHideOnline
import com.cdsoftware.ultimate.config.ghostHideRead
import com.cdsoftware.ultimate.config.ghostHideRecording
import com.cdsoftware.ultimate.config.ghostHideStories
import com.cdsoftware.ultimate.config.ghostHideTyping
import com.cdsoftware.ultimate.config.ghostMarkReadAfterSend
import com.cdsoftware.ultimate.config.ghostOfflineAfterSend
import com.cdsoftware.ultimate.config.invalidateGhostPolicy
import com.cdsoftware.ultimate.config.isGhostModeOn
import com.cdsoftware.ultimate.config.saveDeletedMessages
import com.cdsoftware.ultimate.config.saveEditedMessages
import com.cdsoftware.ultimate.config.saveHistoryForBots
import com.cdsoftware.ultimate.history.UltimateHistory
import org.telegram.ui.ActionBar.AlertDialog
import com.cdsoftware.ultimate.config.switchGhostProfile
import com.cdsoftware.ultimate.update.UltimateUpdater
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.BuildConfig
import org.telegram.messenger.R
import org.telegram.messenger.browser.Browser
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter

/**
 * Montegram's own settings: Ghost Mode, kept deleted messages, link cleaning,
 * updates and the license notice required by exteraGram's additional terms.
 * Turkish text is inline for now; it moves to strings.xml with translations later.
 */
class MontengramPreferencesActivity : BasePreferencesActivity() {

    private enum class Item {
        GHOST_MODE,
        GHOST_READ,
        GHOST_ONLINE,
        GHOST_TYPING,
        GHOST_RECORDING,
        GHOST_STORIES,
        SAVE_DELETED,
        CLEAN_LINKS,
        CHECK_UPDATE,
        SOURCE_CODE,
        BASED_ON_EXTERA,
        TRANSFER,
        GHOST_RULES,
        SAVE_EDITED,
        DOWNLOADS,
        BLOCK_WATCH,
        FILTERS,
        SAVE_BOTS,
        GHOST_READ_AFTER_SEND,
        GHOST_OFFLINE_AFTER_SEND,
        NO_ADS,
        KEEP_SELF_DESTRUCT,
        UNLOCK_PROTECTED,
        AUTO_TRANSLATE,
        REPLY_IN_THEIR_LANGUAGE,
        SELF_DESTRUCT_GALLERY,
        MESSAGING_TOOLS,
        BOOKMARKS,
        AUTOMATION,
        CHAT_LOCK,
        BOOK_EXPORT,
        FOLLOW_LIST,
        CHANNEL_CLEANUP,
        SELF_DESTRUCT_ARRIVAL,
        NET_WIFI_ONLY,
        NET_MOBILE_LIMIT
    }

    override fun getTitle(): String = "Montegram"

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader("Gizlilik"))
        items.add(
            uCheck(
                Item.GHOST_MODE, "Ghost Mode", isGhostModeOn,
                subtext = "Açıkken aşağıda seçtiklerin karşı tarafa gönderilmez",
                icon = R.drawable.msg_secret,
            )
        )
        if (isGhostModeOn) {
            items.add(uCheck(Item.GHOST_READ, "Okundu bilgisini gizle", ghostHideRead))
            items.add(uCheck(Item.GHOST_ONLINE, "Çevrimiçi görünme", ghostHideOnline))
            items.add(uCheck(Item.GHOST_TYPING, "\"Yazıyor\" gösterme", ghostHideTyping))
            items.add(uCheck(Item.GHOST_RECORDING, "Ses kaydı ve dosya yükleme göstergesini gizle", ghostHideRecording))
            items.add(uCheck(Item.GHOST_STORIES, "Hikâye görüntülemeyi gizle", ghostHideStories))
            items.add(uCheck(Item.GHOST_READ_AFTER_SEND, "Yanıt verince okundu işaretle", ghostMarkReadAfterSend, "Bir sohbete mesaj gönderdiğinde o sohbet karşı tarafta okundu görünür"))
            items.add(uCheck(Item.GHOST_OFFLINE_AFTER_SEND, "Gönderince çevrimdışı ol", ghostOfflineAfterSend, "Mesajdan hemen sonra çevrimdışı durumu gönderilir"))
        }
        items.add(uButton(Item.GHOST_RULES, "Kişiye özel kurallar", R.drawable.msg_contacts, subtext = "Belirli sohbetlerde farklı davran"))
        val newBlocks = com.cdsoftware.ultimate.contacts.BlockWatch.unseenLikely(currentAccount)
        items.add(
            uButton(
                Item.BLOCK_WATCH, "Beni engelleyenler", R.drawable.msg_block,
                value = if (newBlocks > 0) "$newBlocks yeni" else null,
                subtext = "Seni engellemiş olabilecek kişileri gösterir",
            )
        )
        items.add(
            UItem.asShadow(
                "Okundu bilgisi gizliyken mesajlar senin telefonunda okunmuş görünür, karşı tarafta okunmamış kalır. " +
                    "Çevrimiçi gizliyken Telegram bazen mesaj gönderdiğinde seni kısa süre çevrimiçi gösterebilir."
            )
        )

        items.add(UItem.asHeader("Mesajlar"))
        items.add(
            uCheck(
                Item.SAVE_DELETED, "Silinen mesajları sakla", saveDeletedMessages,
                subtext = "Karşı taraf sildiğinde mesaj sende kalır, yanında 🧹 görünür",
                icon = R.drawable.msg_delete,
            )
        )
        items.add(
            uCheck(
                Item.SAVE_EDITED, "Düzenlenen mesajların eski hâlini sakla", saveEditedMessages,
                subtext = "Mesaja uzun bas → Düzenleme geçmişi",
                icon = R.drawable.msg_edit,
            )
        )
        if (saveDeletedMessages) {
            items.add(uCheck(Item.SAVE_BOTS, "Botlarla sohbetlerde de sakla", saveHistoryForBots, icon = R.drawable.msg_bots))
        }
        items.add(
            uButton(
                Item.FILTERS, "Mesaj filtreleri", R.drawable.msg_archive_hide,
                value = if (com.cdsoftware.ultimate.config.regexFiltersEnabled) "Açık" else "Kapalı",
                subtext = "Belirli kelimeleri içeren mesajları gizle",
            )
        )
        items.add(UItem.asShadow("Yalnızca telefonuna daha önce yüklenmiş mesajlar saklanabilir."))

        items.add(UItem.asHeader("Medya ve içerik"))
        items.add(
            uCheck(
                Item.KEEP_SELF_DESTRUCT, "Tek seferlik ve süreli medyayı kaydet", keepSelfDestructMedia,
                subtext = "Açtığın anda Kayıtlı Mesajlar'a kaydedilir (gönderen ve tarihle), ekran görüntüsü de alınabilir",
                icon = R.drawable.msg_gallery,
            )
        )
        if (keepSelfDestructMedia) {
            items.add(uCheck(Item.SELF_DESTRUCT_ARRIVAL, "Açmadan kaydet (geldiği anda)", selfDestructOnArrival,
                "Gelir gelmez Kayıtlı Mesajlar'a gider; açmadığın için karşı tarafa \"açıldı\" bilgisi gitmez"))
            items.add(uCheck(Item.SELF_DESTRUCT_GALLERY, "Galeriye de kaydet", selfDestructToGallery))
        }
        items.add(
            uCheck(
                Item.UNLOCK_PROTECTED, "Korumalı içeriği aç", unlockProtectedContent,
                subtext = "Kaydetme ve kopyalama kapalı kanal, grup, mesaj ve hikâyeleri kaydet",
                icon = R.drawable.msg_saved,
            )
        )
        items.add(
            UItem.asShadow(
                "Gizli sohbetlerdeki süreli medya şifreli saklandığı için kopyalanamaz. Korumalı mesajları iletmeyi " +
                    "Telegram sunucusu reddeder; kaydetme, kopyalama ve ekran görüntüsü çalışır. Korumalı içerik ayarı, " +
                    "sohbet yeniden yüklenince ya da uygulama yeniden açılınca tam olarak uygulanır."
            )
        )

        items.add(UItem.asHeader("Çeviri"))
        items.add(
            uCheck(
                Item.AUTO_TRANSLATE, "Gerçek zamanlı çeviri", autoTranslateIncoming,
                subtext = "Başka dilde yazılan sohbetler mesaj geldikçe otomatik çevrilir",
                icon = R.drawable.msg_translate,
            )
        )
        if (autoTranslateIncoming) {
            items.add(
                uCheck(
                    Item.REPLY_IN_THEIR_LANGUAGE, "Yanıtı karşı tarafın dilinde gönder", replyInTheirLanguage,
                    "Gönder tuşuna uzun bas → Çevir: yazdığın, sohbetin diline çevrilir",
                )
            )
        }
        items.add(
            UItem.asShadow(
                "Google, Yandex veya Microsoft çevirisi kullanılır; Premium gerekmez. Bir sohbette çeviriyi istemezsen " +
                    "üstteki çeviri çubuğundan \"Orijinali göster\" de, o sohbet bir daha çevrilmez."
            )
        )

        items.add(UItem.asHeader("Reklamlar"))
        items.add(
            uCheck(
                Item.NO_ADS, "Sıfır reklam", noAds,
                subtext = "Kanal sponsorlu mesajları, video reklamları, aramadaki sponsorlu sonuçlar ve proxy sponsor kanalı gösterilmez",
                icon = R.drawable.msg_block,
            )
        )
        items.add(UItem.asShadow())

        items.add(UItem.asHeader("Araçlar"))
        items.add(
            uButton(
                Item.TRANSFER, "Kanal Aktarma", R.drawable.msg_forward,
                subtext = "Bir kanaldaki mesajları başka bir kanala toplu aktar",
            )
        )
        items.add(
            uButton(
                Item.DOWNLOADS, "İndirme Merkezi", R.drawable.msg_download,
                subtext = "Bir sohbetin fotoğraf, video ve dosyalarını toplu indir",
            )
        )
        items.add(
            uButton(
                Item.MESSAGING_TOOLS, "Mesaj araçları", R.drawable.msg_message,
                subtext = "Kelime uyarıları, uzaktayım modu, mesaj şablonları",
            )
        )
        items.add(
            uButton(
                Item.BOOKMARKS, "Yer imleri", R.drawable.msg_fave,
                subtext = "Yer imine eklediğin mesajlar, etiketleriyle",
            )
        )
        items.add(
            uButton(
                Item.AUTOMATION, "Otomasyon kuralları", R.drawable.msg_autodelete,
                subtext = "\"Şu olursa şunu yap\" kuralları: kaydet, ilet, indir, bildir, okundu yap",
            )
        )
        items.add(
            uButton(
                Item.CHAT_LOCK, "Sohbet kilidi", R.drawable.msg_secret,
                subtext = "Seçtiğin sohbetler parmak izi ya da PIN ile açılır",
            )
        )
        items.add(
            uButton(
                Item.BOOK_EXPORT, "Kanaldan kitap", R.drawable.msg_photo_text_framed3,
                subtext = "Bir kanalı içindekiler ve sayfa numaralı PDF / EPUB kitaba çevir",
            )
        )
        items.add(
            uButton(
                Item.FOLLOW_LIST, "Takip listesi", R.drawable.msg_channel,
                subtext = "Açık kanalları üye olmadan oku — 500 kanal sınırına sayılmaz",
            )
        )
        items.add(
            uButton(
                Item.CHANNEL_CLEANUP, "Ölü kanalları temizle", R.drawable.msg_clear,
                subtext = "Sessiz kanal ve gruplardan toplu çık, yer aç",
            )
        )
        items.add(UItem.asShadow())

        items.add(UItem.asHeader("Veri kullanımı"))
        items.add(uCheck(Item.NET_WIFI_ONLY, "Sadece Wi-Fi'de indir ve yükle", netWifiOnly,
            subtext = "Korumalı kanal aktarması ve İndirme Merkezi mobil veride bekler, Wi-Fi gelince devam eder"))
        if (!netWifiOnly) {
            items.add(uButton(Item.NET_MOBILE_LIMIT, "Günlük mobil veri sınırı", R.drawable.msg_data,
                value = if (mobileDailyLimitMb <= 0) "Sınırsız" else "$mobileDailyLimitMb MB"))
        }
        items.add(UItem.asShadow("Bugün mobil veride kullanılan: " + NetGuard.formatBytes(NetGuard.mobileBytesToday()) +
            ". Normal kanallar arası aktarma Telegram sunucusunda yapıldığı için neredeyse hiç veri harcamaz."))

        items.add(UItem.asHeader("Güvenlik"))
        items.add(
            uCheck(
                Item.CLEAN_LINKS, "Bağlantılardaki takip kodlarını temizle", cleanTrackingParams,
                subtext = "utm_, fbclid, gclid gibi parametreleri açmadan önce siler",
                icon = R.drawable.msg_link,
            )
        )
        items.add(UItem.asShadow())

        items.add(UItem.asHeader("Uygulama"))
        items.add(uButton(Item.CHECK_UPDATE, "Güncellemeleri denetle", R.drawable.msg_retry, value = if (BuildConfig.ULTIMATE_BUILD > 0) "Sürüm ${BuildConfig.ULTIMATE_BUILD}" else "Geliştirme derlemesi"))
        items.add(uButton(Item.SOURCE_CODE, "Kaynak kodu", R.drawable.msg_link2, value = "GitHub"))
        items.add(uButton(Item.BASED_ON_EXTERA, "exteraGram tabanlıdır", R.drawable.msg_info, value = "GPL v3"))
        items.add(UItem.asShadow("Montegram, exteraGram ve AyuGram'dan türetilmiş, resmî olmayan bir Telegram istemcisidir."))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.GHOST_MODE -> {
                switchGhostProfile(if (isGhostModeOn) "normal" else "ghost")
                listView.adapter.update(true)
            }
            Item.GHOST_READ -> toggleBooleanSettingAndRefresh(item) { ghostHideRead = it; invalidateGhostPolicy() }
            Item.GHOST_ONLINE -> toggleBooleanSettingAndRefresh(item) { ghostHideOnline = it; invalidateGhostPolicy() }
            Item.GHOST_TYPING -> toggleBooleanSettingAndRefresh(item) { ghostHideTyping = it; invalidateGhostPolicy() }
            Item.GHOST_RECORDING -> toggleBooleanSettingAndRefresh(item) { ghostHideRecording = it; invalidateGhostPolicy() }
            Item.GHOST_STORIES -> toggleBooleanSettingAndRefresh(item) { ghostHideStories = it; invalidateGhostPolicy() }
            Item.SAVE_DELETED -> toggleHistory(item, saveDeletedMessages, "Silinen mesajları sakla",
                "Başkalarının sildiği mesajlar bu telefonda saklanır ve 🧹 işaretiyle gösterilir. " +
                    "Kayıtlar yalnızca bu cihazda tutulur ve şifrelenmez; telefonuna erişen biri görebilir. " +
                    "Karşı tarafın silmek istediği içeriği sakladığını unutma.",
                { saveDeletedMessages = it }, UltimateHistory::purgeDeleted)
            Item.SAVE_BOTS -> toggleBooleanSettingAndRefresh(item) { saveHistoryForBots = it }
            Item.GHOST_READ_AFTER_SEND -> toggleBooleanSettingAndRefresh(item) { ghostMarkReadAfterSend = it }
            Item.GHOST_OFFLINE_AFTER_SEND -> toggleBooleanSettingAndRefresh(item) { ghostOfflineAfterSend = it }
            Item.CLEAN_LINKS -> toggleBooleanSettingAndRefresh(item) { cleanTrackingParams = it }
            Item.CHECK_UPDATE -> UltimateUpdater.check(parentActivity, true)
            Item.SOURCE_CODE -> Browser.openUrl(parentActivity, "https://github.com/${UltimateUpdater.REPO}/tree/ultimate/dev")
            Item.BASED_ON_EXTERA -> Browser.openUrl(parentActivity, "https://github.com/exteraSquad/exteraGram")
            Item.TRANSFER -> presentFragment(TransferActivity())
            Item.GHOST_RULES -> presentFragment(GhostRulesActivity())
            Item.SAVE_EDITED -> toggleHistory(item, saveEditedMessages, "Düzenleme geçmişini sakla",
                "Düzenlenen mesajların önceki metinleri bu telefonda saklanır (mesaj başına en fazla 50 sürüm). " +
                    "Kayıtlar yalnızca bu cihazda tutulur ve şifrelenmez.",
                { saveEditedMessages = it }, UltimateHistory::purgeEdits)
            Item.DOWNLOADS -> presentFragment(DownloadCenterActivity())
            Item.MESSAGING_TOOLS -> presentFragment(MessagingToolsActivity())
            Item.BOOKMARKS -> presentFragment(BookmarksActivity())
            Item.AUTOMATION -> presentFragment(AutomationActivity())
            Item.CHAT_LOCK -> presentFragment(ChatLockActivity())
            Item.BOOK_EXPORT -> presentFragment(BookExportActivity())
            Item.FOLLOW_LIST -> presentFragment(FollowListActivity())
            Item.CHANNEL_CLEANUP -> presentFragment(ChannelCleanupActivity())
            Item.BLOCK_WATCH -> presentFragment(BlockWatchActivity())
            Item.FILTERS -> presentFragment(MessageFiltersActivity())
            Item.NO_ADS -> toggleBooleanSettingAndRefresh(item) { noAds = it }
            Item.KEEP_SELF_DESTRUCT -> toggleWithConsent(item, keepSelfDestructMedia, "Süreli medyayı kaydet",
                "Tek seferlik ya da süreli gönderilen fotoğraf ve videolar, açtığın anda Kayıtlı Mesajlar'a kaydedilir ve " +
                    "ekran görüntüsü engeli kalkar. Karşı taraf bundan haberdar olmaz; o kişinin göndermeyi neden " +
                    "süreli seçtiğini unutma. Değişiklik uygulama yeniden açılınca tam olarak uygulanır.") { keepSelfDestructMedia = it; listView.adapter.update(true) }
            Item.UNLOCK_PROTECTED -> toggleWithConsent(item, unlockProtectedContent, "Korumalı içeriği aç",
                "Sahibinin kaydetmeyi kapattığı kanal, grup, mesaj ve hikâyeleri kaydedebilir, kopyalayabilir ve ekran " +
                    "görüntüsünü alabilirsin. Bu, Telegram kurallarına aykırıdır; hesabın için düşük de olsa risk taşır.") { unlockProtectedContent = it }
            Item.AUTO_TRANSLATE -> {
                toggleBooleanSettingAndRefresh(item) { autoTranslateIncoming = it; if (it) AutoTranslate.onEnabled() }
                listView.adapter.update(true)
            }
            Item.REPLY_IN_THEIR_LANGUAGE -> toggleBooleanSettingAndRefresh(item) { replyInTheirLanguage = it }
            Item.SELF_DESTRUCT_GALLERY -> toggleBooleanSettingAndRefresh(item) { selfDestructToGallery = it }
            Item.SELF_DESTRUCT_ARRIVAL -> toggleBooleanSettingAndRefresh(item) { selfDestructOnArrival = it }
            Item.NET_WIFI_ONLY -> { netWifiOnly = !netWifiOnly; listView.adapter.update(true) }
            Item.NET_MOBILE_LIMIT -> {
                val choices = intArrayOf(100, 250, 500, 1024, 2048, 0)
                AlertDialog.Builder(parentActivity)
                    .setTitle("Günlük mobil veri sınırı")
                    .setItems(choices.map { if (it == 0) "Sınırsız" else if (it >= 1024) "${it / 1024} GB" else "$it MB" }.toTypedArray<CharSequence>()) { _, which ->
                        mobileDailyLimitMb = choices[which]
                        listView.adapter.update(true)
                    }
                    .show()
            }
        }
    }

    /** Risky switches explain themselves once before turning on. */
    private fun toggleWithConsent(item: UItem, current: Boolean, title: String, consent: String, set: (Boolean) -> Unit) {
        if (!current) {
            AlertDialog.Builder(parentActivity)
                .setTitle(title)
                .setMessage(consent)
                .setPositiveButton("Aç") { _, _ -> toggleBooleanSettingAndRefresh(item) { set(it) } }
                .setNegativeButton("Vazgeç", null)
                .show()
        } else {
            toggleBooleanSettingAndRefresh(item) { set(it) }
        }
    }

    /**
     * History switches ask for explicit consent when turned on, and offer to
     * delete what was already saved when turned off.
     */
    private fun toggleHistory(item: UItem, current: Boolean, title: String, consent: String, set: (Boolean) -> Unit, purge: () -> Unit) {
        if (!current) {
            AlertDialog.Builder(parentActivity)
                .setTitle(title)
                .setMessage(consent)
                .setPositiveButton("Aç") { _, _ -> toggleBooleanSettingAndRefresh(item) { set(it) } }
                .setNegativeButton("Vazgeç", null)
                .show()
        } else {
            toggleBooleanSettingAndRefresh(item) { set(it) }
            AlertDialog.Builder(parentActivity)
                .setTitle("Kaydedilenler silinsin mi?")
                .setMessage("Özellik kapandı. Şimdiye kadar bu cihazda saklananları da silmek ister misin?")
                .setPositiveButton("Sil") { _, _ -> purge() }
                .setNegativeButton("Kalsın", null)
                .show()
        }
        listView.adapter.update(true)
    }
}
