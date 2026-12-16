/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.extras

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.cdsoftware.ultimate.config.automationRulesJson
import com.cdsoftware.ultimate.filters.WordFilter
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.ChatObject
import org.telegram.messenger.DialogObject
import org.telegram.messenger.FileLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.messenger.UserObject
import org.telegram.messenger.Utilities
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC
import org.telegram.ui.LaunchActivity
import java.util.Calendar

/**
 * Otomasyon kuralları — "eğer bu olursa, şunu yap".
 *
 * Triggers:
 *  - NEW_MESSAGE: a new incoming message in the chosen chats (or anywhere), optionally
 *    containing words / re: patterns and of a chosen kind (photo, video, file, PDF…).
 *  - DAILY: every day at HH:MM (while Montegram runs, also in the background).
 *
 * Actions: forward to Saved Messages, forward to a chat, notify, download to the phone,
 * mark the chat read (for DAILY: mark all channels and groups read).
 *
 * Only what the user's own account may do is done; protected chats cannot be forwarded.
 */
object Automation {

    enum class Trigger { NEW_MESSAGE, DAILY }
    enum class Kind(val label: String) {
        ANY("Her şey"), TEXT("Yazı"), PHOTO("Fotoğraf"), VIDEO("Video"), FILE("Dosya"), PDF("PDF"), MUSIC("Müzik"), VOICE("Sesli mesaj")
    }
    enum class Action(val label: String) {
        TO_SAVED("Kayıtlı Mesajlar'a ilet"),
        FORWARD("Bir sohbete ilet"),
        NOTIFY("Bildirim gönder"),
        DOWNLOAD("Telefona indir"),
        MARK_READ("Okundu yap"),
    }

    data class Rule(
        var id: String = java.lang.Long.toHexString(Utilities.random.nextLong()),
        var name: String = "Yeni kural",
        var enabled: Boolean = true,
        var trigger: Trigger = Trigger.NEW_MESSAGE,
        var sources: MutableSet<Long> = HashSet(),
        var words: String = "",
        var kind: Kind = Kind.ANY,
        var hour: Int = 2,
        var minute: Int = 0,
        var actions: MutableSet<Action> = LinkedHashSet(),
        var forwardTo: Long = 0,
        var account: Int = UserConfig.selectedAccount,
        var runs: Int = 0,
        var lastDay: Int = 0,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id).put("name", name).put("on", enabled).put("tr", trigger.name)
            .put("src", JSONArray(sources.toList())).put("w", words).put("k", kind.name)
            .put("h", hour).put("m", minute).put("act", JSONArray(actions.map { it.name }))
            .put("fw", forwardTo).put("acc", account).put("runs", runs).put("day", lastDay)

        companion object {
            fun fromJson(o: JSONObject) = Rule(
                id = o.optString("id"), name = o.optString("name", "Kural"), enabled = o.optBoolean("on", true),
                trigger = runCatching { Trigger.valueOf(o.optString("tr")) }.getOrDefault(Trigger.NEW_MESSAGE),
                sources = o.optJSONArray("src")?.let { a -> (0 until a.length()).map { a.optLong(it) }.toHashSet() } ?: HashSet(),
                words = o.optString("w"),
                kind = runCatching { Kind.valueOf(o.optString("k")) }.getOrDefault(Kind.ANY),
                hour = o.optInt("h", 2), minute = o.optInt("m"),
                actions = o.optJSONArray("act")?.let { a ->
                    (0 until a.length()).mapNotNull { runCatching { Action.valueOf(a.optString(it)) }.getOrNull() }.toCollection(LinkedHashSet())
                } ?: LinkedHashSet(),
                forwardTo = o.optLong("fw"), account = o.optInt("acc"), runs = o.optInt("runs"), lastDay = o.optInt("day"),
            )
        }

