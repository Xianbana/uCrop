package com.yalantis.ucrop.interstitial;

/** One tracker per actually displayed dialog; no app/sample dependency. */
final class InterstitialPopupEvents {
    interface Sink { void record(String name); }
    private final Sink sink;
    private boolean shown;
    private boolean dismissed;
    private boolean automaticClose;

    InterstitialPopupEvents(Sink sink) { this.sink = sink; }

    void shown() {
        if (shown) return;
        shown = true;
        sink.record("show");
    }

    void clicked() {
        if (shown && !dismissed) sink.record("click");
    }

    void suppressClose() { automaticClose = true; }
    void allowUserClose() { automaticClose = false; }

    void dismissed() {
        if (!shown || dismissed) return;
        dismissed = true;
        if (!automaticClose) sink.record("close");
    }
}
