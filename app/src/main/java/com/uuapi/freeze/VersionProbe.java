package com.uuapi.freeze;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.lang.reflect.Method;

/**
 * Reads the real installed version of the hooked package <em>before</em> {@link PackageManagerHook}
 * is installed.
 *
 * <p>Why this exists: the JSON clamp and the request rewrite need the app's own version to decide
 * whether a value from the server is "newer". {@link Target} used to learn that version only from
 * the first {@code PackageInfo} the app itself requested, so for an app that never asks
 * {@code PackageManager} for its own version - exactly the {@code BuildConfig}-only case the JSON
 * layer is meant to cover - the version stayed unknown and both layers were inert.
 *
 * <p>Every lookup here is best effort: when the hidden {@code ActivityThread} accessors are
 * blocked, the probe simply reports failure and the PackageManager hook fills the value in later.
 */
final class VersionProbe {

    private VersionProbe() {
    }

    /** @return {@code true} when the real version could be recorded in {@code target} */
    static boolean probe(Target target) {
        if (target.versionKnown()) {
            return true;
        }
        PackageInfo info = readPackageInfo(target.packageName);
        if (info == null) {
            return false;
        }
        target.observe(info.versionCode, info.versionName);
        return target.versionKnown();
    }

    private static PackageInfo readPackageInfo(String packageName) {
        PackageManager manager = packageManager();
        if (manager == null) {
            return null;
        }
        try {
            return manager.getPackageInfo(packageName, 0);
        } catch (Throwable throwable) {
            return null;
        }
    }

    /**
     * The system context exists in every process, including the ones where {@code Application} has
     * not been created yet - which is the case when {@code onPackageReady} runs.
     */
    private static PackageManager packageManager() {
        Context context = systemContext();
        if (context == null) {
            context = initialApplication();
        }
        return context == null ? null : context.getPackageManager();
    }

    private static Context systemContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method current = activityThread.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object thread = current.invoke(null);
            if (thread == null) {
                return null;
            }
            Method getSystemContext = activityThread.getDeclaredMethod("getSystemContext");
            getSystemContext.setAccessible(true);
            Object context = getSystemContext.invoke(thread);
            return context instanceof Context ? (Context) context : null;
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static Context initialApplication() {
        try {
            Class<?> appGlobals = Class.forName("android.app.AppGlobals");
            Method getInitialApplication = appGlobals.getDeclaredMethod("getInitialApplication");
            getInitialApplication.setAccessible(true);
            Object application = getInitialApplication.invoke(null);
            return application instanceof Context ? (Context) application : null;
        } catch (Throwable throwable) {
            return null;
        }
    }
}
