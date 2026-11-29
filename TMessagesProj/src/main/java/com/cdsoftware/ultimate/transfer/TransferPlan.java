/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 *
 * Channel transfer — the DAGHACK feature set (filters, resume, duplicate
 * prevention, topic routing, flood-wait handling) for sources that allow
 * forwarding. Sources with "restrict saving content" are never copied.
 */

package com.cdsoftware.ultimate.transfer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Pure decision logic for a transfer job, unit-tested on the JVM.
 * The Telegram side ({@link ChannelTransferEngine}) turns messages into
 * {@link Msg} records and asks this class what to send.
 */
public final class TransferPlan {

    public enum Kind { TEXT, PHOTO, VIDEO, DOCUMENT, AUDIO, VOICE, ROUND, STICKER, GIF, OTHER }

    /** The parts of a message the filters look at. */
    public static final class Msg {
        public final int id;
        public final Kind kind;
        public final long size;        // bytes, 0 if no file
        public final int duration;     // seconds, 0 if not media with duration
        public final int date;         // unix seconds
        public final long groupedId;   // album id, 0 if single
        public final boolean noForwards;
        public final boolean service;

        public Msg(int id, Kind kind, long size, int duration, int date, long groupedId, boolean noForwards, boolean service) {
            this.id = id;
            this.kind = kind;
            this.size = size;
            this.duration = duration;
            this.date = date;
            this.groupedId = groupedId;
            this.noForwards = noForwards;
            this.service = service;
        }
    }

    /** All limits are inclusive; 0 means "no limit". */
    public static final class Filter {
        public Set<Kind> kinds = EnumSet.allOf(Kind.class);
        public long minSize;
        public long maxSize;
        public int minDuration;
        public int maxDuration;
        public int fromDate;
        public int toDate;

        public boolean matches(Msg m) {
            if (m.service || m.noForwards) return false;
            if (!kinds.contains(m.kind)) return false;
            if (minSize > 0 && m.size < minSize) return false;
            if (maxSize > 0 && m.size > maxSize) return false;
            if (minDuration > 0 && m.duration < minDuration) return false;
            if (maxDuration > 0 && m.duration > maxDuration) return false;
            if (fromDate > 0 && m.date < fromDate) return false;
            if (toDate > 0 && m.date > toDate) return false;
            return true;
        }
    }

    public static final int MAX_BATCH = 100; // messages.forwardMessages limit

    private TransferPlan() {
    }

    /**
     * Picks what to forward from one page of history.
     *
     * @param page        messages newer than the job's last processed id, any order
     * @param alreadySent ids already forwarded for this source→target pair
     * @return ids to forward, ascending, in batches of at most {@link #MAX_BATCH};
     * an album is never split across two batches (it would arrive as two albums)
     */
    public static List<List<Integer>> batches(List<Msg> page, Filter filter, Set<Integer> alreadySent) {
        List<Msg> sorted = new ArrayList<>(page);
        Collections.sort(sorted, (a, b) -> Integer.compare(a.id, b.id));
        List<List<Integer>> out = new ArrayList<>();
        List<Integer> cur = new ArrayList<>();
        int i = 0;
        while (i < sorted.size()) {
            Msg m = sorted.get(i);
            // take the whole album (consecutive ids sharing groupedId) as one unit
            List<Integer> unit = new ArrayList<>();
            int j = i;
            do {
                Msg x = sorted.get(j);
                if ((alreadySent == null || !alreadySent.contains(x.id)) && filter.matches(x)) unit.add(x.id);
                j++;
            } while (m.groupedId != 0 && j < sorted.size() && sorted.get(j).groupedId == m.groupedId);
            i = j;
            if (unit.isEmpty()) continue;
            if (cur.size() + unit.size() > MAX_BATCH && !cur.isEmpty()) {
                out.add(cur);
                cur = new ArrayList<>();
            }
            cur.addAll(unit);
        }
        if (!cur.isEmpty()) out.add(cur);
        return out;
    }

    /** Highest id on the page: where the job resumes, whether or not it was sent. */
    public static int maxId(List<Msg> page, int current) {
        int max = current;
        for (Msg m : page) if (m.id > max) max = m.id;
        return max;
    }

    /** Seconds to wait from an RPC error like "FLOOD_WAIT_37", or -1 if it is not a flood wait. */
    public static int floodWaitSeconds(String error) {
        if (error == null) return -1;
        String prefix = error.startsWith("FLOOD_PREMIUM_WAIT_") ? "FLOOD_PREMIUM_WAIT_" : "FLOOD_WAIT_";
        if (!error.startsWith(prefix)) return -1;
        try {
            return Math.max(1, Integer.parseInt(error.substring(prefix.length())));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
