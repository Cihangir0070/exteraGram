/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.filters;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Word / regex rules, one per line. A plain line hides messages that contain it (case-insensitive,
 * Turkish İ/ı aware). A line starting with "re:" is a regular expression. Empty lines and lines
 * starting with "#" are ignored. Pure Java, unit-tested on the JVM.
 */
public final class WordFilter {

    private static final Locale TR = new Locale("tr", "TR");

    private final List<String> words = new ArrayList<>();
    private final List<Pattern> patterns = new ArrayList<>();
    private final List<String> invalid = new ArrayList<>();

    public static WordFilter parse(String rules) {
        WordFilter f = new WordFilter();
        if (rules == null) return f;
        for (String raw : rules.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.regionMatches(true, 0, "re:", 0, 3)) {
                String expr = line.substring(3).trim();
                if (expr.isEmpty()) continue;
                try {
                    f.patterns.add(Pattern.compile(expr, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
                } catch (PatternSyntaxException e) {
                    f.invalid.add(expr);
                }
            } else {
                f.words.add(fold(line));
            }
        }
        return f;
    }

    /** Lower-cases with Turkish rules and also maps dotless/dotted i so "İstanbul" matches "istanbul" and "ISTANBUL". */
    static String fold(String s) {
        return s.toLowerCase(TR).replace('ı', 'i');
    }

    public boolean isEmpty() {
        return words.isEmpty() && patterns.isEmpty();
    }

    public List<String> invalidPatterns() {
        return invalid;
    }

    public int size() {
        return words.size() + patterns.size();
    }

    public boolean matches(CharSequence text) {
        if (text == null || text.length() == 0 || isEmpty()) return false;
        String s = text.toString();
        if (!words.isEmpty()) {
            String folded = fold(s);
            for (String w : words) if (folded.contains(w)) return true;
        }
        for (Pattern p : patterns) if (p.matcher(s).find()) return true;
        return false;
    }
}
