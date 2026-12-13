package com.github.tvbox.osc.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class IJKOptionParserTest {

    @Test
    public void nullOrEmptyConfigProducesNoOptions() {
        assertTrue(IJKOptionParser.parse(null).isEmpty());
        assertTrue(IJKOptionParser.parse(new LinkedHashMap<String, String>()).isEmpty());
        assertFalse(IJKOptionParser.hasOption(null, "probesize"));
    }

    @Test
    public void parsesNumericAndStringOptions() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put("1|probesize", "5242880");
        source.put("4|mediacodec", "1");

        List<IJKOptionParser.Option> parsed = IJKOptionParser.parse(source);
        assertEquals(2, parsed.size());
        assertEquals(1, parsed.get(0).category);
        assertEquals("probesize", parsed.get(0).name);
        assertEquals("5242880", parsed.get(0).value);
        assertEquals(4, parsed.get(1).category);
        assertEquals("mediacodec", parsed.get(1).name);
    }

    @Test
    public void skipsMalformedAndOutOfRangeEntries() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put("missing-separator", "1");
        source.put("1|extra|separator", "1");
        source.put("x|bad-category", "1");
        source.put("0|bad-category", "1");
        source.put("5|bad-category", "1");
        source.put("1|   ", "1");
        source.put("2|missing-value", null);
        source.put("2|empty-value", "   ");
        source.put("2|valid", "yes");

        List<IJKOptionParser.Option> parsed = IJKOptionParser.parse(source);
        assertEquals(1, parsed.size());
        assertEquals("valid", parsed.get(0).name);
    }

    @Test
    public void hasOptionOnlyRecognizesValidConfiguredEntries() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put("bad|probesize", "1");
        source.put("1|framedrop", "1");

        assertFalse(IJKOptionParser.hasOption(source, "probesize"));
        assertTrue(IJKOptionParser.hasOption(source, "framedrop"));
        assertFalse(IJKOptionParser.hasOption(source, "unknown"));
    }
}
