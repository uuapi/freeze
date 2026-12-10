package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Tests for the one risky decision in the Cronet layer: which read chunks may be rewritten.
 *
 * <p>A Cronet response arrives in chunks, so a rewrite is only safe when the chunk on its own is a
 * complete JSON document. Everything else - partial JSON, plain text, a non-UTF-8 payload - must be
 * handed back byte for byte.
 */
public final class CronetHookTest {

    private static final int INSTALLED_CODE = 1200;
    private static final String INSTALLED_NAME = "1.2.0";

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void lowersANewerVersionInACompleteChunk() {
        byte[] rewritten = CronetHook.rewriteChunk(
                utf8("{\"versionCode\":1500,\"versionName\":\"1.4.0\"}"),
                INSTALLED_CODE, INSTALLED_NAME);
        assertTrue(rewritten != null);
        String text = new String(rewritten, StandardCharsets.UTF_8);
        assertEquals("{\"versionCode\":1200,\"versionName\":\"1.2.0\"}", text);
    }

    @Test
    public void leavesAnUpToDateChunkAlone() {
        assertNull(CronetHook.rewriteChunk(
                utf8("{\"versionCode\":1200,\"versionName\":\"1.2.0\"}"),
                INSTALLED_CODE, INSTALLED_NAME));
    }

    @Test
    public void refusesPartialJson() {
        // Half a document: JsonClamp cannot parse it, so nothing may change.
        assertNull(CronetHook.rewriteChunk(
                utf8("{\"versionCode\":1500,"), INSTALLED_CODE, INSTALLED_NAME));
        assertNull(CronetHook.rewriteChunk(
                utf8("[{\"versionCode\":1500}"), INSTALLED_CODE, INSTALLED_NAME));
    }

    @Test
    public void refusesNonJsonBodies() {
        assertNull(CronetHook.rewriteChunk(utf8("OK"), INSTALLED_CODE, INSTALLED_NAME));
        assertNull(CronetHook.rewriteChunk(utf8("<html>update</html>"), INSTALLED_CODE, INSTALLED_NAME));
        assertNull(CronetHook.rewriteChunk(new byte[0], INSTALLED_CODE, INSTALLED_NAME));
        assertNull(CronetHook.rewriteChunk(null, INSTALLED_CODE, INSTALLED_NAME));
    }

    @Test
    public void refusesANonUtf8Payload() {
        // GBK bytes cannot be re-encoded as UTF-8 without changing the content.
        byte[] gbk = "{\"versionCode\":1500,\"note\":\"新版本\"}".getBytes(Charset.forName("GBK"));
        assertNull(CronetHook.rewriteChunk(gbk, INSTALLED_CODE, INSTALLED_NAME));
    }

    @Test
    public void refusesWhenTheInstalledVersionIsUnknown() {
        assertNull(CronetHook.rewriteChunk(
                utf8("{\"versionCode\":1500}"), -1, null));
    }

    @Test
    public void refusesChunksThatAreTooLarge() {
        byte[] huge = new byte[256 * 1024 + 1];
        huge[0] = '{';
        huge[huge.length - 1] = '}';
        assertNull(CronetHook.rewriteChunk(huge, INSTALLED_CODE, INSTALLED_NAME));
    }
}
