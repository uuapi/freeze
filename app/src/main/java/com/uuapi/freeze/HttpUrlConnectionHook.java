package com.uuapi.freeze;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;

import io.github.libxposed.api.XposedInterface;

/**
 * Covers {@link java.net.HttpURLConnection}: the request headers the app sends and the JSON response
 * it reads back.
 *
 * <p>{@link RequestVersionHook} and {@link ResponseBodyHook} only cover OkHttp. Older apps, small
 * SDKs and hand-rolled update checks use the platform client instead, and for them every layer was
 * inert - which is how an app could still download a new build while the module looked healthy.
 *
 * <p>The concrete implementation is not {@code java.net.URLConnection}: {@code getInputStream()} is
 * abstract on {@code HttpURLConnection} and implemented by an internal class
 * ({@code com.android.okhttp.internal.huc.HttpURLConnectionImpl} on current Android). Hooking the
 * base class would therefore never fire. Instead {@link URL#openConnection()} is hooked and the real
 * class is hooked the first time it is seen, which needs no hardcoded implementation name and keeps
 * working when the platform swaps it out.
 *
 * <p>The response body is buffered only when the content type says JSON and only up to a small
 * budget; anything larger is replayed byte for byte through a {@link SequenceInputStream}, so a real
 * download is never held in memory and never altered.
 */
final class HttpUrlConnectionHook {

    /** Upper bound for the "first hit" log set, so a hostile app cannot grow it without limit. */
    private static final int MAX_LOGGED_KEYS = 64;

    /** Hard cap for a response body that is buffered for rewriting. */
    private static final int MAX_BUFFER_BYTES = 256 * 1024;

    private final XposedInterface xposed;
    private final Target target;

    private final Set<String> logged = ConcurrentHashMap.newKeySet();

    /** Implementation classes already prepared, so each one is hooked exactly once. */
    private final Set<Class<?>> prepared = ConcurrentHashMap.newKeySet();

    HttpUrlConnectionHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        // Works for implementations that inherit the header setters, which the platform one does.
        int headers = hookHeader(URLConnection.class, "setRequestProperty")
                + hookHeader(URLConnection.class, "addRequestProperty");
        boolean opened = hookOpenConnection();
        if (headers > 0 || opened) {
            LayerStatus.ready(LayerStatus.HTTP);
        } else {
            LayerStatus.failed(LayerStatus.HTTP);
        }
        if (opened) {
            Logs.info(xposed, "http url connection layer ready (resolved per connection)");
        } else {
            Logs.warn(xposed, "http url connection layer unavailable: URL.openConnection not found");
        }
    }

    /**
     * Hooks every connection as it is created, which is the only reliable way to reach the concrete
     * implementation of an abstract {@code HttpURLConnection} method.
     */
    private boolean hookOpenConnection() {
        Method method = Reflect.findPublicMethod(URL.class, "openConnection");
        if (method == null) {
            return false;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object result = chain.proceed();
                if (result instanceof HttpURLConnection) {
                    prepare(result.getClass());
                }
                return result;
            });
            return true;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook URL.openConnection", throwable);
            return false;
        }
    }

    /** Hooks the parts of one implementation class that the base class does not provide. */
    private void prepare(Class<?> implementation) {
        if (!prepared.add(implementation)) {
            return;
        }
        // Only hooks them when this class declares its own override; the base class is already done.
        hookHeader(implementation, "setRequestProperty");
        hookHeader(implementation, "addRequestProperty");
        if (hookRequestBody(implementation) > 0) {
            Logs.info(xposed, "http request body clamp ready: " + implementation.getName());
        }
        if (hookResponse(implementation) > 0) {
            Logs.info(xposed, "http response clamp ready: " + implementation.getName());
        }
    }

    // ------------------------------------------------------------------ request body

    /**
     * Wraps the upload stream so a JSON body can be rewritten before it is sent.
     *
     * <p>This was the one request-side gap left open on purpose: {@code getOutputStream()} is written
     * incrementally, so rewriting needs buffering, and buffering an upload is exactly the thing that
     * must not happen. {@link RequestStream} resolves the tension with a hard limit - up to 64 KiB is
     * held and rewritten, beyond that the buffered part is flushed and every later write goes
     * straight through, untouched. A large upload therefore costs one bounded copy, not its whole
     * size in memory.
     */
    private int hookRequestBody(Class<?> owner) {
        Method method = Reflect.findPublicMethod(owner, "getOutputStream");
        if (method == null || method.getDeclaringClass() != owner) {
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object result = chain.proceed();
                if (!(result instanceof OutputStream) || !Config.REQUEST_BODY_REWRITE) {
                    return result;
                }
                return new RequestStream(
                        (OutputStream) result,
                        target.versionCode(),
                        target.versionName(),
                        String.valueOf(target.spoofedVersionCode()),
                        Config.SPOOF_VERSION_NAME,
                        lowered -> {
                            if (logged.size() < MAX_LOGGED_KEYS && logged.add("request-body")) {
                                Logs.info(xposed, "http request body clamp: " + lowered
                                        + " chars of version fields raised");
                            } else {
                                Logs.debug(xposed, "http request body clamp");
                            }
                            LayerStatus.hit(LayerStatus.BODY);
                        });
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + owner.getName() + ".getOutputStream", throwable);
            return 0;
        }
    }

    /**
     * Buffers up to {@link #MAX_BUFFER_BYTES} of the request body, rewrites it as JSON on
     * {@code close()}, and streams everything beyond the limit untouched.
     *
     * <p>Kept free of Android and Xposed types so the behaviour - rewrite when small, pass through
     * when large or not JSON - is unit tested on the JVM.
     */
    static final class RequestStream extends FilterOutputStream {

        /** Beyond this the body is no longer held: it is handed over and never rewritten. */
        static final int MAX_BUFFER_BYTES = 64 * 1024;

        private final int installedCode;
        private final String installedName;
        private final String spoofCode;
        private final String spoofName;
        private final IntConsumer onRaised;

        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private boolean streaming;

        RequestStream(
                OutputStream out,
                int installedCode,
                String installedName,
                String spoofCode,
                String spoofName,
                IntConsumer onRaised) {
            super(out);
            this.installedCode = installedCode;
            this.installedName = installedName;
            this.spoofCode = spoofCode;
            this.spoofName = spoofName;
            this.onRaised = onRaised;
        }

        @Override
        public void write(int oneByte) throws IOException {
            if (streaming) {
                out.write(oneByte);
                return;
            }
            buffer.write(oneByte);
            checkOverflow();
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            if (streaming) {
                out.write(bytes, offset, length);
                return;
            }
            buffer.write(bytes, offset, length);
            checkOverflow();
        }

        private void checkOverflow() throws IOException {
            if (buffer.size() <= MAX_BUFFER_BYTES) {
                return;
            }
            // Too large to hold: send what we have and stop intercepting, so memory stays bounded.
            out.write(buffer.toByteArray());
            buffer.reset();
            streaming = true;
        }

        @Override
        public void flush() throws IOException {
            // While buffering the body is not complete, so there is nothing meaningful to flush yet.
            if (streaming) {
                out.flush();
            }
        }

        @Override
        public void close() throws IOException {
            if (!streaming) {
                byte[] raw = buffer.toByteArray();
                byte[] rewritten = rewrite(raw);
                out.write(rewritten != null ? rewritten : raw);
                buffer.reset();
                streaming = true;
            }
            out.close();
        }

        /** @return the rewritten bytes, or {@code null} to send the body as it was written */
        private byte[] rewrite(byte[] raw) {
            if (raw.length == 0) {
                return null;
            }
            String text = new String(raw, StandardCharsets.UTF_8);
            if (text.indexOf('\uFFFD') >= 0) {
                // Not UTF-8 (or already compressed): rewriting would corrupt the upload.
                return null;
            }
            String raised = JsonClamp.raise(text, installedCode, installedName, spoofCode, spoofName);
            if (raised == null || raised == text) {
                return null;
            }
            if (onRaised != null) {
                onRaised.accept(text.length() - raised.length());
            }
            return raised.getBytes(StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------------ request headers

    private int hookHeader(Class<?> owner, String name) {
        Method method = Reflect.findPublicMethod(owner, name, String.class, String.class);
        if (method == null || method.getDeclaringClass() != owner) {
            // Inherited: the base class hook already covers it.
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object key = chain.getArg(0);
                Object value = chain.getArg(1);
                if (!(key instanceof String) || !(value instanceof String) || !Config.REQUEST_REWRITE) {
                    return chain.proceed();
                }
                String replaced = RewriteRules.rewriteHeader(
                        (String) key,
                        (String) value,
                        target.versionName(),
                        target.versionCode(),
                        Config.SPOOF_VERSION_NAME,
                        String.valueOf(target.spoofedVersionCode()));
                if (replaced == null) {
                    return chain.proceed();
                }
                if (logged.size() < MAX_LOGGED_KEYS && logged.add((String) key)) {
                    Logs.info(xposed, "http header " + key + ": " + value + " -> " + replaced);
                } else {
                    Logs.debug(xposed, "http header " + key + ": " + value + " -> " + replaced);
                }
                LayerStatus.hit(LayerStatus.HTTP);
                return chain.proceed(new Object[]{key, replaced});
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + owner.getName() + "." + name, throwable);
            return 0;
        }
    }

    // ------------------------------------------------------------------ response body

    private int hookResponse(Class<?> owner) {
        Method method = Reflect.findPublicMethod(owner, "getInputStream");
        if (method == null) {
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                // The content type is read only after the connection is established: asking for it
                // first would connect, which re-enters this very method.
                if (!(result instanceof InputStream)
                        || !(self instanceof HttpURLConnection)
                        || !Config.RESPONSE_CLAMP
                        || !isJson((HttpURLConnection) self)) {
                    return result;
                }
                return bufferAndRewrite((InputStream) result);
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + owner.getName() + ".getInputStream", throwable);
            return 0;
        }
    }

    private static boolean isJson(HttpURLConnection connection) {
        try {
            String contentType = connection.getContentType();
            if (contentType == null
                    || !contentType.toLowerCase(Locale.ROOT).contains("json")) {
                return false;
            }
            long length = connection.getContentLengthLong();
            // -1 means chunked / unknown; the reader enforces the budget instead.
            return length <= MAX_BUFFER_BYTES;
        } catch (Throwable throwable) {
            return false;
        }
    }

    private InputStream bufferAndRewrite(InputStream stream) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int total = 0;
        while (total <= MAX_BUFFER_BYTES) {
            int want = Math.min(chunk.length, MAX_BUFFER_BYTES + 1 - total);
            int read = stream.read(chunk, 0, want);
            if (read < 0) {
                break;
            }
            buffer.write(chunk, 0, read);
            total += read;
        }
        byte[] bytes = buffer.toByteArray();
        if (bytes.length > MAX_BUFFER_BYTES) {
            // Larger than agreed: replay the untouched bytes, then the rest of the stream.
            return new SequenceInputStream(new ByteArrayInputStream(bytes), stream);
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        String clamped = JsonClamp.clamp(text, target.versionCode(), target.versionName());
        if (clamped == null || clamped == text) {
            // Not JSON, or nothing to change: hand back the exact original bytes.
            return new ByteArrayInputStream(bytes);
        }
        if (logged.size() < MAX_LOGGED_KEYS && logged.add("response")) {
            Logs.info(xposed, "http response clamp: " + (text.length() - clamped.length())
                    + " chars of version fields lowered");
        } else {
            Logs.debug(xposed, "http response clamp");
        }
        LayerStatus.hit(LayerStatus.HTTP);
        return new ByteArrayInputStream(clamped.getBytes(StandardCharsets.UTF_8));
    }
}
