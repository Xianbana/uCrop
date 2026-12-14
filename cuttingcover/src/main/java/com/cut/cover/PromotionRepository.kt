package com.cut.cover

import android.content.Context
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

internal class PromotionRepository(context: Context) {
    private val rootDirectory = File(context.filesDir, ROOT_DIRECTORY)
    private var downloadedVideoCount = 0

    fun initialize(configUrlValue: String): RepositoryResult {
        downloadedVideoCount = 0
        val configUrl = parseHttpsUrl(configUrlValue)
        require(rootDirectory.exists() || rootDirectory.mkdirs()) { "无法创建 SDK 私有目录" }
        CutCoverLog.info("初始化开始，配置地址：$configUrl")

        val remoteResult = runCatching { loadRemote(configUrl) }
        remoteResult.onSuccess { result ->
            runCatching { saveSnapshot(result.configJson, result.i18nJson) }
                .onFailure { error ->
                    CutCoverLog.warning("有效配置缓存保存失败，本次仍可正常使用：${error.message}", error)
                }
            CutCoverLog.info("服务端配置校验成功")
        }
        val loaded = remoteResult.getOrElse { remoteError ->
            CutCoverLog.warning("服务端配置不可用，尝试最后有效缓存：${remoteError.message}", remoteError)
            downloadedVideoCount = 0
            runCatching { loadSnapshot(configUrl) }.getOrElse { cacheError ->
                throw IllegalStateException(
                    "服务端配置和最后有效缓存均不可用；服务端=${remoteError.safeMessage()}；缓存=${cacheError.safeMessage()}",
                    cacheError,
                )
            }
        }

        CutCoverLog.info(
            "初始化完成，共检查 ${loaded.result.videoCount} 个视频，本次下载 $downloadedVideoCount 个",
        )
        return loaded.result.copy(downloadedVideoCount = downloadedVideoCount)
    }

    private fun loadRemote(configUrl: URL): LoadedConfiguration {
        val configJson = fetchJson(configUrl, "主配置", MAX_CONFIG_BYTES)
        validateConfig(configJson)
        val i18nPath = configJson.optString("i18n", DEFAULT_I18N_FILE_NAME).trim()
        require(i18nPath.isNotEmpty()) { "主配置的 i18n 地址为空" }
        val i18nUrl = resolveHttpsUrl(configUrl, i18nPath)
        val i18nJson = fetchJson(i18nUrl, "国际化配置", MAX_I18N_BYTES)
        validateI18n(configJson, i18nJson)
        return LoadedConfiguration(configJson, i18nJson, prepareRuntime(configUrl, configJson, i18nJson))
    }

    private fun loadSnapshot(configUrl: URL): LoadedConfiguration {
        val snapshotFile = File(rootDirectory, SNAPSHOT_FILE_NAME)
        var needsMigration = !snapshotFile.isFile
        val snapshot = if (snapshotFile.isFile) {
            runCatching { readJsonFile(snapshotFile, MAX_SNAPSHOT_BYTES, "最后有效缓存") }
                .onFailure { error ->
                    needsMigration = true
                    CutCoverLog.warning("最后有效缓存已损坏，尝试旧版缓存：${error.message}")
                }
                .getOrElse { loadLegacySnapshot() }
        } else loadLegacySnapshot()
        val configJson = snapshot.optJSONObject("config") ?: error("最后有效缓存缺少 config")
        val i18nJson = snapshot.optJSONObject("i18n") ?: error("最后有效缓存缺少 i18n")
        validateConfig(configJson)
        validateI18n(configJson, i18nJson)
        CutCoverLog.info("最后有效配置缓存校验成功")
        val loaded = LoadedConfiguration(
            configJson,
            i18nJson,
            prepareRuntime(configUrl, configJson, i18nJson),
        )
        if (needsMigration) {
            runCatching { saveSnapshot(configJson, i18nJson) }
                .onSuccess { CutCoverLog.info("旧版配置缓存已迁移为最后有效快照") }
                .onFailure { error ->
                    CutCoverLog.warning("旧版配置缓存迁移失败，本次仍可正常使用：${error.message}")
                }
        }
        return loaded
    }

    private fun loadLegacySnapshot(): JSONObject {
        val configJson = readJsonFile(
            File(rootDirectory, LEGACY_CONFIG_FILE_NAME),
            MAX_CONFIG_BYTES,
            "旧版主配置缓存",
        )
        val i18nJson = readJsonFile(
            File(rootDirectory, LEGACY_I18N_FILE_NAME),
            MAX_I18N_BYTES,
            "旧版国际化缓存",
        )
        return JSONObject().put("config", configJson).put("i18n", i18nJson)
    }

