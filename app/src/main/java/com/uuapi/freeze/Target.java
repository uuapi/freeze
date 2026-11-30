package com.uuapi.freeze;

/**
 * State of the hooked package: its real installed version (observed from the first unmodified
 * {@code PackageInfo}) and the version that is reported to the app instead.
 */
final class Target {

    final String packageName;

    private volatile int versionCode = -1;
    private volatile String versionName;

    Target(String packageName) {
        this.packageName = packageName;
    }

    int versionCode() {
        return versionCode;
    }

    String versionName() {
        return versionName;
    }

    boolean versionKnown() {
        return versionCode > 0;
    }

    /**
     * Records the real installed version the first time the app asks the system for its own
     * {@code PackageInfo}. Called before the result is rewritten, so the values are genuine.
     */
    void observe(int code, String name) {
        if (versionCode <= 0 && code > 0) {
            versionCode = code;
        }
        if (versionName == null && name != null && !name.isEmpty()) {
            versionName = name;
        }
    }

    /**
     * The versionCode reported to the app. Apps built with date based version codes already use
     * values above {@link Config#SPOOF_VERSION_CODE}, so those get the largest possible value.
     */
    int spoofedVersionCode() {
        if (versionCode > Config.SPOOF_VERSION_CODE) {
            return Integer.MAX_VALUE;
        }
        return Config.SPOOF_VERSION_CODE;
    }
}
