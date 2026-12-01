package com.cdsoftware.ultimate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cdsoftware.ultimate.filters.WordFilter;

import org.junit.Test;

public class WordFilterTest {

    @Test public void plainWordsIgnoreCaseTurkish() {
        WordFilter f = WordFilter.parse("istanbul\nREKLAM\n\n# yorum");
        assertEquals(2, f.size());
        assertTrue(f.matches("İSTANBUL'da buluşalım"));
        assertTrue(f.matches("ISTANBUL"));
        assertTrue(f.matches("Bugün reklam yok"));
        assertFalse(f.matches("Ankara"));
        assertFalse(f.matches(null));
    }

    @Test public void regexLines() {
        WordFilter f = WordFilter.parse("re: \\bbit\\.ly/\\S+\nre:(");
        assertEquals(1, f.size());
        assertEquals(1, f.invalidPatterns().size());
        assertTrue(f.matches("tıkla bit.ly/abc"));
        assertFalse(f.matches("orbit.ly"));
    }

    @Test public void empty() {
        assertTrue(WordFilter.parse("  \n#x").isEmpty());
        assertFalse(WordFilter.parse("").matches("herhangi"));
    }
}
