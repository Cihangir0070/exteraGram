/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.download;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;

import com.cdsoftware.ultimate.config.UltimateConfig;

import com.cdsoftware.ultimate.download.DownloadPlan.Kind;
import com.cdsoftware.ultimate.transfer.TransferPlan;
import com.cdsoftware.ultimate.transfer.TransferService;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Download Centre: downloads every photo / video / file / song of one chat
 * (optionally only recent ones) with Telegram's FileLoader and saves them to
 * the gallery, Downloads or Music. Media in chats with "restrict saving
 * content" is never downloaded. Runs as a job with pause / resume, kept alive
 * by {@link TransferService}.
 * <p>
 * Settings honoured (UltimateConfig): downloadMaxParallel (files in flight per job),
 * downloadAutoRetry (attempts per file, exponential backoff), downloadSkipDuplicates
 * (persistent per-chat record of saved message ids, so restarting a job or
 * "download new media" never saves the same file twice) and downloadTreeUri
 * (user-chosen folder via the Storage Access Framework instead of Gallery/Downloads).
 */
public final class DownloadCenter implements NotificationCenter.NotificationCenterDelegate {

    public enum Status { RUNNING, PAUSED, DONE, ERROR }

    public static final class Job {
        public String id;
        public int account;
        public long dialogId;
        public EnumSet<Kind> kinds = EnumSet.allOf(Kind.class);
        public int fromDate;
        public final Map<Kind, Integer> cursors = new HashMap<>();
        /** At most this many files of each kind, newest first (0 = all). */
        public int perKindLimit;
        /** Files of each kind already handed to the downloader under {@link #perKindLimit}. */
        public final Map<Kind, Integer> taken = new HashMap<>();
        public int saved;
        public int failed;
        public volatile Status status = Status.PAUSED;
        public String error;
        public volatile String current;
        /** Set when the job is deleted; in-flight files are then not saved. */
        volatile boolean removed;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id).put("account", account).put("dialog", dialogId).put("fromDate", fromDate)
                    .put("saved", saved).put("failed", failed).put("status", status.name())
                    .put("error", error == null ? "" : error);
            JSONArray k = new JSONArray();
            for (Kind x : kinds) k.put(x.name());
            o.put("kinds", k);
            JSONObject c = new JSONObject();
            for (Map.Entry<Kind, Integer> e : cursors.entrySet()) c.put(e.getKey().name(), e.getValue());
            o.put("cursors", c);
            o.put("perKindLimit", perKindLimit);
            JSONObject t = new JSONObject();
            for (Map.Entry<Kind, Integer> e : taken.entrySet()) t.put(e.getKey().name(), e.getValue());
            o.put("taken", t);
            return o;
        }

        static Job fromJson(JSONObject o) {
            Job j = new Job();
            j.id = o.optString("id");
            j.account = o.optInt("account");
            j.dialogId = o.optLong("dialog");
            j.fromDate = o.optInt("fromDate");
            j.perKindLimit = o.optInt("perKindLimit");
            JSONObject t = o.optJSONObject("taken");
            if (t != null) {
                for (Kind x : Kind.values()) if (t.has(x.name())) j.taken.put(x, t.optInt(x.name()));
            }
            j.saved = o.optInt("saved");
            j.failed = o.optInt("failed");
            try {
                j.status = Status.valueOf(o.optString("status", "PAUSED"));
            } catch (IllegalArgumentException e) {
                j.status = Status.PAUSED;
            }
            if (j.status == Status.RUNNING) j.status = Status.PAUSED;
            j.error = o.optString("error", "");
            if (j.error.isEmpty()) j.error = null;
            JSONArray k = o.optJSONArray("kinds");
            if (k != null) {
                j.kinds = EnumSet.noneOf(Kind.class);
                for (int i = 0; i < k.length(); i++) {
                    try {
                        j.kinds.add(Kind.valueOf(k.optString(i)));
                    } catch (IllegalArgumentException ignore) {
                    }
                }
            }
            JSONObject c = o.optJSONObject("cursors");
            if (c != null) {
                for (Kind x : Kind.values()) if (c.has(x.name())) j.cursors.put(x, c.optInt(x.name()));
            }
            return j;
        }

        /** Kinds not finished yet, in a fixed order. */
        List<Kind> pendingKinds() {
            List<Kind> out = new ArrayList<>();
            for (Kind k : Kind.values()) {
                if (kinds.contains(k) && cursors.getOrDefault(k, 0) != -1) out.add(k);
            }
            return out;
        }
    }

    private static final String PREFS = "ultimate_downloads";
    private static final int PAGE = 50;
    private static final long FILE_TIMEOUT_MIN = 30;
    /** Longer flood waits stop the job with a message instead of sleeping for hours. */
    private static final int MAX_FLOOD_SLEEP_SEC = 15 * 60;
    private static final String SAVED_PREFS = "ultimate_downloads_saved";

    private static DownloadCenter instance;
    private final List<Job> jobs = new ArrayList<>();
    /** One waiter per FileLoader attach name; messages sharing a file share the wait. */
    private final Map<String, Waiter> waiting = new ConcurrentHashMap<>();
    private final Object savedLock = new Object();

    private static final class Waiter {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile boolean ok;
        final AtomicInteger users = new AtomicInteger();
    }
    private final boolean[] observing = new boolean[16];

    public static synchronized DownloadCenter get() {
        if (instance == null) {
            instance = new DownloadCenter();
            instance.load();
        }
        return instance;
    }

    public synchronized List<Job> jobs() {
        return new ArrayList<>(jobs);
    }

    public synchronized boolean anyRunning() {
        for (Job j : jobs) if (j.status == Status.RUNNING) return true;
        return false;
    }

    public synchronized Job create(int account, long dialogId) {
        Job j = new Job();
        j.id = Long.toHexString(Utilities.random.nextLong());
        j.account = account;
        j.dialogId = dialogId;
        jobs.add(0, j);
        save();
        return j;
    }

    public synchronized void remove(Job j) {
        j.removed = true;
        j.status = Status.PAUSED;
        jobs.remove(j);
        save();
        changed();
    }

    public synchronized void pause(Job j) {
        if (j.status == Status.RUNNING) j.status = Status.PAUSED;
        save();
        changed();
    }

    /** Settings changed: forget progress so the new filters apply from the newest message. */
    public synchronized void resetProgress(Job j) {
        j.cursors.clear();
        j.taken.clear();
        j.saved = 0;
        j.failed = 0;
        j.error = null;
        if (j.status != Status.RUNNING) j.status = Status.PAUSED;
        save();
        changed();
    }

    public synchronized void start(Job j) {
        if (j.status == Status.RUNNING) return;
        j.status = Status.RUNNING;
        j.error = null;
        if (j.pendingKinds().isEmpty()) j.cursors.clear(); // finished earlier: look again for new media
        save();
        changed();
        ensureObserver(j.account);
        Thread t = new Thread(() -> run(j), "UltimateDownloads");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
        TransferService.ensureRunning();
    }

    private void run(Job j) {
        MessagesController mc = MessagesController.getInstance(j.account);
        try {
            TLRPC.Chat chat = j.dialogId < 0 ? mc.getChat(-j.dialogId) : null;
            if (chat != null && chat.noforwards) {
                fail(j, "Bu sohbette içerik kaydetme kısıtlı; medya indirilemez.");
                return;
            }
            TLRPC.InputPeer peer = mc.getInputPeer(j.dialogId);
            if (peer == null || peer instanceof TLRPC.TL_inputPeerEmpty) {
                fail(j, "Sohbet bulunamadı. Bir kez açıp tekrar dene.");
                return;
            }
            for (Kind kind : j.pendingKinds()) {
                while (j.status == Status.RUNNING) {
                    int cursor = j.cursors.getOrDefault(kind, 0);
                    TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
                    req.peer = peer;
                    req.q = "";
                    req.filter = filterFor(kind);
                    req.min_date = j.fromDate;
                    req.offset_id = DownloadPlan.nextOffset(cursor);
                    req.limit = PAGE;
                    Result r = call(j.account, req);
                    if (r.floodWait > 0) {
                        if (r.floodWait > MAX_FLOOD_SLEEP_SEC) {
                            fail(j, "Telegram " + (r.floodWait / 60) + " dakika beklemeni istiyor. Sonra devam et.");
                            return;
                        }
                        sleep(r.floodWait * 1000L);
                        continue;
                    }
                    if (r.error != null) {
                        fail(j, "Medya listesi alınamadı: " + r.error);
                        return;
                    }
                    TLRPC.messages_Messages res = (TLRPC.messages_Messages) r.response;
                    mc.putUsers(res.users, false);
                    mc.putChats(res.chats, false);
                    if (res.messages.isEmpty()) {
                        synchronized (this) {
                            j.cursors.put(kind, -1); // this kind is complete
                            save();
                        }
                        break;
                    }
                    int pageMin = 0;
                    List<TLRPC.Message> todo = new ArrayList<>();
                    boolean skipDup = UltimateConfig.getDownloadSkipDuplicates();
                    Set<String> done = skipDup ? savedIds(j) : null;
                    for (TLRPC.Message m : res.messages) {
                        pageMin = pageMin == 0 ? m.id : Math.min(pageMin, m.id);
                        if (m.noforwards) continue; // protected content stays protected
                        if (done != null && done.contains(Integer.toString(m.id))) continue;
                        todo.add(m);
                    }
                    boolean limitReached = false;
                    if (j.perKindLimit > 0) {
                        int room = j.perKindLimit - j.taken.getOrDefault(kind, 0);
                        if (todo.size() >= room) {
                            todo = new ArrayList<>(todo.subList(0, Math.max(0, room)));
                            limitReached = true;
                        }
                    }
                    if (!processPage(j, kind, todo)) return; // paused or removed: keep the cursor
                    if (j.status != Status.RUNNING) return;
                    synchronized (this) {
                        if (j.perKindLimit > 0) j.taken.put(kind, j.taken.getOrDefault(kind, 0) + todo.size());
                        j.cursors.put(kind, limitReached ? -1 : DownloadPlan.advance(cursor, pageMin));
                        save();
                    }
                    if (limitReached) break; // the newest N of this kind are done
                }
                if (j.status != Status.RUNNING) return;
            }
            synchronized (this) {
                j.status = Status.DONE;
                j.current = null;
                save();
            }
            changed();
        } catch (Throwable e) {
            FileLog.e(e);
            fail(j, e.getMessage());
        }
    }

    private boolean downloadAndSave(Job j, Kind kind, TLRPC.Message m) {
        FileLoader loader = FileLoader.getInstance(j.account);
        MessageObject mo = new MessageObject(j.account, m, false, false);
        File file = loader.getPathToMessage(m);
        String attachName = mo.getFileName();
        TLRPC.Document doc = MessageObject.getDocument(m);
        j.current = doc != null ? FileLoader.getDocumentFileName(doc) : attachName;
        changed();
        if (file == null || !file.exists() || file.length() == 0) {
            if (attachName == null || attachName.isEmpty()) return false;
            Waiter w = waiting.computeIfAbsent(attachName, k -> new Waiter());
            boolean first = w.users.getAndIncrement() == 0;
            try {
                if (first) {
                    if (doc != null) {
                        loader.loadFile(doc, mo, FileLoader.PRIORITY_NORMAL, 0);
                    } else if (m.media != null && m.media.photo != null) {
                        TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(m.media.photo.sizes, AndroidUtilities.getPhotoSize());
                        if (size == null) return false;
                        loader.loadFile(ImageLocation.getForPhoto(size, m.media.photo), mo, "jpg", FileLoader.PRIORITY_NORMAL, 0);
                    } else {
                        return false;
                    }
                }
                boolean finished;
                try {
                    finished = w.latch.await(FILE_TIMEOUT_MIN, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    finished = false;
                }
                if (!finished || !w.ok) return false;
            } finally {
                if (w.users.decrementAndGet() == 0) waiting.remove(attachName, w);
            }
            file = loader.getPathToMessage(m);
            if (file == null || !file.exists()) return false;
        }
        if (j.removed || j.status != Status.RUNNING) return false;
        String ext = kind == Kind.PHOTO ? "jpg" : kind == Kind.VIDEO ? "mp4" : "";
        String name = DownloadPlan.safeName(doc != null ? FileLoader.getDocumentFileName(doc) : null, "montengram_" + m.id, ext);
        String mime = doc != null && doc.mime_type != null ? doc.mime_type : (kind == Kind.PHOTO ? "image/jpeg" : "");
        String treeUri = UltimateConfig.getDownloadTreeUri();
        if (treeUri != null && !treeUri.isEmpty()) {
            return saveToTree(file, Uri.parse(treeUri), name, mime.isEmpty() ? "application/octet-stream" : mime);
        }
        CountDownLatch saved = new CountDownLatch(1);
        AtomicReference<Boolean> ok = new AtomicReference<>(false);
        final File source = file;
        AndroidUtilities.runOnUIThread(() -> MediaController.saveFile(source.getAbsolutePath(), ApplicationLoader.applicationContext,
                DownloadPlan.saveType(kind), name, mime, uri -> {
                    ok.set(uri != null);
                    saved.countDown();
                }, false));
        try {
            saved.await(2, TimeUnit.MINUTES);
        } catch (InterruptedException ignore) {
        }
        return Boolean.TRUE.equals(ok.get());
    }

    /**
     * Downloads one page of messages with up to downloadMaxParallel files in flight.
     *
     * @return false if the job was paused or removed before the page finished
     *         (the cursor is then not advanced, and already saved files are
     *         skipped next time through the saved-id record)
     */
    private boolean processPage(Job j, Kind kind, List<TLRPC.Message> todo) {
        if (todo.isEmpty()) return j.status == Status.RUNNING;
        int parallel = Math.max(1, Math.min(6, UltimateConfig.getDownloadMaxParallel()));
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(parallel, todo.size()), r -> {
            Thread t = new Thread(r, "UltimateDownloadsWorker");
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (TLRPC.Message m : todo) {
                futures.add(pool.submit(() -> {
                    if (j.removed || j.status != Status.RUNNING) return;
                    // "Sadece Wi-Fi" and the daily mobile data limit
                    if (!com.cdsoftware.ultimate.net.NetGuard.waitUntilAllowed(
                            () -> !j.removed && j.status == Status.RUNNING, n -> { j.current = n; changed(); })) {
                        return;
                    }
                    boolean ok = downloadWithRetry(j, kind, m);
                    if (j.removed) return;
                    if (ok) {
                        markSaved(j, m.id);
                        com.cdsoftware.ultimate.net.NetGuard.account(fileBytes(m));
                    }
                    synchronized (DownloadCenter.this) {
                        if (ok) j.saved++;
                        else if (j.status == Status.RUNNING) j.failed++;
                        save();
                    }
                    changed();
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception e) {
                    FileLog.e(e);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return !j.removed && j.status == Status.RUNNING;
    }

    private static long fileBytes(TLRPC.Message m) {
        TLRPC.Document doc = MessageObject.getDocument(m);
        if (doc != null) return doc.size;
        if (m.media != null && m.media.photo != null) {
            TLRPC.PhotoSize s = FileLoader.getClosestPhotoSizeWithSize(m.media.photo.sizes, AndroidUtilities.getPhotoSize());
            if (s != null) return s.size;
        }
        return 0;
    }

    private boolean downloadWithRetry(Job j, Kind kind, TLRPC.Message m) {
        int attempts = 1 + Math.max(0, Math.min(5, UltimateConfig.getDownloadAutoRetry()));
        long backoff = 2000;
        for (int i = 0; i < attempts; i++) {
            if (j.removed || j.status != Status.RUNNING) return false;
            if (downloadAndSave(j, kind, m)) return true;
            if (i + 1 < attempts) {
                sleep(backoff);
                backoff = Math.min(backoff * 2, 60_000);
            }
        }
        return false;
    }

    /** Copies a downloaded file into the user-chosen SAF folder. */
    private static boolean saveToTree(File source, Uri tree, String name, String mime) {
        ContentResolver cr = ApplicationLoader.applicationContext.getContentResolver();
        try {
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            Uri target = DocumentsContract.createDocument(cr, parent, mime, name);
            if (target == null) return false;
            try (InputStream in = new FileInputStream(source); OutputStream out = cr.openOutputStream(target)) {
                if (out == null) return false;
                byte[] buf = new byte[64 * 1024];
                int r;
                while ((r = in.read(buf)) >= 0) out.write(buf, 0, r);
            }
            return true;
        } catch (Throwable e) {
            // folder removed or permission revoked
            FileLog.e(e);
            return false;
        }
    }

    private static String savedKey(Job j) {
        return "s_" + j.account + "_" + j.dialogId;
    }

    /** Message ids of this chat that Montegram already saved to the device. */
    private Set<String> savedIds(Job j) {
        synchronized (savedLock) {
            return new HashSet<>(savedPrefs().getStringSet(savedKey(j), new HashSet<>()));
        }
    }

    private void markSaved(Job j, int messageId) {
        synchronized (savedLock) {
            SharedPreferences p = savedPrefs();
            Set<String> set = new HashSet<>(p.getStringSet(savedKey(j), new HashSet<>()));
            if (set.add(Integer.toString(messageId))) {
                p.edit().putStringSet(savedKey(j), set).apply();
            }
        }
    }

    /** Forgets which files of a chat were saved (the "download again" action). */
    public void forgetSaved(Job j) {
        synchronized (savedLock) {
            savedPrefs().edit().remove(savedKey(j)).apply();
        }
    }

    private static SharedPreferences savedPrefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(SAVED_PREFS, Context.MODE_PRIVATE);
    }

    private static TLRPC.MessagesFilter filterFor(Kind kind) {
        switch (kind) {
            case PHOTO: return new TLRPC.TL_inputMessagesFilterPhotos();
            case VIDEO: return new TLRPC.TL_inputMessagesFilterVideo();
            case AUDIO: return new TLRPC.TL_inputMessagesFilterMusic();
            default: return new TLRPC.TL_inputMessagesFilterDocument();
        }
    }

    private void ensureObserver(int account) {
        if (account < 0 || account >= observing.length || observing[account]) return;
        observing[account] = true;
        AndroidUtilities.runOnUIThread(() -> {
            NotificationCenter nc = NotificationCenter.getInstance(account);
            nc.addObserver(this, NotificationCenter.fileLoaded);
            nc.addObserver(this, NotificationCenter.fileLoadFailed);
        });
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (args == null || args.length == 0 || !(args[0] instanceof String)) return;
        Waiter w = waiting.get((String) args[0]);
        if (w == null) return;
        w.ok = id == NotificationCenter.fileLoaded;
        w.latch.countDown();
    }

    private static final class Result {
        TLObject response;
        String error;
        int floodWait;
    }

    private static Result call(int account, TLObject req) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Result> out = new AtomicReference<>(new Result());
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> {
            Result r = new Result();
            if (error != null) {
                int wait = TransferPlan.floodWaitSeconds(error.text);
                if (wait > 0) r.floodWait = wait;
                else r.error = error.text;
            } else {
                r.response = response;
            }
            out.set(r);
            latch.countDown();
        });
        boolean done;
        try {
            done = latch.await(120, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            done = false;
        }
        if (!done) {
            Result r = new Result();
            r.error = "zaman aşımı";
            return r;
        }
        return out.get();
    }

    private synchronized void fail(Job j, String message) {
        j.status = Status.ERROR;
        j.error = message;
        j.current = null;
        save();
        changed();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignore) {
        }
    }

    private void changed() {
        AndroidUtilities.runOnUIThread(() -> NotificationCenter.getGlobalInstance()
                .postNotificationName(NotificationCenter.ultimateTransferChanged));
    }

    private synchronized void load() {
        try {
            JSONArray arr = new JSONArray(prefs().getString("jobs", "[]"));
            for (int i = 0; i < arr.length(); i++) jobs.add(Job.fromJson(arr.getJSONObject(i)));
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private synchronized void save() {
        try {
            JSONArray arr = new JSONArray();
            for (Job j : jobs) arr.put(j.toJson());
            prefs().edit().putString("jobs", arr.toString()).apply();
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
