package com.uuapi.freeze;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import io.github.libxposed.api.XposedInterface;

/**
 * Extends the request and response layers to Cronet, the Chromium network stack that most large apps
 * use instead of OkHttp.
 *
 * <p>Cronet's public API is all abstract by design - {@code UrlRequest.Builder}, {@code UrlRequest}
 * and {@code UrlRequest.Callback} are abstract, and the real classes live in
 * {@code org.chromium.net.impl} under names that change between versions. Hooking the abstract
 * declarations would therefore never fire, and hardcoding the implementation names would break on
 * the next Cronet release (exactly the mistake {@link HttpUrlConnectionHook} avoids for
 * {@code URL.openConnection}).
 *
 * <p>So the concrete classes are resolved the same way: the <em>constructor</em> of the abstract
 * builder is a real, hittable method (every subclass calls {@code super()}), which yields the actual
 * builder instance. From there:
 *
 * <pre>
 * builder constructor  →  concrete builder  →  addHeader()      (request headers)
 *                                          →  build()           →  concrete UrlRequest
 *                                                               →  start(callback, executor)
 *    →  the app's own Callback subclass  →  onReadCompleted(buffer)   (response body)
 * </pre>
 *
 * <p>Every step is optional: a Cronet version that does not expose one of these methods simply ends
 * the chain there, and the other layers keep working.
 *
 * <p>Response bodies are rewritten per read chunk and only when the chunk on its own is a complete
 * JSON document that fits back into the same buffer. A JSON payload split across chunks, a body that
 * is not UTF-8, or a rewrite that would need more room than the buffer has is left untouched - the
 * module must never corrupt a response it does not fully understand.
 */
final class CronetHook {

    private static final String BUILDER = "org.chromium.net.UrlRequest$Builder";
    private static final String REQUEST = "org.chromium.net.UrlRequest";
    private static final String RESPONSE_INFO = "org.chromium.net.UrlResponseInfo";
    private static final String CALLBACK = "org.chromium.net.UrlRequest$Callback";

    /** A read chunk is small; anything larger is not an update payload worth buffering. */
    private static final int MAX_CHUNK_BYTES = 256 * 1024;

    private final XposedInterface xposed;
    private final Target target;

    private final Set<Class<?>> preparedBuilders = ConcurrentHashMap.newKeySet();
    private final Set<Class<?>> preparedRequests = ConcurrentHashMap.newKeySet();
    private final Set<Class<?>> preparedCallbacks = ConcurrentHashMap.newKeySet();
    private final Set<String> logged = ConcurrentHashMap.newKeySet();

    private boolean callbackReady;

    CronetHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        // Cronet is not a switch of its own: it is extra coverage for the request and response
        // layers, so with both of them off there is nothing to do.
        if (!Config.REQUEST_REWRITE && !Config.RESPONSE_CLAMP) {
            return;
        }
        Class<?> base = Reflect.findClass(target.classLoader, BUILDER);
        if (base == null) {
            Logs.info(xposed, "cronet layer inactive: UrlRequest.Builder is not part of this package");
            return;
        }
        if (hookBuilderConstructor(base) == 0) {
            Logs.warn(xposed, "cronet layer unavailable: builder exposes no constructor to observe");
            return;
        }
        Logs.info(xposed, "cronet layer ready (resolved at runtime)");
        if (Config.REQUEST_REWRITE) {
            LayerStatus.ready(LayerStatus.REQUEST);
        }
    }

    // ------------------------------------------------------------------ resolution chain

    /**
     * The abstract builder has a real constructor that every implementation calls from its own, so
     * hooking it yields the concrete builder class without hardcoding an internal name.
     */
    private int hookBuilderConstructor(Class<?> base) {
        int hooked = 0;
        for (Constructor<?> constructor : base.getDeclaredConstructors()) {
            try {
                xposed.hook(constructor).intercept(chain -> {
                    Object result = chain.proceed();
                    Object builder = chain.getThisObject();
                    if (builder != null) {
                        prepareBuilder(builder.getClass());
                    }
                    return result;
                });
                hooked++;
            } catch (Throwable throwable) {
                Logs.warn(xposed, "cannot hook " + base.getName() + " constructor", throwable);
            }
        }
        return hooked;
    }

    private void prepareBuilder(Class<?> builder) {
        if (!preparedBuilders.add(builder)) {
            return;
        }
        if (Config.REQUEST_REWRITE) {
            hookAddHeader(builder);
        }
        hookBuild(builder);
    }

    private void hookAddHeader(Class<?> builder) {
        Method method = Reflect.findPublicMethod(builder, "addHeader", String.class, String.class);
        if (!isDeclaredBy(method, builder)) {
            return;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object name = chain.getArg(0);
                Object value = chain.getArg(1);
                if (!(name instanceof String) || !(value instanceof String)
                        || !Config.REQUEST_REWRITE) {
                    return chain.proceed();
                }
                String replaced = RewriteRules.rewriteHeader(
                        (String) name,
                        (String) value,
                        target.versionName(),
                        target.versionCode(),
                        Config.SPOOF_VERSION_NAME,
                        String.valueOf(target.spoofedVersionCode()));
                if (replaced == null) {
                    return chain.proceed();
                }
                logOnce("header:" + name,
                        "cronet request header " + name + ": " + value + " -> " + replaced);
                LayerStatus.hit(LayerStatus.REQUEST);
                return chain.proceed(new Object[]{name, replaced});
            });
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + builder.getName() + ".addHeader", throwable);
        }
    }

    private void hookBuild(Class<?> builder) {
        Method method = Reflect.findPublicMethod(builder, "build");
        if (!isDeclaredBy(method, builder)) {
            return;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object request = chain.proceed();
                if (request != null) {
                    prepareRequest(request.getClass());
                }
                return request;
            });
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + builder.getName() + ".build", throwable);
        }
    }

    private void prepareRequest(Class<?> request) {
        if (!preparedRequests.add(request)) {
            return;
        }
        Class<?> callback = Reflect.findClass(target.classLoader, CALLBACK);
        if (callback == null) {
            return;
        }
        Method start = Reflect.findPublicMethod(request, "start", callback, Executor.class);
        if (!isDeclaredBy(start, request)) {
            return;
        }
        try {
            xposed.hook(start).intercept(chain -> {
                Object argument = chain.getArg(0);
                if (argument != null && Config.RESPONSE_CLAMP) {
                    // The app's callback is the only place the raw response bytes are handed over.
                    prepareCallback(argument.getClass());
                }
                return chain.proceed();
            });
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + request.getName() + ".start", throwable);
        }
    }

    private void prepareCallback(Class<?> callback) {
        if (!preparedCallbacks.add(callback)) {
            return;
        }
        Class<?> requestBase = Reflect.findClass(target.classLoader, REQUEST);
        Class<?> info = Reflect.findClass(target.classLoader, RESPONSE_INFO);
        if (requestBase == null || info == null) {
            return;
        }
        Method read = Reflect.findPublicMethod(
                callback, "onReadCompleted", requestBase, info, ByteBuffer.class);
        if (!isDeclaredBy(read, callback)) {
            return;
        }
        try {
            xposed.hook(read).intercept(chain -> {
                Object buffer = chain.getArg(2);
                if (buffer instanceof ByteBuffer && Config.RESPONSE_CLAMP) {
                    clampBuffer((ByteBuffer) buffer);
                }
                return chain.proceed();
            });
            if (!callbackReady) {
                callbackReady = true;
                Logs.info(xposed, "cronet response clamp ready: " + callback.getName());
                if (Config.RESPONSE_CLAMP) {
                    LayerStatus.ready(LayerStatus.RESPONSE);
                }
            }
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + callback.getName() + ".onReadCompleted", throwable);
        }
    }

    /**
     * An abstract declaration cannot be intercepted: the JVM dispatches to the override. Only methods
     * the concrete class declares itself are worth hooking.
     */
    private static boolean isDeclaredBy(Method method, Class<?> owner) {
        return method != null && method.getDeclaringClass() == owner;
    }

    // ------------------------------------------------------------------ response body

    /**
     * Rewrites one Cronet read chunk in place, keeping Cronet's contract: the app receives a buffer
     * whose position is 0 and whose limit is the number of bytes available.
     */
    private void clampBuffer(ByteBuffer buffer) {
        try {
            int position = buffer.position();
            int limit = buffer.limit();
            int size = limit - position;
            if (size <= 0 || size > MAX_CHUNK_BYTES) {
                return;
            }
            byte[] bytes = new byte[size];
            ByteBuffer view = buffer.duplicate();
            view.position(position);
            view.get(bytes);

            byte[] rewritten = rewriteChunk(bytes, target.versionCode(), target.versionName());
            if (rewritten == null || rewritten.length > buffer.capacity()) {
                // Nothing to change, or the rewrite would need more room than this buffer has;
                // never truncate a response.
                return;
            }
            buffer.clear();
            buffer.put(rewritten);
            buffer.flip();

            logOnce("response", "cronet response clamp: "
                    + (bytes.length - rewritten.length) + " bytes of version fields lowered");
            LayerStatus.hit(LayerStatus.RESPONSE);
        } catch (Throwable ignored) {
            // A buffer we cannot rewrite must stay exactly as Cronet produced it.
        }
    }

    /**
     * The pure part of the response rewrite, so the risky decision is unit tested.
     *
     * @return the rewritten bytes, or {@code null} when the chunk must be handed back untouched
     */
    static byte[] rewriteChunk(byte[] bytes, int installedCode, String installedName) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_CHUNK_BYTES) {
            return null;
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.indexOf('\uFFFD') >= 0) {
            // Not UTF-8: rewriting would corrupt the payload.
            return null;
        }
        String clamped = JsonClamp.clamp(text, installedCode, installedName);
        if (clamped == null || clamped == text) {
            return null;
        }
        return clamped.getBytes(StandardCharsets.UTF_8);
    }

    private void logOnce(String key, String message) {
        if (logged.size() < 8 && logged.add(key)) {
            Logs.info(xposed, message);
        } else {
            Logs.debug(xposed, message);
        }
    }
}
