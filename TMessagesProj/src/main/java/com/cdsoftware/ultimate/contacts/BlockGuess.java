/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.contacts;

/**
 * Guesses whether a user has blocked us. Telegram never says so; when someone blocks you the server
 * sends their status as "empty" (shown as "last seen a long time ago") and hides their profile photo.
 * A privacy setting that hides last seen gives "recently / within a week / within a month" instead,
 * so an empty status is the main sign. It is still a guess: a very old, never-used account looks alike.
 *
 * Pure logic, no Android imports, so it is unit-tested on the JVM.
 */
public final class BlockGuess {

    /** What the server shows as the user's last seen. */
    public enum Seen { VISIBLE, HIDDEN, EMPTY }

    public enum Verdict {
        /** Nothing suspicious. */
        NONE,
        /** Status empty and no photo; we never saw them differently. */
        POSSIBLE,
        /** We saw their last seen or photo before, and now both are gone: the typical block pattern. */
        LIKELY
    }

    /** Compact snapshot stored per user: bit0 = seen was visible or hidden (not empty), bit1 = had photo. */
    public static int snapshot(Seen seen, boolean hasPhoto) {
        return (seen != Seen.EMPTY ? 1 : 0) | (hasPhoto ? 2 : 0);
    }

    /** True if this snapshot shows the user was not in the "blocked" look at that time. */
    public static boolean wasVisible(int snapshot) {
        return snapshot > 0;
    }

    /**
     * @param previous earlier snapshot or -1 if none
     * @param seen current last seen kind
     * @param hasPhoto current profile photo present
     * @param skip bots, deleted accounts, ourselves, service accounts
     */
    public static Verdict judge(int previous, Seen seen, boolean hasPhoto, boolean skip) {
        if (skip || seen != Seen.EMPTY || hasPhoto) return Verdict.NONE;
        if (previous >= 0 && wasVisible(previous)) return Verdict.LIKELY;
        return Verdict.POSSIBLE;
    }

    /** Keeps the most informative snapshot: once seen visible, remember it until they look visible again. */
    public static int merge(int previous, Seen seen, boolean hasPhoto) {
        int now = snapshot(seen, hasPhoto);
        if (now == 0 && previous > 0) return previous;
        return now;
    }

    private BlockGuess() {}
}
