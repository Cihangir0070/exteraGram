/*
 * Montengram — based on exteraGram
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
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.NotificationsController;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;

import androidx.collection.LongSparseArray;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
    /** Messages that have at least one saved earlier version. */
    private static final DeletedRegistry editedIndex = new DeletedRegistry();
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
                store().loadEditsInto(editedIndex);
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
     * Called from MessagesController (stage queue) for every server-side delete.
     * <p>
     * Returning true means "Montengram handles this delete": the hook then skips
     * upstream's own handling. The decision whether a message is really kept is
     * made on the storage queue; every id that is NOT kept (no local copy, bot
     * chat with bot history off, database error) is handed back to upstream's
     * normal delete path via {@link #applyUpstreamDelete}, so a delete is never lost.
     *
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
            Set<Integer> notKept = new HashSet<>(ids);
            try {
                Map<Long, List<Integer>> byDialog = resolveDialogs(account, storage, ids, dialogId);
                for (Map.Entry<Long, List<Integer>> e : byDialog.entrySet()) {
                    long did = e.getKey();
                    if (!shouldKeep(account, did)) continue;
                    List<Integer> added = registry.mark(account, did, e.getValue());
                    try {
                        if (!added.isEmpty()) {
                            store().insert(account, did, added, System.currentTimeMillis() / 1000);
                        }
                    } catch (Throwable t) {
                        FileLog.e(t);
                        registry.unmark(account, did, added);
                        continue; // not persisted: let upstream delete it
                    }
                    notKept.removeAll(e.getValue());
                    if (!added.isEmpty()) {
                        ArrayList<Integer> notify = new ArrayList<>(added);
                        AndroidUtilities.runOnUIThread(() -> NotificationCenter.getInstance(account)
                                .postNotificationName(NotificationCenter.ultimateMessagesMarkedDeleted, did, notify));
                    }
                }
            } catch (Throwable e) {
                FileLog.e(e);
                // resolution failed: everything goes back to upstream
            }
            if (!notKept.isEmpty()) {
                ArrayList<Integer> rest = new ArrayList<>();
                for (Integer id : ids) if (notKept.contains(id)) rest.add(id);
                applyUpstreamDelete(account, dialogId, rest);
            }
        });
        return true;
    }

    /** Bot chats are only kept when "save history for bots" is on. */
    private static boolean shouldKeep(int account, long dialogId) {
        if (dialogId > 0 && !UltimateConfig.getSaveHistoryForBots()) {
            TLRPC.User user = MessagesController.getInstance(account).getUser(dialogId);
            if (user != null && user.bot) return false;
        }
        return true;
    }

    /**
     * Upstream's handling of updateDeleteMessages / updateDeleteChannelMessages
     * (MessagesController.processUpdateArray), for ids Montengram does not keep.
     * Must run on the storage queue.
     */
    private static void applyUpstreamDelete(int account, long key, ArrayList<Integer> ids) {
        MessagesStorage storage = MessagesStorage.getInstance(account);
        try {
            ArrayList<Long> dialogIds = storage.markMessagesAsDeleted(key, ids, false, true, 0, 0);
            storage.updateDialogsWithDeletedMessages(key, -key, ids, dialogIds);
        } catch (Throwable e) {
            FileLog.e(e);
        }
        AndroidUtilities.runOnUIThread(() -> {
            MessagesController mc = MessagesController.getInstance(account);
            NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.messagesDeleted, ids, -key, false);
            if (key == 0) {
                for (Integer id : ids) {
                    MessageObject obj = mc.dialogMessagesByIds.get(id);
                    if (obj != null) obj.deleted = true;
                }
            } else {
                ArrayList<MessageObject> objs = mc.dialogMessage.get(key);
                if (objs != null) {
                    for (MessageObject obj : objs) {
                        if (obj != null && ids.contains(obj.getId())) obj.deleted = true;
                    }
                }
            }
            LongSparseArray<ArrayList<Integer>> map = new LongSparseArray<>();
            map.put(key, ids);
            NotificationsController.getInstance(account).removeDeletedMessagesFromNotifications(map, false);
        });
    }

    /**
     * Called from MessagesController for every incoming edit, before Telegram
     * overwrites the stored copy. Reads the old text on the storage queue (which
     * runs our read before Telegram's own write) and saves it when the text changed.
     */
    public static void onRemoteEdit(int account, TLRPC.Message edited) {
        if (edited == null || !UltimateConfig.getSaveEditedMessages()) return;
        init();
        final long dialogId = edited.dialog_id;
        final int mid = edited.id;
        final String newText = edited.message == null ? "" : edited.message;
        MessagesStorage storage = MessagesStorage.getInstance(account);
        storage.getStorageQueue().postRunnable(() -> {
            try {
                SQLiteCursor cursor = storage.getDatabase().queryFinalized(String.format(Locale.US,
                        "SELECT data FROM messages_v2 WHERE mid = %d AND uid = %d", mid, dialogId));
                TLRPC.Message old = null;
                try {
                    if (cursor.next()) {
                        NativeByteBuffer data = cursor.byteBufferValue(0);
                        if (data != null) {
                            old = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                            data.reuse();
                        }
                    }
                } finally {
                    cursor.dispose();
                }
                if (old == null) return;
                String oldText = old.message == null ? "" : old.message;
                if (oldText.equals(newText)) return; // reactions, views etc. arrive as edits too
                int versionDate = old.edit_date != 0 ? old.edit_date : old.date;
                editedIndex.mark(account, dialogId, java.util.Collections.singletonList(mid));
                io.execute(() -> {
                    try {
                        store().insertEdit(account, dialogId, mid, versionDate, oldText);
                    } catch (Throwable t) {
                        FileLog.e(t);
                    }
                });
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    public static boolean hasEdits(MessageObject message) {
        if (message == null || message.messageOwner == null) return false;
        return editedIndex.isDeleted(message.currentAccount, message.getDialogId(), message.getId());
    }

    /** "Düzenleme geçmişi": earlier versions, oldest first, then the current text. */
    public static void showEditHistory(BaseFragment fragment, MessageObject message) {
        if (fragment == null || message == null) return;
        final int account = message.currentAccount;
        final long dialogId = message.getDialogId();
        final int mid = message.getId();
        final String current = message.messageOwner.message == null ? "" : message.messageOwner.message;
        final int currentEditDate = message.messageOwner.edit_date;
        io.execute(() -> {
            List<DeletedMessagesStore.Version> versions;
            try {
                versions = store().edits(account, dialogId, mid);
            } catch (Throwable e) {
                FileLog.e(e);
                return;
            }
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("d MMM yyyy HH:mm", LocaleController.getInstance().getCurrentLocale());
            StringBuilder sb = new StringBuilder();
            for (DeletedMessagesStore.Version v : versions) {
                sb.append(fmt.format(new java.util.Date(v.date * 1000L))).append('\n')
                        .append(v.text.isEmpty() ? "(boş)" : v.text).append("\n\n");
            }
            sb.append("Şimdiki hâli");
            if (currentEditDate != 0) {
                sb.append(" (").append(fmt.format(new java.util.Date(currentEditDate * 1000L))).append(')');
            }
            sb.append('\n').append(current.isEmpty() ? "(boş)" : current);
            String text = sb.toString();
            AndroidUtilities.runOnUIThread(() -> {
                if (fragment.getParentActivity() == null) return;
                fragment.showDialog(new org.telegram.ui.ActionBar.AlertDialog.Builder(fragment.getParentActivity())
                        .setTitle("Düzenleme geçmişi")
                        .setMessage(text)
                        .setPositiveButton("Kapat", null)
                        .create());
            });
        });
    }

    public static boolean isDeleted(MessageObject message) {
        if (message == null || message.messageOwner == null || message.scheduled) return false;
        return registry.isDeleted(message.currentAccount, message.getDialogId(), message.getId());
    }

    /** The user cleared a chat's history themselves: drop its marks too. */
    public static void onHistoryCleared(int account, long dialogId) {
        registry.clearDialog(account, dialogId);
        editedIndex.clearDialog(account, dialogId);
        io.execute(() -> {
            try {
                store().deleteDialog(account, dialogId);
                store().deleteEditsOfDialog(account, dialogId);
            } catch (Throwable t) {
                FileLog.e(t);
            }
        });
    }

    /** Deletes every saved "deleted message" mark (the setting was turned off or the user asked). */
    public static void purgeDeleted() {
        registry.clearAll();
        io.execute(() -> {
            try {
                store().purgeDeleted();
            } catch (Throwable t) {
                FileLog.e(t);
            }
        });
    }

    /** Deletes every saved earlier version of edited messages. */
    public static void purgeEdits() {
        editedIndex.clearAll();
        io.execute(() -> {
            try {
                store().purgeEdits();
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
    private static Map<Long, List<Integer>> resolveDialogs(int account, MessagesStorage storage, List<Integer> ids, long channelDialogId) throws Exception {
        Map<Long, List<Integer>> out = new HashMap<>();
        StringBuilder in = new StringBuilder();
        for (Integer id : ids) {
            if (in.length() > 0) in.append(',');
            in.append(id.intValue());
        }
        // channel deletes: only rows of that channel; user/group deletes: never a channel row
        String where = channelDialogId != 0
                ? String.format(Locale.US, "mid IN (%s) AND uid = %d", in, channelDialogId)
                : String.format(Locale.US, "mid IN (%s) AND is_channel = 0", in);
        SQLiteCursor cursor = storage.getDatabase().queryFinalized("SELECT uid, mid FROM messages_v2 WHERE " + where);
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
