/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.links;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Removes tracking parameters from links before they are opened or shared.
 * Original implementation (idea from momogram's query blacklist).
 * <p>
 * Only the query string is touched; scheme, host, path and fragment are kept
 * byte for byte, and non-tracking parameters keep their order and encoding.
 */
public final class LinkCleaner {

    /** Exact parameter names, compared case-insensitively. */
    public static final Set<String> DEFAULT_PARAMS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid",
            "igshid", "igsh", "mc_cid", "mc_eid", "_hsenc", "_hsmi", "mkt_tok",
            "ttclid", "srsltid", "si", "ref_src", "ref_url", "spm", "share_source"
    )));

    /** Parameter-name prefixes, e.g. utm_source, utm_medium … */
    public static final List<String> DEFAULT_PREFIXES = Collections.unmodifiableList(Arrays.asList(
            "utm_", "pk_", "vero_", "oly_"
    ));

    /**
     * Hosts where a listed name is a real parameter, not a tracker.
     * "si" on Spotify is a tracker, but on some sites it is a session or search key —
     * kept conservative: only drop "si" on hosts known to use it for tracking.
     */
    private static final Set<String> SI_TRACKING_HOSTS = new HashSet<>(Arrays.asList(
            "open.spotify.com", "youtu.be", "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com"
    ));

    private final Set<String> params;
    private final List<String> prefixes;

    public LinkCleaner() {
        this(DEFAULT_PARAMS, Collections.emptySet());
    }

    /** @param extra user-defined names from settings (Proxy/Security centre). */
    public LinkCleaner(Collection<String> base, Collection<String> extra) {
        Set<String> s = new HashSet<>();
        for (String p : base) s.add(p.toLowerCase(Locale.ROOT));
        for (String p : extra) {
            if (p == null) continue;
            String t = p.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) s.add(t);
        }
        params = s;
        prefixes = DEFAULT_PREFIXES;
    }

    /** Returns the cleaned link, or the input unchanged if nothing was removed. */
    public String clean(String url) {
        if (url == null) return null;
        int q = url.indexOf('?');
        if (q < 0) return url;
        int hash = url.indexOf('#', q);
        String head = url.substring(0, q);
        String query = hash < 0 ? url.substring(q + 1) : url.substring(q + 1, hash);
        String fragment = hash < 0 ? "" : url.substring(hash);
        String host = hostOf(head);

        String[] parts = query.split("&", -1);
        List<String> kept = new ArrayList<>(parts.length);
        boolean removed = false;
        for (String part : parts) {
            if (part.isEmpty()) continue;
            int eq = part.indexOf('=');
            String name = (eq < 0 ? part : part.substring(0, eq)).toLowerCase(Locale.ROOT);
            if (isTracking(name, host)) {
                removed = true;
            } else {
                kept.add(part);
            }
        }
        if (!removed) return url;
        StringBuilder sb = new StringBuilder(head);
        if (!kept.isEmpty()) sb.append('?').append(String.join("&", kept));
        return sb.append(fragment).toString();
    }

    boolean isTracking(String name, String host) {
        if (name.equals("si")) return params.contains("si") && host != null && SI_TRACKING_HOSTS.contains(host);
        if (params.contains(name)) return true;
        for (String p : prefixes) if (name.startsWith(p)) return true;
        return false;
    }

    static String hostOf(String head) {
        int s = head.indexOf("://");
        int start = s < 0 ? 0 : s + 3;
        int slash = head.indexOf('/', start);
        String authority = slash < 0 ? head.substring(start) : head.substring(start, slash);
        int at = authority.lastIndexOf('@');
        if (at >= 0) authority = authority.substring(at + 1);
        int colon = authority.indexOf(':');
        if (colon >= 0) authority = authority.substring(0, colon);
        return authority.toLowerCase(Locale.ROOT);
    }
}
