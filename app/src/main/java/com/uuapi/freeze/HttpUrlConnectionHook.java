package com.uuapi.freeze;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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
        if (hookResponse(implementation) > 0) {
            Logs.info(xposed, "http response clamp ready: " + implementation.getName());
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
