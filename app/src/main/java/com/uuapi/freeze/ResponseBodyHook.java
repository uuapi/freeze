package com.uuapi.freeze;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * Clamps version fields in the <em>response text</em> before the app's JSON library sees it.
 *
 * <p>This is the layer that reaches POJO deserialisation. Hooking library getters (see
 * {@link JsonVersionHook}) only covers map-style parsing; {@code Gson.fromJson(json, Bean.class)},
 * {@code JSON.parseObject(json, Bean.class)}, Moshi and kotlinx.serialization bind fields
 * reflectively and never call a getter. All of them, however, read the same {@code ResponseBody},
 * so rewriting its text once covers every parser at once - including parsers this module has never
 * heard of.
 *
 * <p>Deliberately narrow:
 * <ul>
 *   <li>{@code string()} and {@code bytes()} are only rewritten when the text looks like JSON, so
 *       images, HTML and protobuf bodies pass through untouched;</li>
 *   <li>{@code charStream()} (what Retrofit's converters use) is buffered only for a JSON content
 *       type with a known, small content length - a download must never be buffered in memory;</li>
 *   <li>if the body turns out to be larger than the budget while reading, the original content is
 *       replayed unchanged through {@link PrefixedReader}.</li>
 * </ul>
 */
final class ResponseBodyHook {

    /** Hard cap for a body that is buffered for rewriting. */
    private static final int MAX_BUFFER_CHARS = 256 * 1024;

    /** Hard cap for the declared content length of a body we agree to buffer. */
    private static final long MAX_BUFFER_BYTES = 256L * 1024;

    private final XposedInterface xposed;
    private final Target target;

    /** "source:key" pairs already reported at INFO level. */
    private final Set<String> logged = ConcurrentHashMap.newKeySet();

    ResponseBodyHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        Class<?> body = Reflect.findClass(target.classLoader, "okhttp3.ResponseBody");
        if (body == null) {
            Logs.info(xposed, "response clamp inactive: okhttp3 is not part of this package");
            LayerStatus.skipped(LayerStatus.RESPONSE);
            return;
        }
        int hooked = hookString(body) + hookBytes(body) + hookCharStream(body);
        if (hooked > 0) {
            Logs.info(xposed, "response clamp ready (" + hooked + " methods)");
            LayerStatus.ready(LayerStatus.RESPONSE);
        } else {
            Logs.warn(xposed, "response clamp unavailable: okhttp3.ResponseBody has no known readers");
            LayerStatus.failed(LayerStatus.RESPONSE);
        }
    }

    // ------------------------------------------------------------------ readers

    private int hookString(Class<?> body) {
        Method method = Reflect.findPublicMethod(body, "string");
        if (method == null) {
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object result = chain.proceed();
                if (!(result instanceof String)) {
                    return result;
                }
                return rewrite((String) result, "string");
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook ResponseBody.string", throwable);
            return 0;
        }
    }

    private int hookBytes(Class<?> body) {
        Method method = Reflect.findPublicMethod(body, "bytes");
        if (method == null) {
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object result = chain.proceed();
                if (!(result instanceof byte[])) {
                    return result;
                }
                byte[] bytes = (byte[]) result;
                // Decode with what the server declared: assuming UTF-8 corrupted any non-UTF-8 body
                // as soon as a version field actually had to be rewritten.
                Charset charset = charsetOf(chain.getThisObject());
                String text = new String(bytes, charset);
                String clamped = rewrite(text, "bytes");
                if (clamped == text) {
                    return bytes;
                }
                return clamped.getBytes(charset);
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook ResponseBody.bytes", throwable);
            return 0;
        }
    }

    /** The {@code charset} parameter of the response's {@code Content-Type}, or UTF-8. */
    private static Charset charsetOf(Object body) {
        Object contentType = call(body, "contentType");
        if (contentType == null) {
            return StandardCharsets.UTF_8;
        }
        try {
            Object charset = contentType.getClass()
                    .getMethod("charset", Charset.class)
                    .invoke(contentType, (Object) null);
            if (charset instanceof Charset) {
                return (Charset) charset;
            }
        } catch (Throwable ignored) {
            // Older OkHttp without MediaType.charset(), or an odd implementation.
        }
        return StandardCharsets.UTF_8;
    }

    private int hookCharStream(Class<?> body) {
        Method method = Reflect.findPublicMethod(body, "charStream");
        if (method == null) {
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object owner = chain.getThisObject();
                if (!isJsonBody(owner)) {
                    return chain.proceed();
                }
                Object result = chain.proceed();
                if (!(result instanceof Reader)) {
                    return result;
                }
                return bufferAndRewrite((Reader) result);
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook ResponseBody.charStream", throwable);
            return 0;
        }
    }

    /**
     * A JSON body may be buffered; anything else must not be, because buffering a download would
     * cost far more than the update check it might have fixed.
     *
     * <p>The content type decides, not the length. Requiring a known {@code Content-Length} used to
     * look safe and was the reason the most common stack slipped through: a chunked response reports
     * {@code -1}, so {@code charStream()} - which is what every Retrofit converter reads - was never
     * buffered, and the app saw the real JSON. An unknown length is now accepted; the byte budget
     * plus {@link PrefixedReader} already make over-reading harmless.
     */
    private static boolean isJsonBody(Object body) {
        if (body == null) {
            return false;
        }
        Object contentType = call(body, "contentType");
        if (contentType == null) {
            return false;
        }
        if (!contentType.toString().toLowerCase(Locale.ROOT).contains("json")) {
            return false;
        }
        Object length = call(body, "contentLength");
        if (!(length instanceof Long)) {
            // Unknown length: accept, the reader enforces the budget.
            return true;
        }
        long bytes = (Long) length;
        return bytes <= MAX_BUFFER_BYTES;
    }

    private static Object call(Object body, String name) {
        try {
            return body.getClass().getMethod(name).invoke(body);
        } catch (Throwable throwable) {
            return null;
        }
    }

    private Reader bufferAndRewrite(Reader reader) throws IOException {
        StringBuilder builder = new StringBuilder();
        char[] buffer = new char[8192];
        while (builder.length() <= MAX_BUFFER_CHARS) {
            int want = Math.min(buffer.length, MAX_BUFFER_CHARS + 1 - builder.length());
            int read = reader.read(buffer, 0, want);
            if (read < 0) {
                break;
            }
            builder.append(buffer, 0, read);
        }
        if (builder.length() > MAX_BUFFER_CHARS) {
            // Larger than agreed: hand the untouched content back, prefix plus the rest of the stream.
            return new PrefixedReader(builder.toString(), reader);
        }
        return new StringReader(rewrite(builder.toString(), "charStream"));
    }

    // ------------------------------------------------------------------ rewrite

    private String rewrite(String text, String source) {
        if (text == null || text.isEmpty() || !Config.RESPONSE_CLAMP) {
            return text;
        }
        String clamped = JsonClamp.clamp(text, target.versionCode(), target.versionName());
        if (clamped == null || clamped == text) {
            return text;
        }
        if (logged.size() < 8 && logged.add(source)) {
            Logs.info(xposed, "response clamp (" + source + "): " + (text.length() - clamped.length())
                    + " chars of version fields lowered");
        } else {
            Logs.debug(xposed, "response clamp (" + source + ")");
        }
        LayerStatus.hit(LayerStatus.RESPONSE);
        return clamped;
    }

    /** Serves already-read text, then continues from the original reader. */
    private static final class PrefixedReader extends Reader {

        private final String prefix;
        private final Reader rest;
        private int index;

        PrefixedReader(String prefix, Reader rest) {
            this.prefix = prefix;
            this.rest = rest;
        }

        @Override
        public int read(char[] buffer, int offset, int length) throws IOException {
            if (index < prefix.length()) {
                int count = Math.min(length, prefix.length() - index);
                prefix.getChars(index, index + count, buffer, offset);
                index += count;
                return count;
            }
            return rest.read(buffer, offset, length);
        }

        @Override
        public void close() throws IOException {
            rest.close();
        }
    }
}
