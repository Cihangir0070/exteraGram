package com.cdsoftware.ultimate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cdsoftware.ultimate.update.UpdateDecision;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class UpdateDecisionTest {

    @Test public void parsesBuildTags() {
        assertEquals(12, UpdateDecision.buildNumber("build-12"));
        assertEquals(12, UpdateDecision.buildNumber(" BUILD-12 "));
        assertEquals(-1, UpdateDecision.buildNumber("v13.2.2"));
        assertEquals(-1, UpdateDecision.buildNumber("build-"));
        assertEquals(-1, UpdateDecision.buildNumber("build-x"));
        assertEquals(-1, UpdateDecision.buildNumber("build-0"));
        assertEquals(-1, UpdateDecision.buildNumber(null));
    }

    @Test public void onlyStrictlyNewerCiBuilds() {
        assertTrue(UpdateDecision.isNewer("build-6", 5));
        assertFalse(UpdateDecision.isNewer("build-5", 5));
        assertFalse(UpdateDecision.isNewer("build-4", 5));
        assertFalse("local build never auto-updates", UpdateDecision.isNewer("build-6", 0));
        assertFalse("foreign tag", UpdateDecision.isNewer("v99", 5));
    }

    @Test public void prefersDeviceAbi() {
        int i = UpdateDecision.pickAsset(Arrays.asList(
                "exteraGram-lite-armeabi-v7a.apk", "exteraGram-lite-arm64-v8a-271127.apk", "notes.txt"),
                new String[]{"arm64-v8a", "armeabi-v7a"});
        assertEquals(1, i);
    }

    @Test public void fallsBackToUniversalThenAnyApk() {
        assertEquals(1, UpdateDecision.pickAsset(Arrays.asList("a-x86.apk", "a-universal.apk"), new String[]{"arm64-v8a"}));
        assertEquals(0, UpdateDecision.pickAsset(Arrays.asList("app.apk", "readme.md"), new String[]{"arm64-v8a"}));
        assertEquals(-1, UpdateDecision.pickAsset(Collections.singletonList("readme.md"), new String[]{"arm64-v8a"}));
        assertEquals(-1, UpdateDecision.pickAsset(null, null));
    }

    @Test public void prefersRunningFlavor() {
        java.util.List<String> names = Arrays.asList(
                "Montengram-full-arm64-v8a-20261206.apk",
                "Montengram-lite-arm64-v8a-20261206.apk",
                "SHA256SUMS");
        String[] abis = {"arm64-v8a"};
        assertEquals(1, UpdateDecision.pickAsset(names, abis, "lite"));
        assertEquals(0, UpdateDecision.pickAsset(names, abis, "full"));
        // old unflavored names still work
        assertEquals(0, UpdateDecision.pickAsset(Collections.singletonList("Montengram-arm64-v8a-1.apk"), abis, "lite"));
    }

    @Test public void readsSha256Sums() {
        String h = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String sums = h + "  Montengram-lite-arm64-v8a-1.apk\n"
                + h.toUpperCase().replace('0', '1') + " *other.apk\r\n";
        assertEquals(h, UpdateDecision.expectedSha256(sums, "Montengram-lite-arm64-v8a-1.apk"));
        assertEquals(h.toUpperCase().replace('0', '1').toLowerCase(), UpdateDecision.expectedSha256(sums, "other.apk"));
        assertEquals(null, UpdateDecision.expectedSha256(sums, "missing.apk"));
        assertEquals(null, UpdateDecision.expectedSha256("garbage", "x.apk"));
        assertEquals(h, UpdateDecision.expectedSha256(h + "  ./sub/x.apk", "x.apk"));
    }
}
