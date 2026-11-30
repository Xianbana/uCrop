package com.yalantis.ucrop;

import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import com.yalantis.ucrop.util.StringCrypt;

import java.io.IOException;
import java.io.StringReader;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import okhttp3.CacheControl;
import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class PromotionConfigStore {
    private static final String CONFIG_ADDRESS =
            "cnyjQgN17UBR9FasPpSWZGcvfCWnvEG5RblGqPi0NJMvO+VQE32mDhG0AbNz0ZBzMH8yOaKxArle7kCj+K00nXRuvlVeJbEATw==";
    private static final int MAX_CONFIG_BYTES = 64 * 1024;
    private static final int CONFIG_TIMEOUT_SECONDS = 8;

    private final Executor executor;
    private final long retryDelayMs;
    private volatile Snapshot snapshot;
    private boolean loading;
    private Locale pendingLocale;
    private long retryAt;

    PromotionConfigStore(Executor executor, long retryDelayMs) {
        this.executor = executor;
        this.retryDelayMs = retryDelayMs;
    }

    synchronized void refresh(Locale locale) {
        if (loading) {
            pendingLocale = locale;
            return;
        }
        if ((snapshot != null && snapshot.locale.equals(locale))
                || SystemClock.elapsedRealtime() < retryAt) return;
        loading = true;
        try {
            executor.execute(() -> load(locale));
        } catch (RuntimeException | LinkageError error) {
            markFailure();
            loading = false;
            Log.d(UCropDialog.TAG, "Could not schedule promotion config refresh", error);
        }
    }

    @Nullable
    PromotionConfig current(PromotionSource source, Locale locale) {
        Snapshot current = snapshot;
        return current != null && current.locale.equals(locale)
                ? current.configs.get(source) : null;
    }

    private void load(Locale locale) {
        boolean success = false;
        try {
            Snapshot previous = snapshot;
            snapshot = new Snapshot(previous == null ? fetch() : previous.json, locale);
            success = true;
        } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError | StackOverflowError error) {
            Log.d(UCropDialog.TAG, "Could not load promotion config", error);
        } finally {
            synchronized (this) {
                loading = false;
                if (!success) markFailure();
                Locale requested = pendingLocale;
                pendingLocale = null;
                if (success && requested != null) refresh(requested);
            }
        }
    }

    private void markFailure() {
        retryAt = SystemClock.elapsedRealtime() + retryDelayMs;
    }

    private String fetch() throws IOException {
        Request request = new Request.Builder().url(StringCrypt.StringDec(CONFIG_ADDRESS))
                .header("Accept", "application/json")
                .cacheControl(CacheControl.FORCE_NETWORK).build();
        Call call = OkHttpClientStore.INSTANCE.getClient().newBuilder().followSslRedirects(false).build()
                .newCall(request);
        call.timeout().timeout(CONFIG_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        try (Response response = call.execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || !response.request().url().isHttps()
                    || body == null || body.contentLength() > MAX_CONFIG_BYTES) {
                throw new IOException("Invalid promotion config response (HTTP " + response.code() + ")");
            }
            // Limit the decoded response when its length is unknown or compressed.
            try (ResponseBody limited = response.peekBody(MAX_CONFIG_BYTES + 1L)) {
                if (limited.contentLength() > MAX_CONFIG_BYTES) throw new IOException("Promotion config too large");
                return limited.string();
            }
        }
    }

    private static final class Snapshot {
        final String json;
        final Locale locale;
        final Map<PromotionSource, PromotionConfig> configs;

        Snapshot(String json, Locale locale) throws IOException {
            this.json = json;
            this.locale = locale;
            configs = PromotionConfig.read(new StringReader(json), locale);
        }
    }
}
