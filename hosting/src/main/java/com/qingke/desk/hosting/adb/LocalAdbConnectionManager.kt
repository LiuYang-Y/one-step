package com.qingke.desk.hosting.adb

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.conscrypt.Conscrypt
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.PrivateKey
import java.security.Security
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit

/**
 * 基于 `libadb-android` 的本机无线调试 ADB 连接管理器。
 *
 * 负责加载/生成持久化的 RSA 密钥对与自签名证书、注册 Conscrypt TLS 1.3 提供者，
 * 并向外提供配对、自动连接与 Shell 命令执行能力。
 */
internal class LocalAdbConnectionManager private constructor(
    context: Context,
) : AbsAdbConnectionManager() {

    private val identity = LocalAdbKeyStore(context.applicationContext).getOrCreate()

    init {
        setApi(Build.VERSION.SDK_INT)
    }

    override fun getPrivateKey(): PrivateKey = identity.privateKey

    override fun getCertificate(): Certificate = identity.certificate

    override fun getDeviceName(): String = "OneStep"

    fun pairLocal(host: String, port: Int, pairingCode: String): Boolean {
        setApi(Build.VERSION.SDK_INT)
        return pair(host, port, pairingCode)
    }

    fun connectLocal(host: String, port: Int): Boolean {
        setApi(Build.VERSION.SDK_INT)
        return connect(host, port)
    }

    fun autoConnectLocal(context: Context, timeoutMs: Long): Boolean {
        setApi(Build.VERSION.SDK_INT)
        return autoConnect(context.applicationContext, TimeUnit.MILLISECONDS.toMillis(timeoutMs))
    }

    fun execShellCommand(command: String): String {
        val stream = openStream("shell:$command")
        return stream.use { s ->
            val input = s.openInputStream()
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            while (true) {
                val read = input.read(chunk)
                if (read <= 0) break
                buffer.write(chunk, 0, read)
            }
            buffer.toString(StandardCharsets.UTF_8.name())
        }
    }

    companion object {
        @Volatile
        private var instance: LocalAdbConnectionManager? = null

        @Synchronized
        fun getInstance(context: Context): LocalAdbConnectionManager {
            ensureConscryptInstalled()
            return instance ?: LocalAdbConnectionManager(context).also { instance = it }
        }

        private fun ensureConscryptInstalled() {
            if (Security.getProvider(Conscrypt.newProvider().name) == null) {
                runCatching { Security.insertProviderAt(Conscrypt.newProvider(), 1) }
            }
        }
    }
}
