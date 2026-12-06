/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 *
 * Choosing a transfer source/target by link, as in DAGHACK v8:
 * public links (t.me/name, @name), invite links (t.me/+HASH, t.me/joinchat/HASH)
 * and private message links (t.me/c/123/45). A trailing number selects a forum topic.
 */

package com.cdsoftware.ultimate.ui

import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.widget.LinearLayout
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MessagesController
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper

/** A resolved chat plus the topic number from the link (0 = none). */
internal data class LinkTarget(val dialogId: Long, val topicId: Int)

internal object TransferLinks {

    private sealed class Parsed {
        data class Invite(val hash: String) : Parsed()
        data class Username(val name: String, val topic: Int) : Parsed()
        data class PrivateId(val channelId: Long, val topic: Int) : Parsed()
    }

    private fun parse(input: String): Parsed? {
        var s = input.trim()
        if (s.startsWith("@")) return Parsed.Username(s.substring(1), 0)
        s = s.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        s = when {
            s.startsWith("t.me/") -> s.removePrefix("t.me/")
            s.startsWith("telegram.me/") -> s.removePrefix("telegram.me/")
            s.startsWith("telegram.dog/") -> s.removePrefix("telegram.dog/")
            else -> if (s.matches(Regex("[A-Za-z][A-Za-z0-9_]{3,}"))) return Parsed.Username(s, 0) else return null
        }
        s = s.substringBefore('?').trimEnd('/')
        val parts = s.split('/')
        if (parts.isEmpty() || parts[0].isEmpty()) return null
        return when {
            parts[0].startsWith("+") -> Parsed.Invite(parts[0].substring(1))
            parts[0] == "joinchat" && parts.size > 1 -> Parsed.Invite(parts[1])
            parts[0] == "c" && parts.size > 1 -> {
                val id = parts[1].toLongOrNull() ?: return null
                // t.me/c/<id>/<topic>/<post> or t.me/c/<id>/<topic-or-post>
                Parsed.PrivateId(id, if (parts.size > 3) parts[2].toIntOrNull() ?: 0 else parts.getOrNull(2)?.toIntOrNull() ?: 0)
            }
            parts[0] == "s" && parts.size > 1 -> Parsed.Username(parts[1], 0)
            else -> Parsed.Username(parts[0], if (parts.size > 2) parts[1].toIntOrNull() ?: 0 else parts.getOrNull(1)?.toIntOrNull() ?: 0)
        }
    }

    /**
     * Resolves a link on the network; calls back on the UI thread with the chat
     * or an error message in Turkish. The topic number is kept only for forums.
     */
    fun resolve(account: Int, input: String, done: (LinkTarget?, String?) -> Unit) {
        val parsed = parse(input)
        if (parsed == null) {
            done(null, "Bağlantı anlaşılamadı. Örnek: t.me/kanaladi, @kanaladi, t.me/+davetkodu")
            return
        }
        val mc = MessagesController.getInstance(account)
        fun ui(t: LinkTarget?, e: String?) = AndroidUtilities.runOnUIThread { done(t, e) }
        fun withTopic(chat: TLRPC.Chat, topic: Int) = LinkTarget(-chat.id, if (chat.forum) topic else 0)
        when (parsed) {
            is Parsed.Invite -> {
                val req = TLRPC.TL_messages_checkChatInvite().apply { hash = parsed.hash }
                ConnectionsManager.getInstance(account).sendRequest(req) { response, error ->
                    when {
                        error != null -> ui(null, "Davet bağlantısı geçersiz veya süresi dolmuş (${error.text}).")
                        response is TLRPC.TL_chatInviteAlready || response is TLRPC.TL_chatInvitePeek -> {
                            val chat = (response as TLRPC.ChatInvite).chat
                            AndroidUtilities.runOnUIThread {
                                mc.putChat(chat, false)
                                done(LinkTarget(-chat.id, 0), null)
                            }
                        }
                        else -> ui(null, "Bu kanala/gruba üye değilsin. Önce davet bağlantısıyla katıl, sonra tekrar dene.")
                    }
                }
            }
            is Parsed.Username -> {
                val req = TLRPC.TL_contacts_resolveUsername().apply { username = parsed.name }
                ConnectionsManager.getInstance(account).sendRequest(req) { response, error ->
                    if (error != null || response !is TLRPC.TL_contacts_resolvedPeer) {
                        ui(null, "@${parsed.name} bulunamadı.")
                        return@sendRequest
                    }
                    AndroidUtilities.runOnUIThread {
                        mc.putUsers(response.users, false)
                        mc.putChats(response.chats, false)
                        val chat = response.chats.firstOrNull { it.id == response.peer.channel_id || it.id == response.peer.chat_id }
                        if (chat == null) done(null, "@${parsed.name} bir kanal veya grup değil.")
                        else done(withTopic(chat, parsed.topic), null)
                    }
                }
            }
            is Parsed.PrivateId -> {
                val chat = mc.getChat(parsed.channelId)
                if (chat == null) done(null, "Bu özel kanal hesabında bulunamadı. Kanala üye olduğundan emin ol veya davet bağlantısını kullan.")
                else done(withTopic(chat, parsed.topic), null)
            }
        }
    }

    /** Text input dialog in the app's style. */
    fun askText(fragment: BaseFragment, title: String, hint: String, current: String = "", onDone: (String) -> Unit) {
        val context: Context = fragment.parentActivity ?: return
        val rp = fragment.resourceProvider
        val editText = EditTextBoldCursor(context).apply {
            lineYFix = true
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
            setHintColor(Theme.getColor(Theme.key_groupcreate_hintText, rp))
            setHintText(hint)
            setText(current)
            setSelection(current.length)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            background = null
            setLineColors(
                Theme.getColor(Theme.key_windowBackgroundWhiteInputField, rp),
                Theme.getColor(Theme.key_windowBackgroundWhiteInputFieldActivated, rp),
                Theme.getColor(Theme.key_text_RedRegular, rp)
            )
            setCursorColor(Theme.getColor(Theme.key_windowBackgroundWhiteInputFieldActivated, rp))
            setPadding(0, AndroidUtilities.dp(6f), 0, AndroidUtilities.dp(6f))
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(editText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24f, 0f, 24f, 10f))
        }
        AlertDialog.Builder(context, rp)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("Tamam") { _, _ -> onDone(editText.text?.toString()?.trim() ?: "") }
            .setNegativeButton("Vazgeç", null)
            .show()
        AndroidUtilities.runOnUIThread({ editText.requestFocus(); AndroidUtilities.showKeyboard(editText) }, 200)
    }

}
