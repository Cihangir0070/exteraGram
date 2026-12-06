/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.history;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * In-memory index of messages that someone else deleted while we kept the
 * local copy. Read on the UI thread for every message cell, so lookups are
 * O(1) and never touch disk; the persistent copy lives in {@link DeletedMessagesStore}.
 * <p>
 * Pure Java (no Android classes) so it is unit-tested on the JVM.
 */
public final class DeletedRegistry {

    /** dialog key (account + dialog) → deleted message ids */
    private final Map<Key, Set<Integer>> byDialog = new HashMap<>();

    public static final class Key {
        final int account;
        final long dialogId;

        Key(int account, long dialogId) {
            this.account = account;
            this.dialogId = dialogId;
        }

        @Override public boolean equals(Object o) {
            if (!(o instanceof Key)) return false;
            Key k = (Key) o;
            return k.account == account && k.dialogId == dialogId;
        }

        @Override public int hashCode() {
            return 31 * account + Long.hashCode(dialogId);
        }
    }

    /** @return the ids that were not already marked (to notify the UI about). */
    public synchronized List<Integer> mark(int account, long dialogId, Collection<Integer> ids) {
        List<Integer> added = new ArrayList<>();
        if (ids == null || ids.isEmpty()) return added;
        Key k = new Key(account, dialogId);
        Set<Integer> set = byDialog.get(k);
        if (set == null) {
            set = new HashSet<>();
            byDialog.put(k, set);
        }
        for (Integer id : ids) {
            if (id != null && set.add(id)) added.add(id);
        }
        return added;
    }

    public synchronized boolean isDeleted(int account, long dialogId, int messageId) {
        Set<Integer> set = byDialog.get(new Key(account, dialogId));
        return set != null && set.contains(messageId);
    }

    /** Forget a whole dialog (history cleared by the user, chat deleted). */
    public synchronized void clearDialog(int account, long dialogId) {
        byDialog.remove(new Key(account, dialogId));
    }

    /** Forget ids the user removed themselves, e.g. "delete for me" on a kept message. */
    public synchronized void unmark(int account, long dialogId, Collection<Integer> ids) {
        Set<Integer> set = byDialog.get(new Key(account, dialogId));
        if (set == null || ids == null) return;
        set.removeAll(ids);
        if (set.isEmpty()) byDialog.remove(new Key(account, dialogId));
    }

    /** Forget everything (history purge). */
    public synchronized void clearAll() {
        byDialog.clear();
    }

    public synchronized int count(int account, long dialogId) {
        Set<Integer> set = byDialog.get(new Key(account, dialogId));
        return set == null ? 0 : set.size();
    }

    public synchronized int size() {
        int n = 0;
        for (Set<Integer> s : byDialog.values()) n += s.size();
        return n;
    }
}
