/*
 * Montegram — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.net;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;

import com.cdsoftware.ultimate.config.UltimateConfig;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Wi-Fi preference and mobile data limit for Montegram's heavy background work
 * (personal-archive copies and the download center).
 *
 * <ul>
 *   <li>"Sadece Wi-Fi": on a metered (mobile) connection the work waits and goes on
 *       by itself when Wi-Fi is back.</li>
 *   <li>"Günlük mobil veri sınırı": bytes moved on mobile data are counted per day;
 *       at the limit the work waits until the next day or Wi-Fi.</li>
 * </ul>
 */
public final class NetGuard {

    public interface Running {
        boolean isRunning();
    }

    public interface Note {
        void set(String note);
    }

    private static final String PREFS = "montegram_net";
    private static final long MB = 1024L * 1024L;

    private NetGuard() {
    }

    /** True on mobile data (or any metered network); false on Wi-Fi / Ethernet / unmetered. */
    public static boolean isMetered() {
        try {
            Context ctx = ApplicationLoader.applicationContext;
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            if (Build.VERSION.SDK_INT >= 23) {
                Network n = cm.getActiveNetwork();
                if (n == null) return false; // no network at all: the request itself will wait
                NetworkCapabilities c = cm.getNetworkCapabilities(n);
                if (c == null) return false;
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    return false;
                }
                return !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
            }
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.getType() == ConnectivityManager.TYPE_MOBILE;
        } catch (Throwable e) {
            FileLog.e(e);
            return false;
        }
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    /** Bytes moved on mobile data today by Montegram's background tools. */
    public static long mobileBytesToday() {
        SharedPreferences p = prefs();
        return today().equals(p.getString("day", "")) ? p.getLong("bytes", 0) : 0;
    }

    /** Counts bytes towards today's mobile total when the current connection is metered. */
    public static synchronized void account(long bytes) {
        if (bytes <= 0 || !isMetered()) return;
        String day = today();
        SharedPreferences p = prefs();
        long now = day.equals(p.getString("day", "")) ? p.getLong("bytes", 0) : 0;
        p.edit().putString("day", day).putLong("bytes", now + bytes).apply();
    }

    /** Why heavy work may not run right now, or null if it may. */
    public static String blockReason() {
        if (!isMetered()) return null;
        if (UltimateConfig.getNetWifiOnly()) return "Wi-Fi bekleniyor (Sadece Wi-Fi açık)";
        int limitMb = UltimateConfig.getMobileDailyLimitMb();
        if (limitMb > 0 && mobileBytesToday() >= limitMb * MB) {
            return "Günlük mobil veri sınırı (" + limitMb + " MB) doldu; Wi-Fi ya da yarın devam eder";
        }
        return null;
    }

    /**
     * Blocks while the work must wait; shows why through {@code note} and clears it after.
     *
     * @return false if the work was stopped meanwhile
     */
    public static boolean waitUntilAllowed(Running running, Note note) {
        boolean noted = false;
        while (running.isRunning()) {
            String reason = blockReason();
            if (reason == null) {
                if (noted) note.set(null);
                return true;
            }
            if (!noted) {
                note.set(reason);
                noted = true;
            }
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        if (noted) note.set(null);
        return false;
    }

    public static String formatBytes(long bytes) {
        if (bytes < MB) return Math.max(1, bytes / 1024) + " KB";
        if (bytes < 1024 * MB) return String.format(Locale.US, "%.1f MB", bytes / (double) MB);
        return String.format(Locale.US, "%.2f GB", bytes / (double) (1024 * MB));
    }
}
