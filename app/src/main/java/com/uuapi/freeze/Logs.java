package com.uuapi.freeze;

import android.util.Log;

import io.github.libxposed.api.XposedInterface;

/**
 * Thin wrapper around the framework logger so that a logging failure can never break a hook.
 *
 * <p>Two levels are used: {@link #info} for one-off startup facts and the first time an app is
 * actually rewritten, and {@link #debug} for anything that can happen per request or per JSON
 * access. Debug messages are compiled out of release builds entirely, which keeps the module from
 * flooding logcat (and from writing version numbers to the log on every network call).
 *
 * <p>INFO events are also forwarded to the module app (see {@link StatusReporter}), so the same
 * information is readable on the phone without {@code adb logcat}.
 */
final class Logs {

    /**
     * The package this process is hooked for, set once by {@link ModuleMain}. A hooked process
     * normally serves exactly one package.
     */
    private static volatile String currentPackage;

    private Logs() {
    }

    static void bindPackage(String packageName) {
        currentPackage = packageName;
    }

    static void debug(XposedInterface xposed, String message) {
        if (!BuildConfig.DEBUG) {
            return;
        }
        info(xposed, message);
    }

    static void info(XposedInterface xposed, String message) {
        try {
            xposed.log(Log.INFO, Config.TAG, message);
        } catch (Throwable ignored) {
            // logging must never throw
        }
        StatusReporter.report(currentPackage, message);
    }

    static void warn(XposedInterface xposed, String message) {
        try {
            xposed.log(Log.WARN, Config.TAG, message);
        } catch (Throwable ignored) {
            // logging must never throw
        }
        StatusReporter.report(currentPackage, message);
    }

    static void warn(XposedInterface xposed, String message, Throwable throwable) {
        try {
            xposed.log(Log.WARN, Config.TAG, message, throwable);
        } catch (Throwable ignored) {
            // logging must never throw
        }
        StatusReporter.report(currentPackage, message);
    }
}
