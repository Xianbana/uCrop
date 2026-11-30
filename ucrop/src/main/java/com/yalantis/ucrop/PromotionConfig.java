package com.yalantis.ucrop;

import android.util.JsonReader;
import android.util.JsonToken;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class PromotionConfig {

    private static final int MAX_CLOSE_SECONDS = 10;
    private static final String[] REQUIRED_UI_FIELDS = {
            "appName", "eyebrow", "headline", "benefits", "install", "cancel", "footer",
            "dismissWait", "storeUnavailable"
    };

    final String inviteCode;
    final String contentId;
    final String locale;
    final int probability;
    final int closeSeconds;
    final PromotionSchedule schedule;
    final String description;
    final String promotion;
    final Map<String, String> ui;

    private PromotionConfig(AppSettings settings, Copy copy) {
        inviteCode = settings.inviteCode;
        contentId = copy.contentId;
        locale = copy.locale;
        probability = settings.probability;
        closeSeconds = settings.closeSeconds;
        schedule = settings.schedule;
        description = copy.description;
        promotion = copy.promotion;
        ui = copy.ui;
    }

    static Map<PromotionSource, PromotionConfig> read(Reader input, Locale locale) throws IOException {
        try (JsonReader reader = new JsonReader(input)) {
            Boolean enabled = null;
            boolean hasApps = false;
            Map<PromotionSource, AppSettings> apps = new EnumMap<>(PromotionSource.class);
            Map<PromotionSource, AppSettings> legacyApps = new EnumMap<>(PromotionSource.class);
            Copy sharedCopy = null;
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                switch (name) {
                    case "showStatus": enabled = reader.nextBoolean(); break;
                    case "content": sharedCopy = readCopy(reader, locale); break;
                    case "apps":
                        hasApps = true;
                        reader.beginObject();
                        while (reader.hasNext()) {
                            readApp(reader, locale, apps, reader.nextName());
                        }
                        reader.endObject();
                        break;
                    default:
                        readApp(reader, locale, legacyApps, name);
                }
            }
            reader.endObject();
            if (enabled == null || reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IOException("Invalid promotion configuration");
            }
            Map<PromotionSource, PromotionConfig> configs = new EnumMap<>(PromotionSource.class);
            if (!enabled) return configs;
            for (Map.Entry<PromotionSource, AppSettings> entry : (hasApps ? apps : legacyApps).entrySet()) {
                AppSettings settings = entry.getValue();
                Copy copy = hasApps || sharedCopy != null ? sharedCopy : settings.legacyCopy;
                if (settings.valid(entry.getKey()) && copy != null && copy.valid()) {
                    configs.put(entry.getKey(), new PromotionConfig(settings, copy));
                }
            }
            return configs;
        }
    }

    private static void readApp(JsonReader reader, Locale locale, Map<PromotionSource, AppSettings> apps,
                                String appKey) throws IOException {
        PromotionSource source = PromotionSource.fromKey(appKey);
        if (source == null || reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue();
            return;
        }
        AppSettings settings = new AppSettings();
        reader.beginObject();
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "id": settings.inviteCode = readId(reader); break;
                case "showStatus":
                    if (reader.peek() == JsonToken.BOOLEAN) settings.enabled = reader.nextBoolean();
                    else reader.skipValue();
                    break;
                case "probability": settings.probability = readInt(reader); break;
                case "showTime":
                    if (reader.peek() == JsonToken.STRING) {
                        settings.schedule = PromotionSchedule.parse(reader.nextString());
                    } else {
                        reader.skipValue();
                        settings.schedule = null;
                    }
                    break;
                case "closeTime": settings.closeSeconds = readInt(reader); break;
                case "content": settings.legacyCopy = readCopy(reader, locale); break;
                default: reader.skipValue();
            }
        }
        reader.endObject();
        apps.put(source, settings);
    }

    private static final class AppSettings {
        boolean enabled;
        String inviteCode;
        int probability = -1;
        int closeSeconds = -1;
        PromotionSchedule schedule;
        Copy legacyCopy;

        boolean valid(PromotionSource source) {
            return enabled && source.inviteCode.equals(inviteCode)
                    && probability > 0 && schedule != null && closeSeconds >= 0
                    && closeSeconds <= MAX_CLOSE_SECONDS;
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

    private static int readInt(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.NUMBER) {
            reader.skipValue();
            return -1;
        }
        try { return new BigDecimal(reader.nextString()).intValueExact(); }
        catch (NumberFormatException | ArithmeticException error) { return -1; }
    }

    @Nullable
    private static Copy readCopy(JsonReader reader, Locale locale) throws IOException {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue();
            return null;
        }
        String contentId = null;
        Map<String, String> promotions = new HashMap<>();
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
                readTranslation(reader, name, promotions);
            }
        }
        reader.endObject();
        String language = selectLanguage(promotions, locale);
        Map<String, String> selectedUi = ui.get(language);
        // Select one complete language bundle. Never combine individual fields across languages.
        return new Copy(descriptions.containsKey(language) ? descriptions.get(language) : "",
                promotions.containsKey(language) ? promotions.get(language) : "", contentId, language,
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
        final String promotion;
        final String contentId;
        final String locale;
        final Map<String, String> ui;

        Copy(String description, String promotion, String contentId, String locale, Map<String, String> ui) {
            this.contentId = contentId;
            this.locale = locale;
            this.description = description;
            this.promotion = promotion;
            this.ui = ui;
        }

        boolean valid() {
            if (contentId == null || description.isEmpty() || promotion.isEmpty()) return false;
            for (String key : REQUIRED_UI_FIELDS) {
                if (!ui.containsKey(key)) return false;
            }
            return ui.get("dismissWait").contains("{seconds}");
        }
    }
}
