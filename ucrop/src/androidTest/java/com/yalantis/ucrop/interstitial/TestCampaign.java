package com.yalantis.ucrop.interstitial;

import org.json.JSONException;
import org.json.JSONObject;

final class TestCampaign {
    private TestCampaign() {}

    static JSONObject create() throws JSONException {
        JSONObject apps = new JSONObject();
        String[] names = {"pure", "pura", "mood", "keep"};
        String[] hints = {"soft.music", "pura", "tunes.music", "pro.music"};
        for (int i = 0; i < names.length; i++) {
            apps.put(names[i], new JSONObject().put("id", (i + 1) * 1000)
                    .put("packageHint", hints[i]).put("showStatus", true)
                    .put("probability", 50).put("triggerProbability", 10)
                    .put("closeTime", 5).put("showTime", "23:00-07:00")
                    .put("dismissLockSeconds", 3));
        }
        apps.getJSONObject("keep").put("targetApp", "dora").put("videoName", "d1.mp4");
        JSONObject options = new JSONObject()
                .put("dora", target("DoraMusic", InterstitialProtocol.DEFAULT_TARGET_PACKAGE))
                .put("example", target("Example Music", "com.example.music")
                        .put("videoName", "example.mp4").put("content", copy(3)));
        return new JSONObject().put("showStatus", true).put("apps", apps)
                .put("targetApp", new JSONObject().put("selected", "dora").put("options", options))
                .put("content", copy(2)).put("videoName", "d1.mp4")
                .put("videoProbability", 50).put("videoCloseSeconds", 10);
    }

    private static JSONObject target(String name, String pkg) throws JSONException {
        return new JSONObject().put("appName", name).put("packageName", pkg)
                .put("iconUrl", "https://test.invalid/icon.png")
                .put("artUrl", "https://test.invalid/art.png");
    }

    private static JSONObject copy(int id) throws JSONException {
        return new JSONObject().put("id", id).put("en", "Try {appName}").put("zh", "体验 {appName}")
                .put("description", new JSONObject().put("en", "Play music").put("zh", "播放音乐"))
                .put("ui", new JSONObject().put("en", labels(true)).put("zh", labels(false)));
    }

    private static JSONObject labels(boolean english) throws JSONException {
        return new JSONObject()
                .put("eyebrow", english ? "An invitation for music lovers" : "给爱听歌的你，一份体验邀请")
                .put("headline", english ? "More music. Fewer interruptions." : "好音乐，值得少一点打扰")
                .put("benefits", english ? "More features · Fewer ads · Beautiful design" : "更多功能  ·  更少广告  ·  更美界面")
                .put("install", english ? "Try {appName}" : "去体验 {appName}")
                .put("cancel", english ? "Maybe later" : "下次再说")
                .put("footer", english ? "View and install on Google Play · A separate music app" : "前往 Google Play 查看并安装 · 独立音乐应用")
                .put("dismissWait", english ? "Close in {seconds} s" : "{seconds} 秒后可关闭")
                .put("storeUnavailable", english ? "Could not open Google Play. Please try again later." : "暂时无法打开 Google Play，请稍后再试。");
    }
}
