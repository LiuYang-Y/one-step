package com.qingke.desk.hosting

import com.qingke.desk.hosting.adb.PairingCodeExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PairingCodeExtractorTest {

    @Test
    fun extractsChinesePairingDialogCodeAndPort() {
        val result = PairingCodeExtractor.extract(
            listOf(
                "使用配对码配对设备",
                "WLAN 配对码",
                "482910",
                "IP 地址和端口",
                "192.168.1.25:37891",
            ),
        )
        assertNotNull(result)
        assertEquals("482910", result!!.code)
        assertEquals(37891, result.port)
    }

    @Test
    fun extractsEnglishPairingDialogCodeAndPort() {
        val result = PairingCodeExtractor.extract(
            listOf(
                "Pair with device",
                "Wi-Fi pairing code",
                "123 456",
                "IP address & Port",
                "10.0.0.8:41234",
            ),
        )
        assertNotNull(result)
        assertEquals("123456", result!!.code)
        assertEquals(41234, result.port)
    }

    @Test
    fun ignoresUnrelatedSettingsScreens() {
        val result = PairingCodeExtractor.extract(
            listOf(
                "版本号",
                "123456",
                "192.168.1.1:8080",
            ),
        )
        assertNull(result)
    }

    @Test
    fun extractsIpv6AndHyphenatedCode() {
        val result = PairingCodeExtractor.extract(
            listOf(
                "与设备配对",
                "WLAN 配对码",
                "482-910",
                "[fe80::1%wlan0]:41235",
            ),
        )
        assertNotNull(result)
        assertEquals("482910", result!!.code)
        assertEquals(41235, result.port)
        assertEquals("fe80::1", result.host)
    }
}
