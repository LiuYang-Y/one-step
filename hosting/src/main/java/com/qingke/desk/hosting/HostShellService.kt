package com.qingke.desk.hosting

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Shizuku 用户服务：**它跑在 uid 2000（shell）下，不在本应用进程里**。
 *
 * 承担三项普通应用进程无权完成的底层能力：
 * 1. **受信任独立焦点虚拟屏创建**：以 `com.android.shell`（UID 2000）身份通过 `DisplayManager`
 *    创建带 `FLAG_TRUSTED | FLAG_OWN_FOCUS | FLAG_OWN_CONTENT_ONLY` 的虚拟屏，让微信/B站/抖音等
 *    第三方应用在小窗内点击朋友圈、视频详情、设置页等二级 Activity 时天然通过系统权限与焦点校验，
 *    直接留在虚拟屏内打开而不再被系统回退到主屏（display 0）。
 * 2. **实时任务栈防逃逸兜底**：通过 `IActivityTaskManager.registerTaskStackListener` 监听任务变化，
 *    若某些 ROM 路由策略或 `singleTask` 子页面仍短暂落到 display 0（且紧压在本宿主桌面之上），
 *    在毫秒级内调用 `moveRootTaskToDisplay` 将其强制拉回对应虚拟屏小窗。
 * 3. **Shell 命令执行**：供 `am start --display`、`input -d`、`wm` 等命令复用。
 */
class HostShellService : IHostShell.Stub {

    private val injectedContext: Context?

    constructor(context: Context) : super() {
        this.injectedContext = context
        unlockHiddenApis()
    }

    constructor() : super() {
        this.injectedContext = null
        unlockHiddenApis()
    }

