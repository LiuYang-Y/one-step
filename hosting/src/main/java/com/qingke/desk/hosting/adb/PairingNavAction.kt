package com.qingke.desk.hosting.adb

enum class PairingNavIntent {
    CLICK_PAIR_WITH_CODE,
    CLICK_ALLOW_DIALOG,
    TOGGLE_WIRELESS_SWITCH,
    CLICK_WIRELESS_DEBUG_ITEM,
    SCROLL_FORWARD,
    NONE,
}

/**
 * 纯逻辑决策器：根据当前系统设置界面的文本集合，决定无障碍自动导航的下一步动作。
 */
object PairingNavAction {

    private val PAIR_BUTTON_KEYWORDS = listOf(
        "使用配对码配对设备",
        "Pair device with pairing code",
    )

    private val ALLOW_DIALOG_KEYWORDS = listOf(
        "允许在此网络",
        "通过此网络进行无线调试",
        "Allow wireless debugging",
    )

    private val ALLOW_BUTTON_KEYWORDS = listOf(
        "允许",
        "确定",
        "Allow",
        "OK",
    )

    private val WIRELESS_DEBUG_TITLES = listOf(
        "无线调试",
        "WLAN 调试",
        "Wireless debugging",
    )

    private val WIRELESS_DETAIL_MARKERS = listOf(
        "IP 地址",
        "已配对的设备",
        "开启无线调试",
        "IP address",
        "Paired devices",
    )

    private val DEV_OPTIONS_MARKERS = listOf(
        "开发者选项",
        "Developer options",
        "USB 调试",
        "USB debugging",
    )

    fun decide(texts: List<String>): PairingNavIntent {
        if (texts.isEmpty()) return PairingNavIntent.NONE
        val joined = texts.joinToString("\n")

        if (PAIR_BUTTON_KEYWORDS.any { joined.contains(it, ignoreCase = true) }) {
            return PairingNavIntent.CLICK_PAIR_WITH_CODE
        }

        if (ALLOW_DIALOG_KEYWORDS.any { joined.contains(it, ignoreCase = true) } &&
            ALLOW_BUTTON_KEYWORDS.any { kw -> texts.any { it.equals(kw, ignoreCase = true) } }
        ) {
            return PairingNavIntent.CLICK_ALLOW_DIALOG
        }

        val hasWirelessTitle = WIRELESS_DEBUG_TITLES.any { joined.contains(it, ignoreCase = true) }
        val inWirelessDetail = WIRELESS_DETAIL_MARKERS.any { joined.contains(it, ignoreCase = true) }
        if (hasWirelessTitle && inWirelessDetail) {
            return PairingNavIntent.TOGGLE_WIRELESS_SWITCH
        }

        if (hasWirelessTitle) {
            return PairingNavIntent.CLICK_WIRELESS_DEBUG_ITEM
        }

        if (DEV_OPTIONS_MARKERS.any { joined.contains(it, ignoreCase = true) }) {
            return PairingNavIntent.SCROLL_FORWARD
        }

        return PairingNavIntent.NONE
    }

    fun pairButtonKeywords(): List<String> = PAIR_BUTTON_KEYWORDS
    fun allowButtonKeywords(): List<String> = ALLOW_BUTTON_KEYWORDS
    fun wirelessDebugTitles(): List<String> = WIRELESS_DEBUG_TITLES
}
