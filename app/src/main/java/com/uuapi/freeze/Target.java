package com.uuapi.freeze;

/**
 * State of the hooked package: the class loader that owns its code, its real installed version
 * (observed from the first unmodified {@code PackageInfo}) and the version that is reported to the
 * app instead.
 */
final class Target {

    final String packageName;

    /** Loader of the hooked package; every target class must be resolved through it. */
    final ClassLoader classLoader;

    private volatile int versionCode = -1;
    private volatile String versionName;

    Target(String packageName, ClassLoader classLoader) {
        this.packageName = packageName;
        this.classLoader = classLoader;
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
     * Records the real installed version the first time it is observed - either by
     * {@link VersionProbe} before any hook is installed, or from the first unmodified
     * {@code PackageInfo} the app asks for. Later observations never overwrite it, so a value that
     * already went through {@link PackageManagerHook} cannot poison the record.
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
