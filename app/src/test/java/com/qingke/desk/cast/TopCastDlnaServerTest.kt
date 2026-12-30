package com.qingke.desk.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TopCastDlnaServerTest {

    @Test
    fun extractXmlTag_supportsNamespaceAndCdata() {
        val soap = """
            <u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
              <CurrentURI><![CDATA[http://192.168.1.10:8080/live/stream.m3u8?a=1&b=2]]></CurrentURI>
              <CurrentURIMetaData>&lt;DIDL-Lite&gt;&lt;dc:title&gt;测试视频 &amp;amp; 1080P&lt;/dc:title&gt;&lt;/DIDL-Lite&gt;</CurrentURIMetaData>
            </u:SetAVTransportURI>
        """.trimIndent()

        val uri = TopCastDlnaServer.unescapeXml(TopCastDlnaServer.extractXmlTag(soap, "CurrentURI")).trim()
        assertEquals("http://192.168.1.10:8080/live/stream.m3u8?a=1&b=2", uri)

        val meta = TopCastDlnaServer.unescapeXml(TopCastDlnaServer.extractXmlTag(soap, "CurrentURIMetaData")).trim()
        val title = TopCastDlnaServer.unescapeXml(TopCastDlnaServer.extractXmlTag(meta, "dc:title"))
        assertEquals("测试视频 & 1080P", title)
    }

    @Test
    fun parseAndFormatDlnaTime_roundTripAndEdgeCases() {
        assertEquals("00:00:00", TopCastDlnaServer.formatDlnaTime(0L))
        assertEquals("00:00:00", TopCastDlnaServer.formatDlnaTime(-500L))
        assertEquals("01:02:03", TopCastDlnaServer.formatDlnaTime((3600L + 120L + 3L) * 1000L))

        assertEquals(83_000L, TopCastDlnaServer.parseDlnaTimeMs("0:01:23"))
        assertEquals(83_000L, TopCastDlnaServer.parseDlnaTimeMs("00:01:23.456"))
        assertEquals(-1L, TopCastDlnaServer.parseDlnaTimeMs("invalid"))
        assertEquals(-1L, TopCastDlnaServer.parseDlnaTimeMs("-01:00:00"))
    }

    @Test
    fun parseGenaCallbackAndTimeout() {
        val cb = TopCastDlnaServer.parseGenaCallbackUrl("<http://192.168.31.88:51234/upnp/event?id=1>")
        assertNotNull(cb)
        assertEquals("192.168.31.88", cb!!.host)
        assertEquals(51234, cb.port)
        assertEquals("/upnp/event?id=1", cb.path)

        assertNull(TopCastDlnaServer.parseGenaCallbackUrl("<https://example.com/hook>"))
        assertNull(TopCastDlnaServer.parseGenaCallbackUrl(""))

        assertEquals(1800, TopCastDlnaServer.parseGenaTimeoutSeconds(null))
        assertEquals(600, TopCastDlnaServer.parseGenaTimeoutSeconds("Second-600"))
        assertEquals(60, TopCastDlnaServer.parseGenaTimeoutSeconds("Second-5"))
        assertEquals(7200, TopCastDlnaServer.parseGenaTimeoutSeconds("Second-99999"))
    }

    @Test
    fun buildAvTransportEventXml_containsEscapedLastChange() {
        val xml = TopCastDlnaServer.buildAvTransportEventXml(
            TopCastDlnaServer.PlaybackSnapshot(
                uri = "http://192.168.1.5/v.mp4?k=1&t=2",
                transportState = "PLAYING",
                durationMs = 95_000L,
                speed = 1.25f,
            ),
        )
        assertTrue(xml.contains("<LastChange>"))
        assertTrue(xml.contains("PLAYING"))
        assertTrue(xml.contains("00:01:35"))
        assertTrue(xml.contains("&amp;amp;t=2"))
    }

    @Test
    fun networkUtil_filtersAndPrioritizesInterfaces() {
        assertTrue(TopCastNetworkUtil.isExcludedInterfaceName("rmnet_data0"))
        assertTrue(TopCastNetworkUtil.isExcludedInterfaceName("tun0"))
        assertTrue(TopCastNetworkUtil.isExcludedInterfaceName("lo"))
        assertFalse(TopCastNetworkUtil.isExcludedInterfaceName("wlan0"))
        assertFalse(TopCastNetworkUtil.isExcludedInterfaceName("ap0"))

        assertTrue(TopCastNetworkUtil.interfacePriority("wlan0") < TopCastNetworkUtil.interfacePriority("ap0"))
        assertTrue(TopCastNetworkUtil.interfacePriority("ap0") < TopCastNetworkUtil.interfacePriority("eth0"))
        assertTrue(TopCastNetworkUtil.isLocalOrPrivateHost("127.0.0.1"))
        assertTrue(TopCastNetworkUtil.isLocalOrPrivateHost("192.168.1.2"))
        assertFalse(TopCastNetworkUtil.isLocalOrPrivateHost("8.8.8.8"))
    }

    @Test
    fun uiFormatters_workAsExpected() {
        assertEquals("00:05", formatShortTime(5_000L))
        assertEquals("1:02:03", formatShortTime((3600L + 120L + 3L) * 1000L))
        assertEquals("1.0x", formatSpeedLabel(1.0f))
        assertEquals("1.25x", formatSpeedLabel(1.25f))
        assertEquals("1.5x", formatSpeedLabel(1.5f))
        assertEquals("2.0x", formatSpeedLabel(2.0f))
    }
}
