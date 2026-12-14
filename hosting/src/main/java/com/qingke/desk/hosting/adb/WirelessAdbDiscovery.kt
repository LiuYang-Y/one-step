package com.qingke.desk.hosting.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import com.qingke.desk.hosting.HostLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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

    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(NsdManager::class.java)
    private val wifiManager = appContext.getSystemService(WifiManager::class.java)
    private val _ports = MutableStateFlow(WirelessDebugPorts())
    val ports: StateFlow<WirelessDebugPorts> = _ports.asStateFlow()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var pairingListener: NsdManager.DiscoveryListener? = null
    private var connectListener: NsdManager.DiscoveryListener? = null

    private var activePairingServiceName: String? = null
    private var activeConnectServiceName: String? = null

    private data class PendingResolve(
        val serviceInfo: NsdServiceInfo,
        val isPairing: Boolean,
        val generation: Long,
        val attempt: Int = 0,
    )

    private val resolveQueue = ArrayDeque<PendingResolve>()
    private var isResolving = false
    private val sessionGeneration = AtomicLong(0L)
    @Volatile
    private var closed = false
    private var retryExecutorInstance: ScheduledExecutorService? = null
    private var infoCallbackExecutorInstance: ExecutorService? = null
    private val activeInfoCallbacks = LinkedHashMap<String, NsdManager.ServiceInfoCallback>()

    private fun ensureRetryExecutor(): ScheduledExecutorService? {
        if (closed) return null
        return retryExecutorInstance ?: Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "adb-nsd-retry").apply { isDaemon = true }
        }.also { retryExecutorInstance = it }
    }

    private fun ensureInfoCallbackExecutor(): ExecutorService? {
        if (closed) return null
        return infoCallbackExecutorInstance ?: Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "adb-nsd-info").apply { isDaemon = true }
        }.also { infoCallbackExecutorInstance = it }
    }

    @Synchronized
    fun start() {
        if (closed || Build.VERSION.SDK_INT < Build.VERSION_CODES.R || nsdManager == null) return
        if (pairingListener != null || connectListener != null) return

        val gen = sessionGeneration.incrementAndGet()
        acquireMulticastLock()
        _ports.value = WirelessDebugPorts(isDiscovering = true)

        val pListener = createDiscoveryListener(isPairing = true, generation = gen)
        val cListener = createDiscoveryListener(isPairing = false, generation = gen)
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

        if (pairingListener == null && connectListener == null) {
            releaseMulticastLock()
            _ports.update { it.copy(isDiscovering = false) }
        }
    }

    @Synchronized
    fun stop() {
        sessionGeneration.incrementAndGet()
        val manager = nsdManager
        if (manager != null) {
            pairingListener?.let { listener ->
                runCatching { manager.stopServiceDiscovery(listener) }
            }
            connectListener?.let { listener ->
                runCatching { manager.stopServiceDiscovery(listener) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                unregisterAllServiceInfoCallbacks(manager)
            }
        }
        pairingListener = null
        connectListener = null
        activePairingServiceName = null
        activeConnectServiceName = null
        resolveQueue.clear()
        isResolving = false
        releaseMulticastLock()
        _ports.update { it.copy(isDiscovering = false) }
    }

    @Synchronized
    fun restart() {
        if (closed) return
        stop()
        start()
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        stop()
        runCatching { retryExecutorInstance?.shutdownNow() }
        retryExecutorInstance = null
        runCatching { infoCallbackExecutorInstance?.shutdownNow() }
        infoCallbackExecutorInstance = null
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        runCatching {
            val lock = wifiManager?.createMulticastLock("OneStepAdbMdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = lock
        }.onFailure {
            HostLog.w("acquireMulticastLock failed: ${it.message}")
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            multicastLock?.let { if (it.isHeld) it.release() }
        }
        multicastLock = null
    }

    private fun createDiscoveryListener(isPairing: Boolean, generation: Long): NsdManager.DiscoveryListener {
        return object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (sessionGeneration.get() != generation) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    registerServiceInfoCallbackCompat(serviceInfo, isPairing, generation)
                } else {
                    enqueueLegacyResolve(PendingResolve(serviceInfo, isPairing, generation))
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val lostName = serviceInfo.serviceName
                synchronized(this@WirelessAdbDiscovery) {
                    if (sessionGeneration.get() != generation) return
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val key = serviceKey(isPairing, lostName)
                        activeInfoCallbacks.remove(key)?.let { cb ->
                            nsdManager?.let { mgr ->
                                runCatching { mgr.unregisterServiceInfoCallback(cb) }
                            }
                        }
                    }
                    val activeName = if (isPairing) activePairingServiceName else activeConnectServiceName
                    if (activeName != null && !lostName.isNullOrBlank() && activeName != lostName) {
                        return
                    }
                    if (isPairing) {
                        activePairingServiceName = null
                    } else {
                        activeConnectServiceName = null
                    }
                    _ports.update { cur ->
                        if (isPairing) cur.copy(pairingPort = null, pairingHost = null)
                        else cur.copy(connectPort = null, connectHost = null)
                    }
                }
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                HostLog.w("NSD start failed($serviceType): code=$errorCode")
                synchronized(this@WirelessAdbDiscovery) {
                    if (sessionGeneration.get() != generation) return
                    if (isPairing) {
                        pairingListener = null
                    } else {
                        connectListener = null
                    }
                    if (pairingListener == null && connectListener == null) {
                        releaseMulticastLock()
                        _ports.update { it.copy(isDiscovering = false) }
                    }
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerServiceInfoCallbackCompat(
        serviceInfo: NsdServiceInfo,
        isPairing: Boolean,
        generation: Long,
    ) {
        val manager = nsdManager ?: return
        val key = serviceKey(isPairing, serviceInfo.serviceName)
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                HostLog.w("NSD registerServiceInfoCallback failed: code=$errorCode")
                synchronized(this@WirelessAdbDiscovery) {
                    if (activeInfoCallbacks[key] === this) {
                        activeInfoCallbacks.remove(key)
                    }
                }
            }

            override fun onServiceUpdated(info: NsdServiceInfo) {
                if (sessionGeneration.get() != generation) return
                @Suppress("DEPRECATION")
                val candidates = info.hostAddresses.ifEmpty { listOfNotNull(info.host) }
                handleResolvedService(info.serviceName, candidates, info.port, isPairing, generation)
            }

            override fun onServiceLost() {
                synchronized(this@WirelessAdbDiscovery) {
                    if (sessionGeneration.get() != generation) return
                    val activeName = if (isPairing) activePairingServiceName else activeConnectServiceName
                    if (activeName == null || activeName == serviceInfo.serviceName) {
                        if (isPairing) activePairingServiceName = null else activeConnectServiceName = null
                        _ports.update { cur ->
                            if (isPairing) cur.copy(pairingPort = null, pairingHost = null)
                            else cur.copy(connectPort = null, connectHost = null)
                        }
                    }
                }
            }

            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        val executor = synchronized(this) {
            if (closed || sessionGeneration.get() != generation || (pairingListener == null && connectListener == null)) {
                return
            }
            activeInfoCallbacks.remove(key)?.let { oldCb ->
                runCatching { manager.unregisterServiceInfoCallback(oldCb) }
            }
            val exec = ensureInfoCallbackExecutor() ?: return
            activeInfoCallbacks[key] = callback
            exec
        }
        runCatching {
            manager.registerServiceInfoCallback(serviceInfo, executor, callback)
        }.onFailure {
            synchronized(this) {
                if (activeInfoCallbacks[key] === callback) {
                    activeInfoCallbacks.remove(key)
                }
            }
            HostLog.w("NSD registerServiceInfoCallback threw: ${it.message}")
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterAllServiceInfoCallbacks(manager: NsdManager) {
        val callbacks = activeInfoCallbacks.values.toList()
        activeInfoCallbacks.clear()
        for (cb in callbacks) {
            runCatching { manager.unregisterServiceInfoCallback(cb) }
        }
    }

    @Synchronized
    private fun enqueueLegacyResolve(task: PendingResolve) {
        if (closed || sessionGeneration.get() != task.generation || (pairingListener == null && connectListener == null)) {
            return
        }
        resolveQueue.addLast(task)
        if (!isResolving) {
            drainLegacyResolveQueue()
        }
    }

    @Suppress("DEPRECATION")
    @Synchronized
    private fun drainLegacyResolveQueue() {
        if (closed) {
            resolveQueue.clear()
            isResolving = false
            return
        }
        val manager = nsdManager ?: run {
            resolveQueue.clear()
            isResolving = false
            return
        }
        var next = resolveQueue.removeFirstOrNull()
        while (next != null && next.generation != sessionGeneration.get()) {
            next = resolveQueue.removeFirstOrNull()
        }
        if (next == null) {
            isResolving = false
            return
        }
        isResolving = true
        val currentTask = next
        runCatching {
            manager.resolveService(
                currentTask.serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        synchronized(this@WirelessAdbDiscovery) {
                            if (!closed &&
                                currentTask.generation == sessionGeneration.get() &&
                                currentTask.attempt < MAX_RESOLVE_RETRIES
                            ) {
                                runCatching {
                                    ensureRetryExecutor()?.schedule(
                                        { enqueueLegacyResolve(currentTask.copy(attempt = currentTask.attempt + 1)) },
                                        RESOLVE_RETRY_DELAY_MS,
                                        TimeUnit.MILLISECONDS,
                                    )
                                }
                            }
                            isResolving = false
                            drainLegacyResolveQueue()
                        }
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        handleResolvedService(
                            serviceName = info.serviceName,
                            candidates = listOfNotNull(info.host),
                            port = info.port,
                            isPairing = currentTask.isPairing,
                            generation = currentTask.generation,
                        )
                        synchronized(this@WirelessAdbDiscovery) {
                            isResolving = false
                            drainLegacyResolveQueue()
                        }
                    }
                },
            )
        }.onFailure {
            isResolving = false
            drainLegacyResolveQueue()
        }
    }

    private fun handleResolvedService(
        serviceName: String?,
        candidates: List<InetAddress>,
        port: Int,
        isPairing: Boolean,
        generation: Long,
    ) {
        if (port <= 0 || sessionGeneration.get() != generation) return
        val localHost = selectLocalHostAddress(candidates)
        if (localHost == null) {
            HostLog.w("NSD ignored non-local host: ${candidates.mapNotNull { it.hostAddress }}:$port")
            return
        }
        synchronized(this) {
            if (closed || sessionGeneration.get() != generation) return
            if (isPairing) {
                activePairingServiceName = serviceName
            } else {
                activeConnectServiceName = serviceName
            }
            _ports.update { cur ->
                if (isPairing) {
                    cur.copy(pairingHost = localHost, pairingPort = port)
                } else {
                    cur.copy(connectHost = localHost, connectPort = port)
                }
            }
        }
    }

    private fun serviceKey(isPairing: Boolean, serviceName: String?): String =
        "${if (isPairing) "P" else "C"}:${serviceName.orEmpty()}"

    companion object {
        private const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp"
        private const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp"
        private const val MAX_RESOLVE_RETRIES = 3
        private const val RESOLVE_RETRY_DELAY_MS = 250L
    }
}

internal fun normalizeIpString(raw: String): String =
    raw.substringBefore('%').trim().lowercase(Locale.ROOT)

internal fun isLocalHostAddress(
    candidate: InetAddress?,
    localAddresses: Set<String> = collectLocalInterfaceAddresses(),
): Boolean {
    if (candidate == null) return false
    if (candidate.isLoopbackAddress) return true
    val raw = candidate.hostAddress?.let(::normalizeIpString) ?: return false
    val normalizedSet = HashSet<String>(localAddresses.size)
    for (local in localAddresses) {
        val norm = normalizeIpString(local)
        if (norm == raw) return true
        normalizedSet.add(norm)
    }
    if (!raw.contains(':')) return false
    val candidateBytes = candidate.address
    return normalizedSet.any { norm ->
        norm.contains(':') && runCatching {
            InetAddress.getByName(norm).address.contentEquals(candidateBytes)
        }.getOrDefault(false)
    }
}

internal fun selectLocalHostAddress(
    candidates: List<InetAddress>,
    localAddresses: Set<String> = collectLocalInterfaceAddresses(),
): String? {
    val localOnly = candidates.filter { isLocalHostAddress(it, localAddresses) }
    if (localOnly.isEmpty()) return null
    val chosen = localOnly.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        ?: localOnly.firstOrNull { it is Inet4Address }
        ?: localOnly.first()
    return chosen.hostAddress?.substringBefore('%') ?: "127.0.0.1"
}

private fun collectLocalInterfaceAddresses(): Set<String> {
    return runCatching {
        val out = HashSet<String>()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptySet()
        while (interfaces.hasMoreElements()) {
            val nif = interfaces.nextElement()
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                addrs.nextElement().hostAddress?.let { out.add(normalizeIpString(it)) }
            }
        }
        out
    }.getOrDefault(emptySet())
}
