package com.cut.cover

import android.util.Log

internal object CutCoverLog {
    private const val TAG = "CutCoverSDK"

    fun info(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    fun warning(message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable == null) Log.w(TAG, message) else Log.w(TAG, message, throwable)
        }
    }

    fun error(message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable == null) Log.e(TAG, message) else Log.e(TAG, message, throwable)
        }
    }
}
