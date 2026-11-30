package com.uuapi.freeze;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Field-name heuristics and version comparisons used by the JSON clamp.
 *
 * <p>Only keys that unambiguously name a version are considered, and a value is only ever replaced
 * when it claims to be <em>newer</em> than the installed build, so unrelated data is left alone.
 */
final class VersionRules {

    /** Keys whose numeric value is a version code. */
    private static final Set<String> CODE_KEYS = new HashSet<>(Arrays.asList(
            "versioncode",
            "latestversioncode",
            "newversioncode",
            "newestversioncode",
            "updateversioncode",
            "serverversioncode",
            "upgradeversioncode",
            "currentversioncode",
            "buildversioncode",
            "versionnumber",
            "latestversionnumber",
            "newversionnumber",
            "version"));

    /** Keys whose string value is a version name such as "1.2.3". */
    private static final Set<String> NAME_KEYS = new HashSet<>(Arrays.asList(
            "versionname",
            "latestversionname",
            "newversionname",
            "newestversionname",
            "updateversionname",
            "serverversionname",
            "upgradeversionname",
            "version",
            "latestversion",
            "newversion",
            "newestversion",
            "updateversion",
            "serverversion",
            "upgradeversion"));

    /** Request header / query parameter names that carry the client's own version. */
    private static final Set<String> REQUEST_KEYS = new HashSet<>(Arrays.asList(
            "version",
            "ver",
            "versioncode",
            "versionname",
            "appversion",
            "appversioncode",
            "appversionname",
            "clientversion",
            "clientversioncode",
            "clientversionname",
            "apkversion",
            "apkversioncode",
            "buildversion",
            "buildnumber",
            "xversion",
            "xappversion",
            "xclientversion"));

    private VersionRules() {
    }

    /** "latest_versionCode" / "latest-version-code" / "latestVersionCode" all map to the same key. */
    static String normalize(String key) {
        StringBuilder builder = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '_' || c == '-' || c == ' ' || c == '.' || c == ':') {
                continue;
            }
            builder.append(Character.toLowerCase(c));
        }
        return builder.toString();
    }

    static boolean isCodeKey(String key) {
        return CODE_KEYS.contains(normalize(key));
    }

    static boolean isNameKey(String key) {
        return NAME_KEYS.contains(normalize(key));
    }

    static boolean isRequestKey(String key) {
        return REQUEST_KEYS.contains(normalize(key));
    }

    /** True when {@code candidate} looks like a version code that is newer than the installed one. */
    static boolean isNewerCode(long candidate, int installed) {
        if (installed <= 0 || candidate <= installed) {
            return false;
        }
        return candidate <= Integer.MAX_VALUE;
    }

    /**
     * Returns the installed version name when {@code candidate} is a dotted version that compares
     * newer than it, otherwise {@code null} so the caller keeps the original value.
     */
    static String newerName(String candidate, String installed) {
        if (installed == null || installed.isEmpty() || candidate == null || candidate.isEmpty()) {
            return null;
        }
        int[] candidateParts = parse(candidate);
        int[] installedParts = parse(installed);
        if (candidateParts == null || installedParts == null) {
            return null;
        }
        return compare(candidateParts, installedParts) > 0 ? installed : null;
    }

    /**
     * Splits a version string into its leading numeric components, e.g. "v1.2.3-beta" becomes
     * [1, 2, 3]. Returns {@code null} when the text does not look like a dotted version at all.
     */
    private static int[] parse(String value) {
        String text = value.trim();
        if (!text.isEmpty() && (text.charAt(0) == 'v' || text.charAt(0) == 'V')) {
            text = text.substring(1);
        }
        String[] parts = text.split("[._\\-+ ]");
        int[] numbers = new int[parts.length];
        int count = 0;
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            int digits = 0;
            while (digits < part.length() && Character.isDigit(part.charAt(digits))) {
                digits++;
            }
            if (digits == 0) {
                // suffix such as "beta" - ignore it
                continue;
            }
            try {
                numbers[count++] = Integer.parseInt(part.substring(0, Math.min(digits, 9)));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (count < 2) {
            return null;
        }
        return Arrays.copyOf(numbers, count);
    }

    private static int compare(int[] left, int[] right) {
        int length = Math.max(left.length, right.length);
        for (int i = 0; i < length; i++) {
            int a = i < left.length ? left[i] : 0;
            int b = i < right.length ? right[i] : 0;
            if (a != b) {
                return a < b ? -1 : 1;
            }
        }
        return 0;
    }
}
