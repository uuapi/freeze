package com.uuapi.freeze;

import java.lang.reflect.Method;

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

    private final XposedInterface xposed;
    private final Target target;

    RequestVersionHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        // OkHttp 3 and 4 share these builder signatures.
        hookPairs("okhttp3.Request$Builder", new String[]{"header", "addHeader"});
        hookPairs("okhttp3.HttpUrl$Builder", new String[]{"addQueryParameter", "setQueryParameter"});
    }

    private void hookPairs(String className, String[] methodNames) {
        Class<?> owner = Reflect.findClass(className);
        if (owner == null) {
            return;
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
                    Logs.info(xposed, "request version " + key + ": " + value + " -> " + replaced);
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
    }

    /**
     * @return the replacement value, or {@code null} when the parameter must stay untouched
     */
    private String rewrite(String name, String value) {
        if (!VersionRules.isRequestKey(name) || !target.versionKnown() || value.isEmpty()) {
            return null;
        }

        String installedName = target.versionName();
        String installedCode = String.valueOf(target.versionCode());
        String spoofName = Config.SPOOF_VERSION_NAME;
        String spoofCode = String.valueOf(target.spoofedVersionCode());

        if (value.equals(installedCode)) {
            return spoofCode;
        }
        if (installedName != null && value.equals(installedName)) {
            return spoofName;
        }
        if (installedName != null && value.length() == installedName.length() + 1
                && (value.charAt(0) == 'v' || value.charAt(0) == 'V')
                && value.substring(1).equals(installedName)) {
            return "v" + spoofName;
        }
        return null;
    }
}
