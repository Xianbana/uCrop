package com.cut.cover

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import androidx.core.net.toUri

class CutActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private var contentHasEnded = false
    private var adSessionId = 0L
    private val imageExecutorDelegate = lazy(LazyThreadSafetyMode.NONE) {
        Executors.newSingleThreadExecutor()
    }
    private val imageExecutor: ExecutorService
        get() = imageExecutorDelegate.value
    private val showCloseButton = Runnable {
        safelyRun("显示关闭按钮") {
            findViewById<View?>(R.id.cut_cover_close_button)?.visibility = View.VISIBLE
        }
    }
    private val updateVideoProgress = object : Runnable {
        override fun run() {
            safelyRun("更新视频进度") {
                val progressBar = findViewById<ProgressBar?>(R.id.cut_cover_video_progress)
                    ?: return@safelyRun
                val currentPlayer = player ?: return@safelyRun
                val duration = currentPlayer.duration
                if (duration > 0L) {
                    val progress = (
                        currentPlayer.currentPosition.coerceAtLeast(0L).toDouble() /
                            duration.toDouble() * VIDEO_PROGRESS_MAX
                        ).toInt().coerceIn(0, VIDEO_PROGRESS_MAX)
                    progressBar.progress = progress
                }
                if (!contentHasEnded && !isFinishing && !isDestroyed) {
                    progressBar.postDelayed(this, VIDEO_PROGRESS_UPDATE_INTERVAL_MS)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        adSessionId = runCatching { intent.getLongExtra(EXTRA_AD_SESSION_ID, 0L) }
            .getOrDefault(0L)
        safelyRun("登记广告页面状态") {
            CutCoverSdk.notifyAdActivityCreated(adSessionId)
        }
        runCatching {
            val creativeLayout = creativeLayout()
            setContentView(
                if (creativeLayout == PromotionLayout.LANDSCAPE) {
                    R.layout.cut_cover_activity_ad_landscape
                } else {
                    R.layout.cut_cover_activity_ad_portrait
                },
            )
            enterImmersiveMode()
            bindAppInformation()
            CutCoverLog.info("展示页面已创建，屏幕方向=竖直，广告版式=${creativeLayout.chineseName()}")

            requireNotNull(findViewById<View?>(R.id.cut_cover_root)) {
                "广告布局缺少根容器"
            }.setOnClickListener { safelyRun("打开安装页面") { openInstallPage() } }
            requireNotNull(findViewById<View?>(R.id.cut_cover_close_button)) {
                "广告布局缺少关闭按钮"
            }.apply {
                setOnClickListener { safelyRun("关闭广告") { finish() } }
                postDelayed(showCloseButton, CLOSE_BUTTON_DELAY_MS)
            }
            requireNotNull(findViewById<View?>(R.id.cut_cover_install_button)) {
                "广告布局缺少安装按钮"
            }.setOnClickListener { safelyRun("打开安装页面") { openInstallPage() } }
            requireNotNull(findViewById<View?>(R.id.cut_cover_app_card)) {
                "广告布局缺少应用信息区域"
            }.setOnClickListener { safelyRun("打开安装页面") { openInstallPage() } }
            findViewById<View?>(R.id.cut_cover_top_creative)
                ?.setOnClickListener { safelyRun("打开安装页面") { openInstallPage() } }
            findViewById<View?>(R.id.cut_cover_bottom_creative)
                ?.setOnClickListener { safelyRun("打开安装页面") { openInstallPage() } }
            startVideo()
        }.onFailure { error ->
            CutCoverLog.error("广告页面创建失败，已安全关闭：${error.safeMessage()}", error)
            runCatching { finish() }
        }
    }

    private fun startVideo() {
        val videoPath = intent.getStringExtra(EXTRA_VIDEO_PATH)
        val videoFile = videoPath?.let(::File)
        if (videoFile == null || !videoFile.isFile || videoFile.length() <= 0L) {
            CutCoverLog.error("视频播放失败：本地视频文件不存在")
            showAppInformation()
            return
        }
        val videoUri = Uri.fromFile(videoFile)
        CutCoverLog.info("开始播放本地视频：${videoFile.absolutePath}")
        runCatching {
            ExoPlayer.Builder(this).build().also { exoPlayer ->
                player = exoPlayer
                val playerView = requireNotNull(
                    findViewById<PlayerView?>(R.id.cut_cover_player),
                ) { "广告布局缺少视频播放器" }
                playerView.player = exoPlayer
                exoPlayer.setMediaItem(MediaItem.fromUri(videoUri))
                exoPlayer.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) {
                            CutCoverLog.info("视频播放结束，展示应用信息")
                            safelyRun("展示应用信息") { showAppInformation() }
                        } else if (playbackState == Player.STATE_READY) {
                            safelyRun("启动视频进度更新") { startVideoProgressUpdates() }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        CutCoverLog.error("视频播放异常：${error.message}", error)
                        safelyRun("播放异常后的降级展示") { showAppInformation() }
                    }
                })
                exoPlayer.prepare()
                exoPlayer.playWhenReady = true
                startVideoProgressUpdates()
            }
        }.onFailure { error ->
            CutCoverLog.error("播放器初始化失败：${error.message}", error)
            releasePlayer()
            showAppInformation()
        }
    }

    private fun bindAppInformation() {
        val appName = intent.getStringExtra(EXTRA_APP_NAME).orEmpty()
        val description = intent.getStringExtra(EXTRA_DESCRIPTION).orEmpty()
        requireNotNull(findViewById<TextView?>(R.id.cut_cover_app_name)).text = appName
        requireNotNull(findViewById<TextView?>(R.id.cut_cover_description)).text = description

        requireNotNull(findViewById<ImageView?>(R.id.cut_cover_app_icon)).apply {
            contentDescription = getString(R.string.cut_cover_app_icon, appName)
        }
        bindDownloadedImage(R.id.cut_cover_app_icon, EXTRA_ICON_PATH, "应用图标")
    }

    private fun bindDownloadedImage(viewId: Int, pathExtra: String, displayName: String) {
        val imageView = findViewById<ImageView?>(viewId) ?: return
        val file = intent.getStringExtra(pathExtra)?.let(::File)
        if (file == null || !file.isFile || file.length() <= 0L) {
            CutCoverLog.error("$displayName 加载失败：本地文件不存在")
            return
        }
        imageView.post {
            val targetWidth = imageView.width.coerceAtLeast(1)
            val targetHeight = imageView.height.coerceAtLeast(1)
            runCatching {
                imageExecutor.execute {
                    val decoded = runCatching {
                        decodeSampledBitmap(file, targetWidth, targetHeight)
                    }
                    imageView.post {
                        safelyRun("$displayName 更新界面") {
                            val bitmap = decoded.getOrElse { error ->
                                CutCoverLog.error(
                                    "$displayName 解码异常，已忽略：${error.safeMessage()}",
                                    error,
                                )
                                return@safelyRun
                            }
                            if (bitmap == null) {
                                CutCoverLog.error("$displayName 解码失败：${file.absolutePath}")
                            } else if (isFinishing || isDestroyed) {
                                bitmap.recycle()
                            } else {
                                runCatching { imageView.setImageBitmap(bitmap) }
                                    .onFailure { bitmap.recycle() }
                                    .getOrThrow()
                            }
                        }
                    }
                }
            }.onFailure { error ->
                CutCoverLog.error("$displayName 解码任务提交失败，已忽略：${error.safeMessage()}", error)
            }
        }
    }

    private fun decodeSampledBitmap(file: File, targetWidth: Int, targetHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        val safeWidth = targetWidth.coerceAtLeast(1)
        val safeHeight = targetHeight.coerceAtLeast(1)
        while (bounds.outWidth / (sampleSize * 2) >= safeWidth &&
            bounds.outHeight / (sampleSize * 2) >= safeHeight
        ) {
            sampleSize *= 2
        }
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sampleSize },
        )
    }

    private fun showAppInformation() {
        if (contentHasEnded || isFinishing || isDestroyed) return
        contentHasEnded = true
        player?.pause()
        completeVideoProgress()
        requireNotNull(findViewById<View?>(R.id.cut_cover_end_mask)).apply {
            alpha = 0f
            visibility = View.VISIBLE
            animate().alpha(1f).setDuration(250L).start()
        }
        requireNotNull(findViewById<View?>(R.id.cut_cover_app_card)).apply {
            animate()
                .scaleX(1.02f)
                .scaleY(1.02f)
                .setDuration(160L)
                .withEndAction {
                    safelyRun("恢复应用信息卡片动画") {
                        animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
                    }
                }
                .start()
        }
    }

    private fun creativeLayout(): PromotionLayout = runCatching {
        PromotionLayout.valueOf(intent.getStringExtra(EXTRA_LAYOUT).orEmpty())
    }.getOrDefault(PromotionLayout.PORTRAIT)

    private fun PromotionLayout.chineseName(): String = when (this) {
        PromotionLayout.PORTRAIT -> "竖版素材"
        PromotionLayout.LANDSCAPE -> "横版素材"
    }

    private fun openInstallPage() {
        val targetPackage = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        if (targetPackage.isBlank()) {
            CutCoverLog.warning("打开应用商店失败：目标包名为空")
            return
        }
        val uri = "market://details".toUri().buildUpon()
            .appendQueryParameter("id", targetPackage)
            .appendQueryParameter("referrer", INSTALL_REFERRER)
            .build()
        val fallbackUri = "https://play.google.com/store/apps/details".toUri().buildUpon()
            .appendQueryParameter("id", targetPackage)
            .appendQueryParameter("referrer", INSTALL_REFERRER)
            .build()
        CutCoverLog.info("准备打开应用商店：$targetPackage，referrer=$INSTALL_REFERRER")
        val opened = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }.isSuccess || runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, fallbackUri))
        }.isSuccess

        if (!opened) {
            CutCoverLog.warning("没有找到可打开的应用商店或浏览器")
            runCatching {
                Toast.makeText(this, R.string.cut_cover_no_app_store, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun enterImmersiveMode() {
        runCatching {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!contentHasEnded) safelyRun("恢复视频播放") {
            player?.play()
            startVideoProgressUpdates()
        }
    }

    override fun onStop() {
        stopVideoProgressUpdates()
        safelyRun("暂停视频播放") { player?.pause() }
        super.onStop()
    }

    override fun onDestroy() {
        safelyRun("移除延迟任务") {
            findViewById<View?>(R.id.cut_cover_close_button)?.removeCallbacks(showCloseButton)
            stopVideoProgressUpdates()
        }
        safelyRun("释放播放器") { releasePlayer() }
        safelyRun("停止图片解码任务") {
            if (imageExecutorDelegate.isInitialized()) imageExecutor.shutdownNow()
        }
        safelyRun("恢复 SDK 展示状态") {
            CutCoverSdk.notifyAdActivityClosed(adSessionId)
        }
        super.onDestroy()
    }

    private fun releasePlayer() {
        findViewById<PlayerView?>(R.id.cut_cover_player)?.player = null
        runCatching { player?.release() }
        player = null
        CutCoverLog.info("播放器资源已释放")
    }

    private fun startVideoProgressUpdates() {
        findViewById<ProgressBar?>(R.id.cut_cover_video_progress)?.apply {
            removeCallbacks(updateVideoProgress)
            post(updateVideoProgress)
        }
    }

    private fun stopVideoProgressUpdates() {
        findViewById<ProgressBar?>(R.id.cut_cover_video_progress)
            ?.removeCallbacks(updateVideoProgress)
    }

    private fun completeVideoProgress() {
        stopVideoProgressUpdates()
        findViewById<ProgressBar?>(R.id.cut_cover_video_progress)?.progress = VIDEO_PROGRESS_MAX
    }

    private inline fun safelyRun(action: String, block: () -> Unit) {
        runCatching(block).onFailure { error ->
            CutCoverLog.error("$action 异常，已拦截：${error.safeMessage()}", error)
        }
    }

    private fun Throwable.safeMessage(): String = message?.take(300) ?: javaClass.simpleName

    companion object {
        internal const val EXTRA_VIDEO_PATH = "com.cut.cover.extra.VIDEO_PATH"
        internal const val EXTRA_ICON_PATH = "com.cut.cover.extra.ICON_PATH"
        internal const val EXTRA_PACKAGE_NAME = "com.cut.cover.extra.PACKAGE_NAME"
        internal const val EXTRA_APP_NAME = "com.cut.cover.extra.APP_NAME"
        internal const val EXTRA_DESCRIPTION = "com.cut.cover.extra.DESCRIPTION"
        internal const val EXTRA_LAYOUT = "com.cut.cover.extra.LAYOUT"
        internal const val EXTRA_AD_SESSION_ID = "com.cut.cover.extra.AD_SESSION_ID"
        private const val INSTALL_REFERRER =
            "utm_source=cutcover&utm_medium=video_ad&utm_campaign=app_promotion"
        private const val CLOSE_BUTTON_DELAY_MS = 5_000L
        private const val VIDEO_PROGRESS_MAX = 1_000
        private const val VIDEO_PROGRESS_UPDATE_INTERVAL_MS = 100L

        @Deprecated("请先调用 CutCoverSdk.initialize，再使用 CutCoverSdk.show")
        @JvmStatic
        fun show(context: Context?, installUri: String? = null): Boolean {
            if (installUri != null) CutCoverLog.warning("旧版 installUri 参数已忽略，请通过配置文件提供目标包名")
            return CutCoverSdk.show(context)
        }
    }
}
