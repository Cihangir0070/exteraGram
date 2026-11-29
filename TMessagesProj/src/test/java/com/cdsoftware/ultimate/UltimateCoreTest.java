package com.cdsoftware.ultimate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cdsoftware.ultimate.config.SettingsRegistry;
import com.cdsoftware.ultimate.config.SettingsRegistry.Category;
import com.cdsoftware.ultimate.links.LinkCleaner;
import com.cdsoftware.ultimate.privacy.GhostPolicy;
import com.cdsoftware.ultimate.privacy.GhostPolicy.DialogType;
import com.cdsoftware.ultimate.privacy.GhostPolicy.Packet;
import com.cdsoftware.ultimate.privacy.GhostPolicy.Rule;

import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class UltimateCoreTest {

    // ---------- GhostPolicy ----------

    @Test public void normalProfileSendsEverything() {
        GhostPolicy p = new GhostPolicy();
        for (Packet k : Packet.values()) assertTrue(k.name(), p.shouldSend(1L, DialogType.USER, k));
        assertTrue(p.shouldSendOnline());
    }

    @Test public void ghostProfileHidesEverything() {
        GhostPolicy p = new GhostPolicy();
        assertTrue(p.activate("ghost"));
        for (Packet k : Packet.values()) assertFalse(k.name(), p.shouldSend(1L, DialogType.GROUP, k));
        assertFalse(p.shouldSendOnline());
    }

    @Test public void unknownProfileIsIgnored() {
        GhostPolicy p = new GhostPolicy();
        assertFalse(p.activate("missing"));
        assertEquals("normal", p.getActive().id);
    }

    @Test public void dialogRuleBeatsTypeRuleBeatsProfile() {
        GhostPolicy p = new GhostPolicy();
        p.activate("ghost");
        p.setTypeRule(DialogType.USER, Packet.READ, Rule.SEND);
        p.setDialogRule(42L, Packet.READ, Rule.HIDE);
        assertFalse("dialog rule", p.shouldSend(42L, DialogType.USER, Packet.READ));
        assertTrue("type rule", p.shouldSend(7L, DialogType.USER, Packet.READ));
        assertFalse("profile", p.shouldSend(7L, DialogType.CHANNEL, Packet.READ));
    }

    @Test public void inheritRemovesRule() {
        GhostPolicy p = new GhostPolicy();
        p.setDialogRule(5L, Packet.TYPING, Rule.HIDE);
        assertFalse(p.shouldSend(5L, DialogType.USER, Packet.TYPING));
        p.setDialogRule(5L, Packet.TYPING, Rule.INHERIT);
        assertEquals(Rule.INHERIT, p.getDialogRule(5L, Packet.TYPING));
        assertTrue(p.shouldSend(5L, DialogType.USER, Packet.TYPING));
    }

    @Test public void customProfileDefaultsMissingPacketsToSend() {
        GhostPolicy p = new GhostPolicy();
        p.addProfile(new GhostPolicy.Profile("work", "Work",
                Collections.singletonMap(Packet.READ, false)));
        p.activate("work");
        assertFalse(p.shouldSend(1L, DialogType.USER, Packet.READ));
        assertTrue(p.shouldSend(1L, DialogType.USER, Packet.TYPING));
    }

    @Test public void typingActionMapping() {
        assertEquals(Packet.TYPING, GhostPolicy.forTypingAction(0));
        assertEquals(Packet.RECORDING, GhostPolicy.forTypingAction(1));
        assertEquals(Packet.RECORDING, GhostPolicy.forTypingAction(7));
        assertEquals(Packet.UPLOAD, GhostPolicy.forTypingAction(4));
        assertEquals("cancel always goes out", null, GhostPolicy.forTypingAction(2));
        assertEquals("emoji interaction always goes out", null, GhostPolicy.forTypingAction(11));
    }

    // ---------- LinkCleaner ----------

    private final LinkCleaner c = new LinkCleaner();

    @Test public void removesUtmAndClickIds() {
        assertEquals("https://ex.com/a?id=5",
                c.clean("https://ex.com/a?utm_source=tg&id=5&fbclid=XYZ&utm_medium=x"));
    }

    @Test public void dropsQuestionMarkWhenNothingLeft() {
        assertEquals("https://ex.com/a#top", c.clean("https://ex.com/a?utm_source=tg#top"));
    }

    @Test public void untouchedLinkIsSameInstance() {
        String u = "https://ex.com/a?id=5&q=b%20c";
        assertTrue(u == c.clean(u));
    }

    @Test public void keepsFragmentAndEncoding() {
        assertEquals("https://ex.com/?q=a%26b#frag",
                c.clean("https://ex.com/?gclid=1&q=a%26b#frag"));
    }

    @Test public void siOnlyStrippedOnTrackingHosts() {
        assertEquals("https://open.spotify.com/track/1",
                c.clean("https://open.spotify.com/track/1?si=abc"));
        assertEquals("https://example.org/s?si=abc",
                c.clean("https://example.org/s?si=abc"));
    }

    @Test public void caseInsensitiveAndUserExtras() {
        LinkCleaner x = new LinkCleaner(LinkCleaner.DEFAULT_PARAMS, Collections.singleton(" Ref "));
        assertEquals("https://ex.com/p?keep=1", x.clean("https://ex.com/p?UTM_Campaign=a&REF=me&keep=1"));
    }

    @Test public void hostParsingHandlesUserInfoAndPort() {
        assertEquals("youtube.com", invokeHost("https://user:pw@youtube.com:443/watch"));
    }

    private static String invokeHost(String head) {
        try {
            java.lang.reflect.Method m = LinkCleaner.class.getDeclaredMethod("hostOf", String.class);
            m.setAccessible(true);
            return (String) m.invoke(null, head);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    // ---------- SettingsRegistry ----------

    private SettingsRegistry registry() {
        SettingsRegistry r = new SettingsRegistry();
        r.register("ult_saveDeletedMessages", Category.MESSAGES, "Silinen mesajları kaydet",
                "Silinen mesajlar yerel geçmişte tutulur", "geçmiş", "history");
        r.register("ult_ghostActiveProfile", Category.PRIVACY, "Gizlilik profili",
                "Tek dokunuşla Ghost Mode", "hayalet", "ghost");
        r.register("ult_downloadMaxParallel", Category.MEDIA_DOWNLOADS, "Eşzamanlı İndirme sayısı",
                "Aynı anda kaç dosya indirilsin", "indir", "download");
        return r;
    }

    @Test public void thirteenCategories() {
        assertEquals(13, Category.values().length);
    }

    @Test public void turkishInsensitiveSearch() {
        SettingsRegistry r = registry();
        assertEquals("ult_downloadMaxParallel", r.search("INDIRME").get(0).key);
        assertEquals("ult_downloadMaxParallel", r.search("indirme").get(0).key);
        assertEquals("ult_saveDeletedMessages", r.search("silinen mesajlari").get(0).key);
        assertEquals("ult_saveDeletedMessages", r.search("GEÇMİŞ").get(0).key);
    }

    @Test public void allWordsMustMatch() {
        assertTrue(registry().search("ghost indir").isEmpty());
        assertTrue(registry().search("   ").isEmpty());
    }

    @Test public void titleMatchesRankFirst() {
        SettingsRegistry r = new SettingsRegistry();
        // Registered first, matches only in its description.
        r.register("ult_ai", Category.AI, "Yapay zekâ", "Gizlilik için onay ister");
        r.register("ult_ghostActiveProfile", Category.PRIVACY, "Gizlilik profili", "Tek dokunuşla geçiş");
        List<SettingsRegistry.Entry> hits = r.search("gizlilik");
        assertEquals("ult_ghostActiveProfile", hits.get(0).key);
        assertEquals(2, hits.size());
    }

    @Test(expected = IllegalStateException.class)
    public void duplicateKeyFails() {
        SettingsRegistry r = registry();
        r.register("ult_ghostActiveProfile", Category.PRIVACY, "x", "y");
    }

    @Test public void categoryFilter() {
        assertEquals(1, registry().inCategory(Category.PRIVACY).size());
        assertEquals(0, registry().inCategory(Category.PROXY).size());
    }
}
