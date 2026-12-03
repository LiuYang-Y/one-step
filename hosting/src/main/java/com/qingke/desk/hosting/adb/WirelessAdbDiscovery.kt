package com.qingke.desk.hosting.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.qingke.desk.hosting.HostLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address

data class WirelessDebugPorts(
    val pairingHost: String? = null,
    val pairingPort: Int? = null,
    val connectHost: String? = null,
    val connectPort: Int? = null,
    val isDiscovering: Boolean = false,
)

/**
 * 通过系统 [NsdManager] 监听 Android 11+ 无线调试的 mDNS 服务端口：
 * - `_adb-tls-pairing._tcp`（配对端口）
 * - `_adb-tls-connect._tcp`（连接端口）
 */
internal class WirelessAdbDiscovery(context: Context) {

    private val nsdManager = context.applicationContext.getSystemService(NsdManager::class.java)
    private val _ports = MutableStateFlow(WirelessDebugPorts())
    val ports: StateFlow<WirelessDebugPorts> = _ports.asStateFlow()

    private var pairingListener: NsdManager.DiscoveryListener? = null
    private var connectListener: NsdManager.DiscoveryListener? = null

    @Synchronized
    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || nsdManager == null) return
        if (pairingListener != null || connectListener != null) return

        _ports.value = WirelessDebugPorts(isDiscovering = true)

        val pListener = createDiscoveryListener(isPairing = true)
        val cListener = createDiscoveryListener(isPairing = false)
        pairingListener = pListener
        connectListener = cListener

        runCatching {
            nsdManager.discoverServices(SERVICE_TYPE_PAIRING, NsdManager.PROTOCOL_DNS_SD, pListener)
        }.onFailure {
            HostLog.w("NSD start pairing discovery failed: ${it.message}")
            pairingListener = null
        }

        runCatching {
            nsdManager.discoverServices(SERVICE_TYPE_CONNECT, NsdManager.PROTOCOL_DNS_SD, cListener)
        }.onFailure {
            HostLog.w("NSD start connect discovery failed: ${it.message}")
            connectListener = null
        }
    }

    @Synchronized
    fun stop() {
        val manager = nsdManager ?: return
        pairingListener?.let { listener ->
            runCatching { manager.stopServiceDiscovery(listener) }
        }
        connectListener?.let { listener ->
            runCatching { manager.stopServiceDiscovery(listener) }
        }
        pairingListener = null
        connectListener = null
        _ports.update { it.copy(isDiscovering = false) }
    }

    private fun createDiscoveryListener(isPairing: Boolean): NsdManager.DiscoveryListener {
        return object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                resolveService(serviceInfo, isPairing)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                _ports.update { cur ->
                    if (isPairing) cur.copy(pairingPort = null, pairingHost = null)
                    else cur.copy(connectPort = null, connectHost = null)
                }
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                HostLog.w("NSD start failed($serviceType): code=$errorCode")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveService(serviceInfo: NsdServiceInfo, isPairing: Boolean) {
        val manager = nsdManager ?: return
        runCatching {
            manager.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host?.takeIf { it is Inet4Address }?.hostAddress
                            ?: info.host?.hostAddress
                            ?: "127.0.0.1"
                        val port = info.port
                        if (port <= 0) return
                        _ports.update { cur ->
                            if (isPairing) {
                                cur.copy(pairingHost = host, pairingPort = port)
                            } else {
                                cur.copy(connectHost = host, connectPort = port)
                            }
                        }
                    }
                },
            )
        }
    }

    companion object {
        private const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp"
        private const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp"
    }
}