    private fun prepareRuntime(
        configUrl: URL,
        configJson: JSONObject,
        i18nJson: JSONObject,
    ): RepositoryResult {
        val appsJson = configJson.getJSONArray("apps")
        val preparedApps = buildList {
            for (index in 0 until appsJson.length()) {
                add(prepareApp(configUrl, appsJson.getJSONObject(index), i18nJson))
            }
        }
        require(preparedApps.isNotEmpty()) { "主配置中没有可用应用" }
        return RepositoryResult(
            runtime = PromotionRuntime(
                showCount = configJson.optInt("showCount", 0).coerceIn(0, MAX_SHOW_COUNT),
                averageShowInterval = configJson.optInt(
                    "showProbability",
                    DEFAULT_SHOW_INTERVAL,
                ),
                apps = preparedApps,
            ),
            videoCount = preparedApps.sumOf { it.videos.size },
            downloadedVideoCount = downloadedVideoCount,
        )
    }

    private fun validateConfig(configJson: JSONObject) {
        val appsJson = configJson.optJSONArray("apps") ?: error("主配置缺少 apps 数组")
        require(appsJson.length() in 1..MAX_APP_COUNT) {
            "应用数量必须在 1 到 $MAX_APP_COUNT 之间"
        }
        require(configJson.optInt("showCount", 0) in 0..MAX_SHOW_COUNT) {
            "每日展示次数必须在 0 到 $MAX_SHOW_COUNT 之间"
        }
        require(
            configJson.optInt("showProbability", DEFAULT_SHOW_INTERVAL) in
                1..MAX_SHOW_INTERVAL,
        ) {
            "平均展示间隔必须在 1 到 $MAX_SHOW_INTERVAL 之间"
        }
        for (index in 0 until appsJson.length()) {
            val appJson = appsJson.optJSONObject(index) ?: error("apps[$index] 不是有效对象")
            val packageName = appJson.optString("package").trim()
            require(packageName.length <= MAX_PACKAGE_NAME_LENGTH && PACKAGE_PATTERN.matches(packageName)) {
                "应用包名无效：${packageName.take(100)}"
            }
            val videos = appJson.optJSONArray("videos")
                ?: error("应用 $packageName 缺少 videos 数组")
            require(videos.length() in 1..MAX_VIDEO_COUNT_PER_APP) {
                "应用 $packageName 的视频数量必须在 1 到 $MAX_VIDEO_COUNT_PER_APP 之间"
            }
            val videoNumbers = mutableSetOf<Int>()
            for (videoIndex in 0 until videos.length()) {
                val number = videos.optInt(videoIndex, -1)
                require(number > 0 && videoNumbers.add(number)) {
                    "应用 $packageName 的视频编号无效：${videos.opt(videoIndex)}"
                }
            }
        }
    }

    private fun validateI18n(configJson: JSONObject, i18nJson: JSONObject) {
        val appsJson = configJson.getJSONArray("apps")
        for (index in 0 until appsJson.length()) {
            val packageName = appsJson.getJSONObject(index).getString("package").trim()
            val translations = i18nJson.optJSONObject(packageName)
                ?: error("国际化配置缺少应用：$packageName")
            require(translations.length() in 1..MAX_LANGUAGE_COUNT) {
                "应用 $packageName 的语言数量必须在 1 到 $MAX_LANGUAGE_COUNT 之间"
            }
            var validCount = 0
            translations.keys().forEach { language ->
                require(language.length in 1..MAX_LANGUAGE_TAG_LENGTH) {
                    "应用 $packageName 的语言标签无效"
                }
                val value = translations.optJSONObject(language) ?: return@forEach
                val name = value.optString("name").trim()
                val description = value.optString("description").trim()
                if (name.isNotEmpty() && description.isNotEmpty()) {
                    require(name.length <= MAX_NAME_LENGTH) { "应用 $packageName 的名称过长" }
                    require(description.length <= MAX_DESCRIPTION_LENGTH) { "应用 $packageName 的描述过长" }
                    validCount += 1
                }
            }
            require(validCount > 0) { "应用 $packageName 没有有效国际化文案" }
        }
    }

