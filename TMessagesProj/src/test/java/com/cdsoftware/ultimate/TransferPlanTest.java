package com.cdsoftware.ultimate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cdsoftware.ultimate.transfer.TransferPlan;
import com.cdsoftware.ultimate.transfer.TransferPlan.Filter;
import com.cdsoftware.ultimate.transfer.TransferPlan.Kind;
import com.cdsoftware.ultimate.transfer.TransferPlan.Msg;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;

import org.junit.Test;

public class TransferPlanTest {

    private static Msg m(int id, Kind k) {
        return new Msg(id, k, 0, 0, 1000, 0, false, false);
    }

    private static Msg album(int id, long group) {
        return new Msg(id, Kind.PHOTO, 0, 0, 1000, group, false, false);
    }

    @Test public void sortsAndSkipsAlreadySent() {
        List<List<Integer>> b = TransferPlan.batches(Arrays.asList(m(5, Kind.TEXT), m(3, Kind.TEXT), m(4, Kind.TEXT)),
                new Filter(), new HashSet<>(Collections.singletonList(4)));
        assertEquals(Collections.singletonList(Arrays.asList(3, 5)), b);
    }

    @Test public void protectedAndServiceMessagesNeverGo() {
        Msg prot = new Msg(1, Kind.VIDEO, 0, 0, 1000, 0, true, false);
        Msg svc = new Msg(2, Kind.OTHER, 0, 0, 1000, 0, false, true);
        assertTrue(TransferPlan.batches(Arrays.asList(prot, svc), new Filter(), null).isEmpty());
    }

    @Test public void filtersByKindSizeDurationDate() {
        Filter f = new Filter();
        f.kinds = EnumSet.of(Kind.VIDEO);
        f.minSize = 100;
        f.maxDuration = 60;
        f.fromDate = 500;
        assertTrue(f.matches(new Msg(1, Kind.VIDEO, 200, 30, 600, 0, false, false)));
        assertFalse("kind", f.matches(new Msg(1, Kind.PHOTO, 200, 30, 600, 0, false, false)));
        assertFalse("too small", f.matches(new Msg(1, Kind.VIDEO, 50, 30, 600, 0, false, false)));
        assertFalse("too long", f.matches(new Msg(1, Kind.VIDEO, 200, 90, 600, 0, false, false)));
        assertFalse("too old", f.matches(new Msg(1, Kind.VIDEO, 200, 30, 400, 0, false, false)));
    }

    @Test public void batchesOfAtMost100() {
        List<Msg> page = new ArrayList<>();
        for (int i = 1; i <= 250; i++) page.add(m(i, Kind.TEXT));
        List<List<Integer>> b = TransferPlan.batches(page, new Filter(), null);
        assertEquals(3, b.size());
        assertEquals(100, b.get(0).size());
        assertEquals(50, b.get(2).size());
        assertEquals(Integer.valueOf(250), b.get(2).get(49));
    }

    @Test public void albumIsNeverSplit() {
        List<Msg> page = new ArrayList<>();
        for (int i = 1; i <= 97; i++) page.add(m(i, Kind.TEXT));
        for (int i = 98; i <= 102; i++) page.add(album(i, 77L)); // would straddle the 100 boundary
        List<List<Integer>> b = TransferPlan.batches(page, new Filter(), null);
        assertEquals(2, b.size());
        assertEquals(97, b.get(0).size());
        assertEquals(Arrays.asList(98, 99, 100, 101, 102), b.get(1));
    }

    @Test public void resumePointAndFloodWait() {
        assertEquals(9, TransferPlan.maxId(Arrays.asList(m(3, Kind.TEXT), m(9, Kind.TEXT)), 5));
        assertEquals(12, TransferPlan.maxId(Collections.emptyList(), 12));
        assertEquals(37, TransferPlan.floodWaitSeconds("FLOOD_WAIT_37"));
        assertEquals(5, TransferPlan.floodWaitSeconds("FLOOD_PREMIUM_WAIT_5"));
        assertEquals(-1, TransferPlan.floodWaitSeconds("CHAT_FORWARDS_RESTRICTED"));
        assertEquals(-1, TransferPlan.floodWaitSeconds(null));
    }

    @Test public void keywordAndExtensionFilters() {
        TransferPlan.Filter f = new TransferPlan.Filter();
        TransferPlan.Msg pdf = new TransferPlan.Msg(1, TransferPlan.Kind.DOCUMENT, 10, 0, 0, 0, false, false, "Yeni kitap", "Roman.PDF");
        TransferPlan.Msg zip = new TransferPlan.Msg(2, TransferPlan.Kind.DOCUMENT, 10, 0, 0, 0, false, false, "", "arsiv.zip");
        TransferPlan.Msg vid = new TransferPlan.Msg(3, TransferPlan.Kind.VIDEO, 10, 5, 0, 0, false, false, "İSTANBUL turu", "");
        f.extensions = TransferPlan.Filter.parseExtensions(".pdf, EPUB");
        org.junit.Assert.assertTrue(f.matches(pdf));
        org.junit.Assert.assertFalse(f.matches(zip));
        org.junit.Assert.assertTrue("extensions only filter documents", f.matches(vid));
        f.extensions.clear();
        f.keywords = TransferPlan.Filter.parseKeywords("istanbul, roman");
        org.junit.Assert.assertTrue("Turkish İ folds to i", f.matches(vid));
        org.junit.Assert.assertTrue("file name is searched", f.matches(pdf));
        org.junit.Assert.assertFalse(f.matches(zip));
        org.junit.Assert.assertEquals("gz", TransferPlan.extensionOf("a.tar.GZ"));
        org.junit.Assert.assertEquals("", TransferPlan.extensionOf("noext"));
    }
}