    private fun unlockHiddenApis() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                HiddenApiBypass.addHiddenApiExemptions("")
                Log.i(TAG, "HiddenApiBypass enabled for UID ${Process.myUid()}")
            }.onFailure { t ->
                Log.w(TAG, "HiddenApiBypass failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private class HeldDisplay(
        val virtualDisplay: VirtualDisplay,
        var surface: Surface?,
        var width: Int = 0,
        var height: Int = 0,
    )

    private data class SimpleTaskInfo(
        val taskId: Int,
        val displayId: Int,
        val packageName: String,
    )

    private val virtualDisplays = ConcurrentHashMap<Int, HeldDisplay>()
    private val hostedPackages = ConcurrentHashMap<String, Int>()
    private val recentPullBackMs = ConcurrentHashMap<Int, Long>()

    @Volatile
    private var hostAppPackage: String = "com.qingke.onestep"

    @Volatile
    private var lastBackInjectAtMs: Long = 0L

    @Volatile
    private var atmMoveTaskToFrontMethod: Method? = null

    @Volatile
    private var atmSetFocusedTaskMethod: Method? = null

    private val lastImePolicyEnsureMs = ConcurrentHashMap<Int, Long>()

    private val desiredImePolicyByDisplay = ConcurrentHashMap<Int, Int>()

    @Volatile
    private var lastFocusEnsureDisplayId: Int = Display.INVALID_DISPLAY

    @Volatile
    private var lastFocusEnsureMs: Long = 0L

    @Volatile
    private var boundClientToken: IBinder? = null

    private val clientDeathRecipient = IBinder.DeathRecipient {
        Log.i(TAG, "host client process died -> releasing all virtual displays and exiting")
        releaseAllResources()
        System.exit(0)
    }

    @Volatile
    private var cachedShellContext: Context? = null

    @Volatile
    private var atmService: Any? = null

    @Volatile
    private var atmMoveTaskMethod: Method? = null

    @Volatile
    private var atmGetTasksMethod: Method? = null

    @Volatile
    private var taskListenerRegistered: Boolean = false

    @Volatile
    private var inputManagerObj: Any? = null

    @Volatile
    private var injectInputEventMethod: Method? = null

    @Volatile
    private var motionSetDisplayIdMethod: Method? = null

    @Volatile
    private var keySetDisplayIdMethod: Method? = null

    private val inputInitAttempted = AtomicBoolean(false)

    @Volatile
    private var taskDisplayIdField: java.lang.reflect.Field? = null
    private val taskDisplayIdLookupDone = AtomicBoolean(false)

    @Volatile
    private var wmServiceObj: Any? = null

    @Volatile
    private var wmSetDisplayImePolicyMethod: Method? = null
    private val wmInitAttempted = AtomicBoolean(false)

    private val pointerPropsCache = ThreadLocal.withInitial {
        Array(MAX_POINTERS) { MotionEvent.PointerProperties() }
    }
    private val pointerCoordsCache = ThreadLocal.withInitial {
        Array(MAX_POINTERS) { MotionEvent.PointerCoords() }
    }
    private val inputInjectLock = Any()
    private val touchSanitizer = TouchStreamSanitizer()
    private val singleTouchIds = intArrayOf(0)
    private val singleTouchXs = FloatArray(1)
    private val singleTouchYs = FloatArray(1)

    @Volatile
    private var diagnosticLoggingEnabled: Boolean = false
    private val diagRingLock = Any()
    private val diagRing = ArrayDeque<String>(2048)
    private val diagTimeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)
    @Volatile
    private var lastOrphanMoveLogMs: Long = 0L

    private val containmentInitialized = AtomicBoolean(false)
    private val containmentExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "host-shell-containment").apply { isDaemon = true }
    }

    @Volatile
    private var pendingCheck: ScheduledFuture<*>? = null

    @Volatile
    private var fallbackPoller: ScheduledFuture<*>? = null

    private val checkLock = Any()

    private val audioLock = Any()
    private val audioSessionSeq = AtomicLong(0L)
    @Volatile
    private var activeAudioSessionId: Long = 0L
    @Volatile
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var audioPolicyObj: Any? = null
    @Volatile
    private var audioManagerObj: AudioManager? = null
    @Volatile
    private var audioCaptureRunning: Boolean = false
    @Volatile
    private var audioCaptureThread: Thread? = null
    @Volatile
    private var audioPipe: ParcelFileDescriptor? = null
    @Volatile
    private var audioFocusIgnoredPackage: String? = null

    // ================================================================ 1. Shell 命令通道与诊断环形日志

    private fun recordDiag(level: String, message: String, toLogcat: Boolean = true) {
        if (toLogcat) {
            when (level) {
                "W" -> Log.w(TAG, message)
                "E" -> Log.e(TAG, message)
                else -> Log.i(TAG, message)
            }
        }
        val ts = diagTimeFormat.format(LocalTime.now())
        val line = "$ts $level $message"
        synchronized(diagRingLock) {
            if (diagRing.size >= DIAG_RING_MAX_LINES) {
                diagRing.removeFirst()
            }
            diagRing.addLast(line)
        }
    }

    override fun setDiagnosticLoggingEnabled(enabled: Boolean) {
        diagnosticLoggingEnabled = enabled
        recordDiag("I", "diagLogging=$enabled")
    }

    override fun dumpDiagnosticLog(): String {
        val snapshot = synchronized(diagRingLock) { diagRing.toList() }
        if (snapshot.isEmpty()) return ""
        val selected = ArrayList<String>(snapshot.size)
        var chars = 0
        for (i in snapshot.lastIndex downTo 0) {
            val line = snapshot[i]
            val add = line.length + 1
            if (chars + add > DIAG_DUMP_MAX_CHARS && selected.isNotEmpty()) break
            selected.add(line)
            chars += add
        }
        selected.reverse()
        return selected.joinToString("\n")
    }

    override fun exec(command: String): Array<String> = execBoundedInternal(command, Int.MAX_VALUE)

    override fun execBounded(command: String, maxOutputBytes: Int): Array<String> {
        val limit = maxOutputBytes.coerceIn(4_096, EXEC_BOUNDED_MAX_CHARS)
        return execBoundedInternal(command, limit)
    }

    private fun execBoundedInternal(command: String, maxChars: Int): Array<String> {
        return try {
            val process = Runtime.getRuntime().exec(
                arrayOf(SH, "-c", command),
                arrayOf(
                    "PATH=$PATH_VALUE",
                    "ANDROID_DATA=/data",
                    "ANDROID_ROOT=/system",
                    "HOME=/data/local/tmp",
                ),
            )
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            var stdoutTotal = 0L
            var stderrTotal = 0L
            val outThread = Thread(
                Runnable {
                    runCatching {
                        process.inputStream.bufferedReader().use { reader ->
                            val buf = CharArray(4096)
                            while (true) {
                                val n = reader.read(buf)
                                if (n <= 0) break
                                stdoutTotal += n
                                val remain = maxChars - stdout.length
                                if (remain > 0) {
                                    stdout.append(buf, 0, minOf(n, remain))
                                }
                            }
                        }
                    }
                },
                "host-shell-stdout",
            )
            val errThread = Thread(
                Runnable {
                    runCatching {
                        process.errorStream.bufferedReader().use { reader ->
                            val buf = CharArray(4096)
                            while (true) {
                                val n = reader.read(buf)
                                if (n <= 0) break
                                stderrTotal += n
                                val remain = maxChars - stderr.length
                                if (remain > 0) {
                                    stderr.append(buf, 0, minOf(n, remain))
                                }
                            }
                        }
                    }
                },
                "host-shell-stderr",
            )
            outThread.start()
            errThread.start()

            val exited = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!exited) {
                process.destroyForcibly()
                stderr.append("\n[hosting] command timed out after ${TIMEOUT_SECONDS}s")
            }
            outThread.join(1000L)
            errThread.join(1000L)

            if (stdoutTotal > maxChars) {
                stdout.append("\n[truncated totalChars=$stdoutTotal limit=$maxChars]")
            }
            if (stderrTotal > maxChars) {
                stderr.append("\n[truncated totalChars=$stderrTotal limit=$maxChars]")
            }

            val exitCode = runCatching { process.exitValue() }.getOrDefault(-1)
            arrayOf(exitCode.toString(), stdout.toString(), stderr.toString())
        } catch (t: Throwable) {
            arrayOf("-1", "", "${t.javaClass.simpleName}: ${t.message}")
        }
    }

    // ================================================================ 2. 受信任虚拟屏管理

    override fun createVirtualDisplay(
        name: String,
        width: Int,
        height: Int,
        densityDpi: Int,
        surface: Surface?,
    ): Int {
        if (width <= 0 || height <= 0 || densityDpi <= 0) {
            runCatching { surface?.release() }
            return Display.INVALID_DISPLAY
        }
        val ctx = resolveShellContext()
        val dm = ctx?.let(::createShellDisplayManager)
        if (dm == null) {
            Log.w(TAG, "createVirtualDisplay: DisplayManager unavailable (ctx=$ctx)")
            System.err.println("HostShellService: DisplayManager unavailable (ctx=$ctx)")
            System.err.flush()
            runCatching { surface?.release() }
            return Display.INVALID_DISPLAY
        }

        // 严格禁止添加 VIRTUAL_DISPLAY_FLAG_PRESENTATION 与 VIRTUAL_DISPLAY_FLAG_PUBLIC：
        // 1. 携带 PRESENTATION 会让系统 MediaRouter 把虚拟屏广播成“无线投屏/电视演示屏”，
        //    导致抖音直播/视频类 App 自动把新开的虚拟屏劫持为投屏画面；
        // 2. 去掉 PUBLIC 后各虚拟屏对其它未托管应用不可见，杜绝跨槽位相互探测；
        // 3. 保留 TRUSTED + OWN_FOCUS + OWN_CONTENT_ONLY + SUPPORTS_TOUCH，确保小窗内二级页面
        //    （朋友圈/B站视频/抖音设置）仍具备完整受信任权限与独立焦点，不跳回主屏。
        val flagTiers = intArrayOf(
            // Tier 1: 隐私隔离 + 受信任 + 独立焦点（杜绝抖音直播自动投屏，同时允许小窗内二级页正常打开）
            VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                VIRTUAL_DISPLAY_FLAG_TRUSTED or
                VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED or
                VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED or
                VIRTUAL_DISPLAY_FLAG_OWN_FOCUS,
            // Tier 2: Android 13/14 兼容集（不含 OWN_FOCUS / TOUCH_FEEDBACK_DISABLED）
            VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                VIRTUAL_DISPLAY_FLAG_TRUSTED or
                VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED,
            // Tier 3: 精简 Trusted 集
            VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_TRUSTED,
        )

        val targetRefreshRate = runCatching {
            val defaultDisp = dm.getDisplay(Display.DEFAULT_DISPLAY)
            val maxSupported = defaultDisp?.supportedModes?.maxOfOrNull { it.refreshRate }
            (maxSupported ?: defaultDisp?.refreshRate ?: 120f).coerceAtLeast(60f)
        }.getOrDefault(120f)

        var created: VirtualDisplay? = null
        for ((idx, flags) in flagTiers.withIndex()) {
            created = tryCreateVd(dm, name, width, height, densityDpi, surface, flags, targetRefreshRate)
            if (created != null) {
                val id = created.display?.displayId ?: Display.INVALID_DISPLAY
                recordDiag(
                    "I",
                    "createVirtualDisplay($name) succeeded on tier=${idx + 1} flags=0x${flags.toString(16)} displayId=$id ${width}x${height}@${densityDpi} ${targetRefreshRate}Hz",
                )
                break
            }
        }

        if (created == null) {
            runCatching { surface?.release() }
            return Display.INVALID_DISPLAY
        }

        val displayId = created.display?.displayId ?: Display.INVALID_DISPLAY
        if (displayId == Display.INVALID_DISPLAY) {
            runCatching { created.release() }
            runCatching { surface?.release() }
            return Display.INVALID_DISPLAY
        }

        virtualDisplays[displayId] = HeldDisplay(created, surface, width, height)
        // 默认将虚拟屏软键盘策略设为 FALLBACK_DISPLAY (1)：在宿主主屏全宽弹出并回输到虚拟屏，
        // 避免虚拟屏无系统装饰时系统拒绝挂载 IME 窗口导致键盘无法呼出。
        val imeOk = runCatching {
            setDisplayImePolicy(displayId, DISPLAY_IME_POLICY_FALLBACK_DISPLAY)
        }.getOrDefault(false)
        System.err.println("HostShellService: createVirtualDisplay($name) -> id=$displayId imePolicyOk=$imeOk")
        System.err.flush()
        return displayId
    }

    private fun createShellDisplayManager(shellCtx: Context): DisplayManager? {
        val viaCtor = runCatching {
            val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            ctor.isAccessible = true
            ctor.newInstance(shellCtx)
        }.onFailure { t ->
            System.err.println("HostShellService: DisplayManager(Context) ctor failed: ${t.javaClass.simpleName}: ${t.message}")
            System.err.flush()
        }.getOrNull()
        if (viaCtor != null) return viaCtor
        return runCatching { shellCtx.getSystemService(DisplayManager::class.java) }.getOrNull()
    }

    private fun tryCreateVd(
        dm: DisplayManager,
        name: String,
        width: Int,
        height: Int,
        densityDpi: Int,
        surface: Surface?,
        flags: Int,
        requestedRefreshRate: Float,
    ): VirtualDisplay? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val builder = VirtualDisplayConfig.Builder(name, width, height, densityDpi)
                    .setSurface(surface)
                    .setFlags(flags)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    runCatching { builder.setRequestedRefreshRate(requestedRefreshRate) }
                }
                dm.createVirtualDisplay(builder.build())
            } else {
                dm.createVirtualDisplay(name, width, height, densityDpi, surface, flags)
            }
        } catch (t: Throwable) {
            recordDiag("W", "tryCreateVd(flags=0x${flags.toString(16)}) failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    override fun resizeVirtualDisplay(displayId: Int, width: Int, height: Int, densityDpi: Int): Boolean {
        val held = virtualDisplays[displayId] ?: return false
        if (width <= 0 || height <= 0 || densityDpi <= 0) return false
        return runCatching {
            val needRebind = shouldRebindSurfaceOnResize(held.width, held.height, width, height)
            val curSurface = held.surface
            if (needRebind && curSurface != null && curSurface.isValid) {
                held.virtualDisplay.surface = null
                held.virtualDisplay.resize(width, height, densityDpi)
                held.virtualDisplay.surface = curSurface
            } else {
                held.virtualDisplay.resize(width, height, densityDpi)
            }
            held.width = width
            held.height = height
            true
        }.getOrElse { t ->
            Log.w(TAG, "resizeVirtualDisplay($displayId) failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    override fun setVirtualDisplaySurface(displayId: Int, surface: Surface?): Boolean {
        val held = virtualDisplays[displayId] ?: run {
            runCatching { surface?.release() }
            return false
        }
        return runCatching {
            held.virtualDisplay.surface = surface
            val prev = held.surface
            held.surface = surface
            if (prev != null && prev !== surface) {
                runCatching { prev.release() }
            }
            true
        }.getOrElse { t ->
            Log.w(TAG, "setVirtualDisplaySurface($displayId) failed: ${t.javaClass.simpleName}: ${t.message}")
            runCatching { surface?.release() }
            false
        }
    }

    override fun releaseVirtualDisplay(displayId: Int) {
        touchSanitizer.clearDisplay(displayId)
        desiredImePolicyByDisplay.remove(displayId)
        lastImePolicyEnsureMs.remove(displayId)
        val held = virtualDisplays.remove(displayId) ?: return
        hostedPackages.entries.removeIf { it.value == displayId }
        runCatching { held.virtualDisplay.release() }
        runCatching { held.surface?.release() }
        if (hostedPackages.isEmpty()) {
            stopFallbackPoller()
        }
    }

    // ================================================================ 3. 防子页面逃逸任务栈守卫

    override fun setHostAppPackage(packageName: String) {
        if (packageName.isNotBlank()) {
            hostAppPackage = packageName
        }
    }

    override fun bindClientToken(clientToken: IBinder?) {
        if (clientToken == null) return
        val prev = boundClientToken
        if (prev != null && prev !== clientToken) {
            runCatching { prev.unlinkToDeath(clientDeathRecipient, 0) }
        }
        boundClientToken = clientToken
        runCatching {
            clientToken.linkToDeath(clientDeathRecipient, 0)
            Log.i(TAG, "bindClientToken linked to host death")
        }.onFailure { t ->
            Log.w(TAG, "bindClientToken linkToDeath failed: ${t.javaClass.simpleName}")
        }
    }

    override fun setHostedPackageDisplay(packageName: String, displayId: Int) {
        if (packageName.isBlank()) return
        if (displayId <= Display.DEFAULT_DISPLAY) {
            hostedPackages.remove(packageName)
            if (hostedPackages.isEmpty()) {
                stopFallbackPoller()
            }
            return
        }
        hostedPackages[packageName] = displayId
        ensureContainmentActive()
        scheduleContainmentCheck(delayMs = 30L)
    }

    private fun ensureContainmentActive() {
        if (containmentInitialized.compareAndSet(false, true)) {
            containmentExecutor.execute {
                initActivityTaskManagerAndListener()
                if (!taskListenerRegistered && hostedPackages.isNotEmpty()) {
                    startFallbackPoller()
                }
            }
        } else if (!taskListenerRegistered && hostedPackages.isNotEmpty()) {
            startFallbackPoller()
        }
    }

    private fun initActivityTaskManagerAndListener() {
        try {
            val atmClass = Class.forName("android.app.ActivityTaskManager")
            val service = atmClass.getMethod("getService").invoke(null) ?: return
            atmService = service

            // 查找 moveRootTaskToDisplay(int, int) 或旧版 moveStackToDisplay(int, int)
            atmMoveTaskMethod = service.javaClass.methods.firstOrNull { m ->
                (m.name == "moveRootTaskToDisplay" || m.name == "moveStackToDisplay") &&
                    m.parameterTypes.size == 2 &&
                    m.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    m.parameterTypes[1] == Int::class.javaPrimitiveType
            }

            atmSetFocusedTaskMethod = service.javaClass.methods.firstOrNull { m ->
                (m.name == "setFocusedRootTask" || m.name == "setFocusedStack") &&
                    m.parameterTypes.size == 1 &&
                    m.parameterTypes[0] == Int::class.javaPrimitiveType
            }

            // 查找 getTasks 重载（兼容 Android 10~17 的 1/3/4 参版本）
            atmGetTasksMethod = service.javaClass.methods
                .filter { it.name == "getTasks" && it.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType }
                .sortedBy { it.parameterTypes.size }
                .firstOrNull()

            if (atmMoveTaskMethod == null || atmGetTasksMethod == null) {
                Log.w(TAG, "ATM methods incomplete: move=$atmMoveTaskMethod getTasks=$atmGetTasksMethod")
                return
            }

            // 通过 Proxy + 真实 Binder 注册 ITaskStackListener，零轮询实时感知子页面跳转事件
            val listenerIface = Class.forName("android.app.ITaskStackListener")
            val stubClass = Class.forName("android.app.ITaskStackListener\$Stub")
            val txChanged = resolveTransactionCode(stubClass, "TRANSACTION_onTaskStackChanged")
            val txCreated = resolveTransactionCode(stubClass, "TRANSACTION_onTaskCreated")
            val txMovedToFront = resolveTransactionCode(stubClass, "TRANSACTION_onTaskMovedToFront")

            val callbackBinder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == IBinder.INTERFACE_TRANSACTION) {
                        reply?.writeString("android.app.ITaskStackListener")
                        return true
                    }
                    if ((txChanged > 0 && code == txChanged) ||
                        (txCreated > 0 && code == txCreated) ||
                        (txMovedToFront > 0 && code == txMovedToFront)
                    ) {
                        if (hostedPackages.isNotEmpty()) {
                            scheduleContainmentCheck(delayMs = 20L)
                        }
                    }
                    // ITaskStackListener 全部回调均为 oneway，统一返回 true 防止系统端报异常
                    return true
                }
            }

            val proxy = Proxy.newProxyInstance(
                listenerIface.classLoader,
                arrayOf(listenerIface),
            ) { _, method, _ ->
                when (method.name) {
                    "asBinder" -> callbackBinder
                    "equals" -> false
                    "hashCode" -> System.identityHashCode(callbackBinder)
                    "toString" -> "DeskHostTaskStackListener"
                    else -> null
                }
            }

            val registerMethod = service.javaClass.methods.firstOrNull {
                it.name == "registerTaskStackListener" && it.parameterTypes.size == 1
            }
            if (registerMethod != null) {
                registerMethod.invoke(service, proxy)
                taskListenerRegistered = true
                recordDiag("I", "registerTaskStackListener succeeded (txChanged=$txChanged txCreated=$txCreated txFront=$txMovedToFront)")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "initActivityTaskManagerAndListener failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun resolveTransactionCode(stubClass: Class<*>, fieldName: String): Int {
        return runCatching {
            val f = stubClass.getDeclaredField(fieldName)
            f.isAccessible = true
            f.getInt(null)
        }.getOrDefault(-1)
    }

    private fun scheduleContainmentCheck(delayMs: Long) {
        synchronized(checkLock) {
            pendingCheck?.cancel(false)
            pendingCheck = containmentExecutor.schedule(
                { runCatching { enforceTaskContainment() } },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun startFallbackPoller() {
        synchronized(checkLock) {
            if (fallbackPoller != null && fallbackPoller?.isCancelled == false) return
            fallbackPoller = containmentExecutor.scheduleWithFixedDelay(
                {
                    if (hostedPackages.isNotEmpty()) {
                        runCatching { enforceTaskContainment() }
                    }
                },
                200L,
                250L,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun stopFallbackPoller() {
        synchronized(checkLock) {
            fallbackPoller?.cancel(false)
            fallbackPoller = null
        }
    }

    private fun enforceTaskContainment() {
        if (hostedPackages.isEmpty()) return
        val service = atmService ?: return
        val getTasks = atmGetTasksMethod ?: return
        val moveTask = atmMoveTaskMethod ?: return

        val allTasks = queryRunningTasks(service, getTasks, 16)
        if (allTasks.isEmpty()) return

        // 按 Z 序自顶向下筛出位于主物理屏（display 0）的任务
        val display0Tasks = allTasks.filter { it.displayId == Display.DEFAULT_DISPLAY }
        if (display0Tasks.size < 2) return

        // 找到宿主桌面（com.qingke.desk）在 display 0 上的位置
        val deskIdx = display0Tasks.indexOfFirst { it.packageName == hostAppPackage }
        // 若宿主桌面不在前 4 个任务里，说明用户已切回系统桌面或其它普通应用，绝不误拦
        if (deskIdx <= 0 || deskIdx > 3) return

        // 只有压在宿主桌面之上的**所有**任务都属于当前正在小窗托管的包名时，才确认为“小窗子页面逃逸”
        val escapedTasks = display0Tasks.subList(0, deskIdx)
        val allBelongToHosted = escapedTasks.all { task ->
            val targetDisplay = hostedPackages[task.packageName]
            targetDisplay != null && targetDisplay > Display.DEFAULT_DISPLAY
        }
        if (deskIdx == 1 && !allBelongToHosted && (System.currentTimeMillis() - lastBackInjectAtMs) <= 1200L) {
            lastBackInjectAtMs = 0L
            val hostTaskId = display0Tasks[deskIdx].taskId
            bringHostTaskToFront(service, hostTaskId)
            recordDiag("I", "containment blocked HOME hijack after BACK -> restored $hostAppPackage (task=$hostTaskId)")
            return
        }
        if (!allBelongToHosted) return

        val now = System.currentTimeMillis()
        if (recentPullBackMs.size > 64) {
            val cutoff = now - PULL_BACK_COOLDOWN_MS * 10
            recentPullBackMs.entries.removeIf { it.value < cutoff }
        }
        // 自底向上依次拉回，确保最新打开的子页面（如朋友圈/视频详情/设置页）依然位于虚拟屏最顶层
        for (task in escapedTasks.asReversed()) {
            val targetDisplayId = hostedPackages[task.packageName] ?: continue
            val lastPulled = recentPullBackMs[task.taskId] ?: 0L
            if (now - lastPulled < PULL_BACK_COOLDOWN_MS) continue
            recentPullBackMs[task.taskId] = now
            runCatching {
                moveTask.invoke(service, task.taskId, targetDisplayId)
                recordDiag("I", "containment pulled escaped task=${task.taskId} (${task.packageName}) from display 0 -> display $targetDisplayId")
            }.onFailure { t ->
                recordDiag("W", "moveRootTaskToDisplay(${task.taskId} -> $targetDisplayId) failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun bringHostTaskToFront(service: Any, hostTaskId: Int) {
        val moveToFront = atmMoveTaskToFrontMethod ?: service.javaClass.methods.firstOrNull { m ->
            m.name == "moveTaskToFront" && m.parameterTypes.size >= 3
        }?.also { atmMoveTaskToFrontMethod = it }

        val moved = if (moveToFront != null) {
            runCatching {
                when (moveToFront.parameterTypes.size) {
                    5 -> {
                        moveToFront.invoke(service, null, hostAppPackage, hostTaskId, 0, null)
                        true
                    }
                    4 -> {
                        moveToFront.invoke(service, null, hostAppPackage, hostTaskId, 0)
                        true
                    }
                    3 -> {
                        moveToFront.invoke(service, hostTaskId, 0, null)
                        true
                    }
                    else -> false
                }
            }.getOrDefault(false)
        } else {
            false
        }
        if (!moved) {
            runCatching {
                Runtime.getRuntime().exec(
                    arrayOf("/system/bin/am", "start", "-f", "0x10020000", "-n", "$hostAppPackage/com.qingke.desk.onestep.MainActivity"),
                )
            }
        }
    }

    private fun queryRunningTasks(service: Any, method: Method, maxNum: Int): List<SimpleTaskInfo> {
        val raw = runCatching {
            when (method.parameterTypes.size) {
                1 -> method.invoke(service, maxNum)
                2 -> method.invoke(service, maxNum, false)
                3 -> method.invoke(service, maxNum, false, false)
                4 -> method.invoke(service, maxNum, false, false, Display.INVALID_DISPLAY)
                else -> null
            }
        }.getOrNull() as? List<*> ?: return emptyList()

        val result = ArrayList<SimpleTaskInfo>(raw.size)
        for (item in raw) {
            val info = item as? ActivityManager.RunningTaskInfo ?: continue
            val pkg = info.topActivity?.packageName ?: info.baseActivity?.packageName ?: continue
            val taskId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.taskId else @Suppress("DEPRECATION") info.id
            val displayId = extractTaskDisplayId(info)
            result.add(SimpleTaskInfo(taskId = taskId, displayId = displayId, packageName = pkg))
        }
        return result
    }

    private fun extractTaskDisplayId(info: ActivityManager.RunningTaskInfo): Int {
        if (taskDisplayIdLookupDone.compareAndSet(false, true)) {
            taskDisplayIdField = runCatching {
                info.javaClass.getField("displayId")
            }.getOrElse {
                runCatching {
                    var cls: Class<*>? = info.javaClass
                    var found: java.lang.reflect.Field? = null
                    while (cls != null) {
                        val f = runCatching { cls.getDeclaredField("displayId") }.getOrNull()
                        if (f != null) {
                            f.isAccessible = true
                            found = f
                            break
                        }
                        cls = cls.superclass
                    }
                    found
                }.getOrNull()
            }
        }
        return runCatching {
            taskDisplayIdField?.getInt(info) ?: Display.DEFAULT_DISPLAY
        }.getOrDefault(Display.DEFAULT_DISPLAY)
    }

    // ================================================================ 4. 实时触摸与按键注入（Binder InputManager）

    override fun injectTouchEvent(
        displayId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long,
    ) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        if ((action and MotionEvent.ACTION_MASK) == MotionEvent.ACTION_DOWN) {
            ensureVirtualDisplayFocusedAsync(displayId)
        }
        ensureInputInjectorReady()
        val im = inputManagerObj ?: return
        val inject = injectInputEventMethod ?: return

        synchronized(inputInjectLock) {
            singleTouchIds[0] = 0
            singleTouchXs[0] = x
            singleTouchYs[0] = y
            val trace = touchSanitizer.sanitizeWithTrace(
                displayId = displayId,
                action = action,
                pointerCount = 1,
                pointerIds = singleTouchIds,
                xs = singleTouchXs,
                ys = singleTouchYs,
                downTimeMs = downTimeMs,
                eventTimeMs = eventTimeMs,
            )
            if (trace.events.isEmpty()) {
                logSkippedTouch(displayId, action, 1, x, y, downTimeMs, eventTimeMs, trace.note)
                return
            }
            for (sanitized in trace.events) {
                val res = injectSanitizedMotionEvent(displayId, im, inject, sanitized)
                logInjectedTouch(displayId, action, sanitized, trace.note, res)
            }
        }
    }

    override fun injectMultiTouchEvent(
        displayId: Int,
        action: Int,
        pointerCount: Int,
        pointerIds: IntArray?,
        xs: FloatArray?,
        ys: FloatArray?,
        downTimeMs: Long,
        eventTimeMs: Long,
    ) {
        if (displayId <= Display.DEFAULT_DISPLAY || pointerCount <= 0) return
        if (pointerIds == null || xs == null || ys == null) return
        if ((action and MotionEvent.ACTION_MASK) == MotionEvent.ACTION_DOWN) {
            ensureVirtualDisplayFocusedAsync(displayId)
        }

        ensureInputInjectorReady()
        val im = inputManagerObj ?: return
        val inject = injectInputEventMethod ?: return

        synchronized(inputInjectLock) {
            val trace = touchSanitizer.sanitizeWithTrace(
                displayId = displayId,
                action = action,
                pointerCount = pointerCount,
                pointerIds = pointerIds,
                xs = xs,
                ys = ys,
                downTimeMs = downTimeMs,
                eventTimeMs = eventTimeMs,
            )
            if (trace.events.isEmpty()) {
                logSkippedTouch(displayId, action, pointerCount, xs[0], ys[0], downTimeMs, eventTimeMs, trace.note)
                return
            }
            for (sanitized in trace.events) {
                val res = injectSanitizedMotionEvent(displayId, im, inject, sanitized)
                logInjectedTouch(displayId, action, sanitized, trace.note, res)
            }
        }
    }

    private fun logSkippedTouch(
        displayId: Int,
        rawAction: Int,
        pointerCount: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long,
        note: String?,
    ) {
        if (!diagnosticLoggingEnabled) return
        val masked = rawAction and MotionEvent.ACTION_MASK
        if (masked == MotionEvent.ACTION_MOVE) {
            if (note == null) return
            val now = SystemClock.uptimeMillis()
            if (now - lastOrphanMoveLogMs < 500L) return
            lastOrphanMoveLogMs = now
        }
        recordDiag(
            "W",
            "[SHELL_TOUCH] d=$displayId raw=${actionName(rawAction)} emitted=NONE ptrs=$pointerCount pos=(${fmtCoord(x)},${fmtCoord(y)}) downMs=$downTimeMs evtMs=$eventTimeMs note=${note ?: "-"}",
            toLogcat = false,
        )
    }

    private fun logInjectedTouch(
        displayId: Int,
        rawAction: Int,
        sanitized: SanitizedTouchEvent,
        note: String?,
        injected: Boolean?,
    ) {
        val maskedSanitized = sanitized.action and MotionEvent.ACTION_MASK
        val isNormalMove = maskedSanitized == MotionEvent.ACTION_MOVE && note == null && injected == true
        if (!diagnosticLoggingEnabled) {
            if (injected != true) {
                recordDiag(
                    "W",
                    "[SHELL_TOUCH] d=$displayId raw=${actionName(rawAction)} emitted=${actionName(sanitized.action)} res=$injected note=${note ?: "-"}",
                )
            }
            return
        }
        if (isNormalMove) return
        val x = sanitized.xs.firstOrNull() ?: 0f
        val y = sanitized.ys.firstOrNull() ?: 0f
        recordDiag(
            if (injected == true) "I" else "W",
            "[SHELL_TOUCH] d=$displayId raw=${actionName(rawAction)} emitted=${actionName(sanitized.action)} ptrs=${sanitized.pointerIds.size} pos=(${fmtCoord(x)},${fmtCoord(y)}) downMs=${sanitized.downTimeMs} evtMs=${sanitized.eventTimeMs} dt=${sanitized.eventTimeMs - sanitized.downTimeMs}ms setDisp=${motionSetDisplayIdMethod != null} res=$injected note=${note ?: "-"}",
            toLogcat = false,
        )
    }

    private fun actionName(action: Int): String = when (action and MotionEvent.ACTION_MASK) {
        MotionEvent.ACTION_DOWN -> "DOWN"
        MotionEvent.ACTION_UP -> "UP"
        MotionEvent.ACTION_MOVE -> "MOVE"
        MotionEvent.ACTION_CANCEL -> "CANCEL"
        MotionEvent.ACTION_POINTER_DOWN -> "PTR_DOWN(${(action and MotionEvent.ACTION_POINTER_INDEX_MASK) ushr MotionEvent.ACTION_POINTER_INDEX_SHIFT})"
        MotionEvent.ACTION_POINTER_UP -> "PTR_UP(${(action and MotionEvent.ACTION_POINTER_INDEX_MASK) ushr MotionEvent.ACTION_POINTER_INDEX_SHIFT})"
        else -> "ACT($action)"
    }

    private fun fmtCoord(v: Float): String = String.format(Locale.ROOT, "%.1f", v)

    private fun injectSanitizedMotionEvent(
        displayId: Int,
        im: Any,
        inject: Method,
        sanitized: SanitizedTouchEvent,
    ): Boolean? {
        val count = sanitized.pointerIds.size.coerceIn(1, MAX_POINTERS)
        val props = pointerPropsCache.get() ?: return false
        val coords = pointerCoordsCache.get() ?: return false
        for (i in 0 until count) {
            props[i].clear()
            props[i].id = sanitized.pointerIds[i]
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER
            coords[i].clear()
            coords[i].x = sanitized.xs[i]
            coords[i].y = sanitized.ys[i]
            coords[i].pressure = 1.0f
            coords[i].size = 1.0f
        }
        val event = MotionEvent.obtain(
            sanitized.downTimeMs,
            sanitized.eventTimeMs,
            sanitized.action,
            count,
            props,
            coords,
            0,
            0,
            1.0f,
            1.0f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
        return try {
            motionSetDisplayIdMethod?.invoke(event, displayId)
            (inject.invoke(im, event, INJECT_INPUT_EVENT_MODE_ASYNC) as? Boolean)
        } catch (t: Throwable) {
            recordDiag("W", "injectSanitizedMotionEvent(d=$displayId, action=${sanitized.action}, n=$count) failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        } finally {
            event.recycle()
        }
    }

    private fun ensureVirtualDisplayFocusedNow(displayId: Int) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        runCatching {
            if (atmService == null) {
                initActivityTaskManagerAndListener()
            }
            val service = atmService
            val getTasks = atmGetTasksMethod
            val setFocused = atmSetFocusedTaskMethod
            if (service != null && getTasks != null && setFocused != null) {
                val targetTask = queryRunningTasks(service, getTasks, 16)
                    .firstOrNull { it.displayId == displayId }
                if (targetTask != null) {
                    setFocused.invoke(service, targetTask.taskId)
                }
            }
        }
    }

    private fun ensureVirtualDisplayFocusedAsync(displayId: Int) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        val now = SystemClock.uptimeMillis()
        if (lastFocusEnsureDisplayId == displayId && now - lastFocusEnsureMs < 250L) return
        lastFocusEnsureDisplayId = displayId
        lastFocusEnsureMs = now
        containmentExecutor.execute {
            runCatching {
                ensureVirtualDisplayFocusedNow(displayId)
                val lastImeMs = lastImePolicyEnsureMs[displayId] ?: 0L
                if (now - lastImeMs > 5000L) {
                    lastImePolicyEnsureMs[displayId] = now
                    val policy = desiredImePolicyByDisplay[displayId] ?: DISPLAY_IME_POLICY_FALLBACK_DISPLAY
                    setDisplayImePolicy(displayId, policy)
                }
            }
        }
    }

    override fun setDisplayImePolicy(displayId: Int, imePolicy: Int): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY) return false
        if (wmInitAttempted.compareAndSet(false, true)) {
            val resolvedWm = runCatching {
                val wmgClass = Class.forName("android.view.WindowManagerGlobal")
                wmgClass.getMethod("getWindowManagerService").invoke(null)
            }.getOrNull() ?: runCatching {
                val smClass = Class.forName("android.os.ServiceManager")
                val binder = smClass.getMethod("getService", String::class.java).invoke(null, "window") as? IBinder
                    ?: return@runCatching null
                val stubClass = Class.forName("android.view.IWindowManager\$Stub")
                stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            }.getOrNull()

            if (resolvedWm != null) {
                wmServiceObj = resolvedWm
                wmSetDisplayImePolicyMethod = resolvedWm.javaClass.methods.firstOrNull { m ->
                    m.name == "setDisplayImePolicy" &&
                        m.parameterTypes.size == 2 &&
                        m.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        m.parameterTypes[1] == Int::class.javaPrimitiveType
                }
            }
        }
        val wmService = wmServiceObj ?: return false
        val setPolicy = wmSetDisplayImePolicyMethod ?: return false
        return try {
            setPolicy.invoke(wmService, displayId, imePolicy)
            desiredImePolicyByDisplay[displayId] = imePolicy
            lastImePolicyEnsureMs[displayId] = SystemClock.uptimeMillis()
            recordDiag("I", "setDisplayImePolicy(d=$displayId, policy=$imePolicy) succeeded")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "setDisplayImePolicy(d=$displayId, policy=$imePolicy) failed: ${t.javaClass.simpleName}: ${t.message}")
            System.err.println("HostShellService: setDisplayImePolicy(d=$displayId, policy=$imePolicy) failed: ${t.javaClass.simpleName}: ${t.message}")
            System.err.flush()
            false
        }
    }

    override fun injectKeyEvent(displayId: Int, keyCode: Int) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            lastBackInjectAtMs = System.currentTimeMillis()
        }
        if (keyCode == KeyEvent.KEYCODE_PASTE ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_DEL ||
            keyCode == KeyEvent.KEYCODE_FORWARD_DEL
        ) {
            ensureVirtualDisplayFocusedNow(displayId)
        }
        if (diagnosticLoggingEnabled) {
            recordDiag("I", "injectKeyEvent(d=$displayId, key=$keyCode)")
        }
        ensureInputInjectorReady()
        val im = inputManagerObj
        val inject = injectInputEventMethod
        val setDisp = keySetDisplayIdMethod
        if (im == null || inject == null || setDisp == null) {
            runCatching {
                Runtime.getRuntime().exec(arrayOf("/system/bin/input", "-d", displayId.toString(), "keyevent", keyCode.toString()))
            }.onFailure { t ->
                Log.w(TAG, "fallback input keyevent(d=$displayId, key=$keyCode) failed: ${t.javaClass.simpleName}")
            }
            return
        }
        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
        runCatching {
            setDisp.invoke(downEvent, displayId)
            inject.invoke(im, downEvent, INJECT_INPUT_EVENT_MODE_ASYNC)
        }.onFailure { t ->
            Log.w(TAG, "injectKeyEvent DOWN(d=$displayId, key=$keyCode) failed: ${t.javaClass.simpleName}")
        }
        SystemClock.sleep(10L)
        val upTime = downTime + 12L
        val upEvent = KeyEvent(downTime, upTime, KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
        runCatching {
            setDisp.invoke(upEvent, displayId)
            inject.invoke(im, upEvent, INJECT_INPUT_EVENT_MODE_ASYNC)
        }.onFailure { t ->
            Log.w(TAG, "injectKeyEvent UP(d=$displayId, key=$keyCode) failed: ${t.javaClass.simpleName}")
        }
    }

    override fun injectKeyCombo(displayId: Int, keyCode: Int, metaState: Int) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        ensureVirtualDisplayFocusedNow(displayId)
        if (diagnosticLoggingEnabled) {
            recordDiag("I", "injectKeyCombo(d=$displayId, key=$keyCode, meta=0x${metaState.toString(16)})")
        }
        ensureInputInjectorReady()
        val im = inputManagerObj
        val inject = injectInputEventMethod
        val setDisp = keySetDisplayIdMethod
        val hasCtrl = (metaState and KeyEvent.META_CTRL_ON) != 0
        if (im == null || inject == null || setDisp == null) {
            if (hasCtrl) {
                runCatching {
                    Runtime.getRuntime().exec(
                        arrayOf(
                            "/system/bin/input",
                            "-d",
                            displayId.toString(),
                            "keycombination",
                            KeyEvent.KEYCODE_CTRL_LEFT.toString(),
                            keyCode.toString(),
                        ),
                    )
                }.onFailure { t ->
                    Log.w(TAG, "fallback input keycombination(d=$displayId, key=$keyCode) failed: ${t.javaClass.simpleName}")
                }
            }
            return
        }
        val effectiveMeta = if (hasCtrl) metaState or KeyEvent.META_CTRL_LEFT_ON else metaState
        val downTime = SystemClock.uptimeMillis()
        fun send(t: Long, action: Int, code: Int, meta: Int) {
            val ev = KeyEvent(downTime, t, action, code, 0, meta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            runCatching {
                setDisp.invoke(ev, displayId)
                inject.invoke(im, ev, INJECT_INPUT_EVENT_MODE_ASYNC)
            }.onFailure { err ->
                Log.w(TAG, "injectKeyCombo(d=$displayId, key=$code, act=$action) failed: ${err.javaClass.simpleName}")
            }
        }
        if (hasCtrl) {
            send(downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        }
        send(downTime + 2L, KeyEvent.ACTION_DOWN, keyCode, effectiveMeta)
        SystemClock.sleep(10L)
        val upTime = downTime + 12L
        send(upTime, KeyEvent.ACTION_UP, keyCode, effectiveMeta)
        if (hasCtrl) {
            send(upTime + 2L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0)
        }
    }

    private fun ensureInputInjectorReady() {
        if (!inputInitAttempted.compareAndSet(false, true)) return
        unlockHiddenApis()
        try {
            // Android 14+ 使用 InputManagerGlobal.getInstance()，旧版回退 InputManager.getInstance()
            val imInstance = runCatching {
                val imgClass = Class.forName("android.hardware.input.InputManagerGlobal")
                imgClass.getMethod("getInstance").invoke(null)
            }.getOrNull() ?: runCatching {
                val imClass = Class.forName("android.hardware.input.InputManager")
                imClass.getMethod("getInstance").invoke(null)
            }.getOrNull()

            if (imInstance != null) {
                val injectMethod = imInstance.javaClass.methods.firstOrNull { m ->
                    m.name == "injectInputEvent" &&
                        m.parameterTypes.size == 2 &&
                        InputEvent::class.java.isAssignableFrom(m.parameterTypes[0]) &&
                        m.parameterTypes[1] == Int::class.javaPrimitiveType
                }
                if (injectMethod != null) {
                    inputManagerObj = imInstance
                    injectInputEventMethod = injectMethod
                }
            }

            motionSetDisplayIdMethod = runCatching {
                MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            }.getOrNull()
            keySetDisplayIdMethod = runCatching {
                KeyEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            }.getOrNull()

            recordDiag(
                "I",
                "InputInjector ready: im=${inputManagerObj?.javaClass?.simpleName} inject=${injectInputEventMethod != null} setDisplayId=${motionSetDisplayIdMethod != null} keySetDisplayId=${keySetDisplayIdMethod != null}",
            )
        } catch (t: Throwable) {
            Log.w(TAG, "ensureInputInjectorReady failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    // ================================================================ 4B. 系统内录音频采集（AudioPolicy Loopback / REMOTE_SUBMIX -> Pipe）

    private data class CapturedAudioHandle(
        val record: AudioRecord,
        val policy: Any? = null,
        val audioManager: AudioManager? = null,
    )

    override fun startAudioCapture(
        writePipe: ParcelFileDescriptor?,
        sampleRate: Int,
        channelCount: Int,
        targetUid: Int,
        targetPackage: String?,
    ): String {
        if (writePipe == null) return "ERR:writePipe null"
        unlockHiddenApis()
        stopAudioCapture()
        val rate = sampleRate.coerceIn(16_000, 48_000)
        val chCount = if (channelCount == 1) 1 else 2

        val errors = StringBuilder()
        val handle = buildAudioPolicyLoopbackRecord(rate, chCount, targetUid, errors)
            ?: if (targetUid <= 0) buildRemoteSubmixRecord(rate, chCount, errors) else null

        if (handle == null || handle.record.state != AudioRecord.STATE_INITIALIZED) {
            releaseCapturedAudioHandle(handle)
            runCatching { writePipe.close() }
            val msg = "ERR:${errors.toString().ifBlank { "init failed" }}"
            Log.w(TAG, "startAudioCapture(uid=$targetUid) failed: $msg")
            return msg
        }

        try {
            handle.record.startRecording()
        } catch (t: Throwable) {
            val msg = "ERR:startRecording:${t.javaClass.simpleName}:${t.message}"
            Log.w(TAG, "startAudioCapture $msg")
            releaseCapturedAudioHandle(handle)
            runCatching { writePipe.close() }
            return msg
        }

        // 双音区并发防互停：仅针对当前副屏应用临时忽略音频焦点抢占，使主屏 QQ 音乐不被抖音打断；停止/切应用/进程退出时立刻还原
        val cleanPkg = targetPackage?.trim()?.takeIf { it.matches(SAFE_PKG_REGEX) }
        if (targetUid > 0 && cleanPkg != null) {
            runCatching {
                exec("/system/bin/cmd appops set $cleanPkg TAKE_AUDIO_FOCUS ignore >/dev/null 2>&1")
                audioFocusIgnoredPackage = cleanPkg
            }
        }

        val mySessionId = synchronized(audioLock) {
            val nextId = audioSessionSeq.incrementAndGet()
            activeAudioSessionId = nextId
            audioRecord = handle.record
            audioPolicyObj = handle.policy
            audioManagerObj = handle.audioManager
            audioPipe = writePipe
            audioCaptureRunning = true
            nextId
        }

        val chunkBytes = (rate / 50) * chCount * 2 // 20ms PCM 块（48kHz立体声 = 3840 bytes）
        val worker = Thread(
            {
                val buf = ByteArray(chunkBytes)
                val out = ParcelFileDescriptor.AutoCloseOutputStream(writePipe)
                try {
                    while (audioCaptureRunning && activeAudioSessionId == mySessionId) {
                        val read = handle.record.read(buf, 0, buf.size)
                        if (read > 0) {
                            out.write(buf, 0, read)
                        } else if (read < 0) {
                            Log.w(TAG, "AudioRecord.read returned $read -> stopping capture")
                            break
                        }
                    }
                } catch (t: Throwable) {
                    if (audioCaptureRunning && activeAudioSessionId == mySessionId) {
                        Log.i(TAG, "audio capture pipe closed: ${t.javaClass.simpleName}")
                    }
                } finally {
                    runCatching { out.close() }
                    stopAudioCaptureInternal(expectedSessionId = mySessionId)
                }
            },
            "host-shell-audio-capture",
        ).apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
        }
        audioCaptureThread = worker
        worker.start()
        val mode = when {
            handle.policy != null && targetUid > 0 -> "AudioPolicy:UID=$targetUid"
            handle.policy != null -> "AudioPolicy:ALL"
            else -> "REMOTE_SUBMIX"
        }
        Log.i(TAG, "startAudioCapture succeeded: ${rate}Hz ch=$chCount chunk=${chunkBytes}B mode=$mode")
        return "OK:$mode"
    }

    override fun stopAudioCapture() {
        stopAudioCaptureInternal(expectedSessionId = null)
    }

    private fun stopAudioCaptureInternal(expectedSessionId: Long?) {
        val handle: CapturedAudioHandle?
        val pipe: ParcelFileDescriptor?
        val prevFocusPkg: String?
        synchronized(audioLock) {
            if (expectedSessionId != null && activeAudioSessionId != expectedSessionId) {
                return
            }
            activeAudioSessionId = audioSessionSeq.incrementAndGet()
            audioCaptureRunning = false
            handle = audioRecord?.let { CapturedAudioHandle(it, audioPolicyObj, audioManagerObj) }
            audioRecord = null
            audioPolicyObj = null
            audioManagerObj = null
            pipe = audioPipe
            audioPipe = null
            audioCaptureThread = null
            prevFocusPkg = audioFocusIgnoredPackage
            audioFocusIgnoredPackage = null
        }
        releaseCapturedAudioHandle(handle)
        runCatching { pipe?.close() }
        if (!prevFocusPkg.isNullOrBlank()) {
            runCatching {
                exec("/system/bin/cmd appops set $prevFocusPkg TAKE_AUDIO_FOCUS default >/dev/null 2>&1")
            }
        }
    }

    private fun releaseCapturedAudioHandle(handle: CapturedAudioHandle?) {
        if (handle == null) return
        runCatching { handle.record.stop() }
        runCatching { handle.record.release() }
        val policy = handle.policy
        val am = handle.audioManager
        if (policy != null && am != null) {
            runCatching {
                val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                val unreg = am.javaClass.methods.firstOrNull { m ->
                    (m.name == "unregisterAudioPolicy" || m.name == "unregisterAudioPolicyAsync") &&
                        m.parameterTypes.size == 1 &&
                        m.parameterTypes[0].isAssignableFrom(policyClass)
                }
                unreg?.invoke(am, policy)
            }.onFailure { t ->
                Log.w(TAG, "unregisterAudioPolicy failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    /**
     * 构造归属为 `com.android.shell`（UID 2000）的 Audio Context（参考 scrcpy FakeContext）：
     * Android 12~17 的 AudioFlinger 强校验 `AttributionSource(uid, packageName)`，
     * Shizuku 用户服务进程默认的 opPackageName 为宿主包名，与 UID 2000 冲突会导致
     * `UnsupportedOperationException: Cannot create AudioRecord`。
     */
    private fun buildShellAudioContext(base: Context): Context = buildShellFakeContext(base)

    private fun buildShellFakeContext(base: Context): Context {
        val targetPkg = if (Process.myUid() == 0) "android" else "com.android.shell"
        return object : ContextWrapper(base) {
            override fun getPackageName(): String = targetPkg
            override fun getOpPackageName(): String = targetPkg
            override fun getAttributionTag(): String? = null
            override fun getApplicationContext(): Context = this
            override fun getAttributionSource(): AttributionSource {
                return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AttributionSource.Builder(Process.myUid())
                        .setPackageName(targetPkg)
                        .build()
                } else {
                    super.getAttributionSource()
                }
            }
        }
    }

    /**
     * 主路径（Android 11~17 UID 2000 标准方案）：
     * 利用 `com.android.shell` 自带的 `MODIFY_AUDIO_ROUTING + CAPTURE_AUDIO_OUTPUT` 权限，
     * 通过 `AudioPolicy + AudioMix(ROUTE_FLAG_LOOP_BACK)` 动态注册 48kHz 立体声系统回环混音，
     * 并用归属 `com.android.shell` 的 `AttributionSource` 创建 `AudioRecord` 捕获音频，零弹窗、真有声。
     */
    @SuppressLint("MissingPermission")
    private fun buildAudioPolicyLoopbackRecord(
        sampleRate: Int,
        channelCount: Int,
        targetUid: Int,
        errors: StringBuilder,
    ): CapturedAudioHandle? {
        val rawCtx = resolveShellContext() ?: run {
            errors.append("shellCtx=null; ")
            return null
        }
        val ctx = buildShellAudioContext(rawCtx)
        val am = ctx.getSystemService(AudioManager::class.java) ?: run {
            errors.append("AudioManager=null; ")
            return null
        }

        val outChannelMask = if (channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val inChannelMask = if (channelCount == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val mixFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(outChannelMask)
            .build()
        val recordFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(inChannelMask)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, inChannelMask, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(sampleRate * channelCount * 2 / 25)
        val bufferBytes = (minBuf * 2).coerceAtLeast(7_680)

        // 优先 ROUTE_FLAG_LOOP_BACK (0x2：声音专走投屏接收端，避免手机+平板双重回声)，失败再试 LOOP_BACK_RENDER (0x3)
        for (routeFlags in intArrayOf(AUDIO_MIX_ROUTE_FLAG_LOOP_BACK, AUDIO_MIX_ROUTE_FLAG_LOOP_BACK_RENDER)) {
            var registeredPolicy: Any? = null
            try {
                val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
                val ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
                val ruleBuilder = ruleBuilderClass.getDeclaredConstructor().newInstance()
                val addRuleMethod = ruleBuilderClass.getMethod(
                    "addRule",
                    AudioAttributes::class.java,
                    Int::class.javaPrimitiveType,
                )
                val usages = intArrayOf(
                    AudioAttributes.USAGE_MEDIA,
                    AudioAttributes.USAGE_GAME,
                    AudioAttributes.USAGE_UNKNOWN,
                    AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
                    AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
                    AudioAttributes.USAGE_ASSISTANT,
                )
                for (u in usages) {
                    val attr = AudioAttributes.Builder().setUsage(u).build()
                    addRuleMethod.invoke(ruleBuilder, attr, AUDIO_MIXING_RULE_MATCH_ATTRIBUTE_USAGE)
                }
                // 按应用 UID 精准分离音频：仅匹配副屏托管应用的 UID，主屏 QQ 音乐/系统导航继续走本机扬声器
                if (targetUid > 0) {
                    ruleBuilderClass.getMethod(
                        "addMixRule",
                        Int::class.javaPrimitiveType,
                        Any::class.java,
                    ).invoke(ruleBuilder, AUDIO_MIXING_RULE_MATCH_UID, Integer.valueOf(targetUid))
                }
                // 注意：绝不能调用 allowPrivilegedPlaybackCapture(true)，AOSP 硬编码限制其采样率不得超过 16kHz 单声道！
                val mixingRule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder)

                val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
                val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
                val mixBuilder = mixBuilderClass.getDeclaredConstructor(ruleClass).newInstance(mixingRule)
                mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, mixFormat)
                mixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, routeFlags)
                val audioMix = mixBuilderClass.getMethod("build").invoke(mixBuilder)

                val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                val policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
                val policyBuilder = policyBuilderClass.getDeclaredConstructor(Context::class.java).newInstance(ctx)
                policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, audioMix)
                runCatching {
                    val mainLooper = Looper.getMainLooper()
                    if (mainLooper != null) {
                        policyBuilderClass.getMethod("setLooper", Looper::class.java).invoke(policyBuilder, mainLooper)
                    }
                }
                val policy = policyBuilderClass.getMethod("build").invoke(policyBuilder)

                val registerMethod = am.javaClass.getMethod("registerAudioPolicy", policyClass)
                val status = registerMethod.invoke(am, policy) as? Int ?: -1
                if (status != 0) {
                    errors.append("AP(f=$routeFlags)reg=$status; ")
                    Log.w(TAG, "registerAudioPolicy(routeFlags=$routeFlags) returned status=$status")
                    continue
                }
                registeredPolicy = policy

                // 方式 A：显式携带 shell AttributionSource Context + mix registration tag 创建 AudioRecord（最稳）
                val mixReg = runCatching { mixClass.getMethod("getRegistration").invoke(audioMix) as? String }.getOrNull()
                val explicitRecord = if (!mixReg.isNullOrBlank()) {
                    runCatching {
                        val attrBuilder = AudioAttributes.Builder()
                        AudioAttributes.Builder::class.java
                            .getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType)
                            .invoke(attrBuilder, MediaRecorder.AudioSource.REMOTE_SUBMIX)
                        AudioAttributes.Builder::class.java
                            .getMethod("addTag", String::class.java)
                            .invoke(attrBuilder, "addr=$mixReg")
                        val attrs = attrBuilder.build()

                        val recBuilder = AudioRecord.Builder()
                            .setAudioFormat(recordFormat)
                            .setBufferSizeInBytes(bufferBytes)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            recBuilder.setContext(ctx)
                        }
                        AudioRecord.Builder::class.java
                            .getMethod("setAudioAttributes", AudioAttributes::class.java)
                            .invoke(recBuilder, attrs)
                        recBuilder.build()
                    }.onFailure { t ->
                        val d = t.cause?.let { "${it.javaClass.simpleName}:${it.message}" } ?: "${t.javaClass.simpleName}:${t.message}"
                        errors.append("AP(f=$routeFlags)explicit=$d; ")
                    }.getOrNull()
                } else {
                    null
                }
                if (explicitRecord != null && explicitRecord.state == AudioRecord.STATE_INITIALIZED) {
                    Log.i(TAG, "buildAudioPolicyLoopbackRecord(explicit) succeeded (routeFlags=$routeFlags reg=$mixReg)")
                    return CapturedAudioHandle(record = explicitRecord, policy = policy, audioManager = am)
                }
                runCatching { explicitRecord?.release() }

                // 方式 B：回退 AudioPolicy.createAudioRecordSink(audioMix)
                val createSinkMethod = policyClass.getMethod("createAudioRecordSink", mixClass)
                val record = createSinkMethod.invoke(policy, audioMix) as? AudioRecord
                if (record != null && record.state == AudioRecord.STATE_INITIALIZED) {
                    Log.i(TAG, "buildAudioPolicyLoopbackRecord(sink) succeeded (routeFlags=$routeFlags)")
                    return CapturedAudioHandle(record = record, policy = policy, audioManager = am)
                }
                errors.append("AP(f=$routeFlags)sinkState=${record?.state}; ")
                runCatching { record?.release() }
                runCatching {
                    val unreg = am.javaClass.methods.firstOrNull { m ->
                        (m.name == "unregisterAudioPolicy" || m.name == "unregisterAudioPolicyAsync") &&
                            m.parameterTypes.size == 1 &&
                            m.parameterTypes[0].isAssignableFrom(policyClass)
                    }
                    unreg?.invoke(am, registeredPolicy)
                }
            } catch (t: Throwable) {
                val detail = t.cause?.let { "${it.javaClass.simpleName}:${it.message}" } ?: "${t.javaClass.simpleName}:${t.message}"
                errors.append("AP(f=$routeFlags)=$detail; ")
                Log.w(TAG, "buildAudioPolicyLoopbackRecord(routeFlags=$routeFlags) failed: $detail")
                if (registeredPolicy != null) {
                    runCatching {
                        val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                        val unreg = am.javaClass.methods.firstOrNull { m ->
                            (m.name == "unregisterAudioPolicy" || m.name == "unregisterAudioPolicyAsync") &&
                                m.parameterTypes.size == 1 &&
                                m.parameterTypes[0].isAssignableFrom(policyClass)
                        }
                        unreg?.invoke(am, registeredPolicy)
                    }
                }
            }
        }
        return null
    }

    @SuppressLint("MissingPermission", "WrongConstant")
    private fun buildRemoteSubmixRecord(
        sampleRate: Int,
        channelCount: Int,
        errors: StringBuilder,
    ): CapturedAudioHandle? {
        val ctx = resolveShellContext()?.let(::buildShellAudioContext)
        val inChannels = if (channelCount == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(inChannels)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, inChannels, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(sampleRate * channelCount * 2 / 25)
        val bufferBytes = (minBuf * 2).coerceAtLeast(7_680)

        val viaAttrs = runCatching {
            val attrBuilder = AudioAttributes.Builder()
            val setPreset = AudioAttributes.Builder::class.java.getMethod(
                "setInternalCapturePreset",
                Int::class.javaPrimitiveType,
            )
            setPreset.invoke(attrBuilder, MediaRecorder.AudioSource.REMOTE_SUBMIX)
            val attrs = attrBuilder.build()

            val builder = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ctx != null) {
                builder.setContext(ctx)
            }
            val setAttrsMethod = AudioRecord.Builder::class.java.getMethod(
                "setAudioAttributes",
                AudioAttributes::class.java,
            )
            setAttrsMethod.invoke(builder, attrs)
            builder.build()
        }.onFailure { t ->
            val detail = t.cause?.let { "${it.javaClass.simpleName}:${it.message}" } ?: "${t.javaClass.simpleName}:${t.message}"
            errors.append("RS(attrs)=$detail; ")
            Log.w(TAG, "buildRemoteSubmixRecord(setInternalCapturePreset) failed: $detail")
        }.getOrNull()
        if (viaAttrs != null && viaAttrs.state == AudioRecord.STATE_INITIALIZED) {
            return CapturedAudioHandle(record = viaAttrs)
        }
        runCatching { viaAttrs?.release() }

        val viaSource = runCatching {
            val builder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ctx != null) {
                builder.setContext(ctx)
            }
            builder.build()
        }.onFailure { t ->
            val detail = t.cause?.let { "${it.javaClass.simpleName}:${it.message}" } ?: "${t.javaClass.simpleName}:${t.message}"
            errors.append("RS(src)=$detail; ")
            Log.w(TAG, "buildRemoteSubmixRecord(setAudioSource) failed: $detail")
        }.getOrNull()
        return viaSource?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }?.let { CapturedAudioHandle(record = it) }
    }

    // ================================================================ 5. Shell Context 解析

    private fun resolveShellContext(): Context? {
        cachedShellContext?.let { return it }
        val targetPkg = if (Process.myUid() == 0) "android" else "com.android.shell"

        val base = injectedContext ?: resolveActivityThreadSystemContext()
        val resolved = base?.let {
            if (it.packageName == targetPkg) it else buildShellFakeContext(it)
        }

        if (resolved != null) {
            cachedShellContext = resolved
        }
        return resolved
    }

    private fun resolveActivityThreadSystemContext(): Context? {
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            var current = atClass.getMethod("currentActivityThread").invoke(null)
            if (current == null) {
                current = runCatching {
                    val ctor = atClass.getDeclaredConstructor().apply { isAccessible = true }
                    val instance = ctor.newInstance()
                    atClass.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, instance)
                    runCatching {
                        atClass.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(instance, true)
                    }
                    instance
                }.getOrNull() ?: runCatching {
                    atClass.getMethod("systemMain").invoke(null)
                }.getOrNull()
            }
            current?.let { atClass.getMethod("getSystemContext").invoke(it) as? Context }
        }.getOrNull()
    }

    // ================================================================ 5. 生命周期清理

    private fun releaseAllResources() {
        touchSanitizer.clearAll()
        desiredImePolicyByDisplay.clear()
        lastImePolicyEnsureMs.clear()
        stopAudioCapture()
        hostedPackages.clear()
        stopFallbackPoller()
        synchronized(checkLock) {
            pendingCheck?.cancel(false)
            pendingCheck = null
        }
        val ids = virtualDisplays.keys.toList()
        ids.forEach { id ->
            virtualDisplays.remove(id)?.let { held ->
                runCatching { held.virtualDisplay.release() }
                runCatching { held.surface?.release() }
            }
        }
        runCatching { containmentExecutor.shutdownNow() }
    }

    override fun destroy() {
        releaseAllResources()
        System.exit(0)
    }

    override fun exit() {
        releaseAllResources()
        System.exit(0)
    }

    private companion object {
        const val TAG = "HostShellService"
        const val SH = "/system/bin/sh"
        const val PATH_VALUE = "/system/bin:/system/xbin:/vendor/bin:/apex/com.android.runtime/bin"
        const val TIMEOUT_SECONDS = 20L
        const val DIAG_RING_MAX_LINES = 2000
        const val DIAG_DUMP_MAX_CHARS = 180_000
        const val EXEC_BOUNDED_MAX_CHARS = 200_000
        const val PULL_BACK_COOLDOWN_MS = 120L
        const val INJECT_INPUT_EVENT_MODE_ASYNC = 0
        const val MAX_POINTERS = 10
        const val DISPLAY_IME_POLICY_LOCAL = 0
        const val DISPLAY_IME_POLICY_FALLBACK_DISPLAY = 1
        const val AUDIO_MIXING_RULE_MATCH_ATTRIBUTE_USAGE = 0x1
        const val AUDIO_MIXING_RULE_MATCH_UID = 0x4
        const val AUDIO_MIX_ROUTE_FLAG_LOOP_BACK = 0x2
        const val AUDIO_MIX_ROUTE_FLAG_LOOP_BACK_RENDER = 0x3
        val SAFE_PKG_REGEX = Regex("^[A-Za-z0-9._]+$")

        // DisplayManager 隐藏与公开虚拟屏标志位（与 AOSP DisplayManager.java 完全对齐）
        const val VIRTUAL_DISPLAY_FLAG_PUBLIC = 1 shl 0
        const val VIRTUAL_DISPLAY_FLAG_PRESENTATION = 1 shl 1
        const val VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY = 1 shl 3
        const val VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH = 1 shl 6
        const val VIRTUAL_DISPLAY_FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        const val VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        const val VIRTUAL_DISPLAY_FLAG_TRUSTED = 1 shl 10
        const val VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED = 1 shl 12
        const val VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        const val VIRTUAL_DISPLAY_FLAG_OWN_FOCUS = 1 shl 14
    }
}
