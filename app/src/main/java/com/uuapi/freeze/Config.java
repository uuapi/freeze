package com.uuapi.freeze;

/**
 * Compile-time knobs for the module.
 */
final class Config {

    static final String TAG = "Freeze";

    /** versionCode reported to the scoped app for its own package. */
    static final int SPOOF_VERSION_CODE = 999_999_999;

    /** versionName reported to the scoped app for its own package. */
    static final String SPOOF_VERSION_NAME = "999.999.999";

    /** Clamp "a newer version exists" values found in JSON payloads. */
    static final boolean JSON_CLAMP = true;

    private Config() {
    }
}
