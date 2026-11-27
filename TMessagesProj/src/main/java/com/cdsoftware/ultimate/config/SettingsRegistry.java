/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.config;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Central index of every Ultimate setting: which centre it belongs to, its
 * title, description and search keywords. The settings screens are built from
 * this index and the in-settings search reads it, so a setting that is not
 * registered here cannot exist.
 * <p>
 * Pure Java: titles are passed in already localised (LocaleController on
 * Android), which keeps this class testable on the JVM.
 */
public final class SettingsRegistry {

    /** The 13 settings centres from the project brief, in display order. */
    public enum Category {
        PRIVACY, MESSAGES, CHATS, MEDIA_DOWNLOADS, APPEARANCE, AI, TRANSLATION,
        SECURITY, PROXY, CAMERA_VIDEO, NOTIFICATIONS, PERFORMANCE, ADVANCED
    }

    public static final class Entry {
        public final String key;
        public final Category category;
        public final String title;
        public final String description;
        public final String[] keywords;
        final String haystack;

        Entry(String key, Category category, String title, String description, String[] keywords) {
            this.key = key;
            this.category = category;
            this.title = title;
            this.description = description;
            this.keywords = keywords == null ? new String[0] : keywords.clone();
            StringBuilder sb = new StringBuilder(fold(title)).append(' ').append(fold(description));
            for (String k : this.keywords) sb.append(' ').append(fold(k));
            haystack = sb.toString();
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();

    /** @throws IllegalStateException on a duplicate key, so collisions surface at startup. */
    public Entry register(String key, Category category, String title, String description, String... keywords) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("key");
        if (entries.containsKey(key)) throw new IllegalStateException("Duplicate setting key: " + key);
        Entry e = new Entry(key, category, title == null ? "" : title, description == null ? "" : description, keywords);
        entries.put(key, e);
        return e;
    }

    public Entry get(String key) {
        return entries.get(key);
    }

    public List<Entry> inCategory(Category c) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries.values()) if (e.category == c) out.add(e);
        return out;
    }

    public int size() {
        return entries.size();
    }

    /**
     * Every word of the query must occur somewhere in the entry. Title matches
     * rank above description/keyword matches; ties keep registration order.
     */
    public List<Entry> search(String query) {
        String q = fold(query).trim();
        if (q.isEmpty()) return Collections.emptyList();
        String[] words = q.split("\\s+");
        List<Entry> hits = new ArrayList<>();
        Map<Entry, Integer> score = new LinkedHashMap<>();
        for (Entry e : entries.values()) {
            boolean all = true;
            for (String w : words) {
                if (!e.haystack.contains(w)) { all = false; break; }
            }
            if (!all) continue;
            String t = fold(e.title);
            int s = 0;
            for (String w : words) if (t.contains(w)) s += t.startsWith(w) ? 3 : 2;
            score.put(e, s);
            hits.add(e);
        }
        hits.sort(Comparator.comparingInt((Entry e) -> -score.get(e)));
        return hits;
    }

    /**
     * Lower-cases with Turkish rules in mind and strips diacritics, so
     * "İndir", "indir", "INDIR" and "ındır" all match, and "gizlilik" finds "Gizlilik".
     */
    static String fold(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case 'İ': case 'I': case 'ı': sb.append('i'); break;
                case 'Ş': case 'ş': sb.append('s'); break;
                case 'Ğ': case 'ğ': sb.append('g'); break;
                case 'Ü': case 'ü': sb.append('u'); break;
                case 'Ö': case 'ö': sb.append('o'); break;
                case 'Ç': case 'ç': sb.append('c'); break;
                default: sb.append(c);
            }
        }
        String n = Normalizer.normalize(sb.toString(), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return n.toLowerCase(Locale.ROOT);
    }
}
