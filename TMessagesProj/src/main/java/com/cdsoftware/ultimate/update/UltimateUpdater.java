/*
 * Montengram — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.update;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Checks this project's own GitHub releases instead of exteraGram's update
 * channel, so the app is never offered an official exteraGram build (which is
 * signed with a different key and could not install over this one anyway).
 * <p>
 * Flow: GitHub API → "Yeni sürüm var" dialog → download → verify → install.
 * <p>
 * Verification before anything is handed to the installer:
 * <ol>
 *   <li>the release must carry a SHA256SUMS asset listing the APK, and the
 *       downloaded file must match it (catches corrupt/truncated downloads and
 *       swapped assets);</li>
 *   <li>the APK's package name must equal ours and its signing certificate(s)
 *       must equal the certificate(s) of the installed app (a compromised
 *       release or repo cannot ship a differently-signed APK);</li>
 *   <li>its versionCode must be higher than ours.</li>
 * </ol>
 * Only non-prerelease releases are seen (/releases/latest), so beta builds that
 * CI publishes as prereleases never reach users through the updater.
 */
public final class UltimateUpdater {

    public static final String REPO = BuildConfig.ULTIMATE_REPO;
    private static final String LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String SUMS_ASSET = "SHA256SUMS";
    private static final long MIN_INTERVAL_MS = 6 * 60 * 60 * 1000L;
    private static final String PREFS = "montengram_updater";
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
        if (!isEnabled()) {
            if (manual) toast(activity, "Bu bir geliştirme derlemesi (yerel build). Otomatik güncelleme yalnızca yayınlanan sürümlerde çalışır.");
            return;
        }
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!manual && now - prefs.getLong("lastCheck", 0) < MIN_INTERVAL_MS) return;
        prefs.edit().putLong("lastCheck", now).apply();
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
                String sumsUrl = null;
                for (int i = 0; assets != null && i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    String name = a.optString("name");
                    if (SUMS_ASSET.equals(name)) {
                        sumsUrl = a.optString("browser_download_url");
                        continue;
                    }
                    names.add(name);
                    urls.add(a.optString("browser_download_url"));
                    sizes.add(a.optLong("size"));
                }
                int pick = UpdateDecision.pickAsset(names, Build.SUPPORTED_ABIS, appTypeFlavor());
                if (pick < 0) {
                    if (manual) toast(activity, "Bu cihaz için uygun APK bulunamadı.");
                    return;
                }
                String expected = sumsUrl == null ? null : UpdateDecision.expectedSha256(get(sumsUrl), names.get(pick));
                if (expected == null) {
                    // Unverifiable release: never offer it.
                    FileLog.e("updater: release " + tag + " has no SHA256SUMS entry for " + names.get(pick));
                    if (manual) toast(activity, "Yeni sürüm doğrulama bilgisi (SHA256SUMS) içermiyor, kurulmadı.");
                    return;
                }
                int build = UpdateDecision.buildNumber(tag);
                String url = urls.get(pick);
                long size = sizes.get(pick);
                AndroidUtilities.runOnUIThread(() -> offer(activity, build, url, size, expected));
            } catch (Throwable e) {
                FileLog.e(e);
                if (manual) toast(activity, "Güncelleme denetlenemedi. İnternet bağlantısını kontrol edin.");
            } finally {
                busy = false;
            }
        });
    }

    private static void offer(Activity activity, int build, String url, long size, String sha256) {
        if (activity.isFinishing()) return;
        String mb = size > 0 ? String.format(java.util.Locale.US, " (%.1f MB)", size / 1048576f) : "";
        new AlertDialog.Builder(activity)
                .setTitle("Yeni sürüm var")
                .setMessage("Sürüm " + build + " hazır" + mb + ".\nŞimdiki sürüm: " + BuildConfig.ULTIMATE_BUILD + ".")
                .setPositiveButton("Güncelle", (d, w) -> download(activity, build, url, sha256))
                .setNegativeButton("Sonra", null)
                .show();
    }

    private static void download(Activity activity, int build, String url, String sha256) {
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
                if (apk.exists() && !sha256.equals(sha256(apk))) {
                    apk.delete(); // stale or corrupt copy from an earlier attempt
                }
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
                    String got = sha256(part);
                    if (!sha256.equals(got)) {
                        part.delete();
                        throw new SecurityException("SHA-256 uyuşmuyor");
                    }
                    if (!part.renameTo(apk)) throw new java.io.IOException("rename " + part);
                }
                verifyPackage(activity, apk);
                AndroidUtilities.runOnUIThread(() -> {
                    progress.dismiss();
                    UpdaterUtils.installApkFile(activity, apk);
                });
            } catch (SecurityException e) {
                FileLog.e(e);
                apk.delete();
                AndroidUtilities.runOnUIThread(() -> {
                    progress.dismiss();
                    toast(activity, "Güncelleme doğrulanamadı ve kurulmadı: " + e.getMessage());
                });
            } catch (Throwable e) {
                FileLog.e(e);
                // keep a fully verified apk for the next attempt; only partial data is dropped
                new File(dir, apk.getName() + ".part").delete();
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
        c.setRequestProperty("User-Agent", "Montengram/" + BuildConfig.ULTIMATE_BUILD);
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

    /** "lite" or "full" (first flavor dimension), or null. */
    private static String appTypeFlavor() {
        String f = BuildConfig.FLAVOR == null ? "" : BuildConfig.FLAVOR.toLowerCase(Locale.ROOT);
        if (f.startsWith("lite")) return "lite";
        if (f.startsWith("full")) return "full";
        return null;
    }

    static String sha256(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) >= 0) md.update(buf, 0, r);
        }
        return hex(md.digest());
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return sb.toString();
    }

    /** Package name, signer and versionCode of the downloaded APK must match / exceed ours. */
    @SuppressWarnings("deprecation")
    private static void verifyPackage(Context context, File apk) throws Exception {
        PackageManager pm = context.getPackageManager();
        String ours = context.getPackageName();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (archive == null) throw new SecurityException("APK okunamadı");
        if (!ours.equals(archive.packageName)) throw new SecurityException("paket adı farklı: " + archive.packageName);
        PackageInfo installed = pm.getPackageInfo(ours, flags);
        long archiveCode = Build.VERSION.SDK_INT >= 28 ? archive.getLongVersionCode() : archive.versionCode;
        long installedCode = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
        if (archiveCode <= installedCode) throw new SecurityException("sürüm kodu yeni değil (" + archiveCode + ")");
        Set<String> a = signerDigests(archive);
        Set<String> b = signerDigests(installed);
        if (a.isEmpty() || !a.equals(b)) throw new SecurityException("imza sertifikası farklı");
    }

    @SuppressWarnings("deprecation")
    private static Set<String> signerDigests(PackageInfo info) throws Exception {
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            // the certificate(s) that signed this APK's contents (current signer, not history)
            sigs = info.signingInfo.getApkContentsSigners();
        }
        if (sigs == null) sigs = info.signatures;
        Set<String> out = new HashSet<>();
        if (sigs == null) return out;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (Signature s : sigs) {
            out.add(hex(md.digest(s.toByteArray())));
        }
        return out;
    }

    private static void toast(Activity activity, String text) {
        AndroidUtilities.runOnUIThread(() ->
                android.widget.Toast.makeText(activity, text, android.widget.Toast.LENGTH_LONG).show());
    }
}
