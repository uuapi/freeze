package com.uuapi.freeze;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * Rewrites the app's own version inside outgoing requests so the server itself concludes that the
 * client is already up to date.
 *
 * <p>This is the least invasive way to defeat update checks: the client logic is untouched, and a
 * request parameter is only replaced when its name looks like a version <em>and</em> its value is
 * literally the installed version. A query parameter such as {@code ?version=2} that means an API
 * revision is therefore never touched.
 */
final class RequestVersionHook {

    /** Upper bound for the "first hit" log set, so a hostile app cannot grow it without limit. */
    private static final int MAX_LOGGED_KEYS = 64;

    private final XposedInterface xposed;
    private final Target target;

    /** Parameter names that have already been reported at INFO level. */
    private final Set<String> loggedKeys = ConcurrentHashMap.newKeySet();

    RequestVersionHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        // OkHttp 3 and 4 share these builder signatures.
        boolean any = hookPairs("okhttp3.Request$Builder", new String[]{"header", "addHeader"});
        any |= hookPairs("okhttp3.HttpUrl$Builder", new String[]{"addQueryParameter", "setQueryParameter"});
        if (!any) {
            Logs.info(xposed, "request rewrite inactive: okhttp3 is not part of this package");
        }
    }

    private boolean hookPairs(String className, String[] methodNames) {
        Class<?> owner = Reflect.findClass(target.classLoader, className);
        if (owner == null) {
            // Normal for apps that do not ship OkHttp; say so instead of failing silently.
            Logs.info(xposed, "request rewrite skipped: " + className + " not found");
            return false;
        }
        int hooked = 0;
        for (String name : methodNames) {
            Method method = Reflect.findMethod(owner, name, String.class, String.class);
            if (method == null) {
                continue;
            }
            try {
                xposed.hook(method).intercept(chain -> {
                    Object key = chain.getArg(0);
                    Object value = chain.getArg(1);
                    if (!(key instanceof String) || !(value instanceof String)) {
                        return chain.proceed();
                    }
                    String replaced = rewrite((String) key, (String) value);
                    if (replaced == null) {
                        return chain.proceed();
                    }
                    logRewrite((String) key, (String) value, replaced);
                    return chain.proceed(new Object[]{key, replaced});
                });
                hooked++;
            } catch (Throwable throwable) {
                Logs.warn(xposed, "cannot hook " + className + "." + name, throwable);
            }
        }
        if (hooked > 0) {
            Logs.info(xposed, "request version rewrite ready: " + className + " (" + hooked + " methods)");
        }
        return hooked > 0;
    }

    /**
     * The first rewrite of a given parameter is reported at INFO so the user can confirm the layer
     * works; repeats only appear in debug builds. Without this an app that sends the version on
     * every call would fill logcat and leak the version of every request.
     */
    private void logRewrite(String key, String value, String replaced) {
        String message = "request version " + key + ": " + value + " -> " + replaced;
        if (loggedKeys.size() < MAX_LOGGED_KEYS && loggedKeys.add(key)) {
            Logs.info(xposed, message);
        } else {
            Logs.debug(xposed, message);
        }
    }

    /**
     * Delegates to {@link RewriteRules} so the decision stays unit testable.
     *
     * @return the replacement value, or {@code null} when the parameter must stay untouched
     */
    private String rewrite(String name, String value) {
        // Checked per call, not only at install time: a switch flipped in the module app has to take
        // effect without force-stopping the app.
        if (!Config.REQUEST_REWRITE) {
            return null;
        }
        String spoofCode = String.valueOf(target.spoofedVersionCode());
        String exact = RewriteRules.rewriteRequest(
                name,
                value,
                target.versionName(),
                target.versionCode(),
                Config.SPOOF_VERSION_NAME,
                spoofCode);
        if (exact != null) {
            return exact;
        }
        // A user agent embeds the version rather than being it, so it needs its own rule.
        return RewriteRules.rewriteUserAgent(
                name,
                value,
                target.versionName(),
                target.versionCode(),
                Config.SPOOF_VERSION_NAME,
                spoofCode);
    }
}
