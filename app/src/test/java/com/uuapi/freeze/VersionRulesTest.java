package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Unit tests for the field-name heuristics and the version comparisons. These are the rules every
 * clamp decision goes through, and they are pure functions, so they are tested on the JVM.
 */
public final class VersionRulesTest {

    @Test
    public void normalizeFoldsSeparatorsAndCase() {
        assertEquals("latestversioncode", VersionRules.normalize("latest_versionCode"));
        assertEquals("latestversioncode", VersionRules.normalize("latest-version-code"));
        assertEquals("latestversioncode", VersionRules.normalize("latest.version.code"));
        assertEquals("latestversioncode", VersionRules.normalize("latest version code"));
        assertEquals("xappversion", VersionRules.normalize("X-App-Version"));
        assertEquals("", VersionRules.normalize(""));
    }

    @Test
    public void recognizesCodeNameAndRequestKeys() {
        assertTrue(VersionRules.isCodeKey("versionCode"));
        assertTrue(VersionRules.isCodeKey("latest_version_code"));
        assertTrue(VersionRules.isCodeKey("newVersionCode"));
        assertTrue(VersionRules.isNameKey("versionName"));
        assertTrue(VersionRules.isNameKey("latestVersion"));
        assertTrue(VersionRules.isNameKey("version"));
        assertTrue(VersionRules.isRequestKey("X-Client-Version"));
        assertTrue(VersionRules.isRequestKey("app-version"));
        assertTrue(VersionRules.isRequestKey("versionCode"));
    }

    @Test
    public void recognisesPrefixedRequestKeys() {
        // Real-world headers carry a vendor prefix; matching the whole name would miss them.
        assertTrue(VersionRules.isRequestKey("X-Client-Version-Code"));
        assertTrue(VersionRules.isRequestKey("X-App-Version"));
        assertTrue(VersionRules.isRequestKey("X-Request-Version-Name"));
        assertTrue(VersionRules.isRequestKey("ver"));
    }

    @Test
    public void refusesConstraintKeysThatMerelyMentionVersion() {
        // Rewriting these would tell the server the client supports more than it does.
        assertFalse(VersionRules.isRequestKey("minVersion"));
        assertFalse(VersionRules.isRequestKey("api-version"));
        assertFalse(VersionRules.isRequestKey("sdkVersion"));
        assertFalse(VersionRules.isRequestKey("protocolVersion"));
        assertFalse(VersionRules.isRequestKey("schema_version"));
        assertFalse(VersionRules.isRequestKey("conversion"));
    }

    @Test
    public void ignoresUnrelatedKeys() {
        assertFalse(VersionRules.isCodeKey("channel"));
        assertFalse(VersionRules.isCodeKey("versionName"));
        assertFalse(VersionRules.isNameKey("versionCode"));
        assertFalse(VersionRules.isRequestKey("appid"));
        assertFalse(VersionRules.isRequestKey("api_version"));
        assertFalse(VersionRules.isCodeKey(""));
    }

    @Test
    public void newerCodeNeedsAKnownInstalledVersion() {
        assertTrue(VersionRules.isNewerCode(1201L, 1200));
        assertFalse(VersionRules.isNewerCode(1200L, 1200));
        assertFalse(VersionRules.isNewerCode(1199L, 1200));
        // Unknown installed version must never trigger a rewrite.
        assertFalse(VersionRules.isNewerCode(1201L, -1));
        assertFalse(VersionRules.isNewerCode(1201L, 0));
    }

    @Test
    public void newerCodeIgnoresValuesBeyondIntRange() {
        assertTrue(VersionRules.isNewerCode(Integer.MAX_VALUE, 1200));
        assertFalse(VersionRules.isNewerCode(Integer.MAX_VALUE + 1L, 1200));
    }

    @Test
    public void newerNameClampsOnlyWhenStrictlyNewer() {
        assertEquals("1.2.3", VersionRules.newerName("1.2.4", "1.2.3"));
        assertEquals("1.2.3", VersionRules.newerName("v1.2.4", "1.2.3"));
        assertEquals("1.2.3", VersionRules.newerName("1.2.4-beta", "1.2.3"));
        assertEquals("1.0.0", VersionRules.newerName("2024.01.01", "1.0.0"));

        assertNull(VersionRules.newerName("1.2.3", "1.2.3"));
        assertNull(VersionRules.newerName("1.2", "1.2.0"));
        assertNull(VersionRules.newerName("1.2.2", "1.2.3"));
    }

    @Test
    public void newerNameComparesNumericallyNotLexicographically() {
        // "1.10.0" is newer than "1.9.0" even though it sorts before it as text.
        assertEquals("1.9.0", VersionRules.newerName("1.10.0", "1.9.0"));
        assertNull(VersionRules.newerName("1.9.0", "1.10.0"));
    }

    @Test
    public void newerNameRejectsValuesThatAreNotDottedVersions() {
        assertNull(VersionRules.newerName("2", "1.2.3"));
        assertNull(VersionRules.newerName("beta", "1.2.3"));
        assertNull(VersionRules.newerName("", "1.2.3"));
        assertNull(VersionRules.newerName(null, "1.2.3"));
        assertNull(VersionRules.newerName("1.2.4", ""));
        assertNull(VersionRules.newerName("1.2.4", null));
    }
}
