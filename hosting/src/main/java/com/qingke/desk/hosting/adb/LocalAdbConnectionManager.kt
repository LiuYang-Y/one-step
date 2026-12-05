package com.qingke.desk.hosting.adb

import android.content.Context
import android.os.Build
import com.qingke.desk.hosting.HostLog
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.conscrypt.Conscrypt
import java.io.ByteArrayOutputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.PrivateKey
import java.security.Security
import java.security.cert.Certificate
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

    fun pairLocalDetailed(host: String?, port: Int, pairingCode: String): AdbOpResult {
        setApi(Build.VERSION.SDK_INT)
        val candidates = buildLocalCandidateHosts(host)
        var lastError: String? = null
        for (candidate in candidates) {
            try {
                val ok = pair(candidate, port, pairingCode)
                if (ok) {
                    return AdbOpResult(success = true, hostUsed = candidate)
                }
                lastError = "配对返回失败"
            } catch (t: Throwable) {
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

    fun connectLocalDetailed(host: String?, port: Int): AdbOpResult {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        setThrowOnUnauthorised(true)
        disconnectQuietly()
        val candidates = buildLocalCandidateHosts(host)
        var lastError: String? = null
        for (candidate in candidates) {
            try {
                val ok = connect(candidate, port)
                if (ok) {
                    return AdbOpResult(success = true, hostUsed = candidate)
                }
                lastError = "连接返回 false"
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                HostLog.w("connectLocal($candidate:$port) failed: ${t.javaClass.simpleName}: ${t.message}")
                if (!isRetryableTransportFailure(t)) {
                    return AdbOpResult(success = false, error = lastError, hostUsed = candidate)
                }
            }
        }
        return AdbOpResult(success = false, error = lastError ?: "连接失败")
    }

    fun connectTlsLocal(context: Context, timeoutMs: Long): AdbOpResult {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        setThrowOnUnauthorised(true)
        disconnectQuietly()
        return try {
            val ok = connectTls(context.applicationContext, timeoutMs)
            AdbOpResult(success = ok, error = if (ok) null else "connectTls 返回 false")
        } catch (t: Throwable) {
            HostLog.w("connectTlsLocal failed: ${t.javaClass.simpleName}: ${t.message}")
            AdbOpResult(success = false, error = t.message ?: t.javaClass.simpleName)
        }
    }

    fun autoConnectLocal(context: Context, timeoutMs: Long): Boolean =
        connectTlsLocal(context, timeoutMs).success

    fun disconnectQuietly() {
        runCatching { disconnect() }
    }

    fun execShellCommand(command: String): String {
        val stream = openStream("shell:$command")
        return stream.use { s ->
            val input = s.openInputStream()
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            while (true) {
                val read = try {
                    input.read(chunk)
                } catch (_: java.io.IOException) {
                    // libadb 的 AdbInputStream 在对端关闭流时会抛 IOException("Stream closed.")
                    break
                }
                if (read <= 0) break
                buffer.write(chunk, 0, read)
            }
            buffer.toString(StandardCharsets.UTF_8.name())
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000L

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

internal fun buildLocalCandidateHosts(discoveredHost: String?): List<String> {
    val clean = discoveredHost?.substringBefore('%')?.trim().orEmpty()
    if (clean.isEmpty() || clean == "127.0.0.1" || clean.equals("localhost", ignoreCase = true) || clean == "::1") {
        return listOf("127.0.0.1")
    }
    return listOf("127.0.0.1", clean)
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
