package com.qingke.desk.hosting

import android.os.IBinder
import android.os.Process
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 进程内单例：持有通过内置无线调试（`app_process` + UID 2000）启动的 [IHostShell] Binder。
 *
 * 与外部 Shizuku 通道并行存在：当内置通道存活时，[ShizukuGate] 与 [ShellPort] 可直接复用它，
 * 无需设备安装外部 Shizuku 应用或弹出授权窗。
 */
object EmbeddedShellBridge {

    @Volatile
    private var shell: IHostShell? = null

    @Volatile
    private var expectedToken: String? = null

    @Volatile
    private var deliveredUid: Int = -1

    private val lock = Any()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    private val deathRecipient = IBinder.DeathRecipient {
        HostLog.w("embedded shell binder died")
        synchronized(lock) {
            shell = null
            deliveredUid = -1
        }
        notifyListeners()
    }

    /** 生成一次性的启动校验 token，供 [EmbeddedShellMain] 回传 Binder 时校验身份。 */
    fun prepareLaunchToken(): String {
        val token = UUID.randomUUID().toString()
        synchronized(lock) {
            expectedToken = token
        }
        return token
    }

    /**
     * 由 [EmbeddedShellProvider] 在收到 UID 2000/0 的回传请求时调用。
     * 校验 token 后保存 Binder 并通知监听方刷新状态。
     */
    fun onBinderDelivered(
        token: String?,
        binder: IBinder?,
        callingUid: Int = Process.SHELL_UID,
    ): Boolean {
        val iface = synchronized(lock) {
            val expected = expectedToken
            if (token.isNullOrBlank() || expected.isNullOrBlank() || token != expected) {
                runCatching { HostLog.w("embedded shell token mismatch") }
                return false
            }
            if (binder == null) {
                runCatching { HostLog.w("embedded shell delivered null binder") }
                return false
            }
            val parsed = runCatching { IHostShell.Stub.asInterface(binder) }.getOrNull()
            if (parsed == null) {
                runCatching { HostLog.w("embedded shell binder is not IHostShell") }
                return false
            }
            expectedToken = null
            shell?.asBinder()?.let { prev ->
                if (prev !== binder) {
                    runCatching { prev.unlinkToDeath(deathRecipient, 0) }
                }
            }
            shell = parsed
            deliveredUid = callingUid
            runCatching { binder.linkToDeath(deathRecipient, 0) }
            parsed
        }
        runCatching { HostLog.i("embedded shell binder delivered and linked") }
        notifyListeners()
        return iface != null
    }

    fun isAlive(): Boolean {
        val current = shell ?: return false
        val binder = current.asBinder()
        val alive = runCatching { binder.isBinderAlive && binder.pingBinder() }.getOrDefault(false)
        if (!alive) {
            synchronized(lock) {
                if (shell === current) {
                    shell = null
                }
            }
        }
        return alive
    }

    fun getShell(): IHostShell? = if (isAlive()) shell else null

    fun getDeliveredUid(): Int = if (isAlive()) deliveredUid else -1

    fun clear() {
        synchronized(lock) {
            expectedToken = null
            shell?.asBinder()?.let { prev ->
                runCatching { prev.unlinkToDeath(deathRecipient, 0) }
            }
            shell = null
            deliveredUid = -1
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
}
