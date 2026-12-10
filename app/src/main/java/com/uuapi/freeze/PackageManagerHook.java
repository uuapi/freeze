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
        Class<?> owner = Reflect.findClass(target.classLoader, "android.app.ApplicationPackageManager");
        if (owner == null) {
            Logs.warn(xposed, "ApplicationPackageManager not found, version spoof disabled");
            LayerStatus.failed(LayerStatus.PM);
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
        if (hooked > 0) {
            LayerStatus.ready(LayerStatus.PM);
        } else {
            LayerStatus.failed(LayerStatus.PM);
        }
    }

    private static boolean isInteresting(Method method) {
        String name = method.getName();
        if (method.getReturnType() == void.class) {
            return false;
        }
        // getInstalledPackages(int), the PackageInfoFlags variants and the AsUser() overloads all
        // share this prefix; none of them takes a package name, so the whole result list is patched.
        if (name.startsWith("getInstalledPackages")) {
            return true;
        }
        if (!name.startsWith("getPackageInfo")) {
            return false;
        }
        Class<?>[] parameters = method.getParameterTypes();
        if (parameters.length == 0) {
            return false;
        }
        // getPackageInfo(String, ...), getPackageInfoAsUser(String, ...) and the Android 33+
        // getPackageInfo(VersionedPackage, ...) overloads.
        Class<?> first = parameters[0];
        return first == String.class || "android.content.pm.VersionedPackage".equals(first.getName());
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
        if (Config.REPORT_SPOOFED_VERSION_NAME) {
            try {
                info.versionName = Config.SPOOF_VERSION_NAME;
            } catch (Throwable ignored) {
                // see above
            }
        }
        Reflect.setLongField(info, "longVersionCode", code);
        LayerStatus.hit(LayerStatus.PM);
    }
}
