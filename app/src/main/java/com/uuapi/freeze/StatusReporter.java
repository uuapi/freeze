package com.uuapi.freeze;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Forwards the module's INFO-level events to the module app, so the user can read them in the app's
 * own screen instead of running {@code adb logcat}.
 *
 * <p>The channel is a {@code ContentProvider#call} into the module app. It is deliberately one-way
 * and fire-and-forget:
 * <ul>
 *   <li>sending happens on a private daemon thread, so a hooked app's startup is never blocked on
 *       binder IPC;</li>
 *   <li>any failure (module app force-stopped, provider missing, ROM blocking the call) disables the
 *       channel after a few attempts instead of throwing on every log line;</li>
 *   <li>only INFO events are sent - never the per-request debug lines.</li>
 * </ul>
 */
final class StatusReporter {

    /** Must match {@code FreezeProvider} in the module app. */
    private static final String AUTHORITY = "com.uuapi.freeze.provider";
    private static final String METHOD_LOG = "log";
    private static final String EXTRA_PACKAGE = "package";
    private static final String EXTRA_MESSAGE = "message";

    private static final int MAX_MESSAGE_CHARS = 300;

    /**
     * Failures tolerated before the channel is given up. Transient failures are expected: at boot
     * the module app may not be reachable yet, so a small threshold would silently drop the very
     * events that explain why a layer did not start.
     */
    private static final int MAX_FAILURES = 8;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "freeze-reporter");
        thread.setDaemon(true);
        return thread;
    });

    private static final AtomicInteger failures = new AtomicInteger();

    private static volatile Context cachedContext;

    private StatusReporter() {
    }

    static void report(String packageName, String message) {
        if (packageName == null || message == null || message.isEmpty()) {
            return;
        }
        if (failures.get() >= MAX_FAILURES) {
            return;
        }
        String text = message.length() > MAX_MESSAGE_CHARS
                ? message.substring(0, MAX_MESSAGE_CHARS)
                : message;
        try {
            EXECUTOR.execute(() -> send(packageName, text));
        } catch (Throwable ignored) {
            // executor rejected (process shutting down); the log line is already in logcat
        }
    }

    private static void send(String packageName, String message) {
        try {
            Context context = context();
            if (context == null) {
                // Not an error: onPackageReady can run before either context exists. The next event
                // will try again.
                return;
            }
            Bundle extras = new Bundle();
            extras.putString(EXTRA_PACKAGE, packageName);
            extras.putString(EXTRA_MESSAGE, message);
            Uri uri = new Uri.Builder().scheme("content").authority(AUTHORITY).build();
            context.getContentResolver().call(uri, METHOD_LOG, null, extras);
        } catch (Throwable throwable) {
            failures.incrementAndGet();
        }
    }

    private static Context context() {
        Context context = cachedContext;
        if (context != null) {
            return context;
        }
        context = AppContext.any();
        if (context != null) {
            cachedContext = context;
        }
        return context;
    }
}
