package com.yalantis.ucrop.interstitial;

import android.util.Log;

/** Isolate each asynchronous listener so one failed window cannot block other hosts. */
final class InterstitialCallbacks {
    private InterstitialCallbacks() {}

    static void deliver(Runnable callback) {
        try {
            callback.run();
        } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            Log.w(InterstitialController.TAG, "Could not deliver media callback", error);
        }
    }
}
