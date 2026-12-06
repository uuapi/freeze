package com.uuapi.freeze;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

/**
 * Reads the real installed version of the hooked package <em>before</em> {@link PackageManagerHook}
 * is installed.
 *
 * <p>Every clamping layer compares against this value, so when it is missing they all go inert -
 * silently. That made this the single most important thing to get right, and the first
 * implementation was not good enough: it used the hidden {@code ActivityThread} / {@code AppGlobals}
 * accessors, which a hardened ROM can refuse, and an app that never asks {@code PackageManager} for
 * its own version would then never learn it either.
 *
 * <p>The primary source is now the APK file itself: {@code PackageManager#getPackageArchiveInfo} on
 * the {@code sourceDir} the framework hands us in {@code PackageReadyParam#getApplicationInfo()}.
 * That path reads the package archive rather than the package database, so it is immune to this
 * module's own spoofing, needs no hidden API, and cannot be affected by another module that
 * rewrites {@code getPackageInfo}. The reflective probes stay as a fallback.
 */
final class VersionProbe {

    private VersionProbe() {
    }

    /**
     * @param sourceDir base APK path from {@code PackageReadyParam#getApplicationInfo()}, or
     *                  {@code null} when it could not be read
     * @return {@code true} when the real version could be recorded in {@code target}
     */
    static boolean probe(Target target, String sourceDir) {
        if (target.versionKnown()) {
            return true;
        }
        // 1. The archive: no hidden API, and unaffected by our own PackageManager hook.
        PackageInfo fromArchive = readArchive(sourceDir);
        if (fromArchive != null) {
            target.observe(fromArchive.versionCode, fromArchive.versionName);
            if (target.versionKnown()) {
                return true;
            }
        }
        // 2. Fallbacks for the case where sourceDir was unavailable.
        PackageInfo fromManager = readPackageInfo(target.packageName);
        if (fromManager != null) {
            target.observe(fromManager.versionCode, fromManager.versionName);
        }
        return target.versionKnown();
    }

    private static PackageInfo readArchive(String sourceDir) {
        if (sourceDir == null || sourceDir.isEmpty()) {
            return null;
        }
        PackageManager manager = packageManager();
        if (manager == null) {
            return null;
        }
        try {
            // Not hooked by this module, and deliberately so: this is how the true version is read
            // after the package manager has been spoofed.
            return manager.getPackageArchiveInfo(sourceDir, 0);
        } catch (Throwable throwable) {
            return null;
        }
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
        Context context = AppContext.system();
        if (context == null) {
            context = AppContext.application();
        }
        return context == null ? null : context.getPackageManager();
    }
}
