package com.qingke.desk.hosting

import com.qingke.desk.hosting.adb.isLocalHostAddress
import com.qingke.desk.hosting.adb.selectLocalHostAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class WirelessAdbDiscoveryTest {

    @Test
    fun acceptsLoopbackAndLocalInterfaceAddresses() {
        val localSet = setOf("192.168.1.42", "10.0.0.5")
        assertTrue(isLocalHostAddress(InetAddress.getByName("127.0.0.1"), localSet))
        assertTrue(isLocalHostAddress(InetAddress.getByName("192.168.1.42"), localSet))
    }

    @Test
    fun rejectsRemoteLanDevicesAndNull() {
        val localSet = setOf("192.168.1.42")
        assertFalse(isLocalHostAddress(InetAddress.getByName("192.168.1.99"), localSet))
        assertFalse(isLocalHostAddress(null, localSet))
    }

    @Test
    fun prefersLocalIpv4OverIpv6AndRemote() {
        val localSet = setOf("192.168.1.42", "fe80::1")
        val selected = selectLocalHostAddress(
            listOf(
                InetAddress.getByName("192.168.1.99"),
                InetAddress.getByName("fe80::1"),
                InetAddress.getByName("192.168.1.42"),
            ),
            localSet,
        )
        assertEquals("192.168.1.42", selected)
        assertNull(selectLocalHostAddress(listOf(InetAddress.getByName("192.168.1.99")), localSet))
    }
}
