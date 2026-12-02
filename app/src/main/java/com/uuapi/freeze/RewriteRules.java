package com.uuapi.freeze;

import java.util.Locale;

/**
 * Pure decision rules shared by the hook layers.
 *
 * <p>Everything here is a static function over plain values (no Android types, no
 * {@code XposedInterface}), so the exact behaviour can be unit tested on the JVM - see
 * {@code RewriteRulesTest}.
 */
final class RewriteRules {

    private RewriteRules() {
    }

    // ------------------------------------------------------------------ request layer

    /**
     * Decides whether a request header / query parameter should be rewritten.
     *
     * <p>Only a value that is literally the installed version is replaced. That conservative rule
     * is what keeps {@code ?version=2} (an API revision) untouched.
     *
     * @return the replacement value, or {@code null} when the parameter must stay as it is
     */
    static String rewriteRequest(
            String name,
            String value,
            String installedName,
            int installedCode,
            String spoofName,
            String spoofCode) {
        if (name == null || value == null || value.isEmpty()) {
            return null;
        }
        if (!VersionRules.isRequestKey(name)) {
            return null;
        }
        if (installedCode <= 0) {
            // The real version is not known yet; rewriting would guess.
            return null;
        }
        if (value.equals(String.valueOf(installedCode))) {
            return spoofCode;
        }
        if (installedName == null || installedName.isEmpty()) {
            return null;
        }
        if (value.equals(installedName)) {
            return spoofName;
        }
        if (value.length() == installedName.length() + 1
                && (value.charAt(0) == 'v' || value.charAt(0) == 'V')
                && value.substring(1).equals(installedName)) {
            // Keep the caller's own prefix case: "V1.2.0" must become "V999.999.999".
            return value.charAt(0) + spoofName;
        }
        return null;
    }

    // ------------------------------------------------------------------ jump layer

    private static final String ACTION_VIEW = "android.intent.action.VIEW";

    /** Hosts of the store "detail page" that a forced update usually jumps to. */
    private static final String[] STORE_HOSTS = {
            "play.google.com",
            "apps.apple.com",
    };

    /**
     * Decides whether an intent is a jump to <em>this app's own</em> store page.
     *
     * <p>Forced updates frequently ignore the version check entirely and simply launch
     * {@code market://details?id=<own package>}. Blocking only that exact target keeps the rule
     * harmless: links to other apps, other schemes and the app's own deep links pass through.
     *
     * @param action intent action, may be {@code null}
     * @param data   intent data URI as a string, may be {@code null}
     */
    static boolean isOwnStoreJump(String action, String data, String packageName) {
        if (data == null || packageName == null || packageName.isEmpty()) {
            return false;
        }
        if (action != null && !ACTION_VIEW.equals(action)) {
            return false;
        }
        String query = queryOf(data);
        if (query == null) {
            return false;
        }
        if (!packageName.equals(queryParameter(query, "id"))) {
            return false;
        }
        return isStoreScheme(data) || isStoreHost(data);
    }

    /** {@code market://details?x=1} - the {@code ?} is missing, so split manually. */
    private static String queryOf(String data) {
        int schemeEnd = data.indexOf(':');
        if (schemeEnd <= 0) {
            return null;
        }
        int question = data.indexOf('?');
        if (question < 0 || question == data.length() - 1) {
            return null;
        }
        return data.substring(question + 1);
    }

    private static boolean isStoreScheme(String data) {
        String lower = data.toLowerCase(Locale.ROOT);
        return lower.startsWith("market://") || lower.startsWith("samsungapps://");
    }

    private static boolean isStoreHost(String data) {
        String lower = data.toLowerCase(Locale.ROOT);
        for (String host : STORE_HOSTS) {
            if (lower.contains("//" + host + "/")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads one query parameter without allocating a parser. {@code id=com.a.b&x=1} yields
     * {@code com.a.b}; a missing parameter yields {@code null}.
     */
    private static String queryParameter(String query, String key) {
        String prefix = key + '=';
        int start = 0;
        while (start <= query.length()) {
            int end = query.indexOf('&', start);
            if (end < 0) {
                end = query.length();
            }
            String pair = query.substring(start, end);
            if (pair.startsWith(prefix)) {
                return pair.substring(prefix.length());
            }
            start = end + 1;
        }
        return null;
    }
}
