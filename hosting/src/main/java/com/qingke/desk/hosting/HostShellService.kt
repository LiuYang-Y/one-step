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
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
internal const val RECLAIM_HOST_NOT_FOREGROUND = -1
internal const val RECLAIM_NOT_FOUND = 0
internal const val RECLAIM_ALREADY_HOSTED = 1
internal const val RECLAIM_MOVED_FROM_DEFAULT = 2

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
        var densityDpi: Int = 0,
        val isSecure: Boolean = false,
    )

    private data class SimpleTaskInfo(
        val taskId: Int,
        val displayId: Int,
        val packageName: String,
        val userId: Int = 0,
        val topActivityName: String = "",
        val activityType: Int = 0,
    )

    private val virtualDisplays = ConcurrentHashMap<Int, HeldDisplay>()
    private val hostedPackages = ConcurrentHashMap<String, Int>()
    private val hostedUids = ConcurrentHashMap<Int, Int>()
    private val recentPullBackMs = ConcurrentHashMap<Int, Long>()

    @Volatile
    private var hostAppPackage: String = "com.qingke.onestep"

    @Volatile
    private var allowedHostAppId: Int = -1

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != INTERFACE_TRANSACTION && code != PING_TRANSACTION && code != DUMP_TRANSACTION) {
            val callingUid = Binder.getCallingUid()
            if (!isAuthorizedCallerUid(callingUid)) {
                Log.w(TAG, "Rejected unauthorized HostShellService transact code=$code uid=$callingUid")
                throw SecurityException("Unauthorized HostShellService caller uid=$callingUid")
            }
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun isAuthorizedCallerUid(callingUid: Int): Boolean {
        if (callingUid == Process.myUid() ||
            callingUid == Process.ROOT_UID ||
            callingUid == SHELL_UID_CONST
        ) {
            return true
        }
        val callerAppId = callingUid % PER_USER_RANGE
        val cached = allowedHostAppId
        if (cached > 0) {
            return callerAppId == cached
        }
        val resolved = resolveAllowedHostAppId()
        if (resolved > 0) {
            allowedHostAppId = resolved
            return callerAppId == resolved
        }
        // 极端情况下无法拿到 PackageManager：仅放行首个合法非系统调用并立刻锁定其 AppId
        if (callerAppId >= Process.FIRST_APPLICATION_UID) {
            allowedHostAppId = callerAppId
            Log.w(TAG, "HostShellService locked fallback host appId=$callerAppId (PM unavailable)")
            return true
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun resolvePackageUid(packageName: String): Int {
        val ctx = injectedContext ?: resolveShellContext() ?: return -1
        return runCatching {
            val pm = ctx.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageUid(packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0L))
            } else {
                pm.getPackageUid(packageName, 0)
            }
        }.getOrDefault(-1)
    }

    private fun resolveAllowedHostAppId(): Int {
        val uid = resolvePackageUid(hostAppPackage)
        return if (uid >= 0) uid % PER_USER_RANGE else -1
    }

    @Volatile
    private var lastBackInjectAtMs: Long = 0L

    @Volatile
    private var lastBackInjectUptimeMs: Long = 0L

    @Volatile
    private var lastBackInjectDisplayId: Int = Display.INVALID_DISPLAY

    @Volatile
    private var lastHandledHomeHijackEpochMs: Long = 0L

    private val homeHijackLock = Any()

    @Volatile
    private var pendingHomeHijackRetry: ScheduledFuture<*>? = null

    private val homeMonitorLock = Any()
    @Volatile
    private var homeMonitorRunning: Boolean = false
    @Volatile
    private var homeMonitorProcess: java.lang.Process? = null
    @Volatile
    private var homeMonitorThread: Thread? = null

    @Volatile
    private var atmMoveTaskToFrontMethod: Method? = null

    @Volatile
    private var atmSetFocusedTaskMethod: Method? = null

    private val appliedImePolicyByDisplay = ConcurrentHashMap<Int, Int>()

    private val desiredImePolicyByDisplay = ConcurrentHashMap<Int, Int>()

    @Volatile
    private var lastFocusEnsureDisplayId: Int = Display.INVALID_DISPLAY

    @Volatile
    private var lastFocusEnsureMs: Long = 0L

    @Volatile
    private var boundClientToken: IBinder? = null

    @Volatile
    private var eventCallback: IHostShellEventCallback? = null

    private val displaysWithObservedTask = ConcurrentHashMap.newKeySet<Int>()
    private val displayHostedAtMs = ConcurrentHashMap<Int, Long>()
    private val displayHostedEpochMs = ConcurrentHashMap<Int, Long>()
    private val displayByTaskId = ConcurrentHashMap<Int, Int>()
    private val focusedTaskIdByDisplay = ConcurrentHashMap<Int, Int>()
    private val lastExitNotifyMsByDisplay = ConcurrentHashMap<Int, Long>()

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

    private val inputInitLock = Any()

    @Volatile
    private var inputInitDone: Boolean = false

    private val taskDisplayIdInitLock = Any()

    @Volatile
    private var taskDisplayIdField: java.lang.reflect.Field? = null

    @Volatile
    private var taskDisplayIdLookupDone: Boolean = false

    private val taskUserIdInitLock = Any()

    @Volatile
    private var taskUserIdField: java.lang.reflect.Field? = null

    @Volatile
    private var taskUserIdLookupDone: Boolean = false

    private val wmInitLock = Any()

    @Volatile
    private var wmServiceObj: Any? = null

    @Volatile
    private var wmSetDisplayImePolicyMethod: Method? = null
    @Volatile
    private var wmSetShouldShowSystemDecorsMethod: Method? = null
    @Volatile
    private var wmSetShouldShowImeMethod: Method? = null
    @Volatile
    private var wmInitDone: Boolean = false

    private val pointerPropsCache = Array(MAX_POINTERS) { MotionEvent.PointerProperties() }
    private val pointerCoordsCache = Array(MAX_POINTERS) { MotionEvent.PointerCoords() }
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

    private val atmInitLock = Any()
    private val ioThreadSeq = AtomicInteger(0)
    private val execStreamPool = ThreadPoolExecutor(
        0,
        16,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
    ) { runnable ->
        Thread(runnable, "host-shell-io-${ioThreadSeq.incrementAndGet()}").apply { isDaemon = true }
    }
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

    private data class BoundedStreamResult(
        val text: String,
        val totalChars: Long,
    )

    private fun submitStreamRead(
        stream: java.io.InputStream,
        maxChars: Int,
        fallbackName: String,
    ): Future<BoundedStreamResult> {
        val task = Callable {
            val sb = StringBuilder()
            var total = 0L
            runCatching {
                stream.bufferedReader().use { reader ->
                    val buf = CharArray(4096)
                    while (true) {
                        val n = reader.read(buf)
                        if (n <= 0) break
                        total += n
                        val remain = maxChars - sb.length
                        if (remain > 0) {
                            sb.append(buf, 0, minOf(n, remain))
                        }
                    }
                }
            }
            BoundedStreamResult(sb.toString(), total)
        }
        return try {
            execStreamPool.submit(task)
        } catch (_: RejectedExecutionException) {
            val futureTask = java.util.concurrent.FutureTask(task)
            Thread(futureTask, fallbackName).apply {
                isDaemon = true
                start()
            }
            futureTask
        }
    }

    private fun execBoundedInternal(command: String, maxChars: Int): Array<String> {
        var process: java.lang.Process? = null
        return try {
            process = Runtime.getRuntime().exec(
                arrayOf(SH, "-c", command),
                arrayOf(
                    "PATH=$PATH_VALUE",
                    "ANDROID_DATA=/data",
                    "ANDROID_ROOT=/system",
                    "HOME=/data/local/tmp",
                ),
            )
            val outFuture = submitStreamRead(process.inputStream, maxChars, "host-shell-stdout")
            val errFuture = submitStreamRead(process.errorStream, maxChars, "host-shell-stderr")

            val exited = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!exited) {
                process.destroyForcibly()
                runCatching { process.inputStream.close() }
                runCatching { process.errorStream.close() }
            }
            val outRes = runCatching { outFuture.get(1000L, TimeUnit.MILLISECONDS) }
                .getOrElse {
                    outFuture.cancel(true)
                    BoundedStreamResult("", 0L)
                }
            val errRes = runCatching { errFuture.get(1000L, TimeUnit.MILLISECONDS) }
                .getOrElse {
                    errFuture.cancel(true)
                    BoundedStreamResult("", 0L)
                }

            val stdout = buildString(outRes.text.length + 64) {
                append(outRes.text)
                if (outRes.totalChars > maxChars) {
                    append("\n[truncated totalChars=").append(outRes.totalChars).append(" limit=").append(maxChars).append(']')
                }
            }
            val stderr = buildString(errRes.text.length + 96) {
                append(errRes.text)
                if (!exited) {
                    append("\n[hosting] command timed out after ").append(TIMEOUT_SECONDS).append('s')
                }
                if (errRes.totalChars > maxChars) {
                    append("\n[truncated totalChars=").append(errRes.totalChars).append(" limit=").append(maxChars).append(']')
                }
            }

            val exitCode = if (exited) runCatching { process.exitValue() }.getOrDefault(-1) else -1
            arrayOf(exitCode.toString(), stdout, stderr)
        } catch (t: Throwable) {
            runCatching { process?.destroyForcibly() }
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

        // 严格禁止添加 VIRTUAL_DISPLAY_FLAG_PRESENTATION：
        // 1. 携带 PRESENTATION 会让系统 MediaRouter 把虚拟屏广播成“无线投屏/电视演示屏”，
        //    导致抖音直播/视频类 App 自动把新开的虚拟屏劫持为投屏画面；
        // 2. 携带 PUBLIC + OWN_CONTENT_ONLY（不带 PRESENTATION）既不会镜像主屏也不会被识别为投屏，
        //    同时解除 FLAG_PRIVATE 限制，允许系统/第三方输入法（如百度/搜狗/Gboard）在 LOCAL_IME 模式下挂载屏内键盘；
        // 3. 保留 TRUSTED + OWN_FOCUS + OWN_CONTENT_ONLY + SUPPORTS_TOUCH，确保小窗内二级页面
        //    （朋友圈/B站视频/抖音设置）仍具备完整受信任权限与独立焦点，不跳回主屏。
        val flagTiers = intArrayOf(
            // Tier 0: 优先尝试携带 VIRTUAL_DISPLAY_FLAG_SECURE，支持网约车弹单/支付等 FLAG_SECURE 窗口不黑屏（系统拒绝时自动降级 Tier 1）
            VIRTUAL_DISPLAY_FLAG_PUBLIC or
                VIRTUAL_DISPLAY_FLAG_SECURE or
                VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                VIRTUAL_DISPLAY_FLAG_TRUSTED or
                VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED or
                VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED or
                VIRTUAL_DISPLAY_FLAG_OWN_FOCUS,
            // Tier 1: PUBLIC(无PRESENTATION) + OWN_CONTENT_ONLY + 受信任 + 独立焦点（支持屏内键盘挂载且防投屏）
            VIRTUAL_DISPLAY_FLAG_PUBLIC or
                VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                VIRTUAL_DISPLAY_FLAG_TRUSTED or
                VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED or
                VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED or
                VIRTUAL_DISPLAY_FLAG_OWN_FOCUS,
            // Tier 2: Android 13/14 兼容集（PUBLIC + TRUSTED，不含 OWN_FOCUS / TOUCH_FEEDBACK_DISABLED）
            VIRTUAL_DISPLAY_FLAG_PUBLIC or
                VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                VIRTUAL_DISPLAY_FLAG_TRUSTED or
                VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED,
            // Tier 3: 无 PUBLIC 私有受信任兜底
            VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                VIRTUAL_DISPLAY_FLAG_TRUSTED or
                VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED,
            // Tier 4: 精简 Trusted 集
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
        var createdFlags = 0
        for ((idx, flags) in flagTiers.withIndex()) {
            created = tryCreateVd(dm, name, width, height, densityDpi, surface, flags, targetRefreshRate)
            if (created != null) {
                createdFlags = flags
                val id = created.display?.displayId ?: Display.INVALID_DISPLAY
                recordDiag(
                    "I",
                    "createVirtualDisplay($name) succeeded on tier=${idx + 1} flags=0x${flags.toString(16)} secure=${(flags and VIRTUAL_DISPLAY_FLAG_SECURE) != 0} displayId=$id ${width}x${height}@${densityDpi} ${targetRefreshRate}Hz",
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

        virtualDisplays[displayId] = HeldDisplay(
            virtualDisplay = created,
            surface = surface,
            width = width,
            height = height,
            densityDpi = densityDpi,
            isSecure = (createdFlags and VIRTUAL_DISPLAY_FLAG_SECURE) != 0,
        )
        // 默认采用 DISPLAY_IME_POLICY_LOCAL (0)，并显式关闭 SystemDecors 防止虚拟屏下发幽灵状态栏 Insets
        val imeOk = runCatching {
            ensureClearSystemDecors(displayId)
            setDisplayImePolicy(displayId, DISPLAY_IME_POLICY_LOCAL)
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
                // 留出 1 帧窗口让 DisplayManagerService 完成 OFF 提交后再恢复 ON，避免 Android 15 吞掉 WindowedMagnification show()
                SystemClock.sleep(16L)
                held.virtualDisplay.surface = curSurface
            } else {
                held.virtualDisplay.resize(width, height, densityDpi)
            }
            held.width = width
            held.height = height
            held.densityDpi = densityDpi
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

    override fun refreshVirtualDisplaySurface(displayId: Int): Boolean {
        val held = virtualDisplays[displayId] ?: return false
        val cur = held.surface ?: return false
        if (!cur.isValid) return false
        return runCatching {
            held.virtualDisplay.surface = null
            held.virtualDisplay.surface = cur
            val w = held.width
            val h = held.height
            val dpi = held.densityDpi
            if (w > 2 && h > 2 && dpi > 0) {
                held.virtualDisplay.resize(w, h + 1, dpi)
                SystemClock.sleep(12L)
                held.virtualDisplay.resize(w, h, dpi)
            }
            true
        }.getOrElse { t ->
            Log.w(TAG, "refreshVirtualDisplaySurface($displayId) failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    override fun releaseVirtualDisplay(displayId: Int) {
        touchSanitizer.clearDisplay(displayId)
        desiredImePolicyByDisplay.remove(displayId)
        appliedImePolicyByDisplay.remove(displayId)
        if (lastFocusEnsureDisplayId == displayId) {
            lastFocusEnsureDisplayId = Display.INVALID_DISPLAY
        }
        if (lastBackInjectDisplayId == displayId) {
            lastBackInjectUptimeMs = 0L
            lastBackInjectDisplayId = Display.INVALID_DISPLAY
        }
        val held = virtualDisplays.remove(displayId) ?: return
        hostedPackages.entries.removeIf { it.value == displayId }
        hostedUids.entries.removeIf { it.value == displayId }
        displaysWithObservedTask.remove(displayId)
        displayHostedAtMs.remove(displayId)
        displayHostedEpochMs.remove(displayId)
        lastExitNotifyMsByDisplay.remove(displayId)
        focusedTaskIdByDisplay.remove(displayId)
        displayByTaskId.entries.removeIf { it.value == displayId }
        runCatching { held.virtualDisplay.release() }
        runCatching { held.surface?.release() }
        if (hostedPackages.isEmpty()) {
            stopFallbackPoller()
            stopHomeHijackMonitor()
        }
    }

    // ================================================================ 3. 防子页面逃逸任务栈守卫

    override fun setHostAppPackage(packageName: String) {
        if (ShellCommandSecurity.isValidPackageName(packageName)) {
            hostAppPackage = packageName
            val resolved = resolveAllowedHostAppId()
            if (resolved > 0) {
                allowedHostAppId = resolved
            }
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

    override fun setEventCallback(callback: IHostShellEventCallback?) {
        eventCallback = callback
        if (callback != null) {
            ensureContainmentActive()
        }
    }

    override fun focusVirtualDisplay(displayId: Int) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        lastFocusEnsureDisplayId = displayId
        lastFocusEnsureMs = SystemClock.uptimeMillis()
        containmentExecutor.execute {
            runCatching { ensureVirtualDisplayFocusedNow(displayId) }
        }
    }

    override fun checkHostedHomeHijack() {
        if (hostedPackages.isEmpty() && hostedUids.isEmpty()) return
        // 若流式监听已在运行，由其在 ~1ms 内实时捕获，无需额外 fork logcat 造成延迟与竞争
        if (homeMonitorRunning && homeMonitorProcess?.isAlive == true) return
        containmentExecutor.execute {
            runCatching {
                val service = atmService ?: run {
                    initActivityTaskManagerAndListener()
                    atmService
                }
                val hijack = queryRecentHostedHomeHijack()
                if (hijack != null) {
                    val hostTaskId = resolveHostTaskId(service)
                    handleConfirmedHostedHomeHijack(service, hostTaskId, hijack)
                } else {
                    scheduleHomeHijackFollowUpCheck(requireDeskBelowTop = false)
                }
            }
        }
    }

    override fun setHostedPackageDisplay(packageName: String, displayId: Int) {
        if (packageName.isBlank()) return
        if (displayId <= Display.DEFAULT_DISPLAY) {
            hostedPackages.remove(packageName)
            val uid = resolvePackageUid(packageName)
            if (uid >= 10000) hostedUids.remove(uid)
            if (hostedPackages.isEmpty()) {
                stopFallbackPoller()
                stopHomeHijackMonitor()
            }
            return
        }
        hostedPackages[packageName] = displayId
        val uid = resolvePackageUid(packageName)
        if (uid >= 10000) hostedUids[uid] = displayId
        displayHostedAtMs[displayId] = SystemClock.uptimeMillis()
        displayHostedEpochMs[displayId] = System.currentTimeMillis()
        ensureContainmentActive()
        ensureHomeHijackMonitorRunning()
        scheduleContainmentCheck(delayMs = 30L)
    }

    override fun reclaimPackageToDisplay(packageName: String, userId: Int, targetDisplayId: Int): Int {
        if (packageName.isBlank() || targetDisplayId <= Display.DEFAULT_DISPLAY) {
            return RECLAIM_NOT_FOUND
        }
        if (atmService == null || atmGetTasksMethod == null || atmMoveTaskMethod == null) {
            initActivityTaskManagerAndListener()
        }
        val service = atmService ?: return RECLAIM_NOT_FOUND
        val getTasks = atmGetTasksMethod ?: return RECLAIM_NOT_FOUND
        val moveTask = atmMoveTaskMethod ?: return RECLAIM_NOT_FOUND

        val allTasks = queryRunningTasks(service, getTasks, 32)
        if (allTasks.any { it.displayId == targetDisplayId }) {
            return RECLAIM_ALREADY_HOSTED
        }

        val display0Tasks = allTasks.filter { it.displayId == Display.DEFAULT_DISPLAY }
        val deskIdx = display0Tasks.indexOfFirst { it.packageName == hostAppPackage }
        if (deskIdx != 0) {
            return RECLAIM_HOST_NOT_FOREGROUND
        }

        val matched = display0Tasks.drop(1).filter { task ->
            task.packageName == packageName && task.userId == userId
        }
        if (matched.isEmpty()) {
            return RECLAIM_NOT_FOUND
        }

        var movedAny = false
        for (task in matched.asReversed()) {
            val ok = runCatching {
                moveTask.invoke(service, task.taskId, targetDisplayId)
                true
            }.onFailure { t ->
                recordDiag(
                    "W",
                    "reclaim moveRootTaskToDisplay(task=${task.taskId}, $packageName@u$userId -> d=$targetDisplayId) failed: ${t.javaClass.simpleName}: ${t.message}",
                )
            }.getOrDefault(false)
            if (ok) {
                movedAny = true
            }
        }
        if (!movedAny) {
            return RECLAIM_NOT_FOUND
        }
        displayHostedAtMs[targetDisplayId] = SystemClock.uptimeMillis()
        displaysWithObservedTask.add(targetDisplayId)
        for (task in matched) {
            displayByTaskId[task.taskId] = targetDisplayId
        }
        focusedTaskIdByDisplay[targetDisplayId] = matched.first().taskId
        runCatching {
            atmSetFocusedTaskMethod?.invoke(service, matched.first().taskId)
        }
        recordDiag(
            "I",
            "reclaimPackageToDisplay moved ${matched.size} task(s) of $packageName@u$userId from Display#0 -> Display#$targetDisplayId",
        )
        return RECLAIM_MOVED_FROM_DEFAULT
    }

    override fun ejectDisplayTasksToDefault(sourceDisplayId: Int, packageName: String?, userId: Int): Boolean {
        if (sourceDisplayId <= Display.DEFAULT_DISPLAY) return false
        val cleanPkg = packageName?.trim().orEmpty()
        if (cleanPkg.isNotEmpty()) {
            hostedPackages.remove(cleanPkg, sourceDisplayId)
            if (hostedPackages[cleanPkg] == sourceDisplayId) {
                hostedPackages.remove(cleanPkg)
            }
        }
        hostedPackages.entries.removeIf { it.value == sourceDisplayId }
        hostedUids.entries.removeIf { it.value == sourceDisplayId }
        focusedTaskIdByDisplay.remove(sourceDisplayId)

        if (atmService == null || atmGetTasksMethod == null || atmMoveTaskMethod == null) {
            initActivityTaskManagerAndListener()
        }
        val service = atmService ?: return false
        val getTasks = atmGetTasksMethod ?: return false
        val moveTask = atmMoveTaskMethod ?: return false

        val allTasks = queryRunningTasks(service, getTasks, 32)
        val matched = allTasks.filter { task ->
            task.displayId == sourceDisplayId &&
                (cleanPkg.isEmpty() || task.packageName == cleanPkg || task.userId == userId)
        }.ifEmpty {
            allTasks.filter { it.displayId == sourceDisplayId }
        }
        if (matched.isEmpty()) {
            recordDiag("I", "ejectDisplayTasksToDefault(d=$sourceDisplayId, pkg=$cleanPkg) no task found on display")
            return false
        }

        var movedAny = false
        var topMovedTaskId = -1
        for (task in matched.asReversed()) {
            val ok = runCatching {
                moveTask.invoke(service, task.taskId, Display.DEFAULT_DISPLAY)
                true
            }.onFailure { t ->
                recordDiag(
                    "W",
                    "eject moveRootTaskToDisplay(task=${task.taskId}, d=$sourceDisplayId -> 0) failed: ${t.cause ?: t}",
                )
            }.getOrDefault(false)
            if (ok) {
                movedAny = true
                topMovedTaskId = task.taskId
                displayByTaskId.remove(task.taskId)
            }
        }
        if (!movedAny) return false

        if (topMovedTaskId > 0) {
            runCatching { atmSetFocusedTaskMethod?.invoke(service, topMovedTaskId) }
            val moveToFront = atmMoveTaskToFrontMethod ?: service.javaClass.methods.firstOrNull { m ->
                m.name == "moveTaskToFront" && m.parameterTypes.size >= 3
            }?.also { atmMoveTaskToFrontMethod = it }
            if (moveToFront != null) {
                val callerPkg = if (Process.myUid() == 0) "android" else "com.android.shell"
                runCatching {
                    when (moveToFront.parameterTypes.size) {
                        5 -> moveToFront.invoke(service, null, callerPkg, topMovedTaskId, 0, null)
                        4 -> moveToFront.invoke(service, null, callerPkg, topMovedTaskId, 0)
                        3 -> moveToFront.invoke(service, topMovedTaskId, 0, null)
                        else -> Unit
                    }
                }
            }
        }
        recordDiag(
            "I",
            "ejectDisplayTasksToDefault moved ${matched.size} task(s) from Display#$sourceDisplayId -> Display#0 (topTask=$topMovedTaskId)",
        )
        return true
    }

    private fun ensureContainmentActive() {
        containmentExecutor.execute {
            if (!taskListenerRegistered) {
                initActivityTaskManagerAndListener()
            }
            if (taskListenerRegistered) {
                stopFallbackPoller()
            } else if (hostedPackages.isNotEmpty()) {
                startFallbackPoller()
            }
        }
    }

    private fun initActivityTaskManagerAndListener() {
        if (taskListenerRegistered && atmService != null && atmMoveTaskMethod != null && atmGetTasksMethod != null) {
            return
        }
        synchronized(atmInitLock) {
            if (taskListenerRegistered && atmService != null && atmMoveTaskMethod != null && atmGetTasksMethod != null) {
                return
            }
            try {
                val atmClass = Class.forName("android.app.ActivityTaskManager")
                val service = atmService ?: (atmClass.getMethod("getService").invoke(null) ?: return)

                val moveMethod = atmMoveTaskMethod ?: service.javaClass.methods.firstOrNull { m ->
                    (m.name == "moveRootTaskToDisplay" || m.name == "moveStackToDisplay") &&
                        m.parameterTypes.size == 2 &&
                        m.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        m.parameterTypes[1] == Int::class.javaPrimitiveType
                }

                val setFocusedMethod = atmSetFocusedTaskMethod ?: service.javaClass.methods.firstOrNull { m ->
                    (m.name == "setFocusedRootTask" || m.name == "setFocusedStack") &&
                        m.parameterTypes.size == 1 &&
                        m.parameterTypes[0] == Int::class.javaPrimitiveType
                }

                val getTasksMethod = atmGetTasksMethod ?: service.javaClass.methods
                    .filter { it.name == "getTasks" && it.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType }
                    .sortedBy { it.parameterTypes.size }
                    .firstOrNull()

                atmMoveTaskMethod = moveMethod
                atmSetFocusedTaskMethod = setFocusedMethod
                atmGetTasksMethod = getTasksMethod
                atmService = service

                if (moveMethod == null || getTasksMethod == null) {
                    Log.w(TAG, "ATM methods incomplete: move=$moveMethod getTasks=$getTasksMethod")
                    return
                }

                if (taskListenerRegistered) return

                // 通过 Proxy + 真实 Binder 注册 ITaskStackListener，零轮询实时感知子页面逃逸与虚拟屏根返回退出
                val listenerIface = Class.forName("android.app.ITaskStackListener")
                val stubClass = Class.forName("android.app.ITaskStackListener\$Stub")
                val txChanged = resolveTransactionCode(stubClass, "TRANSACTION_onTaskStackChanged")
                val txCreated = resolveTransactionCode(stubClass, "TRANSACTION_onTaskCreated")
                val txMovedToFront = resolveTransactionCode(stubClass, "TRANSACTION_onTaskMovedToFront")
                val txMovedToBack = resolveTransactionCode(stubClass, "TRANSACTION_onTaskMovedToBack")
                val txBackPressedOnRoot = resolveTransactionCode(stubClass, "TRANSACTION_onBackPressedOnTaskRoot")
                val txRemovalStarted = resolveTransactionCode(stubClass, "TRANSACTION_onTaskRemovalStarted")
                val txRemoved = resolveTransactionCode(stubClass, "TRANSACTION_onTaskRemoved")

                val callbackBinder = object : Binder() {
                    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                        if (code == IBinder.INTERFACE_TRANSACTION) {
                            reply?.writeString("android.app.ITaskStackListener")
                            return true
                        }
                        when {
                            txMovedToBack > 0 && code == txMovedToBack -> {
                                val info = readRunningTaskInfoFromTransact(data)
                                val dId = info?.let { extractTaskDisplayId(it) } ?: Display.INVALID_DISPLAY
                                val tId = info?.let { extractTaskId(it) } ?: -1
                                if (dId > Display.DEFAULT_DISPLAY && virtualDisplays.containsKey(dId)) {
                                    containmentExecutor.execute {
                                        runCatching { handleDisplayRootExitSignal(dId, tId, "move_to_back") }
                                    }
                                } else if (info == null && hostedPackages.isNotEmpty()) {
                                    scheduleContainmentCheck(delayMs = 40L)
                                }
                            }
                            txBackPressedOnRoot > 0 && code == txBackPressedOnRoot -> {
                                val info = readRunningTaskInfoFromTransact(data)
                                val dId = info?.let { extractTaskDisplayId(it) } ?: Display.INVALID_DISPLAY
                                val tId = info?.let { extractTaskId(it) } ?: -1
                                if (dId > Display.DEFAULT_DISPLAY && virtualDisplays.containsKey(dId)) {
                                    containmentExecutor.execute {
                                        runCatching { handleDisplayRootExitSignal(dId, tId, "back_root") }
                                    }
                                } else if (info == null && hostedPackages.isNotEmpty()) {
                                    scheduleContainmentCheck(delayMs = 40L)
                                }
                            }
                            txRemovalStarted > 0 && code == txRemovalStarted -> {
                                val info = readRunningTaskInfoFromTransact(data)
                                val dId = info?.let { extractTaskDisplayId(it) } ?: Display.INVALID_DISPLAY
                                if (dId > Display.DEFAULT_DISPLAY && virtualDisplays.containsKey(dId)) {
                                    containmentExecutor.schedule(
                                        { runCatching { confirmDisplayEmptyAndNotify(dId, "task_removal_started") } },
                                        120L,
                                        TimeUnit.MILLISECONDS,
                                    )
                                }
                            }
                            txRemoved > 0 && code == txRemoved -> {
                                val taskId = readIntFromTransact(data)
                                val dId = if (taskId > 0) displayByTaskId.remove(taskId) else null
                                if (dId != null && dId > Display.DEFAULT_DISPLAY && virtualDisplays.containsKey(dId)) {
                                    containmentExecutor.schedule(
                                        { runCatching { confirmDisplayEmptyAndNotify(dId, "task_removed") } },
                                        120L,
                                        TimeUnit.MILLISECONDS,
                                    )
                                } else if (hostedPackages.isNotEmpty()) {
                                    scheduleContainmentCheck(delayMs = 80L)
                                }
                            }
                            (txChanged > 0 && code == txChanged) ||
                                (txCreated > 0 && code == txCreated) ||
                                (txMovedToFront > 0 && code == txMovedToFront) -> {
                                if (hostedPackages.isNotEmpty()) {
                                    scheduleContainmentCheck(delayMs = 20L)
                                }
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
                    stopFallbackPoller()
                    recordDiag(
                        "I",
                        "registerTaskStackListener succeeded (txChanged=$txChanged txCreated=$txCreated txFront=$txMovedToFront txBack=$txMovedToBack txBackRoot=$txBackPressedOnRoot txRemStart=$txRemovalStarted txRem=$txRemoved)",
                    )
                }
            } catch (t: Throwable) {
                Log.w(TAG, "initActivityTaskManagerAndListener failed: ${t.javaClass.simpleName}: ${t.message}")
            }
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

    private fun readRunningTaskInfoFromTransact(data: Parcel): ActivityManager.RunningTaskInfo? = runCatching {
        data.enforceInterface("android.app.ITaskStackListener")
        if (data.readInt() != 0) {
            ActivityManager.RunningTaskInfo.CREATOR.createFromParcel(data)
        } else {
            null
        }
    }.getOrNull()

    private fun readIntFromTransact(data: Parcel): Int = runCatching {
        data.enforceInterface("android.app.ITaskStackListener")
        data.readInt()
    }.getOrDefault(-1)

    private fun extractTaskId(info: ActivityManager.RunningTaskInfo): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.taskId else @Suppress("DEPRECATION") info.id

    private fun handleDisplayRootExitSignal(displayId: Int, taskId: Int, reason: String) {
        if (!virtualDisplays.containsKey(displayId)) return
        val service = atmService ?: return
        val getTasks = atmGetTasksMethod ?: return
        val allTasks = queryRunningTasks(service, getTasks, 24)
        val display0Tasks = allTasks.filter { it.displayId == Display.DEFAULT_DISPLAY }
        if (display0Tasks.firstOrNull()?.packageName != hostAppPackage) return
        val tasksOnDisplay = allTasks.filter { it.displayId == displayId }
        val isOnlyTaskOnDisplay = tasksOnDisplay.size <= 1 ||
            (taskId > 0 && tasksOnDisplay.all { it.taskId == taskId })
        if (!isOnlyTaskOnDisplay) return
        notifyDisplayRootExited(displayId, reason)
    }

    private fun confirmDisplayEmptyAndNotify(displayId: Int, reason: String) {
        if (!virtualDisplays.containsKey(displayId)) return
        if (!displaysWithObservedTask.contains(displayId)) return
        val hostedAt = displayHostedAtMs[displayId] ?: 0L
        if (SystemClock.uptimeMillis() - hostedAt < ROOT_EXIT_LAUNCH_GRACE_MS) return
        val service = atmService ?: return
        val getTasks = atmGetTasksMethod ?: return
        val allTasks = queryRunningTasks(service, getTasks, 24)
        val display0Tasks = allTasks.filter { it.displayId == Display.DEFAULT_DISPLAY }
        if (display0Tasks.firstOrNull()?.packageName != hostAppPackage) return
        if (allTasks.any { it.displayId == displayId }) return
        notifyDisplayRootExited(displayId, reason)
    }

    private fun notifyDisplayRootExited(displayId: Int, reason: String) {
        val now = SystemClock.uptimeMillis()
        val prev = lastExitNotifyMsByDisplay[displayId] ?: 0L
        if (now - prev < ROOT_EXIT_NOTIFY_COOLDOWN_MS) return
        lastExitNotifyMsByDisplay[displayId] = now
        val cb = eventCallback
        recordDiag("I", "virtual display=$displayId root exited (reason=$reason, hasCb=${cb != null})")
        if (cb != null) {
            runCatching { cb.onDisplayRootExited(displayId, reason) }
                .onFailure { t ->
                    Log.w(TAG, "onDisplayRootExited($displayId, $reason) failed: ${t.javaClass.simpleName}")
                }
        }
    }

    private fun enforceTaskContainment() {
        if (hostedPackages.isEmpty()) return
        val service = atmService ?: return
        val getTasks = atmGetTasksMethod ?: return
        val moveTask = atmMoveTaskMethod ?: return

        val allTasks = queryRunningTasks(service, getTasks, 24)
        if (allTasks.isEmpty()) return

        // 更新每个托管虚拟屏的在栈任务快照，并检测“曾经运行过但此刻已空屏”的任务退出兜底
        val activeVirtualDisplays = HashSet<Int>()
        for (task in allTasks) {
            if (task.displayId > Display.DEFAULT_DISPLAY && virtualDisplays.containsKey(task.displayId)) {
                activeVirtualDisplays.add(task.displayId)
                displaysWithObservedTask.add(task.displayId)
                displayByTaskId[task.taskId] = task.displayId
            }
        }

        // 按 Z 序自顶向下筛出位于主物理屏（display 0）的任务
        val display0Tasks = allTasks.filter { it.displayId == Display.DEFAULT_DISPLAY }
        val hostAtDisplay0Top = display0Tasks.firstOrNull()?.packageName == hostAppPackage
        if (hostAtDisplay0Top) {
            val nowUptime = SystemClock.uptimeMillis()
            for (observedId in displaysWithObservedTask.toList()) {
                if (observedId !in activeVirtualDisplays && virtualDisplays.containsKey(observedId)) {
                    val hostedAt = displayHostedAtMs[observedId] ?: 0L
                    if (nowUptime - hostedAt >= ROOT_EXIT_LAUNCH_GRACE_MS) {
                        containmentExecutor.schedule(
                            { runCatching { confirmDisplayEmptyAndNotify(observedId, "stack_empty") } },
                            160L,
                            TimeUnit.MILLISECONDS,
                        )
                    }
                }
            }
        }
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
        if (!allBelongToHosted) {
            val backDispId = lastBackInjectDisplayId
            val backElapsedMs = SystemClock.uptimeMillis() - lastBackInjectUptimeMs
            val topTask = display0Tasks.firstOrNull()
            if (isBackTriggeredHostedHomeHijack(
                    backDisplayId = backDispId,
                    activeVirtualDisplayIds = virtualDisplays.keys,
                    elapsedSinceBackUptimeMs = backElapsedMs,
                    topTaskPackageName = topTask?.packageName,
                    topTaskActivityType = topTask?.activityType ?: 0,
                    deskIndexInDisplay0 = deskIdx,
                    hostAppPackage = hostAppPackage,
                    hostedPackages = hostedPackages.keys,
                )
            ) {
                lastBackInjectUptimeMs = 0L
                lastBackInjectDisplayId = Display.INVALID_DISPLAY
                val hijack = HostedHomeHijackMatch(
                    displayId = backDispId,
                    packageName = hostedPackages.entries.firstOrNull { it.value == backDispId }?.key,
                    uid = -1,
                    eventEpochMs = System.currentTimeMillis(),
                )
                handleConfirmedHostedHomeHijack(
                    service = service,
                    hostTaskId = display0Tasks[deskIdx].taskId,
                    hijack = hijack,
                    reason = "back_triggered_home_hijack",
                )
                return
            }
            // 仅当由托管在虚拟屏中的第三方应用（如抖音/红果）确凿发起了 CATEGORY_HOME（通过 uid/pkg 校验）时才拉回宿主，
            // 绝不再凭 lastBackInjectAtMs 盲目抢拉，防止用户主动上滑回系统桌面或退出 One Step 时又被跳回！
            if (homeMonitorRunning && homeMonitorProcess?.isAlive == true) {
                return
            }
            val hijack = queryRecentHostedHomeHijack()
            if (hijack != null) {
                handleConfirmedHostedHomeHijack(service, display0Tasks[deskIdx].taskId, hijack)
                return
            }
            scheduleHomeHijackFollowUpCheck(requireDeskBelowTop = true)
            return
        }

        val now = System.currentTimeMillis()
        if (recentPullBackMs.size > 64) {
            val cutoff = now - PULL_BACK_COOLDOWN_MS * 10
            recentPullBackMs.entries.removeIf { it.value < cutoff }
        }
        // 自底向上依次拉回，确保最新打开的子页面（如朋友圈/视频详情/设置页）依然位于虚拟屏最顶层；
        // 但若目标虚拟屏未获系统授予 VIRTUAL_DISPLAY_FLAG_SECURE，则放行已知全屏抢单/弹单/支付/生物识别页面留在原生屏，避免 FLAG_SECURE 黑屏
        for (task in escapedTasks.asReversed()) {
            val targetDisplayId = hostedPackages[task.packageName] ?: continue
            val held = virtualDisplays[targetDisplayId]
            if (held != null && !held.isSecure &&
                shouldAllowTaskStayOnDefaultDisplay(task.packageName, task.topActivityName)
            ) {
                recordDiag(
                    "I",
                    "containment allowed sensitive/order task=${task.taskId} (${task.packageName}/${task.topActivityName}) on display 0 to prevent FLAG_SECURE black screen",
                )
                continue
            }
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

    private fun ensureHomeHijackMonitorRunning() {
        synchronized(homeMonitorLock) {
            if (homeMonitorRunning && homeMonitorProcess?.isAlive == true && homeMonitorThread?.isAlive == true) {
                return
            }
            stopHomeHijackMonitorLocked()
            homeMonitorRunning = true
            val worker = Thread(
                { runHomeHijackMonitorLoop() },
                "host-shell-home-monitor",
            ).apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY
            }
            homeMonitorThread = worker
            worker.start()
        }
    }

    private fun stopHomeHijackMonitor() {
        synchronized(homeMonitorLock) {
            stopHomeHijackMonitorLocked()
        }
    }

    private fun stopHomeHijackMonitorLocked() {
        homeMonitorRunning = false
        runCatching { homeMonitorProcess?.destroy() }
        homeMonitorProcess = null
        homeMonitorThread?.interrupt()
        homeMonitorThread = null
    }

    private fun runHomeHijackMonitorLoop() {
        while (homeMonitorRunning && hostedPackages.isNotEmpty()) {
            var process: java.lang.Process? = null
            val monitorStartedEpochMs = System.currentTimeMillis()
            try {
                process = ProcessBuilder(
                    "/system/bin/logcat",
                    "-b",
                    "system",
                    "-v",
                    "epoch",
                    "-T",
                    "1",
                    "-s",
                    "ActivityTaskManager:I",
                    "ActivityManager:I",
                ).redirectErrorStream(true).start()
                synchronized(homeMonitorLock) {
                    if (!homeMonitorRunning) {
                        runCatching { process.destroy() }
                        return
                    }
                    homeMonitorProcess = process
                }
                process.inputStream.bufferedReader().use { reader ->
                    while (homeMonitorRunning && hostedPackages.isNotEmpty()) {
                        val line = reader.readLine() ?: break
                        if (!line.contains("START u") || !line.contains("android.intent.category.HOME")) continue
                        val minEpochMs = maxOf(lastHandledHomeHijackEpochMs, monitorStartedEpochMs - 150L)
                        val hijack = parseRecentHostedHomeHijack(
                            logcatOutput = line,
                            hostedPackages = hostedPackages,
                            hostedUids = hostedUids,
                            nowEpochMs = System.currentTimeMillis(),
                            lastHandledEpochMs = minEpochMs,
                            maxAgeMs = HOME_HIJACK_LOG_MAX_AGE_MS,
                        ) ?: continue
                        val hostedAtEpoch = displayHostedEpochMs[hijack.displayId] ?: 0L
                        if (hostedAtEpoch > 0L && hijack.eventEpochMs < hostedAtEpoch - 150L) continue
                        handleStreamedHomeHijack(hijack)
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (t: Throwable) {
                if (homeMonitorRunning) {
                    Log.w(TAG, "home hijack monitor loop error: ${t.javaClass.simpleName}: ${t.message}")
                    try {
                        Thread.sleep(600L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            } finally {
                runCatching { process?.destroy() }
                synchronized(homeMonitorLock) {
                    if (homeMonitorProcess === process) {
                        homeMonitorProcess = null
                    }
                }
            }
        }
    }

    private fun handleStreamedHomeHijack(hijack: HostedHomeHijackMatch) {
        val service = atmService ?: run {
            initActivityTaskManagerAndListener()
            atmService
        }
        val getTasks = atmGetTasksMethod
        if (service != null && getTasks != null) {
            val allTasks = queryRunningTasks(service, getTasks, 12)
            val d0 = allTasks.filter { it.displayId == Display.DEFAULT_DISPLAY }
            val deskIdx = d0.indexOfFirst { it.packageName == hostAppPackage }
            // 确认宿主当前位于 Display #0 前台或刚被 Launcher 顶下（避免用户在外部单独使用该软件时误拉起 One Step）
            if (deskIdx !in 0..2) return
            handleConfirmedHostedHomeHijack(service, d0[deskIdx].taskId, hijack)
        } else {
            handleConfirmedHostedHomeHijack(service, -1, hijack)
        }
    }

    private fun queryRecentHostedHomeHijack(): HostedHomeHijackMatch? {
        if (hostedPackages.isEmpty() && hostedUids.isEmpty()) return null
        val nowEpochMs = System.currentTimeMillis()
        // 使用基于时间戳的 -T（而非容易被 75ms 内数百条系统调试日志冲出的行数 -t 80）
        val sinceSec = ((nowEpochMs / 1000L) - 3L).coerceAtLeast(0L)
        val sinceArg = "$sinceSec.000"
        var process: java.lang.Process? = null
        val out = try {
            process = ProcessBuilder(
                "/system/bin/logcat",
                "-b",
                "system",
                "-d",
                "-v",
                "epoch",
                "-T",
                sinceArg,
                "-s",
                "ActivityTaskManager:I",
                "ActivityManager:I",
            ).redirectErrorStream(true).start()
            val future = submitStreamRead(process.inputStream, HOME_HIJACK_LOG_MAX_CHARS, "host-shell-home-logcat")
            val finished = process.waitFor(1200L, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                runCatching { process.inputStream.close() }
            }
            runCatching { future.get(300L, TimeUnit.MILLISECONDS).text }
                .getOrElse {
                    future.cancel(true)
                    null
                }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { process?.destroyForcibly() }
        } ?: return null
        return parseRecentHostedHomeHijack(
            logcatOutput = out,
            hostedPackages = hostedPackages,
            hostedUids = hostedUids,
            nowEpochMs = nowEpochMs,
            lastHandledEpochMs = lastHandledHomeHijackEpochMs,
            maxAgeMs = HOME_HIJACK_LOG_MAX_AGE_MS,
        )
    }

    private fun resolveHostTaskId(service: Any?): Int {
        val getTasks = atmGetTasksMethod ?: return -1
        if (service == null) return -1
        return queryRunningTasks(service, getTasks, 24)
            .firstOrNull { it.displayId == Display.DEFAULT_DISPLAY && it.packageName == hostAppPackage }
            ?.taskId ?: -1
    }

    private fun scheduleHomeHijackFollowUpCheck(requireDeskBelowTop: Boolean) {
        synchronized(checkLock) {
            pendingHomeHijackRetry?.cancel(false)
            pendingHomeHijackRetry = containmentExecutor.schedule(
                {
                    runCatching {
                        val service = atmService
                        val hostTaskId = if (requireDeskBelowTop) {
                            val getTasks = atmGetTasksMethod ?: return@runCatching
                            if (service == null) return@runCatching
                            val allTasks = queryRunningTasks(service, getTasks, 24)
                            val display0Tasks = allTasks.filter { it.displayId == Display.DEFAULT_DISPLAY }
                            val deskIdx = display0Tasks.indexOfFirst { it.packageName == hostAppPackage }
                            if (deskIdx !in 1..3) return@runCatching
                            display0Tasks[deskIdx].taskId
                        } else {
                            resolveHostTaskId(service)
                        }
                        val hijack = queryRecentHostedHomeHijack() ?: return@runCatching
                        handleConfirmedHostedHomeHijack(service, hostTaskId, hijack)
                    }
                },
                75L,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun handleConfirmedHostedHomeHijack(
        service: Any?,
        hostTaskId: Int,
        hijack: HostedHomeHijackMatch,
        reason: String = "home_hijack_by_app",
    ) {
        synchronized(homeHijackLock) {
            if (hijack.eventEpochMs <= lastHandledHomeHijackEpochMs) return
            lastHandledHomeHijackEpochMs = hijack.eventEpochMs
            lastBackInjectAtMs = 0L
            lastBackInjectUptimeMs = 0L
            lastBackInjectDisplayId = Display.INVALID_DISPLAY
        }
        synchronized(checkLock) {
            pendingHomeHijackRetry?.cancel(false)
            pendingHomeHijackRetry = null
        }
        bringHostTaskToFront(service, hostTaskId, ensureViaAmStart = false)
        notifyDisplayRootExited(hijack.displayId, reason)
        // 30ms 快速复核：若系统转场在首次 moveTaskToFront 后仍把 Launcher 推到顶层，立即用 moveTaskToFront 抢回（抢在首帧前）
        containmentExecutor.schedule(
            {
                runCatching {
                    val svc = service ?: atmService ?: return@runCatching
                    val getTasks = atmGetTasksMethod ?: return@runCatching
                    val d0 = queryRunningTasks(svc, getTasks, 8)
                        .filter { it.displayId == Display.DEFAULT_DISPLAY }
                    val topPkg = d0.firstOrNull()?.packageName
                    if (topPkg != null && topPkg != hostAppPackage) {
                        val retryId = d0.firstOrNull { it.packageName == hostAppPackage }?.taskId ?: hostTaskId
                        bringHostTaskToFront(svc, retryId, ensureViaAmStart = false)
                    }
                }
            },
            30L,
            TimeUnit.MILLISECONDS,
        )
        // 120ms 最终兜底：仅在极端过渡态吞掉 moveTaskToFront 时才补一次 am start
        containmentExecutor.schedule(
            {
                runCatching {
                    val svc = service ?: atmService ?: return@runCatching
                    val getTasks = atmGetTasksMethod ?: return@runCatching
                    val d0 = queryRunningTasks(svc, getTasks, 8)
                        .filter { it.displayId == Display.DEFAULT_DISPLAY }
                    val topPkg = d0.firstOrNull()?.packageName
                    if (topPkg != null && topPkg != hostAppPackage) {
                        val fallbackId = d0.firstOrNull { it.packageName == hostAppPackage }?.taskId ?: hostTaskId
                        bringHostTaskToFront(svc, fallbackId, ensureViaAmStart = true)
                    }
                }
            },
            120L,
            TimeUnit.MILLISECONDS,
        )
        recordDiag(
            "I",
            "containment blocked HOME hijack by ${hijack.packageName ?: "uid=${hijack.uid}"} (disp=${hijack.displayId}) -> restored $hostAppPackage (task=$hostTaskId)",
        )
    }

    private fun resolveActiveVirtualDisplayForRootExit(): Int {
        val focused = lastFocusEnsureDisplayId
        if (focused > Display.DEFAULT_DISPLAY && virtualDisplays.containsKey(focused)) {
            return focused
        }
        return virtualDisplays.keys.firstOrNull { it > Display.DEFAULT_DISPLAY } ?: Display.INVALID_DISPLAY
    }

    private fun bringHostTaskToFront(
        service: Any?,
        hostTaskId: Int,
        ensureViaAmStart: Boolean = false,
    ) {
        val moveToFront = if (service != null && hostTaskId > 0) {
            atmMoveTaskToFrontMethod ?: service.javaClass.methods.firstOrNull { m ->
                m.name == "moveTaskToFront" && m.parameterTypes.size >= 3
            }?.also { atmMoveTaskToFrontMethod = it }
        } else {
            null
        }

        val callerPkg = if (Process.myUid() == 0) "android" else "com.android.shell"
        val moved = if (service != null && moveToFront != null && hostTaskId > 0) {
            runCatching {
                when (moveToFront.parameterTypes.size) {
                    5 -> {
                        moveToFront.invoke(service, null, callerPkg, hostTaskId, 0, null)
                        true
                    }
                    4 -> {
                        moveToFront.invoke(service, null, callerPkg, hostTaskId, 0)
                        true
                    }
                    3 -> {
                        moveToFront.invoke(service, hostTaskId, 0, null)
                        true
                    }
                    else -> false
                }
            }.onFailure { t ->
                recordDiag("W", "moveTaskToFront($hostTaskId, caller=$callerPkg) failed: ${t.cause ?: t}")
            }.getOrDefault(false)
        } else {
            false
        }
        if (!moved || ensureViaAmStart) {
            val componentStr = resolveHostLaunchComponent()
            runCatching {
                val p = Runtime.getRuntime().exec(
                    arrayOf(
                        "/system/bin/am",
                        "start",
                        "--display",
                        "0",
                        "-f",
                        "0x10020000",
                        "-n",
                        componentStr,
                    ),
                )
                try {
                    if (!p.waitFor(2, TimeUnit.SECONDS)) {
                        p.destroyForcibly()
                    }
                } finally {
                    runCatching { p.destroy() }
                }
            }.onFailure { t ->
                recordDiag("W", "am start fallback failed: $t")
            }
        }
    }

    private fun resolveHostLaunchComponent(): String {
        val resolved = runCatching {
            resolveShellContext()
                ?.packageManager
                ?.getLaunchIntentForPackage(hostAppPackage)
                ?.component
                ?.flattenToShortString()
        }.getOrNull()
        return resolved?.takeIf { it.isNotBlank() } ?: "$hostAppPackage/com.qingke.desk.onestep.MainActivity"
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
            val topAct = info.topActivity?.className ?: info.baseActivity?.className.orEmpty()
            val taskId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.taskId else @Suppress("DEPRECATION") info.id
            val displayId = extractTaskDisplayId(info)
            val userId = extractTaskUserId(info)
            val activityType = extractTaskActivityType(info)
            result.add(
                SimpleTaskInfo(
                    taskId = taskId,
                    displayId = displayId,
                    packageName = pkg,
                    userId = userId,
                    topActivityName = topAct,
                    activityType = activityType,
                ),
            )
        }
        return result
    }

    private fun extractTaskActivityType(info: ActivityManager.RunningTaskInfo): Int {
        return runCatching {
            val configField = info.javaClass.getField("configuration")
            val config = configField.get(info) ?: return 0
            val winConfigField = config.javaClass.getField("windowConfiguration")
            val winConfig = winConfigField.get(config) ?: return 0
            val getActivityType = winConfig.javaClass.getMethod("getActivityType")
            (getActivityType.invoke(winConfig) as? Int) ?: 0
        }.getOrDefault(0)
    }

    private fun extractTaskUserId(info: ActivityManager.RunningTaskInfo): Int {
        if (!taskUserIdLookupDone) {
            synchronized(taskUserIdInitLock) {
                if (!taskUserIdLookupDone) {
                    taskUserIdField = runCatching {
                        info.javaClass.getField("userId")
                    }.getOrElse {
                        runCatching {
                            var cls: Class<*>? = info.javaClass
                            var found: java.lang.reflect.Field? = null
                            while (cls != null) {
                                val f = runCatching { cls.getDeclaredField("userId") }.getOrNull()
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
                    taskUserIdLookupDone = true
                }
            }
        }
        return runCatching {
            taskUserIdField?.getInt(info) ?: 0
        }.getOrDefault(0)
    }

    private fun extractTaskDisplayId(info: ActivityManager.RunningTaskInfo): Int {
        if (!taskDisplayIdLookupDone) {
            synchronized(taskDisplayIdInitLock) {
                if (!taskDisplayIdLookupDone) {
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
                    taskDisplayIdLookupDone = true
                }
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
            ensureVirtualDisplayFocusedForTouch(displayId)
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
        if ((action and MotionEvent.ACTION_MASK) == MotionEvent.ACTION_UP) {
            containmentExecutor.execute {
                runCatching { ensureVirtualDisplayFocusedNow(displayId) }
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
        if (pointerIds.size < pointerCount || xs.size < pointerCount || ys.size < pointerCount) return
        if ((action and MotionEvent.ACTION_MASK) == MotionEvent.ACTION_DOWN) {
            ensureVirtualDisplayFocusedForTouch(displayId)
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
                logSkippedTouch(
                    displayId,
                    action,
                    pointerCount,
                    xs.firstOrNull() ?: 0f,
                    ys.firstOrNull() ?: 0f,
                    downTimeMs,
                    eventTimeMs,
                    trace.note,
                )
                return
            }
            for (sanitized in trace.events) {
                val res = injectSanitizedMotionEvent(displayId, im, inject, sanitized)
                logInjectedTouch(displayId, action, sanitized, trace.note, res)
            }
        }
        if ((action and MotionEvent.ACTION_MASK) == MotionEvent.ACTION_UP) {
            containmentExecutor.execute {
                runCatching { ensureVirtualDisplayFocusedNow(displayId) }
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
        val props = pointerPropsCache
        val coords = pointerCoordsCache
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
                    focusedTaskIdByDisplay[displayId] = targetTask.taskId
                    setFocused.invoke(service, targetTask.taskId)
                } else {
                    focusedTaskIdByDisplay.remove(displayId)
                }
            }
        }
    }

    private fun ensureVirtualDisplayFocusedForTouch(displayId: Int) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        val now = SystemClock.uptimeMillis()
        val displayChanged = lastFocusEnsureDisplayId != displayId
        if (!displayChanged && now - lastFocusEnsureMs < 1200L) return
        lastFocusEnsureDisplayId = displayId
        lastFocusEnsureMs = now
        val cachedTaskId = focusedTaskIdByDisplay[displayId]
        val service = atmService
        val setFocused = atmSetFocusedTaskMethod
        if (displayChanged && cachedTaskId != null && service != null && setFocused != null) {
            // 命中任务缓存时走 O(1) 单次聚焦，避免首帧 ACTION_DOWN 同步拉取全量任务栈造成尾延迟
            val fastOk = runCatching {
                setFocused.invoke(service, cachedTaskId)
                true
            }.getOrDefault(false)
            if (fastOk) {
                containmentExecutor.execute {
                    runCatching { ensureVirtualDisplayFocusedNow(displayId) }
                }
                return
            }
        }
        // 未命中缓存时异步聚焦，确保首帧触控注入零同步阻塞
        containmentExecutor.execute {
            runCatching { ensureVirtualDisplayFocusedNow(displayId) }
        }
    }

    private fun ensureWindowManagerResolved() {
        if (wmInitDone) return
        synchronized(wmInitLock) {
            if (wmInitDone) return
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
                wmSetDisplayImePolicyMethod = resolvedWm.javaClass.methods.firstOrNull { m ->
                    m.name == "setDisplayImePolicy" &&
                        m.parameterTypes.size == 2 &&
                        m.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        m.parameterTypes[1] == Int::class.javaPrimitiveType
                }
                wmSetShouldShowSystemDecorsMethod = resolvedWm.javaClass.methods.firstOrNull { m ->
                    m.name == "setShouldShowSystemDecors" &&
                        m.parameterTypes.size == 2 &&
                        m.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        m.parameterTypes[1] == Boolean::class.javaPrimitiveType
                }
                wmSetShouldShowImeMethod = resolvedWm.javaClass.methods.firstOrNull { m ->
                    m.name == "setShouldShowIme" &&
                        m.parameterTypes.size == 2 &&
                        m.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        m.parameterTypes[1] == Boolean::class.javaPrimitiveType
                }
                wmServiceObj = resolvedWm
            }
            wmInitDone = true
        }
    }

    private fun ensureClearSystemDecors(displayId: Int) {
        if (displayId <= Display.DEFAULT_DISPLAY) return
        ensureWindowManagerResolved()
        val wmService = wmServiceObj ?: return
        val setDecors = wmSetShouldShowSystemDecorsMethod ?: return
        if (wmSetDisplayImePolicyMethod != null) {
            runCatching { setDecors.invoke(wmService, displayId, false) }
        }
    }

    override fun setDisplayImePolicy(displayId: Int, imePolicy: Int): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY) return false
        desiredImePolicyByDisplay[displayId] = imePolicy
        if (appliedImePolicyByDisplay[displayId] == imePolicy) {
            return true
        }
        ensureWindowManagerResolved()
        val wmService = wmServiceObj ?: return false
        val setPolicy = wmSetDisplayImePolicyMethod
        val setDecors = wmSetShouldShowSystemDecorsMethod
        val setShouldShowIme = wmSetShouldShowImeMethod
        if (setPolicy == null && setShouldShowIme == null) return false
        val wantLocal = imePolicy == DISPLAY_IME_POLICY_LOCAL
        return try {
            var decorOk: Boolean? = null
            // API 30+ 直接使用 setDisplayImePolicy + setShouldShowIme 控制屏内输入法，
            // 显式关闭 setShouldShowSystemDecors(false) 避免 SystemUI 向虚拟屏下发幽灵状态栏 Decor Insets
            // 导致微信等自绘沉浸顶栏应用出现双层重复标题栏。
            if (setDecors != null) {
                val wantDecors = setPolicy == null && wantLocal
                decorOk = runCatching {
                    setDecors.invoke(wmService, displayId, wantDecors)
                    true
                }.onFailure { t ->
                    Log.w(TAG, "setShouldShowSystemDecors(d=$displayId, $wantDecors) failed: ${t.cause ?: t}")
                }.getOrDefault(false)
            }
            if (setShouldShowIme != null) {
                runCatching { setShouldShowIme.invoke(wmService, displayId, wantLocal) }
            }
            if (setPolicy != null) {
                setPolicy.invoke(wmService, displayId, imePolicy)
            }
            appliedImePolicyByDisplay[displayId] = imePolicy
            recordDiag("I", "setDisplayImePolicy(d=$displayId, policy=$imePolicy, decorOk=$decorOk) succeeded")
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
            lastBackInjectUptimeMs = SystemClock.uptimeMillis()
            lastBackInjectDisplayId = displayId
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
        if (inputInitDone) return
        synchronized(inputInitLock) {
            if (inputInitDone) return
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
                        injectInputEventMethod = injectMethod
                        inputManagerObj = imInstance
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
            } finally {
                inputInitDone = true
            }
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
        val cleanPkg = targetPackage?.trim()?.takeIf { ShellCommandSecurity.isValidPackageName(it) }
        if (targetUid > 0 && cleanPkg != null) {
            runCatching {
                val quotedPkg = ShellCommandSecurity.shellSingleQuote(cleanPkg)
                exec("/system/bin/cmd appops set $quotedPkg TAKE_AUDIO_FOCUS ignore >/dev/null 2>&1")
                audioFocusIgnoredPackage = cleanPkg
            }.onFailure { t ->
                Log.w(TAG, "set TAKE_AUDIO_FOCUS ignore($cleanPkg) failed: ${t.javaClass.simpleName}")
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
        if (!prevFocusPkg.isNullOrBlank() && ShellCommandSecurity.isValidPackageName(prevFocusPkg)) {
            runCatching {
                val quotedPkg = ShellCommandSecurity.shellSingleQuote(prevFocusPkg)
                exec("/system/bin/cmd appops set $quotedPkg TAKE_AUDIO_FOCUS default >/dev/null 2>&1")
            }.onFailure { t ->
                Log.w(TAG, "restore TAKE_AUDIO_FOCUS default($prevFocusPkg) failed: ${t.javaClass.simpleName}")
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
        if (viaSource != null && viaSource.state == AudioRecord.STATE_INITIALIZED) {
            return CapturedAudioHandle(record = viaSource)
        }
        runCatching { viaSource?.release() }
        return null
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

    private fun releaseAllResources() {
        touchSanitizer.clearAll()
        desiredImePolicyByDisplay.clear()
        appliedImePolicyByDisplay.clear()
        displaysWithObservedTask.clear()
        displayHostedAtMs.clear()
        displayHostedEpochMs.clear()
        displayByTaskId.clear()
        lastExitNotifyMsByDisplay.clear()
        boundClientToken?.let { token ->
            runCatching { token.unlinkToDeath(clientDeathRecipient, 0) }
        }
        boundClientToken = null
        eventCallback = null
        lastBackInjectAtMs = 0L
        lastHandledHomeHijackEpochMs = 0L
        lastFocusEnsureDisplayId = Display.INVALID_DISPLAY
        stopAudioCapture()
        hostedPackages.clear()
        hostedUids.clear()
        stopFallbackPoller()
        stopHomeHijackMonitor()
        synchronized(checkLock) {
            pendingCheck?.cancel(false)
            pendingCheck = null
            pendingHomeHijackRetry?.cancel(false)
            pendingHomeHijackRetry = null
        }
        val ids = virtualDisplays.keys.toList()
        ids.forEach { id ->
            virtualDisplays.remove(id)?.let { held ->
                runCatching { held.virtualDisplay.release() }
                runCatching { held.surface?.release() }
            }
        }
        runCatching { containmentExecutor.shutdownNow() }
        runCatching { execStreamPool.shutdownNow() }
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
        const val ROOT_EXIT_LAUNCH_GRACE_MS = 1200L
        const val ROOT_EXIT_NOTIFY_COOLDOWN_MS = 400L
        const val HOME_HIJACK_LOG_MAX_AGE_MS = 2500L
        const val HOME_HIJACK_LOG_MAX_CHARS = 128_000
        const val INJECT_INPUT_EVENT_MODE_ASYNC = 0
        const val MAX_POINTERS = 10
        const val DISPLAY_IME_POLICY_LOCAL = 0
        const val DISPLAY_IME_POLICY_FALLBACK_DISPLAY = 1
        const val AUDIO_MIXING_RULE_MATCH_ATTRIBUTE_USAGE = 0x1
        const val AUDIO_MIXING_RULE_MATCH_UID = 0x4
        const val AUDIO_MIX_ROUTE_FLAG_LOOP_BACK = 0x2
        const val AUDIO_MIX_ROUTE_FLAG_LOOP_BACK_RENDER = 0x3
        const val PER_USER_RANGE = 100_000
        const val SHELL_UID_CONST = 2000
        val SAFE_PKG_REGEX = Regex("^[A-Za-z0-9._]+$")

        // DisplayManager 隐藏与公开虚拟屏标志位（与 AOSP DisplayManager.java 完全对齐）
        const val VIRTUAL_DISPLAY_FLAG_PUBLIC = 1 shl 0
        const val VIRTUAL_DISPLAY_FLAG_PRESENTATION = 1 shl 1
        const val VIRTUAL_DISPLAY_FLAG_SECURE = 1 shl 2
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

internal fun shouldAllowTaskStayOnDefaultDisplay(
    packageName: String,
    topActivityName: String,
): Boolean {
    if (packageName.isBlank() || topActivityName.isBlank()) return false
    val pkg = packageName.lowercase(Locale.ROOT)
    val act = topActivityName.lowercase(Locale.ROOT)
    val isRideHailingOrDelivery = pkg.contains("didi") ||
        pkg.contains("huaxiaozhu") ||
        pkg.contains("caocao") ||
        pkg.contains("t3go") ||
        pkg.contains("dida") ||
        pkg.contains("hellobike") ||
        pkg.contains("jingyao") ||
        pkg.contains("ele.crowdsource") ||
        pkg.contains("meituan.banma") ||
        pkg.contains("dada") ||
        pkg.contains("driver") ||
        pkg.contains("siji")
    if (isRideHailingOrDelivery && (
            act.contains("dispatch") ||
                act.contains("grab") ||
                act.contains("order") ||
                act.contains("rush") ||
                act.contains("bidding") ||
                act.contains("rob") ||
                act.contains("listen") ||
                act.contains("alert") ||
                act.contains("popup")
            )
    ) {
        return true
    }
    return act.contains("cashier") ||
        act.contains("biometric") ||
        act.contains("fingerprint") ||
        act.contains("faceverify") ||
        act.contains("safepay")
}

/**
 * 解析或构造 UID 2000/0 shell 进程的最小 `ActivityThread` 系统上下文。
 *
 * 运行于已调用 `HiddenApiBypass.addHiddenApiExemptions("")` 的独立 shell 进程中，
 * 且反射设置内部字段外层包有 `runCatching` 并可回退至 `ActivityThread.systemMain()`。
 */
@SuppressLint("SoonBlockedPrivateApi", "DiscouragedPrivateApi", "PrivateApi")
internal fun resolveActivityThreadSystemContext(): Context? {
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
