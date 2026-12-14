package com.qingke.desk.hosting.adb

import android.content.Context
import android.os.Build
import com.qingke.desk.hosting.HostLog
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.CancellationException
import org.conscrypt.Conscrypt
import java.io.ByteArrayOutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.PrivateKey
import java.security.Security
import java.security.cert.Certificate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal data class AdbOpResult(
    val success: Boolean,
    val error: String? = null,
    val hostUsed: String? = null,
)

/**
 * 基于 `libadb-android` 的本机无线调试 ADB 连接管理器。
 *
 * 负责加载/生成持久化的 RSA 密钥对与自签名证书、注册 Conscrypt TLS 1.3 提供者，
 * 并向外提供配对、连接与 Shell 命令执行能力。
 */
internal class LocalAdbConnectionManager private constructor(
    context: Context,
) : AbsAdbConnectionManager() {

    private val identity = LocalAdbKeyStore(context.applicationContext).getOrCreate()
    private val opLock = Any()

    init {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        setThrowOnUnauthorised(true)
    }

    override fun getPrivateKey(): PrivateKey = identity.privateKey

    override fun getCertificate(): Certificate = identity.certificate

    override fun getDeviceName(): String = "OneStep"

    fun pairLocal(host: String, port: Int, pairingCode: String): Boolean =
        pairLocalDetailed(host, port, pairingCode).success

    fun pairLocalDetailed(host: String?, port: Int, pairingCode: String): AdbOpResult = synchronized(opLock) {
        setApi(Build.VERSION.SDK_INT)
        val candidates = filterVerifiedLocalHosts(buildLocalCandidateHosts(host))
        var lastError: String? = null
        for (candidate in candidates) {
            try {
                val ok = pair(candidate, port, pairingCode)
                if (ok) {
                    return AdbOpResult(success = true, hostUsed = candidate)
                }
                lastError = "配对返回失败"
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                lastError = t.message ?: t.javaClass.simpleName
                HostLog.w("pairLocal($candidate:$port) failed: ${t.javaClass.simpleName}: ${t.message}")
                if (!isRetryableTransportFailure(t)) {
                    return AdbOpResult(success = false, error = lastError, hostUsed = candidate)
                }
            }
        }
        return AdbOpResult(success = false, error = lastError ?: "配对失败")
    }

    fun connectLocal(host: String, port: Int): Boolean =
        connectLocalDetailed(host, port).success

    fun connectLocalDetailed(host: String?, port: Int): AdbOpResult = synchronized(opLock) {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        setThrowOnUnauthorised(true)
        disconnectQuietly()
        val candidates = filterVerifiedLocalHosts(buildLocalCandidateHosts(host))
        var lastError: String? = null
        for (candidate in candidates) {
            try {
                val ok = connect(candidate, port)
                if (ok) {
                    return AdbOpResult(success = true, hostUsed = candidate)
                }
                lastError = "连接返回 false"
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                lastError = t.message ?: t.javaClass.simpleName
                HostLog.w("connectLocal($candidate:$port) failed: ${t.javaClass.simpleName}: ${t.message}")
                if (!isRetryableTransportFailure(t)) {
                    return AdbOpResult(success = false, error = lastError, hostUsed = candidate)
                }
            }
        }
        return AdbOpResult(success = false, error = lastError ?: "连接失败")
    }

    fun connectTlsLocal(context: Context, timeoutMs: Long): AdbOpResult = synchronized(opLock) {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        setThrowOnUnauthorised(true)
        disconnectQuietly()
        return try {
            val ok = connectTls(context.applicationContext, timeoutMs)
            AdbOpResult(success = ok, error = if (ok) null else "connectTls 返回 false")
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            HostLog.w("connectTlsLocal failed: ${t.javaClass.simpleName}: ${t.message}")
            AdbOpResult(success = false, error = t.message ?: t.javaClass.simpleName)
        }
    }

    fun autoConnectLocal(context: Context, timeoutMs: Long): Boolean =
        connectTlsLocal(context, timeoutMs).success

    fun disconnectQuietly() = synchronized(opLock) {
        runCatching { disconnect() }
        Unit
    }

    fun execShellCommand(
        command: String,
        maxBytes: Int = DEFAULT_MAX_SHELL_OUTPUT_BYTES,
        timeoutMs: Long = DEFAULT_SHELL_READ_TIMEOUT_MS,
    ): String = synchronized(opLock) {
        val stream = openStream("shell:$command")
        val watchdog = shellWatchdog.schedule(
            { runCatching { stream.close() } },
            timeoutMs.coerceAtLeast(1_000L),
            TimeUnit.MILLISECONDS,
        )
        return try {
            stream.use { s ->
                s.openInputStream().use { input ->
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(4096)
                    var total = 0
                    while (total < maxBytes) {
                        val read = try {
                            input.read(chunk)
                        } catch (_: java.io.IOException) {
                            // libadb 的 AdbInputStream 在对端关闭流或超时关闭时会抛 IOException
                            break
                        }
                        if (read <= 0) break
                        val toWrite = minOf(read, maxBytes - total)
                        buffer.write(chunk, 0, toWrite)
                        total += toWrite
                    }
                    buffer.toString(StandardCharsets.UTF_8.name())
                }
            }
        } finally {
            watchdog.cancel(false)
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000L
        private const val DEFAULT_MAX_SHELL_OUTPUT_BYTES = 64 * 1024
        private const val DEFAULT_SHELL_READ_TIMEOUT_MS = 8_000L

        private val shellWatchdog = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "adb-shell-watchdog").apply { isDaemon = true }
        }

        @Volatile
        private var instance: LocalAdbConnectionManager? = null

        @Synchronized
        fun getInstance(context: Context): LocalAdbConnectionManager {
            ensureConscryptInstalled()
            return instance ?: LocalAdbConnectionManager(context).also { instance = it }
        }

        private fun ensureConscryptInstalled() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && Security.getProvider("Conscrypt") == null) {
                runCatching { Security.insertProviderAt(Conscrypt.newProvider(), 1) }
            }
        }
    }
}

