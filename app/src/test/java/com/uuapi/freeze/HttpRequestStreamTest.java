package com.uuapi.freeze;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Tests for the HttpURLConnection upload wrapper: a small JSON body is rewritten, everything else is
 * forwarded byte for byte - and memory stays bounded on a large upload.
 */
public final class HttpRequestStreamTest {

    private static final int INSTALLED_CODE = 1200;
    private static final String INSTALLED_NAME = "1.2.0";
    private static final String SPOOF_CODE = "999999999";
    private static final String SPOOF_NAME = "999.999.999";

    private final ByteArrayOutputStream sent = new ByteArrayOutputStream();

    private HttpUrlConnectionHook.RequestStream stream() {
        return new HttpUrlConnectionHook.RequestStream(
                sent, INSTALLED_CODE, INSTALLED_NAME, SPOOF_CODE, SPOOF_NAME, null);
    }

    private byte[] sentBytes() {
        return sent.toByteArray();
    }

    @Test
    public void raisesTheInstalledVersionInASmallJsonBody() throws IOException {
        HttpUrlConnectionHook.RequestStream stream = stream();
        stream.write("{\"versionCode\":1200,\"channel\":\"beta\"}".getBytes(StandardCharsets.UTF_8));
        stream.close();

        assertEquals("{\"versionCode\":999999999,\"channel\":\"beta\"}",
                new String(sentBytes(), StandardCharsets.UTF_8));
    }

    @Test
    public void raisesAVersionNameToo() throws IOException {
        HttpUrlConnectionHook.RequestStream stream = stream();
        stream.write("{\"version\":\"1.2.0\"}".getBytes(StandardCharsets.UTF_8));
        stream.close();

        assertEquals("{\"version\":\"999.999.999\"}",
                new String(sentBytes(), StandardCharsets.UTF_8));
    }

    @Test
    public void forwardsNonJsonAndUnrelatedValuesUnchanged() throws IOException {
        byte[] form = "version=2&channel=beta".getBytes(StandardCharsets.UTF_8);
        HttpUrlConnectionHook.RequestStream stream = stream();
        stream.write(form);
        stream.close();
        assertArrayEquals(form, sentBytes());

        sent.reset();
        byte[] other = "{\"versionCode\":9999}".getBytes(StandardCharsets.UTF_8);
        HttpUrlConnectionHook.RequestStream second = stream();
        second.write(other);
        second.close();
        // 9999 is not the installed version, so the request direction leaves it alone.
        assertArrayEquals(other, sentBytes());
    }

    @Test
    public void streamsLargeBodiesWithoutBufferingThem() throws IOException {
        byte[] chunk = new byte[4096];
        java.util.Arrays.fill(chunk, (byte) 'x');
        HttpUrlConnectionHook.RequestStream stream = stream();
        for (int i = 0; i < 40; i++) {
            stream.write(chunk);
        }
        stream.close();

        assertEquals(40 * chunk.length, sentBytes().length);
    }

    @Test
    public void flushesWhatItHasWhenTheLimitIsCrossed() throws IOException {
        // The first 64 KiB + 1 byte crosses the limit; after that the rest must go straight through.
        byte[] big = new byte[HttpUrlConnectionHook.RequestStream.MAX_BUFFER_BYTES + 1];
        java.util.Arrays.fill(big, (byte) 'y');
        HttpUrlConnectionHook.RequestStream stream = stream();
        stream.write(big);
        stream.close();

        assertEquals(big.length, sentBytes().length);
        assertArrayEquals(big, sentBytes());
    }

    @Test
    public void leavesNonUtf8BodiesAlone() throws IOException {
        byte[] gbk = "{\"versionCode\":1200,\"note\":\"更新\"}"
                .getBytes(java.nio.charset.Charset.forName("GBK"));
        HttpUrlConnectionHook.RequestStream stream = stream();
        stream.write(gbk);
        stream.close();

        assertArrayEquals(gbk, sentBytes());
    }

    @Test
    public void reportsWhenItRewroteSomething() throws IOException {
        final int[] reported = {0};
        HttpUrlConnectionHook.RequestStream stream = new HttpUrlConnectionHook.RequestStream(
                sent, INSTALLED_CODE, INSTALLED_NAME, SPOOF_CODE, SPOOF_NAME,
                lowered -> reported[0]++);
        stream.write("{\"versionCode\":1200}".getBytes(StandardCharsets.UTF_8));
        stream.close();

        assertEquals(1, reported[0]);
        assertNotNull(sentBytes());
    }

    @Test
    public void writesSingleBytesWhenSmall() throws IOException {
        HttpUrlConnectionHook.RequestStream stream = stream();
        for (byte b : "{\"versionCode\":1200}".getBytes(StandardCharsets.UTF_8)) {
            stream.write(b);
        }
        stream.close();

        assertEquals("{\"versionCode\":999999999}",
                new String(sentBytes(), StandardCharsets.UTF_8));
    }
}
