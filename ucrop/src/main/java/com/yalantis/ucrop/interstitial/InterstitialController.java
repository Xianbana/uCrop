package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.R;
import com.yalantis.ucrop.BuildConfig;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Random;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class InterstitialController {

    static final String TAG = "InterstitialController";
    private static final String DEFAULT_PREVIEW_KEY = "pure";
    private static final InterstitialConfigStore CONFIG = new InterstitialConfigStore(
            Executors.newSingleThreadExecutor(), TimeUnit.SECONDS.toMillis(30));
    private static final Random TRIGGER_RANDOM = new Random();
    private static final AtomicBoolean MAINLAND_TIME_ZONE_LOGGED = new AtomicBoolean();
    private static volatile boolean sObservingActivities;

    private InterstitialController() {
    }

    /** Preloads config and available media. Call from the host application's onCreate. */
    public static void init(@NonNull Context context) {
        init(context, null);
    }

    /** Preloads config and uses the host user ID when supplied, or a persistent generated ID. */
    public static void init(@NonNull Context context, @Nullable String userId) {
        try {
            Context app = context.getApplicationContext();
            InterstitialAnalytics.resumePending(app);
            InterstitialAnalytics.initializeUserId(app, userId);
            if (app instanceof Application) observeActivities((Application) app);
            preload(context);
        } catch (RuntimeException | LinkageError error) {
            Log.d(TAG, "Could not initialize interstitial", error);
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
            if (!isMainlandTimeZoneBlocked()) CONFIG.refresh(localeOf(context), context.getApplicationContext());
        } catch (RuntimeException | LinkageError error) {
            Log.d(TAG, "Could not preload interstitial config", error);
        }
    }

    /** Shows an interstitial using the preloaded config. Call when the host window is in focus. */
    @MainThread
    public static void show(@NonNull ComponentActivity activity) {
        showSafely(activity, null, false);
    }

    /** One-line production entry point for the configured host applications. */
    @MainThread
    public static void showIfEligible(@NonNull ComponentActivity activity) {
        show(activity);
    }

    /** Preview with test attribution. The sample app can use the default preview key. */
    @MainThread
    public static void showPreview(@NonNull ComponentActivity activity) {
        showSafely(activity, null, true);
    }

    /**
     * Shows an interstitial for the matching host key using the preloaded config.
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

    /** Shows a bundled layout preview in debug builds, without a campaign or analytics. */
    @MainThread
    public static void showLocalPreview(@NonNull ComponentActivity activity, @NonNull String configAsset) {
        showLocalPreview(activity, configAsset, false);
    }

    /** Downloads and previews the video interstitial in debug builds, without a campaign or analytics. */
    @MainThread
    public static void showLocalVideoPreview(@NonNull ComponentActivity activity, @NonNull String configAsset) {
        showLocalPreview(activity, configAsset, true);
    }

    private static void showLocalPreview(ComponentActivity activity, String configAsset, boolean video) {
        if (!BuildConfig.DEBUG || !canRequestDialog(activity)) return;
        try (InputStreamReader reader = new InputStreamReader(activity.getAssets().open(configAsset),
                StandardCharsets.UTF_8)) {
            InterstitialConfig config = InterstitialConfig.read(reader, localeOf(activity)).get(DEFAULT_PREVIEW_KEY);
            if (config == null) {
                Log.w(TAG, "No valid pure interstitial in local preview config");
                return;
            }
            Session session = readySession(activity);
            if (session == null) return;
            if (video) session.previewVideo(config);
            else session.showInterstitial(config, null, null, null);
        } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError | StackOverflowError error) {
            Log.w(TAG, "Could not show local interstitial preview", error);
        }
    }

    /**
     * Cancels the interstitial when changing screens within the same activity.
     */
    @MainThread
    public static void cancel(@NonNull ComponentActivity activity) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return;
        }
        try {
            View decor = activity.getWindow().peekDecorView();
            if (decor != null && decor.getTag(R.id.ucrop_interstitial_session) instanceof Session) {
                ((Session) decor.getTag(R.id.ucrop_interstitial_session)).cancel();
            }
        } catch (RuntimeException | LinkageError error) {
            Log.d(TAG, "Could not cancel interstitial", error);
        }
    }

    @MainThread
    public static boolean canShow(@NonNull ComponentActivity activity) {
        try {
            InterstitialConfig config = eligibleConfig(activity, null, false);
            if (config == null) return false;
            Session session = readySession(activity);
            return session != null && session.canShow(config);
        } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            Log.w(TAG, "Could not check interstitial readiness", error);
            return false;
        }
    }

    private static void showSafely(ComponentActivity activity, @Nullable String appKey, boolean preview) {
        try {
            InterstitialConfig config = eligibleConfig(activity, appKey, preview);
            if (config == null) return;
            Session session = readySession(activity);
            if (session != null) session.show(preview, config);
        }
        catch (RuntimeException | LinkageError | OutOfMemoryError error) {
            Log.w(TAG, "Interstitial skipped", error);
        }
    }

    @Nullable
    private static InterstitialConfig eligibleConfig(ComponentActivity activity, @Nullable String appKey, boolean preview) {
        if (!canRequestDialog(activity) || isMainlandTimeZoneBlocked()) return null;
        Locale locale = localeOf(activity);
        String packageName = activity.getApplicationContext().getPackageName();
        InterstitialConfig config = preview && appKey != null ? CONFIG.current(appKey, locale)
                : CONFIG.currentForHost(packageName, locale);
        if (preview && appKey == null && config == null) config = CONFIG.current(DEFAULT_PREVIEW_KEY, locale);
        if (config == null) {
            if (sObservingActivities) preload(activity);
            return null;
        }
        if (!preview && appKey != null && !appKey.equals(config.appKey)) return null;
        return config.schedule.contains(System.currentTimeMillis()) ? config : null;
    }

    private static boolean canRequestDialog(ComponentActivity activity) {
        return Looper.myLooper() == Looper.getMainLooper()
                && !activity.isFinishing() && !activity.isDestroyed();
    }

    @Nullable
    private static Session readySession(ComponentActivity activity) {
        View decor = activity.getWindow().peekDecorView();
        if (!activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                || decor == null || !decor.isAttachedToWindow() || !activity.hasWindowFocus()) return null;
        Session session = (Session) decor.getTag(R.id.ucrop_interstitial_session);
        if (session == null) {
            session = new Session(activity, decor);
            decor.setTag(R.id.ucrop_interstitial_session, session);
            activity.getLifecycle().addObserver(session);
        }
        return session;
    }

    private static Locale localeOf(Context context) {
        Locale locale = ConfigurationCompat.getLocales(context.getResources().getConfiguration()).get(0);
        return locale != null ? locale : Locale.getDefault();
    }

    private static boolean isMainlandTimeZoneBlocked() {
        String zoneId = TimeZone.getDefault().getID();
        if (!InterstitialSchedule.isMainlandChinaTimeZone(zoneId)) return false;
        if (MAINLAND_TIME_ZONE_LOGGED.compareAndSet(false, true)) {
            Log.i(TAG, "Interstitial skipped: mainland China time zone " + zoneId);
        }
        return true;
    }

    @MainThread
    private static boolean isWithinDisplaySchedule(InterstitialConfig config, long now) {
        return !isMainlandTimeZoneBlocked() && config.schedule.contains(now);
    }

    private static final class Selection {
        final InterstitialConfig config;
        final String userId;
        final InterstitialDailyDraw draw;
        @Nullable final File video;
        @Nullable final InterstitialImages.Artwork images;

        Selection(InterstitialConfig config, String userId, InterstitialDailyDraw draw, @Nullable File video) {
            this.config = config;
            this.userId = userId;
            this.draw = draw;
            this.video = video;
            this.images = video == null ? InterstitialImages.current(config) : null;
        }
    }

    private static final class Session implements DefaultLifecycleObserver {

        private final ComponentActivity mActivity;
        private final View mDecor;
        private final Handler mHandler = new Handler(Looper.getMainLooper());
        private final Runnable mScheduleCheck = this::checkDisplaySchedule;
        private BroadcastReceiver mClockReceiver;
        private Dialog mDialog;
        private InterstitialAnalytics.Page mPage;
        private InterstitialConfig mConfig;
        private Uri mPlayUri;
        private InterstitialPopupEvents mPopupEvents;
        private long mLastClickAt;
        private boolean mPreparingVideoPreview;
        private boolean mPreparingImages;
        private Selection mSelection;

        private Session(ComponentActivity activity, View decor) {
            mActivity = activity;
            mDecor = decor;
        }

        @Nullable
        private Selection select(InterstitialConfig config, String userId) {
            if (mSelection != null && mSelection.config == config && mSelection.userId.equals(userId)) {
                return mSelection;
            }
            InterstitialDailyDraw draw = InterstitialDailyDraw.select(mActivity, config.appKey, userId,
                    config.probability, config.dailyLimit, System.currentTimeMillis());
            if (draw == null || TRIGGER_RANDOM.nextInt(config.triggerProbability) != 0) return null;
            File video = null;
            if (config.selectVideo(TRIGGER_RANDOM)) {
                video = InterstitialVideoCache.current(mActivity, config.videoName);
                if (video == null) {
                    InterstitialVideoCache.prepare(mActivity, config.videoName, null);
                    return null;
                }
            }
            return new Selection(config, userId, draw, video);
        }

        private boolean canShow(InterstitialConfig config) {
            if (mDialog != null || mPreparingImages || mPreparingVideoPreview) return false;
            Selection selection = select(config, InterstitialAnalytics.currentUserId(mActivity));
            if (selection == null) return false;
            if (selection.video == null && selection.images == null) {
                InterstitialImages.prepare(config, null);
                return false;
            }
            if (mSelection != selection) {
                // Only the immediately following show should reuse the draw and cached artwork.
                mSelection = selection;
                mHandler.post(() -> {
                    if (mSelection == selection) mSelection = null;
                });
            }
            return true;
        }

        private void show(boolean preview, InterstitialConfig config) {
            if (mDialog != null || mPreparingImages || mPreparingVideoPreview) return;
            String userId = InterstitialAnalytics.currentUserId(mActivity);
            Selection selected = preview ? null : select(config, userId);
            boolean checked = selected != null && selected == mSelection;
            mSelection = null;
            if (!preview && selected == null) return;
            if (mPage == null || mPage.test != preview || !mPage.appKey.equals(config.appKey)
                    || !mPage.inviteCode.equals(config.inviteCode)
                    || !mPage.userId.equals(userId)) {
                mPage = InterstitialAnalytics.get(mActivity).startPage(config, preview);
            }
            if (userId.equals(mPage.userId)) {
                if (checked) {
                    display(config, selected.draw, mPage, selected.video, selected.images);
                } else if (selected != null) {
                    showInterstitial(config, selected.draw, mPage, selected.video);
                } else {
                    showInterstitial(config, null, mPage, null);
                }
            }
        }

        private void previewVideo(InterstitialConfig config) {
            if (mDialog != null || mPreparingImages || mPreparingVideoPreview) return;
            File video = InterstitialVideoCache.current(mActivity, config.videoName);
            if (video != null) {
                showInterstitial(config, null, null, video);
                return;
            }
            mPreparingVideoPreview = true;
            Toast.makeText(mActivity, R.string.ucrop_interstitial_video_loading, Toast.LENGTH_SHORT).show();
            WeakReference<Session> reference = new WeakReference<>(this);
            InterstitialVideoCache.prepare(mActivity, config.videoName, file -> {
                Session session = reference.get();
                if (session != null) session.completeVideoPreview(config, file);
            });
        }

        private void completeVideoPreview(InterstitialConfig config, @Nullable File video) {
            mPreparingVideoPreview = false;
            if (mDecor.getTag(R.id.ucrop_interstitial_session) != this
                    || !isResumed() || !mActivity.hasWindowFocus()) return;
            if (video == null) {
                Toast.makeText(mActivity, R.string.ucrop_interstitial_video_unavailable, Toast.LENGTH_SHORT).show();
                return;
            }
            showInterstitial(config, null, null, video);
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

        private void trackSafely(InterstitialAnalytics.Page page, String name, String impression,
                                 boolean video) {
            try { InterstitialAnalytics.get(mActivity).track(page, name, impression, video); }
            catch (RuntimeException | LinkageError | OutOfMemoryError error) { Log.d(TAG, "Interstitial analytics skipped", error); }
        }

        private void applyCopy(Dialog dialog, int viewId, InterstitialConfig config, String key) {
            String value = config.ui.get(key);
            ((TextView) dialog.findViewById(viewId)).setText(value);
        }

        private void bindArtwork(Dialog dialog, InterstitialImages.Artwork images) {
            ImageView icon = dialog.findViewById(R.id.ucrop_interstitial_icon);
            ImageView art = dialog.findViewById(R.id.ucrop_interstitial_art);
            icon.setClipToOutline(true);
            art.setClipToOutline(true);
            icon.setImageBitmap(images.icon);
            art.setImageBitmap(images.art);
        }

        private TextView bindSheet(Dialog dialog, InterstitialConfig config, InterstitialImages.Artwork images) {
            dialog.setContentView(R.layout.ucrop_dialog_interstitial);
            bindArtwork(dialog, images);
            applyCopy(dialog, R.id.ucrop_interstitial_app_name, config, "appName");
            dialog.setTitle(config.appName);
            applyCopy(dialog, R.id.ucrop_interstitial_eyebrow, config, "eyebrow");
            applyCopy(dialog, R.id.ucrop_interstitial_headline, config, "headline");
            applyCopy(dialog, R.id.ucrop_interstitial_benefits, config, "benefits");
            applyCopy(dialog, R.id.ucrop_interstitial_install, config, "install");
            applyCopy(dialog, R.id.ucrop_interstitial_cancel, config, "cancel");
            applyCopy(dialog, R.id.ucrop_interstitial_footer, config, "footer");
            TextView description = dialog.findViewById(R.id.ucrop_interstitial_description);
            description.setText(config.description);
            TextView offerText = dialog.findViewById(R.id.ucrop_interstitial_message);
            offerText.setText(config.offerText);
            dialog.findViewById(R.id.ucrop_interstitial_install).setOnClickListener(view -> openPlayStore());
            TextView dismiss = dialog.findViewById(R.id.ucrop_interstitial_cancel);
            dismiss.setOnClickListener(view -> {
                if (view.isEnabled()) {
                    dismissDialog();
                }
            });
            dismiss.setEnabled(config.closeSeconds == 0);
            return dismiss;
        }

        private void showInterstitial(InterstitialConfig config, @Nullable InterstitialDailyDraw draw,
                                   @Nullable InterstitialAnalytics.Page page, @Nullable File video) {
            if (mDialog != null || mPreparingImages || mPreparingVideoPreview) return;
            if (video != null) {
                display(config, draw, page, video, null);
                return;
            }
            WeakReference<Session> reference = new WeakReference<>(this);
            mPreparingImages = true;
            InterstitialImages.prepare(config, images -> {
                Session session = reference.get();
                if (session == null) return;
                session.mPreparingImages = false;
                if (images == null || session.mDecor.getTag(R.id.ucrop_interstitial_session) != session
                        || !session.isResumed() || !session.mActivity.hasWindowFocus()) return;
                if (page != null && !page.userId.equals(InterstitialAnalytics.currentUserId(session.mActivity))) return;
                session.display(config, draw, page, null, images);
            });
        }

        private void display(InterstitialConfig config, @Nullable InterstitialDailyDraw draw,
                             @Nullable InterstitialAnalytics.Page page, @Nullable File video,
                             @Nullable InterstitialImages.Artwork images) {
            if (mDialog != null || !isResumed() || !mDecor.isAttachedToWindow()) return;
            boolean claimed = false;
            boolean shown = false;
            try {
                Dialog dialog = video == null ? new InterstitialDialog(mActivity) : new InterstitialVideoDialog(mActivity);
                // Own the window before inflation so failed resources are cleaned up too.
                mDialog = dialog;
                dialog.setCancelable(false);
                dialog.setCanceledOnTouchOutside(false);
                TextView dismiss = null;
                if (dialog instanceof InterstitialVideoDialog) {
                    ((InterstitialVideoDialog) dialog).bind(config, video, this::openPlayStore,
                            this::dismissDialog, () -> videoFailed(dialog, page == null));
                } else {
                    dismiss = bindSheet(dialog, config, images);
                }
                InterstitialPopupEvents events = null;
                if (page != null) {
                    if (!isWithinDisplaySchedule(config, System.currentTimeMillis())) { dismissDialog(); return; }
                    String impression = UUID.randomUUID().toString();
                    boolean isVideo = dialog instanceof InterstitialVideoDialog;
                    events = new InterstitialPopupEvents(name ->
                            trackSafely(page, name, impression, isVideo));
                    mPlayUri = Uri.parse(InterstitialProtocol.buildLink(config.targetPackage, page.inviteCode, page.userId,
                            impression, config.contentId, config.locale, page.test));
                    watchClock();
                } else {
                    mPlayUri = Uri.parse(InterstitialProtocol.listing(config.targetPackage).toString());
                }
                final InterstitialPopupEvents popupEvents = events;
                dialog.setOnDismissListener(ignored -> {
                    if (popupEvents != null) popupEvents.dismissed();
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
                mPopupEvents = popupEvents;
                mLastClickAt = 0;
                if (draw != null) {
                    claimed = draw.claim(System.currentTimeMillis());
                    if (!claimed) { dismissDialog(); return; }
                }
                if (!isResumed() || !mActivity.hasWindowFocus()
                        || (page != null && !isWithinDisplaySchedule(config, System.currentTimeMillis()))) {
                    dismissDialog();
                    return;
                }
                dialog.show();
                if (!dialog.isShowing()) { dismissDialog(); return; }
                if (page != null) checkDisplaySchedule();
                if (mDialog != dialog) return;
                shown = true;
                long shownAt = SystemClock.uptimeMillis();
                if (popupEvents != null) popupEvents.shown();
                if (dismiss != null && config.closeSeconds > 0) {
                    updateDismissLock(dialog, dismiss, shownAt + TimeUnit.SECONDS.toMillis(config.closeSeconds));
                }
            } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
                if (mPopupEvents != null) mPopupEvents.suppressClose();
                dismissDialog();
                Log.w(TAG, "Could not show interstitial", error);
            } finally {
                if (draw != null && claimed && !shown) {
                    try { draw.release(); }
                    catch (RuntimeException | LinkageError error) {
                        Log.d(TAG, "Could not release interstitial display", error);
                    }
                }
            }
        }

        private void videoFailed(Dialog dialog, boolean localPreview) {
            if (mDialog != dialog) return;
            if (mPopupEvents != null) mPopupEvents.suppressClose();
            dismissDialog();
            if (localPreview) {
                Toast.makeText(mActivity, R.string.ucrop_interstitial_video_unavailable, Toast.LENGTH_SHORT).show();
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
            InterstitialConfig config = mConfig;
            if (dialog == null || config == null) return;
            try {
                long now = System.currentTimeMillis();
                if (isWithinDisplaySchedule(config, now)) {
                    long remaining = config.schedule.nextEnd(now) - now;
                    mHandler.removeCallbacks(mScheduleCheck);
                    if (mHandler.postAtTime(mScheduleCheck, dialog, SystemClock.uptimeMillis() + remaining)) return;
                }
            } catch (RuntimeException | LinkageError error) {
                Log.d(TAG, "Could not check interstitial display schedule", error);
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
                applyCopy(dialog, R.id.ucrop_interstitial_cancel, mConfig, "cancel");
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
                    Log.w(TAG, "Could not update interstitial countdown", error);
                }
            },
                    dialog, unlockAt - TimeUnit.SECONDS.toMillis(seconds - 1));
        }

        private void openPlayStore() {
            try { openPlayStoreSafely(); }
            catch (RuntimeException | LinkageError error) {
                if (mPopupEvents != null) mPopupEvents.suppressClose();
                dismissDialog();
                Log.d(TAG, "Could not handle interstitial click", error);
            }
        }

        private void openPlayStoreSafely() {
            if (mDialog == null || mPlayUri == null || !isResumed()) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (mLastClickAt != 0 && now - mLastClickAt < 800) return;
            mLastClickAt = now;
            InterstitialPopupEvents events = mPopupEvents;
            if (events != null) {
                events.clicked();
                events.suppressClose();
            }
            if (openPlayLink(InterstitialProtocol.PLAY_PACKAGE) || openPlayLink(null)) {
                dismissDialog();
            } else {
                if (events != null) events.allowUserClose();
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
                    Log.w(TAG, "Could not dismiss interstitial dialog", error);
                } finally {
                    mConfig = null;
                    mPlayUri = null;
                    mPopupEvents = null;
                }
            }
        }

        private void cancel() {
            mSelection = null;
            try {
                if (mPopupEvents != null) mPopupEvents.suppressClose();
                dismissDialog();
                mActivity.getLifecycle().removeObserver(this);
                mDecor.setTag(R.id.ucrop_interstitial_session, null);
            } catch (RuntimeException | LinkageError error) {
                Log.d(TAG, "Could not clean up interstitial", error);
            }
        }
    }
}
