/*
 * Montegram — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.transfer;

import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Personal archive copy for sources whose owner turned on "restrict saving content".
 *
 * Telegram refuses to forward such messages, so each one is downloaded to this
 * phone and uploaded again as a new message. This is only allowed into a personal
 * archive — Saved Messages, or a private channel or group the user created that has
 * at most {@link #MAX_ARCHIVE_MEMBERS} members — never into a place where other
 * people would receive the content.
 */
final class PersonalArchiveCopier {

    static final int MAX_ARCHIVE_MEMBERS = 5;
    /** Free accounts cannot upload files larger than 2 GB. */
    private static final long MAX_UPLOAD = 2000L * 1024 * 1024;
    private static final long DOWNLOAD_TIMEOUT_MIN = 60;
    private static final long UPLOAD_TIMEOUT_MIN = 60;

    static final int OK = 0, SKIP = 1, STOP = 2, MISPLACED = 3;

    interface Running {
        boolean isRunning();
    }

    private PersonalArchiveCopier() {
    }

    /** @return null if the target is a personal archive, otherwise why it is not. */
    static String checkPersonalArchive(int account, long targetId) {
        MessagesController mc = MessagesController.getInstance(account);
        if (targetId == UserConfig.getInstance(account).getClientUserId()) {
            return null; // Saved Messages
        }
        if (targetId > 0) {
            return "Korumalı kaynaklar yalnızca Kayıtlı Mesajlar'a veya senin kurduğun gizli bir kanala aktarılabilir.";
        }
        TLRPC.Chat chat = mc.getChat(-targetId);
        if (chat == null || !chat.creator) {
            return "Korumalı kaynaklar yalnızca senin kurduğun bir kanala veya gruba aktarılabilir.";
        }
        if (ChatObject.isPublic(chat)) {
            return "Hedef herkese açık (kullanıcı adı var). Korumalı kaynaklar yalnızca gizli bir kişisel arşive aktarılabilir.";
        }
        int members = memberCount(account, chat);
        if (members < 0) {
            return "Hedefin üye sayısı alınamadı. Hedefi bir kez açıp tekrar dene.";
        }
        if (members > MAX_ARCHIVE_MEMBERS) {
            return "Hedefte " + members + " üye var. Korumalı kaynaklar en fazla " + MAX_ARCHIVE_MEMBERS
                    + " üyeli kişisel bir arşive aktarılabilir.";
        }
        return null;
    }

    private static int memberCount(int account, TLRPC.Chat chat) {
        if (!ChatObject.isChannel(chat)) {
            return chat.participants_count;
        }
        TLRPC.TL_channels_getFullChannel req = new TLRPC.TL_channels_getFullChannel();
        req.channel = MessagesController.getInstance(account).getInputChannel(chat.id);
        TLObject res = call(account, req, 60);
        if (res instanceof TLRPC.TL_messages_chatFull) {
            TLRPC.ChatFull full = ((TLRPC.TL_messages_chatFull) res).full_chat;
            if (full != null) return full.participants_count;
        }
        return -1;
    }

