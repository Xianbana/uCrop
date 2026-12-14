package com.yalantis.ucrop;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.RectF;
import android.net.Uri;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.yalantis.ucrop.callback.BitmapCropCallback;
import com.yalantis.ucrop.callback.BitmapLoadCallback;
import com.yalantis.ucrop.model.CropParameters;
import com.yalantis.ucrop.model.ExifInfo;
import com.yalantis.ucrop.model.ImageState;
import com.yalantis.ucrop.task.BitmapCropTask;
import com.yalantis.ucrop.task.BitmapLoadTask;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PromotionIntegrationTest {
    private Context context;
    private PromotionAnalytics analytics;

    @Before public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // This is a library's isolated test APK, not an installed host app.
        assertEquals("com.yalantis.ucrop.test", context.getPackageName());
        context.deleteDatabase("ucrop_promotion_events.db");
        context.getSharedPreferences("ucrop_promotion", 0).edit().clear().commit();
    }

    @After public void cleanup() {
        if (analytics != null) analytics.close();
        context.deleteDatabase("ucrop_promotion_events.db");
        context.getSharedPreferences("ucrop_promotion", 0).edit().clear().commit();
    }

    @Test public void configPreservesSourceVersionAndActuallySelectedLanguage() throws Exception {
        PromotionConfig config = readConfig(new StringReader(legacyConfig()), "pure", Locale.FRENCH);
        assertNotNull(config);
        assertEquals("1000", config.inviteCode);
        assertEquals("2", config.contentId);
        assertEquals("en", config.locale);
        assertEquals("Hello", config.promotion);
        assertEquals(10, config.triggerProbability);
        assertEquals(0, config.videoProbability);
        assertEquals(10, config.videoCloseSeconds);
        assertEquals("1.mp4", config.videoName);
        assertEquals("DoraMusic", config.appName);
        assertEquals(PromotionProtocol.DEFAULT_TARGET_PACKAGE, config.targetPackage);
        assertNull(readConfig(new StringReader(legacyConfig().replace("\"probability\":1", "\"probability\":0")), "pure", Locale.ENGLISH));
    }

    @Test public void hostCanOverrideThePromotedAppArtworkCopyAndVideo() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject notes = root.getJSONObject("apps").getJSONObject("pura");
        JSONObject target = new JSONObject().put("appName", "Study Notes")
                .put("packageName", "com.example.notes")
                .put("iconUrl", "https://test.invalid/icon.png")
                .put("artUrl", "https://test.invalid/art.webp");
        notes.put("targetApp", target).put("videoName", "notes");
        notes.put("content", new JSONObject(root.getJSONObject("content").toString())
                .put("id", 15).put("en", "Get organized with {appName}."));

        Map<String, PromotionConfig> configs = PromotionConfig.read(new StringReader(root.toString()), Locale.ENGLISH);
        PromotionConfig configured = configs.get("pura");
        assertNotNull(configured);
        assertEquals("Study Notes", configured.appName);
        assertEquals("com.example.notes", configured.targetPackage);
        assertEquals("https://test.invalid/icon.png", configured.iconUrl.toString());
        assertEquals("https://test.invalid/art.webp", configured.artUrl.toString());
        assertEquals("notes.mp4", configured.videoName);
        assertEquals("15", configured.contentId);
        assertEquals("Get organized with Study Notes.", configured.promotion);
        assertEquals("Try Study Notes", configured.ui.get("install"));
        assertEquals("DoraMusic", configs.get("pure").appName);
        assertEquals(PromotionProtocol.DEFAULT_TARGET_PACKAGE, configs.get("pure").targetPackage);
        assertEquals("1.mp4", configs.get("pure").videoName);

        target.put("packageName", "https://example.com");
        assertNull(readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH));
        assertNotNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
    }

    @Test public void topLevelVideoSettingsApplyToEveryAppAndUsePercentages() throws Exception {
        JSONObject root = sharedConfig().put("videoName", 2)
                .put("videoProbability", 50).put("videoCloseSeconds", 12);
        PromotionConfig pure = readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH);
        PromotionConfig pura = readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH);
        assertEquals(50, pure.videoProbability);
        assertEquals(12, pura.videoCloseSeconds);
        assertEquals("2.mp4", pure.videoName);
        assertEquals(pure.videoName, pura.videoName);
        assertTrue(pure.selectVideo(new Random(0) {
            @Override public int nextInt(int bound) { assertEquals(100, bound); return 49; }
        }));
        assertFalse(pure.selectVideo(new Random(0) {
            @Override public int nextInt(int bound) { assertEquals(100, bound); return 50; }
        }));

        root.put("videoProbability", 100).put("videoCloseSeconds", 0);
        pure = readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH);
        assertTrue(pure.selectVideo(new Random(0)));
        assertEquals(0, pure.videoCloseSeconds);

        root.put("videoProbability", 101).put("videoCloseSeconds", -1).put("videoName", "../2.mp4");
        pure = readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH);
        assertFalse(pure.selectVideo(new Random(0)));
        assertEquals(10, pure.videoCloseSeconds);
        assertEquals("1.mp4", pure.videoName);
    }

    @Test public void prefetchAndOverlappingPreviewsUseTheRequestedVideoFiles() throws Exception {
        String firstName = UUID.randomUUID() + ".mp4";
        String secondName = "视频 " + UUID.randomUUID() + ".mp4";
        String configJson = sharedConfig().put("videoName", firstName).put("videoProbability", 100).toString();
        List<String> requestedPaths = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch ready = new CountDownLatch(2);
        AtomicReference<File> first = new AtomicReference<>();
        AtomicReference<File> second = new AtomicReference<>();
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        OkHttpClientStore.INSTANCE.setClient(new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            String body = configJson;
            if (!path.endsWith("config.json")) {
                requestedPaths.add(path);
                boolean isFirst = path.endsWith("/" + firstName);
                if (isFirst) {
                    firstStarted.countDown();
                    try {
                        if (!releaseFirst.await(8, TimeUnit.SECONDS)) throw new SocketTimeoutException("Test wait expired");
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException(error);
                    }
                }
                body = isFirst ? "first" : "second";
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("test").body(ResponseBody.create(body, null)).build();
        }).build());
        try {
            PromotionConfigStore store = new PromotionConfigStore(Runnable::run, 0);
            store.refresh(Locale.ENGLISH, hostContext("soft.music"));
            assertTrue(firstStarted.await(8, TimeUnit.SECONDS));
            PromotionVideoCache.prepare(context, firstName, file -> { first.set(file); ready.countDown(); });
            PromotionVideoCache.prepare(context, secondName, file -> { second.set(file); ready.countDown(); });
            releaseFirst.countDown();
            assertTrue(ready.await(8, TimeUnit.SECONDS));
            assertNotNull(first.get());
            assertNotNull(second.get());
            assertEquals(5L, first.get().length());
            assertEquals(6L, second.get().length());
            assertEquals(first.get(), PromotionVideoCache.current(context, firstName));
            assertEquals(second.get(), PromotionVideoCache.current(context, secondName));
            assertEquals(2, requestedPaths.size());
            assertEquals("/dora/1128/" + firstName, requestedPaths.get(0));
            assertEquals("/dora/1128/" + Uri.encode(secondName), requestedPaths.get(1));
        } finally {
            releaseFirst.countDown();
            OkHttpClientStore.INSTANCE.setClient(original);
            if (first.get() != null) first.get().delete();
            if (second.get() != null) second.get().delete();
        }
    }

    @Test public void sourceEventsUseOneStableHostIdentityAndDistinctLogIds() throws Exception {
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch received = new CountDownLatch(3);
        analytics = new PromotionAnalytics(context, client(sent, received, 200), "https://test.invalid/events", false);
        PromotionAnalytics.initializeUserId(context, "host-user");
        PromotionConfig config = readConfig(new StringReader(legacyConfig()), "pure", Locale.ENGLISH);
        PromotionAnalytics.Page page = analytics.startPage(config, true);
        PromotionPopupEvents events = new PromotionPopupEvents((name, reason) ->
                analytics.track(page, name, "popup", config, reason));
        events.shown();
        events.clicked();
        events.dismissed();
        assertTrue(received.await(8, TimeUnit.SECONDS));
        idle(analytics);
        assertEquals(3, sent.size());
        for (int i = 0; i < sent.size(); i++) {
            JSONObject event = new JSONObject(sent.get(i));
            assertEquals("host-user", event.getString("user_id"));
            assertTrue(event.getString("log_id").startsWith((i + 1) + "-" + (i + 1) + "-"));
            JSONObject info = event.getJSONObject("event_info");
            assertEquals(context.getPackageName(), info.getString("reporter_app"));
            assertEquals("1000", info.getString("invite_code"));
            assertEquals("2", info.getString("content_id"));
            assertEquals("popup", info.getString("impression_id"));
            assertTrue(info.getBoolean("test"));
            assertEquals("close".equals(event.getString("event_name")) ? 6 : 5, info.length());
            assertTrue(event.isNull("event_value"));
        }
        assertEquals("show", new JSONObject(sent.get(0)).getString("event_name"));
        assertEquals("click", new JSONObject(sent.get(1)).getString("event_name"));
        assertEquals("close", new JSONObject(sent.get(2)).getString("event_name"));
        assertEquals("popup", new JSONObject(sent.get(2)).getJSONObject("event_info").getString("impression_id"));
        assertEquals("user", new JSONObject(sent.get(2)).getJSONObject("event_info").getString("close_reason"));
    }

    @Test public void initResumesEventsAfterEndpoint404WithoutShowingADialog() throws Exception {
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch failed = new CountDownLatch(1);
        analytics = new PromotionAnalytics(hostContext("soft.music"), client(sent, failed, 404), "https://test.invalid/events", false);
        PromotionConfig selected = readConfig(new StringReader(sharedConfig().toString()),
                "pure", Locale.SIMPLIFIED_CHINESE);
        PromotionAnalytics.Page page = analytics.startPage(selected, false);
        analytics.track(page, "show", "popup", selected, null);
        assertTrue(failed.await(8, TimeUnit.SECONDS));
        idle(analytics);
        analytics.close();
        CountDownLatch retried = new CountDownLatch(1);
        analytics = new PromotionAnalytics(hostContext("soft.music"), client(sent, retried, 200), "https://test.invalid/events", false);
        Field singleton = PromotionAnalytics.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        Object previous = singleton.get(null);
        TimeZone previousZone = TimeZone.getDefault();
        singleton.set(null, analytics);
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            UCropDialog.init(context);
            assertTrue(retried.await(8, TimeUnit.SECONDS));
            idle(analytics);
        } finally {
            TimeZone.setDefault(previousZone);
            singleton.set(null, previous);
        }
        assertEquals(2, sent.size());
        assertEquals(sent.get(0), sent.get(1));
        assertEquals("9", new JSONObject(sent.get(1)).getJSONObject("event_info").getString("content_id"));
        assertFalse(new JSONObject(sent.get(1)).getJSONObject("event_info").has("locale"));
        assertFalse(new JSONObject(sent.get(1)).getJSONObject("event_info").has("language_id"));
    }

    @Test public void sharedContentAppliesToAllFourAppsWithIndependentControlsAndAnyPropertyOrder() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject apps = root.getJSONObject("apps");
        for (Iterator<String> keys = apps.keys(); keys.hasNext();) {
            String appKey = keys.next();
            PromotionConfig config = readConfig(new StringReader(root.toString()), appKey, Locale.ENGLISH);
            assertNotNull(config);
            assertEquals(apps.getJSONObject(appKey).getString("id"), config.inviteCode);
            assertEquals("Shared copy", config.promotion);
            assertEquals("9", config.contentId);
            assertEquals(10, config.triggerProbability);
        }
        String appsFirst = "{\"apps\":" + root.getJSONObject("apps") + ",\"content\":" + root.getJSONObject("content")
                + ",\"targetApp\":" + root.getJSONObject("targetApp") + ",\"showStatus\":true}";
        assertEquals("Shared copy", readConfig(new StringReader(appsFirst), "keep", Locale.ENGLISH).promotion);
        root.getJSONObject("apps").getJSONObject("pure").put("showStatus", false);
        root.getJSONObject("apps").getJSONObject("pura")
                .put("probability", 7).put("triggerProbability", 4).put("closeTime", 7);
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        PromotionConfig pura = readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH);
        assertEquals(7, pura.probability);
        assertEquals(4, pura.triggerProbability);
        assertEquals(7, pura.closeSeconds);
        root.getJSONObject("apps").getJSONObject("keep").put("triggerProbability", 0);
        assertNull(readConfig(new StringReader(root.toString()), "keep", Locale.ENGLISH));
        root.put("showStatus", false);
        assertNull(readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH));
    }

    @Test public void showTimeIsRequiredPerApp() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject pure = root.getJSONObject("apps").getJSONObject("pure");
        pure.remove("showTime");
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        assertNotNull(readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH));
        pure.put("showTime", 2300);
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        pure.put("showTime", "23:00-23:00");
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        pure.put("showTime", "23:00-07:00");
        assertNotNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
    }

    @Test public void coldStartFetchesAgainAndLanguageChangesReuseTheProcessConfig() throws Exception {
        JSONObject root = sharedConfig();
        String json = root.toString();
        root.getJSONObject("apps").getJSONObject("pure").put("closeTime", 8);
        String updatedJson = root.toString();
        AtomicInteger requests = new AtomicInteger();
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        OkHttpClientStore.INSTANCE.setClient(new OkHttpClient.Builder().addInterceptor(chain -> {
            String body = requests.incrementAndGet() == 1 ? json : updatedJson;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("test").body(ResponseBody.create(body, null)).build();
        }).build());
        try {
            PromotionConfigStore store = new PromotionConfigStore(Runnable::run, 0);
            store.refresh(Locale.ENGLISH);
            assertEquals("en", store.current("pure", Locale.ENGLISH).locale);
            store.refresh(Locale.SIMPLIFIED_CHINESE);
            assertEquals("zh", store.current("pure", Locale.SIMPLIFIED_CHINESE).locale);
            store.refresh(Locale.ENGLISH);
            assertEquals(5, store.current("pure", Locale.ENGLISH).closeSeconds);
            assertEquals(1, requests.get());

            PromotionConfigStore restarted = new PromotionConfigStore(Runnable::run, 0);
            restarted.refresh(Locale.ENGLISH);
            assertEquals(8, restarted.current("pure", Locale.ENGLISH).closeSeconds);
            assertEquals(2, requests.get());
        } finally {
            OkHttpClientStore.INSTANCE.setClient(original);
        }
    }

    @Test public void unsuccessfulFetchCanRetryAndGlobalDisableStillCountsAsSuccess() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        OkHttpClientStore.INSTANCE.setClient(new OkHttpClient.Builder().addInterceptor(chain -> {
            int attempt = requests.incrementAndGet();
            int code = attempt == 1 ? 503 : 200;
            String json = attempt == 2 ? "{" : "{\"showStatus\":false}";
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("test").body(ResponseBody.create(json, null)).build();
        }).build());
        try {
            PromotionConfigStore store = new PromotionConfigStore(Runnable::run, 0);
            for (int attempt = 0; attempt < 4; attempt++) {
                store.refresh(Locale.ENGLISH);
                assertNull(store.current("pure", Locale.ENGLISH));
            }
            assertEquals(3, requests.get());
            new PromotionConfigStore(Runnable::run, 0).refresh(Locale.ENGLISH);
            assertEquals(4, requests.get());
        } finally {
            OkHttpClientStore.INSTANCE.setClient(original);
        }
    }

    @Test public void configTimeout404InvalidJsonAndOversizeResponseLeaveDisplayUnavailable() throws Exception {
        String valid = sharedConfig().toString();
        String oversized = valid + new String(new char[65 * 1024]).replace('\0', ' ');
        String[] responses = {valid, "{", "{\"showStatus\":true,\"apps\":[]}", oversized, valid};
        AtomicInteger requests = new AtomicInteger();
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        OkHttpClientStore.INSTANCE.setClient(new OkHttpClient.Builder().addInterceptor(chain -> {
            int index = requests.getAndIncrement();
            if (index == 0) throw new SocketTimeoutException("Simulated timeout");
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(index == 1 ? 404 : 200).message("test")
                    .body(ResponseBody.create(responses[index - 1], null)).build();
        }).build());
        try {
            PromotionConfigStore store = new PromotionConfigStore(Runnable::run, 0);
            for (int i = 0; i < responses.length; i++) {
                store.refresh(Locale.ENGLISH);
                assertNull(store.current("pure", Locale.ENGLISH));
            }
            store.refresh(Locale.ENGLISH);
            assertNotNull(store.current("pure", Locale.ENGLISH));
            assertEquals(6, requests.get());
        } finally {
            OkHttpClientStore.INSTANCE.setClient(original);
        }
    }

    @Test public void oversizedEventAcknowledgementIsRetriedWithTheSamePayload() throws Exception {
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch attempts = new CountDownLatch(2);
        String oversized = "{\"ok\":true,\"inserted\":true,\"padding\":\""
                + new String(new char[4096]).replace('\0', 'a') + "\"}";
        OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
            Buffer request = new Buffer();
            chain.request().body().writeTo(request);
            sent.add(request.readUtf8());
            String reply = sent.size() == 1 ? oversized : "{\"ok\":true,\"inserted\":false}";
            attempts.countDown();
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("test").body(ResponseBody.create(reply, null)).build();
        }).build();
        analytics = new PromotionAnalytics(hostContext("soft.music"), http, "https://test.invalid/events", false);
        PromotionConfig config = readConfig(new StringReader(legacyConfig()), "pure", Locale.ENGLISH);
        analytics.track(analytics.startPage(config, false), "show", "ack-test", null, null);
        assertTrue(attempts.await(10, TimeUnit.SECONDS));
        idle(analytics);
        assertEquals(2, sent.size());
        assertEquals(sent.get(0), sent.get(1));
    }

    @Test public void malformedEventAcknowledgementDoesNotRemovePendingEvent() throws Exception {
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch attempts = new CountDownLatch(2);
        OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
            Buffer request = new Buffer();
            chain.request().body().writeTo(request);
            sent.add(request.readUtf8());
            String reply = sent.size() == 1 ? "{\"ok\":true,\"inserted\":true} trailing"
                    : "{\"ok\":true,\"inserted\":false}";
            attempts.countDown();
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("test").body(ResponseBody.create(reply, null)).build();
        }).build();
        analytics = new PromotionAnalytics(hostContext("soft.music"), http, "https://test.invalid/events", false);
        PromotionConfig config = readConfig(new StringReader(legacyConfig()), "pure", Locale.ENGLISH);
        analytics.track(analytics.startPage(config, false), "show", "malformed-ack", null, null);
        assertTrue(attempts.await(10, TimeUnit.SECONDS));
        idle(analytics);
        assertEquals(2, sent.size());
        assertEquals(sent.get(0), sent.get(1));
    }

    @Test public void cropKeepsTheViewsBitmapAndReportsAnInvalidOutput() throws Exception {
        Bitmap source = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        File output = File.createTempFile("crop-result", ".png", context.getCacheDir());
        try {
            assertNull(cropBitmap(source, Uri.fromFile(output)));
            assertFalse(source.isRecycled());
            Bitmap written = BitmapFactory.decodeFile(output.getPath());
            assertNotNull(written);
            assertEquals(4, written.getWidth());
            written.recycle();

            assertNotNull(cropBitmap(source, Uri.fromFile(context.getCacheDir())));
            assertFalse(source.isRecycled());
        } finally {
            source.recycle();
            output.delete();
        }
    }

    @Test public void cropFragmentRecreatesItsViewWithoutReusingTheOldOverlay() throws Exception {
        File source = File.createTempFile("crop-source", ".png", context.getCacheDir());
        File output = File.createTempFile("crop-output", ".png", context.getCacheDir());
        Bitmap input = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        try (FileOutputStream bytes = new FileOutputStream(source)) {
            assertTrue(input.compress(Bitmap.CompressFormat.PNG, 100, bytes));
        } finally { input.recycle(); }
        // Keep the crop activity from starting a promotion fetch through an observer from another test.
        TimeZone previousZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try (ActivityScenario<CropFragmentHostActivity> scenario = ActivityScenario.launch(CropFragmentHostActivity.class)) {
            scenario.onActivity(activity -> {
                UCropFragment fragment = UCrop.of(Uri.fromFile(source), Uri.fromFile(output)).getFragment();
                activity.getSupportFragmentManager().beginTransaction().add(android.R.id.content, fragment).commitNow();
                View first = fragment.getView();
                assertNotNull(first);
                activity.getSupportFragmentManager().beginTransaction().detach(fragment).commitNow();
                assertNull(fragment.getView());
                fragment.cropAndSaveImage();
                assertNotNull(activity.result);
                assertEquals(UCrop.RESULT_ERROR, activity.result.mResultCode);
                activity.getSupportFragmentManager().beginTransaction().attach(fragment).commitNow();
                assertNotNull(fragment.getView());
                assertNotSame(first, fragment.getView());
            });
        } finally {
            TimeZone.setDefault(previousZone);
            source.delete();
            output.delete();
        }
    }

    private Throwable cropBitmap(Bitmap source, Uri output) throws InterruptedException {
        RectF bounds = new RectF(0, 0, source.getWidth(), source.getHeight());
        ImageState state = new ImageState(bounds, bounds, 1, 0);
        CropParameters parameters = new CropParameters(4, 4, Bitmap.CompressFormat.PNG, 100,
                null, output.getPath(), null);
        parameters.setContentImageOutputUri(output);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch completed = new CountDownLatch(1);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> new BitmapCropTask(context, source, state,
                parameters, new BitmapCropCallback() {
                    @Override public void onBitmapCropped(Uri uri, int offsetX, int offsetY, int width, int height) {
                        completed.countDown();
                    }

                    @Override public void onCropFailure(Throwable error) {
                        failure.set(error);
                        completed.countDown();
                    }
                }).execute());
        assertTrue(completed.await(8, TimeUnit.SECONDS));
        return failure.get();
    }

    @Test public void crop404AndUnsupportedUriReportFailureWithoutOverwritingDestination() throws Exception {
        File output = File.createTempFile("crop-output", ".tmp", context.getCacheDir());
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        OkHttpClientStore.INSTANCE.setClient(new OkHttpClient.Builder().addInterceptor(chain ->
                new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404)
                        .message("test").body(ResponseBody.create("not found", null)).build()).build());
        try {
            try (FileOutputStream stream = new FileOutputStream(output)) { stream.write(42); }
            Uri destination = Uri.fromFile(output);
            assertTrue(cropLoadFailure(Uri.parse("https://test.invalid/missing.jpg"), destination).getMessage().contains("404"));
            assertTrue(cropLoadFailure(Uri.parse("other://test.invalid/image"), destination) instanceof IllegalArgumentException);
            try (FileInputStream stream = new FileInputStream(output)) {
                assertEquals(42, stream.read());
                assertEquals(-1, stream.read());
            }
        } finally {
            OkHttpClientStore.INSTANCE.setClient(original);
            output.delete();
        }
    }

    private Exception cropLoadFailure(Uri input, Uri output) throws InterruptedException {
        AtomicReference<Exception> failure = new AtomicReference<>();
        CountDownLatch completed = new CountDownLatch(1);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> new BitmapLoadTask(context, input, output,
                100, 100, new BitmapLoadCallback() {
                    @Override public void onBitmapLoaded(Bitmap bitmap, ExifInfo exif, Uri source, Uri destination) {
                        completed.countDown();
                    }

                    @Override public void onFailure(Exception error) {
                        failure.set(error);
                        completed.countDown();
                    }
                }).execute());
        assertTrue(completed.await(8, TimeUnit.SECONDS));
        assertNotNull(failure.get());
        return failure.get();
    }

    @Test public void languageMatchPrefersExactTagThenBaseThenEnglish() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject content = root.getJSONObject("content");
        JSONObject descriptions = content.getJSONObject("description");
        JSONObject ui = content.getJSONObject("ui");
        for (String tag : new String[]{"es-BR", "es"}) {
            content.put(tag, "Invitation " + tag);
            descriptions.put(tag, "Description " + tag);
            ui.put(tag, new JSONObject(ui.getJSONObject("en").toString()));
        }
        Locale exact = Locale.forLanguageTag("es-BR");
        assertEquals("es-br", readConfig(new StringReader(root.toString()), "pure", exact).locale);
        Locale exactWithExtension = Locale.forLanguageTag("es-BR-u-nu-latn");
        assertEquals("es-br", readConfig(new StringReader(root.toString()), "pure", exactWithExtension).locale);
        assertEquals("es", readConfig(new StringReader(root.toString()), "pure", Locale.forLanguageTag("es-MX")).locale);
        content.remove("es-BR");
        assertEquals("es", readConfig(new StringReader(root.toString()), "pure", exact).locale);
        content.remove("es");
        assertEquals("en", readConfig(new StringReader(root.toString()), "pure", exact).locale);
    }

    @Test public void rejectsInvalidIdsAndMissingSharedContentButAcceptsLegacyMetadata() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject pure = root.getJSONObject("apps").getJSONObject("pure");
        pure.put("id", 0);
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        pure.put("id", 1000).put("packageName", "legacy.metadata");
        assertNotNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        root = sharedConfig();
        root.getJSONObject("apps").getJSONObject("pure").put("content", root.getJSONObject("content"));
        root.remove("content");
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        assertNull(readConfig(new StringReader(sharedConfig().toString()), "unknown", Locale.ENGLISH));
    }

    @Test public void downloadedPackageHintsMatchFragmentsAndSkipMissingOrAmbiguousMappings() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject apps = root.getJSONObject("apps");
        JSONObject remote = new JSONObject(apps.getJSONObject("pure").toString());
        String oldHost = "test.host.soft.music";
        String newHost = "com.example.player.debug";
        remote.put("id", 7300).put("packageHint", "example.player");
        apps.put("new-channel", remote);

        Map<String, PromotionConfig> configs = PromotionConfig.read(new StringReader(root.toString()), Locale.ENGLISH);
        assertEquals("pure", PromotionConfig.forHost(configs, oldHost).appKey);
        assertEquals("new-channel", PromotionConfig.forHost(configs, newHost).appKey);
        assertEquals("7300", PromotionConfig.forHost(configs, newHost).inviteCode);
        assertNull(PromotionConfig.forHost(configs, "com.example.unrelated"));

        apps.getJSONObject("pure").put("packageHint", "player");
        configs = PromotionConfig.read(new StringReader(root.toString()), Locale.ENGLISH);
        assertNull(PromotionConfig.forHost(configs, newHost));
        remote.put("packageHint", "   ");
        apps.getJSONObject("pure").remove("packageHint");
        configs = PromotionConfig.read(new StringReader(root.toString()), Locale.ENGLISH);
        assertNull(PromotionConfig.forHost(configs, oldHost));
        assertNull(PromotionConfig.forHost(configs, newHost));
    }

    @Test public void everyHostCarriesItsOwnIdInShowClickAndClose() throws Exception {
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        JSONObject config = sharedConfig();
        JSONObject apps = config.getJSONObject("apps");
        int offset = 0;
        for (Iterator<String> keys = apps.keys(); keys.hasNext();) {
            String appKey = keys.next();
            JSONObject app = apps.getJSONObject(appKey);
            Context host = hostContext(app.getString("packageHint"));
            CountDownLatch received = new CountDownLatch(3);
            analytics = new PromotionAnalytics(host, client(sent, received, 200), "https://test.invalid/events", false);
            PromotionConfig selected = readConfig(new StringReader(config.toString()), appKey, Locale.ENGLISH);
            PromotionAnalytics.Page page = analytics.startPage(selected, false);
            PromotionPopupEvents events = new PromotionPopupEvents((name, reason) -> analytics.track(page, name, "popup", selected, reason));
            events.shown(); events.clicked(); events.dismissed();
            assertTrue(received.await(8, TimeUnit.SECONDS));
            idle(analytics);
            for (int index = offset; index < offset + 3; index++) {
                JSONObject info = new JSONObject(sent.get(index)).getJSONObject("event_info");
                assertEquals(host.getPackageName(), info.getString("reporter_app"));
                assertEquals(app.getString("id"), info.getString("invite_code"));
                assertEquals("9", info.getString("content_id"));
                assertEquals("popup", info.getString("impression_id"));
                if (index == offset + 2) assertEquals("user", info.getString("close_reason"));
                assertEquals(index == offset + 2 ? 5 : 4, info.length());
            }
            offset += 3;
            analytics.close(); analytics = null;
        }
        assertEquals(12, sent.size());
    }

    @Test public void showClickAndCloseCarryContentIdWithoutDisplayedLanguage() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject content = root.getJSONObject("content");
        content.put("ja", "DoraMusic へのご招待");
        content.getJSONObject("description").put("ja", "音楽をもっと楽しもう。");
        content.getJSONObject("ui").put("ja", new JSONObject(content.getJSONObject("ui")
                .getJSONObject("en").toString()).put("headline", "音楽をもっと楽しもう。"));
        content.put("zh-TW", "DoraMusic 體驗邀請");
        content.getJSONObject("description").put("zh-TW", "探索更多音樂。");
        content.getJSONObject("ui").put("zh-TW", new JSONObject(content.getJSONObject("ui")
                .getJSONObject("zh").toString()).put("headline", "探索更多音樂。"));
        Locale[] devices = {Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH, Locale.FRENCH,
                Locale.JAPANESE, Locale.TAIWAN};
        for (int i = 0; i < devices.length; i++) {
            List<String> sent = Collections.synchronizedList(new ArrayList<>());
            CountDownLatch received = new CountDownLatch(3);
            analytics = new PromotionAnalytics(hostContext("soft.music"), client(sent, received, 200),
                    "https://test.invalid/events", false);
            PromotionConfig selected = readConfig(new StringReader(root.toString()), "pure", devices[i]);
            assertNotNull(selected);
            PromotionAnalytics.Page page = analytics.startPage(selected, false);
            PromotionPopupEvents events = new PromotionPopupEvents((name, reason) ->
                    analytics.track(page, name, "language-popup", selected, reason));
            events.shown(); events.clicked(); events.dismissed();
            assertTrue(received.await(8, TimeUnit.SECONDS));
            idle(analytics);
            assertEquals(3, sent.size());
            for (String payload : sent) {
                JSONObject info = new JSONObject(payload).getJSONObject("event_info");
                assertEquals("1000", info.getString("invite_code"));
                assertEquals("9", info.getString("content_id"));
                assertFalse(info.has("language_id"));
                assertFalse(info.has("locale"));
                assertEquals("language-popup", info.getString("impression_id"));
            }
            analytics.close(); analytics = null;
        }
    }

    @Test public void productionSourceComesFromTheHostInsteadOfOldPreferences() throws Exception {
        context.getSharedPreferences("ucrop_promotion", 0).edit().putString("source:pura", "1000").commit();
        Context host = hostContext("pura");
        JSONObject root = sharedConfig();
        root.getJSONObject("apps").getJSONObject("pura").put("id", 7200);
        analytics = new PromotionAnalytics(host, client(new ArrayList<>(), new CountDownLatch(0), 200), "https://test.invalid/events", false);
        PromotionConfig pura = readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH);
        PromotionConfig pure = readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH);
        assertEquals("7200", analytics.startPage(pura, false).inviteCode);
        try { analytics.startPage(pure, false); fail("Wrong host accepted"); }
        catch (IllegalStateException expected) { }
    }

    @Test public void initPersistsGeneratedIdAndAcceptsAnExplicitHostId() {
        TimeZone previousZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            SharedPreferences prefs = context.getSharedPreferences("ucrop_promotion", Context.MODE_PRIVATE);
            UCropDialog.init(context);
            String generated = prefs.getString("user_id", null);
            assertNotNull(generated);
            assertEquals(generated, UUID.fromString(generated).toString());

            UCropDialog.init(context, null);
            assertEquals(generated, prefs.getString("user_id", null));
            UCropDialog.init(context, "host-user");
            assertEquals("host-user", prefs.getString("user_id", null));
            UCropDialog.init(context);
            assertEquals("host-user", prefs.getString("user_id", null));
        } finally {
            TimeZone.setDefault(previousZone);
        }
    }

    @Test public void dailyDrawRemembersRejectionAndAllowsANewDrawAtBeijingMidnight() {
        context.getSharedPreferences("ucrop_display_state", Context.MODE_PRIVATE).edit().clear().commit();
        long beforeMidnight = 1796054399999L;
        long afterMidnight = beforeMidnight + 1;
        assertEquals(20261130, PromotionSchedule.beijingDate(beforeMidnight));
        assertEquals(20261201, PromotionSchedule.beijingDate(afterMidnight));

        assertNull(PromotionDailyDraw.select(context, "pure", "rejected-user", 50, beforeMidnight));
        assertNull(PromotionDailyDraw.select(context, "pure", "rejected-user", 1, beforeMidnight));
        assertNotNull(PromotionDailyDraw.select(context, "pure", "rejected-user", 1, afterMidnight));
    }

    @Test public void selectedUserCanRetryFailedDisplayButCannotShowTwiceOnTheSameDay() {
        context.getSharedPreferences("ucrop_display_state", Context.MODE_PRIVATE).edit().clear().commit();
        long now = 1796054399000L;
        PromotionDailyDraw first = PromotionDailyDraw.select(context, "pure", "selected-user", 1, now);
        assertNotNull(first);
        PromotionDailyDraw second = PromotionDailyDraw.select(context, "pure", "selected-user", 50, now);
        assertNotNull(second);
        assertTrue(first.claim(now));
        assertFalse(second.claim(now));
        first.release();
        assertTrue(second.claim(now));
        assertNull(PromotionDailyDraw.select(new ContextWrapper(context), "pure", "selected-user", 1, now));
        assertNotNull(PromotionDailyDraw.select(context, "pure", "another-user", 1, now));
    }

    @Test public void allVisibleCopyMustComeFromOneCompleteRemoteLanguageBundle() throws Exception {
        JSONObject root = sharedConfig();
        root.remove("targetApp");
        JSONObject content = root.getJSONObject("content");
        content.getJSONObject("ui").getJSONObject("en").put("appName", "DoraMusic");
        assertEquals("en", readConfig(new StringReader(root.toString()), "pure", Locale.FRENCH).locale);
        for (String key : new String[]{"appName", "eyebrow", "headline", "benefits", "install", "cancel", "footer", "dismissWait", "storeUnavailable"}) {
            JSONObject broken = new JSONObject(root.toString());
            broken.getJSONObject("content").getJSONObject("ui").getJSONObject("en").remove(key);
            assertNull("Missing remote field: " + key, readConfig(new StringReader(broken.toString()), "pure", Locale.ENGLISH));
        }
        JSONObject english = content.getJSONObject("ui").getJSONObject("en");
        english.put("cancel", 123);
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        english.put("cancel", "Maybe later").put("footer", new String(new char[401]).replace('\0', 'x'));
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        content.put("ui", JSONObject.NULL);
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        content.remove("ui");
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        root = sharedConfig();
        root.getJSONObject("content").getJSONObject("description").remove("zh");
        // Do not fill a Chinese bundle with the English description.
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.SIMPLIFIED_CHINESE));
        root = sharedConfig();
        root.getJSONObject("content").getJSONObject("ui").getJSONObject("en").put("dismissWait", "No placeholder");
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        root = sharedConfig();
        JSONObject pure = root.getJSONObject("apps").getJSONObject("pure");
        pure.remove("closeTime");
        pure.put("dismissLockSeconds", 3);
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
    }

    private static PromotionConfig readConfig(StringReader input, String appKey, Locale locale) throws Exception {
        return PromotionConfig.read(input, locale).get(appKey);
    }

    private JSONObject previewConfig() throws Exception {
        try (java.io.InputStream input = InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open("promotion_preview.json")) {
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[4096]; int count;
            while ((count = input.read(chunk)) != -1) buffer.write(chunk, 0, count);
            return new JSONObject(new String(buffer.toByteArray(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private String legacyConfig() throws Exception {
        JSONObject root = previewConfig();
        JSONObject content = root.getJSONObject("content").put("id", 2).put("en", "Hello").put("zh", "你好");
        content.getJSONObject("ui").getJSONObject("en").put("appName", "DoraMusic");
        content.getJSONObject("ui").getJSONObject("zh").put("appName", "DoraMusic");
        JSONObject pure = root.getJSONObject("apps").getJSONObject("pure");
        pure.put("probability", 1).put("content", content).remove("triggerProbability");
        return new JSONObject().put("showStatus", true).put("pure", pure).toString();
    }

    private JSONObject sharedConfig() throws Exception {
        JSONObject root = previewConfig();
        JSONObject apps = root.getJSONObject("apps");
        for (Iterator<String> keys = apps.keys(); keys.hasNext();) {
            apps.getJSONObject(keys.next()).put("probability", 1).remove("triggerProbability");
        }
        root.getJSONObject("content").put("id", 9).put("en", "Shared copy");
        return root;
    }

    private Context hostContext(String packageHint) {
        return new ContextWrapper(context) {
            @Override public String getPackageName() { return "test.host." + packageHint; }
            @Override public Context getApplicationContext() { return this; }
        };
    }

    private OkHttpClient client(List<String> sent, CountDownLatch latch, int code) {
        return new OkHttpClient.Builder().addInterceptor(chain -> {
            Buffer buffer = new Buffer();
            chain.request().body().writeTo(buffer);
            sent.add(buffer.readUtf8());
            latch.countDown();
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("test").body(ResponseBody.create("{\"ok\":true,\"inserted\":false}", null)).build();
        }).build();
    }

    private void idle(PromotionAnalytics target) throws Exception {
        for (String name : new String[]{"writer", "sender"}) {
            Field field = PromotionAnalytics.class.getDeclaredField(name);
            field.setAccessible(true);
            ((ExecutorService) field.get(target)).submit(() -> { }).get(5, TimeUnit.SECONDS);
        }
    }
}
