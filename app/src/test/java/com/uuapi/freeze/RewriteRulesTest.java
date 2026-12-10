package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Unit tests for the decision rules that the hooks delegate to. Keeping these rules free of Android
 * types is what makes the interception behaviour testable on the JVM.
 */
public final class RewriteRulesTest {

    private static final String INSTALLED_NAME = "1.2.0";
    private static final int INSTALLED_CODE = 1200;
    private static final String SPOOF_NAME = "999.999.999";
    private static final String SPOOF_CODE = "999999999";

    private static String request(String name, String value) {
        return RewriteRules.rewriteRequest(
                name, value, INSTALLED_NAME, INSTALLED_CODE, SPOOF_NAME, SPOOF_CODE);
    }

    // ------------------------------------------------------------------ request layer

    @Test
    public void rewritesVersionCodeHeader() {
        assertEquals(SPOOF_CODE, request("versionCode", "1200"));
        assertEquals(SPOOF_CODE, request("X-Client-Version-Code", "1200"));
    }

    @Test
    public void rewritesVersionNameAndItsVPrefix() {
        assertEquals(SPOOF_NAME, request("version", "1.2.0"));
        assertEquals("v" + SPOOF_NAME, request("appversion", "v1.2.0"));
        assertEquals("V" + SPOOF_NAME, request("appversion", "V1.2.0"));
    }

    @Test
    public void leavesUnrelatedValuesAlone() {
        // An API revision, not this app's version: the whole point of the conservative rule.
        assertNull(request("version", "2"));
        assertNull(request("version", "1.2.1"));
        assertNull(request("version", ""));
        assertNull(request("appid", "1.2.0"));
        assertNull(request(null, "1.2.0"));
        assertNull(request("version", null));
    }

    @Test
    public void refusesToGuessWhenTheInstalledVersionIsUnknown() {
        assertNull(RewriteRules.rewriteRequest(
                "version", "1.2.0", null, -1, SPOOF_NAME, SPOOF_CODE));
        assertNull(RewriteRules.rewriteRequest(
                "version", "0", null, 0, SPOOF_NAME, SPOOF_CODE));
    }

    // ------------------------------------------------------------------ user agent

    private static String agent(String name, String value) {
        return RewriteRules.rewriteUserAgent(
                name, value, INSTALLED_NAME, INSTALLED_CODE, SPOOF_NAME, SPOOF_CODE);
    }

    @Test
    public void rewritesTheVersionInsideAUserAgent() {
        assertEquals("MyApp/" + SPOOF_NAME + " (Linux; Android 14)",
                agent("User-Agent", "MyApp/" + INSTALLED_NAME + " (Linux; Android 14)"));
        assertEquals("MyApp/" + SPOOF_CODE, agent("user-agent", "MyApp/" + INSTALLED_CODE));
        assertEquals("A/" + SPOOF_NAME + " B/" + SPOOF_NAME,
                agent("User-Agent", "A/" + INSTALLED_NAME + " B/" + INSTALLED_NAME));
    }

    @Test
    public void leavesOtherUserAgentsAlone() {
        assertNull(agent("User-Agent", "okhttp/4.12.0"));
        assertNull(agent("User-Agent", "MyApp/" + INSTALLED_NAME + "-beta"));
        assertNull(agent("User-Agent", "MyApp/2.0.0"));
        assertNull(agent("User-Agent", ""));
        assertNull(agent("User-Agent", null));
        assertNull(agent(null, "MyApp/" + INSTALLED_NAME));
    }

    @Test
    public void onlyTouchesTheUserAgentHeader() {
        // The same value under a different header is not a user agent.
        assertNull(agent("X-Client-Version", "MyApp/" + INSTALLED_NAME));
    }

    // ------------------------------------------------------------------ webview layer

    private static String url(String value) {
        return RewriteRules.rewriteUrlQuery(
                value, INSTALLED_NAME, INSTALLED_CODE, SPOOF_NAME, SPOOF_CODE);
    }

    @Test
    public void rewritesTheVersionInAWebViewUrl() {
        assertEquals("https://example.com/update?version=" + SPOOF_NAME + "&lang=zh",
                url("https://example.com/update?version=" + INSTALLED_NAME + "&lang=zh"));
        assertEquals("https://example.com/update?versionCode=" + SPOOF_CODE,
                url("https://example.com/update?versionCode=" + INSTALLED_CODE));
        assertEquals("https://example.com/u?version=" + SPOOF_NAME + "#top",
                url("https://example.com/u?version=" + INSTALLED_NAME + "#top"));
        assertEquals("https://example.com/u?a=1&version=" + SPOOF_NAME,
                url("https://example.com/u?a=1&version=" + INSTALLED_NAME));
    }

    @Test
    public void leavesOtherUrlsAlone() {
        // API revision, not this app's version.
        assertNull(url("https://example.com/update?version=2"));
        // A constraint, excluded by the same word list the header layer uses.
        assertNull(url("https://example.com/update?api_version=" + INSTALLED_NAME));
        assertNull(url("https://example.com/update?version="));
        assertNull(url("https://example.com/update"));
        assertNull(url("https://example.com/update?"));
        assertNull(url(null));
    }

    // ------------------------------------------------------------------ jump layer

    private static boolean jump(String action, String data) {
        return RewriteRules.isOwnStoreJump(action, data, "com.example.app");
    }

    @Test
    public void blocksJumpToOwnStorePage() {
        assertTrue(jump("android.intent.action.VIEW", "market://details?id=com.example.app"));
        assertTrue(jump("android.intent.action.VIEW", "market://details?id=com.example.app&hl=zh"));
        assertTrue(jump(null, "market://details?id=com.example.app"));
        assertTrue(jump("android.intent.action.VIEW",
                "https://play.google.com/store/apps/details?id=com.example.app"));
        assertTrue(jump("android.intent.action.VIEW",
                "https://play.google.com/store/apps/details?hl=zh&id=com.example.app"));
        // No path after the host: the old rule required a trailing slash and missed this form.
        assertTrue(jump("android.intent.action.VIEW", "https://play.google.com?id=com.example.app"));
    }

    @Test
    public void allowsJumpsToOtherAppsAndOtherSchemes() {
        assertFalse(jump("android.intent.action.VIEW", "market://details?id=com.other.app"));
        assertFalse(jump("android.intent.action.VIEW", "market://search?q=update"));
        assertFalse(jump("android.intent.action.VIEW", "market://details"));
        // The app's own deep link, and a web page that merely mentions the package name.
        assertFalse(jump("android.intent.action.VIEW", "myapp://open?id=com.example.app"));
        assertFalse(jump("android.intent.action.VIEW",
                "https://example.com/help?app=com.example.app"));
        // A look-alike host must not count: only the authority itself is matched.
        assertFalse(jump("android.intent.action.VIEW",
                "https://play.google.com.evil.example?id=com.example.app"));
    }

    @Test
    public void ignoresNonViewIntentsAndMissingData() {
        assertFalse(jump("android.intent.action.SEND", "market://details?id=com.example.app"));
        assertFalse(jump(null, null));
        assertFalse(jump("android.intent.action.VIEW", null));
        assertFalse(RewriteRules.isOwnStoreJump(
                "android.intent.action.VIEW", "market://details?id=com.example.app", null));
        assertFalse(RewriteRules.isOwnStoreJump(
                "android.intent.action.VIEW", "market://details?id=com.example.app", ""));
    }
}
