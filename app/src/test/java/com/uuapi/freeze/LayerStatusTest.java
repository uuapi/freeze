package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Tests for the layer-state record, its compact encoding and the change notification. */
public final class LayerStatusTest {

    @Before
    public void resetBefore() {
        LayerStatus.reset();
    }

    @After
    public void resetAfter() {
        LayerStatus.reset();
    }

    @Test
    public void countsOnlyReadyLayers() {
        LayerStatus.ready(LayerStatus.REQUEST);
        LayerStatus.ready(LayerStatus.PM);
        LayerStatus.skipped(LayerStatus.JSON);
        LayerStatus.failed(LayerStatus.HTTP);
        LayerStatus.off(LayerStatus.JUMP);

        assertEquals(2, LayerStatus.readyCount(LayerStatus.encode()));
        assertEquals(LayerStatus.KEYS.length, LayerStatus.totalLayers());
    }

    @Test
    public void reportsEveryLayerEvenWhenNothingWasRecorded() {
        Map<String, String> states = LayerStatus.decodeStates(LayerStatus.encode());
        assertEquals(LayerStatus.KEYS.length, states.size());
        for (String key : LayerStatus.KEYS) {
            assertEquals("unknown", states.get(key));
        }
        assertEquals(0, LayerStatus.readyCount(LayerStatus.encode()));
        assertEquals(LayerStatus.KEYS.length, LayerStatus.missing(LayerStatus.encode()).size());
    }

    @Test
    public void listsOnlyTheLayersThatDoNothing() {
        for (String key : LayerStatus.KEYS) {
            LayerStatus.ready(key);
        }
        LayerStatus.skipped(LayerStatus.BODY);
        List<String> missing = LayerStatus.missing(LayerStatus.encode());
        assertEquals(List.of(LayerStatus.BODY), missing);
    }

    @Test
    public void roundTripsTheEncodedState() {
        LayerStatus.ready(LayerStatus.REQUEST);
        LayerStatus.hit(LayerStatus.REQUEST);
        LayerStatus.hit(LayerStatus.REQUEST);
        LayerStatus.failed(LayerStatus.DIALOG);

        String encoded = LayerStatus.encode();
        Map<String, String> states = LayerStatus.decodeStates(encoded);

        assertEquals("ready", states.get(LayerStatus.REQUEST));
        assertEquals("failed", states.get(LayerStatus.DIALOG));
        assertEquals(2, LayerStatus.hitCount(encoded));
        assertEquals(1, LayerStatus.readyCount(encoded));
    }

    @Test
    public void countsHitsAcrossLayers() {
        LayerStatus.hit(LayerStatus.REQUEST);
        LayerStatus.hit(LayerStatus.RESPONSE);
        LayerStatus.hit(LayerStatus.RESPONSE);
        LayerStatus.hit(LayerStatus.RESPONSE);
        assertEquals(4, LayerStatus.hitCount(LayerStatus.encode()));
    }

    @Test
    public void notifiesOnStateChangeAndOnTheFirstHitOnly() {
        List<String> published = new ArrayList<>();
        LayerStatus.listen(published::add);

        LayerStatus.ready(LayerStatus.REQUEST);
        assertEquals(1, published.size());

        // Same state again: nothing changed, nothing published.
        LayerStatus.ready(LayerStatus.REQUEST);
        assertEquals(1, published.size());

        LayerStatus.hit(LayerStatus.REQUEST);
        assertEquals(2, published.size());

        // Later hits are only counted, never published - a chatty app must not cause IPC per call.
        LayerStatus.hit(LayerStatus.REQUEST);
        LayerStatus.hit(LayerStatus.REQUEST);
        assertEquals(2, published.size());
        assertEquals(3, LayerStatus.hitCount(LayerStatus.encode()));
    }

    @Test
    public void ignoresUnknownLayers() {
        LayerStatus.ready("nope");
        LayerStatus.hit("nope");
        assertEquals(0, LayerStatus.readyCount(LayerStatus.encode()));
        assertEquals(0, LayerStatus.hitCount(LayerStatus.encode()));
    }

    @Test
    public void survivesDamagedEncodedState() {
        assertTrue(LayerStatus.decodeStates("").isEmpty());
        assertTrue(LayerStatus.decodeStates(null).isEmpty());
        assertTrue(LayerStatus.decodeStates("garbage").isEmpty());
        assertEquals(0, LayerStatus.hitCount("garbage"));
        assertEquals(0, LayerStatus.hitCount("request=ready"));
        assertFalse(LayerStatus.decodeStates("request=ready:1").isEmpty());
    }
}
