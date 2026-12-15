package com.yalantis.ucrop.interstitial;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.Log;

import androidx.annotation.Nullable;

import com.yalantis.ucrop.util.StringCrypt;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Objects;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.crypto.AEADBadTagException;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** A process-wide durable outbox. Closing a screen never cancels accepted events. */
final class InterstitialAnalytics implements AutoCloseable {
    private static InterstitialAnalytics instance;
    private static final String EVENTS_ADDRESS =
            "cnyjQgN17UBS8VXzNs/LMzM3IHe0tR69AqxcoaK1Yd9+Z6VTXS6yBg/4W/QlysMzYS1xOLGxArMUrQK/pOch3X9+slwEPA==";
    // Keep these names stable across upgrades to preserve identity and queued events.
    private static final String PREFERENCES = "ucrop_promotion";
    private static final String DATABASE_NAME = "ucrop_promotion_events.db";
    private static final int MAX_ACK_BYTES = 4096;
    private static final int FIRST_RETRY_SECONDS = 5;
    private static final int MAX_RETRY_SECONDS = 60;
    private final String hostPackage;
    private final SharedPreferences prefs;
    private final Database database;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor();
    private boolean scheduled;
    private boolean dirty;
    private int retrySeconds = FIRST_RETRY_SECONDS;
    private ConnectivityManager networkManager;
    private ConnectivityManager.NetworkCallback networkObserver;
    private final OkHttpClient client;
    private final String endpoint;

    static synchronized InterstitialAnalytics get(Context context) {
        if (instance == null) instance = new InterstitialAnalytics(context.getApplicationContext());
        return instance;
    }

