package com.yalantis.ucrop;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.os.ConfigurationCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;


import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class UCropDialog {

    static final String TAG = "UCropDialog";
    private static final PromotionConfigStore CONFIG = new PromotionConfigStore(
            Executors.newSingleThreadExecutor(), TimeUnit.SECONDS.toMillis(30));
    private static final AtomicBoolean MAINLAND_TIME_ZONE_LOGGED = new AtomicBoolean();
    private static volatile boolean sObservingActivities;

    private UCropDialog() {
    }

    /** Preloads localized config for this process. Call from the host application's onCreate. */
    public static void init(@NonNull Context context) {
        init(context, null);
    }

    /** Preloads config and uses the host user ID when supplied, or a persistent generated ID. */
    public static void init(@NonNull Context context, @Nullable String userId) {
        try {
            Context app = context.getApplicationContext();
            PromotionAnalytics.resumePending(app);
            PromotionAnalytics.initializeUserId(app, userId);
            if (app instanceof Application) observeActivities((Application) app);
            preload(context);
        } catch (RuntimeException | LinkageError error) {
            Log.d(TAG, "Could not initialize promotion", error);
        }
    }

    private static synchronized void observeActivities(Application app) {
        if (sObservingActivities) return;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) { preload(activity); }
            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityStarted(Activity activity) { }
            @Override public void onActivityPaused(Activity activity) { }
            @Override public void onActivityStopped(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
            @Override public void onActivityDestroyed(Activity activity) { }
        });
        sObservingActivities = true;
    }

    private static void preload(Context context) {
        try {
            if (!isMainlandTimeZoneBlocked()) CONFIG.refresh(localeOf(context));
        } catch (RuntimeException | LinkageError error) {
            Log.d(TAG, "Could not preload promotion config", error);
        }
    }

    /** Shows the dialog using the preloaded config. Call when the host window is in focus. */
    @MainThread
    public static void show(@NonNull ComponentActivity activity) {
        showSafely(activity, null, false);
    }

    /** One-line production entry point for the four supported host applications. */
    @MainThread
    public static void showIfEligible(@NonNull ComponentActivity activity) {
        show(activity);
    }

    /** Test preview; an unregistered sample application uses the pure config and test markers. */
    @MainThread
    public static void showPreview(@NonNull ComponentActivity activity) {
        showSafely(activity, null, true);
    }

    /**
     * Shows a promotion for the matching host key using the preloaded config.
     */
    @MainThread
    public static void showIfEligible(@NonNull ComponentActivity activity, @NonNull String appKey) {
        showSafely(activity, appKey, false);
    }

    /**
     * Previews the remote copy without sampling a positive probability. Other display rules still apply.
     */
    @MainThread
    public static void showPreview(@NonNull ComponentActivity activity, @NonNull String appKey) {
        showSafely(activity, appKey, true);
    }

    /**
     * Cancels the promotion when changing screens within the same activity.
     */
    @MainThread
    public static void cancel(@NonNull ComponentActivity activity) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return;
        }
        try {
            View decor = activity.getWindow().peekDecorView();
            if (decor != null && decor.getTag(R.id.ucrop_promotion_session) instanceof Session) {
                ((Session) decor.getTag(R.id.ucrop_promotion_session)).cancel();
            }
        } catch (RuntimeException | LinkageError error) {
            Log.d(TAG, "Could not cancel promotion", error);
        }
    }

    private static void showSafely(ComponentActivity activity, @Nullable String appKey, boolean preview) {
        try { showPrepared(activity, appKey, preview); }
        catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            Log.w(TAG, "Promotion skipped", error);
        }
    }

    private static void showPrepared(ComponentActivity activity, @Nullable String appKey, boolean preview) {
        if (Looper.myLooper() != Looper.getMainLooper()
                || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        PromotionSource host = PromotionSource.fromPackage(activity.getApplicationContext().getPackageName());
        PromotionSource selected = appKey != null ? PromotionSource.fromKey(appKey) : host;
        if (appKey == null && preview && selected == null) selected = PromotionSource.PURE;
        if (selected == null || (!preview && selected != host)) {
            Log.d(TAG, "Promotion skipped: unsupported host or mismatched config key");
            return;
        }
        if (isMainlandTimeZoneBlocked()) return;
        PromotionConfig config = CONFIG.current(selected, localeOf(activity));
        if (config == null) {
            if (sObservingActivities) preload(activity);
            return;
        }
        View decor = activity.getWindow().peekDecorView();
        if (!config.schedule.contains(System.currentTimeMillis())
                || !activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                || decor == null || !decor.isAttachedToWindow() || !activity.hasWindowFocus()) return;
        Session session = (Session) decor.getTag(R.id.ucrop_promotion_session);
        if (session == null) {
            session = new Session(activity, decor);
            decor.setTag(R.id.ucrop_promotion_session, session);
            activity.getLifecycle().addObserver(session);
        }
        session.show(selected.appKey, preview, config);
    }

    private static Locale localeOf(Context context) {
        Locale locale = ConfigurationCompat.getLocales(context.getResources().getConfiguration()).get(0);
        return locale != null ? locale : Locale.getDefault();
    }

    private static boolean isMainlandTimeZoneBlocked() {
        String zoneId = TimeZone.getDefault().getID();
        if (!PromotionSchedule.isMainlandChinaTimeZone(zoneId)) return false;
        if (MAINLAND_TIME_ZONE_LOGGED.compareAndSet(false, true)) {
            Log.i(TAG, "Promotion skipped: mainland China time zone " + zoneId);
        }
        return true;
    }

    @MainThread
    private static boolean isWithinDisplaySchedule(PromotionConfig config, long now) {
        return !isMainlandTimeZoneBlocked() && config.schedule.contains(now);
    }

    private static final class Session implements DefaultLifecycleObserver {

        private final ComponentActivity mActivity;
        private final View mDecor;
        private final Handler mHandler = new Handler(Looper.getMainLooper());
        private final Runnable mScheduleCheck = this::checkDisplaySchedule;
        private BroadcastReceiver mClockReceiver;
        private Dialog mDialog;
        private PromotionAnalytics.Page mPage;
        private PromotionConfig mConfig;
        private Uri mPlayUri;
        private PromotionPopupEvents mPopupEvents;
        private long mLastClickAt;

        private Session(ComponentActivity activity, View decor) {
            mActivity = activity;
            mDecor = decor;
        }

        private void show(String appKey, boolean preview, PromotionConfig config) {
            if (mDialog != null) return;
            String userId = PromotionAnalytics.currentUserId(mActivity);
            PromotionDailyDraw draw = null;
            if (!preview) {
                draw = PromotionDailyDraw.select(mActivity, appKey, userId, config.probability,
                        System.currentTimeMillis());
                if (draw == null) return;
            }
            if (mPage == null || mPage.test != preview || !mPage.appKey.equals(appKey)
                    || !mPage.userId.equals(userId)) {
                mPage = PromotionAnalytics.get(mActivity).startPage(appKey, preview);
            }
            if (config.inviteCode.equals(mPage.inviteCode) && userId.equals(mPage.userId)) {
                showDialog(config, draw);
            }
        }

        @Override
        public void onPause(@NonNull LifecycleOwner owner) {
            cancel();
        }

        @Override
        public void onDestroy(@NonNull LifecycleOwner owner) {
            cancel();
        }

        private boolean isResumed() {
            return mActivity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                    && !mActivity.isFinishing() && !mActivity.isDestroyed();
        }

        private void trackSafely(PromotionAnalytics.Page page, String name, String impression,
                                 PromotionConfig config, String closeReason) {
            try { PromotionAnalytics.get(mActivity).track(page, name, impression, config, closeReason); }
            catch (RuntimeException | LinkageError | OutOfMemoryError error) { Log.d(TAG, "Promotion analytics skipped", error); }
        }

        private void applyCopy(Dialog dialog, int viewId, PromotionConfig config, String key) {
            String value = config.ui.get(key);
            ((TextView) dialog.findViewById(viewId)).setText(value);
        }

        private void showDialog(PromotionConfig config, @Nullable PromotionDailyDraw draw) {
            if (!isResumed() || !mDecor.isAttachedToWindow() || mPage == null) return;
            boolean claimed = false;
            boolean shown = false;
            try {
                Dialog dialog = new PromotionDialog(mActivity);
                // Own the window before inflation so failed resources are cleaned up too.
                mDialog = dialog;
                dialog.setContentView(R.layout.ucrop_dialog_promotion);
                dialog.findViewById(R.id.ucrop_promotion_art).setClipToOutline(true);
                ImageView icon = dialog.findViewById(R.id.ucrop_promotion_icon);
                BitmapFactory.Options iconOptions = new BitmapFactory.Options();
                iconOptions.inSampleSize = 4;
                iconOptions.inScaled = false;
                icon.setImageBitmap(BitmapFactory.decodeResource(dialog.getContext().getResources(),
                        R.drawable.ucrop_promotion_dora, iconOptions));
                icon.setClipToOutline(true);
                ImageView art = dialog.findViewById(R.id.ucrop_promotion_art);
                BitmapFactory.Options artOptions = new BitmapFactory.Options();
                artOptions.inJustDecodeBounds = true;
                BitmapFactory.decodeResource(dialog.getContext().getResources(), R.drawable.ucrop_promotion_music_art, artOptions);
                int sample = 1;
                while (artOptions.outWidth / sample > 1200) sample *= 2;
                artOptions.inJustDecodeBounds = false;
                artOptions.inSampleSize = sample;
                artOptions.inScaled = false;
                art.setImageBitmap(BitmapFactory.decodeResource(dialog.getContext().getResources(),
                        R.drawable.ucrop_promotion_music_art, artOptions));
                applyCopy(dialog, R.id.ucrop_promotion_app_name, config, "appName");
                dialog.setTitle(config.ui.get("appName"));
                applyCopy(dialog, R.id.ucrop_promotion_eyebrow, config, "eyebrow");
                applyCopy(dialog, R.id.ucrop_promotion_headline, config, "headline");
                applyCopy(dialog, R.id.ucrop_promotion_benefits, config, "benefits");
                applyCopy(dialog, R.id.ucrop_promotion_install, config, "install");
                applyCopy(dialog, R.id.ucrop_promotion_cancel, config, "cancel");
                applyCopy(dialog, R.id.ucrop_promotion_footer, config, "footer");
                TextView description = dialog.findViewById(R.id.ucrop_promotion_description);
                description.setText(config.description);
                TextView promotion = dialog.findViewById(R.id.ucrop_promotion_message);
                promotion.setText(config.promotion);
                dialog.findViewById(R.id.ucrop_promotion_install).setOnClickListener(view -> openPlayStore());
                TextView dismiss = dialog.findViewById(R.id.ucrop_promotion_cancel);
                dismiss.setOnClickListener(view -> {
                    if (view.isEnabled()) {
                        dismissDialog();
                    }
                });

                boolean locked = config.closeSeconds > 0;
                dialog.setCancelable(!locked);
                dialog.setCanceledOnTouchOutside(!locked);
                dismiss.setEnabled(!locked);
                if (!isWithinDisplaySchedule(config, System.currentTimeMillis())) { dismissDialog(); return; }
                final PromotionAnalytics.Page page = mPage;
                final String impression = UUID.randomUUID().toString();
                final PromotionPopupEvents events = new PromotionPopupEvents((name, closeReason) ->
                        trackSafely(page, name, impression, config, closeReason));
                dialog.setOnDismissListener(ignored -> {
                    events.dismissed();
                    mHandler.removeCallbacksAndMessages(dialog);
                    if (mDialog == dialog) {
                        stopWatchingClock();
                        mDialog = null;
                        mConfig = null;
                        mPlayUri = null;
                        mPopupEvents = null;
                    }
                });
                mConfig = config;
                mPopupEvents = events;
                mLastClickAt = 0;
                mPlayUri = Uri.parse(PromotionProtocol.buildLink(page.inviteCode, page.userId,
                        impression, config.contentId, config.locale, page.test));
                watchClock();
                if (draw != null) {
                    claimed = draw.claim(System.currentTimeMillis());
                    if (!claimed) { dismissDialog(); return; }
                }
                if (!isResumed() || !mActivity.hasWindowFocus()
                        || !isWithinDisplaySchedule(config, System.currentTimeMillis())) {
                    dismissDialog();
                    return;
                }
                dialog.show();
                if (!dialog.isShowing()) { dismissDialog(); return; }
                checkDisplaySchedule();
                if (mDialog != dialog) return;
                shown = true;
                long shownAt = SystemClock.uptimeMillis();
                events.shown();
                if (locked) {
                    updateDismissLock(dialog, dismiss, shownAt + TimeUnit.SECONDS.toMillis(config.closeSeconds));
                }
            } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
                if (mPopupEvents != null) mPopupEvents.suppressClose();
                dismissDialog();
                Log.w(TAG, "Could not show promotion dialog", error);
            } finally {
                if (draw != null && claimed && !shown) {
                    try { draw.release(); }
                    catch (RuntimeException | LinkageError error) {
                        Log.d(TAG, "Could not release promotion display", error);
                    }
                }
            }
        }

        private void watchClock() {
            IntentFilter filter = new IntentFilter(Intent.ACTION_TIME_CHANGED);
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            mClockReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) { checkDisplaySchedule(); }
            };
            ContextCompat.registerReceiver(mActivity, mClockReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        }

        private void checkDisplaySchedule() {
            Dialog dialog = mDialog;
            PromotionConfig config = mConfig;
            if (dialog == null || config == null) return;
            try {
                long now = System.currentTimeMillis();
                if (isWithinDisplaySchedule(config, now)) {
                    long remaining = config.schedule.nextEnd(now) - now;
                    mHandler.removeCallbacks(mScheduleCheck);
                    if (mHandler.postAtTime(mScheduleCheck, dialog, SystemClock.uptimeMillis() + remaining)) return;
                }
            } catch (RuntimeException | LinkageError error) {
                Log.d(TAG, "Could not check promotion display schedule", error);
            }
            if (mPopupEvents != null) mPopupEvents.suppressClose();
            dismissDialog();
        }

        private void stopWatchingClock() {
            BroadcastReceiver receiver = mClockReceiver;
            mClockReceiver = null;
            if (receiver == null) return;
            try { mActivity.unregisterReceiver(receiver); }
            catch (RuntimeException | LinkageError error) { Log.d(TAG, "Could not unregister clock receiver", error); }
        }

        private void updateDismissLock(Dialog dialog, TextView dismiss, long unlockAt) {
            if (mDialog != dialog || !dialog.isShowing() || !isResumed()) {
                return;
            }
            long remaining = unlockAt - SystemClock.uptimeMillis();
            if (remaining <= 0) {
                dialog.setCancelable(true);
                dialog.setCanceledOnTouchOutside(true);
                applyCopy(dialog, R.id.ucrop_promotion_cancel, mConfig, "cancel");
                dismiss.setEnabled(true);
                return;
            }
            long seconds = (remaining + 999) / 1000;
            dismiss.setText(mConfig.ui.get("dismissWait").replace("{seconds}", Long.toString(seconds)));
            mHandler.postAtTime(() -> {
                try { updateDismissLock(dialog, dismiss, unlockAt); }
                catch (RuntimeException | LinkageError error) {
                    if (mPopupEvents != null) mPopupEvents.suppressClose();
                    dismissDialog();
                    Log.w(TAG, "Could not update promotion countdown", error);
                }
            },
                    dialog, unlockAt - TimeUnit.SECONDS.toMillis(seconds - 1));
        }

        private void openPlayStore() {
            try { openPlayStoreSafely(); }
            catch (RuntimeException | LinkageError error) {
                if (mPopupEvents != null) mPopupEvents.suppressClose();
                dismissDialog();
                Log.d(TAG, "Could not handle promotion click", error);
            }
        }

        private void openPlayStoreSafely() {
            if (mDialog == null || mPlayUri == null || !isResumed()) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (mLastClickAt != 0 && now - mLastClickAt < 800) return;
            mLastClickAt = now;
            mPopupEvents.clicked();
            mPopupEvents.suppressClose();
            if (openPlayLink(PromotionProtocol.PLAY_PACKAGE) || openPlayLink(null)) {
                dismissDialog();
            } else {
                mPopupEvents.allowUserClose();
                Toast.makeText(mActivity, mConfig.ui.get("storeUnavailable"), Toast.LENGTH_SHORT).show();
            }
        }

        private boolean openPlayLink(@Nullable String packageName) {
            try {
                mActivity.startActivity(new Intent(Intent.ACTION_VIEW, mPlayUri).setPackage(packageName));
                return true;
            } catch (RuntimeException | LinkageError error) {
                Log.d(TAG, "Could not open Play link", error);
                return false;
            }
        }

        private void dismissDialog() {
            Dialog dialog = mDialog;
            mDialog = null;
            if (dialog != null) {
                mHandler.removeCallbacksAndMessages(dialog);
                stopWatchingClock();
                try {
                    dialog.dismiss();
                } catch (RuntimeException | LinkageError error) {
                    Log.w(TAG, "Could not dismiss promotion dialog", error);
                } finally {
                    mConfig = null;
                    mPlayUri = null;
                    mPopupEvents = null;
                }
            }
        }

        private void cancel() {
            try {
                if (mPopupEvents != null) mPopupEvents.suppressClose();
                dismissDialog();
                mActivity.getLifecycle().removeObserver(this);
                mDecor.setTag(R.id.ucrop_promotion_session, null);
            } catch (RuntimeException | LinkageError error) {
                Log.d(TAG, "Could not clean up promotion", error);
            }
        }
    }
}
