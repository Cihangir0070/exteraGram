package com.cdsoftware.ultimate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cdsoftware.ultimate.history.DeletedRegistry;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class DeletedRegistryTest {

    @Test public void marksAndLooksUp() {
        DeletedRegistry r = new DeletedRegistry();
        r.mark(0, 100L, Arrays.asList(1, 2, 3));
        assertTrue(r.isDeleted(0, 100L, 2));
        assertFalse(r.isDeleted(0, 100L, 4));
    }

    @Test public void accountsAndDialogsAreSeparate() {
        DeletedRegistry r = new DeletedRegistry();
        r.mark(0, 100L, Collections.singletonList(5));
        assertFalse("other account", r.isDeleted(1, 100L, 5));
        assertFalse("other dialog", r.isDeleted(0, -100L, 5));
    }

    @Test public void markReturnsOnlyNewIds() {
        DeletedRegistry r = new DeletedRegistry();
        r.mark(0, 1L, Arrays.asList(1, 2));
        List<Integer> added = r.mark(0, 1L, Arrays.asList(2, 3, null));
        assertEquals(Collections.singletonList(3), added);
        assertEquals(3, r.count(0, 1L));
    }

    @Test public void emptyInputIsNoop() {
        DeletedRegistry r = new DeletedRegistry();
        assertTrue(r.mark(0, 1L, Collections.emptyList()).isEmpty());
        assertTrue(r.mark(0, 1L, null).isEmpty());
        assertEquals(0, r.size());
    }

    @Test public void clearAndUnmark() {
        DeletedRegistry r = new DeletedRegistry();
        r.mark(0, 1L, Arrays.asList(1, 2));
        r.mark(0, 2L, Arrays.asList(9));
        r.unmark(0, 1L, Collections.singletonList(1));
        assertFalse(r.isDeleted(0, 1L, 1));
        assertTrue(r.isDeleted(0, 1L, 2));
        r.clearDialog(0, 1L);
        assertEquals(0, r.count(0, 1L));
        assertEquals(1, r.size());
    }

    @Test public void largeMessageIdsAndNegativeDialogs() {
        DeletedRegistry r = new DeletedRegistry();
        r.mark(3, -1001234567890L, Collections.singletonList(Integer.MAX_VALUE));
        assertTrue(r.isDeleted(3, -1001234567890L, Integer.MAX_VALUE));
    }
}
