package com.uuapi.freeze;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * Rewrites the app's version in requests made with {@link java.net.HttpURLConnection}.
 *
 * <p>{@link RequestVersionHook} only covers OkHttp. Older apps, small SDKs and hand-rolled update
 * checks often use the platform client instead, and those requests were completely untouched - the
 * app reported its real version no matter what the other layers did.
 *
 * <p>Only the headers are rewritten. The request body is written straight into
 * {@code getOutputStream()}, so changing it would mean buffering the whole upload (or wrapping the
 * stream with a spill-to-passthrough buffer); that is a real risk of breaking a multipart upload to
 * fix a version field, and is deliberately not done. See the README's known limitations.
 */
final class HttpUrlConnectionHook {

    /** Upper bound for the "first hit" log set, so a hostile app cannot grow it without limit. */
    private static final int MAX_LOGGED_KEYS = 64;

    private final XposedInterface xposed;
    private final Target target;

    private final Set<String> logged = ConcurrentHashMap.newKeySet();

    HttpUrlConnectionHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        // Boot class: every class loader can see it, including the app's.
        Class<?> connection = Reflect.findClass(target.classLoader, "java.net.URLConnection");
        if (connection == null) {
            Logs.warn(xposed, "http url connection rewrite unavailable: URLConnection not found");
            return;
        }
        // HttpURLConnection does not override these, so hooking the base class covers both.
        int hooked = hook(connection, "setRequestProperty") + hook(connection, "addRequestProperty");
        if (hooked > 0) {
            Logs.info(xposed, "http url connection rewrite ready (" + hooked + " methods)");
        } else {
            Logs.warn(xposed, "http url connection rewrite unavailable: no known setter");
        }
    }

    private int hook(Class<?> owner, String name) {
        Method method = Reflect.findPublicMethod(owner, name, String.class, String.class);
        if (method == null) {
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
                return chain.proceed(new Object[]{key, replaced});
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook URLConnection." + name, throwable);
            return 0;
        }
    }
}
