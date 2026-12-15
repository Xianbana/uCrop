package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.OkHttpClientStore;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class InterstitialImages {
    private static final int MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CACHE_BYTES = 8 * 1024 * 1024;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Executor DOWNLOADS = Executors.newFixedThreadPool(2);
    private static final Map<String, List<Listener>> PENDING = new HashMap<>();
    private static final LruCache<String, Artwork> CACHE = new LruCache<String, Artwork>(MAX_CACHE_BYTES) {
        @Override protected int sizeOf(String key, Artwork images) {
            return images.icon.getByteCount() + images.art.getByteCount();
        }
    };

    interface Listener { void ready(@Nullable Artwork images); }

    static final class Artwork {
        final Bitmap icon;
        final Bitmap art;

        Artwork(Bitmap icon, Bitmap art) {
            this.icon = icon;
            this.art = art;
        }
    }

    private InterstitialImages() { }

    @Nullable
    static Artwork current(InterstitialConfig config) {
        if (config.iconUrl == null || config.artUrl == null) return null;
        return CACHE.get(config.iconUrl + "\n" + config.artUrl);
    }

    // Cache the pair atomically so an incomplete interstitial can never be displayed.
    static synchronized void prepare(InterstitialConfig config, @Nullable Listener listener) {
        if (config.iconUrl == null || config.artUrl == null) {
            if (listener != null) notifyReady(listener, null);
            return;
        }
        String key = config.iconUrl + "\n" + config.artUrl;
        Artwork cached = CACHE.get(key);
        if (cached != null) {
            if (listener != null) notifyReady(listener, cached);
            return;
        }
        List<Listener> waiting = PENDING.get(key);
        if (waiting != null) {
            if (listener != null) waiting.add(listener);
            return;
        }
        waiting = new ArrayList<>();
        if (listener != null) waiting.add(listener);
        PENDING.put(key, waiting);
        try {
            DOWNLOADS.execute(() -> {
                Artwork images = null;
                try {
                    OkHttpClient client = OkHttpClientStore.INSTANCE.getClient().newBuilder()
                            .followSslRedirects(false).build();
                    images = new Artwork(download(client, config.iconUrl, 256),
                            download(client, config.artUrl, 1200));
                } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError error) {
                    Log.d(InterstitialController.TAG, "Could not load interstitial images", error);
                } finally {
                    complete(key, images);
                }
            });
        } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            complete(key, null);
        }
    }

    private static synchronized void complete(String key, @Nullable Artwork images) {
        if (images != null) CACHE.put(key, images);
        for (Listener listener : PENDING.remove(key)) notifyReady(listener, images);
    }

    private static void notifyReady(Listener listener, @Nullable Artwork images) {
        MAIN.post(() -> InterstitialCallbacks.deliver(() -> listener.ready(images)));
    }

    private static Bitmap download(OkHttpClient client, HttpUrl url, int maxPixels) throws IOException {
        Call call = client.newCall(new Request.Builder().url(url).build());
        call.timeout().timeout(12, TimeUnit.SECONDS);
        try (Response response = call.execute()) {
            return readBitmap(response, maxPixels);
        }
    }

    private static Bitmap readBitmap(Response response, int maxPixels) throws IOException {
        ResponseBody body = response.body();
        if (!response.isSuccessful() || !response.request().url().isHttps() || body == null
                || body.contentLength() > MAX_DOWNLOAD_BYTES) {
            throw new IOException("Invalid interstitial image response (HTTP " + response.code() + ")");
        }
        byte[] bytes;
        try (ResponseBody limited = response.peekBody(MAX_DOWNLOAD_BYTES + 1L)) {
            bytes = limited.bytes();
        }
        if (bytes.length > MAX_DOWNLOAD_BYTES) throw new IOException("Interstitial image too large");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("Invalid interstitial image");
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        int largestSide = Math.max(options.outWidth, options.outHeight);
        while (largestSide / options.inSampleSize > maxPixels) options.inSampleSize *= 2;
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null) throw new IOException("Could not decode interstitial image");
        return bitmap;
    }
}
