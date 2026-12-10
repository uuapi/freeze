package com.uuapi.freeze;

/**
 * The module's switches.
 *
 * <p>Each value starts at the compile-time default and can be overridden at runtime from the module
 * app (see {@link ConfigReader}). They are {@code volatile} because the hooked app may change them
 * from any thread once the user flips a switch.
 *
 * <p>Changing a switch only affects layers installed afterwards: hooks that are already in place
 * stay, but each layer checks its switch before doing any work, so flipping one takes effect on the
 * next event without a restart.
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
     * unknown version. Turn it off to keep the real versionName visible; update checks that compare
     * versionName strings against {@code PackageManager} will then no longer be blocked, but
     * comparisons against {@code BuildConfig.VERSION_NAME} are unaffected.
     */
    static volatile boolean REPORT_SPOOFED_VERSION_NAME = true;

    /** Clamp "a newer version exists" values found in JSON payloads (library getters). */
    static volatile boolean JSON_CLAMP = true;

    /**
     * Clamp version fields in the raw response text before the app's JSON library parses it.
     *
     * <p>This is what reaches {@code Gson.fromJson(json, Bean.class)} and friends, which bind fields
     * reflectively and never call a getter. Turn it off if an app verifies a checksum or signature
     * over the response body.
     */
    static volatile boolean RESPONSE_CLAMP = true;

    /**
     * Drop intents that jump to this app's own store page ({@code market://details?id=<self>}).
     * This is the only layer that covers forced updates which never compare versions at all.
     */
    static volatile boolean BLOCK_STORE_JUMPS = true;

    /**
     * Rewrite the app's own version in outgoing OkHttp requests so the server itself decides that
     * the client is up to date. Turn this off if an app signs its requests including the version.
     */
    static volatile boolean REQUEST_REWRITE = true;

    /**
     * Rewrite the app's own version inside JSON request bodies, the counterpart of
     * {@link #RESPONSE_CLAMP}. Only a value that is exactly the installed version is raised, so an
     * API revision such as {@code {"version":2}} keeps its meaning.
     */
    static volatile boolean REQUEST_BODY_REWRITE = true;

    /**
     * Dismiss a forced update dialog that no other layer could prevent.
     *
     * <p>Every other switch makes the app <em>believe</em> it is up to date; this one handles the
     * case where the verdict comes from the server and there is nothing to rewrite. Only dialogs
     * with no escape button are dismissed - see {@link UpdateCopy} - so a dialog the user can
     * already close is left alone.
     */
    static volatile boolean BLOCK_UPDATE_DIALOGS = true;

    private Config() {
    }

    /**
     * Applies one switch.
     *
     * @return {@code true} when the key was recognised and the value changed
     */
    static boolean apply(String key, boolean value) {
        switch (key) {
            case ModuleConfig.REQUEST_REWRITE:
                REQUEST_REWRITE = value;
                return true;
            case ModuleConfig.REQUEST_BODY_REWRITE:
                REQUEST_BODY_REWRITE = value;
                return true;
            case ModuleConfig.RESPONSE_CLAMP:
                RESPONSE_CLAMP = value;
                return true;
            case ModuleConfig.JSON_CLAMP:
                JSON_CLAMP = value;
                return true;
            case ModuleConfig.BLOCK_STORE_JUMPS:
                BLOCK_STORE_JUMPS = value;
                return true;
            case ModuleConfig.BLOCK_UPDATE_DIALOGS:
                BLOCK_UPDATE_DIALOGS = value;
                return true;
            case ModuleConfig.REPORT_SPOOFED_VERSION_NAME:
                REPORT_SPOOFED_VERSION_NAME = value;
                return true;
            default:
                return false;
        }
    }

    static boolean valueOf(String key) {
        switch (key) {
            case ModuleConfig.REQUEST_REWRITE:
                return REQUEST_REWRITE;
            case ModuleConfig.REQUEST_BODY_REWRITE:
                return REQUEST_BODY_REWRITE;
            case ModuleConfig.RESPONSE_CLAMP:
                return RESPONSE_CLAMP;
            case ModuleConfig.JSON_CLAMP:
                return JSON_CLAMP;
            case ModuleConfig.BLOCK_STORE_JUMPS:
                return BLOCK_STORE_JUMPS;
            case ModuleConfig.BLOCK_UPDATE_DIALOGS:
                return BLOCK_UPDATE_DIALOGS;
            case ModuleConfig.REPORT_SPOOFED_VERSION_NAME:
                return REPORT_SPOOFED_VERSION_NAME;
            default:
                return false;
        }
    }
}
