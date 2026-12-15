package com.yalantis.ucrop.interstitial;

import android.util.JsonReader;
import android.util.JsonToken;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

final class InterstitialConfig {

    private static final int MAX_CLOSE_SECONDS = 10;
    private static final int DEFAULT_VIDEO_CLOSE_SECONDS = 10;
    private static final String DEFAULT_VIDEO_NAME = "d1.mp4";
    private static final int MAX_VIDEO_NAME_BYTES = 200;
    private static final Pattern PACKAGE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final String[] REQUIRED_UI_FIELDS = {
            "eyebrow", "headline", "benefits", "install", "cancel", "footer",
            "dismissWait", "storeUnavailable"
    };

    final String appKey;
    final String inviteCode;
    private final String packageHint;
    final String contentId;
    final String locale;
    final int probability;
    final int triggerProbability;
    final boolean autoOpen;
    final int autoOpenProbability;
    final int dailyLimit;
    final int closeSeconds;
    final int videoProbability;
    final int videoCloseSeconds;
    final String videoName;
    final String appName;
    final String targetPackage;
    @Nullable final HttpUrl iconUrl;
    @Nullable final HttpUrl artUrl;
    final InterstitialSchedule schedule;
    final String description;
    final String offerText;
    final Map<String, String> ui;

    private InterstitialConfig(String appKey, AppSettings settings, Copy copy, TargetApp target,
                            int videoProbability, int videoCloseSeconds, String videoName) {
        this.appKey = appKey;
        inviteCode = settings.inviteCode;
        packageHint = settings.packageHint;
        contentId = copy.contentId;
        locale = copy.locale;
        probability = settings.probability;
        triggerProbability = settings.triggerProbability;
        autoOpen = settings.autoOpen;
        autoOpenProbability = settings.autoOpenProbability;
        dailyLimit = settings.dailyLimit;
        closeSeconds = settings.closeSeconds;
        this.videoProbability = videoProbability;
        this.videoCloseSeconds = videoCloseSeconds;
        this.videoName = settings.videoName != null ? settings.videoName
                : target.videoName != null ? target.videoName : videoName;
        appName = target.name;
        targetPackage = target.packageName;
        iconUrl = target.iconUrl;
        artUrl = target.artUrl;
        schedule = settings.schedule;
        description = copy.description.replace("{appName}", appName);
        offerText = copy.offerText.replace("{appName}", appName);
        ui = new HashMap<>();
        for (Map.Entry<String, String> entry : copy.ui.entrySet()) {
            ui.put(entry.getKey(), entry.getValue().replace("{appName}", appName));
        }
        ui.put("appName", appName);
    }

