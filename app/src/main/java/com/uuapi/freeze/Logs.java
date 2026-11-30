package com.uuapi.freeze;

import android.util.Log;

import io.github.libxposed.api.XposedInterface;

/**
 * Thin wrapper around the framework logger so that a logging failure can never break a hook.
 */
final class Logs {

    private Logs() {
    }

    static void info(XposedInterface xposed, String message) {
        try {
            xposed.log(Log.INFO, Config.TAG, message);
        } catch (Throwable ignored) {
            // logging must never throw
        }
    }

    static void warn(XposedInterface xposed, String message) {
        try {
            xposed.log(Log.WARN, Config.TAG, message);
        } catch (Throwable ignored) {
            // logging must never throw
        }
    }

    static void warn(XposedInterface xposed, String message, Throwable throwable) {
        try {
            xposed.log(Log.WARN, Config.TAG, message, throwable);
        } catch (Throwable ignored) {
            // logging must never throw
        }
    }
}
