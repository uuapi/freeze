package com.uuapi.freeze;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Receives status events from the processes the module is hooked into, and serves the module's
 * runtime switches back to them.
 *
 * <p>Two channels share this entry point: the event log ({@code log}) and the compact state of every
 * interception layer ({@code layers}, see {@link LayerStatus#encode()}). The layer state is stored
 * under its own {@link #LAYERS_PREFIX} key so the status list can show "5/8 layers ready" above the
 * events without mixing the two encodings.
 *
 * <p>Only {@code call(...)} is implemented; {@code query}/{@code insert}/{@code update}/
 * {@code delete} are not, because the data is a small key/value store, not a database.
 *
 * <p>The provider is exported (a hooked app has to be able to reach it) but does not trust the
 * payload: an entry is only stored when the package it claims to be matches the actual calling
 * package, so one app cannot write entries under another app's name. Entries are capped per package
 * and messages are truncated, so the store cannot grow without bound.
 *
 * <p>Switches are readable by any caller. They contain no private data and the hooked processes need
 * them; nothing here can be used to change another app's behaviour.
 */
public class FreezeProvider extends ContentProvider {

    /** Authority used by {@code StatusReporter} and {@code ConfigReader}; keep both in sync. */
    static final String AUTHORITY = "com.uuapi.freeze.provider";

    /** Preferences file shared by the provider (writes) and the UI (reads). */
    static final String PREFERENCES = "freeze_status";

    /** Preferences file holding the runtime switches, written by the UI. */
    static final String SWITCHES = "freeze_switches";

    /** Prefix of the entries that hold a package's layer state instead of its event log. */
    static final String LAYERS_PREFIX = "layers:";

    private static final String METHOD_LOG = "log";
    private static final String METHOD_LAYERS = "layers";
    private static final String METHOD_GET_CONFIG = "get_config";
    private static final String EXTRA_PACKAGE = "package";
    private static final String EXTRA_MESSAGE = "message";
    private static final String EXTRA_LAYERS = "layers";

    private static final int MAX_MESSAGE_CHARS = 300;
    private static final int MAX_LAYERS_CHARS = 600;
    private static final int MAX_ENTRIES_PER_PACKAGE = 20;
    private static final int MAX_PACKAGES = 32;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (METHOD_GET_CONFIG.equals(method)) {
            return config();
        }
        if (extras == null) {
            return null;
        }
        String packageName = extras.getString(EXTRA_PACKAGE);
        if (packageName == null || !packageName.equals(callingPackage())) {
            // The caller may only write entries under its own name. Logged directly: going through
            // Logs would call back into this provider.
            Log.w(Config.TAG, "rejected status entry: claimed " + packageName
                    + " but caller is " + callingPackage());
            return null;
        }
        if (METHOD_LOG.equals(method)) {
            String message = extras.getString(EXTRA_MESSAGE);
            if (message == null || message.isEmpty()) {
                return null;
            }
            record(packageName, truncate(message, MAX_MESSAGE_CHARS));
            return ok();
        }
        if (METHOD_LAYERS.equals(method)) {
            String layers = extras.getString(EXTRA_LAYERS);
            if (layers == null || layers.isEmpty()) {
                return null;
            }
            recordLayers(packageName, truncate(layers, MAX_LAYERS_CHARS));
            return ok();
        }
        return null;
    }

    private static Bundle ok() {
        Bundle result = new Bundle();
        result.putBoolean("ok", true);
        return result;
    }

    private static String truncate(String text, int limit) {
        return text.length() > limit ? text.substring(0, limit) : text;
    }

    private Bundle config() {
        Context context = getContext();
        Bundle bundle = new Bundle();
        Map<String, String> stored = new LinkedHashMap<>();
        if (context != null) {
            SharedPreferences preferences =
                    context.getSharedPreferences(SWITCHES, Context.MODE_PRIVATE);
            for (String key : ModuleConfig.KEYS) {
                String value = preferences.getString(key, null);
                if (value != null) {
                    stored.put(key, value);
                }
            }
        }
        for (Map.Entry<String, String> entry : ModuleConfig.resolve(stored).entrySet()) {
            bundle.putString(entry.getKey(), entry.getValue());
        }
        // The rule text is passed through as it is; a missing value means no rules for anyone.
        String rules = context == null
                ? null
                : context.getSharedPreferences(SWITCHES, Context.MODE_PRIVATE)
                        .getString(ModuleConfig.RULES_KEY, null);
        if (rules != null) {
            bundle.putString(ModuleConfig.RULES_KEY, rules);
        }
        return bundle;
    }

    private String callingPackage() {
        try {
            return getCallingPackage();
        } catch (Throwable throwable) {
            return null;
        }
    }

    private synchronized void record(String packageName, String message) {
        Context context = getContext();
        if (context == null) {
            return;
        }
        SharedPreferences preferences =
                context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        String stored = StatusLog.append(
                preferences.getString(packageName, ""),
                System.currentTimeMillis(),
                message,
                MAX_ENTRIES_PER_PACKAGE);
        SharedPreferences.Editor editor = preferences.edit();
        editor.putString(packageName, stored);
        if (packageCount(preferences) >= MAX_PACKAGES) {
            pruneOldest(preferences, packageName);
        }
        editor.apply();
    }

    /** Stores the layer state next to the event log, under its own key. */
    private synchronized void recordLayers(String packageName, String encoded) {
        Context context = getContext();
        if (context == null) {
            return;
        }
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit()
                .putString(LAYERS_PREFIX + packageName, encoded)
                .apply();
    }

    /** Packages are counted without their layer-state keys, so one package is still one package. */
    private static int packageCount(SharedPreferences preferences) {
        int count = 0;
        for (String key : preferences.getAll().keySet()) {
            if (!key.startsWith(LAYERS_PREFIX)) {
                count++;
            }
        }
        return count;
    }

    /** Drops the least recently written package once the store is full. */
    private void pruneOldest(SharedPreferences preferences, String keep) {
        String victim = null;
        long victimTime = Long.MAX_VALUE;
        for (String key : preferences.getAll().keySet()) {
            if (key.equals(keep) || key.startsWith(LAYERS_PREFIX)) {
                continue;
            }
            long last = StatusLog.lastTimestamp(preferences.getString(key, ""));
            if (last < victimTime) {
                victimTime = last;
                victim = key;
            }
        }
        if (victim != null) {
            preferences.edit()
                    .remove(victim)
                    .remove(LAYERS_PREFIX + victim)
                    .apply();
        }
    }

    // ------------------------------------------------------------------ unused

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
