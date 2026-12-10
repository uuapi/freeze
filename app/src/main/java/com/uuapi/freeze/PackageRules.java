package com.uuapi.freeze;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Extra version keys declared for the package this process is hooked into.
 *
 * <p>{@link VersionRules} guesses which keys carry a version by name. The guesswork is deliberately
 * narrow - it misses keys like {@code upgrade_code} or {@code pkgVer} - and widening the built-in
 * lists would make false positives more likely for every app. A per-package rule is the way out:
 * the user says "for this package, these keys are versions", and the conservative value rule (only a
 * value that equals the installed build is raised, only a newer one is lowered) still applies.
 *
 * <p>The text format is one line per package, so the whole rule set can live in a single string:
 *
 * <pre>
 * # comments and blank lines are ignored
 * com.example.app = upgradeCode, latest_ver, pkgVersion
 * com.other.app   = buildNo
 * </pre>
 *
 * <p>Keys are matched after {@link VersionRules#normalize}, so {@code upgradeCode},
 * {@code upgrade_code} and {@code UPGRADE-CODE} are the same rule.
 *
 * <p>One process serves one package, so the active set is static; {@link #apply} replaces it.
 */
final class PackageRules {

    /** Normalised extra keys for the hooked package. */
    private static final Set<String> EXTRA = ConcurrentHashMap.newKeySet();

    private static volatile String owner;

    private PackageRules() {
    }

    /** Clears the active rules; used when a process starts and by the tests. */
    static void reset() {
        EXTRA.clear();
        owner = null;
    }

    /**
     * Replaces the active rules with the lines that belong to {@code packageName}.
     *
     * @param blob        the whole rule text (may be {@code null})
     * @param packageName the package this process is hooked into
     */
    static void apply(String blob, String packageName) {
        reset();
        if (blob == null || blob.isEmpty() || packageName == null || packageName.isEmpty()) {
            return;
        }
        for (String rawLine : blob.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int equals = line.indexOf('=');
            if (equals <= 0) {
                // Not a rule line; ignoring it is better than failing the whole set.
                continue;
            }
            if (!packageName.equals(line.substring(0, equals).trim())) {
                continue;
            }
            owner = packageName;
            for (String key : line.substring(equals + 1).split(",")) {
                String normalized = VersionRules.normalize(key.trim());
                if (!normalized.isEmpty()) {
                    EXTRA.add(normalized);
                }
            }
        }
    }

    /**
     * @param key a raw key / header name / form field name; {@code null} is never a match
     */
    static boolean isExtraKey(String key) {
        if (key == null || EXTRA.isEmpty()) {
            return false;
        }
        return EXTRA.contains(VersionRules.normalize(key));
    }

    /** How many keys the active package declares. */
    static int size() {
        return EXTRA.size();
    }

    /** The active keys, for the startup log; empty when no rule applies. */
    static String describe() {
        return String.join(", ", new TreeSet<>(Collections.unmodifiableSet(EXTRA)));
    }
}