private val STRICT_IPV4_REGEX = Regex(
    "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$",
)
private val STRICT_IPV6_LITERAL_REGEX = Regex("^[0-9a-fA-F:]+$")

internal fun isValidNumericIpLiteral(host: String): Boolean {
    if (host.isBlank() || host.length > 45) return false
    return STRICT_IPV4_REGEX.matches(host) || (host.contains(':') && STRICT_IPV6_LITERAL_REGEX.matches(host))
}

internal fun buildLocalCandidateHosts(discoveredHost: String?): List<String> {
    val clean = discoveredHost?.substringBefore('%')?.trim().orEmpty()
    if (clean.isEmpty() || clean == "127.0.0.1" || clean.equals("localhost", ignoreCase = true) || clean == "::1") {
        return listOf("127.0.0.1")
    }
    if (!isValidNumericIpLiteral(clean)) {
        return listOf("127.0.0.1")
    }
    return listOf("127.0.0.1", clean)
}

internal fun filterVerifiedLocalHosts(candidates: List<String>): List<String> {
    val verified = candidates.filter { host ->
        if (host == "127.0.0.1" || host == "::1") return@filter true
        if (!isValidNumericIpLiteral(host)) return@filter false
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return@filter false
        val local = isLocalHostAddress(addr)
        if (!local) {
            HostLog.w("Rejected non-local ADB target host: $host")
        }
        local
    }
    return verified.ifEmpty { listOf("127.0.0.1") }
}

internal fun isRetryableTransportFailure(t: Throwable): Boolean {
    var cur: Throwable? = t
    var depth = 0
    while (cur != null && depth < 8) {
        if (cur is ConnectException ||
            cur is NoRouteToHostException ||
            cur is SocketTimeoutException ||
            cur is UnknownHostException
        ) {
            return true
        }
        cur = cur.cause
        depth++
    }
    return false
}
