/*
 * Montegram — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

import android.view.View
import com.cdsoftware.ultimate.transfer.ChannelTransferEngine
import com.cdsoftware.ultimate.transfer.ChannelTransferEngine.Status
import com.cdsoftware.ultimate.transfer.TransferPlan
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
        const val ID_MIN_SIZE = 7
        const val ID_MAX_SIZE = 8
        const val ID_MIN_DURATION = 9
        const val ID_MAX_DURATION = 10
        const val ID_DATE = 11
        const val ID_SOURCE_TOPIC = 12
        const val ID_CLONE = 13
        const val ID_KEYWORDS = 14
        const val ID_EXTENSIONS = 15
        const val ID_SKIP_NAME = 16
        const val ID_HEADINGS = 17
        const val ID_CLEAN_TOPICS = 18
        const val ID_LIMIT = 19
        const val ID_PICK_TOPICS = 20
        const val ID_LIVE = 21
        const val ID_LIVE_INTERVAL = 22
        val LIVE_CHOICES = intArrayOf(5, 15, 30, 60, 180)
        const val MB = 1024L * 1024L
        val SIZE_CHOICES = longArrayOf(0, 1 * MB, 10 * MB, 50 * MB, 100 * MB, 500 * MB, 1024 * MB, 2048 * MB)
        val DURATION_CHOICES = intArrayOf(0, 30, 60, 5 * 60, 10 * 60, 30 * 60, 60 * 60, 2 * 60 * 60)
        val DATE_CHOICES = intArrayOf(0, 1, 7, 30, 90, 365) // "last N days"; 0 = all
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

    /** This job and the others started together with it from several sources. */
    private val group: List<ChannelTransferEngine.Job> get() = job?.let { engine.group(it) } ?: emptyList()

    /** Applies a setting to every job of the group. */
    private inline fun each(block: (ChannelTransferEngine.Job) -> Unit) = group.forEach(block)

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
        val g = group
        val running = g.any { it.status == Status.RUNNING }
        if (g.size > 1) {
            items.add(UItem.asHeader("Çok kaynaklı aktarma · ${g.size} kaynak"))
            g.forEach { member ->
                items.add(uButton(ID_STATUS, sourceTitle(member), R.drawable.msg_forward, subtext = statusText(member), searchable = false))
            }
            errorNote(g)?.let { items.add(UItem.asShadow(it)) }
            items.add(UItem.asShadow("Hepsi aynı hedefe aynı anda aktarılır. Başlat/Duraklat, tür, filtre ve seçenekler gruptaki bütün kaynaklara birlikte uygulanır; kaynak konu ve forum klonlama her kaynak için ayrıdır."))
        } else {
            items.add(uButton(ID_STATUS, statusText(j), R.drawable.msg_info, searchable = false))
            errorNote(g)?.let { items.add(UItem.asShadow(it)) }
        }
        items.add(
            uButton(
                ID_START,
                if (running) (if (g.size > 1) "Hepsini duraklat" else "Duraklat")
                else if (g.all { it.status == Status.DONE }) "Yeni mesajları aktar"
                else if (g.size > 1) "Hepsini başlat" else "Başlat",
                if (running) R.drawable.msg_round_pause_m else R.drawable.msg_round_play_m,
                accent = !running, searchable = false,
            )
        )
        items.add(UItem.asShadow("Arka planda da çalışır; ilerlemeyi bildirim çubuğunda görürsün. Telefon yine de durdurursa kaldığı yeri hatırlar, tekrar Başlat'a basman yeter."))

        val srcChat = if (j.sourceId < 0) messagesController.getChat(-j.sourceId) else null
        val srcForum = srcChat?.forum == true
        items.add(UItem.asHeader("Kaynak"))
        if (srcForum) {
            items.add(uCheck(ID_CLONE, "Forumu klonla", j.cloneTopics,
                subtext = "Kaynağın bütün konularını hedefte aynı adla oluşturur ve her konunun mesajlarını kendi konusuna aktarır",
                searchable = false))
        }
        if (j.cloneTopics) {
            items.add(uButton(ID_PICK_TOPICS, "Klonlanacak konular", R.drawable.msg_topics,
                value = if (j.onlyTopics.isEmpty()) "Tamamı" else "${j.onlyTopics.size} konu", searchable = false))
        }
        if (!j.cloneTopics) {
            items.add(uButton(ID_SOURCE_TOPIC, "Kaynak konu", R.drawable.msg_topics,
                value = if (j.sourceTopicId > 0) "Konu #${j.sourceTopicId}" else "Tamamı", searchable = false))
        } else if (j.topicMap.isNotEmpty()) {
            items.add(uButton(ID_STATUS, "${j.topicMap.size} konu eşlendi", R.drawable.msg_topics, searchable = false))
            items.add(uButton(ID_CLEAN_TOPICS, "Boş tekrar konuları sil", R.drawable.msg_clear, subtext = "Hedefte aynı adla birden fazla açılmış, içi boş konuları siler", searchable = false))
        }
        items.add(UItem.asShadow(
            if (j.cloneTopics) "Hedef, konuları açık bir grup olmalı ve sende konu açma yetkisi olmalı. Aynı adlı konu hedefte zaten varsa yenisi açılmaz, mevcut konu kullanılır."
            else "Kaynak konulu bir grupsa yalnızca bir konunun mesajlarını aktarabilirsin. Konu numarası, konu bağlantısının sonundaki sayıdır (t.me/grup/4 → 4)."
        ))

        items.add(UItem.asHeader("Aktarılacak türler"))
        items.add(uButton(ID_LIMIT, "Her türden kaç mesaj", R.drawable.msg_forward, value = countLabel(j.perKindLimit),
            subtext = "En eskiden başlayarak her türden (video, dosya, fotoğraf…) en fazla bu kadar", searchable = false))
        Kind.entries.forEachIndexed { i, k ->
            items.add(uCheck(ID_KIND_BASE + i, KIND_NAMES[k] ?: k.name, j.filter.kinds.contains(k), searchable = false))
        }
        items.add(UItem.asShadow())

        items.add(UItem.asHeader("Filtreler"))
        val f = j.filter
        items.add(uButton(ID_MIN_SIZE, "En küçük dosya", R.drawable.msg_download, value = sizeText(f.minSize, "Sınır yok"), searchable = false))
        items.add(uButton(ID_MAX_SIZE, "En büyük dosya", R.drawable.msg_download, value = sizeText(f.maxSize, "Sınır yok"), searchable = false))
        items.add(uButton(ID_MIN_DURATION, "En kısa süre", R.drawable.msg_recent, value = durationText(f.minDuration), searchable = false))
        items.add(uButton(ID_MAX_DURATION, "En uzun süre", R.drawable.msg_recent, value = durationText(f.maxDuration), searchable = false))
        items.add(uButton(ID_DATE, "Tarih", R.drawable.msg_calendar2, value = dateText(f.fromDate), searchable = false))
        items.add(uButton(ID_KEYWORDS, "Anahtar kelimeler", R.drawable.msg_search,
            value = if (f.keywords.isEmpty()) "Yok" else f.keywords.joinToString(", "), searchable = false))
        items.add(uButton(ID_EXTENSIONS, "Dosya uzantıları", R.drawable.msg_folders,
            value = if (f.extensions.isEmpty()) "Hepsi" else f.extensions.sorted().joinToString(", "), searchable = false))
        items.add(UItem.asShadow("En küçük dosya sınırı yazı mesajlarını, en kısa süre sınırı ise süresi olmayan mesajları (yazı, fotoğraf) da eler. " +
            "Anahtar kelimeler mesaj metninde veya dosya adında aranır (biri yeterli). Dosya uzantıları yalnızca belgeleri süzer (ör. pdf, epub, zip)." +
            if (j.lastId > 0) " Tür ve filtre değişiklikleri yalnızca henüz aktarılmamış mesajlara uygulanır; daha önce geçilen mesajlar için Baştan başlat'ı kullan." else ""))

        items.add(UItem.asHeader("Seçenekler"))
        items.add(uCheck(ID_DROP_AUTHOR, "Kaynak adını gizle", j.dropAuthor, subtext = "Mesajlar \"iletildi\" etiketi olmadan gönderilir", searchable = false))
        items.add(uCheck(ID_SILENT, "Sessiz gönder", j.silent, subtext = "Hedefte bildirim sesi çıkmaz", searchable = false))
        items.add(uCheck(ID_SKIP_NAME, "Aynı adlı dosyaları atla", j.skipSameName, subtext = "Bu hedefe daha önce aynı adla gönderilmiş dosya tekrar gönderilmez", searchable = false))
        if (!j.cloneTopics) {
            items.add(
                uCheck(
                    ID_HEADINGS, "Başlıklarla ayır", j.headings,
                    subtext = "Her kaynağın önüne 📁 başlık mesajı koyar, hedefe sabitli 📑 İÇİNDEKİLER listesi ekler" +
                        if (g.size > 1) "; kaynaklar sırayla aktarılır" else "",
                    searchable = false,
                )
            )
        }
        items.add(uCheck(ID_LIVE, "Canlı aktarma", j.live,
            subtext = "Bitince durmaz; kaynakta yeni paylaşım olunca kendiliğinden aktarır", searchable = false))
        if (j.live) {
            items.add(uButton(ID_LIVE_INTERVAL, "Ne sıklıkla bakılsın", R.drawable.msg_recent,
                value = if (j.liveMinutes >= 60) "${j.liveMinutes / 60} saatte bir" else "${j.liveMinutes} dakikada bir", searchable = false))
        }
        items.add(uButton(ID_RESET, "Baştan başla", R.drawable.msg_retry, searchable = false))
        items.add(uButton(ID_DELETE, "Aktarmayı sil", R.drawable.msg_delete, red = true, searchable = false))
        items.add(UItem.asShadow("Aynı kaynak ve hedef için yeni bir aktarma, öncekinin kaldığı yerden devam eder; aynı mesaj iki kez gönderilmez."))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val j = job ?: return
        val editable = group.none { it.status == Status.RUNNING }
        when {
            item.id == ID_STATUS -> showErrors()
            item.id == ID_LIVE -> toggleBooleanSettingAndRefresh(item) { v ->
                each { it.live = v }
                engine.persist()
                // switching it on for a finished transfer starts watching right away
                if (v && group.all { it.status == Status.DONE }) engine.startGroup(j)
                listView.adapter.update(true)
            }
            item.id == ID_LIVE_INTERVAL -> AlertDialog.Builder(parentActivity)
                .setTitle("Ne sıklıkla bakılsın")
                .setItems(LIVE_CHOICES.map { if (it >= 60) "${it / 60} saatte bir" else "$it dakikada bir" }.toTypedArray<CharSequence>()) { _, which ->
                    val n = LIVE_CHOICES[which]
                    each { it.liveMinutes = n }
                    engine.persist()
                    listView.adapter.update(true)
                }
                .show()
            item.id == ID_LIMIT && editable -> AlertDialog.Builder(parentActivity)
                .setTitle("Her türden kaç mesaj")
                .setItems(COUNT_CHOICES.map { countLabel(it) }.toTypedArray<CharSequence>()) { _, which ->
                    val n = COUNT_CHOICES[which]
                    each { m -> m.perKindLimit = n; m.kindTaken.clear() }
                    save(j)
                }
                .show()
            item.id == ID_PICK_TOPICS && editable -> pickTopics(j)
            item.id == ID_CLEAN_TOPICS && editable -> confirm("Boş tekrar konular silinsin mi?", "Hedefte aynı adı taşıyan konulardan, içinde hiç mesaj olmayan fazlalıklar silinir. Mesaj bulunan konulara ve bu aktarmanın kullandığı konulara dokunulmaz.") {
                engine.cleanDuplicateTopics(j) { result ->
                    AlertDialog.Builder(parentActivity).setTitle("Temizlik").setMessage(result).setPositiveButton("Tamam", null).show()
                }
            }
            item.id == ID_START -> if (!editable) each { engine.pause(it) } else engine.startGroup(j)
            item.id == ID_HEADINGS && editable -> toggleBooleanSettingAndRefresh(item) { v -> each { it.headings = v; engine.pause(it) } }
            item.id == ID_DROP_AUTHOR && editable -> toggleBooleanSettingAndRefresh(item) { v -> each { it.dropAuthor = v; engine.pause(it) } }
            item.id == ID_SILENT && editable -> toggleBooleanSettingAndRefresh(item) { v -> each { it.silent = v; engine.pause(it) } }
            item.id == ID_SKIP_NAME && editable -> toggleBooleanSettingAndRefresh(item) { v -> each { it.skipSameName = v; engine.pause(it) } }
            item.id == ID_CLONE && editable -> {
                toggleBooleanSettingAndRefresh(item) { j.cloneTopics = it; if (it) j.sourceTopicId = 0; engine.pause(j) }
                listView.adapter.update(true)
            }
            item.id == ID_SOURCE_TOPIC && editable -> TransferLinks.askText(this, "Kaynak konu numarası", "Boş bırak = tamamı",
                if (j.sourceTopicId > 0) j.sourceTopicId.toString() else "") { text ->
                j.sourceTopicId = text.filter { it.isDigit() }.toIntOrNull() ?: 0
                j.lastId = 0 // another stream: start from its beginning
                save(j)
            }
            item.id == ID_KEYWORDS && editable -> TransferLinks.askText(this, "Anahtar kelimeler", "virgülle ayır: roman, tarih, 2024",
                j.filter.keywords.joinToString(", ")) { text ->
                each { it.filter.keywords = TransferPlan.Filter.parseKeywords(text) }
                save(j)
            }
            item.id == ID_EXTENSIONS && editable -> TransferLinks.askText(this, "Dosya uzantıları", "virgülle ayır: pdf, epub, zip, rar",
                j.filter.extensions.sorted().joinToString(", ")) { text ->
                each { it.filter.extensions = TransferPlan.Filter.parseExtensions(text) }
                save(j)
            }
            item.id == ID_RESET && editable -> confirm("Baştan başlatılsın mı?", "Kaynaktaki en eski mesajdan itibaren tekrar aktarılır; daha önce gönderilenler ikinci kez gönderilebilir.") {
                j.lastId = 0
                j.sent = 0
                j.skipped = 0
                j.topicLast.clear()
                j.kindTaken.clear()
                j.headerMsgId = 0 // a fresh "📁 Title" message before the re-sent content
                engine.pause(j)
            }
            item.id == ID_DELETE -> confirm("Aktarma silinsin mi?", "Hedefe gönderilmiş mesajlar silinmez; yalnızca bu aktarma listeden kalkar.") {
                engine.remove(j)
                finishFragment()
            }
            item.id >= ID_KIND_BASE && editable -> {
                val kind = Kind.entries.getOrNull(item.id - ID_KIND_BASE) ?: return
                toggleBooleanSettingAndRefresh(item) { on ->
                    each { if (on) it.filter.kinds.add(kind) else it.filter.kinds.remove(kind); engine.pause(it) }
                }
            }
            item.id == ID_MIN_SIZE && editable -> choose("En küçük dosya", SIZE_CHOICES.map { sizeText(it, "Sınır yok") }) {
                val v = SIZE_CHOICES[it]; each { m -> m.filter.minSize = v }; save(j)
            }
            item.id == ID_MAX_SIZE && editable -> choose("En büyük dosya", SIZE_CHOICES.map { sizeText(it, "Sınır yok") }) {
                val v = SIZE_CHOICES[it]; each { m -> m.filter.maxSize = v }; save(j)
            }
            item.id == ID_MIN_DURATION && editable -> choose("En kısa süre", DURATION_CHOICES.map { durationText(it) }) {
                val v = DURATION_CHOICES[it]; each { m -> m.filter.minDuration = v }; save(j)
            }
            item.id == ID_MAX_DURATION && editable -> choose("En uzun süre", DURATION_CHOICES.map { durationText(it) }) {
                val v = DURATION_CHOICES[it]; each { m -> m.filter.maxDuration = v }; save(j)
            }
            item.id == ID_DATE && editable -> choose("Tarih", DATE_CHOICES.map { if (it == 0) "Hepsi" else "Son $it gün" }) {
                val days = DATE_CHOICES[it]
                val from = if (days == 0) 0 else (System.currentTimeMillis() / 1000 - days * 86400L).toInt()
                each { m -> m.filter.fromDate = from }
                save(j)
            }
            !editable -> showRunningHint()
        }
    }

    /** Full error text of the failed jobs, shown wrapped under the status rows. */
    private fun errorNote(g: List<ChannelTransferEngine.Job>): String? {
        val lines = ArrayList<String>()
        for (f in g) {
            val who = if (g.size > 1) "${sourceTitle(f)}: " else ""
            if (f.status == Status.ERROR && !f.error.isNullOrBlank()) lines.add("⚠️ $who${f.error}")
            if (!f.note.isNullOrBlank()) lines.add("ℹ️ $who${f.note}")
        }
        return if (lines.isEmpty()) null else lines.joinToString("\n\n")
    }

    /** Topic picker for forum clone: quick "first N / all" or one by one. */
    private fun pickTopics(j: ChannelTransferEngine.Job) {
        val progress = AlertDialog(parentActivity, AlertDialog.ALERT_TYPE_SPINNER)
        progress.show()
        engine.loadSourceTopics(j) { topics ->
            try { progress.dismiss() } catch (_: Throwable) {}
            if (topics == null || topics.isEmpty()) {
                AlertDialog.Builder(parentActivity).setTitle("Konular").setMessage("Kaynağın konuları alınamadı.")
                    .setPositiveButton("Tamam", null).show()
                return@loadSourceTopics
            }
            // oldest topic first, the order they were opened in
            val list = topics.sortedBy { it.id }
            val quick = COUNT_CHOICES.map { if (it == 0) "Tamamı (${list.size})" else "İlk $it konu" } + "Tek tek seç…"
            AlertDialog.Builder(parentActivity)
                .setTitle("Klonlanacak konular")
                .setItems(quick.toTypedArray<CharSequence>()) { _, which ->
                    if (which < COUNT_CHOICES.size) {
                        val n = COUNT_CHOICES[which]
                        val chosen = if (n == 0) emptySet() else list.take(n).map { it.id }.toSet()
                        applyTopics(j, chosen)
                    } else {
                        pickTopicsOneByOne(j, list)
                    }
                }
                .show()
        }
    }

    private fun pickTopicsOneByOne(j: ChannelTransferEngine.Job, list: List<org.telegram.tgnet.TLRPC.TL_forumTopic>) {
        val names = list.map { it.title ?: "#${it.id}" }.toTypedArray<CharSequence>()
        val checked = BooleanArray(list.size) { j.onlyTopics.isEmpty() || j.onlyTopics.contains(list[it].id) }
        android.app.AlertDialog.Builder(parentActivity)
            .setTitle("Konuları seç")
            .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("Tamam") { _, _ ->
                val chosen = list.filterIndexed { i, _ -> checked[i] }.map { it.id }.toSet()
                applyTopics(j, if (chosen.size == list.size) emptySet() else chosen)
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun applyTopics(j: ChannelTransferEngine.Job, chosen: Set<Int>) {
        j.onlyTopics.clear()
        j.onlyTopics.addAll(chosen)
        save(j)
    }

    /** Which source topic goes to which target topic — to check where messages land. */
    private fun mappingText(j: ChannelTransferEngine.Job): String? {
        if (j.topicMap.isEmpty()) return null
        val tc = org.telegram.messenger.MessagesController.getInstance(j.account).topicsController
        fun name(chatId: Long, id: Int): String =
            if (id == 0 || id == 1) "Genel" else tc.findTopic(chatId, id.toLong())?.title ?: "#$id"
        return "Konu eşlemesi:\n" + j.topicMap.entries.sortedBy { it.key }.joinToString("\n") { (src, dst) ->
            "• ${name(-j.sourceId, src)} → ${name(-j.targetId, dst)}" + if (dst != 0) " (#$dst)" else ""
        }
    }

    private fun showErrors() {
        val text = listOfNotNull(errorNote(group), job?.let { mappingText(it) }).joinToString("\n\n").ifEmpty { null } ?: return
        AlertDialog.Builder(parentActivity)
            .setTitle("Ayrıntı")
            .setMessage(text)
            .setPositiveButton("Kopyala") { _, _ ->
                org.telegram.messenger.AndroidUtilities.addToClipboard(text)
            }
            .setNegativeButton("Kapat", null)
            .show()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun save(j: ChannelTransferEngine.Job) {
        each { engine.pause(it) }
        listView.adapter.update(true)
    }

    private fun sourceTitle(job: ChannelTransferEngine.Job): String {
        val mc = org.telegram.messenger.MessagesController.getInstance(job.account)
        val name = if (job.sourceId < 0) mc.getChat(-job.sourceId)?.title ?: "Kanal ${job.sourceId}"
        else mc.getUser(job.sourceId)?.let { org.telegram.messenger.UserObject.getUserName(it) } ?: "Sohbet ${job.sourceId}"
        return if (job.sourceTopicId > 0) "$name · konu #${job.sourceTopicId}" else name
    }

    private fun choose(title: String, options: List<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(parentActivity)
            .setTitle(title)
            .setItems(options.toTypedArray<CharSequence>()) { _, which -> onPick(which) }
            .show()
    }

    private fun sizeText(bytes: Long, none: String): String = when {
        bytes <= 0 -> none
        bytes >= 1024 * MB -> "${bytes / (1024 * MB)} GB"
        else -> "${bytes / MB} MB"
    }

    private fun durationText(seconds: Int): String = when {
        seconds <= 0 -> "Sınır yok"
        seconds >= 3600 -> "${seconds / 3600} saat"
        seconds >= 60 -> "${seconds / 60} dakika"
        else -> "$seconds saniye"
    }

    private fun dateText(fromDate: Int): String {
        if (fromDate <= 0) return "Hepsi"
        val days = ((System.currentTimeMillis() / 1000 - fromDate) / 86400L).coerceAtLeast(0)
        return "Son $days gün"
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
