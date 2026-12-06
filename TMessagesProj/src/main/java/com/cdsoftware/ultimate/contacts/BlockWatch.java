/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.contacts;

import android.content.Context;
import android.content.SharedPreferences;

import com.cdsoftware.ultimate.config.UltimateConfig;
import com.cdsoftware.ultimate.contacts.BlockGuess.Seen;
import com.cdsoftware.ultimate.contacts.BlockGuess.Verdict;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ContactsController;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.Vector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * "Beni engelleyenler": remembers how each contact / private chat partner looked (last seen, photo)
 * and flags people who switched to the blocked look. Uses only data Telegram already gives the client
 * (users.getUsers, 100 users per request, a few requests per scan, at most every 12 hours in the background).
 */
public final class BlockWatch {

    public static final class Entry {
        public final long userId;
        public final Verdict verdict;
        public final long since;

        Entry(long userId, Verdict verdict, long since) {
            this.userId = userId;
            this.verdict = verdict;
            this.since = since;
        }
    }

    private static final String PREFS = "ult_blockwatch";
    private static final long AUTO_INTERVAL = 12L * 60 * 60 * 1000;
    /** After a failed scan (network, flood wait) try again this soon instead of in 12 h. */
    private static final long RETRY_INTERVAL = 30L * 60 * 1000;
    /** While the app stays open, check every hour whether an account is due. */
    private static final long TICK = 60L * 60 * 1000;
    private static final int MAX_USERS = 5000;
    private static final long REQUEST_GAP_MS = 1200;
    private static volatile boolean ticking;

    private static volatile boolean scanning;

    public static boolean isScanning() {
        return scanning;
    }

    public static Seen seenOf(TLRPC.User user) {
        TLRPC.UserStatus s = user.status;
        if (s == null || s instanceof TLRPC.TL_userStatusEmpty) return Seen.EMPTY;
        if (s instanceof TLRPC.TL_userStatusOnline || s instanceof TLRPC.TL_userStatusOffline) return Seen.VISIBLE;
        return Seen.HIDDEN;
    }

    public static boolean hasPhoto(TLRPC.User user) {
        return user.photo != null && !(user.photo instanceof TLRPC.TL_userProfilePhotoEmpty);
    }

    private static boolean skip(TLRPC.User user) {
        return user == null || user.self || user.bot || user.support || UserObject.isDeleted(user) || UserObject.isService(user.id);
    }

    /**
     * Called shortly after start. Scans every logged-in account that is due
     * (12 h after its last successful scan, 30 min after a failed one) and keeps
     * checking hourly while the app is running.
     */
    public static void autoScanLater() {
        if (ticking) return;
        ticking = true;
        AndroidUtilities.runOnUIThread(BlockWatch::tick, 90_000);
    }

