package com.cdsoftware.ultimate;

import static org.junit.Assert.assertEquals;

import com.cdsoftware.ultimate.contacts.BlockGuess;
import com.cdsoftware.ultimate.contacts.BlockGuess.Seen;
import com.cdsoftware.ultimate.contacts.BlockGuess.Verdict;

import org.junit.Test;

public class BlockGuessTest {

    @Test public void visibleUserIsFine() {
        assertEquals(Verdict.NONE, BlockGuess.judge(-1, Seen.VISIBLE, false, false));
        assertEquals(Verdict.NONE, BlockGuess.judge(-1, Seen.HIDDEN, false, false));
        assertEquals(Verdict.NONE, BlockGuess.judge(-1, Seen.EMPTY, true, false));
    }

    @Test public void emptyWithoutHistoryIsPossible() {
        assertEquals(Verdict.POSSIBLE, BlockGuess.judge(-1, Seen.EMPTY, false, false));
        assertEquals(Verdict.POSSIBLE, BlockGuess.judge(0, Seen.EMPTY, false, false));
    }

    @Test public void disappearedAfterBeingVisibleIsLikely() {
        int before = BlockGuess.snapshot(Seen.HIDDEN, true);
        assertEquals(Verdict.LIKELY, BlockGuess.judge(before, Seen.EMPTY, false, false));
    }

    @Test public void skipped() {
        assertEquals(Verdict.NONE, BlockGuess.judge(3, Seen.EMPTY, false, true));
    }

    @Test public void mergeKeepsHistory() {
        int before = BlockGuess.snapshot(Seen.VISIBLE, true);
        assertEquals(before, BlockGuess.merge(before, Seen.EMPTY, false));
        assertEquals(1, BlockGuess.merge(before, Seen.HIDDEN, false));
        assertEquals(0, BlockGuess.merge(-1, Seen.EMPTY, false));
    }
}
