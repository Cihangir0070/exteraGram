/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.transfer;

import com.cdsoftware.ultimate.net.NetGuard;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.LaunchActivity;

import java.util.ArrayList;
import java.util.Collections;

/**
 * The normal "Forward" button on messages from a source with "restrict saving content".
 *
 * Telegram's server refuses such forwards, so the app used to show the messages in the
 * target with a red "!" and never send them. Here they are copied instead
 * (download + upload) — but only into a personal archive, like the channel transfer.
 */
public final class ProtectedForward {

    private ProtectedForward() {
    }

    /** @return true if Telegram would refuse to forward these messages. */
    public static boolean isProtected(int account, ArrayList<MessageObject> messages) {
        if (messages == null || messages.isEmpty()) return false;
        MessagesController mc = MessagesController.getInstance(account);
        for (MessageObject m : messages) {
            if (m == null || m.messageOwner == null) continue;
            if (m.messageOwner.noforwards) return true;
            long did = m.getDialogId();
            if (did < 0) {
                TLRPC.Chat chat = mc.getChat(-did);
                if (chat != null && chat.migrated_to != null) {
                    TLRPC.Chat to = mc.getChat(chat.migrated_to.channel_id);
                    if (to != null) chat = to;
                }
                // the real flag; isChatNoForwards() is unlocked by Montegram
                if (chat != null && chat.noforwards) return true;
            } else if (did > 0) {
                TLRPC.UserFull full = mc.getUserFull(did);
                if (full != null && (full.noforwards_peer_enabled || full.noforwards_my_enabled)) return true;
            }
        }
        return false;
    }

    /** Copies the messages into the target in the background. Always handles the request. */
    public static void copy(int account, ArrayList<MessageObject> messages, long peer, MessageObject replyToTopMsg) {
        final ArrayList<TLRPC.Message> list = new ArrayList<>();
        for (MessageObject m : messages) {
            if (m != null && m.messageOwner != null) list.add(m.messageOwner);
        }
        Collections.sort(list, (a, b) -> Integer.compare(a.id, b.id));
        final int topic = replyToTopMsg != null ? replyToTopMsg.getId() : 0;
        toast(R.raw.ic_download, "Korumalı içerik: " + list.size() + " mesaj indirilip kişisel arşive kopyalanıyor…");

        new Thread(() -> {
            String why = PersonalArchiveCopier.checkPersonalArchive(account, peer);
            if (why != null) {
                toast(R.raw.error, "İletilemedi. " + why);
                return;
            }
            TLRPC.InputPeer to = MessagesController.getInstance(account).getInputPeer(peer);
            int ok = 0, skipped = 0, failed = 0;
            String lastError = null;
            String[] error = new String[1];
            int[] flood = new int[1];
            for (TLRPC.Message m : list) {
                NetGuard.waitUntilAllowed(() -> true, note -> {
                });
                int attempts = 0;
                while (true) {
                    int r;
                    try {
                        r = PersonalArchiveCopier.copy(account, m, to, topic, false, () -> true, error, flood);
                    } catch (Throwable e) {
                        FileLog.e(e);
                        r = PersonalArchiveCopier.STOP;
                        error[0] = e.getMessage();
                    }
                    if (r == PersonalArchiveCopier.STOP && flood[0] > 0 && attempts++ < 5) {
                        try {
                            Thread.sleep(Math.min(flood[0], 600) * 1000L + 1000);
                        } catch (InterruptedException ignore) {
                        }
                        continue;
                    }
                    if (r == PersonalArchiveCopier.OK || r == PersonalArchiveCopier.MISPLACED) ok++;
                    else if (r == PersonalArchiveCopier.SKIP) skipped++;
                    else {
                        failed++;
                        if (error[0] != null) lastError = error[0];
                    }
                    break;
                }
                if (list.size() > 3) {
                    toast(R.raw.ic_download, "Kopyalanıyor… " + (ok + skipped + failed) + " / " + list.size());
                }
            }
            String msg = "Kopyalandı: " + ok
                    + (skipped > 0 ? ", atlandı: " + skipped : "")
                    + (failed > 0 ? ", hata: " + failed + (lastError != null ? " (" + lastError + ")" : "") : "");
            toast(failed > 0 ? R.raw.error : R.raw.done, msg);
        }, "MontegramProtectedFwd").start();
    }

    private static void toast(int icon, String text) {
        AndroidUtilities.runOnUIThread(() -> {
            BaseFragment f = LaunchActivity.getLastFragment();
            if (f != null) {
                BulletinFactory.of(f).createSimpleBulletin(icon, text).show();
            }
        });
    }
}
