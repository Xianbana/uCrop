package com.yalantis.ucrop;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class PromotionImages {
    private static final int MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CACHE_BYTES = 8 * 1024 * 1024;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };

    private PromotionImages() { }

    static void bind(ImageView view, @Nullable HttpUrl url, int maxPixels, boolean hasFallback) {
        view.setClipToOutline(true);
        if (url == null) {
            if (!hasFallback) view.setVisibility(View.GONE);
            return;
        }
        String key = maxPixels + ":" + url;
        Bitmap cached = CACHE.get(key);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        WeakReference<ImageView> reference = new WeakReference<>(view);
        Call call = OkHttpClientStore.INSTANCE.getClient().newBuilder().followSslRedirects(false)
                .build().newCall(new Request.Builder().url(url).build());
        call.timeout().timeout(12, TimeUnit.SECONDS);
        call.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                Log.d(UCropDialog.TAG, "Could not load promotion image", error);
                deliver(reference, null, hasFallback);
            }

            @Override public void onResponse(Call call, Response result) {
                try (Response response = result) {
                    Bitmap bitmap = readBitmap(response, maxPixels);
                    CACHE.put(key, bitmap);
                    deliver(reference, bitmap, hasFallback);
                } catch (IOException | RuntimeException | OutOfMemoryError error) {
                    Log.d(UCropDialog.TAG, "Could not load promotion image", error);
                    deliver(reference, null, hasFallback);
                }
            }
        });
    }

    private static Bitmap readBitmap(Response response, int maxPixels) throws IOException {
        ResponseBody body = response.body();
        if (!response.isSuccessful() || !response.request().url().isHttps() || body == null
                || body.contentLength() > MAX_DOWNLOAD_BYTES) {
            throw new IOException("Invalid promotion image response (HTTP " + response.code() + ")");
        }
        byte[] bytes;
        try (ResponseBody limited = response.peekBody(MAX_DOWNLOAD_BYTES + 1L)) {
            bytes = limited.bytes();
        }
        if (bytes.length > MAX_DOWNLOAD_BYTES) throw new IOException("Promotion image too large");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("Invalid promotion image");
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        int largestSide = Math.max(options.outWidth, options.outHeight);
        while (largestSide / options.inSampleSize > maxPixels) options.inSampleSize *= 2;
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null) throw new IOException("Could not decode promotion image");
        return bitmap;
    }

    private static void deliver(WeakReference<ImageView> reference, @Nullable Bitmap bitmap, boolean hasFallback) {
        MAIN.post(() -> {
            ImageView view = reference.get();
            if (view == null) return;
            if (bitmap != null) view.setImageBitmap(bitmap);
            else if (!hasFallback) view.setVisibility(View.GONE);
        });
    }
}
