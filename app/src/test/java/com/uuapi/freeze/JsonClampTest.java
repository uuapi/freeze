package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

/**
 * Tests for the response-body rewriter. These run on the JVM because {@link JsonClamp} deliberately
 * depends on nothing but {@code java.lang}.
 */
public final class JsonClampTest {

    private static final int INSTALLED_CODE = 1200;
    private static final String INSTALLED_NAME = "1.2.0";

    private static String clamp(String json) {
        return JsonClamp.clamp(json, INSTALLED_CODE, INSTALLED_NAME);
    }

    @Test
    public void clampsNewerVersionCode() {
        assertEquals("{\"versionCode\":1200}", clamp("{\"versionCode\":1500}"));
        assertEquals("{\"data\":{\"latest_version_code\":1200}}",
                clamp("{\"data\":{\"latest_version_code\":1500}}"));
    }

    @Test
    public void clampsNewerVersionName() {
        assertEquals("{\"versionName\":\"1.2.0\"}", clamp("{\"versionName\":\"1.4.2\"}"));
        assertEquals("{\"latestVersion\":\"1.2.0\"}", clamp("{\"latestVersion\":\"v2.0\"}"));
    }

    @Test
    public void clampsACodeDeliveredAsAString() {
        assertEquals("{\"versionCode\":\"1200\"}", clamp("{\"versionCode\":\"1500\"}"));
    }

    @Test
    public void keepsOlderEqualAndUnrelatedValues() {
        String equal = "{\"versionCode\":1200,\"versionName\":\"1.2.0\"}";
        assertSame(equal, clamp(equal));

        String older = "{\"versionCode\":900,\"versionName\":\"1.0.9\"}";
        assertSame(older, clamp(older));

        // "version" as an API revision, not a build number.
        String api = "{\"version\":2}";
        assertSame(api, clamp(api));

        String unrelated = "{\"channel\":\"beta\",\"minVersion\":\"9.9.9\"}";
        assertSame(unrelated, clamp(unrelated));
    }

    @Test
    public void doesNotTouchVersionLookingTextInsideAnotherValue() {
        String json = "{\"message\":\"please upgrade to versionCode 1500\",\"code\":0}";
        assertSame(json, clamp(json));
    }

    @Test
    public void preservesFormattingWhenNothingChanges() {
        String pretty = "{\n  \"versionCode\": 1200,\n  \"items\": [ 1, 2 ]\n}";
        assertSame(pretty, clamp(pretty));
    }

    @Test
    public void keepsFormattingAroundAClampedValue() {
        String pretty = "{\n  \"versionCode\": 1500,\n  \"ok\": true\n}";
        assertEquals("{\n  \"versionCode\": 1200,\n  \"ok\": true\n}", clamp(pretty));
    }

    @Test
    public void walksNestedArraysAndObjects() {
        String json = "{\"list\":[{\"versionCode\":1500},{\"versionCode\":1300},{\"versionCode\":10}]}";
        assertEquals("{\"list\":[{\"versionCode\":1200},{\"versionCode\":1200},{\"versionCode\":10}]}",
                clamp(json));
    }

    @Test
    public void handlesEscapedStringsWithoutCorruptingThem() {
        String json = "{\"note\":\"a \\\"quoted\\\" word\",\"versionCode\":1500}";
        assertEquals("{\"note\":\"a \\\"quoted\\\" word\",\"versionCode\":1200}", clamp(json));
    }

    @Test
    public void leavesMalformedOrNonJsonAlone() {
        assertSame("{\"versionCode\":1500", clamp("{\"versionCode\":1500"));
        assertSame("<html>update</html>", clamp("<html>update</html>"));
        assertSame("", clamp(""));
        assertSame(null, clamp(null));
        assertSame("{\"versionCode\":1500} trailing", clamp("{\"versionCode\":1500} trailing"));
    }

    @Test
    public void refusesToRewriteWhenTheInstalledVersionIsUnknown() {
        String json = "{\"versionCode\":1500}";
        assertSame(json, JsonClamp.clamp(json, -1, null));
        assertSame(json, JsonClamp.clamp(json, 0, null));
    }

    @Test
    public void isIdempotent() {
        String once = clamp("{\"versionCode\":1500}");
        assertEquals(once, clamp(once));
    }

    @Test
    public void ignoresHugeDocuments() {
        StringBuilder builder = new StringBuilder(JsonClamp.MAX_INPUT_CHARS + 32);
        builder.append('{').append("\"versionCode\":1500,\"pad\":\"");
        while (builder.length() < JsonClamp.MAX_INPUT_CHARS + 16) {
            builder.append('x');
        }
        builder.append("\"}");
        String json = builder.toString();
        assertSame(json, clamp(json));
        assertNotEquals("", json);
    }
}
