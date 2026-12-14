package com.cut.cover

import android.content.Context
import java.time.LocalDate
import kotlin.random.Random

internal data class DisplayGateResult(
    val shouldDisplay: Boolean,
    val remainingCalls: Int,
)

internal data class DisplayRecordResult(
    val displayCount: Int,
    val nextInterval: Int,
)

internal class DailyDisplayTracker(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun displayCount(): Int {
        ensureCurrentDay()
        return preferences.getInt(KEY_DISPLAY_COUNT, 0)
    }

    fun appIndex(): Int {
        ensureCurrentDay()
        return preferences.getInt(KEY_APP_INDEX, 0)
    }

    fun videoIndex(packageName: String): Int {
        ensureCurrentDay()
        return preferences.getInt(videoIndexKey(packageName), 0)
    }

    fun consumeDisplayGate(averageInterval: Int): DisplayGateResult {
        ensureCurrentDay()
        val safeAverage = averageInterval.coerceAtLeast(1)
        if (safeAverage == 1) return DisplayGateResult(true, 0)

        val storedAverage = preferences.getInt(KEY_SHOW_INTERVAL_AVERAGE, 0)
        var remainingCalls = preferences.getInt(KEY_SHOW_INTERVAL_REMAINING, 0)
        if (storedAverage != safeAverage || remainingCalls !in 1..MAX_STORED_INTERVAL) {
            remainingCalls = randomInterval(safeAverage)
        }
        if (remainingCalls <= 1) {
            preferences.edit()
                .putInt(KEY_SHOW_INTERVAL_AVERAGE, safeAverage)
                .putInt(KEY_SHOW_INTERVAL_REMAINING, 1)
                .apply()
            return DisplayGateResult(true, 0)
        }

        val nextRemainingCalls = remainingCalls - 1
        preferences.edit()
            .putInt(KEY_SHOW_INTERVAL_AVERAGE, safeAverage)
            .putInt(KEY_SHOW_INTERVAL_REMAINING, nextRemainingCalls)
            .apply()
        return DisplayGateResult(false, nextRemainingCalls)
    }

    fun recordSuccess(
        nextAppIndex: Int,
        packageName: String,
        nextVideoIndex: Int,
        averageInterval: Int,
    ): DisplayRecordResult {
        ensureCurrentDay()
        val newCount = (preferences.getInt(KEY_DISPLAY_COUNT, 0).toLong() + 1L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
        val nextInterval = randomInterval(averageInterval.coerceAtLeast(1))
        preferences.edit()
            .putInt(KEY_DISPLAY_COUNT, newCount)
            .putInt(KEY_APP_INDEX, nextAppIndex)
            .putInt(videoIndexKey(packageName), nextVideoIndex)
            .putInt(KEY_SHOW_INTERVAL_AVERAGE, averageInterval.coerceAtLeast(1))
            .putInt(KEY_SHOW_INTERVAL_REMAINING, nextInterval)
            .apply()
        return DisplayRecordResult(newCount, nextInterval)
    }

    private fun ensureCurrentDay() {
        val today = LocalDate.now().toString()
        if (preferences.getString(KEY_DATE, null) == today) return
        preferences.edit()
            .clear()
            .putString(KEY_DATE, today)
            .apply()
        CutCoverLog.info("检测到日期变化，展示次数和轮播位置已重置：$today")
    }

    private fun videoIndexKey(packageName: String): String = "video_index:$packageName"

    private fun randomInterval(averageInterval: Int): Int {
        if (averageInterval <= 2) return averageInterval.coerceAtLeast(1)
        val spread = (averageInterval * INTERVAL_SPREAD_PERCENT / 100).coerceAtLeast(1)
        val minimum = (averageInterval - spread).coerceAtLeast(2)
        val maximum = (averageInterval + spread).coerceAtMost(MAX_STORED_INTERVAL)
        return Random.nextInt(minimum, maximum + 1)
    }

    private companion object {
        const val PREFERENCES_NAME = "cut_cover_daily_display"
        const val KEY_DATE = "date"
        const val KEY_DISPLAY_COUNT = "display_count"
        const val KEY_APP_INDEX = "app_index"
        const val KEY_SHOW_INTERVAL_AVERAGE = "show_interval_average"
        const val KEY_SHOW_INTERVAL_REMAINING = "show_interval_remaining"
        const val INTERVAL_SPREAD_PERCENT = 40
        const val MAX_STORED_INTERVAL = 20_000
    }
}
