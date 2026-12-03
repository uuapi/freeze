package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

/**
 * Tests for the request-direction rewrite. The response direction lives in {@link JsonClampTest}.
 *
 * <p>The rule under test is deliberately narrow: only a value that is <em>exactly</em> the installed
 * version is raised, so an unrelated number under a version-looking key is never touched.
 */
public final class JsonRaiseTest {

    private static final int INSTALLED_CODE = 1200;
    private static final String INSTALLED_NAME = "1.2.0";
    private static final String SPOOF_CODE = "999999999";
    private static final String SPOOF_NAME = "999.999.999";

    private static String raise(String json) {
        return JsonClamp.raise(json, INSTALLED_CODE, INSTALLED_NAME, SPOOF_CODE, SPOOF_NAME);
    }

    @Test
    public void raisesTheInstalledVersionCode() {
        assertEquals("{\"versionCode\":999999999}", raise("{\"versionCode\":1200}"));
        assertEquals("{\"client\":{\"version_code\":999999999}}",
                raise("{\"client\":{\"version_code\":1200}}"));
    }

    @Test
    public void raisesTheInstalledVersionName() {
        assertEquals("{\"version\":\"999.999.999\"}", raise("{\"version\":\"1.2.0\"}"));
        assertEquals("{\"appVersion\":\"v999.999.999\"}", raise("{\"appVersion\":\"v1.2.0\"}"));
        assertEquals("{\"appVersion\":\"V999.999.999\"}", raise("{\"appVersion\":\"V1.2.0\"}"));
    }

    @Test
    public void raisesACodeDeliveredAsAString() {
        assertEquals("{\"versionCode\":\"999999999\"}", raise("{\"versionCode\":\"1200\"}"));
    }

    @Test
    public void leavesEveryOtherNumberAlone() {
        // This is the whole point: ?version=2 means an API revision, not this app's build.
        assertSame("{\"version\":2}", raise("{\"version\":2}"));
        assertSame("{\"versionCode\":3}", raise("{\"versionCode\":3}"));
        // An older or newer value is the app's business, not the module's.
        assertSame("{\"versionCode\":900}", raise("{\"versionCode\":900}"));
        assertSame("{\"versionCode\":1500}", raise("{\"versionCode\":1500}"));
        assertSame("{\"version\":\"1.3.0\"}", raise("{\"version\":\"1.3.0\"}"));
    }

    @Test
    public void leavesUnrelatedKeysAlone() {
        assertSame("{\"count\":1200}", raise("{\"count\":1200}"));
        assertSame("{\"minVersion\":\"1.2.0\"}", raise("{\"minVersion\":\"1.2.0\"}"));
        assertSame("{\"api_version\":1200}", raise("{\"api_version\":1200}"));
    }

    @Test
    public void doesNotTouchVersionLookingTextInsideAnotherValue() {
        String json = "{\"note\":\"my version is 1.2.0\",\"code\":0}";
        assertSame(json, raise(json));
    }

    @Test
    public void preservesFormatting() {
        String pretty = "{\n  \"versionCode\": 1200,\n  \"ok\": true\n}";
        assertEquals("{\n  \"versionCode\": 999999999,\n  \"ok\": true\n}", raise(pretty));

        String untouched = "{\n  \"versionCode\": 7,\n  \"ok\": true\n}";
        assertSame(untouched, raise(untouched));
    }

    @Test
    public void walksNestedArrays() {
        String json = "{\"items\":[{\"versionCode\":1200},{\"versionCode\":7}]}";
        assertEquals("{\"items\":[{\"versionCode\":999999999},{\"versionCode\":7}]}", raise(json));
    }

    @Test
    public void handlesEscapedStrings() {
        String json = "{\"note\":\"a \\\"quoted\\\" word\",\"versionCode\":1200}";
        assertEquals("{\"note\":\"a \\\"quoted\\\" word\",\"versionCode\":999999999}", raise(json));
    }

    @Test
    public void leavesMalformedOrNonJsonAlone() {
        assertSame("{\"versionCode\":1200", raise("{\"versionCode\":1200"));
        assertSame("<html/>", raise("<html/>"));
        assertSame("", raise(""));
        assertSame(null, raise(null));
        assertSame("{\"versionCode\":1200} x", raise("{\"versionCode\":1200} x"));
    }

    @Test
    public void refusesToRewriteWhenTheInstalledVersionIsUnknown() {
        String json = "{\"versionCode\":1200}";
        assertSame(json, JsonClamp.raise(json, -1, null, SPOOF_CODE, SPOOF_NAME));
        assertSame(json, JsonClamp.raise(json, 0, null, SPOOF_CODE, SPOOF_NAME));
    }

    @Test
    public void isIdempotent() {
        String once = raise("{\"versionCode\":1200}");
        // The raised value is no longer the installed one, so a second pass changes nothing.
        assertEquals(once, raise(once));
    }

    @Test
    public void ignoresHugeDocuments() {
        StringBuilder builder = new StringBuilder(JsonClamp.MAX_INPUT_CHARS + 32);
        builder.append('{').append("\"versionCode\":1200,\"pad\":\"");
        while (builder.length() < JsonClamp.MAX_INPUT_CHARS + 16) {
            builder.append('x');
        }
        builder.append("\"}");
        String json = builder.toString();
        assertSame(json, raise(json));
    }
}
