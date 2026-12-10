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

    private static final String USER_AGENT = "useragent";

    /**
     * The full header rule: an exact version value first (cheap), then the embedded form used by
     * {@code User-Agent}.
     *
     * @return the replacement value, or {@code null} when the header must stay untouched
     */
    static String rewriteHeader(
            String name,
            String value,
            String installedName,
            int installedCode,
            String spoofName,
            String spoofCode) {
        String exact = rewriteRequest(name, value, installedName, installedCode, spoofName, spoofCode);
        if (exact != null) {
            return exact;
        }
        return rewriteUserAgent(name, value, installedName, installedCode, spoofName, spoofCode);
    }

    /**
     * Rewrites the version inside a {@code User-Agent} header.
     *
     * <p>A user agent embeds the version rather than being it - {@code MyApp/1.2.0 (Linux; Android
     * 14)} - so the exact-match rule of {@link #rewriteRequest} can never fire. Only a
     * slash-delimited token that is followed by a delimiter is replaced, which keeps the change
     * inside the product-version slot and leaves everything else alone.
     *
     * @return the replacement value, or {@code null} when nothing had to change
     */
    static String rewriteUserAgent(
            String name,
            String value,
            String installedName,
            int installedCode,
            String spoofName,
            String spoofCode) {
        if (name == null || value == null || value.isEmpty()) {
            return null;
        }
        if (!USER_AGENT.equals(VersionRules.normalize(name))) {
            return null;
        }
        String result = value;
        if (installedName != null && !installedName.isEmpty()) {
            result = replaceToken(result, '/' + installedName, '/' + spoofName);
        }
        if (installedCode > 0) {
            result = replaceToken(result, "/" + installedCode, "/" + spoofCode);
        }
        return result.equals(value) ? null : result;
    }

    /**
     * Replaces {@code token} only where it is followed by a delimiter or the end of the string, so
     * {@code /1.2.0-beta} is not turned into {@code /999.999.999-beta}.
     */
    private static String replaceToken(String value, String token, String replacement) {
        int index = value.indexOf(token);
        if (index < 0) {
            return value;
        }
        StringBuilder builder = new StringBuilder(value.length() + 16);
        int cursor = 0;
        while (index >= 0) {
            int end = index + token.length();
            boolean bounded = end >= value.length() || isDelimiter(value.charAt(end));
            builder.append(value, cursor, index);
            builder.append(bounded ? replacement : token);
            cursor = end;
            index = value.indexOf(token, end);
        }
        builder.append(value, cursor, value.length());
        return builder.toString();
    }

    private static boolean isDelimiter(char c) {
        return c == ' ' || c == ';' || c == ')' || c == '(' || c == ',' || c == '\t';
    }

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

    // ------------------------------------------------------------------ webview layer

    /**
     * Rewrites version parameters inside a URL's query string, which is how a WebView-based update
     * page usually receives the client version ({@code https://host/update?version=1.2.0&lang=zh}).
     *
     * <p>Only the query is touched and only pairs whose name looks like a version and whose value is
     * exactly the installed version; the scheme, host, path and fragment are copied byte for byte, so
     * a signed or otherwise parameterised URL keeps every other part intact.
     *
     * @return the rewritten URL, or {@code null} when nothing had to change
     */
    static String rewriteUrlQuery(
            String url,
            String installedName,
            int installedCode,
            String spoofName,
            String spoofCode) {
        if (url == null) {
            return null;
        }
        int question = url.indexOf('?');
        if (question < 0 || question == url.length() - 1) {
            return null;
        }
        int hash = url.indexOf('#', question);
        String query = hash < 0
                ? url.substring(question + 1)
                : url.substring(question + 1, hash);
        String fragment = hash < 0 ? "" : url.substring(hash);

        StringBuilder rebuilt = new StringBuilder(query.length() + 24);
        boolean changed = false;
        int start = 0;
        while (start <= query.length()) {
            int end = query.indexOf('&', start);
            if (end < 0) {
                end = query.length();
            }
            String pair = query.substring(start, end);
            int equals = pair.indexOf('=');
            String replacement = null;
            if (equals > 0 && equals < pair.length() - 1) {
                replacement = rewriteRequest(
                        pair.substring(0, equals),
                        pair.substring(equals + 1),
                        installedName,
                        installedCode,
                        spoofName,
                        spoofCode);
            }
            if (rebuilt.length() > 0) {
                rebuilt.append('&');
            }
            if (replacement == null) {
                rebuilt.append(pair);
            } else {
                rebuilt.append(pair, 0, equals + 1).append(replacement);
                changed = true;
            }
            start = end + 1;
        }
        if (!changed) {
            return null;
        }
        return url.substring(0, question + 1) + rebuilt + fragment;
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
            if (mentionsHost(lower, host)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the URL authority is exactly {@code host}: followed by a path, a query, a fragment
     * or nothing at all.
     *
     * <p>Requiring a trailing {@code /} used to miss {@code https://play.google.com?id=<package>},
     * and a bare {@code contains()} would accept {@code play.google.com.evil.example}; neither is
     * acceptable when the other side is an update flow.
     */
    private static boolean mentionsHost(String lower, String host) {
        String needle = "//" + host;
        int index = lower.indexOf(needle);
        while (index >= 0) {
            int end = index + needle.length();
            if (end >= lower.length()) {
                return true;
            }
            char next = lower.charAt(end);
            if (next == '/' || next == '?' || next == '#') {
                return true;
            }
            index = lower.indexOf(needle, index + 1);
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
