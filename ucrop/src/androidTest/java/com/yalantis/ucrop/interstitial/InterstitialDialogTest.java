package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.R;
import com.yalantis.ucrop.OkHttpClientStore;
import com.yalantis.ucrop.UCropDialog;
import com.yalantis.ucrop.TestClients;

import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.SystemClock;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.IOException;
import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Random;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class InterstitialDialogTest {
    private boolean stressPreview;
    private boolean englishPreview;
    private boolean productionDraw;
    private boolean outsideWindow;
    private boolean clockChange;

    @Test public void localEnglishPreviewUsesOnlyRemoteEnglishCopy() throws Exception {
        englishPreview = true;
        InterstitialHostActivity.previewLocale = java.util.Locale.ENGLISH;
        try { exercise(false); }
        finally { InterstitialHostActivity.previewLocale = java.util.Locale.SIMPLIFIED_CHINESE; }
    }

    @Test public void nightModeLargeTextAndLongCopyKeepActionsVisible() throws Exception {
        stressPreview = true;
        InterstitialHostActivity.previewFontScale = 1.5f;
        InterstitialHostActivity.previewNight = true;
        try { exercise(false); }
        finally {
            InterstitialHostActivity.previewFontScale = 1f;
            InterstitialHostActivity.previewNight = false;
        }
    }
    @Test public void localChinesePreviewUsesProductionFlowWithoutMaterialAndClosesOnPause() throws Exception {
        exercise(false);
        exercise(true);
    }

    private boolean allowSecond;

    @Test public void dailyLimitTwoAllowsSecondWindowAndBlocksThird() throws Exception {
        productionDraw = true;
        allowSecond = true;
        exercise(false);
    }

    @Test public void productionRetriesAfterTriggerMissButDoesNotRepeatAfterDisplay() throws Exception {
        productionDraw = true;
        exercise(false);
    }

    @Test public void showSkipsReadyConfigOutsideBeijingWindow() throws Exception {
        outsideWindow = true;
        exercise(false);
    }

    @Test public void openDialogClosesWhenDeviceEntersBlockedTimeZone() throws Exception {
        clockChange = true;
        exercise(false);
    }

    @Test public void mainlandTimeZoneSkipsPreviewBeforeCreatingSession() throws IOException {
        TestWindow.prepare();
        TimeZone originalZone = TimeZone.getDefault();
        OkHttpClient originalClient = OkHttpClientStore.INSTANCE.getClient();
        TestClients.set(new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new IOException("Unexpected request from a blocked time zone");
        }).build());
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try (ActivityScenario<InterstitialHostActivity> scenario = ActivityScenario.launch(InterstitialHostActivity.class)) {
            scenario.onActivity(activity -> {
                UCropDialog.init(activity);
                assertFalse(UCropDialog.canShow(activity));
                UCropDialog.showPreview(activity);
                UCropDialog.showPreview(activity);
                assertNull(activity.getWindow().getDecorView().getTag(R.id.ucrop_interstitial_session));
            });
        } finally {
            TimeZone.setDefault(originalZone);
            TestClients.set(originalClient);
        }
    }

    private void exercise(boolean appcompat) throws Exception {
        TestWindow.prepare();
        JSONObject root = TestCampaign.create();
        root.put("videoProbability", 0);
        JSONObject apps = root.getJSONObject("apps");
        JSONObject settings = apps.getJSONObject("pure");
        String appKey = productionDraw ? "downloaded-channel" : "pure";
        SimpleDateFormat beijingTime = new SimpleDateFormat("HH:mm", Locale.ROOT);
        beijingTime.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        long now = System.currentTimeMillis();
        long start = outsideWindow ? now + 3_600_000 : now - 3_600_000;
        long end = outsideWindow ? now + 7_200_000 : now + 3_600_000;
        settings.put("showTime", beijingTime.format(new Date(start)) + "-" + beijingTime.format(new Date(end)));
        final Random productionTrigger;
        if (productionDraw) {
            if (allowSecond) settings.put("dailyLimit", 2);
            settings.put("id", 7100).put("packageHint", "remote.host")
                    .put("probability", 1).put("triggerProbability", 10);
            settings.put("targetApp", new JSONObject().put("appName", "Study Notes")
                    .put("packageName", "com.example.notes")
                    .put("iconUrl", "https://test.invalid/interstitial-icon.png")
                    .put("artUrl", "https://test.invalid/interstitial-art.png"));
            apps.remove("pure");
            apps.put(appKey, settings);
            Field random = InterstitialController.class.getDeclaredField("TRIGGER_RANDOM");
            random.setAccessible(true);
            productionTrigger = (Random) random.get(null);
        } else {
            productionTrigger = null;
        }
        if (stressPreview) {
            StringBuilder longCopy = new StringBuilder();
            for (int i = 0; i < 30; i++) longCopy.append("发现新歌、收藏歌单、播放本地音乐。");
            root.getJSONObject("content").getJSONObject("description").put("zh", longCopy);
            // Keep the normal countdown long enough to test cleanup while it is still locked.
            settings.put("closeTime", 10);
        }
        String responseConfig = root.toString();
        byte[] artwork = testArtwork();
        InterstitialConfigStore configStore = resetConfigCache();
        AtomicInteger requests = new AtomicInteger();
        OkHttpClient previous = OkHttpClientStore.INSTANCE.getClient();
        // All responses stay local, including analytics. No production config or events are written.
        OkHttpClient localClient = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            boolean isConfig = path.endsWith("config.json");
            if (isConfig) requests.incrementAndGet();
            ResponseBody body = path.endsWith(".png")
                    ? ResponseBody.create(artwork, MediaType.get("image/png"))
                    : ResponseBody.create(isConfig ? responseConfig : "{\"ok\":true,\"inserted\":false}", MediaType.get("application/json"));
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("local preview").body(body).build();
        }).build();
        TestClients.set(localClient);
        Field singleton = InterstitialAnalytics.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        InterstitialAnalytics previousAnalytics = (InterstitialAnalytics) singleton.get(null);
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context reporter = productionDraw ? InterstitialHostActivity.pureHost(target) : target;
        InterstitialAnalytics localAnalytics = new InterstitialAnalytics(reporter, localClient, "https://test.invalid/events", false);
        singleton.set(null, localAnalytics);
        Intent intent = new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),
                InterstitialHostActivity.class).putExtra("appcompat", appcompat).putExtra("production", productionDraw);
        TimeZone originalZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        try (ActivityScenario<InterstitialHostActivity> scenario = ActivityScenario.launch(intent)) {
            scenario.onActivity(activity -> {
                UCropDialog.init(activity, productionDraw ? UUID.randomUUID().toString() : null);
                UCropDialog.init(activity);
            });
            AtomicReference<Dialog> shown = new AtomicReference<>();
            AtomicBoolean ready = new AtomicBoolean();
            long deadline = SystemClock.uptimeMillis() + 5000;
            while (!ready.get() && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity(activity -> {
                    if (activity.hasWindowFocus()
                            && configStore.current(appKey, InterstitialHostActivity.previewLocale) != null) {
                        if (productionDraw && !allowSecond
                                && InterstitialImages.current(configStore.current(appKey, InterstitialHostActivity.previewLocale)) == null) {
                            return;
                        }
                        ready.set(true);
                        if (productionTrigger != null) {
                            UCropDialog.showIfEligible(activity, "pure");
                            assertNull("Production must respect the configured host channel", dialog(activity));
                            productionTrigger.setSeed(1L); // First nextInt(10) is 5.
                            assertFalse(UCropDialog.canShow(activity));
                            productionTrigger.setSeed(1L);
                            UCropDialog.show(activity);
                            assertNull("Missing the trigger draw must leave the dialog closed", dialog(activity));
                            productionTrigger.setSeed(0L); // First nextInt(10) is 0.
                            if (!allowSecond) {
                                assertTrue(UCropDialog.canShow(activity));
                                assertNull(dialog(activity));
                                productionTrigger.setSeed(1L); // A second draw would incorrectly skip.
                                assertTrue(UCropDialog.canShow(activity));
                            }
                            UCropDialog.show(activity);
                            if (!allowSecond) {
                                assertTrue(dialog(activity).isShowing());
                                assertFalse(UCropDialog.canShow(activity));
                            }
                        } else {
                            UCropDialog.showPreview(activity);
                        }
                        shown.set(dialog(activity));
                    }
                });
                SystemClock.sleep(50);
            }
            assertTrue("Expected the localized configuration and active window", ready.get());
            assertEquals(1, requests.get());
            if (outsideWindow) {
                assertNull("Expected no interstitial outside the Beijing window", shown.get());
                return;
            }
            while (shown.get() == null && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity(activity -> shown.set(dialog(activity)));
                SystemClock.sleep(30);
            }
            assertNotNull("Expected the interstitial after artwork was ready", shown.get());
            if (clockChange) {
                scenario.onActivity(activity -> {
                    Object session = activity.getWindow().getDecorView().getTag(R.id.ucrop_interstitial_session);
                    BroadcastReceiver receiver = (BroadcastReceiver) sessionField(session, "mClockReceiver");
                    assertNotNull(receiver);
                    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
                    receiver.onReceive(activity, new Intent(Intent.ACTION_TIMEZONE_CHANGED));
                    assertFalse(shown.get().isShowing());
                    assertNull(sessionField(session, "mClockReceiver"));
                });
                return;
            }
            scenario.onActivity(activity -> {
                Dialog dialog = shown.get();
                assertTrue(dialog.isShowing());
                assertFalse(dialog.findViewById(R.id.ucrop_interstitial_cancel).isEnabled());
                assertEquals(englishPreview ? "More music. Fewer interruptions." : "好音乐，值得少一点打扰", ((TextView) dialog.findViewById(R.id.ucrop_interstitial_headline)).getText().toString());
                assertEquals(englishPreview ? "More features · Fewer ads · Beautiful design" : "更多功能  ·  更少广告  ·  更美界面", ((TextView) dialog.findViewById(R.id.ucrop_interstitial_benefits)).getText().toString());
                assertTrue(dialog.findViewById(R.id.ucrop_interstitial_root).getClipToOutline());
                assertTrue(dialog.findViewById(R.id.ucrop_interstitial_install).isShown());
                android.graphics.Rect visible = new android.graphics.Rect();
                android.view.View button = dialog.findViewById(R.id.ucrop_interstitial_install);
                assertTrue(button.getGlobalVisibleRect(visible));
                assertEquals("The complete install action must remain visible", button.getHeight(), visible.height());
            });
            if (!stressPreview) {
                SystemClock.sleep(3300);
                scenario.onActivity(activity -> assertFalse(shown.get().findViewById(R.id.ucrop_interstitial_cancel).isEnabled()));
                SystemClock.sleep(2000);
                scenario.onActivity(activity -> assertEquals(englishPreview ? "Maybe later" : "下次再说", ((TextView) shown.get()
                        .findViewById(R.id.ucrop_interstitial_cancel)).getText().toString()));
            }
            if (productionDraw) {
                scenario.onActivity(activity -> {
                    Dialog dialog = shown.get();
                    assertEquals("Study Notes", ((TextView) dialog.findViewById(R.id.ucrop_interstitial_app_name)).getText().toString());
                    Object session = activity.getWindow().getDecorView().getTag(R.id.ucrop_interstitial_session);
                    Uri link = (Uri) sessionField(session, "mPlayUri");
                    assertEquals("com.example.notes", link.getQueryParameter("id"));
                    assertNotNull(link.getQueryParameter("referrer"));
                    for (int id : new int[]{R.id.ucrop_interstitial_icon, R.id.ucrop_interstitial_art}) {
                        ImageView image = dialog.findViewById(id);
                        assertTrue("Expected downloaded artwork for " + id, image.getDrawable() instanceof BitmapDrawable);
                        assertEquals(Color.MAGENTA, ((BitmapDrawable) image.getDrawable()).getBitmap().getPixel(0, 0));
                    }
                });
            }
            if (!appcompat) {
                try (java.io.FileOutputStream output = new java.io.FileOutputStream(new java.io.File(
                        InstrumentationRegistry.getInstrumentation().getTargetContext().getFilesDir(),
                        stressPreview ? "promotion_zh_night_large_text.png" : englishPreview ? "promotion_en_preview.png" : "promotion_zh_preview.png"))) {
                    InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot()
                            .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
                }
            }
            scenario.moveToState(Lifecycle.State.CREATED);
            scenario.onActivity(activity -> assertFalse(shown.get().isShowing()));
            scenario.moveToState(Lifecycle.State.RESUMED);
            scenario.onActivity(activity -> assertNull(dialog(activity)));
            if (productionTrigger != null) {
                if (allowSecond) {
                    scenario.recreate();
                    AtomicReference<Dialog> second = new AtomicReference<>();
                    AtomicBoolean requested = new AtomicBoolean();
                    long until = SystemClock.uptimeMillis() + 5000;
                    while (second.get() == null && SystemClock.uptimeMillis() < until) {
                        scenario.onActivity(activity -> {
                            if (activity.hasWindowFocus() && requested.compareAndSet(false, true)) {
                                productionTrigger.setSeed(0L);
                                UCropDialog.show(activity);
                            }
                            second.set(dialog(activity));
                        });
                        SystemClock.sleep(40);
                    }
                    assertNotNull("Expected second display", second.get());
                    scenario.moveToState(Lifecycle.State.CREATED);
                    scenario.moveToState(Lifecycle.State.RESUMED);
                }
                scenario.recreate();
                AtomicBoolean called = new AtomicBoolean();
                long focusDeadline = SystemClock.uptimeMillis() + 5000;
                while (!called.get() && SystemClock.uptimeMillis() < focusDeadline) {
                    scenario.onActivity(activity -> {
                        if (!activity.hasWindowFocus()) return;
                        productionTrigger.setSeed(0L);
                        UCropDialog.show(activity);
                        assertNull(dialog(activity));
                        called.set(true);
                    });
                    SystemClock.sleep(50);
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                scenario.onActivity(activity -> assertNull(dialog(activity)));
                assertTrue("Expected to call show again with the recreated window focused", called.get());
            }
        } finally {
            TimeZone.setDefault(originalZone);
            singleton.set(null, previousAnalytics);
            localAnalytics.close();
            TestClients.set(previous);
        }
    }

    static byte[] testArtwork() {
        Bitmap bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        try {
            bitmap.eraseColor(Color.MAGENTA);
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
            return output.toByteArray();
        } finally {
            bitmap.recycle();
        }
    }

    private InterstitialConfigStore resetConfigCache() throws Exception {
        Field config = InterstitialController.class.getDeclaredField("CONFIG");
        config.setAccessible(true);
        InterstitialConfigStore store = (InterstitialConfigStore) config.get(null);
        Field snapshot = InterstitialConfigStore.class.getDeclaredField("snapshot");
        snapshot.setAccessible(true);
        snapshot.set(store, null);
        return store;
    }

    private static Dialog dialog(InterstitialHostActivity activity) {
        Object session = activity.getWindow().getDecorView().getTag(R.id.ucrop_interstitial_session);
        if (session == null) return null;
        Dialog dialog = (Dialog) sessionField(session, "mDialog");
        return dialog != null && dialog.isShowing() ? dialog : null;
    }

    private static Object sessionField(Object session, String name) {
        try {
            Field field = session.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(session);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
}
