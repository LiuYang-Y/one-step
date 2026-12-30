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
        // 升级：v32 清理已移除的桌面视图 AIDL 接口并保持与 v29 一致的精简通道
        .version(32)

    @Volatile
    var onDisplayRootExited: ((displayId: Int, reason: String) -> Unit)? = null

    @Volatile
    var onShellUnexpectedDisconnect: (() -> Unit)? = null

    private val eventCallback = object : IHostShellEventCallback.Stub() {
        override fun onDisplayRootExited(displayId: Int, reason: String?) {
            onDisplayRootExited?.invoke(displayId, reason.orEmpty())
        }

        override fun onDesktopWhitelistAppLaunched(
            packageName: String?,
            activityName: String?,
            userId: Int,
            taskId: Int,
        ) {
            val pkg = packageName?.trim().orEmpty()
            if (pkg.isEmpty()) return
            globalDesktopInterceptListener?.invoke(pkg, activityName?.trim().orEmpty(), userId, taskId)
        }
    }

    @Volatile
    private var cachedHostImeVisible: Boolean = false

    @Volatile
    private var shell: IHostShell? = null

    @Volatile
    private var connection: ServiceConnection? = null
    private val bindMutex = Mutex()
    private val touchDispatchQueue = TouchDispatchQueue(
        threadName = "onestep-touch-dispatch",
        onDispatch = ::dispatchQueuedTouch,
    )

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

    private inline fun <T> runCatchingNonCancellation(block: () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun redactCommandForLog(command: String): String {
        val tokens = command.trim().split(WHITESPACE_REGEX)
        if (tokens.isEmpty()) return "<empty>"
        return tokens.take(2).joinToString(" ").take(64)
    }

    private fun configureRemoteShell(target: IHostShell) {
        runCatching { target.setHostAppPackage(hostPackageName) }
        runCatching { target.bindClientToken(clientAliveToken) }
        runCatching { target.setEventCallback(eventCallback) }
        runCatching { target.setDiagnosticLoggingEnabled(HostLog.isFileLoggingEnabled) }
        runCatching { target.setHostImeVisible(cachedHostImeVisible) }
        runCatching { target.setDesktopInterceptPackages(cachedDesktopInterceptPackages.toTypedArray()) }
    }

    private fun configureRemoteShellAsync(target: IHostShell) {
        Thread(
            { configureRemoteShell(target) },
            "host-shell-init-sync",
        ).apply {
            isDaemon = true
            start()
        }
    }

    suspend fun dumpDiagnosticLog(): String? = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return@withContext null
        runCatchingNonCancellation { target.dumpDiagnosticLog() }.getOrNull()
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
            HostLog.e("execBounded failed: ${redactCommandForLog(command)}", t)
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
            HostLog.e("exec failed: ${redactCommandForLog(command)}", t)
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
    ): Int = createVirtualDisplayWithPolicy(
        name = name,
        width = width,
        height = height,
        densityDpi = densityDpi,
        surface = surface,
        imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
    )

    suspend fun createVirtualDisplayWithPolicy(
        name: String,
        width: Int,
        height: Int,
        densityDpi: Int,
        surface: Surface?,
        imePolicy: Int,
    ): Int = withContext(Dispatchers.IO) {
        val target = runCatchingNonCancellation { ensureBound() }.getOrNull() ?: return@withContext Display.INVALID_DISPLAY
        runCatchingNonCancellation {
            target.createVirtualDisplayWithPolicy(name, width, height, densityDpi, surface, imePolicy)
        }.onFailure { t ->
            HostLog.w("shell createVirtualDisplayWithPolicy($name, policy=$imePolicy) failed: ${t.javaClass.simpleName}: ${t.message}")
        }.getOrDefault(Display.INVALID_DISPLAY)
    }

    suspend fun migrateDisplayTasks(
        fromDisplayId: Int,
        toDisplayId: Int,
    ): Boolean = withContext(Dispatchers.IO) {
        if (fromDisplayId <= Display.DEFAULT_DISPLAY || toDisplayId <= Display.DEFAULT_DISPLAY) {
            return@withContext false
        }
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatchingNonCancellation { ensureBound() }.getOrNull()
            ?: return@withContext false
        runCatchingNonCancellation {
            target.migrateDisplayTasks(fromDisplayId, toDisplayId)
        }.onFailure { t ->
            HostLog.w("shell migrateDisplayTasks($fromDisplayId -> $toDisplayId) failed: ${t.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    suspend fun resizeVirtualDisplay(
        displayId: Int,
        width: Int,
        height: Int,
        densityDpi: Int,
    ): Boolean = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatchingNonCancellation { ensureBound() }.getOrNull()
            ?: return@withContext false
        runCatchingNonCancellation {
            target.resizeVirtualDisplay(displayId, width, height, densityDpi)
        }.onFailure { t ->
            HostLog.w("shell resizeVirtualDisplay($displayId) failed: ${t.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    suspend fun setVirtualDisplaySurface(displayId: Int, surface: Surface?): Boolean = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatchingNonCancellation { ensureBound() }.getOrNull()
            ?: return@withContext false
        runCatchingNonCancellation {
            target.setVirtualDisplaySurface(displayId, surface)
        }.onFailure { t ->
            HostLog.w("shell setVirtualDisplaySurface($displayId) failed: ${t.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    suspend fun refreshVirtualDisplaySurface(displayId: Int): Boolean = withContext(Dispatchers.IO) {
        if (displayId <= Display.DEFAULT_DISPLAY) return@withContext false
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatchingNonCancellation { ensureBound() }.getOrNull()
            ?: return@withContext false
        runCatchingNonCancellation {
            target.refreshVirtualDisplaySurface(displayId)
        }.onFailure { t ->
            HostLog.w("shell refreshVirtualDisplaySurface($displayId) failed: ${t.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    suspend fun reclaimPackageToDisplay(
        packageName: String,
        userId: Int,
        targetDisplayId: Int,
    ): Int = withContext(Dispatchers.IO) {
        if (packageName.isBlank() || targetDisplayId <= Display.DEFAULT_DISPLAY) {
            return@withContext RECLAIM_NOT_FOUND
        }
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatchingNonCancellation { ensureBound() }.getOrNull()
            ?: return@withContext RECLAIM_NOT_FOUND
        runCatchingNonCancellation {
            target.reclaimPackageToDisplay(packageName, userId, targetDisplayId)
        }.onFailure { t ->
            HostLog.w("shell reclaimPackageToDisplay($packageName@u$userId -> $targetDisplayId) failed: ${t.javaClass.simpleName}")
        }.getOrDefault(RECLAIM_NOT_FOUND)
    }

    suspend fun ejectDisplayTasksToDefault(
        sourceDisplayId: Int,
        packageName: String,
        userId: Int,
    ): Boolean = withContext(Dispatchers.IO) {
        if (sourceDisplayId <= Display.DEFAULT_DISPLAY) return@withContext false
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatchingNonCancellation { ensureBound() }.getOrNull()
            ?: return@withContext false
        runCatchingNonCancellation {
            target.ejectDisplayTasksToDefault(sourceDisplayId, packageName, userId)
        }.onFailure { t ->
            HostLog.w("shell ejectDisplayTasksToDefault(d=$sourceDisplayId, $packageName@u$userId) failed: ${t.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    suspend fun releaseVirtualDisplay(displayId: Int) = withContext(Dispatchers.IO) {
        touchDispatchQueue.clearDisplay(displayId)
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return@withContext
        runCatchingNonCancellation {
            target.releaseVirtualDisplay(displayId)
        }.onFailure { t ->
            HostLog.w("shell releaseVirtualDisplay($displayId) failed: ${t.javaClass.simpleName}")
        }
    }

    suspend fun setHostedPackageDisplay(packageName: String, displayId: Int) = withContext(Dispatchers.IO) {
        if (packageName.isBlank()) return@withContext
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatchingNonCancellation { ensureBound() }.getOrNull()
            ?: return@withContext
        runCatchingNonCancellation {
            target.setHostedPackageDisplay(packageName, displayId)
        }.onFailure { t ->
            HostLog.w("shell setHostedPackageDisplay($packageName -> $displayId) failed: ${t.javaClass.simpleName}")
        }
    }

    private fun dispatchQueuedTouch(event: QueuedTouchEvent) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return
        runCatching {
            if (event.isSinglePointerFastPath) {
                target.injectTouchEvent(
                    event.displayId,
                    event.action,
                    event.xs[0],
                    event.ys[0],
                    event.downTimeMs,
                    event.eventTimeMs,
                )
            } else {
                target.injectMultiTouchEvent(
                    event.displayId,
                    event.action,
                    event.pointerCount,
                    event.pointerIds,
                    event.xs,
                    event.ys,
                    event.downTimeMs,
                    event.eventTimeMs,
                )
            }
        }
    }

    /**
     * 非阻塞单线程合并队列 + oneway Binder 触摸注入 fast-path：
     * UI 线程微秒级入队，高刷屏繁忙时自动合并旧 `ACTION_MOVE` 只发最新坐标，关键事件严格保序。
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
        if (shell?.asBinder()?.isBinderAlive != true) return false
        return touchDispatchQueue.enqueueSingle(displayId, action, x, y, downTimeMs, eventTimeMs)
    }

    /**
     * 非阻塞单线程合并队列 + oneway Binder 多指触控注入 fast-path（支持双指缩放与多点触控）。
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
        if (shell?.asBinder()?.isBinderAlive != true) return false
        return touchDispatchQueue.enqueueMulti(
            displayId = displayId,
            action = action,
            pointerCount = pointerCount,
            pointerIds = pointerIds,
            xs = xs,
            ys = ys,
            downTimeMs = downTimeMs,
            eventTimeMs = eventTimeMs,
        )
    }

    suspend fun setDisplayImePolicy(displayId: Int, imePolicy: Int): Boolean = withContext(Dispatchers.IO) {
        if (displayId <= Display.DEFAULT_DISPLAY) return@withContext false
        val target = shell?.takeIf { it.asBinder().isBinderAlive }
            ?: runCatchingNonCancellation { ensureBound() }.getOrNull()
            ?: return@withContext false
        runCatchingNonCancellation {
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

    fun focusVirtualDisplayFast(displayId: Int): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY) return false
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return false
        return runCatching {
            target.focusVirtualDisplay(displayId)
            true
        }.getOrDefault(false)
    }

    fun resetVirtualDisplayFocusCacheFast(): Boolean {
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return false
        return runCatching {
            target.focusVirtualDisplay(Display.INVALID_DISPLAY)
            true
        }.getOrDefault(false)
    }

    fun setHostImeVisibleFast(visible: Boolean): Boolean {
        cachedHostImeVisible = visible
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return false
        return runCatching {
            target.setHostImeVisible(visible)
            true
        }.getOrDefault(false)
    }

    fun checkHostedHomeHijackFast(): Boolean {
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return false
        return runCatching {
            target.checkHostedHomeHijack()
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
            ?: runCatchingNonCancellation { ensureBound() }.getOrNull()
            ?: return@withContext "ERR:host-shell not bound"
        runCatchingNonCancellation {
            target.startAudioCapture(writePipe, sampleRate, channelCount, targetUid, targetPackage) ?: "ERR:null"
        }.onFailure { t ->
            HostLog.w("shell startAudioCapture failed: ${t.javaClass.simpleName}: ${t.message}")
        }.getOrElse { t -> "ERR:${t.javaClass.simpleName}:${t.message}" }
    }

    suspend fun stopAudioCapture() = withContext(Dispatchers.IO) {
        val target = shell?.takeIf { it.asBinder().isBinderAlive } ?: return@withContext
        runCatchingNonCancellation {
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
            latestBoundShell = embedded
            configureRemoteShell(embedded)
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
                        latestBoundShell = bound
                        val isReconnect = !deferred.complete(bound)
                        HostLog.i(if (isReconnect) "host shell reconnected" else "host shell connected")
                        if (isReconnect) {
                            configureRemoteShellAsync(bound)
                        }
                    } else {
                        HostLog.e("host shell binder unusable")
                        deferred.completeExceptionally(IllegalStateException("binder unusable"))
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    HostLog.w("host shell disconnected")
                    val wasExpectedClose = connection == null
                    if (latestBoundShell === shell) {
                        latestBoundShell = null
                    }
                    shell = null
                    if (!wasExpectedClose) {
                        onShellUnexpectedDisconnect?.invoke()
                    }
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
        configureRemoteShell(boundService)
        boundService
    }

    /** 释放远端受信任虚拟屏并断开服务连接（在独立后台线程执行，不依赖调用方协程作用域）。 */
    fun releaseDisplaysAndClose(
        displayIds: Collection<Int>,
        hostedPackages: Collection<String>,
    ) {
        onDisplayRootExited = null
        onShellUnexpectedDisconnect = null
        touchDispatchQueue.shutdown()
        val conn = connection
        val target = shell
        connection = null
        if (latestBoundShell === target) {
            latestBoundShell = null
        }
        shell = null
        if (conn == null && target == null) return

        val idsSnapshot = displayIds.filter { it > Display.DEFAULT_DISPLAY }.distinct()
        val pkgsSnapshot = hostedPackages.filter { it.isNotBlank() }.distinct()

        Thread(
            {
                if (target != null && runCatching { target.asBinder().isBinderAlive }.getOrDefault(false)) {
                    runCatching { target.setEventCallback(null) }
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

    companion object {
        private const val BIND_TIMEOUT_MS = 15_000L
        private val WHITESPACE_REGEX = Regex("\\s+")

        @Volatile
        private var latestBoundShell: IHostShell? = null

        @Volatile
        private var cachedDesktopInterceptPackages: Set<String> = emptySet()

        @Volatile
        var globalDesktopInterceptListener: ((packageName: String, activityName: String, userId: Int, taskId: Int) -> Unit)? = null

        /** 获取进程内任意存活的 [IHostShell]（兼容内置无线调试、Root 与标准 Shizuku UserService）。 */
        fun getActiveShell(): IHostShell? {
            EmbeddedShellBridge.getShell()?.let { return it }
            return latestBoundShell?.takeIf {
                runCatching { it.asBinder().isBinderAlive && it.asBinder().pingBinder() }.getOrDefault(false)
            }
        }

        /** 进程内同步实验性桌面白名单包名到远端 HostShellService（空集合即关闭）。 */
        fun syncDesktopInterceptPackages(packages: Set<String>) {
            val clean = packages.map { it.trim().substringBefore('@') }.filter { it.isNotEmpty() }.toSet()
            cachedDesktopInterceptPackages = clean
            val active = getActiveShell() ?: return
            runCatching { active.setDesktopInterceptPackages(clean.toTypedArray()) }
                .onFailure { HostLog.w("syncDesktopInterceptPackages failed: ${it.javaClass.simpleName}") }
        }
    }
}
