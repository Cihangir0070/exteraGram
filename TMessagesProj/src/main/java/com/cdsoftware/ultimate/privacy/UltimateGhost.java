/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.privacy;

import com.cdsoftware.ultimate.config.UltimateConfig;
import com.cdsoftware.ultimate.privacy.GhostPolicy.DialogType;
import com.cdsoftware.ultimate.privacy.GhostPolicy.Packet;

import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;

/**
 * Thin bridge between upstream hooks ("// ULTIMATE:") and {@link GhostPolicy}.
 * Every method answers "may this packet be sent?"; true is always the safe
 * default, so a missing chat or a policy error never blocks normal behaviour.
 */
public final class UltimateGhost {

    private UltimateGhost() {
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
