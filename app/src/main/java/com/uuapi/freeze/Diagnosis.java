package com.uuapi.freeze;

import java.util.Map;

/**
 * Turns the per-layer state into the one conclusion a user actually needs: can this app be frozen at
 * all, and is there anything left to try?
 *
 * <p>The status screen already shows "5/8 layers ready · missing: body, dialog", but that is a
 * measurement, not an answer. The two questions that decide whether the user keeps trying are:
 * <ul>
 *   <li>none of the network layers came up - the app does not talk through OkHttp, HttpURLConnection
 *       or a resolvable Cronet, so nothing about requests or responses can be rewritten;</li>
 *   <li>in that situation, is the dialog layer still there to catch the update prompt?</li>
 * </ul>
 *
 * <p>Pure functions over {@link LayerStatus#encode()}, so the wording is decided in one testable
 * place and the app only maps it to a string resource.
 */
final class Diagnosis {

    /** Network layers: if none of them is ready, no request or response can be rewritten. */
    private static final String[] NETWORK_LAYERS = {
            LayerStatus.REQUEST,
            LayerStatus.BODY,
            LayerStatus.RESPONSE,
            LayerStatus.JSON,
            LayerStatus.HTTP,
    };

    private Diagnosis() {
    }

    /**
     * True when every network layer is missing, i.e. the app talks to its server through something
     * this module cannot see (Cronet, WebView, a native library, or a relocated OkHttp).
     */
    static boolean networkBlind(String encoded) {
        Map<String, String> states = LayerStatus.decodeStates(encoded);
        if (states.isEmpty()) {
            // No report yet: saying "blind" would be a guess, not a diagnosis.
            return false;
        }
        for (String layer : NETWORK_LAYERS) {
            if (LayerStatus.READY.equals(states.get(layer))) {
                return false;
            }
        }
        return true;
    }

    /**
     * True when the app is blind on the network <em>and</em> the dialog layer is the only thing left.
     * That is the case where telling the user "you can still try this, and nothing else will help" is
     * worth more than any number of log lines.
     */
    static boolean onlyDialogLeft(String encoded) {
        return networkBlind(encoded)
                && LayerStatus.READY.equals(LayerStatus.decodeStates(encoded).get(LayerStatus.DIALOG));
    }

    /**
     * True when nothing at all was installed - usually a sign that the module was not injected, or
     * every switch is off.
     */
    static boolean nothingReady(String encoded) {
        return LayerStatus.readyCount(encoded) == 0;
    }
}
