package com.yalantis.ucrop;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import java.math.BigInteger;

import okio.ByteString;

final class PromotionDailyDraw {
    private static final String PREFERENCES = "ucrop_display_state";
    private static final int REJECTED = 1;
    private static final int SELECTED = 2;
    private static final int SHOWN = 3;

    private final SharedPreferences preferences;
    private final String key;
    private final int day;

    private PromotionDailyDraw(SharedPreferences preferences, String key, int day) {
        this.preferences = preferences;
        this.key = key;
        this.day = day;
    }

    @Nullable
    static PromotionDailyDraw select(Context context, String appKey, String userId, int probability, long now) {
        if (probability <= 0) return null;
        SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        String key = ByteString.encodeUtf8(appKey + ":" + userId).sha256().hex();
        int day = PromotionSchedule.beijingDate(now);
        PromotionDailyDraw draw = new PromotionDailyDraw(preferences, key, day);
        synchronized (preferences) {
            long recorded = preferences.getLong(key, 0);
            if (recorded / 10 >= day) return recorded == draw.record(SELECTED) ? draw : null;

            byte[] digest = ByteString.encodeUtf8(key + ":" + day).sha256().toByteArray();
            boolean selected = new BigInteger(1, digest).mod(BigInteger.valueOf(probability)).signum() == 0;
            draw.save(selected ? SELECTED : REJECTED);
            return selected ? draw : null;
        }
    }

    boolean claim(long now) {
        synchronized (preferences) {
            if (day != PromotionSchedule.beijingDate(now)
                    || preferences.getLong(key, 0) != record(SELECTED)) return false;
            // Reserve the display before opening the window so a process restart cannot repeat it.
            save(SHOWN);
            return true;
        }
    }

    void release() {
        synchronized (preferences) {
            if (preferences.getLong(key, 0) == record(SHOWN)) save(SELECTED);
        }
    }

    private long record(int status) {
        return day * 10L + status;
    }

    private void save(int status) {
        if (!preferences.edit().putLong(key, record(status)).commit()) {
            throw new IllegalStateException("Could not save promotion draw");
        }
    }
}
