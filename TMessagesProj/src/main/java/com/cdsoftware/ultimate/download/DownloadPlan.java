/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.download;

import java.util.Locale;

/**
 * Pure helpers for the Download Centre (unit-tested on the JVM): which save
 * target a kind uses, safe file names, and resume cursors.
 */
public final class DownloadPlan {

    public enum Kind { PHOTO, VIDEO, DOCUMENT, AUDIO }

    private DownloadPlan() {
    }

    /** MediaController.saveFile type: 0 gallery image, 1 gallery video, 2 Downloads, 3 Music. */
    public static int saveType(Kind kind) {
        switch (kind) {
            case PHOTO: return 0;
            case VIDEO: return 1;
            case AUDIO: return 3;
            default: return 2;
        }
    }

    /** Keeps the original name and extension, removes characters Android storage rejects. */
    public static String safeName(String name, String fallbackBase, String fallbackExt) {
        String n = name == null ? "" : name.trim();
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        while (n.startsWith(".")) n = n.substring(1);
        if (n.isEmpty()) {
            String ext = fallbackExt == null || fallbackExt.isEmpty() ? "" : "." + fallbackExt.toLowerCase(Locale.ROOT);
            n = fallbackBase + ext;
        }
        if (n.length() > 120) {
            int dot = n.lastIndexOf('.');
            String ext = dot > 0 && n.length() - dot <= 10 ? n.substring(dot) : "";
            n = n.substring(0, 120 - ext.length()) + ext;
        }
        return n;
    }

    /**
     * History is read newest → oldest; the cursor is the smallest id handled so far
     * (0 = not started). Returns the next offset_id for messages.search.
     */
    public static int nextOffset(int cursor) {
        return Math.max(cursor, 0);
    }

    public static int advance(int cursor, int pageMinId) {
        if (pageMinId <= 0) return cursor;
        return cursor == 0 ? pageMinId : Math.min(cursor, pageMinId);
    }
}
