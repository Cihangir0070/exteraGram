/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 *
 * Original implementation. The idea (keep the local copy instead of applying
 * a remote delete) comes from Telegraher and early AyuGram; no code from
 * AyuGram's closed "proprietary" history hook is used.
 */

package com.cdsoftware.ultimate.history;

import com.cdsoftware.ultimate.config.UltimateConfig;

import org.telegram.SQLite.SQLiteCursor;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Entry point used by the upstream hooks (marked "// ULTIMATE:").
 * <ul>
 *   <li>{@link #interceptRemoteDelete} — MessagesController, when the server says
 *       messages were deleted. Returns true when the delete was taken over (the
 *       local copy is kept and marked), false to let Telegram delete as usual.</li>
 *   <li>{@link #isDeleted} — ChatMessageCell, to draw the deleted mark.</li>
 * </ul>
 * Only deletions announced by the server are intercepted; deleting your own
 * messages from this device still works normally.
 */
public final class UltimateHistory {

    private static final DeletedRegistry registry = new DeletedRegistry();
    private static final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "UltimateHistory");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private static volatile DeletedMessagesStore store;
    private static volatile boolean loadStarted;

    private UltimateHistory() {
    }

    /** Idempotent; called from ApplicationLoader and lazily from every entry point. */
    public static void init() {
        if (loadStarted) return;
        synchronized (UltimateHistory.class) {
            if (loadStarted) return;
            loadStarted = true;
        }
        io.execute(() -> {
            try {
                store().loadInto(registry);
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    private static DeletedMessagesStore store() {
        DeletedMessagesStore s = store;
        if (s == null) {
            synchronized (UltimateHistory.class) {
                if (store == null) store = new DeletedMessagesStore(ApplicationLoader.applicationContext);
                s = store;
            }
        }
        return s;
    }

    /**
     * @param dialogId the channel dialog for updateDeleteChannelMessages, or 0 for
     *                 updateDeleteMessages (users and basic groups share one id space).
     */
    public static boolean interceptRemoteDelete(int account, long dialogId, ArrayList<Integer> messageIds) {
        if (!UltimateConfig.getSaveDeletedMessages() || messageIds == null || messageIds.isEmpty()) {
            return false;
        }
        init();
        final ArrayList<Integer> ids = new ArrayList<>(messageIds);
        MessagesStorage storage = MessagesStorage.getInstance(account);
        storage.getStorageQueue().postRunnable(() -> {
            Map<Long, List<Integer>> byDialog;
            try {
                byDialog = dialogId != 0 ? single(dialogId, ids) : resolveDialogs(account, storage, ids);
            } catch (Throwable e) {
                FileLog.e(e);
                return;
            }
            for (Map.Entry<Long, List<Integer>> e : byDialog.entrySet()) {
                long did = e.getKey();
                List<Integer> added = registry.mark(account, did, e.getValue());
                if (added.isEmpty()) continue;
                long now = System.currentTimeMillis() / 1000;
                io.execute(() -> {
                    try {
                        store().insert(account, did, added, now);
                    } catch (Throwable t) {
                        FileLog.e(t);
                    }
                });
                ArrayList<Integer> notify = new ArrayList<>(added);
                AndroidUtilities.runOnUIThread(() -> NotificationCenter.getInstance(account)
                        .postNotificationName(NotificationCenter.ultimateMessagesMarkedDeleted, did, notify));
            }
        });
        return true;
    }

    public static boolean isDeleted(MessageObject message) {
        if (message == null || message.messageOwner == null || message.scheduled) return false;
        return registry.isDeleted(message.currentAccount, message.getDialogId(), message.getId());
    }

    /** The user cleared a chat's history themselves: drop its marks too. */
    public static void onHistoryCleared(int account, long dialogId) {
        if (registry.count(account, dialogId) == 0) return;
        registry.clearDialog(account, dialogId);
        io.execute(() -> {
            try {
                store().deleteDialog(account, dialogId);
            } catch (Throwable t) {
                FileLog.e(t);
            }
        });
    }

    private static Map<Long, List<Integer>> single(long dialogId, List<Integer> ids) {
        Map<Long, List<Integer>> m = new HashMap<>();
        m.put(dialogId, ids);
        return m;
    }

    /**
     * Private chats and basic groups share one message-id sequence per account,
     * but channels have their own sequences that can reuse the same numbers, so a
     * row in a channel is never picked for an updateDeleteMessages id. Ids we have
     * no local copy of are dropped: there is nothing to keep.
     */
    private static Map<Long, List<Integer>> resolveDialogs(int account, MessagesStorage storage, List<Integer> ids) throws Exception {
        Map<Long, List<Integer>> out = new HashMap<>();
        StringBuilder in = new StringBuilder();
        for (Integer id : ids) {
            if (in.length() > 0) in.append(',');
            in.append(id.intValue());
        }
        SQLiteCursor cursor = storage.getDatabase().queryFinalized(String.format(Locale.US,
                "SELECT uid, mid FROM messages_v2 WHERE mid IN (%s) AND is_channel = 0", in));
        try {
            while (cursor.next()) {
                long uid = cursor.longValue(0);
                int mid = cursor.intValue(1);
                List<Integer> list = out.get(uid);
                if (list == null) {
                    list = new ArrayList<>();
                    out.put(uid, list);
                }
                list.add(mid);
            }
        } finally {
            cursor.dispose();
        }
        return out;
    }
}
