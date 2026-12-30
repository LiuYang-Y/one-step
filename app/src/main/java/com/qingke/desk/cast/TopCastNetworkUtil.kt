package com.qingke.desk.cast

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections

/**
 * 枚举本机适合 DLNA 局域网/同机投屏通信的 IPv4 接口（优先 Wi-Fi / 热点 / 以太网，跳过蜂窝与隧道接口）。
 */
internal object TopCastNetworkUtil {

    data class LanInterface(
        val interfaceName: String,
        val localIp: String,
        val broadcastAddress: InetAddress?,
    )

    fun listLanInterfaces(): List<LanInterface> {
        val result = mutableListOf<LanInterface>()
        runCatching {
            val ifaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase()
                if (isExcludedInterfaceName(name)) continue
                for (ifAddr in iface.interfaceAddresses) {
                    val addr = ifAddr.address as? Inet4Address ?: continue
                    if (addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val ip = addr.hostAddress ?: continue
                    result.add(LanInterface(name, ip, ifAddr.broadcast))
                }
            }
        }
        return result.sortedBy { interfacePriority(it.interfaceName) }
    }

    fun primaryLanIp(): String? = listLanInterfaces().firstOrNull()?.localIp

    internal fun isExcludedInterfaceName(lowerName: String): Boolean =
        lowerName.startsWith("rmnet") ||
            lowerName.startsWith("ccmni") ||
            lowerName.startsWith("tun") ||
            lowerName.startsWith("ppp") ||
            lowerName.startsWith("dummy") ||
            lowerName.startsWith("lo")

    internal fun interfacePriority(lowerName: String): Int = when {
        lowerName.startsWith("wlan") || lowerName.startsWith("swlan") -> 0
        lowerName.startsWith("ap") || lowerName.startsWith("softap") -> 1
        lowerName.startsWith("eth") -> 2
        else -> 3
    }

    internal fun isLocalOrPrivateHost(host: String): Boolean {
        if (host.isBlank()) return false
        return runCatching {
            val addr = InetAddress.getByName(host)
            addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
        }.getOrDefault(false)
    }
}