        fun describe(): String {
            val what = when (trigger) {
                Trigger.DAILY -> "Her gün %02d:%02d".format(hour, minute)
                Trigger.NEW_MESSAGE -> buildString {
                    append(if (sources.isEmpty()) "Herhangi bir sohbette" else "${sources.size} sohbette")
                    if (kind != Kind.ANY) append(" ${kind.label.lowercase()}")
                    append(" gelince")
                    if (words.isNotBlank()) append(" (kelime şartlı)")
                }
            }
            return what + " → " + (if (actions.isEmpty()) "eylem yok" else actions.joinToString(", ") { it.label })
        }
    }

    @Volatile private var cache: Pair<String, List<Rule>>? = null
    private val filters = HashMap<String, WordFilter>()

    fun rules(): List<Rule> {
        val raw = automationRulesJson
        cache?.let { if (it.first == raw) return it.second }
        val list = try {
            val a = JSONArray(raw.ifBlank { "[]" })
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Rule::fromJson) }
        } catch (e: Throwable) {
            FileLog.e(e); emptyList()
        }
        cache = raw to list
        return list
    }

    fun save(list: List<Rule>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        automationRulesJson = a.toString()
    }

    /* ---------------- trigger: new message ---------------- */

    @JvmStatic
    fun onMessage(account: Int, dialogId: Long, m: MessageObject) {
        val list = rules()
        if (list.isEmpty()) return
        var changed = false
        for (r in list) {
            if (!r.enabled || r.trigger != Trigger.NEW_MESSAGE || r.account != account) continue
            if (r.sources.isNotEmpty() && dialogId !in r.sources) continue
            if (!kindMatches(r.kind, m)) continue
            if (r.words.isNotBlank()) {
                val f = synchronized(filters) { filters.getOrPut(r.words) { WordFilter.parse(r.words) } }
                val text = m.messageOwner?.message.orEmpty() + " " + (m.documentName ?: "")
                if (!f.matches(text)) continue
            }
            runActions(r, account, dialogId, m)
            r.runs++
            changed = true
        }
        if (changed) save(list)
    }

    private fun kindMatches(kind: Kind, m: MessageObject): Boolean = when (kind) {
        Kind.ANY -> true
        Kind.TEXT -> m.messageOwner?.media == null || m.messageOwner.media is TLRPC.TL_messageMediaEmpty || m.messageOwner.media is TLRPC.TL_messageMediaWebPage
        Kind.PHOTO -> m.isPhoto
        Kind.VIDEO -> m.isVideo || m.isRoundVideo
        Kind.MUSIC -> m.isMusic
        Kind.VOICE -> m.isVoice
        Kind.PDF -> m.document != null && (m.document.mime_type == "application/pdf" || (m.documentName ?: "").lowercase().endsWith(".pdf"))
        Kind.FILE -> m.document != null && !m.isVideo && !m.isMusic && !m.isVoice && !m.isRoundVideo && !m.isSticker && !m.isGif
    }

    private fun runActions(r: Rule, account: Int, dialogId: Long, m: MessageObject) {
        for (a in r.actions) {
            try {
                when (a) {
                    Action.TO_SAVED -> forward(account, dialogId, m, UserConfig.getInstance(account).getClientUserId())
                    Action.FORWARD -> if (r.forwardTo != 0L && r.forwardTo != dialogId) forward(account, dialogId, m, r.forwardTo)
                    Action.NOTIFY -> notify(account, dialogId, "⚙️ " + r.name, preview(m))
                    Action.DOWNLOAD -> download(account, m)
                    Action.MARK_READ -> markRead(account, dialogId)
                }
            } catch (e: Throwable) {
                FileLog.e(e)
            }
        }
    }

    private fun forward(account: Int, fromDialog: Long, m: MessageObject, to: Long) {
        val mc = MessagesController.getInstance(account)
        if (fromDialog < 0 && mc.getChat(-fromDialog)?.noforwards == true) return // protected: Telegram refuses
        val req = TLRPC.TL_messages_forwardMessages().apply {
            from_peer = mc.getInputPeer(fromDialog)
            to_peer = mc.getInputPeer(to)
            id.add(m.id)
            random_id.add(Utilities.random.nextLong())
            silent = true
        }
        ConnectionsManager.getInstance(account).sendRequest(req) { res, err ->
            if (res is TLRPC.Updates) mc.processUpdates(res, false)
            if (err != null) FileLog.e("automation forward: " + err.text)
        }
    }

    private fun download(account: Int, m: MessageObject) {
        AndroidUtilities.runOnUIThread {
            val loader = FileLoader.getInstance(account)
            val doc = m.document
            if (doc != null) {
                loader.loadFile(doc, m, FileLoader.PRIORITY_NORMAL, 0)
            } else if (m.isPhoto) {
                val size = FileLoader.getClosestPhotoSizeWithSize(m.photoThumbs, AndroidUtilities.getPhotoSize())
                if (size != null) loader.loadFile(org.telegram.messenger.ImageLocation.getForObject(size, m.photoThumbsObject), m, "jpg", FileLoader.PRIORITY_NORMAL, 0)
            }
        }
    }

    private fun markRead(account: Int, dialogId: Long) {
        AndroidUtilities.runOnUIThread {
            val mc = MessagesController.getInstance(account)
            val d = mc.dialogs_dict.get(dialogId) ?: return@runOnUIThread
            mc.markDialogAsRead(dialogId, d.top_message, d.top_message, d.last_message_date, false, 0, 0, true, 0)
        }
    }

    /* ---------------- trigger: every day at HH:MM ---------------- */

    private var ticking = false

    /** Starts the once-a-minute check for daily rules (from app start). */
    @JvmStatic
    fun startClock() {
        if (ticking) return
        ticking = true
        AndroidUtilities.runOnUIThread(object : Runnable {
            override fun run() {
                try {
                    tick()
                } catch (e: Throwable) {
                    FileLog.e(e)
                }
                AndroidUtilities.runOnUIThread(this, 60_000)
            }
        }, 30_000)
    }

    private fun tick() {
        val list = rules()
        if (list.none { it.enabled && it.trigger == Trigger.DAILY }) return
        val c = Calendar.getInstance()
        val day = c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
        val nowMin = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        var changed = false
        for (r in list) {
            if (!r.enabled || r.trigger != Trigger.DAILY || r.lastDay == day) continue
            if (nowMin < r.hour * 60 + r.minute) continue // not yet today (a missed time runs later the same day)
            r.lastDay = day
            r.runs++
            changed = true
            for (a in r.actions) {
                when (a) {
                    Action.MARK_READ -> markAllRead(r.account)
                    Action.NOTIFY -> notify(r.account, 0, "⚙️ " + r.name, "Kural çalıştı")
                    else -> {} // message actions need a message
                }
            }
        }
        if (changed) save(list)
    }

    /** Marks every channel and group with unread messages as read (private chats stay). */
    private fun markAllRead(account: Int) {
        val mc = MessagesController.getInstance(account)
        for (d in ArrayList(mc.allDialogs)) {
            if (d.unread_count <= 0 || DialogObject.isUserDialog(d.id)) continue
            mc.markDialogAsRead(d.id, d.top_message, d.top_message, d.last_message_date, false, 0, 0, true, 0)
        }
    }

    /* ---------------- helpers ---------------- */

    private const val CHANNEL = "montegram_automation"

    private fun notify(account: Int, dialogId: Long, title: String, text: String) {
        val ctx = ApplicationLoader.applicationContext ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Otomasyon", NotificationManager.IMPORTANCE_DEFAULT))
            }
        }
        val intent = Intent(ctx, LaunchActivity::class.java).apply {
            action = "com.tmessages.openchat" + Math.random() + Int.MAX_VALUE
            if (dialogId != 0L) {
                if (DialogObject.isUserDialog(dialogId)) putExtra("userId", dialogId) else putExtra("chatId", -dialogId)
            }
            putExtra("currentAccount", account)
        }
        val pi = PendingIntent.getActivity(ctx, (System.currentTimeMillis() % 100000).toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify("montegram_auto", (System.currentTimeMillis() % Int.MAX_VALUE).toInt(), n)
        } catch (e: SecurityException) {
            FileLog.e(e)
        }
    }

    private fun preview(m: MessageObject): String =
        (m.messageOwner?.message?.takeIf { it.isNotBlank() } ?: m.documentName ?: if (m.isPhoto) "📷 Fotoğraf" else "Yeni mesaj").take(300)

    fun dialogTitle(account: Int, dialogId: Long): String {
        val mc = MessagesController.getInstance(account)
        if (dialogId == UserConfig.getInstance(account).getClientUserId()) return "Kayıtlı Mesajlar"
        return if (dialogId > 0) mc.getUser(dialogId)?.let { UserObject.getUserName(it) } ?: "Sohbet $dialogId"
        else mc.getChat(-dialogId)?.let { it.title + if (ChatObject.isChannelAndNotMegaGroup(it)) " (kanal)" else "" } ?: "Sohbet $dialogId"
    }
}
