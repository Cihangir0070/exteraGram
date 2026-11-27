/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.update;

import android.app.Activity;
import android.os.Build;

import com.exteragram.messenger.updater.UpdaterUtils;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.AlertDialog;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks this project's own GitHub releases instead of exteraGram's update
 * channel, so the app is never offered an official exteraGram build (which is
 * signed with a different key and could not install over this one anyway).
 * <p>
 * Flow: GitHub API → "Yeni sürüm var" dialog → download with progress →
 * exteraGram's PackageInstaller-based installer.
 */
public final class UltimateUpdater {

    public static final String REPO = "Cihangir0070/exteraGram";
    private static final String LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final long MIN_INTERVAL_MS = 15 * 60 * 1000L;

    private static long lastCheck;
    private static volatile boolean busy;

    private UltimateUpdater() {
    }

    /** True when this build came from CI and can update itself. */
    public static boolean isEnabled() {
        return BuildConfig.ULTIMATE_BUILD > 0;
    }

    /**
     * @param manual true when the user asked (always checks and reports "up to date");
     *               false for the silent check on app start (rate-limited).
     */
    public static void check(Activity activity, boolean manual) {
        if (activity == null || busy) return;
        long now = System.currentTimeMillis();
        if (!manual && now - lastCheck < MIN_INTERVAL_MS) return;
        lastCheck = now;
        busy = true;
        Utilities.globalQueue.postRunnable(() -> {
            try {
                JSONObject release = new JSONObject(get(LATEST));
                String tag = release.optString("tag_name");
                if (!UpdateDecision.isNewer(tag, BuildConfig.ULTIMATE_BUILD)) {
                    if (manual) toast(activity, "Uygulama güncel (sürüm " + BuildConfig.ULTIMATE_BUILD + ").");
                    return;
                }
                JSONArray assets = release.optJSONArray("assets");
                List<String> names = new ArrayList<>();
                List<String> urls = new ArrayList<>();
                List<Long> sizes = new ArrayList<>();
                for (int i = 0; assets != null && i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    names.add(a.optString("name"));
                    urls.add(a.optString("browser_download_url"));
                    sizes.add(a.optLong("size"));
                }
                int pick = UpdateDecision.pickAsset(names, Build.SUPPORTED_ABIS);
                if (pick < 0) return;
                int build = UpdateDecision.buildNumber(tag);
                String url = urls.get(pick);
                long size = sizes.get(pick);
                AndroidUtilities.runOnUIThread(() -> offer(activity, build, url, size));
            } catch (Throwable e) {
                FileLog.e(e);
                if (manual) toast(activity, "Güncelleme denetlenemedi. İnternet bağlantısını kontrol edin.");
            } finally {
                busy = false;
            }
        });
    }

    private static void offer(Activity activity, int build, String url, long size) {
        if (activity.isFinishing()) return;
        String mb = size > 0 ? String.format(java.util.Locale.US, " (%.1f MB)", size / 1048576f) : "";
        new AlertDialog.Builder(activity)
                .setTitle("Yeni sürüm var")
                .setMessage("Sürüm " + build + " hazır" + mb + ".\nŞimdiki sürüm: " + BuildConfig.ULTIMATE_BUILD + ".")
                .setPositiveButton("Güncelle", (d, w) -> download(activity, build, url))
                .setNegativeButton("Sonra", null)
                .show();
    }

    private static void download(Activity activity, int build, String url) {
        AlertDialog progress = new AlertDialog(activity, AlertDialog.ALERT_TYPE_SPINNER);
        progress.setCanCancel(false);
        progress.show();
        Utilities.globalQueue.postRunnable(() -> {
            File dir = new File(activity.getCacheDir(), "ultimate_updates");
            File apk = new File(dir, "ultimate-" + build + ".apk");
            try {
                if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("mkdirs " + dir);
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) if (!f.equals(apk)) f.delete();
                if (!apk.exists() || apk.length() == 0) {
                    File part = new File(dir, apk.getName() + ".part");
                    HttpURLConnection c = open(url);
                    try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                        byte[] buf = new byte[64 * 1024];
                        int r;
                        while ((r = in.read(buf)) >= 0) out.write(buf, 0, r);
                    } finally {
                        c.disconnect();
                    }
                    if (!part.renameTo(apk)) throw new java.io.IOException("rename " + part);
                }
                AndroidUtilities.runOnUIThread(() -> {
                    progress.dismiss();
                    UpdaterUtils.installApkFile(activity, apk);
                });
            } catch (Throwable e) {
                FileLog.e(e);
                apk.delete();
                AndroidUtilities.runOnUIThread(() -> {
                    progress.dismiss();
                    toast(activity, "İndirme başarısız: " + e.getMessage());
                });
            }
        });
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream");
        c.setRequestProperty("User-Agent", "AyuGramUltimate/" + BuildConfig.ULTIMATE_BUILD);
        int code = c.getResponseCode();
        if (code / 100 != 2) {
            c.disconnect();
            throw new java.io.IOException("HTTP " + code);
        }
        return c;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) >= 0) bos.write(buf, 0, r);
            return bos.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static void toast(Activity activity, String text) {
        AndroidUtilities.runOnUIThread(() ->
                android.widget.Toast.makeText(activity, text, android.widget.Toast.LENGTH_LONG).show());
    }
}
