package com.uuapi.freeze;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * Second line of defence for apps that never ask {@code PackageManager} for their own version and
 * instead compare a version hard-coded at build time (usually {@code BuildConfig.VERSION_CODE})
 * against a value downloaded from their server.
 *
 * <p>The getters of the common JSON libraries are hooked: when the requested key unambiguously
 * names a version and the stored value claims to be newer than the installed build, the installed
 * value is returned instead. Everything else passes through untouched.
 *
 * <p>Coverage note: only map style parsing ({@code JSONObject.getXxx(key)}) is intercepted.
 * {@code Gson.fromJson(json, Bean.class)} and {@code JSON.parseObject(json, Bean.class)} bind
 * fields reflectively and never call these getters, so they are not covered.
 */
final class JsonVersionHook {

    private final XposedInterface xposed;
    private final Target target;

    private Constructor<?> gsonNumberPrimitive;
    private Constructor<?> gsonStringPrimitive;

    /** Getters hooked so far, only used to make the startup log truthful. */
    private int typedHooks;

    /** {@code JsonObject.get} is hooked separately, so it has to be counted separately too. */
    private boolean gsonHooked;

    /** Upper bound for the "first clamp" log set. */
    private static final int MAX_LOGGED_KEYS = 64;

    /** "library:key" pairs already reported at INFO level. */
    private final Set<String> loggedKeys = ConcurrentHashMap.newKeySet();

    JsonVersionHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        hookOrgJson();
        hookGson();
        hookFastjson("com.alibaba.fastjson.JSONObject");
        hookFastjson("com.alibaba.fastjson2.JSONObject");
        if (typedHooks > 0 || gsonHooked) {
            LayerStatus.ready(LayerStatus.JSON);
        } else {
            LayerStatus.skipped(LayerStatus.JSON);
        }
    }

    // ------------------------------------------------------------------ org.json

    private void hookOrgJson() {
        Class<?> owner = Reflect.findClass(target.classLoader, "org.json.JSONObject");
        if (owner == null) {
            Logs.info(xposed, "org.json clamp skipped: no org.json in this package");
            return;
        }
        int before = typedHooks;
        hookTyped(owner, "getInt", new Class<?>[]{String.class}, int.class);
        hookTyped(owner, "optInt", new Class<?>[]{String.class}, int.class);
        hookTyped(owner, "optInt", new Class<?>[]{String.class, int.class}, int.class);
        hookTyped(owner, "getLong", new Class<?>[]{String.class}, long.class);
        hookTyped(owner, "optLong", new Class<?>[]{String.class}, long.class);
        hookTyped(owner, "optLong", new Class<?>[]{String.class, long.class}, long.class);
        hookTyped(owner, "getDouble", new Class<?>[]{String.class}, double.class);
        hookTyped(owner, "optDouble", new Class<?>[]{String.class}, double.class);
        hookTyped(owner, "optDouble", new Class<?>[]{String.class, double.class}, double.class);
        hookTyped(owner, "getString", new Class<?>[]{String.class}, String.class);
        hookTyped(owner, "optString", new Class<?>[]{String.class}, String.class);
        hookTyped(owner, "optString", new Class<?>[]{String.class, String.class}, String.class);
        hookTyped(owner, "get", new Class<?>[]{String.class}, Object.class);
        Logs.info(xposed, "org.json clamp ready (" + (typedHooks - before) + " getters)");
    }

    // ------------------------------------------------------------------ gson

    private void hookGson() {
        Class<?> jsonObject = Reflect.findClass(target.classLoader, "com.google.gson.JsonObject");
        Class<?> primitive = Reflect.findClass(target.classLoader, "com.google.gson.JsonPrimitive");
        if (jsonObject == null || primitive == null) {
            Logs.info(xposed, "gson clamp skipped: gson is not part of this package");
            return;
        }
        try {
            gsonNumberPrimitive = primitive.getConstructor(Number.class);
            gsonStringPrimitive = primitive.getConstructor(String.class);
        } catch (Throwable throwable) {
            Logs.warn(xposed, "gson constructors unavailable, clamp skipped", throwable);
            return;
        }

        Method get = Reflect.findMethod(jsonObject, "get", String.class);
        if (get == null) {
            Logs.warn(xposed, "gson JsonObject.get not found, clamp skipped");
            return;
        }
        try {
            xposed.hook(get).intercept(chain -> {
                Object key = chain.getArg(0);
                Object element = chain.proceed();
                if (!(key instanceof String) || element == null) {
                    return element;
                }
                Object rewritten = rewriteGson((String) key, element);
                if (rewritten != element) {
                    LayerStatus.hit(LayerStatus.JSON);
                    logClamp("gson", (String) key, element, rewritten);
                }
                return rewritten;
            });
            gsonHooked = true;
            Logs.info(xposed, "gson clamp ready (JsonObject.get)");
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook gson JsonObject.get", throwable);
        }
    }

    private Object rewriteGson(String key, Object element) throws Exception {
        if (!Config.JSON_CLAMP) {
            return element;
        }
        if (isTrue(element, "isNumber")) {
            if (!VersionRules.isCodeKey(key)) {
                return element;
            }
            long candidate = asLong(element);
            if (!VersionRules.isNewerCode(candidate, target.versionCode())) {
                return element;
            }
            return gsonNumberPrimitive.newInstance(Integer.valueOf(target.versionCode()));
        }
        if (isTrue(element, "isString")) {
            if (!VersionRules.isNameKey(key)) {
                return element;
            }
            Object text = element.getClass().getMethod("getAsString").invoke(element);
            String replaced = text instanceof String
                    ? VersionRules.newerName((String) text, target.versionName())
                    : null;
            if (replaced == null) {
                return element;
            }
            return gsonStringPrimitive.newInstance(replaced);
        }
        return element;
    }

    private static boolean isTrue(Object receiver, String method) {
        try {
            Object result = receiver.getClass().getMethod(method).invoke(receiver);
            return result instanceof Boolean && (Boolean) result;
        } catch (Throwable throwable) {
            return false;
        }
    }

    private static long asLong(Object receiver) {
        try {
            Object result = receiver.getClass().getMethod("getAsLong").invoke(receiver);
            return result instanceof Number ? ((Number) result).longValue() : -1L;
        } catch (Throwable throwable) {
            return -1L;
        }
    }

    // ------------------------------------------------------------------ fastjson 1 / 2

    private void hookFastjson(String className) {
        Class<?> owner = Reflect.findClass(target.classLoader, className);
        if (owner == null) {
            return;
        }
        int before = typedHooks;
        hookTyped(owner, "getIntValue", new Class<?>[]{String.class}, int.class);
        hookTyped(owner, "getInteger", new Class<?>[]{String.class}, Integer.class);
        hookTyped(owner, "getLongValue", new Class<?>[]{String.class}, long.class);
        hookTyped(owner, "getLong", new Class<?>[]{String.class}, Long.class);
        hookTyped(owner, "getDoubleValue", new Class<?>[]{String.class}, double.class);
        hookTyped(owner, "getDouble", new Class<?>[]{String.class}, Double.class);
        hookTyped(owner, "getFloatValue", new Class<?>[]{String.class}, float.class);
        hookTyped(owner, "getFloat", new Class<?>[]{String.class}, Float.class);
        hookTyped(owner, "getString", new Class<?>[]{String.class}, String.class);
        hookTyped(owner, "get", new Class<?>[]{String.class}, Object.class);
        Logs.info(xposed, "fastjson clamp ready: " + className + " (" + (typedHooks - before) + " getters)");
    }

    // ------------------------------------------------------------------ shared

    /**
     * Reports the first clamp of a given key at INFO; repeats are debug-only so that a chatty app
     * cannot flood logcat.
     */
    private void logClamp(String library, String key, Object from, Object to) {
        String message = library + " clamp " + key + ": " + from + " -> " + to;
        String id = library + ':' + key;
        if (loggedKeys.size() < MAX_LOGGED_KEYS && loggedKeys.add(id)) {
            Logs.info(xposed, message);
        } else {
            Logs.debug(xposed, message);
        }
    }

    private void hookTyped(Class<?> owner, String name, Class<?>[] signature, Class<?> returnType) {
        Method method = Reflect.findMethod(owner, name, signature);
        if (method == null) {
            return;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object key = chain.getArg(0);
                Object value = chain.proceed();
                if (!(key instanceof String) || value == null) {
                    return value;
                }
                Object rewritten = rewrite((String) key, value, returnType);
                if (rewritten != value) {
                    LayerStatus.hit(LayerStatus.JSON);
                    logClamp(owner.getSimpleName(), (String) key, value, rewritten);
                }
                return rewritten;
            });
            typedHooks++;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + owner.getSimpleName() + "." + name, throwable);
        }
    }

    private Object rewrite(String key, Object value, Class<?> type) {
        if (!Config.JSON_CLAMP) {
            // Checked per access, not only at install time, so the module app's switch applies
            // without force-stopping the hooked app.
            return value;
        }
        if (type == int.class || type == Integer.class) {
            if (!(value instanceof Number) || !VersionRules.isCodeKey(key)) {
                return value;
            }
            if (!VersionRules.isNewerCode(((Number) value).longValue(), target.versionCode())) {
                return value;
            }
            return target.versionCode();
        }
        if (type == long.class || type == Long.class) {
            if (!(value instanceof Number) || !VersionRules.isCodeKey(key)) {
                return value;
            }
            if (!VersionRules.isNewerCode(((Number) value).longValue(), target.versionCode())) {
                return value;
            }
            return (long) target.versionCode();
        }
        if (type == double.class || type == Double.class) {
            if (!(value instanceof Number) || !VersionRules.isCodeKey(key)) {
                return value;
            }
            if (!VersionRules.isNewerCode(((Number) value).longValue(), target.versionCode())) {
                return value;
            }
            return (double) target.versionCode();
        }
        if (type == float.class || type == Float.class) {
            if (!(value instanceof Number) || !VersionRules.isCodeKey(key)) {
                return value;
            }
            if (!VersionRules.isNewerCode(((Number) value).longValue(), target.versionCode())) {
                return value;
            }
            return (float) target.versionCode();
        }
        if (type == String.class) {
            if (!(value instanceof String) || !VersionRules.isNameKey(key)) {
                return value;
            }
            String replaced = VersionRules.newerName((String) value, target.versionName());
            return replaced != null ? replaced : value;
        }

        // Object typed getters: decide by the runtime type of the value.
        if (value instanceof Number) {
            if (!VersionRules.isCodeKey(key)) {
                return value;
            }
            if (!VersionRules.isNewerCode(((Number) value).longValue(), target.versionCode())) {
                return value;
            }
            return boxLike((Number) value, target.versionCode());
        }
        if (value instanceof String) {
            if (!VersionRules.isNameKey(key)) {
                return value;
            }
            String replaced = VersionRules.newerName((String) value, target.versionName());
            return replaced != null ? replaced : value;
        }
        return value;
    }

    private static Number boxLike(Number original, int code) {
        if (original instanceof Long) {
            return (long) code;
        }
        if (original instanceof Double) {
            return (double) code;
        }
        if (original instanceof Float) {
            return (float) code;
        }
        if (original instanceof Short) {
            return (short) code;
        }
        if (original instanceof Byte) {
            return (byte) code;
        }
        return code;
    }
}
