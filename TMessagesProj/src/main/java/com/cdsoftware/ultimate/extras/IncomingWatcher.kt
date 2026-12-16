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
import com.cdsoftware.ultimate.config.awayEnabled
import com.cdsoftware.ultimate.config.awayIntervalHours
import com.cdsoftware.ultimate.config.awayOnlyContacts
import com.cdsoftware.ultimate.config.awayText
import com.cdsoftware.ultimate.config.keywordAlertWords
import com.cdsoftware.ultimate.config.keywordAlertsEnabled
import com.cdsoftware.ultimate.config.keywordAlertsInMuted
import com.cdsoftware.ultimate.filters.WordFilter
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.DialogObject
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.messenger.SendMessagesHelper
import org.telegram.messenger.UserConfig
import org.telegram.messenger.UserObject
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC
import org.telegram.ui.LaunchActivity

/**
 * Looks at every new incoming message once (called from MessagesController on the UI
 * thread) for two Montegram features:
 *
 *  - **Kelime uyarıları**: a separate notification when a message anywhere — also in
 *    muted channels and groups — contains one of the user's words or "re:" patterns.
 *  - **Uzaktayım**: an automatic reply in private chats, at most once per chat per
 *    chosen number of hours. Bots, yourself and old messages never get one.
 */
object IncomingWatcher {

    private const val CHANNEL_ID = "montegram_keywords"
    /** Messages older than this (history loads, reconnects) are ignored. */
    private const val FRESH_SECONDS = 300

    @Volatile private var filterSource: String? = null
    @Volatile private var filter: WordFilter? = null

    @JvmStatic
    fun onNewMessages(account: Int, dialogId: Long, messages: List<MessageObject>?, scheduled: Boolean) {
        if (scheduled || messages.isNullOrEmpty()) return
        // one-time / timed media: keep a copy as soon as it arrives (without opening it)
        try {
            for (m in messages) {
                if (!m.isOut && com.cdsoftware.ultimate.media.SelfDestructSaver.isTimedMedia(m)) {
                    com.cdsoftware.ultimate.media.SelfDestructSaver.saveOnArrival(account, m)
                }
            }
        } catch (e: Throwable) {
            FileLog.e(e)
        }
        // otomasyon kuralları
        try {
            val now = ConnectionsManager.getInstance(account).currentTime
            for (m in messages) {
                val owner = m.messageOwner ?: continue
                if (m.isOut || m.id <= 0 || owner is TLRPC.TL_messageService || now - owner.date > FRESH_SECONDS) continue
                Automation.onMessage(account, dialogId, m)
            }
        } catch (e: Throwable) {
            FileLog.e(e)
        }
        if (!keywordAlertsEnabled && !awayEnabled) return
        try {
            val now = ConnectionsManager.getInstance(account).currentTime
            for (m in messages) {
                val owner = m.messageOwner ?: continue
                if (m.isOut || m.id <= 0 || owner is TLRPC.TL_messageService) continue
                if (now - owner.date > FRESH_SECONDS) continue
                if (keywordAlertsEnabled) checkKeywords(account, dialogId, m)
                if (awayEnabled) maybeAwayReply(account, dialogId, m, now)
            }
        } catch (e: Throwable) {
            FileLog.e(e)
        }
    }

    /* ---------------- Kelime uyarıları ---------------- */

    private fun wordFilter(): WordFilter? {
        val src = keywordAlertWords
        if (src.isBlank()) return null
        if (src != filterSource) {
            filter = WordFilter.parse(src)
            filterSource = src
        }
        return filter
    }

    private fun checkKeywords(account: Int, dialogId: Long, m: MessageObject) {
        val f = wordFilter() ?: return
        val text: CharSequence = m.messageOwner.message?.takeIf { it.isNotEmpty() } ?: return
        if (!keywordAlertsInMuted && MessagesController.getInstance(account).isDialogMuted(dialogId, 0)) return
        if (!f.matches(text)) return
        notifyKeyword(account, dialogId, m, text.toString())
    }

    private fun notifyKeyword(account: Int, dialogId: Long, m: MessageObject, text: String) {
        val ctx = ApplicationLoader.applicationContext ?: return
        ensureChannel(ctx)
        val title = "🔔 " + chatTitle(account, dialogId)
        val intent = Intent(ctx, LaunchActivity::class.java).apply {
            action = "com.tmessages.openchat" + Math.random() + Int.MAX_VALUE
            if (DialogObject.isUserDialog(dialogId)) putExtra("userId", dialogId) else putExtra("chatId", -dialogId)
            putExtra("currentAccount", account)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            ctx, (dialogId xor m.id.toLong()).toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSubText("Kelime uyarısı")
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify("montegram_kw", (dialogId * 31 + m.id).toInt(), n)
        } catch (e: SecurityException) {
            // notification permission not granted: nothing to show
            FileLog.e(e)
        }
    }

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "Kelime uyarıları", NotificationManager.IMPORTANCE_HIGH)
        ch.description = "Montegram: izlediğin kelimeler geçince gelen bildirimler"
        nm.createNotificationChannel(ch)
    }

    private fun chatTitle(account: Int, dialogId: Long): String {
        val mc = MessagesController.getInstance(account)
        return if (dialogId > 0) mc.getUser(dialogId)?.let { UserObject.getUserName(it) } ?: "Sohbet"
        else mc.getChat(-dialogId)?.title ?: "Sohbet"
    }

    /* ---------------- Uzaktayım ---------------- */

    private fun awayPrefs() =
        ApplicationLoader.applicationContext.getSharedPreferences("montegram_away", Context.MODE_PRIVATE)

    private fun maybeAwayReply(account: Int, dialogId: Long, m: MessageObject, now: Int) {
        if (!DialogObject.isUserDialog(dialogId)) return
        if (dialogId == UserConfig.getInstance(account).getClientUserId()) return
        val user = MessagesController.getInstance(account).getUser(dialogId) ?: return
        if (user.bot || user.deleted || UserObject.isReplyUser(user) || UserObject.isService(dialogId)) return
        if (awayOnlyContacts && !user.contact) return
        val text = awayText.trim()
        if (text.isEmpty()) return

        val key = "${account}_$dialogId"
        val prefs = awayPrefs()
        val last = prefs.getInt(key, 0)
        val interval = awayIntervalHours.coerceAtLeast(1) * 3600
        if (last != 0 && now - last < interval) return
        prefs.edit().putInt(key, now).apply()
        SendMessagesHelper.getInstance(account).sendMessage(SendMessagesHelper.SendMessageParams.of(text, dialogId))
    }

    /** Forget who already got the away reply (when the mode is switched on again). */
    @JvmStatic
    fun resetAwayMemory() {
        awayPrefs().edit().clear().apply()
    }
}
