package com.qingke.desk.hosting

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

/** 一条命令的结果。 */
data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
) {
    val isSuccess: Boolean get() = exitCode == 0

    /** 给人看的一行摘要，写日志用。 */
    fun summary(maxLength: Int = 400): String {
        val text = buildString {
            append("exit=").append(exitCode)
            if (stdout.isNotBlank()) append(" | out=").append(stdout.trim())
            if (stderr.isNotBlank()) append(" | err=").append(stderr.trim())
        }
        return if (text.length <= maxLength) text else text.take(maxLength) + "…"
    }
}

/**
 * 到 [HostShellService]（Shizuku 用户服务）的客户端通道。
 *
 * 绑定是异步的，而调用方（建屏、触摸注入、启动应用）都在协程里，
 * 所以这里把"绑定"包成一次可挂起的等待：第一次调用时按需绑定，
 * 之后复用同一个 binder，直到 [close]。
 *
 * `daemon = false`：本应用进程没了，用户服务也一起没，不留残留 shell 进程。
 */
class ShellPort(
    private val context: Context,
) {
    private val hostPackageName = context.packageName
    private val clientAliveToken = Binder()
    private val component = ComponentName(hostPackageName, HostShellService::class.java.name)

    private val args: Shizuku.UserServiceArgs = Shizuku.UserServiceArgs(component)
        .daemon(false)
        // 进程名后缀，方便 `ps` 里一眼认出来是哪个服务
        .processNameSuffix("host-shell")
        // 扩展组合键注入后递增版本
        .version(12)

    @Volatile
    private var shell: IHostShell? = null

    @Volatile
    private var connection: ServiceConnection? = null
    private val bindMutex = Mutex()

    val isBound: Boolean
        get() = shell?.asBinder()?.isBinderAlive == true

    fun syncDiagnosticLoggingEnabled(enabled: Boolean) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return
        Thread(
            {
                runCatching { target.setDiagnosticLoggingEnabled(enabled) }
                    .onFailure { HostLog.w("syncDiagnosticLoggingEnabled failed: ${it.javaClass.simpleName}") }
            },
            "host-shell-diag-sync",
        ).apply {
            isDaemon = true
            start()
        }
    }

    suspend fun dumpDiagnosticLog(): String? = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return@withContext null
        runCatching { target.dumpDiagnosticLog() }.getOrNull()
    }

    suspend fun execBounded(command: String, maxOutputBytes: Int = 150_000): ShellResult = withContext(Dispatchers.IO) {
        val target = try {
            ensureBound()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            HostLog.e("bind host shell failed", t)
            return@withContext ShellResult(-1, "", "bind failed: ${t.message}")
        }

        val raw = try {
            target.execBounded(command, maxOutputBytes)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            HostLog.e("execBounded failed: $command", t)
            return@withContext ShellResult(-1, "", "execBounded failed: ${t.javaClass.simpleName}: ${t.message}")
        }

        if (raw.size < 3) {
            return@withContext ShellResult(-1, "", "malformed result: ${raw.contentToString()}")
        }
        ShellResult(
            exitCode = raw[0].toIntOrNull() ?: -1,
            stdout = raw[1],
            stderr = raw[2],
        )
    }
    /**
     * 执行一条 shell 命令。**必须在非主线程调用**（内部会切到 IO）。
     */
    suspend fun exec(command: String): ShellResult = withContext(Dispatchers.IO) {
        val target = try {
            ensureBound()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            HostLog.e("bind host shell failed", t)
            return@withContext ShellResult(-1, "", "bind failed: ${t.message}")
        }

        val raw = try {
            target.exec(command)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            HostLog.e("exec failed: $command", t)
            return@withContext ShellResult(-1, "", "exec failed: ${t.javaClass.simpleName}: ${t.message}")
        }

        if (raw.size < 3) {
            return@withContext ShellResult(-1, "", "malformed result: ${raw.contentToString()}")
        }
        ShellResult(
            exitCode = raw[0].toIntOrNull() ?: -1,
            stdout = raw[1],
            stderr = raw[2],
        )
    }

    /**
     * 以 shell（UID 2000）身份创建受信任、独立焦点的虚拟屏。
     * 失败时返回 [Display.INVALID_DISPLAY]，由调用方回退至应用内本地建屏。
     */
    suspend fun createVirtualDisplay(
        name: String,
        width: Int,
        height: Int,
        densityDpi: Int,
        surface: Surface,
    ): Int = withContext(Dispatchers.IO) {
        val target = runCatching { ensureBound() }.getOrNull() ?: return@withContext Display.INVALID_DISPLAY
        runCatching {
            target.createVirtualDisplay(name, width, height, densityDpi, surface)
        }.onFailure { t ->
            HostLog.w("shell createVirtualDisplay($name) failed: ${t.javaClass.simpleName}: ${t.message}")
        }.getOrDefault(Display.INVALID_DISPLAY)
    }

    suspend fun resizeVirtualDisplay(
        displayId: Int,
        width: Int,
        height: Int,
        densityDpi: Int,
    ): Boolean = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatching { ensureBound() }.getOrNull()
            ?: return@withContext false
        runCatching {
            target.resizeVirtualDisplay(displayId, width, height, densityDpi)
        }.onFailure { t ->
            HostLog.w("shell resizeVirtualDisplay($displayId) failed: ${t.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    suspend fun setVirtualDisplaySurface(displayId: Int, surface: Surface?): Boolean = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatching { ensureBound() }.getOrNull()
            ?: return@withContext false
        runCatching {
            target.setVirtualDisplaySurface(displayId, surface)
        }.onFailure { t ->
            HostLog.w("shell setVirtualDisplaySurface($displayId) failed: ${t.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    suspend fun releaseVirtualDisplay(displayId: Int) = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return@withContext
        runCatching {
            target.releaseVirtualDisplay(displayId)
        }.onFailure { t ->
            HostLog.w("shell releaseVirtualDisplay($displayId) failed: ${t.javaClass.simpleName}")
        }
    }

    suspend fun setHostedPackageDisplay(packageName: String, displayId: Int) = withContext(Dispatchers.IO) {
        if (packageName.isBlank()) return@withContext
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatching { ensureBound() }.getOrNull()
            ?: return@withContext
        runCatching {
            target.setHostedPackageDisplay(packageName, displayId)
        }.onFailure { t ->
            HostLog.w("shell setHostedPackageDisplay($packageName -> $displayId) failed: ${t.javaClass.simpleName}")
        }
    }

    /**
     * 零协程调度开销的 oneway Binder 触摸注入 fast-path（主线程直发，无阻塞）。
     * 若 Shizuku 用户服务尚未连接成功，返回 false 由调用方兜底。
     */
    fun injectTouchFast(
        displayId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long,
    ): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY) return false
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return false
        return runCatching {
            target.injectTouchEvent(displayId, action, x, y, downTimeMs, eventTimeMs)
            true
        }.getOrDefault(false)
    }

    /**
     * 零协程调度开销的 oneway Binder 多指触控注入 fast-path（支持双指缩放与多点触控）。
     */
    fun injectMultiTouchFast(
        displayId: Int,
        action: Int,
        pointerCount: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        downTimeMs: Long,
        eventTimeMs: Long,
    ): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY || pointerCount <= 0) return false
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return false
        return runCatching {
            target.injectMultiTouchEvent(
                displayId,
                action,
                pointerCount,
                pointerIds,
                xs,
                ys,
                downTimeMs,
                eventTimeMs,
            )
            true
        }.getOrDefault(false)
    }

    suspend fun setDisplayImePolicy(displayId: Int, imePolicy: Int): Boolean = withContext(Dispatchers.IO) {
        if (displayId <= Display.DEFAULT_DISPLAY) return@withContext false
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatching { ensureBound() }.getOrNull()
            ?: return@withContext false
        runCatching {
            target.setDisplayImePolicy(displayId, imePolicy)
        }.onFailure { t ->
            HostLog.w("shell setDisplayImePolicy($displayId, $imePolicy) failed: ${t.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    fun injectKeyFast(displayId: Int, keyCode: Int): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY) return false
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return false
        return runCatching {
            target.injectKeyEvent(displayId, keyCode)
            true
        }.getOrDefault(false)
    }

    fun injectKeyComboFast(displayId: Int, keyCode: Int, metaState: Int): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY) return false
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return false
        return runCatching {
            target.injectKeyCombo(displayId, keyCode, metaState)
            true
        }.getOrDefault(false)
    }

    suspend fun startAudioCapture(
        writePipe: ParcelFileDescriptor,
        sampleRate: Int = 48_000,
        channelCount: Int = 2,
        targetUid: Int = -1,
        targetPackage: String? = null,
    ): String = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatching { ensureBound() }.getOrNull()
            ?: return@withContext "ERR:host-shell not bound"
        runCatching {
            target.startAudioCapture(writePipe, sampleRate, channelCount, targetUid, targetPackage) ?: "ERR:null"
        }.onFailure { t ->
            HostLog.w("shell startAudioCapture failed: ${t.javaClass.simpleName}: ${t.message}")
        }.getOrElse { t -> "ERR:${t.javaClass.simpleName}:${t.message}" }
    }

    suspend fun stopAudioCapture() = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return@withContext
        runCatching {
            target.stopAudioCapture()
        }.onFailure { t ->
            HostLog.w("shell stopAudioCapture failed: ${t.javaClass.simpleName}")
        }
    }

    private suspend fun ensureBound(): IHostShell = bindMutex.withLock {
        shell?.let { cached ->
            if (cached.asBinder().isBinderAlive && cached.asBinder().pingBinder()) return@withLock cached
        }

        // 优先复用内置无线调试启动的 UID 2000 HostShellService
        EmbeddedShellBridge.getShell()?.let { embedded ->
            shell = embedded
            runCatching { embedded.setHostAppPackage(hostPackageName) }
            runCatching { embedded.bindClientToken(clientAliveToken) }
            runCatching { embedded.setDiagnosticLoggingEnabled(HostLog.isFileLoggingEnabled) }
            HostLog.i("host shell bound via embedded wireless adb bridge")
            return@withLock embedded
        }

        // ServiceConnection 的回调要在有 Looper 的线程上投递，所以绑定动作放主线程做，
        // 结果用 Deferred 接回来，调用方仍停在 IO 上等。
        val boundService = withContext(Dispatchers.Main.immediate) {
            val deferred = CompletableDeferred<IHostShell>()
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    val bound = runCatching { IHostShell.Stub.asInterface(service) }.getOrNull()
                    if (bound != null) {
                        shell = bound
                        HostLog.i("host shell connected")
                        deferred.complete(bound)
                    } else {
                        HostLog.e("host shell binder unusable")
                        deferred.completeExceptionally(IllegalStateException("binder unusable"))
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    HostLog.w("host shell disconnected")
                    shell = null
                }
            }
            connection?.let { oldConn ->
                runCatching { Shizuku.unbindUserService(args, oldConn, true) }
            }
            connection = conn
            Shizuku.bindUserService(args, conn)
            try {
                withTimeout(BIND_TIMEOUT_MS) { deferred.await() }
            } catch (t: Throwable) {
                if (connection === conn) {
                    connection = null
                    runCatching { Shizuku.unbindUserService(args, conn, true) }
                }
                throw t
            }
        }
        runCatching { boundService.setHostAppPackage(hostPackageName) }
        runCatching { boundService.bindClientToken(clientAliveToken) }
        runCatching { boundService.setDiagnosticLoggingEnabled(HostLog.isFileLoggingEnabled) }
        boundService
    }

    /** 释放远端受信任虚拟屏并断开服务连接（在独立后台线程执行，不依赖调用方协程作用域）。 */
    fun releaseDisplaysAndClose(
        displayIds: Collection<Int>,
        hostedPackages: Collection<String>,
    ) {
        val conn = connection
        val target = shell
        connection = null
        shell = null
        if (conn == null && target == null) return

        val idsSnapshot = displayIds.filter { it > Display.DEFAULT_DISPLAY }.distinct()
        val pkgsSnapshot = hostedPackages.filter { it.isNotBlank() }.distinct()

        Thread(
            {
                if (target != null && runCatching { target.asBinder().isBinderAlive }.getOrDefault(false)) {
                    for (pkg in pkgsSnapshot) {
                        runCatching { target.setHostedPackageDisplay(pkg, Display.INVALID_DISPLAY) }
                    }
                    for (id in idsSnapshot) {
                        runCatching { target.releaseVirtualDisplay(id) }
                    }
                }
                if (conn != null) {
                    runCatching { Shizuku.unbindUserService(args, conn, true) }
                        .onFailure { HostLog.w("unbind host shell: ${it.javaClass.simpleName}") }
                }
            },
            "host-shell-close",
        ).apply {
            isDaemon = true
            start()
        }
    }

    /** 断开并让远程进程退出。 */
    fun close() {
        releaseDisplaysAndClose(emptyList(), emptyList())
    }

    private companion object {
        const val BIND_TIMEOUT_MS = 15_000L
    }
}
