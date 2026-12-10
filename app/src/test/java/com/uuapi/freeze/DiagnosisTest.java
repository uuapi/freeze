package com.uuapi.freeze;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Tests for the one-line conclusion shown under a package's layer summary. */
public final class DiagnosisTest {

    private static final String ALL_READY =
            "request=ready:3,body=ready:1,pm=ready:4,json=ready:2,response=ready:1,"
                    + "http=ready:0,jump=ready:1,dialog=ready:1";

    /** OkHttp / HttpURLConnection absent, but the dialog layer did come up. */
    private static final String DIALOG_ONLY =
            "request=skipped:0,body=skipped:0,pm=ready:1,json=skipped:0,response=skipped:0,"
                    + "http=skipped:0,jump=failed:0,dialog=ready:1";

    @Test
    public void healthyAppIsNotBlind() {
        assertFalse(Diagnosis.networkBlind(ALL_READY));
        assertFalse(Diagnosis.onlyDialogLeft(ALL_READY));
        assertFalse(Diagnosis.nothingReady(ALL_READY));
    }

    @Test
    public void recognisesAnAppWithoutAnyCoveredNetworkStack() {
        assertTrue(Diagnosis.networkBlind(DIALOG_ONLY));
        assertTrue(Diagnosis.onlyDialogLeft(DIALOG_ONLY));
    }

    @Test
    public void oneWorkingNetworkLayerIsEnough() {
        String httpOnly = DIALOG_ONLY.replace("http=skipped:0", "http=ready:2");
        assertFalse(Diagnosis.networkBlind(httpOnly));
        assertFalse(Diagnosis.onlyDialogLeft(httpOnly));
    }

    @Test
    public void distinguishesBlindWithAndWithoutTheDialogLayer() {
        String dialogOff = DIALOG_ONLY.replace("dialog=ready:1", "dialog=off:0");
        assertTrue(Diagnosis.networkBlind(dialogOff));
        assertFalse(Diagnosis.onlyDialogLeft(dialogOff));
    }

    @Test
    public void reportsNothingReadyWhenEveryLayerIsMissing() {
        String none = "request=skipped:0,body=skipped:0,pm=failed:0,json=skipped:0,"
                + "response=skipped:0,http=skipped:0,jump=failed:0,dialog=skipped:0";
        assertTrue(Diagnosis.nothingReady(none));
        assertTrue(Diagnosis.networkBlind(none));
        assertFalse(Diagnosis.onlyDialogLeft(none));
    }

    @Test
    public void doesNotGuessWithoutAReport() {
        assertFalse(Diagnosis.networkBlind(null));
        assertFalse(Diagnosis.networkBlind(""));
        assertFalse(Diagnosis.onlyDialogLeft(""));
        assertTrue(Diagnosis.nothingReady(""));
    }
}
