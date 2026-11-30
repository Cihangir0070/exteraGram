package com.cdsoftware.ultimate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.cdsoftware.ultimate.download.DownloadPlan;
import com.cdsoftware.ultimate.download.DownloadPlan.Kind;

import org.junit.Test;

public class DownloadPlanTest {

    @Test public void saveTypes() {
        assertEquals(0, DownloadPlan.saveType(Kind.PHOTO));
        assertEquals(1, DownloadPlan.saveType(Kind.VIDEO));
        assertEquals(2, DownloadPlan.saveType(Kind.DOCUMENT));
        assertEquals(3, DownloadPlan.saveType(Kind.AUDIO));
    }

    @Test public void keepsNameAndExtension() {
        assertEquals("Ders Notu 1.pdf", DownloadPlan.safeName("Ders Notu 1.pdf", "x", "bin"));
        assertEquals("a_b_c.mp4", DownloadPlan.safeName("a/b:c.mp4", "x", "bin"));
        assertEquals("hidden.txt", DownloadPlan.safeName("..hidden.txt", "x", "bin"));
    }

    @Test public void fallbackWhenNoName() {
        assertEquals("photo_42.jpg", DownloadPlan.safeName(null, "photo_42", "JPG"));
        assertEquals("doc_1", DownloadPlan.safeName("  ", "doc_1", ""));
    }

    @Test public void longNamesKeepExtension() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) sb.append('a');
        String n = DownloadPlan.safeName(sb + ".mkv", "x", "bin");
        assertEquals(120, n.length());
        assertTrue(n.endsWith(".mkv"));
    }

    @Test public void cursorMovesTowardOlder() {
        assertEquals(0, DownloadPlan.nextOffset(0));
        int c = DownloadPlan.advance(0, 900);
        assertEquals(900, c);
        c = DownloadPlan.advance(c, 800);
        assertEquals(800, c);
        assertEquals(800, DownloadPlan.advance(c, 950));
        assertEquals(800, DownloadPlan.advance(c, 0));
    }
}
