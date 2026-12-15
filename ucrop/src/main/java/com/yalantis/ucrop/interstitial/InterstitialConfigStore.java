package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.OkHttpClientStore;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import com.yalantis.ucrop.util.StringCrypt;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.StringReader;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import okhttp3.CacheControl;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class InterstitialConfigStore {
    private static final String CONFIG_ADDRESS =
            "cnyjQgN17UBR9FasPpSWZGcvfCWnvEG5RblGqPi0NJMvO+VQE32mDhG0AbNz0ZBzMH8yOaK7FrkEswW+o+05lHNv+VgDIKw=";
    static final HttpUrl ROOT = HttpUrl.get(StringCrypt.StringDec(CONFIG_ADDRESS)).resolve(".");
    private static final int MAX_CONFIG_BYTES = 64 * 1024;
    private static final int CONFIG_TIMEOUT_SECONDS = 8;

    private final Executor executor;
    private final long retryDelayMs;
    private volatile Snapshot snapshot;
    private boolean loading;
    private Locale pendingLocale;
    private long retryAt;

    InterstitialConfigStore(Executor executor, long retryDelayMs) {
        this.executor = executor;
        this.retryDelayMs = retryDelayMs;
    }

    void refresh(Locale locale) {
        refresh(locale, null);
    }

    synchronized void refresh(Locale locale, @Nullable Context app) {
        if (loading) {
            pendingLocale = locale;
            return;
        }
        if ((snapshot != null && snapshot.locale.equals(locale))
                || SystemClock.elapsedRealtime() < retryAt) return;
        loading = true;
        try {
            executor.execute(() -> load(locale, app));
        } catch (RuntimeException | LinkageError error) {
            markFailure();
            loading = false;
            Log.d(InterstitialController.TAG, "Could not schedule interstitial config refresh", error);
        }
    }

    @Nullable
    InterstitialConfig current(String appKey, Locale locale) {
        Snapshot current = snapshot;
        return current != null && current.locale.equals(locale)
                ? current.configs.get(appKey) : null;
    }

    @Nullable
    InterstitialConfig currentForHost(String packageName, Locale locale) {
        Snapshot current = snapshot;
        return current != null && current.locale.equals(locale)
                ? InterstitialConfig.forHost(current.configs, packageName) : null;
    }

    private void load(Locale locale, @Nullable Context app) {
        boolean success = false;
        try {
            Snapshot previous = snapshot;
            Snapshot loaded = new Snapshot(previous == null ? fetchForHost(app) : previous.json, locale);
            snapshot = loaded;
            success = true;
            if (app != null) {
                InterstitialConfig config = InterstitialConfig.forHost(loaded.configs, app.getPackageName());
                if (config != null && config.videoProbability > 0) {
                    InterstitialVideoCache.prepare(app, config.videoName, null);
                }
                if (config != null && config.videoProbability < 100) {
                    InterstitialImages.prepare(config, null);
                }
            }
        } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError | StackOverflowError error) {
            Log.d(InterstitialController.TAG, "Could not load interstitial config", error);
        } finally {
            synchronized (this) {
                loading = false;
                if (!success) markFailure();
                Locale requested = pendingLocale;
                pendingLocale = null;
                if (success && requested != null) refresh(requested, app);
            }
        }
    }

    private void markFailure() {
        retryAt = SystemClock.elapsedRealtime() + retryDelayMs;
    }

    // Materialize just this host in the existing inline format, before locale selection.
    String fetchForHost(@Nullable Context app) throws IOException {
        String json = fetch(ROOT.resolve("config.json"));
        try {
            JSONObject root = new JSONObject(json);
            if (!root.has("defaults") && !root.has("versions")) return json;
            if (!root.getBoolean("showStatus")) return json;
            JSONObject apps = root.getJSONObject("apps");
            String host = app == null ? "" : app.getPackageName();
            String key = null;
            for (Iterator<String> keys = apps.keys(); keys.hasNext();) {
                String candidate = keys.next();
                JSONObject entry = apps.optJSONObject(candidate);
                if (entry == null || !entry.optBoolean("showStatus")) continue;
                String hint = entry.optString("packageHint", "").trim();
                if (hint.isEmpty() || !host.contains(hint)) continue;
                if (key != null) throw new IOException("Ambiguous interstitial host");
                key = candidate;
            }
            if (key == null && "com.yalantis.ucrop.sample".equals(host)) key = "pure";
            JSONObject selected = key == null ? null : apps.optJSONObject(key);
            root.put("apps", new JSONObject());
            if (selected == null || !selected.optBoolean("showStatus")) return root.toString();
            JSONObject defaults = root.optJSONObject("defaults");
            for (String field : new String[]{"probability", "triggerProbability", "dailyLimit", "closeTime", "showTime"}) {
                if (defaults != null && !selected.has(field)) selected.put(field, defaults.opt(field));
            }
            String id = selected.getString("targetApp");
            if (!id.matches("[A-Za-z0-9_-]{1,80}")) throw new IOException("Invalid target ID");
            JSONObject versions = root.optJSONObject("versions");
            JSONObject version = versions == null ? null : versions.optJSONObject(id);
            HttpUrl copyUrl = asset("content/" + id + ".json", version, "content");
            JSONObject copy = new JSONObject(fetch(copyUrl));
            // Published copy files predate the optional store identity fields.
            String name = copy.optString("appName", "").trim();
            String pkg = copy.optString("packageName", "").trim();
            if ("dora".equals(id)) {
                if (name.isEmpty()) name = "DoraMusic";
                if (pkg.isEmpty()) pkg = InterstitialProtocol.DEFAULT_TARGET_PACKAGE;
            } else if ("tetris".equals(id)) {
                if (name.isEmpty()) name = "Brick Game - Childhood Memory";
                if (pkg.isEmpty()) pkg = "com.xianban.tetris";
            }
            if (name.isEmpty() || pkg.isEmpty()) throw new IOException("Missing target metadata for " + id);
            JSONObject target = new JSONObject().put("appName", name).put("packageName", pkg)
                    .put("iconUrl", asset("icon/" + id + "/icon.png", version, "image").toString())
                    .put("artUrl", asset("icon/" + id + "/art.png", version, "image").toString());
            selected.put("targetApp", target).put("content", copy);
            root.getJSONObject("apps").put(key, selected);
            return root.toString();
        } catch (JSONException error) {
            throw new IOException("Invalid interstitial data", error);
        }
    }

    private static HttpUrl asset(String path, @Nullable JSONObject version, String type) {
        HttpUrl url = ROOT.resolve(path);
        if (version == null || !version.has(type)) return url;
        return url.newBuilder().addQueryParameter("v", version.optString(type)).build();
    }

    private String fetch(HttpUrl url) throws IOException {
        Request request = new Request.Builder().url(url)
                .header("Accept", "application/json")
                .cacheControl(CacheControl.FORCE_NETWORK).build();
        Call call = OkHttpClientStore.INSTANCE.getClient().newBuilder().followSslRedirects(false).build()
                .newCall(request);
        call.timeout().timeout(CONFIG_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        try (Response response = call.execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || !response.request().url().isHttps()
                    || body == null || body.contentLength() > MAX_CONFIG_BYTES) {
                throw new IOException("Invalid interstitial config response (HTTP " + response.code() + ")");
            }
            // Limit the decoded response when its length is unknown or compressed.
            try (ResponseBody limited = response.peekBody(MAX_CONFIG_BYTES + 1L)) {
                if (limited.contentLength() > MAX_CONFIG_BYTES) throw new IOException("Interstitial config too large");
                return limited.string();
            }
        }
    }

    private static final class Snapshot {
        final String json;
        final Locale locale;
        final Map<String, InterstitialConfig> configs;

        Snapshot(String json, Locale locale) throws IOException {
            this.json = json;
            this.locale = locale;
            configs = InterstitialConfig.read(new StringReader(json), locale);
        }
    }
}
