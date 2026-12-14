package com.yalantis.ucrop;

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
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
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
public class PromotionDialogTest {
    private boolean stressPreview;
    private boolean englishPreview;
    private boolean productionDraw;
    private boolean outsideWindow;
    private boolean clockChange;

    @Test public void localEnglishPreviewUsesOnlyRemoteEnglishCopy() throws Exception {
        englishPreview = true;
        PromotionHostActivity.previewLocale = java.util.Locale.ENGLISH;
        try { exercise(false); }
        finally { PromotionHostActivity.previewLocale = java.util.Locale.SIMPLIFIED_CHINESE; }
    }

    @Test public void nightModeLargeTextAndLongCopyKeepActionsVisible() throws Exception {
        stressPreview = true;
        PromotionHostActivity.previewFontScale = 1.5f;
        PromotionHostActivity.previewNight = true;
        try { exercise(false); }
        finally {
            PromotionHostActivity.previewFontScale = 1f;
            PromotionHostActivity.previewNight = false;
        }
    }
    @Test public void localChinesePreviewUsesProductionFlowWithoutMaterialAndClosesOnPause() throws Exception {
        exercise(false);
        exercise(true);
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

    @Test public void mainlandTimeZoneSkipsPreviewBeforeCreatingSession() {
        TimeZone originalZone = TimeZone.getDefault();
        OkHttpClient originalClient = OkHttpClientStore.INSTANCE.getClient();
        OkHttpClientStore.INSTANCE.setClient(new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new IOException("Unexpected request from a blocked time zone");
        }).build());
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try (ActivityScenario<PromotionHostActivity> scenario = ActivityScenario.launch(PromotionHostActivity.class)) {
            scenario.onActivity(activity -> {
                UCropDialog.init(activity);
                UCropDialog.showPreview(activity);
                UCropDialog.showPreview(activity);
                assertNull(activity.getWindow().getDecorView().getTag(R.id.ucrop_promotion_session));
            });
        } finally {
            TimeZone.setDefault(originalZone);
            OkHttpClientStore.INSTANCE.setClient(originalClient);
        }
    }

    private void exercise(boolean appcompat) throws Exception {
        String json;
        try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open("promotion_preview.json")) {
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int count;
            while ((count = input.read(chunk)) != -1) buffer.write(chunk, 0, count);
            json = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
        JSONObject root = new JSONObject(json);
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
            settings.put("id", 7100).put("packageHint", "remote.host")
                    .put("probability", 1).put("triggerProbability", 10);
            settings.put("targetApp", new JSONObject().put("appName", "Study Notes")
                    .put("packageName", "com.example.notes")
                    .put("iconUrl", "https://test.invalid/promotion-icon.png")
                    .put("artUrl", "https://test.invalid/promotion-art.png"));
            apps.remove("pure");
            apps.put(appKey, settings);
            Field random = UCropDialog.class.getDeclaredField("TRIGGER_RANDOM");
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
        byte[] artwork = productionDraw ? testArtwork() : null;
        PromotionConfigStore configStore = resetConfigCache();
        AtomicInteger requests = new AtomicInteger();
        OkHttpClient previous = OkHttpClientStore.INSTANCE.getClient();
        // All responses stay local, including analytics. No production config or events are written.
        OkHttpClient localClient = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            boolean isConfig = path.endsWith("config.json");
            if (isConfig) requests.incrementAndGet();
            ResponseBody body = artwork != null && (path.endsWith("promotion-icon.png") || path.endsWith("promotion-art.png"))
                    ? ResponseBody.create(artwork, MediaType.get("image/png"))
                    : ResponseBody.create(isConfig ? responseConfig : "{\"ok\":true,\"inserted\":false}", MediaType.get("application/json"));
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("local preview").body(body).build();
        }).build();
        OkHttpClientStore.INSTANCE.setClient(localClient);
        Field singleton = PromotionAnalytics.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        PromotionAnalytics previousAnalytics = (PromotionAnalytics) singleton.get(null);
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context reporter = productionDraw ? PromotionHostActivity.pureHost(target) : target;
        PromotionAnalytics localAnalytics = new PromotionAnalytics(reporter, localClient, "https://test.invalid/events", false);
        singleton.set(null, localAnalytics);
        Intent intent = new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(),
                PromotionHostActivity.class).putExtra("appcompat", appcompat).putExtra("production", productionDraw);
        TimeZone originalZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        try (ActivityScenario<PromotionHostActivity> scenario = ActivityScenario.launch(intent)) {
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
                            && configStore.current(appKey, PromotionHostActivity.previewLocale) != null) {
                        ready.set(true);
                        if (productionTrigger != null) {
                            UCropDialog.showIfEligible(activity, "pure");
                            assertNull("Production must respect the configured host channel", dialog(activity));
                            productionTrigger.setSeed(1L); // First nextInt(10) is 5.
                            UCropDialog.show(activity);
                            assertNull("Missing the trigger draw must leave the dialog closed", dialog(activity));
                            productionTrigger.setSeed(0L); // First nextInt(10) is 0.
                            UCropDialog.show(activity);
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
                assertNull("Expected no promotion outside the Beijing window", shown.get());
                return;
            }
            assertNotNull("Expected the promotion to open during the show call", shown.get());
            if (clockChange) {
                scenario.onActivity(activity -> {
                    Object session = activity.getWindow().getDecorView().getTag(R.id.ucrop_promotion_session);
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
                assertFalse(dialog.findViewById(R.id.ucrop_promotion_cancel).isEnabled());
                assertEquals(englishPreview ? "More music. Fewer interruptions." : "好音乐，值得少一点打扰", ((TextView) dialog.findViewById(R.id.ucrop_promotion_headline)).getText().toString());
                assertEquals(englishPreview ? "More features · Fewer ads · Beautiful design" : "更多功能  ·  更少广告  ·  更美界面", ((TextView) dialog.findViewById(R.id.ucrop_promotion_benefits)).getText().toString());
                assertTrue(dialog.findViewById(R.id.ucrop_promotion_root).getClipToOutline());
                assertTrue(dialog.findViewById(R.id.ucrop_promotion_install).isShown());
                android.graphics.Rect visible = new android.graphics.Rect();
                android.view.View button = dialog.findViewById(R.id.ucrop_promotion_install);
                assertTrue(button.getGlobalVisibleRect(visible));
                assertEquals("The complete install action must remain visible", button.getHeight(), visible.height());
            });
            if (!stressPreview) {
                SystemClock.sleep(3300);
                scenario.onActivity(activity -> assertFalse(shown.get().findViewById(R.id.ucrop_promotion_cancel).isEnabled()));
                SystemClock.sleep(2000);
                scenario.onActivity(activity -> assertEquals(englishPreview ? "Maybe later" : "下次再说", ((TextView) shown.get()
                        .findViewById(R.id.ucrop_promotion_cancel)).getText().toString()));
            }
            if (productionDraw) {
                scenario.onActivity(activity -> {
                    Dialog dialog = shown.get();
                    assertEquals("Study Notes", ((TextView) dialog.findViewById(R.id.ucrop_promotion_app_name)).getText().toString());
                    Object session = activity.getWindow().getDecorView().getTag(R.id.ucrop_promotion_session);
                    Uri link = (Uri) sessionField(session, "mPlayUri");
                    assertEquals("com.example.notes", link.getQueryParameter("id"));
                    assertNotNull(link.getQueryParameter("referrer"));
                    for (int id : new int[]{R.id.ucrop_promotion_icon, R.id.ucrop_promotion_art}) {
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
                assertTrue("Expected to call show again with the recreated window focused", called.get());
            }
        } finally {
            TimeZone.setDefault(originalZone);
            singleton.set(null, previousAnalytics);
            localAnalytics.close();
            OkHttpClientStore.INSTANCE.setClient(previous);
        }
    }

    private static byte[] testArtwork() {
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

    private PromotionConfigStore resetConfigCache() throws Exception {
        Field config = UCropDialog.class.getDeclaredField("CONFIG");
        config.setAccessible(true);
        PromotionConfigStore store = (PromotionConfigStore) config.get(null);
        Field snapshot = PromotionConfigStore.class.getDeclaredField("snapshot");
        snapshot.setAccessible(true);
        snapshot.set(store, null);
        return store;
    }

    private static Dialog dialog(PromotionHostActivity activity) {
        Object session = activity.getWindow().getDecorView().getTag(R.id.ucrop_promotion_session);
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
