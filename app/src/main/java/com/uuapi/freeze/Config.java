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

    /**
     * Report {@link #SPOOF_VERSION_NAME} instead of the real versionName.
     *
     * <p>The spoofed versionCode alone already defeats every "is the server's version newer?"
     * comparison, so this mainly changes what the user sees: the app's own about / settings screen
     * will show 999.999.999, and apps that upload their versionName to a backend will report an
     * unknown version. Set this to {@code false} to keep the real versionName visible; update
     * checks that compare versionName strings against {@code PackageManager} will then no longer
     * be blocked, but comparisons against {@code BuildConfig.VERSION_NAME} are unaffected.
     */
    static final boolean REPORT_SPOOFED_VERSION_NAME = true;

    /** Clamp "a newer version exists" values found in JSON payloads. */
    static final boolean JSON_CLAMP = true;

    /**
     * Clamp version fields in the raw response text before the app's JSON library parses it.
     *
     * <p>This is what reaches {@code Gson.fromJson(json, Bean.class)} and friends, which bind fields
     * reflectively and never call a getter. Turn it off if an app verifies a checksum or signature
     * over the response body.
     */
    static final boolean RESPONSE_CLAMP = true;

    /**
     * Drop intents that jump to this app's own store page ({@code market://details?id=<self>}).
     * This is the only layer that covers forced updates which never compare versions at all.
     */
    static final boolean BLOCK_STORE_JUMPS = true;

    /**
     * Rewrite the app's own version in outgoing OkHttp requests so the server itself decides that
     * the client is up to date. Turn this off if an app signs its requests including the version.
     */
    static final boolean REQUEST_REWRITE = true;

    private Config() {
    }
}
