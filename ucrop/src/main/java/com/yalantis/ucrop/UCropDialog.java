package com.yalantis.ucrop;

import android.content.Context;
import androidx.activity.ComponentActivity;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.yalantis.ucrop.interstitial.InterstitialController;

/** Stable host API for app interstitials. */
public final class UCropDialog {
    private UCropDialog() {}

    /** Preloads config and any enabled video. Call from the host application's onCreate. */
    public static void init(@NonNull Context context) {
        InterstitialController.init(context);
    }

    /** Preloads config and uses the host user ID when supplied, or a persistent generated ID. */
    public static void init(@NonNull Context context, @Nullable String userId) {
        InterstitialController.init(context, userId);
    }

    /**
     * Checks eligibility and media readiness without showing a dialog or consuming a daily slot.
     * Call show(activity) immediately on the same main-thread turn to reuse the selection.
     * A true result is a readiness check, not a guarantee that the window will open.
     */
    @MainThread
    public static boolean canShow(@NonNull ComponentActivity activity) {
        return InterstitialController.canShow(activity);
    }

    /** Shows an interstitial using the preloaded config. Call when the host window is in focus. */
    @MainThread
    public static void show(@NonNull ComponentActivity activity) {
        InterstitialController.show(activity);
    }

    /** One-line production entry point for the configured host applications. */
    @MainThread
    public static void showIfEligible(@NonNull ComponentActivity activity) {
        InterstitialController.showIfEligible(activity);
    }

    /**
     * Shows an interstitial for the matching host key using the preloaded config.
     */
    @MainThread
    public static void showIfEligible(@NonNull ComponentActivity activity, @NonNull String appKey) {
        InterstitialController.showIfEligible(activity, appKey);
    }

    /**
     * Cancels the interstitial when changing screens within the same activity.
     */
    @MainThread
    public static void cancel(@NonNull ComponentActivity activity) {
        InterstitialController.cancel(activity);
    }
}
