package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Unit tests for the state shared by the three hook layers. The important property is that the
 * recorded version is the <em>real</em> one and never changes after the first observation, because
 * every later {@code PackageInfo} the app sees has already been rewritten.
 */
public final class TargetTest {

    @Test
    public void reportsTheSpoofedCodeUntilTheRealVersionIsKnown() {
        Target target = new Target("com.example.app", null);
        assertFalse(target.versionKnown());
        assertEquals(Config.SPOOF_VERSION_CODE, target.spoofedVersionCode());
        assertNull(target.versionName());
    }

    @Test
    public void keepsTheFirstObservedVersion() {
        Target target = new Target("com.example.app", null);
        target.observe(1200, "1.2.0");
        assertTrue(target.versionKnown());
        assertEquals(1200, target.versionCode());
        assertEquals("1.2.0", target.versionName());

        // A later observation - typically a PackageInfo that already went through the hook - must
        // not overwrite the real values.
        target.observe(999_999_999, "999.999.999");
        assertEquals(1200, target.versionCode());
        assertEquals("1.2.0", target.versionName());
    }

    @Test
    public void ignoresEmptyObservations() {
        Target target = new Target("com.example.app", null);
        target.observe(0, "");
        target.observe(-1, null);
        assertFalse(target.versionKnown());
        assertNull(target.versionName());
    }

    @Test
    public void fillsAVersionNameThatWasMissing() {
        Target target = new Target("com.example.app", null);
        target.observe(1200, null);
        target.observe(1200, "1.2.0");
        assertEquals("1.2.0", target.versionName());
    }

    @Test
    public void staysAboveDateBasedVersionCodes() {
        Target target = new Target("com.example.app", null);
        target.observe(2_100_000_000, "1.0");
        assertEquals(Integer.MAX_VALUE, target.spoofedVersionCode());
    }
}