    /**
     * Copies one message. Flood waits come back as STOP with {@code floodWait[0]} set,
     * so the caller can sleep and retry the same message.
     */
    static int copy(int account, TLRPC.Message m, TLRPC.InputPeer to, int topic, boolean silent,
                    Running running, String[] error, int[] floodWait) {
        error[0] = null;
        floodWait[0] = 0;
        TLRPC.MessageMedia media = m.media;
        boolean textOnly = media == null || media instanceof TLRPC.TL_messageMediaEmpty
                || media instanceof TLRPC.TL_messageMediaWebPage;
        if (textOnly) {
            if (TextUtils.isEmpty(m.message)) return SKIP;
            TLRPC.TL_messages_sendMessage req = new TLRPC.TL_messages_sendMessage();
            req.peer = to;
            req.message = m.message;
            req.random_id = Utilities.random.nextLong();
            req.silent = silent;
            if (m.entities != null && !m.entities.isEmpty()) {
                req.entities.addAll(m.entities);
                req.flags |= 8;
            }
            if (topic != 0) {
                req.reply_to = replyTo(topic);
                req.flags |= 1;
            }
            return send(account, req, to, topic, error, floodWait);
        }

        TLRPC.Document doc = MessageObject.getDocument(m);
        TLRPC.Photo photo = media instanceof TLRPC.TL_messageMediaPhoto ? media.photo : null;
        if (doc == null && photo == null) return SKIP; // poll, location, contact…
        if (doc != null && doc.size > MAX_UPLOAD) return SKIP;

        MessageObject parent = new MessageObject(account, m, false, false);
        FileLoader loader = FileLoader.getInstance(account);
        String name;
        File file;
        TLRPC.PhotoSize size = null;
        if (doc != null) {
            name = FileLoader.getAttachFileName(doc);
            file = loader.getPathToAttach(doc, true);
        } else {
            size = FileLoader.getClosestPhotoSizeWithSize(photo.sizes, 2560);
            if (size == null) return SKIP;
            name = FileLoader.getAttachFileName(size);
            file = loader.getPathToAttach(size, true);
        }

        boolean downloadedHere = false;
        if (!file.exists() || file.length() == 0) {
            final TLRPC.PhotoSize photoSize = size;
            File loaded = download(account, name, running, () -> {
                if (doc != null) {
                    loader.loadFile(doc, parent, FileLoader.PRIORITY_NORMAL, 1);
                } else {
                    loader.loadFile(ImageLocation.getForPhoto(photoSize, photo), parent, "jpg", FileLoader.PRIORITY_NORMAL, 1);
                }
            });
            if (loaded == null) {
                if (!running.isRunning()) return STOP;
                error[0] = "dosya indirilemedi";
                return SKIP;
            }
            file = loaded;
            downloadedHere = true;
        }

        try {
            TLRPC.InputFile uploaded = upload(account, file.getAbsolutePath(), running);
            if (uploaded == null) {
                if (!running.isRunning()) return STOP;
                error[0] = "dosya yüklenemedi";
                return SKIP;
            }
            TLRPC.InputMedia input;
            if (doc != null) {
                TLRPC.TL_inputMediaUploadedDocument d = new TLRPC.TL_inputMediaUploadedDocument();
                d.file = uploaded;
                d.mime_type = TextUtils.isEmpty(doc.mime_type) ? "application/octet-stream" : doc.mime_type;
                d.attributes.addAll(doc.attributes);
                if (isVideo(doc)) {
                    // Without a video attribute and a cover picture Telegram shows a video as a plain file.
                    prepareVideo(d, file);
                    TLRPC.InputFile thumb = uploadThumb(account, file, running);
                    if (thumb != null) {
                        d.thumb = thumb;
                        d.flags |= 4;
                    }
                }
                input = d;
            } else {
                TLRPC.TL_inputMediaUploadedPhoto p = new TLRPC.TL_inputMediaUploadedPhoto();
                p.file = uploaded;
                input = p;
            }
            TLRPC.TL_messages_sendMedia req = new TLRPC.TL_messages_sendMedia();
            req.peer = to;
            req.media = input;
            req.message = m.message == null ? "" : m.message;
            req.random_id = Utilities.random.nextLong();
            req.silent = silent;
            if (m.entities != null && !m.entities.isEmpty()) {
                req.entities.addAll(m.entities);
                req.flags |= 8;
            }
            if (topic != 0) {
                req.reply_to = replyTo(topic);
                req.flags |= 1;
            }
            return send(account, req, to, topic, error, floodWait);
        } finally {
            if (downloadedHere) {
                try {
                    // keep the phone's storage from filling up during long copies
                    file.delete();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    /** Approximate bytes of the message's file (for the data counter). */
    static long mediaBytes(TLRPC.Message m) {
        TLRPC.Document doc = MessageObject.getDocument(m);
        if (doc != null) return doc.size;
        if (m.media instanceof TLRPC.TL_messageMediaPhoto && m.media.photo != null) {
            TLRPC.PhotoSize s = FileLoader.getClosestPhotoSizeWithSize(m.media.photo.sizes, 2560);
            if (s != null) return s.size;
        }
        return m.message != null ? m.message.length() : 0;
    }

    private static boolean isVideo(TLRPC.Document doc) {
        for (TLRPC.DocumentAttribute a : doc.attributes) {
            if (a instanceof TLRPC.TL_documentAttributeVideo) return true;
        }
        return doc.mime_type != null && doc.mime_type.startsWith("video/");
    }

    /** Makes sure the upload carries a streamable video attribute with size and duration. */
    private static void prepareVideo(TLRPC.TL_inputMediaUploadedDocument d, File file) {
        TLRPC.TL_documentAttributeVideo video = null;
        for (TLRPC.DocumentAttribute a : d.attributes) {
            if (a instanceof TLRPC.TL_documentAttributeVideo) video = (TLRPC.TL_documentAttributeVideo) a;
        }
        if (video == null) {
            video = new TLRPC.TL_documentAttributeVideo();
            android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
            try {
                r.setDataSource(file.getAbsolutePath());
                String w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                String ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (w != null) video.w = Integer.parseInt(w);
                if (h != null) video.h = Integer.parseInt(h);
                if (ms != null) video.duration = Long.parseLong(ms) / 1000.0;
            } catch (Throwable e) {
                FileLog.e(e);
            } finally {
                try {
                    r.release();
                } catch (Throwable ignore) {
                }
            }
            d.attributes.add(video);
        }
        video.supports_streaming = true;
        if (TextUtils.isEmpty(d.mime_type) || "application/octet-stream".equals(d.mime_type)) d.mime_type = "video/mp4";
        d.nosound_video = false;
        d.force_file = false;
    }

    /** A small cover picture from the video's first second, uploaded for the message. */
    private static TLRPC.InputFile uploadThumb(int account, File video, Running running) {
        File thumb = null;
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(video.getAbsolutePath());
            android.graphics.Bitmap frame = r.getFrameAtTime(1_000_000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null) return null;
            int max = Math.max(frame.getWidth(), frame.getHeight());
            float scale = max > 320 ? 320f / max : 1f;
            android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(frame,
                    Math.max(1, Math.round(frame.getWidth() * scale)), Math.max(1, Math.round(frame.getHeight() * scale)), true);
            thumb = new File(video.getParentFile(), video.getName() + ".montegram_thumb.jpg");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(thumb)) {
                small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out);
            }
            if (small != frame) small.recycle();
            frame.recycle();
            return upload(account, thumb.getAbsolutePath(), running);
        } catch (Throwable e) {
            FileLog.e(e);
            return null;
        } finally {
            try {
                r.release();
            } catch (Throwable ignore) {
            }
            if (thumb != null) {
                // the upload has read it by now
                final File t = thumb;
                AndroidUtilities.runOnUIThread(t::delete, 60_000);
            }
        }
    }

    private static TLRPC.TL_inputReplyToMessage replyTo(int topic) {
        TLRPC.TL_inputReplyToMessage r = new TLRPC.TL_inputReplyToMessage();
        r.reply_to_msg_id = topic;
        r.top_msg_id = topic;
        r.flags |= 1;
        return r;
    }

    private static int send(int account, TLObject req, TLRPC.InputPeer to, int topic, String[] error, int[] floodWait) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<TLObject> response = new AtomicReference<>();
        AtomicReference<String> err = new AtomicReference<>();
        ConnectionsManager.getInstance(account).sendRequest(req, (res, e) -> {
            if (e != null) err.set(e.text);
            else response.set(res);
            latch.countDown();
        });
        try {
            if (!latch.await(5, TimeUnit.MINUTES)) {
                error[0] = "zaman aşımı";
                return SKIP;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return STOP;
        }
        String e = err.get();
        if (e != null) {
            int wait = TransferPlan.floodWaitSeconds(e);
            if (wait > 0) {
                floodWait[0] = wait;
                return STOP;
            }
            error[0] = e;
            return SKIP;
        }
        java.util.List<Integer> misplaced = topic != 0
                ? ChannelTransferEngine.misplacedIds(response.get(), topic) : java.util.Collections.emptyList();
        if (response.get() instanceof TLRPC.Updates) {
            MessagesController.getInstance(account).processUpdates((TLRPC.Updates) response.get(), false);
        }
        if (!misplaced.isEmpty()) {
            if (to instanceof TLRPC.TL_inputPeerChannel) {
                TLRPC.TL_channels_deleteMessages del = new TLRPC.TL_channels_deleteMessages();
                TLRPC.TL_inputChannel ch = new TLRPC.TL_inputChannel();
                ch.channel_id = to.channel_id;
                ch.access_hash = to.access_hash;
                del.channel = ch;
                del.id.addAll(misplaced);
                call(account, del, 60);
            }
            return MISPLACED;
        }
        return OK;
    }

    /** Starts a download on the UI thread and waits for its file. */
    private static File download(int account, String name, Running running, Runnable start) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<File> out = new AtomicReference<>();
        NotificationCenter.NotificationCenterDelegate[] observer = new NotificationCenter.NotificationCenterDelegate[1];
        observer[0] = (id, acc, args) -> {
            if (args.length == 0 || !name.equals(args[0])) return;
            if (id == NotificationCenter.fileLoaded && args.length > 1 && args[1] instanceof File) {
                out.set((File) args[1]);
            }
            latch.countDown();
        };
        AndroidUtilities.runOnUIThread(() -> {
            NotificationCenter nc = NotificationCenter.getInstance(account);
            nc.addObserver(observer[0], NotificationCenter.fileLoaded);
            nc.addObserver(observer[0], NotificationCenter.fileLoadFailed);
            start.run();
        });
        try {
            long deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(DOWNLOAD_TIMEOUT_MIN);
            while (!latch.await(2, TimeUnit.SECONDS)) {
                if (!running.isRunning() || System.currentTimeMillis() > deadline) break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            AndroidUtilities.runOnUIThread(() -> {
                NotificationCenter nc = NotificationCenter.getInstance(account);
                nc.removeObserver(observer[0], NotificationCenter.fileLoaded);
                nc.removeObserver(observer[0], NotificationCenter.fileLoadFailed);
            });
        }
        File f = out.get();
        return f != null && f.exists() && f.length() > 0 ? f : null;
    }

    /** Uploads a file through Telegram's own uploader and waits for the result. */
    private static TLRPC.InputFile upload(int account, String path, Running running) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<TLRPC.InputFile> out = new AtomicReference<>();
        AndroidUtilities.runOnUIThread(() -> FileLoader.getInstance(account).uploadFile(path, inputFile -> {
            out.set(inputFile);
            latch.countDown();
        }));
        try {
            long deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(UPLOAD_TIMEOUT_MIN);
            while (!latch.await(2, TimeUnit.SECONDS)) {
                if (!running.isRunning() || System.currentTimeMillis() > deadline) {
                    FileLoader.getInstance(account).cancelFileUpload(path, false);
                    return null;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        return out.get();
    }

    private static TLObject call(int account, TLObject req, int timeoutSec) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<TLObject> out = new AtomicReference<>();
        ConnectionsManager.getInstance(account).sendRequest(req, (res, e) -> {
            out.set(res);
            latch.countDown();
        });
        try {
            latch.await(timeoutSec, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable e) {
            FileLog.e(e);
        }
        return out.get();
    }
}
