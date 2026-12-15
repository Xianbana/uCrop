package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.OkHttpClientStore;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class InterstitialVideoCache {
    private static final HttpUrl VIDEO_DIRECTORY = InterstitialConfigStore.ROOT.resolve("video/");
    private static final String FILE_PREFIX = "ucrop-promotion-default-video-";
    private static final long MAX_BYTES = 64L * 1024 * 1024;
    private static final Executor DOWNLOADS = Executors.newSingleThreadExecutor();
    private static final Map<String, DownloadState> DOWNLOAD_STATES = new HashMap<>();

    interface Listener {
        void onReady(@Nullable File video);
    }

    private static final class DownloadState {
        final List<Listener> listeners = new ArrayList<>();
        boolean downloading;
        long retryAt;
    }

    private InterstitialVideoCache() { }

    @Nullable
    static File current(Context context, String videoName) {
        File directory = context.getNoBackupFilesDir();
        if (directory == null) return null;
        File file = new File(directory, FILE_PREFIX + videoName);
        return isDownloaded(file) ? file : null;
    }

    static synchronized void prepare(Context context, String videoName, @Nullable Listener listener) {
        DownloadState state = DOWNLOAD_STATES.get(videoName);
        if (state == null) {
            state = new DownloadState();
            DOWNLOAD_STATES.put(videoName, state);
        }
        if (listener == null && SystemClock.elapsedRealtime() < state.retryAt) return;
        if (listener != null) state.listeners.add(listener);
        if (state.downloading) return;
        state.downloading = true;
        try {
            Context app = context.getApplicationContext();
            DOWNLOADS.execute(() -> load(app, videoName));
        } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            complete(videoName, null);
        }
    }

    private static void load(Context app, String videoName) {
        File video = null;
        try {
            File directory = app.getNoBackupFilesDir();
            if (directory == null) throw new IOException("Interstitial video directory unavailable");
            removeAbandonedDownloads(directory);
            File destination = new File(directory, FILE_PREFIX + videoName);
            video = isDownloaded(destination) ? destination : download(videoName, destination);
        } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError error) {
            Log.w(InterstitialController.TAG, "Could not save interstitial video", error);
        } finally {
            complete(videoName, video);
        }
    }

    private static synchronized void complete(String videoName, @Nullable File video) {
        DownloadState state = DOWNLOAD_STATES.get(videoName);
        if (video == null) {
            state.downloading = false;
            state.retryAt = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(30);
        } else {
            DOWNLOAD_STATES.remove(videoName);
        }
        if (state.listeners.isEmpty()) return;
        List<Listener> listeners = new ArrayList<>(state.listeners);
        state.listeners.clear();
        new Handler(Looper.getMainLooper()).post(() -> {
            for (Listener listener : listeners) {
                InterstitialCallbacks.deliver(() -> listener.onReady(video));
            }
        });
    }

    private static boolean isDownloaded(File video) {
        return video.isFile() && video.length() > 0;
    }

    private static void removeAbandonedDownloads(File directory) {
        File[] partials = directory.listFiles((dir, name) ->
                name.startsWith(FILE_PREFIX) && name.endsWith(".part"));
        if (partials == null) return;
        long cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1);
        for (File partial : partials) {
            if (partial.lastModified() < cutoff && !partial.delete() && partial.exists()) {
                Log.d(InterstitialController.TAG, "Could not remove abandoned interstitial download");
            }
        }
    }

    private static File download(String videoName, File destination) throws IOException {
        Request request = new Request.Builder().url(VIDEO_DIRECTORY.newBuilder().addPathSegment(videoName).build())
                .build();
        Call call = OkHttpClientStore.INSTANCE.getClient().newBuilder().followSslRedirects(false)
                .build().newCall(request);
        call.timeout().timeout(120, TimeUnit.SECONDS);
        try (Response response = call.execute()) {
            ResponseBody body = response.body();
            if (response.code() != 200 || !response.request().url().isHttps() || body == null
                    || body.contentLength() > MAX_BYTES) {
                throw new IOException("Invalid interstitial video response (HTTP " + response.code() + ")");
            }
            File partial = File.createTempFile(FILE_PREFIX, ".part", destination.getParentFile());
            try {
                try (InputStream input = body.byteStream(); FileOutputStream output = new FileOutputStream(partial)) {
                    long bytes = 0;
                    byte[] buffer = new byte[32 * 1024];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        bytes += read;
                        if (bytes > MAX_BYTES) throw new IOException("Interstitial video too large");
                        output.write(buffer, 0, read);
                    }
                    if (bytes == 0 || (body.contentLength() >= 0 && bytes != body.contentLength())) {
                        throw new IOException("Incomplete interstitial video");
                    }
                }
                if (!partial.renameTo(destination)) throw new IOException("Could not publish interstitial video");
                return destination;
            } finally {
                if (partial.exists() && !partial.delete()) {
                    Log.d(InterstitialController.TAG, "Could not remove partial interstitial video");
                }
            }
        }
    }
}
