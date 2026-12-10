package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Tests for the per-package rule text: parsing, package selection and key normalisation. */
public final class PackageRulesTest {

    private static final String RULES = String.join("\n",
            "# keys that only look like versions for this app",
            "com.example.app = upgradeCode, latest_ver, pkgVersion",
            "",
            "com.other.app = buildNo",
            "not a rule line",
            "com.example.app=  spaced_key  ");

    @Before
    public void resetBefore() {
        PackageRules.reset();
    }

    @After
    public void resetAfter() {
        PackageRules.reset();
    }

    @Test
    public void picksOnlyTheLinesOfTheHookedPackage() {
        PackageRules.apply(RULES, "com.example.app");
        assertTrue(PackageRules.isExtraKey("upgradeCode"));
        assertTrue(PackageRules.isExtraKey("latest_ver"));
        assertTrue(PackageRules.isExtraKey("spaced_key"));
        assertFalse(PackageRules.isExtraKey("buildNo"));
    }

    @Test
    public void ignoresEverythingThatIsNotARule() {
        PackageRules.apply(RULES, "com.example.app");
        // A comment, a blank line and a line without '=' must not turn into keys.
        assertEquals(4, PackageRules.size());
        assertFalse(PackageRules.isExtraKey("# keys that only look like versions for this app"));
        assertFalse(PackageRules.isExtraKey("not a rule line"));
    }

    @Test
    public void normalisesKeySpelling() {
        PackageRules.apply(RULES, "com.example.app");
        assertTrue(PackageRules.isExtraKey("upgrade_code"));
        assertTrue(PackageRules.isExtraKey("UPGRADE-CODE"));
        assertTrue(PackageRules.isExtraKey("UpgradeCode"));
        assertTrue(PackageRules.isExtraKey("latest.ver"));
    }

    @Test
    public void replacesThePreviousSet() {
        PackageRules.apply(RULES, "com.example.app");
        PackageRules.apply("com.other.app = buildNo", "com.other.app");
        assertTrue(PackageRules.isExtraKey("buildNo"));
        assertFalse(PackageRules.isExtraKey("upgradeCode"));
    }

    @Test
    public void doesNothingWithoutRulesOrPackage() {
        PackageRules.apply(null, "com.example.app");
        assertFalse(PackageRules.isExtraKey("upgradeCode"));
        PackageRules.apply(RULES, null);
        assertFalse(PackageRules.isExtraKey("upgradeCode"));
        PackageRules.apply("", "com.example.app");
        assertEquals(0, PackageRules.size());
    }

    @Test
    public void describesTheActiveKeys() {
        PackageRules.apply("com.example.app = bKey, aKey", "com.example.app");
        assertEquals("akey, bkey", PackageRules.describe());
    }
}
