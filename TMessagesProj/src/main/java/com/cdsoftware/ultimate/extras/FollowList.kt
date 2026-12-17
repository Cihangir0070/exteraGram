/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.extras

import com.cdsoftware.ultimate.config.followChannelsJson
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ChatObject
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessagesController
import org.telegram.messenger.MessagesStorage
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC

/**
 * "Takip listesi": public channels and groups you read without joining them.
 * They do not count towards Telegram's 500 channel limit. Only public chats
 * (with a @username) can be read this way; private ones need membership.
 */
object FollowList {

    data class Entry(
        val id: Long,          // chat id (positive)
        val username: String,
        var title: String,
        var lastSeen: Int,     // newest message id you have seen
        var latest: Int = 0,   // newest message id on the server (refreshed)
        var hash: Long = 0,    // access hash, so the chat can be reached after a restart
    ) {
        val unread: Int get() = if (latest > lastSeen && lastSeen > 0) latest - lastSeen else 0

        fun toJson() = JSONObject().put("id", id).put("u", username).put("t", title).put("s", lastSeen).put("l", latest).put("h", hash.toString())
    }

    fun all(): MutableList<Entry> {
        val out = ArrayList<Entry>()
        try {
            val arr = JSONArray(followChannelsJson.ifBlank { "[]" })
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out += Entry(o.getLong("id"), o.optString("u"), o.optString("t"), o.optInt("s"), o.optInt("l"), o.optString("h").toLongOrNull() ?: 0L)
            }
        } catch (e: Throwable) {
            FileLog.e(e)
        }
        return out
    }

    fun save(list: List<Entry>) {
        followChannelsJson = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
    }

    fun contains(chatId: Long) = all().any { it.id == chatId }

    fun remove(chatId: Long) = save(all().filter { it.id != chatId })

    /** Adds a chat that is already known to the app. @return false if it is not public. */
    fun add(chat: TLRPC.Chat): Boolean {
        val username = ChatObject.getPublicUsername(chat) ?: return false
        val list = all()
        val old = list.find { it.id == chat.id }
        if (old == null) {
            list += Entry(chat.id, username, chat.title ?: username, 0, 0, chat.access_hash)
        } else if (chat.access_hash != 0L) {
            old.hash = chat.access_hash
        }
        save(list)
        return true
    }

    /** Resolves "@name", "name" or a t.me link and adds it. Callback runs on the UI thread. */
    fun addByName(account: Int, input: String, done: (TLRPC.Chat?, String?) -> Unit) {
        val name = input.trim()
            .removePrefix("https://").removePrefix("http://")
            .removePrefix("t.me/").removePrefix("telegram.me/").removePrefix("@")
            .substringBefore('/').substringBefore('?')
        if (name.isEmpty() || name.startsWith("+") || name == "joinchat") {
            done(null, "Davet linkiyle girilen gizli kanallar üye olmadan okunamaz. Sadece @kullanıcıadı olan kanallar eklenebilir.")
            return
        }
        val req = TLRPC.TL_contacts_resolveUsername().apply { username = name }
        ConnectionsManager.getInstance(account).sendRequest(req) { res, err ->
            AndroidUtilities.runOnUIThread {
                val r = res as? TLRPC.TL_contacts_resolvedPeer
                val chat = r?.chats?.firstOrNull()
                if (r == null || chat == null) {
                    done(null, if (err != null) "Bulunamadı: @$name" else "@$name bir kanal ya da grup değil.")
                    return@runOnUIThread
                }
                val mc = MessagesController.getInstance(account)
                mc.putUsers(r.users, false)
                mc.putChats(r.chats, false)
                MessagesStorage.getInstance(account).putUsersAndChats(r.users, r.chats, false, true)
                if (!add(chat)) done(null, "@$name herkese açık değil.") else done(chat, null)
            }
        }
    }

    /** Fetches the newest message id of each entry, a few at a time. */
    fun refresh(account: Int, onDone: () -> Unit) {
        val list = all()
        if (list.isEmpty()) {
            onDone(); return
        }
        val mc = MessagesController.getInstance(account)
        var pending = list.size
        list.forEachIndexed { i, e ->
            AndroidUtilities.runOnUIThread({
                val req = TLRPC.TL_messages_getHistory().apply {
                    peer = TLRPC.TL_inputPeerChannel().apply {
                        channel_id = e.id
                        access_hash = mc.getChat(e.id)?.access_hash?.takeIf { it != 0L } ?: e.hash
                    }
                    limit = 1
                }
                ConnectionsManager.getInstance(account).sendRequest(req) { res, _ ->
                    AndroidUtilities.runOnUIThread {
                        val r = res as? TLRPC.messages_Messages
                        if (r != null) {
                            mc.putChats(r.chats, false)
                            val newest = r.messages.firstOrNull()?.id ?: 0
                            val cur = all()
                            cur.find { it.id == e.id }?.let {
                                it.latest = newest
                                if (it.lastSeen == 0) it.lastSeen = newest
                                r.chats.firstOrNull { c -> c.id == e.id }?.title?.let { t -> it.title = t }
                            }
                            save(cur)
                        }
                        if (--pending == 0) onDone()
                    }
                }
            }, i * 250L)
        }
    }

    /** Makes sure the app knows the chat (after a restart it may not), then calls [ready] on the UI thread. */
    fun ensureLoaded(account: Int, e: Entry, ready: (Boolean) -> Unit) {
        if (MessagesController.getInstance(account).getChat(e.id) != null) {
            ready(true); return
        }
        addByName(account, e.username) { chat, _ -> ready(chat != null) }
    }

    /** Called when the chat is opened from the list. */
    fun markSeen(chatId: Long) {
        val cur = all()
        cur.find { it.id == chatId }?.let { it.lastSeen = maxOf(it.lastSeen, it.latest) }
        save(cur)
    }
}
