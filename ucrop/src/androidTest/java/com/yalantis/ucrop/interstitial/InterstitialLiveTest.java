package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.R;
import com.yalantis.ucrop.OkHttpClientStore;
import com.yalantis.ucrop.UCropDialog;
import com.yalantis.ucrop.TestClients;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageView;
import android.widget.VideoView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.Assume;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.*;
import static org.junit.Assert.*;

/** Opt in with -e livePromo true. Only R2 asset reads are sent to the network. */
public class InterstitialLiveTest {
    @Test public void pureImage() throws Exception { run("pure","soft.music","d1.mp4",false); }
    @Test public void pureVideo() throws Exception { run("pure","soft.music","d1.mp4",true); }
    @Test public void puraImage() throws Exception { run("pura","pura","t2.mp4",false); }
    @Test public void puraVideo() throws Exception { run("pura","pura","t2.mp4",true); }
    @Test public void moodImage() throws Exception { run("mood","tunes.music","d1.mp4",false); }
    @Test public void moodVideo() throws Exception { run("mood","tunes.music","d1.mp4",true); }
    @Test public void keepImage() throws Exception { run("keep","pro.music","t1.mp4",false); }
    @Test public void keepVideo() throws Exception { run("keep","pro.music","t1.mp4",true); }

    private static Field field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Object value(Object obj, String name) {
        try { return field(obj.getClass(), name).get(obj); }
        catch (Exception e) { throw new AssertionError(e); }
    }

    private static Object session(InterstitialHostActivity a) {
        return a.getWindow().getDecorView().getTag(R.id.ucrop_interstitial_session);
    }

    interface Check { boolean ready(InterstitialHostActivity a); }

    private void await(ActivityScenario<InterstitialHostActivity> scenario, String stage, int seconds, Check check) {
        long end = SystemClock.elapsedRealtime() + 1000L * seconds;
        boolean[] ok = {false};
        do {
            scenario.onActivity(a -> ok[0] = check.ready(a));
            if (ok[0]) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < end);
        fail("Timed out: " + stage);
    }

    private void run(String key, String hint, String file, boolean video) throws Exception {
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("livePromo")));
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String host = "test." + hint + ".host";
        String pkg = file.startsWith("d") ? "com.xianban.dora.music" : "com.xianban.tetris";
        String label = key + (video ? "-video" : "-image");
        TimeZone oldZone = TimeZone.getDefault();
        OkHttpClient oldClient = OkHttpClientStore.INSTANCE.getClient();
        Field instance = field(InterstitialAnalytics.class, "instance");
        Object oldAnalytics = instance.get(null);
        InterstitialConfigStore store = (InterstitialConfigStore) field(InterstitialController.class, "CONFIG").get(null);
        field(InterstitialConfigStore.class, "snapshot").set(store, null);
        field(InterstitialConfigStore.class, "retryAt").setLong(store, 0);
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request req = chain.request();
            if (req.url().host().equals("test.invalid")) {
                return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200)
                        .message("local").body(ResponseBody.create("{\"ok\":true,\"inserted\":true}", null)).build();
            }
            if (!req.method().equals("GET") || !req.url().toString().startsWith(InterstitialConfigStore.ROOT.toString()))
                throw new IOException("Unexpected endpoint");
            Response response = chain.proceed(req);
            android.util.Log.i("MediaLive", label + " " + req.url().encodedPath() + " " + response.code());
            if (!req.url().encodedPath().endsWith("/config.json")) return response;
            try {
                JSONObject root = new JSONObject(response.body().string());
                SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.ROOT);
                fmt.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
                long now = System.currentTimeMillis();
                root.put("videoProbability", video ? 100 : 0);
                root.getJSONObject("apps").getJSONObject(key).put("probability", 1).put("triggerProbability", 1)
                        .put("showTime", fmt.format(new Date(now-3600000))+"-"+fmt.format(new Date(now+3600000)));
                return response.newBuilder().body(ResponseBody.create(root.toString(), null)).build();
            } catch (Exception e) { throw new IOException(e); }
        }).build();
        InterstitialAnalytics analytics = new InterstitialAnalytics(new android.content.ContextWrapper(ctx) {
            @Override public String getPackageName() { return host; }
        },client,"https://test.invalid/events",false);
        instance.set(null, analytics);
        TestClients.set(client);
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        Intent intent = new Intent(ctx, InterstitialHostActivity.class).putExtra("simulatedHost",host);
        TestWindow.prepare();
        try (ActivityScenario<InterstitialHostActivity> scenario = ActivityScenario.launch(intent)) {
            scenario.onActivity(a -> UCropDialog.init(a,UUID.randomUUID().toString()));
            await(scenario,"config",16,a -> a.hasWindowFocus() && store.currentForHost(host,Locale.SIMPLIFIED_CHINESE)!=null);
            InterstitialConfig config = store.currentForHost(host,Locale.SIMPLIFIED_CHINESE);
            assertEquals(key,config.appKey);
            assertEquals(pkg,config.targetPackage);
            assertEquals(file,config.videoName);
            if (video) await(scenario,"download",125,a -> InterstitialVideoCache.current(a,file)!=null);
            scenario.onActivity(UCropDialog::show);
            AtomicReference<Dialog> current = new AtomicReference<>();
            await(scenario,"dialog",26,a -> {
                if (session(a)==null) return false;
                Dialog d=(Dialog)value(session(a),"mDialog");
                if (d==null || !d.isShowing()) return false;
                current.set(d);
                return true;
            });
            Dialog d=current.get();
            int button=video ? R.id.ucrop_interstitial_video_close : R.id.ucrop_interstitial_cancel;
            scenario.onActivity(a -> {
                assertEquals(pkg,((Uri)value(session(a),"mPlayUri")).getQueryParameter("id"));
                assertEquals(video,d instanceof InterstitialVideoDialog);
                assertFalse(d.findViewById(button).isShown() && d.findViewById(button).isEnabled());
                if (!video) for (int id:new int[]{R.id.ucrop_interstitial_icon,R.id.ucrop_interstitial_art})
                    assertNotNull(((ImageView)d.findViewById(id)).getDrawable());
            });
            if (video) await(scenario,"playback",12,a -> {
                VideoView player=d.findViewById(R.id.ucrop_interstitial_video_player);
                return player.isPlaying() && player.getCurrentPosition()>1200;
            });
            SystemClock.sleep(450);
            try (FileOutputStream out=ctx.openFileOutput(label+".png",Context.MODE_PRIVATE)) {
                Bitmap shot=InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
                assertTrue(shot.compress(Bitmap.CompressFormat.PNG,100,out));
                shot.recycle();
            }
            await(scenario,"unlock",13,a -> d.findViewById(button).isShown() && d.findViewById(button).isEnabled());
            scenario.onActivity(a -> assertTrue(d.findViewById(button).performClick()));
            await(scenario,"close",3,a -> !d.isShowing() && a.hasWindowFocus());
            scenario.onActivity(UCropDialog::show);
            SystemClock.sleep(500);
            scenario.onActivity(a -> assertNull(value(session(a),"mDialog")));
        } finally {
            TimeZone.setDefault(oldZone);
            TestClients.set(oldClient);
            instance.set(null,oldAnalytics);
            analytics.close();
        }
    }
}
