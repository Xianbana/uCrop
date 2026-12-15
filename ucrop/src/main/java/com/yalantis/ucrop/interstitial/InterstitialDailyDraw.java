package com.yalantis.ucrop.interstitial;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import java.math.BigInteger;

import okio.ByteString;

final class InterstitialDailyDraw {
    private static final String PREFERENCES = "ucrop_display_state";
    private static final int REJECTED = 1;
    private static final int SELECTED = 2;
    private static final int SHOWN = 3;

    private final SharedPreferences preferences;
    private final String key;
    private final int day;
    private final int limit;
    private final String countKey;
    private boolean claimed;

    private InterstitialDailyDraw(SharedPreferences preferences, String key, int day, int limit) {
        this.preferences = preferences;
        this.key = key;
        this.day = day;
        this.limit = limit;
        countKey = key + ":count";
    }

    @Nullable
    static InterstitialDailyDraw select(Context context, String appKey, String userId, int probability, long now) {
        return select(context, appKey, userId, probability, 1, now);
    }

    @Nullable
    static InterstitialDailyDraw select(Context context, String appKey, String userId, int probability,
                                        int limit, long now) {
        if (probability <= 0 || limit <= 0) return null;
        SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        String key = ByteString.encodeUtf8(appKey + ":" + userId).sha256().hex();
        int day = InterstitialSchedule.beijingDate(now);
        InterstitialDailyDraw draw = new InterstitialDailyDraw(preferences, key, day, limit);
        synchronized (preferences) {
            long recorded = preferences.getLong(key, 0);
            if (recorded / 10 >= day) return draw.available(recorded) ? draw : null;

            byte[] digest = ByteString.encodeUtf8(key + ":" + day).sha256().toByteArray();
            boolean selected = new BigInteger(1, digest).mod(BigInteger.valueOf(probability)).signum() == 0;
            draw.save(selected ? SELECTED : REJECTED, 0);
            return selected ? draw : null;
        }
    }

    private boolean available(long recorded) {
        return recorded == record(SELECTED) || (recorded == record(SHOWN) && count() < limit);
    }

    private int count() {
        // Before counters were introduced, SHOWN meant exactly one display.
        return Math.max(1, preferences.getInt(countKey, 1));
    }

    boolean claim(long now) {
        synchronized (preferences) {
            long recorded = preferences.getLong(key, 0);
            // Concurrent windows can finish loading after the last slot has been taken.
            if (claimed || day != InterstitialSchedule.beijingDate(now) || !available(recorded)) return false;
            save(SHOWN, recorded == record(SELECTED) ? 1 : count() + 1);
            claimed = true;
            return true;
        }
    }

    void release() {
        synchronized (preferences) {
            if (!claimed || preferences.getLong(key, 0) != record(SHOWN)) return;
            int remaining = count() - 1;
            save(remaining == 0 ? SELECTED : SHOWN, remaining);
            claimed = false;
        }
    }

    private long record(int status) {
        return day * 10L + status;
    }

    private void save(int status, int count) {
        SharedPreferences.Editor editor = preferences.edit().putLong(key, record(status));
        if (count == 0) editor.remove(countKey);
        else editor.putInt(countKey, count);
        if (!editor.commit()) throw new IllegalStateException("Could not save interstitial draw");
    }
}