    private static void tick() {
        try {
            if (UltimateConfig.getBlockWatch() && !scanning) {
                long now = System.currentTimeMillis();
                for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
                    if (!UserConfig.getInstance(account).isClientActivated()) continue;
                    if (now < prefs().getLong("next_" + account, 0)) continue;
                    if (now - prefs().getLong("last_" + account, 0) < AUTO_INTERVAL) continue;
                    scan(account); // one account at a time; the next tick takes the next one
                    break;
                }
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
        AndroidUtilities.runOnUIThread(BlockWatch::tick, scanning ? 5 * 60_000 : TICK);
    }

    /** Refreshes users from the server and updates the flags. Must be called on the UI thread. */
    public static void scan(int account) {
        if (scanning) return;
        MessagesController mc = MessagesController.getInstance(account);
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (TLRPC.TL_contact c : new ArrayList<>(ContactsController.getInstance(account).contacts)) ids.add(c.user_id);
        for (TLRPC.Dialog d : new ArrayList<>(mc.dialogsUsersOnly)) if (d.id > 0) ids.add(d.id);

        // First remember how the cached copies look: if the cache still shows them visible,
        // and the fresh copy does not, that is the block pattern.
        SharedPreferences.Editor ed = prefs().edit();
        ArrayList<TLRPC.InputUser> inputs = new ArrayList<>();
        for (long id : ids) {
            TLRPC.User u = mc.getUser(id);
            if (skip(u)) continue;
            String key = key(account, id);
            int prev = prefs().getInt(key, -1);
            if (prev < 0) ed.putInt(key, BlockGuess.snapshot(seenOf(u), hasPhoto(u)));
            TLRPC.InputUser in = mc.getInputUser(u);
            if (in != null && !(in instanceof TLRPC.TL_inputUserEmpty)) inputs.add(in);
            if (inputs.size() >= MAX_USERS) break;
        }
        ed.apply();
        scanning = true;
        notifyChanged();
        fetch(account, inputs, 0);
    }

    private static void fetch(int account, ArrayList<TLRPC.InputUser> inputs, int from) {
        if (from >= inputs.size()) {
            finish(account, true, 0);
            return;
        }
        TLRPC.TL_users_getUsers req = new TLRPC.TL_users_getUsers();
        req.id.addAll(inputs.subList(from, Math.min(from + 100, inputs.size())));
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (response instanceof Vector) {
                ArrayList<TLRPC.User> users = new ArrayList<>();
                for (Object o : ((Vector<?>) response).objects) if (o instanceof TLRPC.User) users.add((TLRPC.User) o);
                MessagesController.getInstance(account).putUsers(users, false);
                record(account, users);
                AndroidUtilities.runOnUIThread(() -> fetch(account, inputs, from + 100), REQUEST_GAP_MS);
            } else {
                // flood wait or network error: keep what we have and retry soon,
                // without counting this as a completed scan
                int wait = error != null ? com.cdsoftware.ultimate.transfer.TransferPlan.floodWaitSeconds(error.text) : 0;
                finish(account, false, wait);
            }
        }));
    }

    private static void record(int account, List<TLRPC.User> users) {
        SharedPreferences p = prefs();
        SharedPreferences.Editor ed = p.edit();
        long now = System.currentTimeMillis();
        for (TLRPC.User u : users) {
            if (skip(u)) continue;
            String key = key(account, u.id);
            int prev = p.getInt(key, -1);
            Seen seen = seenOf(u);
            boolean photo = hasPhoto(u);
            Verdict v = BlockGuess.judge(prev, seen, photo, false);
            String vKey = "v" + key;
            if (v == Verdict.NONE) {
                ed.remove(vKey).remove("t" + key);
            } else {
                int old = p.getInt(vKey, 0);
                if (old != v.ordinal() || !p.contains("t" + key)) ed.putLong("t" + key, now);
                ed.putInt(vKey, v.ordinal());
            }
            ed.putInt(key, BlockGuess.merge(prev, seen, photo));
        }
        ed.apply();
    }

    private static void finish(int account, boolean success, int floodWaitSeconds) {
        long now = System.currentTimeMillis();
        SharedPreferences.Editor ed = prefs().edit();
        if (success) {
            ed.putLong("last_" + account, now).remove("next_" + account);
        } else {
            ed.putLong("next_" + account, now + Math.max(RETRY_INTERVAL, floodWaitSeconds * 1000L));
        }
        ed.apply();
        scanning = false;
        notifyChanged();
    }

    /** Flagged users, most likely and newest first. */
    public static List<Entry> results(int account) {
        SharedPreferences p = prefs();
        String prefix = "va" + account + "_";
        ArrayList<Entry> out = new ArrayList<>();
        for (String k : p.getAll().keySet()) {
            if (!k.startsWith(prefix)) continue;
            try {
                long id = Long.parseLong(k.substring(prefix.length()));
                int v = p.getInt(k, 0);
                if (v <= 0 || v >= Verdict.values().length) continue;
                out.add(new Entry(id, Verdict.values()[v], p.getLong("t" + k.substring(1), 0)));
            } catch (Exception ignore) {
            }
        }
        Collections.sort(out, (a, b) -> a.verdict != b.verdict ? b.verdict.compareTo(a.verdict) : Long.compare(b.since, a.since));
        return out;
    }

    public static long lastScan(int account) {
        return prefs().getLong("last_" + account, 0);
    }

    /** Count of "likely" flags newer than the last time the list was opened. */
    public static int unseenLikely(int account) {
        long seenAt = prefs().getLong("opened_" + account, 0);
        int n = 0;
        for (Entry e : results(account)) if (e.verdict == Verdict.LIKELY && e.since > seenAt) n++;
        return n;
    }

    public static void markOpened(int account) {
        prefs().edit().putLong("opened_" + account, System.currentTimeMillis()).apply();
    }

    private static String key(int account, long userId) {
        return "a" + account + "_" + userId;
    }

    private static void notifyChanged() {
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.ultimateTransferChanged);
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private BlockWatch() {}
}
