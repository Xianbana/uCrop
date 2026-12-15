package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.R;
import com.yalantis.ucrop.OkHttpClientStore;
import com.yalantis.ucrop.UCropDialog;
import com.yalantis.ucrop.UCrop;
import com.yalantis.ucrop.UCropFragment;
import com.yalantis.ucrop.CropFragmentHostActivity;
import com.yalantis.ucrop.TestClients;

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
public class InterstitialIntegrationTest {
    private Context context;
    private InterstitialAnalytics analytics;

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

    @Test public void eventStorageReadsLegacyRowsAndAuthenticatesNewOnes() throws Exception {
        String json = new JSONObject().put("user_id", "private-example").toString();
        assertEquals(json, EventCipher.open(json));
        String sealed = EventCipher.seal(json);
        assertEquals(json, EventCipher.open(sealed));
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            assertFalse(sealed.contains("private-example"));
            String other = EventCipher.seal(json);
            assertFalse(other.equals(sealed));
            try {
                EventCipher.open(other.substring(0, other.lastIndexOf(':')) + sealed.substring(sealed.lastIndexOf(':')));
                org.junit.Assert.fail("Changed nonce accepted");
            } catch (javax.crypto.AEADBadTagException expected) {
                // The envelope is bound to its original nonce.
            }
        }
    }

    @Test public void failedListenerDoesNotPreventNextDelivery() {
        boolean[] delivered = {false};
        InterstitialCallbacks.deliver(() -> { throw new IllegalStateException("Window detached"); });
        InterstitialCallbacks.deliver(() -> delivered[0] = true);
        assertTrue(delivered[0]);
    }

    @Test public void failedVideoSchedulingReleasesWaitingPreview() throws Exception {
        Context broken = new ContextWrapper(context) {
            @Override public Context getApplicationContext() {
                throw new IllegalStateException("Host unavailable");
            }
        };
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(2);
        for (int i = 0; i < 2; i++) {
            InterstitialVideoCache.prepare(broken, "unavailable.mp4", file -> {
                if (file == null) ready.countDown();
            });
        }
        assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test public void configPreservesSourceVersionAndActuallySelectedLanguage() throws Exception {
        InterstitialConfig config = readConfig(new StringReader(legacyConfig()), "pure", Locale.FRENCH);
        assertNotNull(config);
        assertEquals("1000", config.inviteCode);
        assertEquals("2", config.contentId);
        assertEquals("en", config.locale);
        assertEquals("Hello", config.offerText);
        assertEquals(10, config.triggerProbability);
        assertEquals(0, config.videoProbability);
        assertEquals(10, config.videoCloseSeconds);
        assertEquals("d1.mp4", config.videoName);
        assertEquals("DoraMusic", config.appName);
        assertEquals(InterstitialProtocol.DEFAULT_TARGET_PACKAGE, config.targetPackage);
        assertNull(readConfig(new StringReader(legacyConfig().replace("\"probability\":1", "\"probability\":0")), "pure", Locale.ENGLISH));
    }

    @Test public void selectsNamedTargetAndRejectsUnknownChoices() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject target = root.getJSONObject("targetApp");
        JSONObject options = target.getJSONObject("options");
        JSONObject other = new JSONObject().put("appName", "Other Music")
                .put("packageName", "org.example.other")
                .put("iconUrl", "https://test.invalid/other.png");
        options.put("other", other);
        target.put("selected", "other");
        InterstitialConfig config = readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH);
        assertEquals("org.example.other", config.targetPackage);
        assertEquals("Try Other Music", config.ui.get("install"));
        assertEquals("https://test.invalid/other.png", config.iconUrl.toString());
        assertNull(config.artUrl);
        target.put("selected", "unknown");
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        target.remove("selected");
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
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

        Map<String, InterstitialConfig> configs = InterstitialConfig.read(new StringReader(root.toString()), Locale.ENGLISH);
        InterstitialConfig configured = configs.get("pura");
        assertNotNull(configured);
        assertEquals("Study Notes", configured.appName);
        assertEquals("com.example.notes", configured.targetPackage);
        assertEquals("https://test.invalid/icon.png", configured.iconUrl.toString());
        assertEquals("https://test.invalid/art.webp", configured.artUrl.toString());
        assertEquals("notes.mp4", configured.videoName);
        assertEquals("15", configured.contentId);
        assertEquals("Get organized with Study Notes.", configured.offerText);
        assertEquals("Try Study Notes", configured.ui.get("install"));
        assertEquals("DoraMusic", configs.get("pure").appName);
        assertEquals(InterstitialProtocol.DEFAULT_TARGET_PACKAGE, configs.get("pure").targetPackage);
        assertEquals("d1.mp4", configs.get("pure").videoName);

        target.put("packageName", "https://example.com");
        assertNull(readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH));
        assertNotNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
    }

    @Test public void topLevelVideoSettingsApplyToEveryAppAndUsePercentages() throws Exception {
        JSONObject root = sharedConfig().put("videoName", 2)
                .put("videoProbability", 50).put("videoCloseSeconds", 12);
        InterstitialConfig pure = readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH);
        InterstitialConfig pura = readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH);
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
        assertEquals("d1.mp4", pure.videoName);
    }

    @Test public void selectedTargetOverridesVideoAndCopy() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject options = root.getJSONObject("targetApp").getJSONObject("options");
        JSONObject copy = new JSONObject(root.getJSONObject("content").toString())
                .put("id", 91).put("en", "Enjoy {appName}");
        options.getJSONObject("dora").put("videoName", "dora-demo").put("content", copy);
        InterstitialConfig config = readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH);
        assertEquals("dora-demo.mp4", config.videoName);
        assertEquals("Enjoy DoraMusic", config.offerText);
        assertEquals("91", config.contentId);
        copy.remove("ui");
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
    }

    @Test public void failedArtworkCanRetryWithoutCachingPartialResults() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject target = root.getJSONObject("targetApp").getJSONObject("options").getJSONObject("dora");
        target.put("artUrl", "https://test.invalid/" + UUID.randomUUID());
        InterstitialConfig config = readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH);
        AtomicInteger calls = new AtomicInteger();
        byte[] png = InterstitialDialogTest.testArtwork();
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        TestClients.set(new OkHttpClient.Builder().addInterceptor(chain ->
                new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("test").body(ResponseBody.create(
                                calls.incrementAndGet() == 2 ? new byte[]{0} : png, null)).build()).build());
        try {
            for (int i = 0; i < 3; i++) {
                CountDownLatch done = new CountDownLatch(1);
                AtomicReference<InterstitialImages.Artwork> result = new AtomicReference<>();
                InterstitialImages.prepare(config, images -> { result.set(images); done.countDown(); });
                assertTrue(done.await(5, TimeUnit.SECONDS));
                if (i == 0) assertNull(result.get());
                else assertNotNull(result.get());
            }
            assertEquals(4, calls.get());
        } finally {
            TestClients.set(original);
        }
    }

    @Test public void splitConfigLoadsOnlyHostTarget() throws Exception {
        JSONObject root = sharedConfig();
        String copy = root.getJSONObject("content").toString();
        root.remove("targetApp");
        root.remove("content");
        root.put("defaults", new JSONObject().put("dailyLimit", 3).put("showTime", "23:00-07:00")
                .put("probability", 50).put("triggerProbability", 10).put("closeTime", 5));
        root.put("versions", new JSONObject().put("tetris", new JSONObject().put("content", 2).put("image", 3)));
        String[] keys = {"pure", "pura", "mood", "keep"};
        String[] ids = {"dora", "tetris", "dora", "tetris"};
        String[] videos = {"d1.mp4", "t2.mp4", "d1.mp4", "t1.mp4"};
        JSONObject apps = root.getJSONObject("apps");
        for (int i = 0; i < keys.length; i++) {
            JSONObject app = apps.getJSONObject(keys[i]);
            app.put("targetApp", ids[i]).put("videoName", videos[i]);
            app.remove("probability");
            app.remove("closeTime");
            app.remove("showTime");
        }
        apps.getJSONObject("keep").put("probability", 20).put("dailyLimit", 2);
        String json = root.toString();
        List<String> paths = new ArrayList<>();
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        TestClients.set(new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().toString();
            paths.add(path);
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("test").body(ResponseBody.create(path.endsWith("config.json") ? json : copy, null)).build();
        }).build());
        try {
            InterstitialConfigStore store = new InterstitialConfigStore(Runnable::run, 0);
            String base = "https://pub-c7493583ab1a4f7986ca532bc2da0552.r2.dev/default/";
            for (int i = 0; i < keys.length; i++) {
                paths.clear();
                Context host = hostContext(apps.getJSONObject(keys[i]).getString("packageHint"));
                String inline = store.fetchForHost(host);
                InterstitialConfig config = readConfig(new StringReader(inline), keys[i], Locale.ENGLISH);
                assertEquals(keys[i].equals("keep") ? 2 : 3, config.dailyLimit);
                boolean game = ids[i].equals("tetris");
                assertEquals(2, paths.size());
                assertEquals(base + "config.json", paths.get(0));
                assertEquals(base + "content/" + ids[i] + ".json" + (game ? "?v=2" : ""), paths.get(1));
                assertEquals(game ? "com.xianban.tetris" : "com.xianban.dora.music", config.targetPackage);
                assertEquals(base + "icon/" + ids[i] + "/art.png" + (game ? "?v=3" : ""), config.artUrl.toString());
                assertEquals(videos[i], config.videoName);
                assertEquals(i == 3 ? 20 : 50, config.probability);
            }
        } finally {
            TestClients.set(original);
        }
    }

    @Test public void hostsChooseTargetsAndVideosIndependently() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject apps = root.getJSONObject("apps");
        JSONObject catalog = root.getJSONObject("targetApp");
        catalog.remove("selected");
        catalog.getJSONObject("options").getJSONObject("dora").put("videoName", "default");
        apps.getJSONObject("pure").put("targetApp", "dora").put("videoName", "a");
        apps.getJSONObject("pura").put("targetApp", "dora").put("videoName", "b.mp4");
        apps.getJSONObject("mood").put("targetApp", "example").put("videoName", "c");
        apps.getJSONObject("keep").put("targetApp", "missing");
        Map<String, InterstitialConfig> configs = InterstitialConfig.read(new StringReader(root.toString()), Locale.ENGLISH);
        assertEquals("DoraMusic", configs.get("pure").appName);
        assertEquals("a.mp4", configs.get("pure").videoName);
        assertEquals("b.mp4", configs.get("pura").videoName);
        assertEquals("com.example.music", configs.get("mood").targetPackage);
        assertEquals("c.mp4", configs.get("mood").videoName);
        assertEquals("3", configs.get("mood").contentId);
        assertNull(configs.get("keep"));
        apps.getJSONObject("pure").put("videoName", "../bad");
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
    }

    @Test public void prefetchAndOverlappingPreviewsUseTheRequestedVideoFiles() throws Exception {
        String firstName = UUID.randomUUID() + ".mp4";
        String secondName = "视频 " + UUID.randomUUID() + ".mp4";
        JSONObject root = sharedConfig().put("videoProbability", 100);
        root.getJSONObject("apps").getJSONObject("pure").put("targetApp", "example").put("videoName", firstName);
        String configJson = root.toString();
        List<String> requestedPaths = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch ready = new CountDownLatch(2);
        AtomicReference<File> first = new AtomicReference<>();
        AtomicReference<File> second = new AtomicReference<>();
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        TestClients.set(new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            if (path.endsWith("config.json") && !path.equals("/default/config.json")) {
                throw new java.io.IOException("Unexpected config path " + path);
            }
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
            InterstitialConfigStore store = new InterstitialConfigStore(Runnable::run, 0);
            store.refresh(Locale.ENGLISH, hostContext("soft.music"));
            assertTrue(firstStarted.await(8, TimeUnit.SECONDS));
            InterstitialVideoCache.prepare(context, firstName, file -> { first.set(file); ready.countDown(); });
            InterstitialVideoCache.prepare(context, secondName, file -> { second.set(file); ready.countDown(); });
            releaseFirst.countDown();
            assertTrue(ready.await(8, TimeUnit.SECONDS));
            assertNotNull(first.get());
            assertNotNull(second.get());
            assertEquals(5L, first.get().length());
            assertEquals(6L, second.get().length());
            assertEquals(first.get(), InterstitialVideoCache.current(context, firstName));
            assertEquals(second.get(), InterstitialVideoCache.current(context, secondName));
            assertEquals(2, requestedPaths.size());
            assertEquals("/default/video/" + firstName, requestedPaths.get(0));
            assertEquals("/default/video/" + Uri.encode(secondName), requestedPaths.get(1));
        } finally {
            releaseFirst.countDown();
            TestClients.set(original);
            if (first.get() != null) first.get().delete();
            if (second.get() != null) second.get().delete();
        }
    }

    @Test public void sourceEventsUseOneStableHostIdentityAndDistinctLogIds() throws Exception {
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch received = new CountDownLatch(3);
        analytics = new InterstitialAnalytics(context, client(sent, received, 200), "https://test.invalid/events", false);
        InterstitialAnalytics.initializeUserId(context, "host-user");
        InterstitialConfig config = readConfig(new StringReader(legacyConfig()), "pure", Locale.ENGLISH);
        InterstitialAnalytics.Page page = analytics.startPage(config, true);
        InterstitialPopupEvents events = new InterstitialPopupEvents(name ->
                analytics.track(page, name, "popup", false));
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
            assertFalse(info.has("content_id"));
            assertEquals("popup", info.getString("impression_id"));
            assertTrue(info.getBoolean("test"));
            assertEquals(i == 0 ? 5 : 4, info.length());
            if (i == 0) assertEquals("image", info.getString("creative_type"));
            else assertFalse(info.has("creative_type"));
            assertFalse(event.has("event_value"));
        }
        assertEquals("show", new JSONObject(sent.get(0)).getString("event_name"));
        assertEquals("click", new JSONObject(sent.get(1)).getString("event_name"));
        assertEquals("close", new JSONObject(sent.get(2)).getString("event_name"));
        assertEquals("popup", new JSONObject(sent.get(2)).getJSONObject("event_info").getString("impression_id"));
        assertFalse(new JSONObject(sent.get(2)).getJSONObject("event_info").has("close_reason"));
    }

    @Test public void initResumesEventsAfterEndpoint404WithoutShowingADialog() throws Exception {
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch failed = new CountDownLatch(1);
        analytics = new InterstitialAnalytics(hostContext("soft.music"), client(sent, failed, 404), "https://test.invalid/events", false);
        InterstitialConfig selected = readConfig(new StringReader(sharedConfig().toString()),
                "pure", Locale.SIMPLIFIED_CHINESE);
        InterstitialAnalytics.Page page = analytics.startPage(selected, false);
        analytics.track(page, "show", "popup", true);
        assertTrue(failed.await(8, TimeUnit.SECONDS));
        idle(analytics);
        analytics.close();
        CountDownLatch retried = new CountDownLatch(1);
        analytics = new InterstitialAnalytics(hostContext("soft.music"), client(sent, retried, 200), "https://test.invalid/events", false);
        Field singleton = InterstitialAnalytics.class.getDeclaredField("instance");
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
        assertEquals("video", new JSONObject(sent.get(1)).getJSONObject("event_info").getString("creative_type"));
        assertFalse(new JSONObject(sent.get(1)).getJSONObject("event_info").has("locale"));
        assertFalse(new JSONObject(sent.get(1)).getJSONObject("event_info").has("language_id"));
    }

    @Test public void sharedContentAppliesToAllFourAppsWithIndependentControlsAndAnyPropertyOrder() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject apps = root.getJSONObject("apps");
        for (Iterator<String> keys = apps.keys(); keys.hasNext();) {
            String appKey = keys.next();
            InterstitialConfig config = readConfig(new StringReader(root.toString()), appKey, Locale.ENGLISH);
            assertNotNull(config);
            assertEquals(apps.getJSONObject(appKey).getString("id"), config.inviteCode);
            assertEquals("Shared copy", config.offerText);
            assertEquals("9", config.contentId);
            assertEquals(10, config.triggerProbability);
        }
        String appsFirst = "{\"apps\":" + root.getJSONObject("apps") + ",\"content\":" + root.getJSONObject("content")
                + ",\"targetApp\":" + root.getJSONObject("targetApp") + ",\"showStatus\":true}";
        assertEquals("Shared copy", readConfig(new StringReader(appsFirst), "keep", Locale.ENGLISH).offerText);
        root.getJSONObject("apps").getJSONObject("pure").put("showStatus", false);
        root.getJSONObject("apps").getJSONObject("pura")
                .put("probability", 7).put("triggerProbability", 4).put("closeTime", 7);
        assertNull(readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH));
        InterstitialConfig pura = readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH);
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
        TestClients.set(new OkHttpClient.Builder().addInterceptor(chain -> {
            String body = requests.incrementAndGet() == 1 ? json : updatedJson;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("test").body(ResponseBody.create(body, null)).build();
        }).build());
        try {
            InterstitialConfigStore store = new InterstitialConfigStore(Runnable::run, 0);
            store.refresh(Locale.ENGLISH);
            assertEquals("en", store.current("pure", Locale.ENGLISH).locale);
            store.refresh(Locale.SIMPLIFIED_CHINESE);
            assertEquals("zh", store.current("pure", Locale.SIMPLIFIED_CHINESE).locale);
            store.refresh(Locale.ENGLISH);
            assertEquals(5, store.current("pure", Locale.ENGLISH).closeSeconds);
            assertEquals(1, requests.get());

            InterstitialConfigStore restarted = new InterstitialConfigStore(Runnable::run, 0);
            restarted.refresh(Locale.ENGLISH);
            assertEquals(8, restarted.current("pure", Locale.ENGLISH).closeSeconds);
            assertEquals(2, requests.get());
        } finally {
            TestClients.set(original);
        }
    }

    @Test public void unsuccessfulFetchCanRetryAndGlobalDisableStillCountsAsSuccess() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        TestClients.set(new OkHttpClient.Builder().addInterceptor(chain -> {
            int attempt = requests.incrementAndGet();
            int code = attempt == 1 ? 503 : 200;
            String json = attempt == 2 ? "{" : "{\"showStatus\":false}";
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("test").body(ResponseBody.create(json, null)).build();
        }).build());
        try {
            InterstitialConfigStore store = new InterstitialConfigStore(Runnable::run, 0);
            for (int attempt = 0; attempt < 4; attempt++) {
                store.refresh(Locale.ENGLISH);
                assertNull(store.current("pure", Locale.ENGLISH));
            }
            assertEquals(3, requests.get());
            new InterstitialConfigStore(Runnable::run, 0).refresh(Locale.ENGLISH);
            assertEquals(4, requests.get());
        } finally {
            TestClients.set(original);
        }
    }

    @Test public void configTimeout404InvalidJsonAndOversizeResponseLeaveDisplayUnavailable() throws Exception {
        String valid = sharedConfig().toString();
        String oversized = valid + new String(new char[65 * 1024]).replace('\0', ' ');
        String[] responses = {valid, "{", "{\"showStatus\":true,\"apps\":[]}", oversized, valid};
        AtomicInteger requests = new AtomicInteger();
        OkHttpClient original = OkHttpClientStore.INSTANCE.getClient();
        TestClients.set(new OkHttpClient.Builder().addInterceptor(chain -> {
            int index = requests.getAndIncrement();
            if (index == 0) throw new SocketTimeoutException("Simulated timeout");
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(index == 1 ? 404 : 200).message("test")
                    .body(ResponseBody.create(responses[index - 1], null)).build();
        }).build());
        try {
            InterstitialConfigStore store = new InterstitialConfigStore(Runnable::run, 0);
            for (int i = 0; i < responses.length; i++) {
                store.refresh(Locale.ENGLISH);
                assertNull(store.current("pure", Locale.ENGLISH));
            }
            store.refresh(Locale.ENGLISH);
            assertNotNull(store.current("pure", Locale.ENGLISH));
            assertEquals(6, requests.get());
        } finally {
            TestClients.set(original);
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
        analytics = new InterstitialAnalytics(hostContext("soft.music"), http, "https://test.invalid/events", false);
        InterstitialConfig config = readConfig(new StringReader(legacyConfig()), "pure", Locale.ENGLISH);
        analytics.track(analytics.startPage(config, false), "show", "ack-test", false);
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
        analytics = new InterstitialAnalytics(hostContext("soft.music"), http, "https://test.invalid/events", false);
        InterstitialConfig config = readConfig(new StringReader(legacyConfig()), "pure", Locale.ENGLISH);
        analytics.track(analytics.startPage(config, false), "show", "malformed-ack", false);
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
        // Keep the crop activity from starting a interstitial fetch through an observer from another test.
        TimeZone previousZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        TestWindow.prepare();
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
        TestClients.set(new OkHttpClient.Builder().addInterceptor(chain ->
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
            TestClients.set(original);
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

        Map<String, InterstitialConfig> configs = InterstitialConfig.read(new StringReader(root.toString()), Locale.ENGLISH);
        assertEquals("pure", InterstitialConfig.forHost(configs, oldHost).appKey);
        assertEquals("new-channel", InterstitialConfig.forHost(configs, newHost).appKey);
        assertEquals("7300", InterstitialConfig.forHost(configs, newHost).inviteCode);
        assertNull(InterstitialConfig.forHost(configs, "com.example.unrelated"));

        apps.getJSONObject("pure").put("packageHint", "player");
        configs = InterstitialConfig.read(new StringReader(root.toString()), Locale.ENGLISH);
        assertNull(InterstitialConfig.forHost(configs, newHost));
        remote.put("packageHint", "   ");
        apps.getJSONObject("pure").remove("packageHint");
        configs = InterstitialConfig.read(new StringReader(root.toString()), Locale.ENGLISH);
        assertNull(InterstitialConfig.forHost(configs, oldHost));
        assertNull(InterstitialConfig.forHost(configs, newHost));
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
            analytics = new InterstitialAnalytics(host, client(sent, received, 200), "https://test.invalid/events", false);
            InterstitialConfig selected = readConfig(new StringReader(config.toString()), appKey, Locale.ENGLISH);
            InterstitialAnalytics.Page page = analytics.startPage(selected, false);
            InterstitialPopupEvents events = new InterstitialPopupEvents(name -> analytics.track(page, name, "popup", true));
            events.shown(); events.clicked(); events.dismissed();
            assertTrue(received.await(8, TimeUnit.SECONDS));
            idle(analytics);
            for (int index = offset; index < offset + 3; index++) {
                JSONObject info = new JSONObject(sent.get(index)).getJSONObject("event_info");
                assertEquals(host.getPackageName(), info.getString("reporter_app"));
                assertEquals(app.getString("id"), info.getString("invite_code"));
                assertFalse(info.has("content_id"));
                assertEquals("popup", info.getString("impression_id"));
                if (index == offset) assertEquals("video", info.getString("creative_type"));
                assertEquals(index == offset ? 4 : 3, info.length());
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
            analytics = new InterstitialAnalytics(hostContext("soft.music"), client(sent, received, 200),
                    "https://test.invalid/events", false);
            InterstitialConfig selected = readConfig(new StringReader(root.toString()), "pure", devices[i]);
            assertNotNull(selected);
            InterstitialAnalytics.Page page = analytics.startPage(selected, false);
            InterstitialPopupEvents events = new InterstitialPopupEvents(name ->
                    analytics.track(page, name, "language-popup", false));
            events.shown(); events.clicked(); events.dismissed();
            assertTrue(received.await(8, TimeUnit.SECONDS));
            idle(analytics);
            assertEquals(3, sent.size());
            for (String payload : sent) {
                JSONObject info = new JSONObject(payload).getJSONObject("event_info");
                assertEquals("1000", info.getString("invite_code"));
                assertFalse(info.has("content_id"));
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
        analytics = new InterstitialAnalytics(host, client(new ArrayList<>(), new CountDownLatch(0), 200), "https://test.invalid/events", false);
        InterstitialConfig pura = readConfig(new StringReader(root.toString()), "pura", Locale.ENGLISH);
        InterstitialConfig pure = readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH);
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
        assertEquals(20261130, InterstitialSchedule.beijingDate(beforeMidnight));
        assertEquals(20261201, InterstitialSchedule.beijingDate(afterMidnight));

        assertNull(InterstitialDailyDraw.select(context, "pure", "rejected-user", 50, beforeMidnight));
        assertNull(InterstitialDailyDraw.select(context, "pure", "rejected-user", 1, beforeMidnight));
        assertNotNull(InterstitialDailyDraw.select(context, "pure", "rejected-user", 1, afterMidnight));
    }

    @Test public void dailyLimitDefaultsToOneAndRejectsInvalidValues() throws Exception {
        JSONObject root = sharedConfig();
        JSONObject app = root.getJSONObject("apps").getJSONObject("pure");
        assertEquals(1, readConfig(new StringReader(root.toString()), "pure", Locale.ENGLISH).dailyLimit);
        for (Object bad : new Object[]{0, -1, 1.5, "2", JSONObject.NULL}) {
            app.put("dailyLimit", bad);
            assertNull(InterstitialConfig.read(new StringReader(root.toString()), Locale.ENGLISH).get("pure"));
        }
    }

    @Test public void dailyLimitSurvivesReloadAndResetsAtBeijingMidnight() {
        SharedPreferences prefs = context.getSharedPreferences("ucrop_display_state", 0);
        prefs.edit().clear().commit();
        long now = 1796054399000L;
        String key = okio.ByteString.encodeUtf8("pure:legacy").sha256().hex();
        prefs.edit().putLong(key, InterstitialSchedule.beijingDate(now) * 10L + 3).commit();
        assertNull(InterstitialDailyDraw.select(context, "pure", "legacy", 1, 1, now));
        InterstitialDailyDraw first = InterstitialDailyDraw.select(context, "pure", "legacy", 1, 2, now);
        InterstitialDailyDraw concurrent = InterstitialDailyDraw.select(context, "pure", "legacy", 1, 2, now);
        assertTrue(first.claim(now));
        assertFalse(concurrent.claim(now));
        first.release();
        first.release();
        assertNull(InterstitialDailyDraw.select(context, "pure", "legacy", 1, 1, now));
        assertTrue(concurrent.claim(now));
        assertNull(InterstitialDailyDraw.select(new ContextWrapper(context), "pure", "legacy", 1, 2, now));
        assertNotNull(InterstitialDailyDraw.select(context, "other", "legacy", 1, 2, now));
        assertNotNull(InterstitialDailyDraw.select(context, "pure", "other", 1, 2, now));
        assertTrue(InterstitialDailyDraw.select(context, "pure", "legacy", 1, 2, now + 1000).claim(now + 1000));
        assertTrue(InterstitialDailyDraw.select(context, "pure", "legacy", 1, 2, now + 1000).claim(now + 1000));
        assertNull(InterstitialDailyDraw.select(context, "pure", "legacy", 1, 2, now + 1000));
    }

    @Test public void selectedUserCanRetryFailedDisplayButCannotShowTwiceOnTheSameDay() {
        context.getSharedPreferences("ucrop_display_state", Context.MODE_PRIVATE).edit().clear().commit();
        long now = 1796054399000L;
        InterstitialDailyDraw first = InterstitialDailyDraw.select(context, "pure", "selected-user", 1, now);
        assertNotNull(first);
        InterstitialDailyDraw second = InterstitialDailyDraw.select(context, "pure", "selected-user", 50, now);
        assertNotNull(second);
        assertTrue(first.claim(now));
        assertFalse(second.claim(now));
        first.release();
        assertTrue(second.claim(now));
        assertNull(InterstitialDailyDraw.select(new ContextWrapper(context), "pure", "selected-user", 1, now));
        assertNotNull(InterstitialDailyDraw.select(context, "pure", "another-user", 1, now));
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

    private static InterstitialConfig readConfig(StringReader input, String appKey, Locale locale) throws Exception {
        return InterstitialConfig.read(input, locale).get(appKey);
    }

    private String legacyConfig() throws Exception {
        JSONObject root = TestCampaign.create();
        JSONObject content = root.getJSONObject("content").put("id", 2).put("en", "Hello").put("zh", "你好");
        content.getJSONObject("ui").getJSONObject("en").put("appName", "DoraMusic");
        content.getJSONObject("ui").getJSONObject("zh").put("appName", "DoraMusic");
        JSONObject pure = root.getJSONObject("apps").getJSONObject("pure");
        pure.put("probability", 1).put("content", content).remove("triggerProbability");
        return new JSONObject().put("showStatus", true).put("pure", pure).toString();
    }

    private JSONObject sharedConfig() throws Exception {
        JSONObject root = TestCampaign.create();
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

    private void idle(InterstitialAnalytics target) throws Exception {
        for (String name : new String[]{"writer", "sender"}) {
            Field field = InterstitialAnalytics.class.getDeclaredField(name);
            field.setAccessible(true);
            ((ExecutorService) field.get(target)).submit(() -> { }).get(5, TimeUnit.SECONDS);
        }
    }
}
