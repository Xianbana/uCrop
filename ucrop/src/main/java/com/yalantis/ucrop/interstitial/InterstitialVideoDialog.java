package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.R;

import android.app.Dialog;
import android.content.Context;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.VideoView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.io.File;
import java.util.concurrent.TimeUnit;

final class InterstitialVideoDialog extends Dialog {
    private static final long START_TIMEOUT_MS = 10_000;
    private static final long UPDATE_INTERVAL_MS = 100;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable update = this::updateControls;
    private final Runnable startTimeout = this::playbackFailed;
    private InterstitialConfig config;
    private File video;
    private Runnable onPlaybackError;
    private Runnable onCountdownFinished;
    private VideoView player;
    private ProgressBar progress;
    private TextView countdown;
    private View close;
    private long startedAt = -1;
    private long shownSeconds = -1;
    private boolean ended;
    private boolean stopped;

    InterstitialVideoDialog(Context context) {
        super(context, R.style.ucrop_InterstitialVideoDialog);
    }

    void bind(InterstitialConfig config, File video, Runnable onOpenLink, Runnable onClose,
              Runnable onPlaybackError, Runnable onCountdownFinished) {
        this.config = config;
        this.video = video;
        this.onPlaybackError = onPlaybackError;
        this.onCountdownFinished = onCountdownFinished;
        setTitle(config.appName);
        setContentView(R.layout.ucrop_dialog_interstitial_video);
        findViewById(R.id.ucrop_interstitial_video_link).setOnClickListener(view -> onOpenLink.run());
        progress = findViewById(R.id.ucrop_interstitial_video_progress);
        countdown = findViewById(R.id.ucrop_interstitial_video_countdown);
        close = findViewById(R.id.ucrop_interstitial_video_close);
        close.setOnClickListener(view -> onClose.run());
        updateCloseButton(config.videoCloseSeconds);

        player = findViewById(R.id.ucrop_interstitial_video_player);
        player.setOnInfoListener((media, what, extra) -> {
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) playbackStarted();
            return false;
        });
        player.setOnCompletionListener(media -> {
            if (stopped) return;
            ended = true;
            playbackStarted();
            progress.setProgress(progress.getMax());
        });
        player.setOnErrorListener((media, what, extra) -> {
            playbackFailed();
            return true;
        });

        View stage = findViewById(R.id.ucrop_interstitial_video_stage);
        View controls = findViewById(R.id.ucrop_interstitial_video_controls);
        ViewCompat.setOnApplyWindowInsetsListener(stage, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            stage.setPadding(safe.left, 0, safe.right, safe.bottom);
            controls.setPadding(safe.left, safe.top, safe.right, 0);
            return insets;
        });
    }

    @Override protected void onStart() {
        super.onStart();
        Window window = getWindow();
        if (window != null) {
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            WindowCompat.setDecorFitsSystemWindows(window, false);
            WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(window, window.getDecorView());
            bars.setAppearanceLightStatusBars(false);
            bars.setAppearanceLightNavigationBars(false);
            bars.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(WindowInsetsCompat.Type.statusBars());
        }
        handler.postDelayed(startTimeout, START_TIMEOUT_MS);
        player.setVideoPath(video.getAbsolutePath());
        player.start();
    }

    @Override protected void onStop() {
        stopped = true;
        handler.removeCallbacksAndMessages(null);
        if (player != null) {
            player.setOnErrorListener(null);
            player.setOnCompletionListener(null);
            player.setOnInfoListener(null);
            try {
                player.stopPlayback();
            } catch (RuntimeException error) {
                android.util.Log.w(InterstitialController.TAG, "Video already released", error);
            }
        }
        super.onStop();
    }

    private void playbackStarted() {
        if (stopped || startedAt >= 0) return;
        startedAt = SystemClock.uptimeMillis();
        handler.removeCallbacks(startTimeout);
        updateControls();
    }

    private void playbackFailed() {
        if (stopped || !isShowing()) return;
        handler.removeCallbacksAndMessages(null);
        onPlaybackError.run();
    }

    private void updateControls() {
        if (stopped) return;
        try {
            refreshProgress();
        } catch (RuntimeException | LinkageError error) {
            // VideoView can lose its surface between two progress callbacks.
            playbackFailed();
        }
    }

    private void refreshProgress() {
        long elapsed = SystemClock.uptimeMillis() - startedAt;
        long remaining = Math.max(0, TimeUnit.SECONDS.toMillis(config.videoCloseSeconds) - elapsed);
        updateCloseButton((remaining + 999) / 1000);
        if (!ended) {
            int duration = player.getDuration();
            if (duration > 0) progress.setProgress((int) ((long) progress.getMax() * player.getCurrentPosition() / duration));
        }
        if (!ended || remaining > 0) handler.postDelayed(update, UPDATE_INTERVAL_MS);
        if (remaining == 0 && onCountdownFinished != null) {
            Runnable callback = onCountdownFinished;
            onCountdownFinished = null;
            callback.run();
        }
    }

    private void updateCloseButton(long seconds) {
        if (shownSeconds == seconds) return;
        shownSeconds = seconds;
        boolean unlocked = seconds == 0;
        setCancelable(unlocked);
        close.setVisibility(unlocked ? View.VISIBLE : View.GONE);
        countdown.setVisibility(unlocked ? View.GONE : View.VISIBLE);
        if (!unlocked) {
            countdown.setText(getContext().getString(R.string.ucrop_interstitial_video_countdown, seconds));
            countdown.setContentDescription(config.ui.get("dismissWait").replace("{seconds}", Long.toString(seconds)));
        }
    }
}
