package com.qingke.desk.hosting

import android.os.IBinder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * 进程内单例桥接器：保存由内置无线调试 `app_process`（或内置 Root 守护进程）回传的 [IHostShell] Binder。
 *
 * 与 [ShizukuGate] 互补：当设备通过本应用内置无线调试完成认证时，[ShellPort] 优先复用该通道，
 * 无需额外安装或激活外部 Shizuku 应用。
 */
object EmbeddedShellBridge {

    private val TOKEN_TTL_NS = TimeUnit.SECONDS.toNanos(30L)
    private val lock = Any()
    private val secureRandom = SecureRandom()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var expectedToken: String? = null

    @Volatile
    private var expectedTokenExpiresAtNs: Long = 0L

    @Volatile
    private var shell: IHostShell? = null

    @Volatile
    private var deliveredUid: Int = -1

    private var activeDeathRecipient: IBinder.DeathRecipient? = null

    /** 生成一次性握手令牌（30 秒内有效），用于校验 [EmbeddedShellProvider] 的回调来源。 */
    fun prepareLaunchToken(): String {
        val bytes = ByteArray(24)
        secureRandom.nextBytes(bytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        synchronized(lock) {
            expectedToken = token
            expectedTokenExpiresAtNs = System.nanoTime() + TOKEN_TTL_NS
        }
        return token
    }

    /** 清理尚未消费的握手令牌（用于启动超时或协程取消兜底）。 */
    fun invalidatePendingToken(token: String) {
        synchronized(lock) {
            val expected = expectedToken ?: return
            if (constantTimeEquals(expected, token)) {
                expectedToken = null
                expectedTokenExpiresAtNs = 0L
            }
        }
    }

    private const val SHELL_UID = 2000

    /**
     * 由 [EmbeddedShellProvider] 在收到 UID 2000/0 的回传请求时调用。
     * 校验 token（含 30 秒 TTL 与常量时间比对）与 Binder descriptor 后保存并通知监听方。
     */
    fun onBinderDelivered(
        token: String?,
        binder: IBinder?,
        callingUid: Int = SHELL_UID,
    ): Boolean {
        val prevToUnlink: Pair<IBinder, IBinder.DeathRecipient>?
        val accepted = synchronized(lock) {
            val expected = expectedToken
            val deadlineNs = expectedTokenExpiresAtNs
            if (token.isNullOrBlank() ||
                expected.isNullOrBlank() ||
                System.nanoTime() > deadlineNs ||
                !constantTimeEquals(expected, token)
            ) {
                if (!expected.isNullOrBlank() && System.nanoTime() > deadlineNs) {
                    expectedToken = null
                    expectedTokenExpiresAtNs = 0L
                }
                runCatching { HostLog.w("embedded shell token mismatch or expired") }
                return false
            }
            if (binder == null) {
                runCatching { HostLog.w("embedded shell delivered null binder") }
                return false
            }
            val descriptorOk = runCatching {
                binder.interfaceDescriptor == IHostShell.DESCRIPTOR && binder.pingBinder()
            }.getOrDefault(false)
            if (!descriptorOk) {
                runCatching { HostLog.w("embedded shell binder descriptor/ping invalid") }
                return false
            }
            val parsed = runCatching { IHostShell.Stub.asInterface(binder) }.getOrNull()
            if (parsed == null) {
                runCatching { HostLog.w("embedded shell binder is not IHostShell") }
                return false
            }
            expectedToken = null
            expectedTokenExpiresAtNs = 0L

            val oldBinder = shell?.asBinder()
            val oldRecipient = activeDeathRecipient
            prevToUnlink = if (oldBinder != null && oldRecipient != null && oldBinder !== binder) {
                oldBinder to oldRecipient
            } else {
                null
            }

            val recipient = IBinder.DeathRecipient {
                var cleared = false
                synchronized(lock) {
                    if (shell?.asBinder() === binder) {
                        shell = null
                        deliveredUid = -1
                        activeDeathRecipient = null
                        cleared = true
                    }
                }
                if (cleared) {
                    runCatching { HostLog.w("embedded shell binder died") }
                    notifyListeners()
                }
            }
            shell = parsed
            deliveredUid = callingUid
            activeDeathRecipient = recipient
            runCatching { binder.linkToDeath(recipient, 0) }
                .onFailure { t ->
                    runCatching { HostLog.w("embedded shell linkToDeath failed: ${t.javaClass.simpleName}") }
                }
            true
        }
        if (accepted) {
            prevToUnlink?.let { (oldBinder, oldRecipient) ->
                runCatching { oldBinder.unlinkToDeath(oldRecipient, 0) }
            }
            runCatching { HostLog.i("embedded shell binder delivered and linked") }
            notifyListeners()
        }
        return accepted
    }

    fun isAlive(): Boolean = snapshotIfAlive().first != null

    fun getShell(): IHostShell? = snapshotIfAlive().first

    fun getDeliveredUid(): Int = snapshotIfAlive().second

    private fun snapshotIfAlive(): Pair<IHostShell?, Int> {
        var deadPair: Pair<IBinder, IBinder.DeathRecipient?>? = null
        val snapshot = synchronized(lock) {
            val current = shell ?: return@synchronized (null to -1)
            val binder = current.asBinder()
            val alive = runCatching { binder.isBinderAlive && binder.pingBinder() }.getOrDefault(false)
            if (!alive) {
                deadPair = binder to activeDeathRecipient
                shell = null
                deliveredUid = -1
                activeDeathRecipient = null
                null to -1
            } else {
                current to deliveredUid
            }
        }
        deadPair?.let { (deadBinder, recipient) ->
            if (recipient != null) {
                runCatching { deadBinder.unlinkToDeath(recipient, 0) }
            }
            notifyListeners()
        }
        return snapshot
    }

    fun clear() {
        val toUnlink = synchronized(lock) {
            expectedToken = null
            expectedTokenExpiresAtNs = 0L
            val prev = shell?.asBinder()
            val recipient = activeDeathRecipient
            shell = null
            deliveredUid = -1
            activeDeathRecipient = null
            if (prev != null && recipient != null) prev to recipient else null
        }
        toUnlink?.let { (prev, recipient) ->
            runCatching { prev.unlinkToDeath(recipient, 0) }
        }
        notifyListeners()
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (listener in listeners) {
            runCatching { listener() }
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
}
