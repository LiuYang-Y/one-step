package com.qingke.desk.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.StandardSocketOptions
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 纯 Kotlin UPnP AV MediaRenderer:1 (DLNA DMR) 服务端（面向 One Step 顶屏同机及局域网投屏优化）。
 *
 * 相比基础 DMR 的加固项：
 * 1. SSDP 组播显式开启本机回环（IP_MULTICAST_LOOP = true），确保同机主屏 App 可发现本机顶屏；
 * 2. 端口 19748 冲突时自动回退系统空闲端口（避免与 DeskTerminal 19738 等本地服务冲突）；
 * 3. 实现完整的 GENA 事件订阅（SUBSCRIBE / 续订 / UNSUBSCRIBE）与异步 LastChange NOTIFY 回调，
 *    改善爱奇艺/优酷/腾讯/B站等严格 UPnP 客户端连接保持与状态同步；
 * 4. 补全 CDATA 剥离、DASH/FLV/MKV/HLS 协议声明与可观测错误回调。
 */
internal class TopCastDlnaServer(
    context: Context,
    private val scope: CoroutineScope,
    private val delegate: Delegate,
) {
    interface Delegate {
        fun onSetUri(uri: String, title: String, metadata: String)
        fun onPlay(speed: Float)
        fun onPause()
        fun onStop()
        fun onSeek(positionMs: Long)
        fun onSetVolume(volumePercent: Int)
        fun onSetMute(mute: Boolean)
        fun getSnapshot(): PlaybackSnapshot
        fun onServerStatusChanged(localIp: String?, httpPort: Int, warning: String?) = Unit
    }

    data class PlaybackSnapshot(
        val uri: String = "",
        val metadata: String = "",
        val transportState: String = "STOPPED", // STOPPED, PLAYING, PAUSED_PLAYBACK, TRANSITIONING
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val volumePercent: Int = 60,
        val muted: Boolean = false,
        val speed: Float = 1f,
    )

    private data class GenaSubscription(
        val sid: String,
        val servicePath: String,
        val callbackHost: String,
        val callbackPort: Int,
        val callbackPath: String,
        @Volatile var expiresAtMs: Long,
        val seq: AtomicLong = AtomicLong(0L),
        @Volatile var consecutiveFailures: Int = 0,
    )

    private val appContext = context.applicationContext
    val friendlyName: String = buildFriendlyName(Build.MODEL)
    private val udn: String = "uuid:" + UUID.nameUUIDFromBytes(
        "OneStep-TopCast-DLNA-${Build.MODEL}-${Build.DEVICE}".toByteArray(Charsets.UTF_8),
    ).toString()

    private val subscriptions = ConcurrentHashMap<String, GenaSubscription>()

    private var httpJob: Job? = null
    private var ssdpJob: Job? = null
    private var notifyJob: Job? = null

    @Volatile
    private var httpServer: ServerSocket? = null

    @Volatile
    private var boundHttpPort: Int = PREFERRED_HTTP_PORT

    @Volatile
    private var ssdpSocket: MulticastSocket? = null

    @Volatile
    private var running: Boolean = false

    fun start() {
        if (running) return
        running = true
        subscriptions.clear()
        startHttpServer()
        startSsdpResponder()
        startPeriodicNotify()
    }

    fun stop() {
        if (!running) return
        running = false
        val activeSock = ssdpSocket
        val activePort = boundHttpPort
        scope.launch(Dispatchers.IO) {
            sendSsdpAliveOrByebye(alive = false, socketOverride = activeSock, portOverride = activePort)
            runCatching { activeSock?.close() }
        }
        notifyJob?.cancel()
        notifyJob = null
        ssdpJob?.cancel()
        ssdpJob = null
        httpJob?.cancel()
        httpJob = null
        ssdpSocket = null
        runCatching { httpServer?.close() }
        httpServer = null
        subscriptions.clear()
    }

    fun refreshNetworkAndAnnounce() {
        if (!running) return
        scope.launch(Dispatchers.IO) {
            val ip = TopCastNetworkUtil.primaryLanIp()
            delegate.onServerStatusChanged(
                localIp = ip,
                httpPort = boundHttpPort,
                warning = if (ip == null) "未连接 Wi-Fi（大多数视频 App 需连 Wi-Fi 才能搜索投屏）" else null,
            )
            if (ip != null) {
                sendSsdpAliveOrByebye(alive = true)
            }
        }
    }

    fun notifyPlaybackStateChanged(snapshot: PlaybackSnapshot = delegate.getSnapshot()) {
        if (!running || subscriptions.isEmpty()) return
        val now = System.currentTimeMillis()
        val avSubs = subscriptions.values.filter { sub ->
            if (now > sub.expiresAtMs) {
                subscriptions.remove(sub.sid)
                false
            } else {
                sub.servicePath.contains("avtransport", ignoreCase = true)
            }
        }
        if (avSubs.isEmpty()) return
        val body = buildAvTransportEventXml(snapshot)
        scope.launch(Dispatchers.IO) {
            for (sub in avSubs) {
                pushGenaNotify(sub, body)
            }
        }
    }

    // ================================================================ 1. SSDP 发现（239.255.255.250:1900）

    private fun startSsdpResponder() {
        ssdpJob = scope.launch(Dispatchers.IO) {
            val wifi = appContext.getSystemService(WifiManager::class.java)
            val mLock = runCatching {
                wifi?.createMulticastLock("onestep-topcast-ssdp")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()

            var socket: MulticastSocket? = null
            try {
                val group = InetAddress.getByName(SSDP_ADDR)
                socket = MulticastSocket(null).apply {
                    reuseAddress = true
                    soTimeout = 1_500
                    enableMulticastLoopback(this)
                    bind(InetSocketAddress(SSDP_PORT))
                }
                val joined = joinAllCastInterfaces(socket, group)
                if (!joined) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        socket.joinGroup(group)
                    }
                }
                ssdpSocket = socket
                val ip = TopCastNetworkUtil.primaryLanIp()
                delegate.onServerStatusChanged(
                    localIp = ip,
                    httpPort = boundHttpPort,
                    warning = if (ip == null) "未连接 Wi-Fi（大多数视频 App 需连 Wi-Fi 才能搜索投屏）" else null,
                )
                Log.i(TAG, "DLNA SSDP listening on $SSDP_ADDR:$SSDP_PORT ($friendlyName, ip=$ip, httpPort=$boundHttpPort)")

                val buf = ByteArray(2048)
                val packet = DatagramPacket(buf, buf.size)
                while (isActive && running) {
                    try {
                        packet.length = buf.size
                        socket.receive(packet)
                        val msg = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                        if (msg.startsWith("M-SEARCH", ignoreCase = true)) {
                            handleMSearch(socket, msg, packet.address, packet.port)
                        }
                    } catch (_: SocketTimeoutException) {
                        // 周期检查存活
                    } catch (t: Throwable) {
                        if (isActive && running) {
                            Log.w(TAG, "SSDP receive error: ${t.javaClass.simpleName}")
                            delay(300L)
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "SSDP responder failed: ${t.javaClass.simpleName}: ${t.message}")
                delegate.onServerStatusChanged(
                    localIp = TopCastNetworkUtil.primaryLanIp(),
                    httpPort = boundHttpPort,
                    warning = "SSDP 1900 端口监听失败（${t.javaClass.simpleName}），可能被其他投屏软件独占",
                )
            } finally {
                runCatching { socket?.close() }
                if (ssdpSocket === socket) ssdpSocket = null
                runCatching { if (mLock?.isHeld == true) mLock.release() }
            }
        }
    }

    private fun enableMulticastLoopback(socket: MulticastSocket) {
        val ok = runCatching {
            socket.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true)
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching {
                @Suppress("DEPRECATION")
                socket.loopbackMode = false
            }
        }
    }

    private fun joinAllCastInterfaces(socket: MulticastSocket, group: InetAddress): Boolean {
        var joinedAny = false
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback || !ni.supportsMulticast()) continue
                val n = ni.name.lowercase(Locale.ROOT)
                if (TopCastNetworkUtil.isExcludedInterfaceName(n)) continue
                runCatching {
                    socket.joinGroup(InetSocketAddress(group, SSDP_PORT), ni)
                    joinedAny = true
                }
            }
        }
        return joinedAny
    }

    private fun handleMSearch(socket: MulticastSocket, request: String, addr: InetAddress, port: Int) {
        val locationHost = TopCastNetworkUtil.primaryLanIp()
            ?: if (addr.isLoopbackAddress) "127.0.0.1" else return
        val stLine = request.lineSequence()
            .firstOrNull { it.startsWith("ST:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?: return

        val matchedTargets = when {
            stLine.equals("ssdp:all", ignoreCase = true) -> ADVERTISED_NTS
            stLine.equals(udn, ignoreCase = true) -> listOf(udn)
            ADVERTISED_NTS.any { it.equals(stLine, ignoreCase = true) } -> listOf(stLine)
            else -> emptyList()
        }
        if (matchedTargets.isEmpty()) return

        val location = "http://$locationHost:$boundHttpPort/description.xml"
        for (st in matchedTargets) {
            val usn = if (st == udn) udn else "$udn::$st"
            val response = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("CACHE-CONTROL: max-age=1800\r\n")
                append("EXT:\r\n")
                append("LOCATION: ").append(location).append("\r\n")
                append("SERVER: Android/14 UPnP/1.0 OneStepTopCast/1.0\r\n")
                append("ST: ").append(st).append("\r\n")
                append("USN: ").append(usn).append("\r\n")
                append("\r\n")
            }.toByteArray(Charsets.UTF_8)
            runCatching {
                socket.send(DatagramPacket(response, response.size, addr, port))
            }
        }
    }

    private fun startPeriodicNotify() {
        notifyJob = scope.launch(Dispatchers.IO) {
            delay(350L)
            var lastReportedIp: String? = null
            while (isActive && running) {
                val curIp = TopCastNetworkUtil.primaryLanIp()
                if (curIp != lastReportedIp) {
                    lastReportedIp = curIp
                    delegate.onServerStatusChanged(
                        localIp = curIp,
                        httpPort = boundHttpPort,
                        warning = if (curIp == null) "未连接 Wi-Fi（大多数视频 App 需连 Wi-Fi 才能搜索投屏）" else null,
                    )
                }
                if (curIp != null) {
                    sendSsdpAliveOrByebye(alive = true)
                }
                delay(18_000L)
            }
        }
    }

    private fun sendSsdpAliveOrByebye(
        alive: Boolean,
        socketOverride: MulticastSocket? = null,
        portOverride: Int? = null,
    ) {
        val localIp = TopCastNetworkUtil.primaryLanIp() ?: return
        val group = runCatching { InetAddress.getByName(SSDP_ADDR) }.getOrNull() ?: return
        val port = portOverride ?: boundHttpPort
        val location = "http://$localIp:$port/description.xml"
        val sock = socketOverride ?: ssdpSocket ?: return
        for (nt in ADVERTISED_NTS) {
            val usn = if (nt == udn) udn else "$udn::$nt"
            val packetStr = buildString {
                append("NOTIFY * HTTP/1.1\r\n")
                append("HOST: ").append(SSDP_ADDR).append(":").append(SSDP_PORT).append("\r\n")
                append("CACHE-CONTROL: max-age=1800\r\n")
                if (alive) {
                    append("LOCATION: ").append(location).append("\r\n")
                    append("NTS: ssdp:alive\r\n")
                } else {
                    append("NTS: ssdp:byebye\r\n")
                }
                append("NT: ").append(nt).append("\r\n")
                append("SERVER: Android/14 UPnP/1.0 OneStepTopCast/1.0\r\n")
                append("USN: ").append(usn).append("\r\n")
                append("\r\n")
            }
            val bytes = packetStr.toByteArray(Charsets.UTF_8)
            runCatching {
                sock.send(DatagramPacket(bytes, bytes.size, group, SSDP_PORT))
            }
        }
    }

    // ================================================================ 2. HTTP / SOAP / GENA 网关

    private fun startHttpServer() {
        httpJob = scope.launch(Dispatchers.IO) {
            try {
                val srv = bindHttpServerWithFallback()
                httpServer = srv
                boundHttpPort = srv.localPort
                Log.i(TAG, "DLNA HTTP/SOAP server listening on port $boundHttpPort")
                while (isActive && running) {
                    val client = try {
                        srv.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    scope.launch(Dispatchers.IO) { handleHttpClient(client) }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "DLNA HTTP server failed: ${t.javaClass.simpleName}: ${t.message}")
                delegate.onServerStatusChanged(
                    localIp = TopCastNetworkUtil.primaryLanIp(),
                    httpPort = boundHttpPort,
                    warning = "投屏控制服务启动失败：${t.javaClass.simpleName}",
                )
            }
        }
    }

    private fun bindHttpServerWithFallback(): ServerSocket {
        return try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(PREFERRED_HTTP_PORT))
            }
        } catch (_: Throwable) {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }
    }

    private fun handleHttpClient(socket: Socket) {
        try {
            socket.soTimeout = 5_000
            val input = BufferedInputStream(socket.getInputStream(), 16 * 1024)
            val headerBytes = readUntilHeaderEnd(input) ?: return
            val headerText = String(headerBytes, Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            val reqLine = lines.firstOrNull()?.split(" ") ?: return
            if (reqLine.size < 2) return
            val method = reqLine[0].uppercase(Locale.US)
            val path = reqLine[1].substringBefore('?')

            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase(Locale.US)] =
                        lines[i].substring(idx + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 512 * 1024) ?: 0
            val body = if (contentLength > 0) {
                val buf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(buf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                String(buf, 0, read, Charsets.UTF_8)
            } else {
                ""
            }

            when {
                method == "GET" && path == "/description.xml" ->
                    writeHttp(socket, 200, "OK", "text/xml; charset=\"utf-8\"", buildDeviceDescriptionXml())

                method == "GET" && path == "/upnp/avtransport/scpd.xml" ->
                    writeHttp(socket, 200, "OK", "text/xml; charset=\"utf-8\"", AV_TRANSPORT_SCPD)

                method == "GET" && path == "/upnp/rendering/scpd.xml" ->
                    writeHttp(socket, 200, "OK", "text/xml; charset=\"utf-8\"", RENDERING_CONTROL_SCPD)

                method == "GET" && path == "/upnp/connmgr/scpd.xml" ->
                    writeHttp(socket, 200, "OK", "text/xml; charset=\"utf-8\"", CONNECTION_MANAGER_SCPD)

                method == "SUBSCRIBE" -> handleSubscribe(socket, path, headers)

                method == "UNSUBSCRIBE" -> {
                    headers["sid"]?.trim()?.let { subscriptions.remove(it) }
                    writeHttp(socket, 200, "OK", "text/plain", "")
                }

                method == "POST" && path == "/upnp/avtransport/control" -> {
                    val soapAction = headers["soapaction"].orEmpty().trim('"')
                    val action = soapAction.substringAfter('#', "")
                    val resp = handleAvTransportAction(action, body)
                    writeHttp(socket, 200, "OK", "text/xml; charset=\"utf-8\"", resp)
                }

                method == "POST" && path == "/upnp/rendering/control" -> {
                    val soapAction = headers["soapaction"].orEmpty().trim('"')
                    val action = soapAction.substringAfter('#', "")
                    val resp = handleRenderingControlAction(action, body)
                    writeHttp(socket, 200, "OK", "text/xml; charset=\"utf-8\"", resp)
                }

                method == "POST" && path == "/upnp/connmgr/control" -> {
                    val soapAction = headers["soapaction"].orEmpty().trim('"')
                    val action = soapAction.substringAfter('#', "")
                    val resp = handleConnectionManagerAction(action)
                    writeHttp(socket, 200, "OK", "text/xml; charset=\"utf-8\"", resp)
                }

                else -> writeHttp(socket, 404, "Not Found", "text/plain", "Not Found")
            }
        } catch (_: Throwable) {
            // 忽略客户端主动断开
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun handleSubscribe(socket: Socket, path: String, headers: Map<String, String>) {
        val timeoutSec = parseGenaTimeoutSeconds(headers["timeout"])
        val now = System.currentTimeMillis()
        val existingSid = headers["sid"]?.trim().orEmpty()

        // 续订请求（无 CALLBACK，携带既有 SID）
        if (existingSid.isNotEmpty() && headers["callback"].isNullOrBlank()) {
            val sub = subscriptions[existingSid]
            if (sub != null) {
                sub.expiresAtMs = now + timeoutSec * 1000L
                writeHttp(
                    socket,
                    200,
                    "OK",
                    "text/plain",
                    "",
                    extraHeaders = mapOf(
                        "SID" to existingSid,
                        "TIMEOUT" to "Second-$timeoutSec",
                    ),
                )
            } else {
                writeHttp(socket, 412, "Precondition Failed", "text/plain", "")
            }
            return
        }

        val sid = "uuid:${UUID.randomUUID()}"
        val callbackUri = parseGenaCallbackUrl(headers["callback"])
        var newSub: GenaSubscription? = null
        if (callbackUri != null && TopCastNetworkUtil.isLocalOrPrivateHost(callbackUri.host)) {
            if (subscriptions.size >= MAX_SUBSCRIPTIONS) {
                val oldestKey = subscriptions.entries.minByOrNull { it.value.expiresAtMs }?.key
                if (oldestKey != null) subscriptions.remove(oldestKey)
            }
            newSub = GenaSubscription(
                sid = sid,
                servicePath = path,
                callbackHost = callbackUri.host,
                callbackPort = callbackUri.port,
                callbackPath = callbackUri.path,
                expiresAtMs = now + timeoutSec * 1000L,
            )
            subscriptions[sid] = newSub
        }

        writeHttp(
            socket,
            200,
            "OK",
            "text/plain",
            "",
            extraHeaders = mapOf(
                "SID" to sid,
                "TIMEOUT" to "Second-$timeoutSec",
            ),
        )

        // UPnP 规范要求 SUBSCRIBE 返回 200 后立刻异步发送初始事件（SEQ=0）
        if (newSub != null) {
            val snap = delegate.getSnapshot()
            val initialXml = when {
                path.contains("rendering", ignoreCase = true) -> buildRenderingControlEventXml(snap)
                path.contains("avtransport", ignoreCase = true) -> buildAvTransportEventXml(snap)
                else -> null
            }
            if (initialXml != null) {
                scope.launch(Dispatchers.IO) {
                    delay(40L)
                    pushGenaNotify(newSub, initialXml)
                }
            }
        }
    }

    private fun pushGenaNotify(sub: GenaSubscription, xmlBody: String) {
        val bodyBytes = xmlBody.toByteArray(Charsets.UTF_8)
        val seq = sub.seq.getAndIncrement()
        val req = buildString {
            append("NOTIFY ").append(sub.callbackPath).append(" HTTP/1.1\r\n")
            append("HOST: ").append(sub.callbackHost).append(":").append(sub.callbackPort).append("\r\n")
            append("CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\n")
            append("CONTENT-LENGTH: ").append(bodyBytes.size).append("\r\n")
            append("NT: upnp:event\r\n")
            append("NTS: upnp:propchange\r\n")
            append("SID: ").append(sub.sid).append("\r\n")
            append("SEQ: ").append(seq).append("\r\n")
            append("CONNECTION: close\r\n")
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)

        val ok = runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(sub.callbackHost, sub.callbackPort), 1_500)
                s.soTimeout = 1_500
                val out = s.getOutputStream()
                out.write(req)
                out.write(bodyBytes)
                out.flush()
                // 尝试读取响应首字节，确保对端已消费
                runCatching { s.getInputStream().read() }
            }
            true
        }.getOrDefault(false)

        if (ok) {
            sub.consecutiveFailures = 0
        } else {
            sub.consecutiveFailures++
            if (sub.consecutiveFailures >= 3) {
                subscriptions.remove(sub.sid)
            }
        }
    }

    private fun handleAvTransportAction(action: String, body: String): String {
        val serviceType = SERVICE_AV_TRANSPORT
        val snap = delegate.getSnapshot()
        return when (action) {
            "SetAVTransportURI" -> {
                val uri = unescapeXml(extractXmlTag(body, "CurrentURI")).trim()
                val rawMeta = unescapeXml(extractXmlTag(body, "CurrentURIMetaData")).trim()
                val title = unescapeXml(
                    extractXmlTag(rawMeta, "dc:title").ifBlank { extractXmlTag(rawMeta, "title") },
                ).ifBlank { "投屏视频" }
                Log.i(TAG, "DLNA SetAVTransportURI: title=$title uri=${uri.take(120)}")
                if (uri.isNotBlank()) {
                    delegate.onSetUri(uri, title, rawMeta)
                }
                soapEnvelope(serviceType, "SetAVTransportURIResponse", "")
            }

            "SetNextAVTransportURI" ->
                soapEnvelope(serviceType, "SetNextAVTransportURIResponse", "")

            "Play" -> {
                val speed = extractXmlTag(body, "Speed").toFloatOrNull()?.coerceIn(0.5f, 3f) ?: 1f
                delegate.onPlay(speed)
                soapEnvelope(serviceType, "PlayResponse", "")
            }

            "Pause" -> {
                delegate.onPause()
                soapEnvelope(serviceType, "PauseResponse", "")
            }

            "Stop" -> {
                delegate.onStop()
                soapEnvelope(serviceType, "StopResponse", "")
            }

            "Seek" -> {
                val target = extractXmlTag(body, "Target")
                val targetMs = parseDlnaTimeMs(target)
                if (targetMs >= 0L) {
                    delegate.onSeek(targetMs)
                }
                soapEnvelope(serviceType, "SeekResponse", "")
            }

            "GetTransportInfo" -> soapEnvelope(
                serviceType,
                "GetTransportInfoResponse",
                """
                <CurrentTransportState>${snap.transportState}</CurrentTransportState>
                <CurrentTransportStatus>OK</CurrentTransportStatus>
                <CurrentSpeed>${snap.speed}</CurrentSpeed>
                """.trimIndent(),
            )

            "GetPositionInfo" -> {
                val durStr = formatDlnaTime(snap.durationMs)
                val posStr = formatDlnaTime(snap.positionMs)
                soapEnvelope(
                    serviceType,
                    "GetPositionInfoResponse",
                    """
                    <Track>1</Track>
                    <TrackDuration>$durStr</TrackDuration>
                    <TrackMetaData>${escapeXml(snap.metadata)}</TrackMetaData>
                    <TrackURI>${escapeXml(snap.uri)}</TrackURI>
                    <RelTime>$posStr</RelTime>
                    <AbsTime>$posStr</AbsTime>
                    <RelCount>2147483647</RelCount>
                    <AbsCount>2147483647</AbsCount>
                    """.trimIndent(),
                )
            }

            "GetMediaInfo" -> soapEnvelope(
                serviceType,
                "GetMediaInfoResponse",
                """
                <NrTracks>1</NrTracks>
                <MediaDuration>${formatDlnaTime(snap.durationMs)}</MediaDuration>
                <CurrentURI>${escapeXml(snap.uri)}</CurrentURI>
                <CurrentURIMetaData>${escapeXml(snap.metadata)}</CurrentURIMetaData>
                <NextURI></NextURI>
                <NextURIMetaData></NextURIMetaData>
                <PlayMedium>NETWORK</PlayMedium>
                <RecordMedium>NOT_IMPLEMENTED</RecordMedium>
                <WriteStatus>NOT_IMPLEMENTED</WriteStatus>
                """.trimIndent(),
            )

            "GetDeviceCapabilities" -> soapEnvelope(
                serviceType,
                "GetDeviceCapabilitiesResponse",
                "<PlayMedia>NETWORK</PlayMedia><RecMedia>NOT_IMPLEMENTED</RecMedia><RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>",
            )

            "GetCurrentTransportActions" -> soapEnvelope(
                serviceType,
                "GetCurrentTransportActionsResponse",
                "<Actions>Play,Pause,Stop,Seek</Actions>",
            )

            else -> soapEnvelope(serviceType, "${action}Response", "")
        }
    }

    private fun handleRenderingControlAction(action: String, body: String): String {
        val serviceType = SERVICE_RENDERING_CONTROL
        val snap = delegate.getSnapshot()
        return when (action) {
            "GetVolume" -> soapEnvelope(
                serviceType,
                "GetVolumeResponse",
                "<CurrentVolume>${snap.volumePercent}</CurrentVolume>",
            )

            "SetVolume" -> {
                val vol = extractXmlTag(body, "DesiredVolume").toIntOrNull()?.coerceIn(0, 100)
                if (vol != null) delegate.onSetVolume(vol)
                soapEnvelope(serviceType, "SetVolumeResponse", "")
            }

            "GetMute" -> soapEnvelope(
                serviceType,
                "GetMuteResponse",
                "<CurrentMute>${if (snap.muted) 1 else 0}</CurrentMute>",
            )

            "SetMute" -> {
                val raw = extractXmlTag(body, "DesiredMute").trim()
                val mute = raw == "1" || raw.equals("true", ignoreCase = true)
                delegate.onSetMute(mute)
                soapEnvelope(serviceType, "SetMuteResponse", "")
            }

            else -> soapEnvelope(serviceType, "${action}Response", "")
        }
    }

    private fun handleConnectionManagerAction(action: String): String {
        val serviceType = SERVICE_CONNECTION_MANAGER
        return when (action) {
            "GetProtocolInfo" -> soapEnvelope(
                serviceType,
                "GetProtocolInfoResponse",
                "<Source></Source><Sink>${escapeXml(SINK_PROTOCOLS)}</Sink>",
            )

            "GetCurrentConnectionIDs" -> soapEnvelope(
                serviceType,
                "GetCurrentConnectionIDsResponse",
                "<ConnectionIDs>0</ConnectionIDs>",
            )

            "GetCurrentConnectionInfo" -> soapEnvelope(
                serviceType,
                "GetCurrentConnectionInfoResponse",
                "<RcsID>0</RcsID><AVTransportID>0</AVTransportID><ProtocolInfo></ProtocolInfo><PeerConnectionManager></PeerConnectionManager><PeerConnectionID>-1</PeerConnectionID><Direction>Input</Direction><Status>OK</Status>",
            )

            else -> soapEnvelope(serviceType, "${action}Response", "")
        }
    }

    private fun soapEnvelope(serviceType: String, responseTag: String, innerXml: String): String {
        return """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$responseTag xmlns:u="$serviceType">$innerXml</u:$responseTag>
  </s:Body>
</s:Envelope>"""
    }

    private fun buildDeviceDescriptionXml(): String {
        return """<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:dlna="urn:schemas-dlna-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <device>
    <deviceType>$DEVICE_MEDIA_RENDERER</deviceType>
    <friendlyName>${escapeXml(friendlyName)}</friendlyName>
    <manufacturer>One Step</manufacturer>
    <modelName>One Step TopCast DMR</modelName>
    <modelNumber>1.0</modelNumber>
    <UDN>$udn</UDN>
    <dlna:X_DLNADOC xmlns:dlna="urn:schemas-dlna-org:device-1-0">DMR-1.50</dlna:X_DLNADOC>
    <serviceList>
      <service>
        <serviceType>$SERVICE_AV_TRANSPORT</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <SCPDURL>/upnp/avtransport/scpd.xml</SCPDURL>
        <controlURL>/upnp/avtransport/control</controlURL>
        <eventSubURL>/upnp/avtransport/event</eventSubURL>
      </service>
      <service>
        <serviceType>$SERVICE_RENDERING_CONTROL</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <SCPDURL>/upnp/rendering/scpd.xml</SCPDURL>
        <controlURL>/upnp/rendering/control</controlURL>
        <eventSubURL>/upnp/rendering/event</eventSubURL>
      </service>
      <service>
        <serviceType>$SERVICE_CONNECTION_MANAGER</serviceType>
        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>
        <SCPDURL>/upnp/connmgr/scpd.xml</SCPDURL>
        <controlURL>/upnp/connmgr/control</controlURL>
        <eventSubURL>/upnp/connmgr/event</eventSubURL>
      </service>
    </serviceList>
  </device>
</root>"""
    }

    private fun writeHttp(
        socket: Socket,
        status: Int,
        reason: String,
        contentType: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("EXT:\r\n")
            append("Server: Android/14 UPnP/1.0 OneStepTopCast/1.0\r\n")
            append("Connection: close\r\n")
            extraHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)
        val out = socket.getOutputStream()
        out.write(header)
        if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
        out.flush()
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val baos = ByteArrayOutputStream(1024)
        var state = 0
        while (baos.size() < 32 * 1024) {
            val b = input.read()
            if (b < 0) return if (baos.size() > 0) baos.toByteArray() else null
            baos.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> return baos.toByteArray()
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return baos.toByteArray()
    }

    internal data class ParsedCallbackEndpoint(
        val host: String,
        val port: Int,
        val path: String,
    )

    internal companion object {
        private const val TAG = "TopCastDlnaServer"
        const val SSDP_ADDR = "239.255.255.250"
        const val SSDP_PORT = 1900
        const val PREFERRED_HTTP_PORT = 19748
        private const val MAX_SUBSCRIPTIONS = 12

        const val DEVICE_MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
        const val SERVICE_AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val SERVICE_RENDERING_CONTROL = "urn:schemas-upnp-org:service:RenderingControl:1"
        const val SERVICE_CONNECTION_MANAGER = "urn:schemas-upnp-org:service:ConnectionManager:1"

        val ADVERTISED_NTS = listOf(
            "upnp:rootdevice",
            DEVICE_MEDIA_RENDERER,
            SERVICE_AV_TRANSPORT,
            SERVICE_RENDERING_CONTROL,
            SERVICE_CONNECTION_MANAGER,
        )

        const val SINK_PROTOCOLS =
            "http-get:*:video/mp4:*," +
                "http-get:*:application/x-mpegURL:*," +
                "http-get:*:application/vnd.apple.mpegurl:*," +
                "http-get:*:application/dash+xml:*," +
                "http-get:*:video/MP2T:*," +
                "http-get:*:video/x-flv:*," +
                "http-get:*:video/x-matroska:*," +
                "http-get:*:video/webm:*," +
                "http-get:*:video/3gpp:*," +
                "http-get:*:audio/mpeg:*," +
                "http-get:*:audio/mp4:*," +
                "http-get:*:*:*"

        fun buildFriendlyName(model: String?): String {
            val clean = model.orEmpty().trim().take(18)
            return if (clean.isNotEmpty()) "One Step 顶屏 ($clean)" else "One Step 顶屏"
        }

        fun extractXmlTag(xml: String, tagName: String): String {
            val regex = Regex(
                "<(?:[a-zA-Z0-9_-]+:)?${Regex.escape(tagName)}(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[a-zA-Z0-9_-]+:)?${Regex.escape(tagName)}>",
            )
            val raw = regex.find(xml)?.groupValues?.getOrNull(1).orEmpty()
            return stripCdata(raw)
        }

        fun stripCdata(value: String): String {
            val trimmed = value.trim()
            return if (trimmed.startsWith("<![CDATA[") && trimmed.endsWith("]]>")) {
                trimmed.removePrefix("<![CDATA[").removeSuffix("]]>")
            } else {
                value
            }
        }

        fun escapeXml(s: String): String = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

        fun unescapeXml(s: String): String = s
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")

        fun formatDlnaTime(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        }

        fun parseDlnaTimeMs(text: String): Long {
            val clean = text.trim().substringBefore('.')
            val parts = clean.split(':')
            if (parts.size != 3) return -1L
            val h = parts[0].toLongOrNull() ?: return -1L
            val m = parts[1].toLongOrNull() ?: return -1L
            val s = parts[2].toLongOrNull() ?: return -1L
            if (h < 0L || m < 0L || s < 0L) return -1L
            return ((h * 3600L) + (m * 60L) + s) * 1000L
        }

        fun parseGenaCallbackUrl(rawHeader: String?): ParsedCallbackEndpoint? {
            if (rawHeader.isNullOrBlank()) return null
            val first = Regex("<([^>]+)>").find(rawHeader)?.groupValues?.getOrNull(1)?.trim() ?: return null
            return runCatching {
                val uri = URI(first)
                if (!uri.scheme.equals("http", ignoreCase = true)) return null
                val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
                val port = if (uri.port in 1..65535) uri.port else 80
                val rawPath = uri.rawPath.orEmpty().ifBlank { "/" }
                val path = if (uri.rawQuery.isNullOrEmpty()) rawPath else "$rawPath?${uri.rawQuery}"
                ParsedCallbackEndpoint(host = host, port = port, path = path)
            }.getOrNull()
        }

        fun parseGenaTimeoutSeconds(rawHeader: String?): Int {
            if (rawHeader.isNullOrBlank()) return 1800
            val num = rawHeader.substringAfter("Second-", "").trim().toIntOrNull() ?: return 1800
            return num.coerceIn(60, 7200)
        }

        fun buildAvTransportEventXml(snap: PlaybackSnapshot): String {
            val innerLastChange = """<Event xmlns="urn:schemas-upnp-org:metadata-1-0/AVT/"><InstanceID val="0"><TransportState val="${escapeXml(snap.transportState)}"/><TransportStatus val="OK"/><TransportPlaySpeed val="${snap.speed}"/><AVTransportURI val="${escapeXml(snap.uri)}"/><CurrentTrackURI val="${escapeXml(snap.uri)}"/><CurrentTrackDuration val="${formatDlnaTime(snap.durationMs)}"/><CurrentTransportActions val="Play,Pause,Stop,Seek"/></InstanceID></Event>"""
            return """<?xml version="1.0" encoding="utf-8"?>
<e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">
  <e:property>
    <LastChange>${escapeXml(innerLastChange)}</LastChange>
  </e:property>
</e:propertyset>"""
        }

        fun buildRenderingControlEventXml(snap: PlaybackSnapshot): String {
            val innerLastChange = """<Event xmlns="urn:schemas-upnp-org:metadata-1-0/RCS/"><InstanceID val="0"><Volume channel="Master" val="${snap.volumePercent}"/><Mute channel="Master" val="${if (snap.muted) 1 else 0}"/></InstanceID></Event>"""
            return """<?xml version="1.0" encoding="utf-8"?>
<e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">
  <e:property>
    <LastChange>${escapeXml(innerLastChange)}</LastChange>
  </e:property>
</e:propertyset>"""
        }

        const val AV_TRANSPORT_SCPD = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>SetAVTransportURI</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentURI</name><direction>in</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
      <argument><name>CurrentURIMetaData</name><direction>in</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Play</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Speed</name><direction>in</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Pause</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Stop</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Seek</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Unit</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekMode</relatedStateVariable></argument>
      <argument><name>Target</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekTarget</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetTransportInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentTransportState</name><direction>out</direction><relatedStateVariable>TransportState</relatedStateVariable></argument>
      <argument><name>CurrentTransportStatus</name><direction>out</direction><relatedStateVariable>TransportStatus</relatedStateVariable></argument>
      <argument><name>CurrentSpeed</name><direction>out</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetPositionInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Track</name><direction>out</direction><relatedStateVariable>CurrentTrack</relatedStateVariable></argument>
      <argument><name>TrackDuration</name><direction>out</direction><relatedStateVariable>CurrentTrackDuration</relatedStateVariable></argument>
      <argument><name>TrackMetaData</name><direction>out</direction><relatedStateVariable>CurrentTrackMetaData</relatedStateVariable></argument>
      <argument><name>TrackURI</name><direction>out</direction><relatedStateVariable>CurrentTrackURI</relatedStateVariable></argument>
      <argument><name>RelTime</name><direction>out</direction><relatedStateVariable>RelativeTimePosition</relatedStateVariable></argument>
      <argument><name>AbsTime</name><direction>out</direction><relatedStateVariable>AbsoluteTimePosition</relatedStateVariable></argument>
      <argument><name>RelCount</name><direction>out</direction><relatedStateVariable>RelativeCounterPosition</relatedStateVariable></argument>
      <argument><name>AbsCount</name><direction>out</direction><relatedStateVariable>AbsoluteCounterPosition</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetMediaInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>NrTracks</name><direction>out</direction><relatedStateVariable>NumberOfTracks</relatedStateVariable></argument>
      <argument><name>MediaDuration</name><direction>out</direction><relatedStateVariable>CurrentMediaDuration</relatedStateVariable></argument>
      <argument><name>CurrentURI</name><direction>out</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
      <argument><name>CurrentURIMetaData</name><direction>out</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekTarget</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="yes"><name>LastChange</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportState</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportPlaySpeed</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURIMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrack</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackDuration</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NumberOfTracks</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentMediaDuration</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>"""

        const val RENDERING_CONTROL_SCPD = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetVolume</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>CurrentVolume</name><direction>out</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetVolume</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>DesiredVolume</name><direction>in</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetMute</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>CurrentMute</name><direction>out</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetMute</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>DesiredMute</name><direction>in</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>LastChange</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_Channel</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>Volume</name><dataType>ui2</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>Mute</name><dataType>boolean</dataType></stateVariable>
  </serviceStateTable>
</scpd>"""

        const val CONNECTION_MANAGER_SCPD = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetProtocolInfo</name><argumentList>
      <argument><name>Source</name><direction>out</direction><relatedStateVariable>SourceProtocolInfo</relatedStateVariable></argument>
      <argument><name>Sink</name><direction>out</direction><relatedStateVariable>SinkProtocolInfo</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetCurrentConnectionIDs</name><argumentList>
      <argument><name>ConnectionIDs</name><direction>out</direction><relatedStateVariable>CurrentConnectionIDs</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="no"><name>SourceProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>SinkProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentConnectionIDs</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>"""
    }
}
