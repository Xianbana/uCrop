package com.cut.cover

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.util.TimeZone

internal object RegionAccessPolicy {
    fun warnings(context: Context): List<String> = buildList {
        val vpnActive = runCatching { isVpnActive(context) }.getOrElse { error ->
            CutCoverLog.error("VPN 状态检测失败：${error.message}", error)
            add("VPN 状态检测失败")
            false
        }
        if (vpnActive) add("当前已连接 VPN")

        val timeZoneId = TimeZone.getDefault().id
        if (timeZoneId in MAINLAND_CHINA_TIME_ZONES) {
            add("当前时区位于中国大陆：$timeZoneId")
        }
    }

    private fun isVpnActive(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return false
        val activeNetwork = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private val MAINLAND_CHINA_TIME_ZONES = setOf(
        "Asia/Shanghai",
        "Asia/Urumqi",
        "Asia/Chongqing",
        "Asia/Chungking",
        "Asia/Harbin",
        "Asia/Kashgar",
        "PRC",
        "CTT",
    )
}