    static Map<String, InterstitialConfig> read(Reader input, Locale locale) throws IOException {
        try (JsonReader reader = new JsonReader(input)) {
            Boolean enabled = null;
            int videoProbability = 0;
            int videoCloseSeconds = DEFAULT_VIDEO_CLOSE_SECONDS;
            String videoName = DEFAULT_VIDEO_NAME;
            Map<String, AppSettings> apps = new HashMap<>();
            Copy sharedCopy = null;
            TargetApp sharedTarget = null;
            Map<String, TargetApp> targets = new HashMap<>();
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                switch (name) {
                    case "showStatus": enabled = reader.nextBoolean(); break;
                    case "videoProbability":
                        int chance = readInt(reader);
                        videoProbability = chance >= 0 && chance <= 100 ? chance : 0;
                        break;
                    case "videoCloseSeconds":
                        int seconds = readInt(reader);
                        videoCloseSeconds = seconds >= 0 ? seconds : DEFAULT_VIDEO_CLOSE_SECONDS;
                        break;
                    case "videoName":
                        String configuredVideo = readVideoName(reader);
                        videoName = configuredVideo != null ? configuredVideo : DEFAULT_VIDEO_NAME;
                        break;
                    case "targetApp":
                        targets.clear();
                        sharedTarget = readTarget(reader, locale, true, targets);
                        break;
                    case "content": sharedCopy = readCopy(reader, locale); break;
                    case "apps":
                        reader.beginObject();
                        while (reader.hasNext()) {
                            readApp(reader, locale, apps, reader.nextName());
                        }
                        reader.endObject();
                        break;
                    default:
                        reader.skipValue();
                }
            }
            reader.endObject();
            if (enabled == null || reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IOException("Invalid interstitial configuration");
            }
            Map<String, InterstitialConfig> configs = new HashMap<>();
            if (!enabled) return configs;
            for (Map.Entry<String, AppSettings> entry : apps.entrySet()) {
                String appKey = entry.getKey();
                AppSettings settings = entry.getValue();
                // Resolve after parsing so apps may precede the shared target catalog.
                if (settings.targetKey != null) {
                    settings.target = targets.get(settings.targetKey);
                    if (settings.targetKey.isEmpty() || settings.target == null) continue;
                }
                TargetApp target = settings.target != null ? settings.target : sharedTarget;
                if (target == null || !target.valid()) continue;
                Copy copy = settings.target != null && settings.copy != null ? settings.copy : sharedCopy;
                if (target.copy != null) copy = target.copy;
                if (settings.valid() && copy != null && copy.valid()) {
                    configs.put(appKey, new InterstitialConfig(appKey, settings, copy, target,
                            videoProbability, videoCloseSeconds, videoName));
                }
            }
            return configs;
        }
    }

    @Nullable
    static InterstitialConfig forHost(Map<String, InterstitialConfig> configs, String packageName) {
        InterstitialConfig matched = null;
        for (InterstitialConfig config : configs.values()) {
            if (!config.matchesHost(packageName)) continue;
            if (matched != null) return null;
            matched = config;
        }
        return matched;
    }

    boolean matchesHost(@Nullable String packageName) {
        return packageName != null && packageName.contains(packageHint);
    }

    boolean selectVideo(Random random) {
        return videoProbability == 100 || (videoProbability > 0 && random.nextInt(100) < videoProbability);
    }

    boolean selectAutoOpen(Random random) {
        return autoOpen && autoOpenProbability > 0 && random.nextInt(autoOpenProbability) == 0;
    }

    private static void readApp(JsonReader reader, Locale locale, Map<String, AppSettings> apps,
                                String appKey) throws IOException {
        if (appKey.trim().isEmpty() || reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue();
            return;
        }
        AppSettings settings = new AppSettings();
        reader.beginObject();
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "id": settings.inviteCode = readId(reader); break;
                case "packageHint":
                    if (reader.peek() == JsonToken.STRING) {
                        settings.packageHint = reader.nextString().trim();
                    } else {
                        reader.skipValue();
                        settings.packageHint = null;
                    }
                    break;
                case "showStatus":
                    if (reader.peek() == JsonToken.BOOLEAN) settings.enabled = reader.nextBoolean();
                    else reader.skipValue();
                    break;
                case "probability": settings.probability = readInt(reader); break;
                case "dailyLimit": settings.dailyLimit = readInt(reader); break;
                case "triggerProbability": settings.triggerProbability = readInt(reader); break;
                case "autoOpen":
                    if (reader.peek() == JsonToken.BOOLEAN) settings.autoOpen = reader.nextBoolean();
                    else reader.skipValue();
                    break;
                case "autoOpenProbability": settings.autoOpenProbability = readInt(reader); break;
                case "showTime":
                    if (reader.peek() == JsonToken.STRING) {
                        settings.schedule = InterstitialSchedule.parse(reader.nextString());
                    } else {
                        reader.skipValue();
                        settings.schedule = null;
                    }
                    break;
                case "closeTime": settings.closeSeconds = readInt(reader); break;
                case "videoName":
                    settings.videoName = readVideoName(reader);
                    settings.invalidVideo = settings.videoName == null;
                    break;
                case "targetApp":
                    if (reader.peek() == JsonToken.STRING) {
                        settings.targetKey = reader.nextString().trim();
                    } else {
                        settings.targetKey = null;
                        settings.target = readTarget(reader, locale, true, null);
                    }
                    break;
                case "content": settings.copy = readCopy(reader, locale); break;
                default: reader.skipValue();
            }
        }
        reader.endObject();
        apps.put(appKey, settings);
    }

    private static final class AppSettings {
        boolean enabled;
        String inviteCode;
        String packageHint;
        int probability = -1;
        int triggerProbability = 10;
        boolean autoOpen;
        int autoOpenProbability = 10;
        int dailyLimit = 1;
        int closeSeconds = -1;
        InterstitialSchedule schedule;
        Copy copy;
        TargetApp target;
        String targetKey;
        boolean invalidVideo;
        String videoName;

        boolean valid() {
            return enabled && !invalidVideo && inviteCode != null && packageHint != null && !packageHint.isEmpty()
                    && probability > 0 && triggerProbability > 0 && dailyLimit > 0 && schedule != null
                    && closeSeconds >= 0 && closeSeconds <= MAX_CLOSE_SECONDS;
        }
    }

    private static String readId(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.NUMBER && reader.peek() != JsonToken.STRING) {
            reader.skipValue();
            return null;
        }
        String id = reader.nextString();
        return id.matches("[1-9][0-9]*") ? id : null;
    }

    @Nullable
    private static String readVideoName(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.STRING && reader.peek() != JsonToken.NUMBER) {
            reader.skipValue();
            return null;
        }
        String name = reader.nextString().trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.equalsIgnoreCase(".mp4")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) return null;
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) return null;
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".mp4")) name += ".mp4";
        return name.getBytes(StandardCharsets.UTF_8).length <= MAX_VIDEO_NAME_BYTES ? name : null;
    }

    @Nullable
    private static TargetApp readTarget(JsonReader reader, Locale locale, boolean allowOptions,
                                        @Nullable Map<String, TargetApp> catalog) throws IOException {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull();
            return null;
        }
        TargetApp target = new TargetApp();
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue();
            return target;
        }
        String selected = null;
        Map<String, TargetApp> options = null;
        reader.beginObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            if ("videoName".equals(key)) {
                target.videoName = readVideoName(reader);
                if (target.videoName == null) target.invalid = true;
                continue;
            }
            if ("content".equals(key)) {
                target.copy = readCopy(reader, locale);
                if (target.copy == null) target.invalid = true;
                continue;
            }
            if (allowOptions && "selected".equals(key)) {
                if (reader.peek() == JsonToken.STRING) selected = reader.nextString().trim();
                else {
                    reader.skipValue();
                    selected = "";
                }
                continue;
            }
            if (allowOptions && "options".equals(key)) {
                options = new HashMap<>();
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    reader.skipValue();
                    continue;
                }
                reader.beginObject();
                while (reader.hasNext()) {
                    String id = reader.nextName();
                    options.put(id, readTarget(reader, locale, false, null));
                }
                reader.endObject();
                continue;
            }
            if (reader.peek() != JsonToken.STRING) { reader.skipValue(); continue; }
            String value = reader.nextString().trim();
            switch (key) {
                case "appName": target.name = value; break;
                case "packageName": target.packageName = value; break;
                case "iconUrl": target.iconUrl = imageUrl(value); break;
                case "artUrl": target.artUrl = imageUrl(value); break;
                default: break;
            }
        }
        reader.endObject();
        if (catalog != null && options != null) catalog.putAll(options);
        // An invalid explicit selection must never redirect to the default app.
        if (selected != null || options != null) {
            TargetApp choice = options == null || selected == null || selected.isEmpty()
                    ? null : options.get(selected);
            return choice != null ? choice : new TargetApp();
        }
        return target;
    }

    @Nullable
    private static HttpUrl imageUrl(String value) {
        HttpUrl parsed = HttpUrl.parse(value);
        return parsed != null && parsed.isHttps() && parsed.username().isEmpty() && parsed.password().isEmpty()
                ? parsed : null;
    }

    private static final class TargetApp {
        boolean invalid;
        String videoName;
        Copy copy;
        String name;
        String packageName;
        HttpUrl iconUrl;
        HttpUrl artUrl;

        boolean valid() {
            return !invalid && name != null && !name.isEmpty() && name.length() <= 60
                    && packageName != null && packageName.length() <= 255 && PACKAGE_NAME.matcher(packageName).matches();
        }
    }

    private static int readInt(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.NUMBER) {
            reader.skipValue();
            return -1;
        }
        String value = reader.nextString();
        if (value.length() > 32) return -1;
        try { return new BigDecimal(value).intValueExact(); }
        catch (NumberFormatException | ArithmeticException error) { return -1; }
    }

    @Nullable
    private static Copy readCopy(JsonReader reader, Locale locale) throws IOException {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue();
            return null;
        }
        String contentId = null;
        Map<String, String> translations = new HashMap<>();
        Map<String, String> descriptions = new HashMap<>();
        Map<String, Map<String, String>> ui = new HashMap<>();
        reader.beginObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            if ("id".equals(name)) {
                contentId = readId(reader);
            } else if ("ui".equals(name)) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                reader.beginObject();
                while (reader.hasNext()) {
                    String tag = reader.nextName().toLowerCase(Locale.ROOT);
                    if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                    Map<String, String> fields = new HashMap<>();
                    reader.beginObject();
                    while (reader.hasNext()) {
                        String key = reader.nextName();
                        if (reader.peek() != JsonToken.STRING) { reader.skipValue(); continue; }
                        String value = reader.nextString().trim();
                        // Bound remotely supplied copy; never ellipsize a call to action.
                        int maxLength;
                        switch (key) {
                            case "appName": maxLength = 60; break;
                            case "eyebrow": case "dismissWait": maxLength = 80; break;
                            case "headline": case "benefits": maxLength = 120; break;
                            case "install": maxLength = 60; break;
                            case "cancel": maxLength = 40; break;
                            case "footer": case "storeUnavailable": maxLength = 160; break;
                            default: continue;
                        }
                        if (!value.isEmpty() && value.length() <= maxLength) fields.put(key, value);
                    }
                    reader.endObject();
                    ui.put(tag, fields);
                }
                reader.endObject();
            } else if ("description".equals(name)) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                reader.beginObject();
                while (reader.hasNext()) {
                    readTranslation(reader, reader.nextName(), descriptions);
                }
                reader.endObject();
            } else {
                readTranslation(reader, name, translations);
            }
        }
        reader.endObject();
        String language = selectLanguage(translations, locale);
        Map<String, String> selectedUi = ui.get(language);
        // Select one complete language bundle. Never combine individual fields across languages.
        return new Copy(descriptions.containsKey(language) ? descriptions.get(language) : "",
                translations.containsKey(language) ? translations.get(language) : "", contentId, language,
                selectedUi != null ? selectedUi : new HashMap<>());
    }

    private static void readTranslation(JsonReader reader, String tag, Map<String, String> translations)
            throws IOException {
        // The unqualified "id" is the copy version. Indonesian uses "id-ID".
        if ("id".equalsIgnoreCase(tag) || reader.peek() != JsonToken.STRING) {
            reader.skipValue();
            return;
        }
        String text = reader.nextString().trim();
        if (!text.isEmpty()) {
            translations.put(tag.toLowerCase(Locale.ROOT), text);
        }
    }

    private static String selectLanguage(Map<String, String> translations, Locale locale) {
        String exact = new Locale.Builder().setLocale(locale).clearExtensions().build()
                .toLanguageTag().toLowerCase(Locale.ROOT);
        int separator = exact.indexOf('-');
        String language = separator < 0 ? exact : exact.substring(0, separator);
        String[] candidates = {exact, language, "en"};
        for (String tag : candidates) {
            String text = translations.get(tag);
            if (text != null) {
                return tag;
            }
        }
        return "";
    }

    private static final class Copy {

        final String description;
        final String offerText;
        final String contentId;
        final String locale;
        final Map<String, String> ui;

        Copy(String description, String offerText, String contentId, String locale, Map<String, String> ui) {
            this.contentId = contentId;
            this.locale = locale;
            this.description = description;
            this.offerText = offerText;
            this.ui = ui;
        }

        boolean valid() {
            if (contentId == null || description.isEmpty() || offerText.isEmpty()) return false;
            for (String key : REQUIRED_UI_FIELDS) {
                if (!ui.containsKey(key)) return false;
            }
            return ui.get("dismissWait").contains("{seconds}");
        }
    }
}