    static void resumePending(Context app) {
        try {
            if (app.getDatabasePath(DATABASE_NAME).isFile()) get(app).wake();
        } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            Log.d(InterstitialController.TAG, "Could not resume interstitial events", error);
        }
    }

    private InterstitialAnalytics(Context context) {
        this(context, new OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS)
                .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false).followRedirects(false).build(),
                Objects.requireNonNull(StringCrypt.StringDec(EVENTS_ADDRESS)), true);
    }

    InterstitialAnalytics(Context context, OkHttpClient client, String endpoint, boolean observeNetwork) {
        hostPackage = context.getPackageName();
        this.client = client;
        this.endpoint = endpoint;
        prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        database = new Database(context);
        if (observeNetwork) {
            try {
                ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (manager != null) {
                    ConnectivityManager.NetworkCallback observer = new ConnectivityManager.NetworkCallback() {
                        @Override public void onAvailable(Network network) { wake(); }
                    };
                    manager.registerNetworkCallback(new NetworkRequest.Builder()
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), observer);
                    networkManager = manager;
                    networkObserver = observer;
                }
            } catch (RuntimeException | LinkageError error) {
                Log.d(InterstitialController.TAG, "Network observer unavailable", error);
            }
        }
    }

    static void initializeUserId(Context context, @Nullable String suppliedId) {
        resolveUserId(context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE), suppliedId);
    }

    static String currentUserId(Context context) {
        return resolveUserId(context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE), null);
    }

    private static synchronized String resolveUserId(SharedPreferences prefs, @Nullable String suppliedId) {
        String stored = prefs.getString("user_id", null);
        String user = suppliedId != null && !suppliedId.trim().isEmpty() ? suppliedId : stored;
        if (user == null || user.trim().isEmpty()) user = UUID.randomUUID().toString();
        if (!user.equals(stored) && !prefs.edit().putString("user_id", user).commit()) {
            throw new IllegalStateException("Could not save interstitial identity");
        }
        return user;
    }

    Page startPage(InterstitialConfig config, boolean test) {
        if (!test && !config.matchesHost(hostPackage)) throw new IllegalStateException("Unsupported interstitial host");
        return new Page(config.appKey, config.inviteCode, resolveUserId(prefs, null), test);
    }

    void track(Page page, String name, String impression, boolean video) {
        final long time = System.currentTimeMillis();
        writer.execute(() -> {
            try {
                JSONObject info = new JSONObject().put("reporter_app", hostPackage)
                        .put("invite_code", page.inviteCode);
                info.put("impression_id", impression);
                // The rest of the interaction joins to this one display by impression ID.
                if ("show".equals(name)) info.put("creative_type", video ? "video" : "image");
                if (page.test) info.put("test", true);
                JSONObject event = new JSONObject().put("event_name", name)
                        .put("event_info", info).put("user_id", page.userId).put("time", time);
                database.enqueue(event, time);
                wake();
            } catch (Exception | LinkageError | OutOfMemoryError failure) {
                Log.e(InterstitialController.TAG, "Could not persist interstitial event", failure);
            }
        });
    }

    private synchronized void wake() {
        dirty = true;
        if (!scheduled) schedule(0);
    }

    private void schedule(int delaySeconds) {
        if (sender.isShutdown()) return;
        scheduled = true;
        try {
            sender.schedule(this::sendPending, delaySeconds, TimeUnit.SECONDS);
        } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            scheduled = false;
            if (!sender.isShutdown()) Log.w(InterstitialController.TAG, "Could not schedule interstitial events", error);
        }
    }

    private void sendPending() {
        synchronized (this) { dirty = false; }
        boolean retry = false;
        try { retry = drain(); }
        catch (Exception | LinkageError | OutOfMemoryError | StackOverflowError error) {
            retry = true;
            Log.w(InterstitialController.TAG, "Event outbox retry pending", error);
        } finally {
            synchronized (this) {
                scheduled = false;
                if (retry) {
                    schedule(retrySeconds);
                    retrySeconds = Math.min(MAX_RETRY_SECONDS, retrySeconds * 2);
                } else {
                    retrySeconds = FIRST_RETRY_SECONDS;
                    if (dirty) schedule(0);
                }
            }
        }
    }

    private boolean drain() throws IOException, GeneralSecurityException {
        SQLiteDatabase db = database.getWritableDatabase();
        while (true) {
            long id;
            String payload;
            try (Cursor cursor = db.rawQuery("SELECT id, body FROM events WHERE status='pending' ORDER BY id LIMIT 1", null)) {
                if (!cursor.moveToFirst()) return false;
                id = cursor.getLong(0); payload = cursor.getString(1);
            }
            try {
                payload = EventCipher.open(payload);
            } catch (AEADBadTagException | IllegalArgumentException corrupt) {
                // Unreadable rows (including restored backups) must not block later events.
                ContentValues invalid = new ContentValues();
                invalid.put("status", "invalid");
                db.update("events", invalid, "id=?", new String[]{Long.toString(id)});
                continue;
            }
            Request request = new Request.Builder().url(endpoint)
                    .post(RequestBody.create(payload, MediaType.get("application/json; charset=utf-8"))).build();
            try (Response response = client.newCall(request).execute()) {
                int status = response.code();
                if (status == 200) {
                    if (!acknowledged(response)) throw new IOException("Invalid event acknowledgement");
                    db.delete("events", "id=?", new String[]{Long.toString(id)});
                } else if (status == 400 || status == 413 || status == 422) {
                    ContentValues invalid = new ContentValues(); invalid.put("status", "invalid");
                    db.update("events", invalid, "id=?", new String[]{Long.toString(id)});
                } else return true;
            }
        }
    }

    private static boolean acknowledged(Response response) throws IOException {
        try (ResponseBody body = response.peekBody(MAX_ACK_BYTES + 1L);
             JsonReader reader = new JsonReader(body.charStream())) {
            if (body.contentLength() > MAX_ACK_BYTES) return false;
            boolean ok = false;
            boolean hasInserted = false;
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "ok": ok = reader.nextBoolean(); break;
                    case "inserted": reader.nextBoolean(); hasInserted = true; break;
                    default: reader.skipValue();
                }
            }
            reader.endObject();
            return ok && hasInserted && reader.peek() == JsonToken.END_DOCUMENT;
        }
    }

    @Override public void close() {
        writer.shutdownNow();
        sender.shutdownNow();
        if (networkManager != null && networkObserver != null) {
            try { networkManager.unregisterNetworkCallback(networkObserver); }
            catch (RuntimeException | LinkageError error) {
                Log.d(InterstitialController.TAG, "Could not unregister network observer", error);
            }
        }
        database.close();
    }

    static final class Page {
        final String appKey, inviteCode, userId;
        final boolean test;
        Page(String appKey, String inviteCode, String userId, boolean test) {
            this.appKey = appKey; this.inviteCode = inviteCode; this.userId = userId;
            this.test = test;
        }
    }

    private static final class Database extends SQLiteOpenHelper {
        Database(Context context) { super(context, DATABASE_NAME, null, 1); }
        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, body TEXT NOT NULL, status TEXT NOT NULL)");
            db.execSQL("CREATE TABLE state (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)");
        }
        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            throw new IllegalStateException("Unknown interstitial database migration");
        }
        private long count(SQLiteDatabase db, String key) {
            try (Cursor cursor = db.rawQuery("SELECT value FROM state WHERE key=?", new String[]{key})) {
                return cursor.moveToFirst() ? Long.parseLong(cursor.getString(0)) : 0;
            }
        }
        private void count(SQLiteDatabase db, String key, long value) {
            ContentValues row = new ContentValues(); row.put("key", key); row.put("value", Long.toString(value));
            if (db.insertWithOnConflict("state", null, row, SQLiteDatabase.CONFLICT_REPLACE) == -1) {
                throw new SQLiteException("Could not save interstitial event counter");
            }
        }
        private long increment(long count) {
            if (count == Long.MAX_VALUE) throw new IllegalStateException("Event counter overflow");
            return count + 1;
        }
        void enqueue(JSONObject event, long time) throws JSONException, GeneralSecurityException, IOException {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
                format.setTimeZone(TimeZone.getTimeZone(InterstitialSchedule.BEIJING_ZONE_ID));
                String day = format.format(new Date(time));
                long total = increment(count(db, "total"));
                long daily = increment(count(db, "day:" + day));
                event.put("log_id", total + "-" + daily + "-" + UUID.randomUUID());
                ContentValues row = new ContentValues(); row.put("body", EventCipher.seal(event.toString())); row.put("status", "pending");
                db.insertOrThrow("events", null, row);
                count(db, "total", total); count(db, "day:" + day, daily);
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
    }
}
