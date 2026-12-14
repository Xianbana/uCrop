package com.cut.cover

import java.io.File
import java.util.Locale

enum class PromotionLayout {
    PORTRAIT,
    LANDSCAPE,
}

data class InitializationResult(
    val isSuccess: Boolean,
    val message: String,
    val videoCount: Int = 0,
    val downloadedVideoCount: Int = 0,
)

internal data class PromotionText(
    val name: String,
    val description: String,
)

internal data class PreparedVideo(
    val number: Int,
    val file: File,
) {
    val layout: PromotionLayout
        get() = if (number % 2 == 1) {
            PromotionLayout.PORTRAIT
        } else {
            PromotionLayout.LANDSCAPE
        }
}

internal class PreparedApp(
    val packageName: String,
    val iconFile: File?,
    val translations: Map<String, PromotionText>,
    val videos: List<PreparedVideo>,
) {
    fun textFor(languageTag: String): Pair<String, PromotionText>? {
        val language = normalizeLanguage(languageTag)
        val text = translations[language]
            ?: translations[DEFAULT_LANGUAGE]
            ?: translations.values.firstOrNull()
            ?: return null
        return language.takeIf(translations::containsKey)?.let { it to text }
            ?: DEFAULT_LANGUAGE.takeIf(translations::containsKey)?.let { it to text }
            ?: translations.entries.first().let { it.key to it.value }
    }

    private fun normalizeLanguage(languageTag: String): String = languageTag
        .take(MAX_LANGUAGE_TAG_LENGTH)
        .replace('_', '-')
        .substringBefore('-')
        .lowercase(Locale.ROOT)

    private companion object {
        const val DEFAULT_LANGUAGE = "en"
        const val MAX_LANGUAGE_TAG_LENGTH = 35
    }
}

internal data class PromotionRuntime(
    val showCount: Int,
    val averageShowInterval: Int,
    val apps: List<PreparedApp>,
)

internal data class RepositoryResult(
    val runtime: PromotionRuntime,
    val videoCount: Int,
    val downloadedVideoCount: Int,
)
