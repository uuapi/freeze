package com.uuapi.freeze;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Loads the runtime switches from the module app into {@link Config}.
 *
 * <p>Read once at startup, then polled slowly: a user flipping a switch should not have to force
 * stop every scoped app. The poll is a single {@code ContentProvider#call} every few seconds on a
 * daemon thread, which is far cheaper than keeping a binder callback alive per process.
 *
 * <p>Everything is best effort. If the module app is missing, disabled or the call is blocked, the
 * compile-time defaults stay in place - the module must never behave worse because its own settings
 * could not be read.
 */
final class ConfigReader {

    /** Must match {@code FreezeProvider}. */
    private static final String AUTHORITY = "com.uuapi.freeze.provider";
    private static final String METHOD_GET_CONFIG = "get_config";

    private static final long FIRST_DELAY_SECONDS = 0;
    private static final long POLL_SECONDS = 15;

    private static ScheduledExecutorService executor;

    private ConfigReader() {
    }

    /** Starts polling; safe to call more than once. */
    static synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "freeze-config");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(
                ConfigReader::refresh,
                FIRST_DELAY_SECONDS,
                POLL_SECONDS,
                TimeUnit.SECONDS);
    }

    /**
     * Reads the switches once and applies them.
     *
     * @return {@code true} when at least one switch was read
     */
    static boolean refresh() {
        try {
            Context context = AppContext.any();
            if (context == null) {
                return false;
            }
            Bundle bundle = context.getContentResolver().call(uri(), METHOD_GET_CONFIG, null, null);
            if (bundle == null) {
                return false;
            }
            Map<String, String> stored = new LinkedHashMap<>();
            for (String key : ModuleConfig.KEYS) {
                String value = bundle.getString(key);
                if (value != null) {
                    stored.put(key, value);
                }
            }
            if (stored.isEmpty()) {
                return false;
            }
            for (Map.Entry<String, String> entry : stored.entrySet()) {
                Config.apply(entry.getKey(), ModuleConfig.parse(entry.getValue(), true));
            }
            return true;
        } catch (Throwable throwable) {
            // Module app unreachable: keep the compile-time defaults.
            return false;
        }
    }

    private static Uri uri() {
        return new Uri.Builder().scheme("content").authority(AUTHORITY).build();
    }
}