    private fun prepareApp(
        configUrl: URL,
        appJson: JSONObject,
        i18nJson: JSONObject,
    ): PreparedApp {
        val packageName = appJson.getString("package").trim()
        CutCoverLog.info("开始检查应用资源：$packageName")
        val appDirectory = File(File(rootDirectory, APPS_DIRECTORY), packageName)
        val videoDirectory = File(appDirectory, VIDEOS_DIRECTORY)
        val packageFolder = packageName.substringAfterLast('.')

        val iconPath = appJson.optString("icon").trim()
        val iconFile = iconPath.takeIf(String::isNotEmpty)?.let {
            val target = File(appDirectory, ICON_FILE_NAME)
            ensureAsset(
                resolveHttpsUrl(configUrl, it),
                target,
                "应用图标 $packageName",
                MAX_ICON_BYTES,
                ::validateImage,
            )
            target
        }

        val videosJson = appJson.getJSONArray("videos")
        val videos = buildList {
            for (index in 0 until videosJson.length()) {
                val number = videosJson.getInt(index)
                val videoUrl = resolveHttpsUrl(configUrl, "videos/$packageFolder/$number.mp4")
                val target = File(videoDirectory, "$number.mp4")
                val downloaded = ensureAsset(
                    videoUrl,
                    target,
                    "视频 $packageName/$number.mp4",
                    MAX_VIDEO_BYTES,
                    ::validateVideo,
                )
                if (downloaded) downloadedVideoCount += 1
                add(PreparedVideo(number, target))
            }
        }

        val translationsJson = i18nJson.getJSONObject(packageName)
        val translations = buildMap {
            translationsJson.keys().forEach { language ->
                val value = translationsJson.optJSONObject(language) ?: return@forEach
                val name = value.optString("name").trim()
                val description = value.optString("description").trim()
                if (name.isNotEmpty() && description.isNotEmpty()) {
                    put(language.lowercase(Locale.ROOT), PromotionText(name, description))
                }
            }
        }
        return PreparedApp(packageName, iconFile, translations, videos)
    }

    private fun fetchJson(url: URL, displayName: String, maxBytes: Long): JSONObject {
        CutCoverLog.info("开始请求$displayName：$url")
        val temporary = File(rootDirectory, ".${displayName.hashCode()}.download")
        return try {
            download(url, temporary, maxBytes)
            readJsonFile(temporary, maxBytes, displayName).also {
                CutCoverLog.info("$displayName 请求成功且 JSON 格式有效")
            }
        } finally {
            runCatching { if (temporary.exists()) temporary.delete() }
        }
    }

    private fun saveSnapshot(configJson: JSONObject, i18nJson: JSONObject) {
        val snapshot = JSONObject()
            .put("config", configJson)
            .put("i18n", i18nJson)
            .toString()
            .toByteArray(Charsets.UTF_8)
        require(snapshot.size <= MAX_SNAPSHOT_BYTES) { "有效配置缓存超过大小限制" }
        val target = File(rootDirectory, SNAPSHOT_FILE_NAME)
        val temporary = File(rootDirectory, "$SNAPSHOT_FILE_NAME.download")
        try {
            temporary.outputStream().buffered().use { it.write(snapshot) }
            moveReplacing(temporary, target)
        } finally {
            runCatching { if (temporary.exists()) temporary.delete() }
        }
    }

