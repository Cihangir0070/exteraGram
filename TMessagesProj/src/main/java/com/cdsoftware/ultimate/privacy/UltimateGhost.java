/*
 * Montengram — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.privacy;

import com.cdsoftware.ultimate.config.UltimateConfig;
import com.cdsoftware.ultimate.privacy.GhostPolicy.DialogType;
import com.cdsoftware.ultimate.privacy.GhostPolicy.Packet;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;

import java.util.HashMap;
import java.util.Map;

/**
 * Thin bridge between upstream hooks ("// ULTIMATE:") and {@link GhostPolicy}.
 * Every method answers "may this packet be sent?"; true is always the safe
 * default, so a missing chat or a policy error never blocks normal behaviour.
 */
public final class UltimateGhost implements NotificationCenter.NotificationCenterDelegate {

    private static final UltimateGhost observer = new UltimateGhost();
    private static volatile boolean initialized;
    /** Albums send several messages at once; act once per dialog within this window. */
    private static final long DEBOUNCE_MS = 2000;
    private static final Map<Long, Long> lastHandled = new HashMap<>();

    private UltimateGhost() {
    }

    /**
     * Listens for "message reached the server" on every account to implement
     * "mark as read after sending" and "go offline after sending". Call once on startup.
     */
    public static void init() {
        if (initialized) return;
        initialized = true;
        AndroidUtilities.runOnUIThread(() -> {
            for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                NotificationCenter.getInstance(a).addObserver(observer, NotificationCenter.messageReceivedByServer);
            }
        });
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id != NotificationCenter.messageReceivedByServer || args == null || args.length < 3) return;
        if (!(args[2] instanceof TLRPC.Message)) return;
        if (args.length > 6 && Boolean.TRUE.equals(args[6])) return; // scheduled message, not sent yet
        TLRPC.Message m = (TLRPC.Message) args[2];
        long dialogId = m.dialog_id != 0 ? m.dialog_id : MessageDialog.of(m);
        if (dialogId == 0 || DialogObject.isEncryptedDialog(dialogId)) return;
        long now = System.currentTimeMillis();
        long key = dialogId * 31 + account;
        synchronized (lastHandled) {
            Long last = lastHandled.get(key);
            if (last != null && now - last < DEBOUNCE_MS) return;
            lastHandled.put(key, now);
        }
        try {
            if (UltimateConfig.getGhostMarkReadAfterSend() && !sendRead(account, dialogId)) {
                readUpTo(account, dialogId, m.id);
            }
            if (UltimateConfig.getGhostOfflineAfterSend() && !sendOnline()) {
                AndroidUtilities.runOnUIThread(() -> {
                    TL_account.updateStatus req = new TL_account.updateStatus();
                    req.offline = true;
                    ConnectionsManager.getInstance(account).sendRequest(req, (r, e) -> { });
                }, 1000);
            }
        } catch (Throwable ignore) {
        }
    }

    /**
     * Replying is a visible action anyway, so the chat is marked read up to the
     * sent message. Built directly so it is not filtered by the read-receipt hook.
     */
    private static void readUpTo(int account, long dialogId, int maxId) {
        MessagesController mc = MessagesController.getInstance(account);
        TLObject req;
        if (dialogId < 0 && ChatObject.isChannel(mc.getChat(-dialogId))) {
            TLRPC.TL_channels_readHistory r = new TLRPC.TL_channels_readHistory();
            r.channel = mc.getInputChannel(-dialogId);
            r.max_id = maxId;
            req = r;
        } else {
            TLRPC.TL_messages_readHistory r = new TLRPC.TL_messages_readHistory();
            r.peer = mc.getInputPeer(dialogId);
            r.max_id = maxId;
            req = r;
        }
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> {
            if (response instanceof TLRPC.TL_messages_affectedMessages) {
                TLRPC.TL_messages_affectedMessages res = (TLRPC.TL_messages_affectedMessages) response;
                mc.processNewDifferenceParams(-1, res.pts, -1, res.pts_count);
            }
        });
    }

    /** dialog id from peer_id when dialog_id is not filled in yet. */
    private static final class MessageDialog {
        static long of(TLRPC.Message m) {
            if (m.peer_id == null) return 0;
            if (m.peer_id.channel_id != 0) return -m.peer_id.channel_id;
            if (m.peer_id.chat_id != 0) return -m.peer_id.chat_id;
            return m.peer_id.user_id;
        }
    }

    public static boolean sendOnline() {
        try {
            return UltimateConfig.ghostPolicy().shouldSendOnline();
        } catch (Throwable e) {
            return true;
        }
    }

    public static boolean sendRead(int account, long dialogId) {
        return allowed(account, dialogId, Packet.READ);
    }

    public static boolean sendStoryView(int account, long dialogId) {
        return allowed(account, dialogId, Packet.STORY_VIEW);
    }

    public static boolean sendTyping(int account, long dialogId, int action) {
        Packet p = GhostPolicy.forTypingAction(action);
        return p == null || allowed(account, dialogId, p);
    }

    private static boolean allowed(int account, long dialogId, Packet packet) {
        try {
            return UltimateConfig.ghostPolicy().shouldSend(dialogId, typeOf(account, dialogId), packet);
        } catch (Throwable e) {
            return true;
        }
    }

    static DialogType typeOf(int account, long dialogId) {
        if (DialogObject.isEncryptedDialog(dialogId)) return DialogType.USER;
        MessagesController mc = MessagesController.getInstance(account);
        if (dialogId > 0) {
            TLRPC.User user = mc.getUser(dialogId);
            return user != null && UserObject.isBot(user) ? DialogType.BOT : DialogType.USER;
        }
        TLRPC.Chat chat = mc.getChat(-dialogId);
        return ChatObject.isChannelAndNotMegaGroup(chat) ? DialogType.CHANNEL : DialogType.GROUP;
    }
}
