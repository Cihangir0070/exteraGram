/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.download;

import android.content.Context;
import android.content.SharedPreferences;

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
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Download Centre: downloads every photo / video / file / song of one chat
 * (optionally only recent ones) with Telegram's FileLoader and saves them to
 * the gallery, Downloads or Music. Media in chats with "restrict saving
 * content" is never downloaded. Runs as a job with pause / resume, kept alive
 * by {@link TransferService}.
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
        public int saved;
        public int failed;
        public volatile Status status = Status.PAUSED;
        public String error;
        public String current;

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
            return o;
        }

        static Job fromJson(JSONObject o) {
            Job j = new Job();
            j.id = o.optString("id");
            j.account = o.optInt("account");
            j.dialogId = o.optLong("dialog");
            j.fromDate = o.optInt("fromDate");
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

    private static DownloadCenter instance;
    private final List<Job> jobs = new ArrayList<>();
    private final Map<String, CountDownLatch> waiting = new ConcurrentHashMap<>();
    private final Map<String, Boolean> results = new ConcurrentHashMap<>();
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
                    for (TLRPC.Message m : res.messages) {
                        if (j.status != Status.RUNNING) return;
                        pageMin = pageMin == 0 ? m.id : Math.min(pageMin, m.id);
                        if (m.noforwards) continue; // protected content stays protected
                        boolean ok = downloadAndSave(j, kind, m);
                        synchronized (this) {
                            if (ok) j.saved++;
                            else j.failed++;
                            save();
                        }
                        changed();
                    }
                    synchronized (this) {
                        j.cursors.put(kind, DownloadPlan.advance(cursor, pageMin));
                        save();
                    }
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
            CountDownLatch latch = new CountDownLatch(1);
            waiting.put(attachName, latch);
            results.remove(attachName);
            if (doc != null) {
                loader.loadFile(doc, mo, FileLoader.PRIORITY_NORMAL, 0);
            } else if (m.media != null && m.media.photo != null) {
                TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(m.media.photo.sizes, AndroidUtilities.getPhotoSize());
                if (size == null) {
                    waiting.remove(attachName);
                    return false;
                }
                loader.loadFile(ImageLocation.getForPhoto(size, m.media.photo), mo, "jpg", FileLoader.PRIORITY_NORMAL, 0);
            } else {
                waiting.remove(attachName);
                return false;
            }
            boolean finished;
            try {
                finished = latch.await(FILE_TIMEOUT_MIN, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                finished = false;
            }
            waiting.remove(attachName);
            if (!finished || !Boolean.TRUE.equals(results.remove(attachName))) return false;
            file = loader.getPathToMessage(m);
            if (file == null || !file.exists()) return false;
        }
        String ext = kind == Kind.PHOTO ? "jpg" : kind == Kind.VIDEO ? "mp4" : "";
        String name = DownloadPlan.safeName(doc != null ? FileLoader.getDocumentFileName(doc) : null, "montengram_" + m.id, ext);
        String mime = doc != null && doc.mime_type != null ? doc.mime_type : (kind == Kind.PHOTO ? "image/jpeg" : "");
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
        String name = (String) args[0];
        CountDownLatch latch = waiting.get(name);
        if (latch == null) return;
        results.put(name, id == NotificationCenter.fileLoaded);
        latch.countDown();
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
