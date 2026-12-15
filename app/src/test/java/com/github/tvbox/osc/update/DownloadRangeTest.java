package com.github.tvbox.osc.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DownloadRangeTest {

    @Test
    public void parsesValidContentRange() {
        DownloadRange range = DownloadRange.parse("bytes 1024-2047/8192");
        assertEquals(1024L, range.start);
        assertEquals(2047L, range.end);
        assertEquals(8192L, range.total);
        assertTrue(range.startsAt(1024L));
        assertFalse(range.startsAt(0L));
    }

    @Test
    public void parsesUnknownTotal() {
        DownloadRange range = DownloadRange.parse("bytes 10-20/*");
        assertEquals(-1L, range.total);
    }

    @Test
    public void rejectsInvalidOrMismatchedRange() {
        assertNull(DownloadRange.parse("bytes 10-5/100"));
        assertNull(DownloadRange.parse("bytes 0-100/100"));
        assertNull(DownloadRange.parse("garbage"));
    }
}
