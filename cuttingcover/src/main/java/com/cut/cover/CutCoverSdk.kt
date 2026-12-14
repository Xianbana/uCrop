package com.cut.cover

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object CutCoverSdk {
    private val executor by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Executors.newSingleThreadExecutor()
    }
    private val mainHandler by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Handler(Looper.getMainLooper())
    }
    private val showLock = Any()
    private val initializing = AtomicBoolean(false)
    private val adShowing = AtomicBoolean(false)
    private val adSessionCounter = AtomicLong(0L)

    @Volatile
    private var activeAdSessionId = 0L

    @Volatile
    private var launchWatchdog: Runnable? = null

    @Volatile
    private var runtime: PromotionRuntime? = null

    @JvmStatic
    fun initialize(
        context: Context?,
        callback: ((InitializationResult) -> Unit)? = null,
    ) {
        val appContext = runCatching { context?.applicationContext }.getOrNull()
        if (appContext == null) {
            val result = InitializationResult(false, "初始化失败：Context 为空")
            CutCoverLog.error(result.message)
            dispatchInitializationCallback(callback, result)
            return
        }
        if (!initializing.compareAndSet(false, true)) {
            CutCoverLog.info("初始化请求已忽略：当前正在初始化")
            dispatchInitializationCallback(
                callback,
                InitializationResult(false, "初始化正在进行中"),
            )
            return
        }
        safelyLogEnvironment(appContext, "初始化前")
        val accepted = runCatching {
            executor.execute {
                try {
                    val result = runCatching {
                        PromotionRepository(appContext).initialize(CONFIG_URL)
                    }.fold(
                        onSuccess = { repositoryResult ->
                            safelyLogEnvironment(appContext, "初始化完成前")
                            runtime = repositoryResult.runtime
                            InitializationResult(
                                isSuccess = true,
                                message = "初始化成功",
                                videoCount = repositoryResult.videoCount,
                                downloadedVideoCount = repositoryResult.downloadedVideoCount,
                            )
                        },
                        onFailure = { error ->
                            CutCoverLog.error("初始化失败：${error.safeMessage()}", error)
                            val retainedPreviousRuntime = runtime != null
                            if (retainedPreviousRuntime) {
                                CutCoverLog.warning("初始化刷新失败，继续保留上一次可用配置")
                            }
                            InitializationResult(
                                isSuccess = false,
                                message = if (retainedPreviousRuntime) {
                                    "初始化刷新失败，已保留上一次可用配置：${error.safeMessage()}"
                                } else {
                                    "初始化失败：${error.safeMessage()}"
                                },
                            )
                        },
                    )
                    dispatchInitializationCallback(callback, result)
                } finally {
                    initializing.set(false)
                }
            }
            true
        }.getOrElse { error ->
            initializing.set(false)
            CutCoverLog.error("初始化任务提交失败：${error.safeMessage()}", error)
            false
        }
        if (!accepted) {
            dispatchInitializationCallback(callback, InitializationResult(false, "初始化任务提交失败"))
        }
    }

    @JvmStatic
    fun isReady(): Boolean = runtime != null

    @JvmStatic
    fun show(
        context: Context?,
        languageTag: String? = Locale.getDefault().toLanguageTag(),
        callback: ((Boolean) -> Unit)? = null,
    ): Boolean {
        if (context == null) return finishShow(false, callback, "Context 为空")
        val appContext = runCatching { context.applicationContext ?: context }
            .getOrElse { error ->
                CutCoverLog.error("展示失败，无法获取应用 Context：${error.safeMessage()}", error)
                return finishShow(false, callback)
            }
        safelyLogEnvironment(appContext, "展示前")
        val started = runCatching {
            synchronized(showLock) {
                startShow(
                    context = context,
                    appContext = appContext,
                    languageTag = languageTag.orEmpty().ifBlank {
                        Locale.getDefault().toLanguageTag()
                    },
                )
            }
        }.getOrElse { error ->
            adShowing.set(false)
            CutCoverLog.error("展示失败，异常已拦截：${error.safeMessage()}", error)
            false
        }
        return finishShow(started, callback)
    }

    private fun startShow(
        context: Context,
        appContext: Context,
        languageTag: String,
    ): Boolean {
        val currentRuntime = runtime
        if (currentRuntime == null) {
            CutCoverLog.warning("展示失败：SDK 尚未初始化完成")
            return false
        }

        if (context is Activity && (context.isFinishing || context.isDestroyed)) {
            CutCoverLog.warning("展示失败：宿主 Activity 已结束")
            return false
        }
        if (!adShowing.compareAndSet(false, true)) {
            CutCoverLog.info("展示已忽略：广告页面当前已在展示")
            return false
        }

        val tracker = DailyDisplayTracker(appContext)
        val displayedCount = tracker.displayCount()
        if (displayedCount >= currentRuntime.showCount) {
            adShowing.set(false)
            CutCoverLog.info(
                "展示已停止：今日次数已达上限 $displayedCount/${currentRuntime.showCount}",
            )
            return false
        }

        val averageInterval = currentRuntime.averageShowInterval
        val gateResult = tracker.consumeDisplayGate(averageInterval)
        if (!gateResult.shouldDisplay) {
            adShowing.set(false)
            CutCoverLog.info(
                "随机展示间隔未到：平均间隔=$averageInterval，距离下次展示还需 ${gateResult.remainingCalls} 次调用，返回展示失败",
            )
            return false
        }
        CutCoverLog.info("随机展示间隔已到：平均间隔=$averageInterval，继续准备展示")

        val apps = currentRuntime.apps
        if (apps.isEmpty()) {
            adShowing.set(false)
            CutCoverLog.warning("展示失败：运行时应用列表为空")
            return false
        }
        val startAppIndex = Math.floorMod(tracker.appIndex(), apps.size)
        val selection = (apps.indices).firstNotNullOfOrNull { offset ->
            val appIndex = (startAppIndex + offset) % apps.size
            val app = apps[appIndex]
            if (app.packageName == context.packageName || app.videos.isEmpty()) {
                return@firstNotNullOfOrNull null
            }
            val localized = app.textFor(languageTag) ?: return@firstNotNullOfOrNull null
            val videoIndex = Math.floorMod(tracker.videoIndex(app.packageName), app.videos.size)
            DisplaySelection(
                appIndex = appIndex,
                app = app,
                videoIndex = videoIndex,
                video = app.videos[videoIndex],
                matchedLanguage = localized.first,
                text = localized.second,
            )
        }
        if (selection == null) {
            adShowing.set(false)
            CutCoverLog.warning("展示失败：没有符合当前宿主的可用视频")
            return false
        }

        val app = selection.app
        val video = selection.video
        val layout = video.layout
        val adSessionId = adSessionCounter.incrementAndGet()
        CutCoverLog.info(
            "准备展示：今日次数=$displayedCount/${currentRuntime.showCount}，应用=${app.packageName}，语言=${selection.matchedLanguage}，版式=${layout.chineseName()}，屏幕方向=竖直，视频=${video.number}",
        )
        val intent = Intent(context, CutActivity::class.java).apply {
            putExtra(CutActivity.EXTRA_VIDEO_PATH, video.file.absolutePath)
            putExtra(CutActivity.EXTRA_ICON_PATH, app.iconFile?.absolutePath)
            putExtra(CutActivity.EXTRA_PACKAGE_NAME, app.packageName)
            putExtra(CutActivity.EXTRA_APP_NAME, selection.text.name)
            putExtra(CutActivity.EXTRA_DESCRIPTION, selection.text.description)
            putExtra(CutActivity.EXTRA_LAYOUT, layout.name)
            putExtra(CutActivity.EXTRA_AD_SESSION_ID, adSessionId)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activeAdSessionId = adSessionId
        val started = runCatching {
            context.startActivity(intent)
            true
        }.getOrElse { error ->
            clearAdSession(adSessionId)
            CutCoverLog.error("展示页面启动失败：${error.message}", error)
            false
        }
        if (started) {
            scheduleLaunchWatchdog(adSessionId)
            runCatching {
                tracker.recordSuccess(
                    nextAppIndex = (selection.appIndex + 1) % apps.size,
                    packageName = app.packageName,
                    nextVideoIndex = (selection.videoIndex + 1) % app.videos.size,
                    averageInterval = averageInterval,
                )
            }.onSuccess { record ->
                CutCoverLog.info(
                    "展示计数成功：今日 ${record.displayCount}/${currentRuntime.showCount}，下一次展示间隔=${record.nextInterval} 次调用",
                )
            }.onFailure { error ->
                CutCoverLog.warning("展示成功，但保存展示次数失败：${error.safeMessage()}", error)
            }
        }
        return started
    }

    private fun finishShow(
        result: Boolean,
        callback: ((Boolean) -> Unit)?,
        failureReason: String? = null,
    ): Boolean {
        if (failureReason != null) CutCoverLog.warning("展示失败：$failureReason")
        if (callback == null) return result
        val action = Runnable {
            runCatching { callback(result) }
                .onFailure { error ->
                    CutCoverLog.error("展示结果回调异常，已拦截：${error.safeMessage()}", error)
                }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run()
        } else {
            runCatching { mainHandler.post(action) }
                .onFailure { error ->
                    CutCoverLog.error("展示结果回调调度失败：${error.safeMessage()}", error)
                }
        }
        return result
    }

    private fun dispatchInitializationCallback(
        callback: ((InitializationResult) -> Unit)?,
        result: InitializationResult,
    ) {
        if (callback == null) return
        val action = Runnable {
            runCatching { callback(result) }
                .onFailure { error ->
                    CutCoverLog.error("初始化结果回调异常，已拦截：${error.safeMessage()}", error)
                }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action.run()
        else runCatching { mainHandler.post(action) }
            .onFailure { error ->
                CutCoverLog.error("初始化结果回调调度失败：${error.safeMessage()}", error)
            }
    }

    private fun safelyLogEnvironment(context: Context, stage: String) {
        runCatching { RegionAccessPolicy.warnings(context) }
            .onSuccess { warnings ->
                warnings.forEach { warning ->
                    CutCoverLog.warning("$stage 环境提示（仅日志，不拦截）：$warning")
                }
            }
            .onFailure { error ->
                CutCoverLog.warning("$stage 环境检测异常，已忽略：${error.safeMessage()}", error)
            }
    }

    internal fun notifyAdActivityCreated(adSessionId: Long) {
        if (adSessionId <= 0L) return
        synchronized(showLock) {
            if (adSessionId != adSessionCounter.get()) return
            activeAdSessionId = adSessionId
            adShowing.set(true)
            cancelLaunchWatchdog()
        }
    }

    internal fun notifyAdActivityClosed(adSessionId: Long) {
        if (adSessionId <= 0L) return
        synchronized(showLock) {
            if (activeAdSessionId != adSessionId) return
            cancelLaunchWatchdog()
            activeAdSessionId = 0L
            adShowing.set(false)
        }
    }

    private fun scheduleLaunchWatchdog(adSessionId: Long) {
        cancelLaunchWatchdog()
        val watchdog = Runnable {
            synchronized(showLock) {
                if (activeAdSessionId != adSessionId) return@synchronized
                activeAdSessionId = 0L
                adShowing.set(false)
                launchWatchdog = null
                CutCoverLog.warning("广告页面启动超时，展示状态已自动恢复")
            }
        }
        launchWatchdog = watchdog
        val posted = runCatching {
            mainHandler.postDelayed(watchdog, ACTIVITY_LAUNCH_TIMEOUT_MS)
        }.getOrDefault(false)
        if (!posted) {
            launchWatchdog = null
            CutCoverLog.warning("广告页面启动超时保护任务提交失败")
        }
    }

    private fun clearAdSession(adSessionId: Long) {
        synchronized(showLock) {
            if (activeAdSessionId != adSessionId) return
            cancelLaunchWatchdog()
            activeAdSessionId = 0L
            adShowing.set(false)
        }
    }

    private fun cancelLaunchWatchdog() {
        launchWatchdog?.let { watchdog ->
            runCatching { mainHandler.removeCallbacks(watchdog) }
        }
        launchWatchdog = null
    }

    private fun Throwable.safeMessage(): String = message?.take(300) ?: javaClass.simpleName

    private fun PromotionLayout.chineseName(): String = when (this) {
        PromotionLayout.PORTRAIT -> "竖版素材"
        PromotionLayout.LANDSCAPE -> "横版素材"
    }

    private const val CONFIG_URL =
        "https://xianbana.github.io/Tetris/promotion/config.json"
    private const val ACTIVITY_LAUNCH_TIMEOUT_MS = 15_000L

    private data class DisplaySelection(
        val appIndex: Int,
        val app: PreparedApp,
        val videoIndex: Int,
        val video: PreparedVideo,
        val matchedLanguage: String,
        val text: PromotionText,
    )
}
