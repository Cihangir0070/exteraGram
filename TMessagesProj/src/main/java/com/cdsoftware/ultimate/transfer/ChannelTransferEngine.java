/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.transfer;

import android.content.Context;
import android.content.SharedPreferences;

import com.cdsoftware.ultimate.transfer.TransferPlan.Kind;
import com.cdsoftware.ultimate.transfer.TransferPlan.Msg;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs channel→channel transfers with messages.forwardMessages, oldest first,
 * resuming from the last processed id. Never copies a source with
 * "restrict saving content" (Chat.noforwards / Message.noforwards): those are
 * skipped by {@link TransferPlan.Filter} and a protected source stops the job.
 * Jobs run while the app process is alive; they persist and can be resumed.
 */
public final class ChannelTransferEngine {

    public enum Status { RUNNING, PAUSED, DONE, ERROR }

    public static final class Job {
        public String id;
        public int account;
        public long sourceId;
        public long targetId;
        public long topicId;
        public boolean dropAuthor = true;
        public boolean silent = true;
        public TransferPlan.Filter filter = new TransferPlan.Filter();
        public int lastId;
        public int sent;
        /** Messages Telegram refused one by one (deleted meanwhile, invalid); skipped, not fatal. */
        public int skipped;
        public volatile Status status = Status.PAUSED;
        public String error;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id).put("account", account).put("source", sourceId).put("target", targetId)
                    .put("topic", topicId).put("dropAuthor", dropAuthor).put("silent", silent)
                    .put("lastId", lastId).put("sent", sent).put("skipped", skipped).put("status", status.name())
                    .put("error", error == null ? "" : error)
                    .put("minSize", filter.minSize).put("maxSize", filter.maxSize)
                    .put("minDuration", filter.minDuration).put("maxDuration", filter.maxDuration)
                    .put("fromDate", filter.fromDate).put("toDate", filter.toDate);
            JSONArray kinds = new JSONArray();
            for (Kind k : filter.kinds) kinds.put(k.name());
            o.put("kinds", kinds);
            return o;
        }

        static Job fromJson(JSONObject o) {
            Job j = new Job();
            j.id = o.optString("id");
            j.account = o.optInt("account");
            j.sourceId = o.optLong("source");
            j.targetId = o.optLong("target");
            j.topicId = o.optLong("topic");
            j.dropAuthor = o.optBoolean("dropAuthor", true);
            j.silent = o.optBoolean("silent", true);
            j.lastId = o.optInt("lastId");
            j.sent = o.optInt("sent");
            j.skipped = o.optInt("skipped");
            try {
                j.status = Status.valueOf(o.optString("status", "PAUSED"));
            } catch (IllegalArgumentException e) {
                j.status = Status.PAUSED;
            }
            // A job that was running when the app died resumes only when the user says so.
            if (j.status == Status.RUNNING) j.status = Status.PAUSED;
            j.error = o.optString("error", "");
            if (j.error.isEmpty()) j.error = null;
            j.filter.minSize = o.optLong("minSize");
            j.filter.maxSize = o.optLong("maxSize");
            j.filter.minDuration = o.optInt("minDuration");
            j.filter.maxDuration = o.optInt("maxDuration");
            j.filter.fromDate = o.optInt("fromDate");
            j.filter.toDate = o.optInt("toDate");
            JSONArray kinds = o.optJSONArray("kinds");
            if (kinds != null) {
                EnumSet<Kind> set = EnumSet.noneOf(Kind.class);
                for (int i = 0; i < kinds.length(); i++) {
                    try {
                        set.add(Kind.valueOf(kinds.optString(i)));
                    } catch (IllegalArgumentException ignore) {
                    }
                }
                j.filter.kinds = set;
            }
            return j;
        }
    }

    private static final String PREFS = "ultimate_transfer";
    private static final int PAGE = 100;
    private static final long PAUSE_BETWEEN_BATCHES_MS = 1500;
    /** Longer flood waits stop the job with a message instead of sleeping for hours. */
    private static final int MAX_FLOOD_SLEEP_SEC = 15 * 60;
    /** forwardMessages flag for top_msg_id (forum topic), TL layer field flags.9. */
    private static final int FLAG_TOP_MSG_ID = 1 << 9;

    private static ChannelTransferEngine instance;
    private final List<Job> jobs = new ArrayList<>();

    public static synchronized ChannelTransferEngine get() {
        if (instance == null) {
            instance = new ChannelTransferEngine();
            instance.load();
        }
        return instance;
    }

    public synchronized List<Job> jobs() {
        return new ArrayList<>(jobs);
    }

    public synchronized Job create(int account, long sourceId, long targetId, long topicId) {
        Job j = new Job();
        j.id = Long.toHexString(Utilities.random.nextLong());
        j.account = account;
        j.sourceId = sourceId;
        j.targetId = targetId;
        j.topicId = topicId;
        // Duplicate prevention across jobs: continue where the last job for this pair stopped.
        for (Job other : jobs) {
            if (other.account == account && other.sourceId == sourceId && other.targetId == targetId && other.topicId == topicId) {
                j.lastId = Math.max(j.lastId, other.lastId);
            }
        }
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

    public synchronized void start(Job j) {
        if (j.status == Status.RUNNING) return;
        j.status = Status.RUNNING;
        j.error = null;
        save();
        changed();
        Thread t = new Thread(() -> run(j), "UltimateTransfer");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
        TransferService.ensureRunning();
    }

    private void run(Job j) {
        MessagesController mc = MessagesController.getInstance(j.account);
        try {
            TLRPC.Chat sourceChat = j.sourceId < 0 ? mc.getChat(-j.sourceId) : null;
            if (sourceChat != null && sourceChat.noforwards) {
                fail(j, "Bu kanal aktarıma kapalı (içerik kaydetme kısıtlı). Aktarılamaz.");
                return;
            }
            TLRPC.InputPeer from = mc.getInputPeer(j.sourceId);
            TLRPC.InputPeer to = mc.getInputPeer(j.targetId);
            if (from == null || from instanceof TLRPC.TL_inputPeerEmpty || to == null || to instanceof TLRPC.TL_inputPeerEmpty) {
                fail(j, "Kaynak veya hedef bulunamadı. İkisini de bir kez açıp tekrar dene.");
                return;
            }
            while (j.status == Status.RUNNING) {
                TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
                req.peer = from;
                req.offset_id = j.lastId + 1;
                req.add_offset = -PAGE;
                req.limit = PAGE;
                req.min_id = j.lastId;
                Result r = call(j.account, req);
                if (r.floodWait > 0) {
                    if (!floodSleep(j, r.floodWait)) return;
                    continue;
                }
                if (r.error != null) {
                    fail(j, "Geçmiş alınamadı: " + r.error);
                    return;
                }
                TLRPC.messages_Messages res = (TLRPC.messages_Messages) r.response;
                mc.putUsers(res.users, false);
                mc.putChats(res.chats, false);
                List<Msg> page = new ArrayList<>();
                for (TLRPC.Message m : res.messages) {
                    if (m.id > j.lastId) page.add(toMsg(m));
                }
                if (page.isEmpty()) {
                    finish(j);
                    return;
                }
                for (List<Integer> batch : TransferPlan.batches(page, j.filter, Collections.emptySet())) {
                    if (j.status != Status.RUNNING) return;
                    if (!forwardOrSkip(j, from, to, batch)) return;
                    // progress is saved per batch: pausing or a crash never re-sends this batch
                    synchronized (this) {
                        j.lastId = Math.max(j.lastId, Collections.max(batch));
                        save();
                    }
                    sleep(PAUSE_BETWEEN_BATCHES_MS);
                }
                synchronized (this) {
                    j.lastId = TransferPlan.maxId(page, j.lastId);
                    save();
                }
                changed();
            }
        } catch (Throwable e) {
            FileLog.e(e);
            fail(j, e.getMessage());
        }
    }

    /**
     * Forwards a batch; if Telegram rejects the batch because of one bad message,
     * retries the messages one by one and skips (counts) the ones it still refuses.
     *
     * @return false if the job must stop
     */
    private boolean forwardOrSkip(Job j, TLRPC.InputPeer from, TLRPC.InputPeer to, List<Integer> ids) {
        int res = forward(j, from, to, ids);
        if (res == FWD_OK) return true;
        if (res == FWD_STOP) return false;
        if (ids.size() == 1) {
            synchronized (this) {
                j.skipped++;
                save();
            }
            changed();
            return true;
        }
        for (Integer id : ids) {
            if (j.status != Status.RUNNING) return false;
            int one = forward(j, from, to, Collections.singletonList(id));
            if (one == FWD_STOP) return false;
            if (one == FWD_SKIP) {
                synchronized (this) {
                    j.skipped++;
                    save();
                }
                changed();
            }
            sleep(PAUSE_BETWEEN_BATCHES_MS / 3);
        }
        return true;
    }

    private static final int FWD_OK = 0, FWD_STOP = 1, FWD_SKIP = 2;

    /** Errors caused by individual messages, not by the job itself. */
    private static boolean isPerMessageError(String error) {
        return error.contains("MESSAGE_ID_INVALID") || error.contains("MESSAGE_IDS_EMPTY")
                || error.contains("RANDOM_ID_DUPLICATE") || error.contains("MEDIA_EMPTY")
                || error.contains("MESSAGE_EMPTY") || error.contains("GROUPED_MEDIA_INVALID");
    }

    private boolean floodSleep(Job j, int seconds) {
        if (seconds > MAX_FLOOD_SLEEP_SEC) {
            fail(j, "Telegram " + (seconds / 60) + " dakika beklemeni istiyor. Sonra Devam et'e bas.");
            return false;
        }
        sleep(seconds * 1000L);
        return j.status == Status.RUNNING;
    }

    /** @return FWD_OK, FWD_SKIP (per-message error) or FWD_STOP. Retries flood waits. */
    private int forward(Job j, TLRPC.InputPeer from, TLRPC.InputPeer to, List<Integer> ids) {
        while (j.status == Status.RUNNING) {
            TLRPC.TL_messages_forwardMessages req = new TLRPC.TL_messages_forwardMessages();
            req.from_peer = from;
            req.to_peer = to;
            req.id.addAll(ids);
            for (int i = 0; i < ids.size(); i++) req.random_id.add(Utilities.random.nextLong());
            req.drop_author = j.dropAuthor;
            req.silent = j.silent;
            if (j.topicId != 0) {
                req.top_msg_id = (int) j.topicId;
                req.flags |= FLAG_TOP_MSG_ID;
            }
            Result r = call(j.account, req);
            if (r.floodWait > 0) {
                if (!floodSleep(j, r.floodWait)) return FWD_STOP;
                continue;
            }
            if (r.error != null) {
                if (isPerMessageError(r.error)) {
                    return FWD_SKIP;
                }
                if (r.error.contains("FORWARDS_RESTRICTED") || r.error.contains("NOFORWARDS")) {
                    fail(j, "Bu kanal aktarıma kapalı (içerik kaydetme kısıtlı). Aktarılamaz.");
                } else {
                    fail(j, "Aktarım hatası: " + r.error);
                }
                return FWD_STOP;
            }
            if (r.response instanceof TLRPC.Updates) {
                MessagesController.getInstance(j.account).processUpdates((TLRPC.Updates) r.response, false);
            }
            synchronized (this) {
                j.sent += ids.size();
                save();
            }
            changed();
            return FWD_OK;
        }
        return FWD_STOP;
    }

    private static Msg toMsg(TLRPC.Message m) {
        boolean service = m instanceof TLRPC.TL_messageService || m.action != null;
        Kind kind;
        if (MessageObject.isStickerMessage(m)) kind = Kind.STICKER;
        else if (MessageObject.isGifMessage(m)) kind = Kind.GIF;
        else if (MessageObject.isRoundVideoMessage(m)) kind = Kind.ROUND;
        else if (MessageObject.isVoiceMessage(m)) kind = Kind.VOICE;
        else if (MessageObject.isMusicMessage(m)) kind = Kind.AUDIO;
        else if (MessageObject.isVideoMessage(m)) kind = Kind.VIDEO;
        else if (MessageObject.isPhoto(m)) kind = Kind.PHOTO;
        else if (MessageObject.getDocument(m) != null) kind = Kind.DOCUMENT;
        else if (m.media == null || m.media instanceof TLRPC.TL_messageMediaEmpty || m.media instanceof TLRPC.TL_messageMediaWebPage) kind = Kind.TEXT;
        else kind = Kind.OTHER;
        TLRPC.Document doc = MessageObject.getDocument(m);
        long size = doc != null ? doc.size : MessageObject.getMessageSize(m);
        int duration = doc != null ? (int) Math.round(MessageObject.getDocumentDuration(doc)) : 0;
        return new Msg(m.id, kind, size, duration, m.date, m.grouped_id, m.noforwards, service);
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
                r.error = error.text;
                r.floodWait = Math.max(0, TransferPlan.floodWaitSeconds(error.text));
                if (r.floodWait > 0) r.error = null;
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
            Thread.currentThread().interrupt();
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
        save();
        changed();
    }

    private synchronized void finish(Job j) {
        j.status = Status.DONE;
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
            String raw = prefs().getString("jobs", "[]");
            JSONArray arr = new JSONArray(raw);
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
