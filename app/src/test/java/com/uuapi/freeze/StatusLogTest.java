package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/** Tests for the status store encoding used by {@link FreezeProvider} and the UI. */
public final class StatusLogTest {

    @Test
    public void parsesAnEmptyStore() {
        assertTrue(StatusLog.parse(null).isEmpty());
        assertTrue(StatusLog.parse("").isEmpty());
        assertEquals(0L, StatusLog.lastTimestamp(""));
    }

    @Test
    public void appendsAndParsesRoundTrip() {
        String stored = StatusLog.append("", 1000L, "preparing com.example.app", 5);
        List<StatusLog.Entry> entries = StatusLog.parse(stored);
        assertEquals(1, entries.size());
        assertEquals(1000L, entries.get(0).timestamp);
        assertEquals("preparing com.example.app", entries.get(0).message);
        assertEquals(1000L, StatusLog.lastTimestamp(stored));
    }

    @Test
    public void keepsOnlyTheNewestEntries() {
        String stored = "";
        for (int i = 0; i < 10; i++) {
            stored = StatusLog.append(stored, 1000L + i, "event " + i, 3);
        }
        List<StatusLog.Entry> entries = StatusLog.parse(stored);
        assertEquals(3, entries.size());
        assertEquals("event 7", entries.get(0).message);
        assertEquals("event 9", entries.get(2).message);
    }

    @Test
    public void keepsMultiLineMessagesOnOneLine() {
        String stored = StatusLog.append("", 1L, "line one\nline two\r\nthree", 5);
        assertEquals(1, StatusLog.parse(stored).size());
        assertEquals("line one line two  three", StatusLog.parse(stored).get(0).message);
    }

    @Test
    public void keepsADamagedLineInsteadOfDroppingIt() {
        List<StatusLog.Entry> entries = StatusLog.parse("no timestamp here\n2000\tok");
        assertEquals(2, entries.size());
        assertEquals(0L, entries.get(0).timestamp);
        assertEquals("no timestamp here", entries.get(0).message);
        assertEquals(2000L, entries.get(1).timestamp);
    }

    @Test
    public void toleratesANonNumericTimestamp() {
        List<StatusLog.Entry> entries = StatusLog.parse("abc\tmessage");
        assertEquals(1, entries.size());
        assertEquals(0L, entries.get(0).timestamp);
        assertEquals("message", entries.get(0).message);
    }

    @Test
    public void reportsTheLastTimestampOfAGroup() {
        String stored = StatusLog.append(
                StatusLog.append("", 10L, "a", 5), 20L, "b", 5);
        assertEquals(20L, StatusLog.lastTimestamp(stored));
    }
}
