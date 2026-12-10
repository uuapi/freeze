package com.uuapi.freeze;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The module's runtime switches, as pure key/value logic.
 *
 * <p>Kept separate from {@link Config} so the parsing, the defaults and the round-trip between the
 * app (which writes the switches) and the hooked process (which reads them) can be unit tested
 * without Android. {@link Config} holds the live values; this class only knows how to name and
 * decode them.
 *
 * <p>A switch is only ever changed by an explicit, well-formed value: anything unreadable keeps the
 * compile-time default, because a corrupted setting must never silently disable a layer.
 */
final class ModuleConfig {

    static final String REQUEST_REWRITE = "request_rewrite";
    static final String REQUEST_BODY_REWRITE = "request_body_rewrite";
    static final String JSON_CLAMP = "json_clamp";
    static final String RESPONSE_CLAMP = "response_clamp";
    static final String BLOCK_STORE_JUMPS = "block_store_jumps";
    static final String BLOCK_UPDATE_DIALOGS = "block_update_dialogs";
    static final String REPORT_SPOOFED_VERSION_NAME = "report_spoofed_version_name";

    /**
     * The per-package rule text (see {@link PackageRules}). Stored next to the switches and served
     * over the same channel, but it is not a boolean switch, so it is not part of {@link #KEYS}.
     */
    static final String RULES_KEY = "version_rules";

    /** Every switch, in the order the UI shows them. */
    static final String[] KEYS = {
            REQUEST_REWRITE,
            REQUEST_BODY_REWRITE,
            RESPONSE_CLAMP,
            JSON_CLAMP,
            BLOCK_STORE_JUMPS,
            BLOCK_UPDATE_DIALOGS,
            REPORT_SPOOFED_VERSION_NAME,
    };

    private ModuleConfig() {
    }

    static boolean isKnown(String key) {
        for (String known : KEYS) {
            if (known.equals(key)) {
                return true;
            }
        }
        return false;
    }

    /** The value used when nothing has been stored, matching {@link Config}'s field initialisers. */
    static boolean defaultOf(String key) {
        return true;
    }

    /**
     * @return the decoded value, or {@code fallback} when the text is not a recognised boolean
     */
    static boolean parse(String value, boolean fallback) {
        if (value == null) {
            return fallback;
        }
        String text = value.trim();
        if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
            return false;
        }
        return fallback;
    }

    static String format(boolean value) {
        return value ? "true" : "false";
    }

    /**
     * Builds the switch map from stored values, filling in defaults for anything missing or invalid.
     */
    static Map<String, String> resolve(Map<String, String> stored) {
        Map<String, String> resolved = new LinkedHashMap<>();
        for (String key : KEYS) {
            String value = stored == null ? null : stored.get(key);
            resolved.put(key, format(parse(value, defaultOf(key))));
        }
        return resolved;
    }
}
