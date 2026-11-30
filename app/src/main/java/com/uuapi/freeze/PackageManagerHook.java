package com.uuapi.freeze;

import android.content.pm.PackageInfo;

import java.lang.reflect.Method;
import java.util.List;

import io.github.libxposed.api.XposedInterface;

/**
 * Rewrites the scoped app's own {@link PackageInfo} so that every "is there a newer version than
 * mine?" comparison done against {@code PackageManager} concludes that the installed build is the
 * newest one.
 */
final class PackageManagerHook {

    private final XposedInterface xposed;
    private final Target target;

    PackageManagerHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        Class<?> owner = Reflect.findClass("android.app.ApplicationPackageManager");
        if (owner == null) {
            Logs.warn(xposed, "ApplicationPackageManager not found, version spoof disabled");
            return;
        }

        int hooked = 0;
        for (Method method : owner.getDeclaredMethods()) {
            if (!isInteresting(method)) {
                continue;
            }
            try {
                xposed.hook(method).intercept(chain -> {
                    Object result = chain.proceed();
                    if (result instanceof PackageInfo) {
                        patch((PackageInfo) result);
                    } else if (result instanceof List<?>) {
                        for (Object item : (List<?>) result) {
                            if (item instanceof PackageInfo) {
                                patch((PackageInfo) item);
                            }
                        }
                    }
                    return result;
                });
                hooked++;
            } catch (Throwable throwable) {
                Logs.warn(xposed, "cannot hook " + method, throwable);
            }
        }

        Logs.info(xposed, "version spoof ready (" + hooked + " PackageManager methods)");
    }

    private static boolean isInteresting(Method method) {
        String name = method.getName();
        if (method.getReturnType() == void.class) {
            return false;
        }
        if (name.startsWith("getInstalledPackages")) {
            // getInstalledPackages(int) and the PackageInfoFlags variants take no package name.
            return true;
        }
        if (!name.startsWith("getPackageInfo")) {
            return false;
        }
        Class<?>[] parameters = method.getParameterTypes();
        return parameters.length >= 1 && parameters[0] == String.class;
    }

    private void patch(PackageInfo info) {
        if (info == null || !target.packageName.equals(info.packageName)) {
            return;
        }

        boolean first = !target.versionKnown();
        target.observe(info.versionCode, info.versionName);
        if (first && target.versionKnown()) {
            Logs.info(xposed, "installed version is " + target.versionCode() + " (" + target.versionName() + ")");
        }

        int code = target.spoofedVersionCode();
        try {
            info.versionCode = code;
        } catch (Throwable ignored) {
            // field is public, but never let a rewrite break the caller
        }
        try {
            info.versionName = Config.SPOOF_VERSION_NAME;
        } catch (Throwable ignored) {
            // see above
        }
        Reflect.setLongField(info, "longVersionCode", code);
    }
}
