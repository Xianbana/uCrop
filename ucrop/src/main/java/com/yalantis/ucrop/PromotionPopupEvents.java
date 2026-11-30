package com.yalantis.ucrop;

/** One tracker per actually displayed dialog; no app/sample dependency. */
final class PromotionPopupEvents {
    interface Sink { void record(String name, String closeReason); }
    private final Sink sink;
    private boolean shown;
    private boolean dismissed;
    private boolean automaticClose;

    PromotionPopupEvents(Sink sink) { this.sink = sink; }

    void shown() {
        if (shown) return;
        shown = true;
        sink.record("show", null);
    }

    void clicked() {
        if (shown && !dismissed) sink.record("click", null);
    }

    void suppressClose() { automaticClose = true; }
    void allowUserClose() { automaticClose = false; }

    void dismissed() {
        if (!shown || dismissed) return;
        dismissed = true;
        if (!automaticClose) sink.record("close", "user");
    }
}
