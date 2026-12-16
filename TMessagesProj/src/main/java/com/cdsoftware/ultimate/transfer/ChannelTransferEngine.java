/*
 * Montegram — based on exteraGram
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
import org.telegram.tgnet.tl.TL_forum;
import org.telegram.tgnet.tl.TL_update;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs channel→channel transfers with messages.forwardMessages, oldest first,
 * resuming from the last processed id. A source with "restrict saving content"
 * (Chat.noforwards) is only copied into a personal archive — Saved Messages or a
 * small private chat the user created — by downloading and re-uploading each
 * message ({@link PersonalArchiveCopier}); into any other target it stops the job.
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
        /** Only messages of this forum topic of the source (0 = whole source). */
        public int sourceTopicId;
        /** Forum clone: recreate the source's topics in the target and fill each one. */
        public boolean cloneTopics;
        /** Do not send a file whose name was already sent to this target. */
        public boolean skipSameName;
        /** Jobs created together from several sources share this id (empty = alone). */
        public String batch = "";
        /** "📁 Title" message before this source's content and a pinned "📑 İÇİNDEKİLER" index. */
        public boolean headings;
        /** Id of this source's "📁 Title" message in the target (0 = not sent yet). */
        public int headerMsgId;
        /** At most this many messages of each kind, oldest first (0 = all). */
        public int perKindLimit;
        /** Messages of each kind already queued under {@link #perKindLimit}. */
        public final Map<Kind, Integer> kindTaken = new HashMap<>();
        /** Data this job downloaded and uploaded itself (personal-archive copies). */
        public long bytesMoved;
        /** "Canlı aktarma": after finishing, look for new messages again every liveMinutes. */
        public boolean live;
        public int liveMinutes = 15;
        /** Forum clone: only these source topics (empty = all). */
        public final Set<Integer> onlyTopics = new HashSet<>();
        /** Source topic titles and colours of the current run (to find or reopen a target topic). */
        final transient Map<Integer, String> srcTitles = new HashMap<>();
        final transient Map<Integer, Integer> srcColours = new HashMap<>();
        /** Forum clone state: source topic id → target topic id (0 = General). */
        public final Map<Integer, Integer> topicMap = new TreeMap<>();
        /** Forum clone state: source topic id → last processed message id. */
        public final Map<Integer, Integer> topicLast = new HashMap<>();
        public volatile Status status = Status.PAUSED;
        /** Set while running: the source is protected, so messages are copied, not forwarded. */
        transient volatile boolean archiveCopy;
        public String error;
        /** Information that is not an error: a long flood wait, topics that were skipped. */
        public String note;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id).put("account", account).put("source", sourceId).put("target", targetId)
                    .put("topic", topicId).put("dropAuthor", dropAuthor).put("silent", silent)
                    .put("lastId", lastId).put("sent", sent).put("skipped", skipped).put("status", status.name())
                    .put("error", error == null ? "" : error).put("note", note == null ? "" : note)
                    .put("minSize", filter.minSize).put("maxSize", filter.maxSize)
                    .put("minDuration", filter.minDuration).put("maxDuration", filter.maxDuration)
                    .put("fromDate", filter.fromDate).put("toDate", filter.toDate);
            JSONArray kinds = new JSONArray();
            for (Kind k : filter.kinds) kinds.put(k.name());
            o.put("kinds", kinds);
            o.put("sourceTopic", sourceTopicId).put("cloneTopics", cloneTopics).put("skipSameName", skipSameName);
            o.put("batch", batch == null ? "" : batch);
            o.put("headings", headings).put("headerMsgId", headerMsgId);
            o.put("perKindLimit", perKindLimit);
            o.put("bytesMoved", bytesMoved).put("live", live).put("liveMinutes", liveMinutes);
            JSONObject taken = new JSONObject();
            for (Map.Entry<Kind, Integer> e : kindTaken.entrySet()) taken.put(e.getKey().name(), e.getValue());
            o.put("kindTaken", taken);
            o.put("onlyTopics", new JSONArray(new ArrayList<>(onlyTopics)));
            o.put("keywords", new JSONArray(filter.keywords));
            o.put("extensions", new JSONArray(new ArrayList<>(filter.extensions)));
            JSONObject map = new JSONObject();
            for (Map.Entry<Integer, Integer> e : topicMap.entrySet()) map.put(String.valueOf(e.getKey()), e.getValue());
            o.put("topicMap", map);
            JSONObject last = new JSONObject();
            for (Map.Entry<Integer, Integer> e : topicLast.entrySet()) last.put(String.valueOf(e.getKey()), e.getValue());
            o.put("topicLast", last);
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
            j.note = o.optString("note", "");
            if (j.note.isEmpty()) j.note = null;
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
            j.sourceTopicId = o.optInt("sourceTopic");
            j.cloneTopics = o.optBoolean("cloneTopics");
            j.skipSameName = o.optBoolean("skipSameName");
            j.batch = o.optString("batch", "");
            j.headings = o.optBoolean("headings");
            j.headerMsgId = o.optInt("headerMsgId");
            j.perKindLimit = o.optInt("perKindLimit");
            j.bytesMoved = o.optLong("bytesMoved");
            j.live = o.optBoolean("live");
            j.liveMinutes = o.optInt("liveMinutes", 15);
            JSONObject taken = o.optJSONObject("kindTaken");
            if (taken != null) {
                for (Kind k : Kind.values()) if (taken.has(k.name())) j.kindTaken.put(k, taken.optInt(k.name()));
            }
            JSONArray only = o.optJSONArray("onlyTopics");
            if (only != null) for (int i = 0; i < only.length(); i++) j.onlyTopics.add(only.optInt(i));
            JSONArray kw = o.optJSONArray("keywords");
            if (kw != null) for (int i = 0; i < kw.length(); i++) j.filter.keywords.add(kw.optString(i));
            JSONArray ext = o.optJSONArray("extensions");
            if (ext != null) for (int i = 0; i < ext.length(); i++) j.filter.extensions.add(ext.optString(i));
            readIntMap(o.optJSONObject("topicMap"), j.topicMap);
            readIntMap(o.optJSONObject("topicLast"), j.topicLast);
            return j;
        }

        private static void readIntMap(JSONObject o, Map<Integer, Integer> into) {
            if (o == null) return;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                try {
                    into.put(Integer.parseInt(k), o.optInt(k));
                } catch (NumberFormatException ignore) {
                }
            }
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
        return create(account, sourceId, 0, targetId, topicId);
    }

    public synchronized Job create(int account, long sourceId, int sourceTopicId, long targetId, long topicId) {
        // The same source → target pair again: reuse that transfer instead of a second
        // one (two clones of one forum into one target each opened every topic).
        for (Job other : jobs) {
            if (other.account == account && other.sourceId == sourceId && other.sourceTopicId == sourceTopicId
                    && other.targetId == targetId && other.topicId == topicId) {
                return other;
            }
        }
        Job j = new Job();
        j.sourceTopicId = sourceTopicId;
        j.id = Long.toHexString(Utilities.random.nextLong());
        j.account = account;
        j.sourceId = sourceId;
        j.targetId = targetId;
        j.topicId = topicId;
        // Duplicate prevention across jobs: continue where the last job for this pair stopped.
        for (Job other : jobs) {
            if (other.account == account && other.sourceId == sourceId && other.sourceTopicId == sourceTopicId
                    && other.targetId == targetId && other.topicId == topicId && !other.cloneTopics) {
                j.lastId = Math.max(j.lastId, other.lastId);
            }
        }
        jobs.add(0, j);
        save();
        return j;
    }

    /** Saves settings changed from the UI without pausing anything. */
    public synchronized void persist() {
        save();
        changed();
    }

    /** The job and every job created together with it (multi-source transfer). */
    public synchronized List<Job> group(Job j) {
        List<Job> out = new ArrayList<>();
        if (j.batch == null || j.batch.isEmpty()) {
            out.add(j);
            return out;
        }
        for (Job other : jobs) {
            if (j.batch.equals(other.batch)) out.add(other);
        }
        if (!out.contains(j)) out.add(j);
        return out;
    }

    /** Marks jobs as one multi-source group. */
    public synchronized void setBatch(List<Job> group) {
        String id = Long.toHexString(Utilities.random.nextLong());
        for (Job j : group) j.batch = id;
        save();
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
        j.note = null;
        save();
        changed();
        Thread t = new Thread(() -> run(j), "UltimateTransfer");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
        TransferService.ensureRunning();
    }

    /**
     * Starts a group. With headings the sources run one after another, so each
     * source's content stays under its own "📁 Title" message; otherwise all at once.
     */
    public synchronized void startGroup(Job j) {
        List<Job> g = group(j);
        if (g.isEmpty()) return;
        Job head = g.get(0);
        if (!head.headings || head.cloneTopics || g.size() == 1) {
            for (Job x : g) start(x);
            return;
        }
        Job first = null;
        for (Job x : g) {
            if (x.status != Status.DONE) {
                first = x;
                break;
            }
        }
        start(first != null ? first : head);
    }

    private synchronized void startNextInBatch(Job j) {
        List<Job> g = group(j);
        int i = g.indexOf(j);
        if (i >= 0 && i + 1 < g.size()) {
            Job next = g.get(i + 1);
            if (next.status != Status.RUNNING) start(next);
        }
    }

    private static String sourceTitle(Job j) {
        MessagesController mc = MessagesController.getInstance(j.account);
        String name;
        if (j.sourceId < 0) {
            TLRPC.Chat c = mc.getChat(-j.sourceId);
            name = c != null && c.title != null ? c.title : "Kanal";
        } else {
            TLRPC.User u = mc.getUser(j.sourceId);
            name = u != null ? org.telegram.messenger.UserObject.getUserName(u) : "Sohbet";
        }
        if (j.sourceTopicId > 0) {
            try {
                TLRPC.TL_forumTopic t = mc.getTopicsController().findTopic(-j.sourceId, j.sourceTopicId);
                if (t != null && t.title != null) name = name + " · " + t.title;
            } catch (Throwable ignore) {
            }
        }
        return name;
    }

    /**
     * Sends a text message; the part from {@code boldFrom} on is bold.
     *
     * @return its id in the target, or -1 if the job was failed
     */
    private int sendText(Job j, TLRPC.InputPeer to, int topic, String text, int boldFrom, List<TLRPC.MessageEntity> entities) {
        while (j.status == Status.RUNNING) {
            TLRPC.TL_messages_sendMessage req = new TLRPC.TL_messages_sendMessage();
            req.peer = to;
            req.message = text;
            req.random_id = Utilities.random.nextLong();
            req.silent = j.silent;
            req.no_webpage = true;
            if (entities != null) {
                req.entities.addAll(entities);
            } else if (boldFrom >= 0 && boldFrom < text.length()) {
                TLRPC.TL_messageEntityBold b = new TLRPC.TL_messageEntityBold();
                b.offset = boldFrom;
                b.length = text.length() - boldFrom;
                req.entities.add(b);
            }
            if (!req.entities.isEmpty()) req.flags |= 8;
            if (topic != 0) {
                TLRPC.TL_inputReplyToMessage r = new TLRPC.TL_inputReplyToMessage();
                r.reply_to_msg_id = topic;
                r.top_msg_id = topic;
                r.flags |= 1;
                req.reply_to = r;
                req.flags |= 1;
            }
            Result r = call(j.account, req);
            if (r.floodWait > 0) {
                if (!floodSleep(j, r.floodWait)) return -1;
                continue;
            }
            if (r.error != null) {
                fail(j, "Başlık mesajı gönderilemedi: " + r.error);
                return -1;
            }
            int id = sentId(j.account, r.response);
            if (id <= 0) {
                fail(j, "Başlık mesajı gönderildi ama numarası alınamadı.");
                return -1;
            }
            return id;
        }
        return -1;
    }

    /**
     * Id of the message (or new forum topic) a request created. The updates are read
     * before they are handed to processUpdates, which consumes the id updates.
     */
    private static int sentId(int account, TLObject response) {
        if (response instanceof TLRPC.TL_updateShortSentMessage) {
            return ((TLRPC.TL_updateShortSentMessage) response).id;
        }
        if (!(response instanceof TLRPC.Updates)) return -1;
        TLRPC.Updates u = (TLRPC.Updates) response;
        int id = -1;
        for (TLRPC.Update up : new ArrayList<>(u.updates)) {
            if (up instanceof TL_update.TL_updateMessageID) {
                id = ((TL_update.TL_updateMessageID) up).id;
                break;
            }
        }
        if (id <= 0) {
            // fallback: the new message itself (for a topic, its "topic created" service message)
            for (TLRPC.Update up : new ArrayList<>(u.updates)) {
                TLRPC.Message m = null;
                if (up instanceof TL_update.TL_updateNewChannelMessage) m = ((TL_update.TL_updateNewChannelMessage) up).message;
                else if (up instanceof TL_update.TL_updateNewMessage) m = ((TL_update.TL_updateNewMessage) up).message;
                if (m != null && m.id > 0) {
                    id = m.id;
                    if (m.action instanceof TLRPC.TL_messageActionTopicCreate) break;
                }
            }
        }
        MessagesController.getInstance(account).processUpdates(u, false);
        return id;
    }

    /**
     * Writes (or edits) the pinned "📑 İÇİNDEKİLER" message of the target: one line per
     * source, linked to its "📁 Title" message. Best effort — never fails the job.
     */
    private void updateIndex(Job j, TLRPC.InputPeer to) {
        try {
            List<Job> list = new ArrayList<>();
            synchronized (this) {
                for (Job x : jobs) {
                    if (x.account == j.account && x.targetId == j.targetId && x.topicId == j.topicId
                            && x.headings && !x.cloneTopics && x.headerMsgId > 0) list.add(x);
                }
            }
            if (list.isEmpty()) return;
            Collections.sort(list, (a, b) -> Integer.compare(a.headerMsgId, b.headerMsgId));
            MessagesController mc = MessagesController.getInstance(j.account);
            String linkBase = null;
            if (j.targetId < 0) {
                TLRPC.Chat t = mc.getChat(-j.targetId);
                String username = t != null ? org.telegram.messenger.ChatObject.getPublicUsername(t) : null;
                linkBase = username != null && !username.isEmpty()
                        ? "https://t.me/" + username + "/" : "https://t.me/c/" + (-j.targetId) + "/";
            }
            StringBuilder sb = new StringBuilder("📑 İÇİNDEKİLER\n");
            List<TLRPC.MessageEntity> entities = new ArrayList<>();
            TLRPC.TL_messageEntityBold head = new TLRPC.TL_messageEntityBold();
            head.offset = 0;
            head.length = sb.length() - 1;
            entities.add(head);
            int n = 1;
            for (Job x : list) {
                sb.append('\n').append(n++).append(". ");
                String title = sourceTitle(x);
                int start = sb.length();
                sb.append(title);
                if (linkBase != null) {
                    TLRPC.TL_messageEntityTextUrl link = new TLRPC.TL_messageEntityTextUrl();
                    link.offset = start;
                    link.length = title.length();
                    link.url = linkBase + x.headerMsgId;
                    entities.add(link);
                }
            }
            String text = sb.length() > 4000 ? sb.substring(0, 4000) : sb.toString();
            if (text.length() < sb.length()) {
                List<TLRPC.MessageEntity> kept = new ArrayList<>();
                for (TLRPC.MessageEntity e : entities) if (e.offset + e.length <= text.length()) kept.add(e);
                entities = kept;
            }

            String key = "index_" + j.account + "_" + j.targetId + "_" + j.topicId;
            int indexId = prefs().getInt(key, 0);
            if (indexId > 0) {
                TLRPC.TL_messages_editMessage edit = new TLRPC.TL_messages_editMessage();
                edit.peer = to;
                edit.id = indexId;
                edit.message = text;
                edit.flags |= 2048;
                edit.no_webpage = true;
                edit.entities.addAll(entities);
                edit.flags |= 8;
                Result r = call(j.account, edit);
                if (r.error == null && r.floodWait == 0) {
                    if (r.response instanceof TLRPC.Updates) mc.processUpdates((TLRPC.Updates) r.response, false);
                    return;
                }
                if (r.error != null && r.error.contains("MESSAGE_NOT_MODIFIED")) return;
                if (r.floodWait > 0) return; // next finished source will try again
                indexId = 0; // deleted meanwhile: write a new one
            }
            TLRPC.TL_messages_sendMessage req = new TLRPC.TL_messages_sendMessage();
            req.peer = to;
            req.message = text;
            req.random_id = Utilities.random.nextLong();
            req.silent = true;
            req.no_webpage = true;
            req.entities.addAll(entities);
            req.flags |= 8;
            if (j.topicId != 0) {
                TLRPC.TL_inputReplyToMessage rt = new TLRPC.TL_inputReplyToMessage();
                rt.reply_to_msg_id = (int) j.topicId;
                rt.top_msg_id = (int) j.topicId;
                rt.flags |= 1;
                req.reply_to = rt;
                req.flags |= 1;
            }
            Result r = call(j.account, req);
            if (r.error != null || r.floodWait > 0) return;
            int id = sentId(j.account, r.response);
            if (id <= 0) return;
            prefs().edit().putInt(key, id).apply();
            TLRPC.TL_messages_updatePinnedMessage pin = new TLRPC.TL_messages_updatePinnedMessage();
            pin.peer = to;
            pin.id = id;
            pin.silent = true;
            Result p = call(j.account, pin);
            if (p.response instanceof TLRPC.Updates) mc.processUpdates((TLRPC.Updates) p.response, false);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private void run(Job j) {
        MessagesController mc = MessagesController.getInstance(j.account);
        try {
            TLRPC.Chat sourceChat = j.sourceId < 0 ? mc.getChat(-j.sourceId) : null;
            if (sourceChat == null && j.sourceId < 0) {
                // after a restart the chat may not be in memory yet: read it from the local database
                sourceChat = org.telegram.messenger.MessagesStorage.getInstance(j.account).getChatSync(-j.sourceId);
                if (sourceChat != null) mc.putChat(sourceChat, true);
            }
            j.archiveCopy = false;
            if (sourceChat != null && sourceChat.noforwards) {
                String why = PersonalArchiveCopier.checkPersonalArchive(j.account, j.targetId);
                if (why != null) {
                    fail(j, "Bu kaynak korumalı (içerik kaydetme kısıtlı). " + why);
                    return;
                }
                j.archiveCopy = true; // download + upload into the personal archive
            }
            TLRPC.InputPeer from = mc.getInputPeer(j.sourceId);
            TLRPC.InputPeer to = mc.getInputPeer(j.targetId);
            if (from == null || from instanceof TLRPC.TL_inputPeerEmpty || to == null || to instanceof TLRPC.TL_inputPeerEmpty) {
                fail(j, "Kaynak veya hedef bulunamadı. İkisini de bir kez açıp tekrar dene.");
                return;
            }
            boolean useHeadings = j.headings && !j.cloneTopics;
            if (useHeadings && j.headerMsgId == 0) {
                int id = sendText(j, to, (int) j.topicId, "📁 " + sourceTitle(j), 3, null);
                if (id <= 0) return; // sendText already failed the job
                synchronized (this) {
                    j.headerMsgId = id;
                    save();
                }
            }
            boolean finished;
            // "Canlı aktarma": keep the job running and look for new messages every few minutes
            final boolean liveAllowed = !(useHeadings && group(j).size() > 1);
            while (true) {
                if (j.cloneTopics) {
                    finished = runForumClone(j, mc, from, to);
                } else {
                    finished = stream(j, from, to, j.sourceTopicId, (int) j.topicId, j.sourceTopicId == 1,
                            () -> j.lastId, v -> j.lastId = v);
                }
                if (!finished || !j.live || !liveAllowed || j.status != Status.RUNNING) break;
                if (useHeadings) updateIndex(j, to);
                setNote(j, "Canlı aktarma: yeni mesajlar bekleniyor (her " + j.liveMinutes + " dakikada bir bakılıyor)");
                long until = System.currentTimeMillis() + Math.max(1, j.liveMinutes) * 60_000L;
                while (j.status == Status.RUNNING && j.live && System.currentTimeMillis() < until) sleep(5000);
                setNote(j, null);
                if (j.status != Status.RUNNING) {
                    finished = false;
                    break;
                }
                if (!j.live) break;
            }
            if (finished) {
                finish(j);
                if (useHeadings) {
                    updateIndex(j, to);
                    startNextInBatch(j);
                }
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
    /** @return FWD_OK, FWD_STOP or FWD_MISPLACED */
    private int forwardOrSkip(Job j, TLRPC.InputPeer from, TLRPC.InputPeer to, List<Integer> ids, int topic) {
        int res = forward(j, from, to, ids, topic);
        if (res == FWD_OK || res == FWD_STOP || res == FWD_MISPLACED) return res;
        if (ids.size() == 1) {
            synchronized (this) {
                j.skipped++;
                save();
            }
            changed();
            return FWD_OK;
        }
        for (Integer id : ids) {
            if (j.status != Status.RUNNING) return FWD_STOP;
            int one = forward(j, from, to, Collections.singletonList(id), topic);
            if (one == FWD_STOP || one == FWD_MISPLACED) return one;
            if (one == FWD_SKIP) {
                synchronized (this) {
                    j.skipped++;
                    save();
                }
                changed();
            }
            sleep(PAUSE_BETWEEN_BATCHES_MS / 3);
        }
        return FWD_OK;
    }

    private static final int FWD_OK = 0, FWD_STOP = 1, FWD_SKIP = 2, FWD_MISPLACED = 3;

    /**
     * Personal archive copy of a batch: each message is downloaded and sent again,
     * oldest first. Albums arrive as separate messages.
     *
     * @return false if the job must stop
     */
    private boolean copyBatch(Job j, Map<Integer, TLRPC.Message> rawById, TLRPC.InputPeer to, List<Integer> ids, int topic,
                              int srcTopicForCopy) {
        boolean remappedOnce = false;
        List<Integer> sorted = new ArrayList<>(ids);
        Collections.sort(sorted);
        String[] error = new String[1];
        int[] flood = new int[1];
        for (Integer id : sorted) {
            TLRPC.Message m = rawById.get(id);
            if (m == null) continue;
            while (true) {
                if (j.status != Status.RUNNING) return false;
                // download + upload uses real data: respect "Sadece Wi-Fi" and the mobile limit
                if (!com.cdsoftware.ultimate.net.NetGuard.waitUntilAllowed(() -> j.status == Status.RUNNING, n -> setNote(j, n))) {
                    return false;
                }
                int r = PersonalArchiveCopier.copy(j.account, m, to, topic, j.silent, () -> j.status == Status.RUNNING, error, flood);
                if (r == PersonalArchiveCopier.MISPLACED) {
                    // landed in General (and was removed again): find/reopen the topic once, then retry
                    if (srcTopicForCopy > 1 && !remappedOnce) {
                        int fixed = remapTopic(j, to, srcTopicForCopy, topic);
                        if (fixed < 0) return false;
                        topic = fixed;
                        remappedOnce = true;
                        continue;
                    }
                    fail(j, "Mesajlar hedef konuya değil Genel'e düştü, aktarma durduruldu ve Genel'e düşenler silindi. "
                            + "Kaynak konu #" + srcTopicForCopy + " → hedef konu #" + topic + ". Bu yazıyı kopyalayıp gönder.");
                    return false;
                }
                if (r == PersonalArchiveCopier.STOP && flood[0] > 0) {
                    if (!floodSleep(j, flood[0])) return false;
                    continue; // same message again
                }
                if (r == PersonalArchiveCopier.STOP) return false;
                long moved = r == PersonalArchiveCopier.OK ? 2 * PersonalArchiveCopier.mediaBytes(m) : 0; // down + up
                com.cdsoftware.ultimate.net.NetGuard.account(moved);
                synchronized (this) {
                    if (r == PersonalArchiveCopier.OK) j.sent++;
                    else j.skipped++;
                    j.bytesMoved += moved;
                    save();
                }
                changed();
                if (error[0] != null && error[0].contains("CHAT_WRITE_FORBIDDEN")) {
                    fail(j, "Hedefe yazma iznin yok.");
                    return false;
                }
                break;
            }
            sleep(PAUSE_BETWEEN_BATCHES_MS / 3);
        }
        return true;
    }

    private void setNote(Job j, String note) {
        synchronized (this) {
            j.note = note;
            save();
        }
        changed();
    }

    /** Errors caused by individual messages, not by the job itself. */
    private static boolean isPerMessageError(String error) {
        return error.contains("MESSAGE_ID_INVALID") || error.contains("MESSAGE_IDS_EMPTY")
                || error.contains("RANDOM_ID_DUPLICATE") || error.contains("MEDIA_EMPTY")
                || error.contains("MESSAGE_EMPTY") || error.contains("GROUPED_MEDIA_INVALID");
    }

    /**
     * Waits out a flood wait. Long waits no longer stop the job: the status shows
     * when it continues, and it continues by itself (Duraklat still works).
     */
    private boolean floodSleep(Job j, int seconds) {
        if (seconds <= MAX_FLOOD_SLEEP_SEC) {
            sleep(seconds * 1000L);
            return j.status == Status.RUNNING;
        }
        long until = System.currentTimeMillis() + seconds * 1000L;
        synchronized (this) {
            j.note = "Telegram " + Math.max(1, Math.round(seconds / 60f)) + " dakika bekletiyor; süre bitince kendiliğinden devam edecek.";
            save();
        }
        changed();
        while (j.status == Status.RUNNING && System.currentTimeMillis() < until) sleep(5000);
        synchronized (this) {
            j.note = null;
            save();
        }
        changed();
        return j.status == Status.RUNNING;
    }

    /** @return FWD_OK, FWD_SKIP (per-message error) or FWD_STOP. Retries flood waits. */
    private int forward(Job j, TLRPC.InputPeer from, TLRPC.InputPeer to, List<Integer> ids, int topic) {
        while (j.status == Status.RUNNING) {
            TLRPC.TL_messages_forwardMessages req = new TLRPC.TL_messages_forwardMessages();
            req.from_peer = from;
            req.to_peer = to;
            req.id.addAll(ids);
            for (int i = 0; i < ids.size(); i++) req.random_id.add(Utilities.random.nextLong());
            req.drop_author = j.dropAuthor;
            req.silent = j.silent;
            if (topic != 0) {
                req.top_msg_id = topic;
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
            // Did the copies really land in the topic? If not (they went to General),
            // remove them again and let the caller fix the topic.
            List<Integer> misplaced = topic != 0 ? misplacedIds(r.response, topic) : Collections.emptyList();
            if (r.response instanceof TLRPC.Updates) {
                MessagesController.getInstance(j.account).processUpdates((TLRPC.Updates) r.response, false);
            }
            if (!misplaced.isEmpty()) {
                deleteOwn(j, misplaced);
                return FWD_MISPLACED;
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

    /** Ids of new messages in the answer that are not in {@code topic}. */
    static List<Integer> misplacedIds(TLObject response, int topic) {
        List<Integer> out = new ArrayList<>();
        if (!(response instanceof TLRPC.Updates)) return out;
        for (TLRPC.Update up : new ArrayList<>(((TLRPC.Updates) response).updates)) {
            if (!(up instanceof TL_update.TL_updateNewChannelMessage)) continue;
            TLRPC.Message m = ((TL_update.TL_updateNewChannelMessage) up).message;
            if (m == null || m.id <= 0 || m instanceof TLRPC.TL_messageService) continue;
            TLRPC.MessageReplyHeader rt = m.reply_to;
            int inTopic = 0;
            if (rt != null && rt.forum_topic) inTopic = rt.reply_to_top_id != 0 ? rt.reply_to_top_id : rt.reply_to_msg_id;
            if (inTopic != topic) out.add(m.id);
        }
        return out;
    }

    /** Deletes messages this job just sent to the target (best effort). */
    private void deleteOwn(Job j, List<Integer> ids) {
        if (j.targetId >= 0 || ids.isEmpty()) return;
        TLRPC.TL_channels_deleteMessages del = new TLRPC.TL_channels_deleteMessages();
        del.channel = MessagesController.getInstance(j.account).getInputChannel(-j.targetId);
        del.id.addAll(ids);
        Result r = call(j.account, del);
        if (r.error != null) FileLog.e("transfer: could not remove misplaced messages: " + r.error);
    }

    /**
     * The target topic of {@code srcTopic} did not take messages: find the topic with
     * that title again (or open it) and remember it. Returns its id or -1 (job failed).
     */
    private int remapTopic(Job j, TLRPC.InputPeer to, int srcTopic, int badTopic) {
        String title = j.srcTitles.get(srcTopic);
        if (title == null) title = "Konu " + srcTopic;
        List<TLRPC.TL_forumTopic> now = loadTopics(j, to);
        if (now == null) return -1;
        int found = -1;
        for (TLRPC.TL_forumTopic t : now) {
            if (t.id == badTopic || t.id == 1 || t.closed) continue;
            if (titleKey(t.title).equals(titleKey(title)) && (found < 0 || t.id < found)) found = t.id;
        }
        if (found < 0) {
            TLRPC.TL_forumTopic src = new TLRPC.TL_forumTopic();
            src.id = srcTopic;
            src.title = title;
            Integer colour = j.srcColours.get(srcTopic);
            src.icon_color = colour == null ? 0x6FB9F0 : colour;
            found = createTopic(j, to, src);
            if (found < 0) return -1;
        }
        synchronized (this) {
            j.topicMap.put(srcTopic, found);
            save();
        }
        changed();
        return found;
    }

    private interface IntGetter { int get(); }
    private interface IntSetter { void set(int v); }

    /**
     * Transfers one message stream, oldest first, from {@code lastId} on:
     * the whole source (srcTopic 0, getHistory), one forum topic (getReplies),
     * or only the General topic of a forum ({@code generalOnly}).
     *
     * @return true when the stream is complete, false if the job stopped
     */
    private boolean stream(Job j, TLRPC.InputPeer from, TLRPC.InputPeer to, int srcTopic, int dstTopicStart,
                           boolean generalOnly, IntGetter last, IntSetter setLast) {
        MessagesController mc = MessagesController.getInstance(j.account);
        int dstTopic = dstTopicStart;
        Set<String> sentNames = j.skipSameName ? sentNames(j) : null;
        while (j.status == Status.RUNNING) {
            int lastId = last.get();
            TLObject req;
            if (srcTopic > 1) {
                TLRPC.TL_messages_getReplies r = new TLRPC.TL_messages_getReplies();
                r.peer = from;
                r.msg_id = srcTopic;
                r.offset_id = lastId + 1;
                r.add_offset = -PAGE;
                r.limit = PAGE;
                r.min_id = lastId;
                req = r;
            } else {
                TLRPC.TL_messages_getHistory r = new TLRPC.TL_messages_getHistory();
                r.peer = from;
                r.offset_id = lastId + 1;
                r.add_offset = -PAGE;
                r.limit = PAGE;
                r.min_id = lastId;
                req = r;
            }
            Result r = call(j.account, req);
            if (r.floodWait > 0) {
                if (!floodSleep(j, r.floodWait)) return false;
                continue;
            }
            if (r.error != null) {
                fail(j, "Geçmiş alınamadı: " + r.error);
                return false;
            }
            TLRPC.messages_Messages res = (TLRPC.messages_Messages) r.response;
            mc.putUsers(res.users, false);
            mc.putChats(res.chats, false);
            List<TLRPC.Message> raw = new ArrayList<>();
            for (TLRPC.Message m : res.messages) if (m.id > lastId) raw.add(m);
            if (raw.isEmpty()) return true;
            List<Msg> page = new ArrayList<>();
            Map<Integer, String> names = new HashMap<>();
            Map<Integer, TLRPC.Message> rawById = new HashMap<>();
            for (TLRPC.Message m : raw) rawById.put(m.id, m);
            for (TLRPC.Message m : raw) {
                if (generalOnly && m.reply_to != null && m.reply_to.forum_topic) continue; // belongs to another topic
                Msg msg = toMsg(m, j.archiveCopy);
                if (sentNames != null && !msg.fileName.isEmpty()) {
                    if (sentNames.contains(msg.fileName)) continue; // same file name already sent
                    names.put(msg.id, msg.fileName);
                }
                if (j.perKindLimit > 0 && j.filter.matches(msg)) {
                    int taken = j.kindTaken.getOrDefault(msg.kind, 0);
                    if (taken >= j.perKindLimit) continue; // this kind already has its N
                    j.kindTaken.put(msg.kind, taken + 1);
                }
                page.add(msg);
            }
            for (List<Integer> batch : TransferPlan.batches(page, j.filter, Collections.emptySet())) {
                if (j.status != Status.RUNNING) return false;
                if (j.archiveCopy) {
                    if (!copyBatch(j, rawById, to, batch, dstTopic, srcTopic)) return false;
                    Integer mapped = j.topicMap.get(srcTopic);
                    if (srcTopic > 1 && mapped != null) dstTopic = mapped; // may have been re-mapped
                } else {
                    int fr = forwardOrSkip(j, from, to, batch, dstTopic);
                    if (fr == FWD_MISPLACED && srcTopic > 1) {
                        // landed in General: they were removed again; find/reopen the topic, retry once
                        int fixed = remapTopic(j, to, srcTopic, dstTopic);
                        if (fixed < 0) return false;
                        dstTopic = fixed;
                        fr = forwardOrSkip(j, from, to, batch, dstTopic);
                    }
                    if (fr == FWD_MISPLACED) {
                        fail(j, "Mesajlar hedef konuya değil Genel'e düştü, aktarma durduruldu ve Genel'e düşenler silindi. "
                                + "Kaynak konu #" + srcTopic + " → hedef konu #" + dstTopic + ". Bu yazıyı kopyalayıp gönder.");
                        return false;
                    }
                    if (fr == FWD_STOP) return false;
                }
                synchronized (this) {
                    setLast.set(Math.max(last.get(), Collections.max(batch)));
                    save();
                }
                if (sentNames != null) {
                    for (Integer id : batch) {
                        String n = names.get(id);
                        if (n != null) sentNames.add(n);
                    }
                    saveSentNames(j, sentNames);
                }
                sleep(PAUSE_BETWEEN_BATCHES_MS);
            }
            int pageMax = 0;
            for (TLRPC.Message m : raw) pageMax = Math.max(pageMax, m.id);
            synchronized (this) {
                setLast.set(Math.max(last.get(), pageMax));
                save();
            }
            changed();
        }
        return false;
    }

    /**
     * Forum clone: every topic of the source gets a topic with the same title in
     * the target (created if missing), then each topic is transferred into its
     * twin. General goes to the target's General. Progress is kept per topic.
     *
     * @return true when all topics are done
     */
    private boolean runForumClone(Job j, MessagesController mc, TLRPC.InputPeer from, TLRPC.InputPeer to) {
        TLRPC.Chat src = j.sourceId < 0 ? mc.getChat(-j.sourceId) : null;
        TLRPC.Chat dst = j.targetId < 0 ? mc.getChat(-j.targetId) : null;
        if (src == null || !src.forum) {
            fail(j, "Kaynak konulu (forum) bir grup değil. Forum klonlamayı kapatıp normal aktarma kullan.");
            return false;
        }
        if (dst == null || !dst.forum) {
            fail(j, "Hedef konulu (forum) bir grup olmalı. Hedef grupta Konular'ı aç ve tekrar dene.");
            return false;
        }
        List<TLRPC.TL_forumTopic> srcTopics = loadTopics(j, from);
        if (srcTopics == null) return false;
        for (TLRPC.TL_forumTopic t : srcTopics) {
            j.srcTitles.put(t.id, t.title);
            j.srcColours.put(t.id, t.icon_color);
        }
        // Only one transfer at a time may open topics in a target, and topics opened
        // earlier are remembered even if the server does not list them yet — otherwise
        // two runs could both decide a topic is missing and open it twice.
        final String targetKey = j.account + "_" + j.targetId;
        synchronized (topicLock(targetKey)) {
            if (!mapTopics(j, to, srcTopics, targetKey)) return false;
        }
        return streamTopics(j, from, to, srcTopics);
    }

    private static final Map<String, Object> TOPIC_LOCKS = new HashMap<>();
    /** target → (title key → topic id) of topics this app opened in this session. */
    private static final Map<String, Map<String, Integer>> OPENED_TOPICS = new HashMap<>();

    private static Object topicLock(String targetKey) {
        synchronized (TOPIC_LOCKS) {
            Object lock = TOPIC_LOCKS.get(targetKey);
            if (lock == null) TOPIC_LOCKS.put(targetKey, lock = new Object());
            return lock;
        }
    }

    private boolean mapTopics(Job j, TLRPC.InputPeer to, List<TLRPC.TL_forumTopic> srcTopics, String targetKey) {
        List<TLRPC.TL_forumTopic> dstTopics = loadTopics(j, to);
        if (dstTopics == null) return false;
        Map<String, Integer> dstByTitle = new HashMap<>();
        Set<Integer> dstIds = new HashSet<>();
        // keep the oldest of same-named topics already in the target
        for (TLRPC.TL_forumTopic t : dstTopics) {
            dstIds.add(t.id);
            Integer had = dstByTitle.get(titleKey(t.title));
            if (had == null || t.id < had) dstByTitle.put(titleKey(t.title), t.id);
        }
        // A remembered target topic that no longer exists (deleted, e.g. while removing
        // duplicates) would send that topic's messages to General: map it again.
        synchronized (this) {
            boolean dropped = false;
            for (java.util.Iterator<Map.Entry<Integer, Integer>> it = j.topicMap.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<Integer, Integer> e = it.next();
                if (e.getValue() != 0 && !dstIds.contains(e.getValue())) {
                    it.remove();
                    dropped = true;
                }
            }
            if (dropped) save();
        }
        Map<String, Integer> opened;
        synchronized (OPENED_TOPICS) {
            opened = OPENED_TOPICS.get(targetKey);
            if (opened == null) OPENED_TOPICS.put(targetKey, opened = new HashMap<>());
            int newestListed = 0;
            for (int id : dstIds) newestListed = Math.max(newestListed, id);
            for (java.util.Iterator<Map.Entry<String, Integer>> it = opened.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, Integer> e = it.next();
                if (dstIds.contains(e.getValue()) || dstByTitle.containsKey(e.getKey())) continue;
                if (e.getValue() > newestListed) {
                    dstByTitle.put(e.getKey(), e.getValue()); // opened just now, not listed yet
                } else {
                    it.remove(); // opened earlier and deleted since
                }
            }
        }
        for (TLRPC.TL_forumTopic t : srcTopics) {
            if (j.status != Status.RUNNING) return false;
            if (!j.onlyTopics.isEmpty() && !j.onlyTopics.contains(t.id)) continue; // not selected
            if (j.topicMap.containsKey(t.id)) continue;
            int target;
            if (t.id == 1) {
                target = 0; // General → General
            } else if (dstByTitle.containsKey(titleKey(t.title))) {
                target = dstByTitle.get(titleKey(t.title));
            } else {
                target = createTopic(j, to, t);
                if (target < 0) return false;
                dstByTitle.put(titleKey(t.title), target);
                synchronized (OPENED_TOPICS) {
                    opened.put(titleKey(t.title), target);
                }
                sleep(PAUSE_BETWEEN_BATCHES_MS);
            }
            synchronized (this) {
                j.topicMap.put(t.id, target);
                save();
            }
            changed();
        }
        return true;
    }

    private boolean streamTopics(Job j, TLRPC.InputPeer from, TLRPC.InputPeer to, List<TLRPC.TL_forumTopic> srcTopics) {
        // One topic's problem (deleted or closed topic, a refused message…) no longer
        // stops the whole clone: that topic is noted and the next one starts by itself.
        Map<Integer, String> titles = new HashMap<>();
        for (TLRPC.TL_forumTopic t : srcTopics) titles.put(t.id, t.title);
        List<String> skippedTopics = new ArrayList<>();
        String lastError = null;
        int sameErrorInARow = 0;
        for (Map.Entry<Integer, Integer> e : new TreeMap<>(j.topicMap).entrySet()) {
            if (j.status != Status.RUNNING) return false;
            final int srcTopic = e.getKey();
            final int dstTopic = e.getValue();
            if (!j.onlyTopics.isEmpty() && !j.onlyTopics.contains(srcTopic)) continue; // not selected
            boolean done = stream(j, from, to, srcTopic, dstTopic, srcTopic == 1,
                    () -> j.topicLast.getOrDefault(srcTopic, 0), v -> j.topicLast.put(srcTopic, v));
            if (done) {
                sameErrorInARow = 0;
                continue;
            }
            if (j.status != Status.ERROR) return false; // paused by the user
            String err = j.error == null ? "bilinmiyor" : j.error;
            sameErrorInARow = err.equals(lastError) ? sameErrorInARow + 1 : 1;
            lastError = err;
            if (sameErrorInARow >= 3) {
                // the same error on three topics in a row is not about one topic: stop
                return false;
            }
            String title = titles.get(srcTopic);
            skippedTopics.add((title == null ? "Konu " + srcTopic : title) + ": " + err);
            synchronized (this) {
                j.status = Status.RUNNING;
                j.error = null;
                save();
            }
            changed();
            TransferService.ensureRunning();
        }
        if (!skippedTopics.isEmpty()) {
            synchronized (this) {
                j.note = skippedTopics.size() + " konu tamamlanamadı (Başlat'a basınca yeniden denenir):\n• "
                        + android.text.TextUtils.join("\n• ", skippedTopics);
                save();
            }
        }
        return true;
    }

    /**
     * Deletes empty duplicate topics in the clone target: topics with the same title
     * where only the "topic created" message exists. The topic this job uses and every
     * topic with real messages are kept. Runs in the background; the result text is
     * passed to {@code done} on the UI thread.
     */
    public void cleanDuplicateTopics(Job j, Utilities.Callback<String> done) {
        Job probe = new Job();
        probe.account = j.account;
        probe.status = Status.RUNNING; // loadTopics only runs while "running"
        new Thread(() -> {
            String result;
            try {
                MessagesController mc = MessagesController.getInstance(j.account);
                TLRPC.InputPeer to = mc.getInputPeer(j.targetId);
                List<TLRPC.TL_forumTopic> topics = loadTopics(probe, to);
                if (topics == null) {
                    result = "Konular alınamadı: " + (probe.error == null ? "bilinmiyor" : probe.error);
                } else {
                    Set<Integer> used;
                    synchronized (this) {
                        used = new HashSet<>(j.topicMap.values());
                    }
                    Map<String, List<TLRPC.TL_forumTopic>> byTitle = new HashMap<>();
                    for (TLRPC.TL_forumTopic t : topics) {
                        if (t.id == 1) continue; // General
                        List<TLRPC.TL_forumTopic> list = byTitle.get(titleKey(t.title));
                        if (list == null) byTitle.put(titleKey(t.title), list = new ArrayList<>());
                        list.add(t);
                    }
                    int deleted = 0;
                    for (List<TLRPC.TL_forumTopic> same : byTitle.values()) {
                        if (same.size() < 2) continue;
                        // keep: the one this job uses, else the oldest
                        TLRPC.TL_forumTopic keep = null;
                        for (TLRPC.TL_forumTopic t : same) if (used.contains(t.id)) keep = t;
                        if (keep == null) {
                            for (TLRPC.TL_forumTopic t : same) if (keep == null || t.id < keep.id) keep = t;
                        }
                        for (TLRPC.TL_forumTopic t : same) {
                            if (t == keep || used.contains(t.id)) continue;
                            if (t.top_message != t.id) continue; // has messages: never touched
                            TL_forum.TL_messages_deleteTopicHistory del = new TL_forum.TL_messages_deleteTopicHistory();
                            del.peer = to;
                            del.top_msg_id = t.id;
                            Result r = call(j.account, del);
                            if (r.floodWait > 0) {
                                sleep(Math.min(r.floodWait, 60) * 1000L);
                                r = call(j.account, del);
                            }
                            if (r.error == null && r.floodWait == 0) deleted++;
                            sleep(700);
                        }
                    }
                    result = deleted == 0 ? "Silinecek boş tekrar konu bulunamadı."
                            : deleted + " boş tekrar konu silindi.";
                }
            } catch (Throwable e) {
                FileLog.e(e);
                result = "Temizlenemedi: " + e.getMessage();
            }
            final String text = result;
            AndroidUtilities.runOnUIThread(() -> done.run(text));
        }, "UltimateTopicClean").start();
    }

    /** Loads the source forum's topics for the topic picker; result (null on error) on the UI thread. */
    public void loadSourceTopics(Job j, Utilities.Callback<List<TLRPC.TL_forumTopic>> done) {
        Job probe = new Job();
        probe.account = j.account;
        probe.status = Status.RUNNING;
        new Thread(() -> {
            List<TLRPC.TL_forumTopic> list = null;
            try {
                TLRPC.InputPeer from = MessagesController.getInstance(j.account).getInputPeer(j.sourceId);
                list = loadTopics(probe, from);
            } catch (Throwable e) {
                FileLog.e(e);
            }
            final List<TLRPC.TL_forumTopic> result = list;
            AndroidUtilities.runOnUIThread(() -> done.run(result));
        }, "UltimateTopicList").start();
    }

    /** Title used to match topics: case, extra spaces and emoji variation marks are ignored. */
    private static String titleKey(String title) {
        if (title == null) return "";
        return title.replace("\uFE0F", "").replaceAll("\\s+", " ").trim().toLowerCase(Locale.forLanguageTag("tr"));
    }

    /** All topics of a forum, paged; null if the job failed. */
    private List<TLRPC.TL_forumTopic> loadTopics(Job j, TLRPC.InputPeer peer) {
        List<TLRPC.TL_forumTopic> out = new ArrayList<>();
        int offsetDate = 0, offsetId = 0, offsetTopic = 0;
        Set<Integer> seen = new HashSet<>();
        while (j.status == Status.RUNNING) {
            TL_forum.TL_messages_getForumTopics req = new TL_forum.TL_messages_getForumTopics();
            req.peer = peer;
            req.offset_date = offsetDate;
            req.offset_id = offsetId;
            req.offset_topic = offsetTopic;
            req.limit = 100;
            Result r = call(j.account, req);
            if (r.floodWait > 0) {
                if (!floodSleep(j, r.floodWait)) return null;
                continue;
            }
            if (r.error != null) {
                fail(j, "Konular alınamadı: " + r.error);
                return null;
            }
            TLRPC.TL_messages_forumTopics res = (TLRPC.TL_messages_forumTopics) r.response;
            MessagesController.getInstance(j.account).putUsers(res.users, false);
            MessagesController.getInstance(j.account).putChats(res.chats, false);
            int added = 0;
            TLRPC.TL_forumTopic lastTopic = null;
            for (TLRPC.TL_forumTopic t : res.topics) {
                lastTopic = t;
                if (seen.add(t.id)) {
                    out.add(t);
                    added++;
                }
            }
            // the server may return fewer than asked while more exist: go on until the count is reached
            if (added == 0 || lastTopic == null || (res.count > 0 && out.size() >= res.count)) break;
            offsetTopic = lastTopic.id;
            offsetId = lastTopic.top_message;
            offsetDate = 0;
            for (TLRPC.Message m : res.messages) if (m.id == lastTopic.top_message) offsetDate = m.date;
        }
        return j.status == Status.RUNNING ? out : null;
    }

    /** Creates a topic with the same title and colour in the target; its id, or -1 if the job failed. */
    private int createTopic(Job j, TLRPC.InputPeer to, TLRPC.TL_forumTopic src) {
        while (j.status == Status.RUNNING) {
            TL_forum.TL_messages_createForumTopic req = new TL_forum.TL_messages_createForumTopic();
            req.peer = to;
            req.title = src.title == null || src.title.isEmpty() ? "Konu " + src.id : src.title;
            req.icon_color = src.icon_color;
            req.flags |= 1;
            req.random_id = Utilities.random.nextLong();
            Result r = call(j.account, req);
            if (r.floodWait > 0) {
                if (!floodSleep(j, r.floodWait)) return -1;
                continue;
            }
            if (r.error != null) {
                fail(j, r.error.contains("CHAT_ADMIN_REQUIRED") || r.error.contains("RIGHT")
                        ? "Hedefte konu açma yetkin yok. Hedef grupta yönetici ol ve \"Konuları yönet\" iznini ver."
                        : "Konu oluşturulamadı (" + req.title + "): " + r.error);
                return -1;
            }
            int id = sentId(j.account, r.response);
            if (id > 0) return id;
            // The topic exists now even if its id was not in the answer: look it up by
            // title instead of failing (a retry would otherwise open the topic again).
            sleep(2000);
            List<TLRPC.TL_forumTopic> now = loadTopics(j, to);
            if (now == null) return -1;
            int found = -1;
            for (TLRPC.TL_forumTopic t : now) {
                if (titleKey(t.title).equals(titleKey(req.title)) && t.id > found) found = t.id;
            }
            if (found > 0) return found;
            fail(j, "Konu oluşturuldu ama numarası alınamadı (" + req.title + ").");
            return -1;
        }
        return -1;
    }

    private static String namesKey(Job j) {
        return "names_" + j.account + "_" + j.targetId;
    }

    /** File names already sent to this job's target. */
    private Set<String> sentNames(Job j) {
        return new HashSet<>(prefs().getStringSet(namesKey(j), new HashSet<>()));
    }

    private void saveSentNames(Job j, Set<String> names) {
        prefs().edit().putStringSet(namesKey(j), new HashSet<>(names)).apply();
    }

    private static Msg toMsg(TLRPC.Message m, boolean archiveCopy) {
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
        String fileName = doc != null ? org.telegram.messenger.FileLoader.getDocumentFileName(doc) : "";
        return new Msg(m.id, kind, size, duration, m.date, m.grouped_id, m.noforwards && !archiveCopy, service, m.message, fileName);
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