    private fun readJsonFile(file: File, maxBytes: Long, displayName: String): JSONObject {
        require(file.isFile && file.length() in 1L..maxBytes) {
            "$displayName 文件不存在、为空或超过大小限制"
        }
        return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }
            .getOrElse { error -> throw IllegalArgumentException("$displayName JSON 格式错误", error) }
    }

    private fun ensureAsset(
        url: URL,
        target: File,
        displayName: String,
        maxBytes: Long,
        validator: (File) -> Unit,
    ): Boolean {
        val cacheValid = target.isFile && target.length() in 1L..maxBytes &&
            runCatching { validator(target) }.isSuccess
        if (cacheValid) {
            CutCoverLog.info("$displayName 已下载并校验通过，跳过")
            return false
        }
        CutCoverLog.info("$displayName 缓存不存在或无效，开始下载：$url")
        download(url, target, maxBytes, validator)
        CutCoverLog.info("$displayName 下载并校验完成，大小 ${target.length()} 字节")
        return true
    }

    private fun download(
        url: URL,
        target: File,
        maxBytes: Long,
        validator: (File) -> Unit = {},
    ) {
        require(target.parentFile?.let { it.exists() || it.mkdirs() } == true) { "无法创建下载目录" }
        val temporary = File(target.parentFile, "${target.name}.download")
        runCatching { if (temporary.exists()) temporary.delete() }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json, video/mp4, image/*, */*")
        }
        try {
            val responseCode = connection.responseCode
            require(responseCode in 200..299) { "服务器返回 HTTP $responseCode" }
            require(connection.url.protocol.equals("https", true)) { "服务器重定向到了非 HTTPS 地址" }
            val contentLength = connection.contentLengthLong
            require(contentLength <= 0L || contentLength <= maxBytes) {
                "服务器声明的文件大小超过限制"
            }
            connection.inputStream.buffered().use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    var total = 0L
                    var nextDiskSpaceCheck = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= maxBytes) { "下载内容超过大小限制" }
                        if (total >= nextDiskSpaceCheck) {
                            val usableSpace = temporary.parentFile?.usableSpace ?: Long.MAX_VALUE
                            require(usableSpace <= 0L || usableSpace >= MIN_REMAINING_DISK_BYTES) {
                                "设备剩余存储空间不足"
                            }
                            nextDiskSpaceCheck = total + DISK_SPACE_CHECK_INTERVAL_BYTES
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }
            require(temporary.length() > 0L) { "下载结果为空" }
            validator(temporary)
            moveReplacing(temporary, target)
        } finally {
            connection.disconnect()
            runCatching { if (temporary.exists()) temporary.delete() }
        }
    }

    private fun validateImage(file: File) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        require(options.outWidth in 1..MAX_IMAGE_EDGE && options.outHeight in 1..MAX_IMAGE_EDGE) {
            "图片格式无效或尺寸超过限制"
        }
        require(options.outWidth.toLong() * options.outHeight.toLong() <= MAX_IMAGE_PIXELS) {
            "图片像素数量超过限制"
        }
    }

    private fun validateVideo(file: File) {
        require(file.length() >= MIN_VIDEO_BYTES) { "视频文件过小" }
        val header = ByteArray(12)
        val readCount = file.inputStream().use { it.read(header) }
        require(readCount >= 8 && header.copyOfRange(4, 8).toString(Charsets.US_ASCII) == "ftyp") {
            "视频不是有效的 MP4 文件"
        }
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun parseHttpsUrl(value: String): URL {
        val uri = URI(value.trim())
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank()) {
            "配置地址只支持有效的 HTTPS 链接"
        }
        return uri.toURL()
    }

    private fun resolveHttpsUrl(baseUrl: URL, path: String): URL =
        parseHttpsUrl(URI(baseUrl.toString()).resolve(path.trim()).toString())

    private fun Throwable.safeMessage(): String = message?.take(300) ?: javaClass.simpleName

    private data class LoadedConfiguration(
        val configJson: JSONObject,
        val i18nJson: JSONObject,
        val result: RepositoryResult,
    )

    private companion object {
        const val ROOT_DIRECTORY = "cut_cover"
        const val APPS_DIRECTORY = "apps"
        const val VIDEOS_DIRECTORY = "videos"
        const val SNAPSHOT_FILE_NAME = "last_good_config.json"
        const val LEGACY_CONFIG_FILE_NAME = "config.json"
        const val LEGACY_I18N_FILE_NAME = "i18n.json"
        const val DEFAULT_I18N_FILE_NAME = "i18n.json"
        const val ICON_FILE_NAME = "icon"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val DOWNLOAD_BUFFER_BYTES = 16 * 1024
        const val MAX_APP_COUNT = 30
        const val MAX_VIDEO_COUNT_PER_APP = 100
        const val MAX_LANGUAGE_COUNT = 50
        const val MAX_SHOW_COUNT = 10_000
        const val DEFAULT_SHOW_INTERVAL = 5
        const val MAX_SHOW_INTERVAL = 10_000
        const val MAX_NAME_LENGTH = 100
        const val MAX_DESCRIPTION_LENGTH = 500
        const val MAX_PACKAGE_NAME_LENGTH = 255
        const val MAX_LANGUAGE_TAG_LENGTH = 35
        const val MAX_CONFIG_BYTES = 1L * 1024L * 1024L
        const val MAX_I18N_BYTES = 2L * 1024L * 1024L
        const val MAX_SNAPSHOT_BYTES = 4L * 1024L * 1024L
        const val MAX_ICON_BYTES = 5L * 1024L * 1024L
        const val MAX_VIDEO_BYTES = 500L * 1024L * 1024L
        const val MIN_VIDEO_BYTES = 1_024L
        const val MIN_REMAINING_DISK_BYTES = 25L * 1024L * 1024L
        const val DISK_SPACE_CHECK_INTERVAL_BYTES = 1L * 1024L * 1024L
        const val MAX_IMAGE_EDGE = 8_192
        const val MAX_IMAGE_PIXELS = 40_000_000L
        val PACKAGE_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    }
}
