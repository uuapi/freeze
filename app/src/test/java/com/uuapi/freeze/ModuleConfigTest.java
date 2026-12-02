package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

/** Tests for the switch naming, decoding and defaults. */
public final class ModuleConfigTest {

    @Test
    public void recognisesEverySwitch() {
        for (String key : ModuleConfig.KEYS) {
            assertTrue(key, ModuleConfig.isKnown(key));
        }
        assertFalse(ModuleConfig.isKnown("nope"));
        assertFalse(ModuleConfig.isKnown(""));
    }

    @Test
    public void decodesTheUsualBooleanSpellings() {
        assertTrue(ModuleConfig.parse("true", false));
        assertTrue(ModuleConfig.parse("TRUE", false));
        assertTrue(ModuleConfig.parse(" 1 ", false));
        assertFalse(ModuleConfig.parse("false", true));
        assertFalse(ModuleConfig.parse("0", true));
    }

    @Test
    public void keepsTheFallbackForUnreadableValues() {
        // A damaged setting must never silently disable a layer.
        assertTrue(ModuleConfig.parse(null, true));
        assertTrue(ModuleConfig.parse("", true));
        assertTrue(ModuleConfig.parse("yes", true));
        assertFalse(ModuleConfig.parse("maybe", false));
    }

    @Test
    public void fillsInDefaultsForMissingKeys() {
        Map<String, String> resolved = ModuleConfig.resolve(null);
        assertEquals(ModuleConfig.KEYS.length, resolved.size());
        for (String key : ModuleConfig.KEYS) {
            assertEquals("true", resolved.get(key));
        }
    }

    @Test
    public void roundTripsStoredValues() {
        Map<String, String> stored = new LinkedHashMap<>();
        stored.put(ModuleConfig.JSON_CLAMP, "false");
        stored.put(ModuleConfig.BLOCK_STORE_JUMPS, "false");
        Map<String, String> resolved = ModuleConfig.resolve(stored);

        assertEquals("false", resolved.get(ModuleConfig.JSON_CLAMP));
        assertEquals("false", resolved.get(ModuleConfig.BLOCK_STORE_JUMPS));
        // Untouched keys keep their default.
        assertEquals("true", resolved.get(ModuleConfig.REQUEST_REWRITE));
    }

    @Test
    public void ignoresUnknownStoredKeys() {
        Map<String, String> stored = new LinkedHashMap<>();
        stored.put("some_future_switch", "false");
        Map<String, String> resolved = ModuleConfig.resolve(stored);
        assertFalse(resolved.containsKey("some_future_switch"));
        assertEquals(ModuleConfig.KEYS.length, resolved.size());
    }

    @Test
    public void formatsForStorage() {
        assertEquals("true", ModuleConfig.format(true));
        assertEquals("false", ModuleConfig.format(false));
        assertEquals("false", ModuleConfig.resolve(
                Map.of(ModuleConfig.RESPONSE_CLAMP, "false")).get(ModuleConfig.RESPONSE_CLAMP));
    }
}
