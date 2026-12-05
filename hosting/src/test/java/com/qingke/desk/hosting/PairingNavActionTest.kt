package com.qingke.desk.hosting

import com.qingke.desk.hosting.adb.PairingNavAction
import com.qingke.desk.hosting.adb.PairingNavIntent
import org.junit.Assert.assertEquals
import org.junit.Test

class PairingNavActionTest {

    @Test
    fun scrollsDeveloperOptionsWhenWirelessDebugNotVisible() {
        val intent = PairingNavAction.decide(listOf("开发者选项", "USB 调试", "默认 USB 配置"))
        assertEquals(PairingNavIntent.SCROLL_FORWARD, intent)
    }

    @Test
    fun clicksWirelessDebugItemInDeveloperOptions() {
        val intent = PairingNavAction.decide(listOf("开发者选项", "USB 调试", "无线调试"))
        assertEquals(PairingNavIntent.CLICK_WIRELESS_DEBUG_ITEM, intent)
    }

    @Test
    fun togglesSwitchOnWirelessDebugDetailPage() {
        val intent = PairingNavAction.decide(listOf("无线调试", "IP 地址和端口", "已配对的设备"))
        assertEquals(PairingNavIntent.TOGGLE_WIRELESS_SWITCH, intent)
    }

    @Test
    fun clicksAllowOnConfirmationDialog() {
        val intent = PairingNavAction.decide(listOf("要允许在此网络上使用无线调试吗？", "取消", "允许"))
        assertEquals(PairingNavIntent.CLICK_ALLOW_DIALOG, intent)
    }

    @Test
    fun clicksPairWithCodeButton() {
        val intent = PairingNavAction.decide(listOf("无线调试", "使用配对码配对设备", "192.168.1.2:41234"))
        assertEquals(PairingNavIntent.CLICK_PAIR_WITH_CODE, intent)
    }

    @Test
    fun togglesSwitchOnWirelessDebugDetailWhenSwitchIsOff() {
        val intent = PairingNavAction.decide(listOf("无线调试"))
        assertEquals(PairingNavIntent.TOGGLE_WIRELESS_SWITCH, intent)
    }
}
