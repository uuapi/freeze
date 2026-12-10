package com.uuapi.freeze;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The per-process state of every interception layer: installed, skipped, failed, switched off - and
 * how many times it actually fired.
 *
 * <p>This is what turns the README's troubleshooting table into something the app can display. Until
 * now the only way to answer "why is this app still asking me to update?" was to read logcat and
 * match the lines against a table; the same information is now collected as structured state,
 * forwarded to the module app in one compact string (see {@link StatusReporter}) and rendered above
 * each package's event list.
 *
 * <p>Deliberately free of Android types: the encoding/decoding and the counting are unit tested, and
 * a {@link Listener} lets the Android side decide how to ship the value without this class knowing
 * anything about binders.
 */
final class LayerStatus {

    /** OkHttp / URL request parameter rewriting. */
    static final String REQUEST = "request";

    /** JSON request body rewriting. */
    static final String BODY = "body";

    /** PackageManager version spoofing. */
    static final String PM = "pm";

    /** JSON library getter clamping. */
    static final String JSON = "json";

    /** OkHttp response text clamping. */
    static final String RESPONSE = "response";

    /** HttpURLConnection headers and response body. */
    static final String HTTP = "http";

    /** Forced store-jump blocking. */
    static final String JUMP = "jump";

    /** Forced update dialog dismissal. */
    static final String DIALOG = "dialog";

    /** Every layer, in the order a user should read them. */
    static final String[] KEYS = {REQUEST, BODY, PM, JSON, RESPONSE, HTTP, JUMP, DIALOG};

    static final String READY = "ready";
    static final String SKIPPED = "skipped";
    static final String FAILED = "failed";
    static final String OFF = "off";

    /** Notified whenever a layer changes state, or first reports a hit. */
    interface Listener {
        void onStatusChanged(String encoded);
    }

    private static final Map<String, String> STATES = new ConcurrentHashMap<>();
    private static final Map<String, AtomicInteger> HITS = new ConcurrentHashMap<>();

    private static volatile Listener listener;

    private LayerStatus() {
    }

    static void listen(Listener value) {
        listener = value;
    }

    /** Clears all state; used by the tests so each one starts from a known point. */
    static void reset() {
        STATES.clear();
        HITS.clear();
        listener = null;
    }

    // ------------------------------------------------------------------ recording

    static void ready(String layer) {
        set(layer, READY);
    }

    static void skipped(String layer) {
        set(layer, SKIPPED);
    }

    static void failed(String layer) {
        set(layer, FAILED);
    }

    /** The layer was not installed because its switch is off. */
    static void off(String layer) {
        set(layer, OFF);
    }

    /**
     * Counts one actual interception. Only the first hit per layer is published, so a chatty app
     * cannot turn this into a per-request binder call.
     */
    static void hit(String layer) {
        if (!isKnown(layer)) {
            return;
        }
        AtomicInteger counter = HITS.computeIfAbsent(layer, key -> new AtomicInteger());
        if (counter.incrementAndGet() == 1) {
            publish();
        }
    }

    private static void set(String layer, String state) {
        if (!isKnown(layer)) {
            return;
        }
        String previous = STATES.put(layer, state);
        if (!state.equals(previous)) {
            publish();
        }
    }

    private static boolean isKnown(String layer) {
        for (String known : KEYS) {
            if (known.equals(layer)) {
                return true;
            }
        }
        return false;
    }

    private static void publish() {
        Listener target = listener;
        if (target == null) {
            return;
        }
        try {
            target.onStatusChanged(encode());
        } catch (Throwable ignored) {
            // A failed status report must never affect the hooked app.
        }
    }

    // ------------------------------------------------------------------ encoding

    /** {@code request=ready:12,body=skipped:0,...} - short enough for a provider extra. */
    static String encode() {
        StringBuilder builder = new StringBuilder();
        for (String key : KEYS) {
            if (builder.length() > 0) {
                builder.append(',');
            }
            String state = STATES.get(key);
            builder.append(key).append('=')
                    .append(state == null ? "unknown" : state)
                    .append(':').append(hitsOf(key));
        }
        return builder.toString();
    }

    private static int hitsOf(String layer) {
        AtomicInteger counter = HITS.get(layer);
        return counter == null ? 0 : counter.get();
    }

    /** Decodes {@link #encode()} output; a damaged value simply yields no states. */
    static Map<String, String> decodeStates(String encoded) {
        Map<String, String> states = new LinkedHashMap<>();
        if (encoded == null || encoded.isEmpty()) {
            return states;
        }
        for (String part : encoded.split(",")) {
            int equals = part.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            String key = part.substring(0, equals).trim();
            String value = part.substring(equals + 1).trim();
            int colon = value.indexOf(':');
            states.put(key, colon < 0 ? value : value.substring(0, colon));
        }
        return states;
    }

    static int totalLayers() {
        return KEYS.length;
    }

    /** How many layers are installed and usable; {@code off}/{@code failed}/{@code skipped} count no. */
    static int readyCount(String encoded) {
        int count = 0;
        for (String state : decodeStates(encoded).values()) {
            if (READY.equals(state)) {
                count++;
            }
        }
        return count;
    }

    /** Total interceptions reported so far, across all layers. */
    static int hitCount(String encoded) {
        int total = 0;
        if (encoded == null || encoded.isEmpty()) {
            return 0;
        }
        for (String part : encoded.split(",")) {
            int colon = part.lastIndexOf(':');
            if (colon < 0 || colon == part.length() - 1) {
                continue;
            }
            try {
                total += Integer.parseInt(part.substring(colon + 1).trim());
            } catch (NumberFormatException ignored) {
                // keep the rest
            }
        }
        return total;
    }

    /**
     * Layers that are not doing anything, in display order: skipped, failed, switched off or never
     * reported. Empty means every layer is installed.
     */
    static List<String> missing(String encoded) {
        Map<String, String> states = decodeStates(encoded);
        List<String> missing = new ArrayList<>();
        for (String key : KEYS) {
            if (!READY.equals(states.get(key))) {
                missing.add(key);
            }
        }
        return missing;
    }
}
