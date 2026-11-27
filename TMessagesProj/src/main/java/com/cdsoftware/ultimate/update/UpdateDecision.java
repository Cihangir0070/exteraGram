/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.update;

import java.util.List;
import java.util.Locale;

/**
 * Decides whether a GitHub release is newer than the running build and which
 * APK asset to download. Pure Java; the network and JSON parts live in
 * {@link UltimateUpdater}.
 * <p>
 * Release tags are "build-N" where N is the CI run number that produced the APK
 * (the same N is compiled into the app as BuildConfig.ULTIMATE_BUILD).
 */
public final class UpdateDecision {

    public static final String TAG_PREFIX = "build-";

    private UpdateDecision() {
    }

    /** @return N for "build-N", or -1 if the tag is not ours. */
    public static int buildNumber(String tag) {
        if (tag == null) return -1;
        String t = tag.trim().toLowerCase(Locale.ROOT);
        if (!t.startsWith(TAG_PREFIX)) return -1;
        try {
            int n = Integer.parseInt(t.substring(TAG_PREFIX.length()));
            return n > 0 ? n : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Local builds (ULTIMATE_BUILD = 0) never auto-update, so a developer build is not replaced. */
    public static boolean isNewer(String tag, int currentBuild) {
        int remote = buildNumber(tag);
        return currentBuild > 0 && remote > currentBuild;
    }

    /**
     * Picks the APK for this device: an asset whose name names one of the
     * device's ABIs wins, then a universal one, then any APK.
     *
     * @param assetNames  file names of the release assets
     * @param deviceAbis  Build.SUPPORTED_ABIS, most preferred first
     * @return index into assetNames, or -1 if there is no APK
     */
    public static int pickAsset(List<String> assetNames, String[] deviceAbis) {
        if (assetNames == null) return -1;
        if (deviceAbis != null) {
            for (String abi : deviceAbis) {
                if (abi == null) continue;
                String a = abi.toLowerCase(Locale.ROOT);
                for (int i = 0; i < assetNames.size(); i++) {
                    String n = lower(assetNames.get(i));
                    if (n.endsWith(".apk") && n.contains(a)) return i;
                }
            }
        }
        for (int i = 0; i < assetNames.size(); i++) {
            String n = lower(assetNames.get(i));
            if (n.endsWith(".apk") && (n.contains("universal") || n.contains("afat"))) return i;
        }
        for (int i = 0; i < assetNames.size(); i++) {
            if (lower(assetNames.get(i)).endsWith(".apk")) return i;
        }
        return -1;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
