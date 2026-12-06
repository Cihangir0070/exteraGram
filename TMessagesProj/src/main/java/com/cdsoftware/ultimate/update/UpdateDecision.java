/*
 * Montengram — based on exteraGram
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

    /** Same as {@link #pickAsset(List, String[], String)} without a flavor preference. */
    public static int pickAsset(List<String> assetNames, String[] deviceAbis) {
        return pickAsset(assetNames, deviceAbis, null);
    }

    /**
     * Picks the APK for this device. Assets are named
     * "Montengram-&lt;flavor&gt;-&lt;abi&gt;-&lt;date&gt;.apk"; when any asset names the running
     * flavor ("lite"/"full"), only those are considered, so a lite install is never
     * offered the full build or the other way round. Within that set an asset naming
     * one of the device's ABIs wins, then a universal one, then any APK.
     *
     * @param assetNames  file names of the release assets
     * @param deviceAbis  Build.SUPPORTED_ABIS, most preferred first
     * @param flavor      app type flavor of the running build, or null
     * @return index into assetNames, or -1 if there is no APK
     */
    public static int pickAsset(List<String> assetNames, String[] deviceAbis, String flavor) {
        if (assetNames == null) return -1;
        boolean[] allowed = new boolean[assetNames.size()];
        String fl = flavor == null ? "" : "-" + lower(flavor) + "-";
        boolean anyFlavored = false;
        for (int i = 0; i < assetNames.size(); i++) {
            String n = lower(assetNames.get(i));
            if (!fl.isEmpty() && n.endsWith(".apk") && n.contains(fl)) {
                anyFlavored = true;
            }
        }
        for (int i = 0; i < assetNames.size(); i++) {
            String n = lower(assetNames.get(i));
            allowed[i] = n.endsWith(".apk") && (!anyFlavored || n.contains(fl));
        }
        if (deviceAbis != null) {
            for (String abi : deviceAbis) {
                if (abi == null) continue;
                String a = lower(abi);
                for (int i = 0; i < assetNames.size(); i++) {
                    if (allowed[i] && lower(assetNames.get(i)).contains(a)) return i;
                }
            }
        }
        for (int i = 0; i < assetNames.size(); i++) {
            String n = lower(assetNames.get(i));
            if (allowed[i] && (n.contains("universal") || n.contains("afat"))) return i;
        }
        for (int i = 0; i < assetNames.size(); i++) {
            if (allowed[i]) return i;
        }
        return -1;
    }

    /**
     * Finds the expected SHA-256 of {@code fileName} in a "SHA256SUMS" file
     * (sha256sum format: "&lt;64 hex&gt;  &lt;name&gt;" or "&lt;64 hex&gt; *&lt;name&gt;").
     *
     * @return lower-case hex digest, or null if the file is not listed
     */
    public static String expectedSha256(String sums, String fileName) {
        if (sums == null || fileName == null) return null;
        for (String raw : sums.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.length() < 66) continue;
            String hash = line.substring(0, 64);
            if (!hash.matches("[0-9a-fA-F]{64}")) continue;
            String name = line.substring(64).trim();
            if (name.startsWith("*")) name = name.substring(1);
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
            if (name.equals(fileName)) return hash.toLowerCase(Locale.ROOT);
        }
        return null;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
