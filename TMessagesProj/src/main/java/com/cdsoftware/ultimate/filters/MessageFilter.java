/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.filters;

import com.cdsoftware.ultimate.config.UltimateConfig;

import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.tgnet.TLRPC;

/**
 * Decides whether ChatActivity should leave a message out of the list (AyuGram-style filters).
 * Only changes what this phone shows; nothing is deleted or reported anywhere.
 */
public final class MessageFilter {

    private static volatile WordFilter cached;
    private static volatile String cachedRules;

    /** Called after the rules change in settings. */
    public static void invalidate() {
        cached = null;
    }

    private static WordFilter words() {
        String rules = UltimateConfig.getFilterWords();
        WordFilter f = cached;
        if (f == null || !rules.equals(cachedRules)) {
            f = WordFilter.parse(rules);
            cachedRules = rules;
            cached = f;
        }
        return f;
    }

    public static boolean hide(int account, MessageObject obj, long dialogId) {
        try {
            if (!UltimateConfig.getRegexFiltersEnabled() || obj == null || obj.messageOwner == null) return false;
            if (obj.isOut() || obj.messageOwner.action != null && !(obj.messageOwner.action instanceof TLRPC.TL_messageActionEmpty)) return false;
            if (obj.getId() < 0 && obj.messageOwner.date == 0) return false; // local placeholders
            if (dialogId > 0 && !UltimateConfig.getFilterInPrivate()) return false;

            if (dialogId < 0 && UltimateConfig.getFilterBlockedUsers()) {
                long from = obj.getFromChatId();
                if (from != 0 && MessagesController.getInstance(account).blockePeers.indexOfKey(from) >= 0) return true;
            }
            WordFilter f = words();
            if (f.isEmpty()) return false;
            if (f.matches(obj.messageOwner.message)) return true;
            TLRPC.MessageMedia media = obj.messageOwner.media;
            if (media != null && media.document != null) {
                String name = org.telegram.messenger.FileLoader.getDocumentFileName(media.document);
                return name != null && f.matches(name);
            }
            return false;
        } catch (Throwable e) {
            return false;
        }
    }

    private MessageFilter() {}
}
