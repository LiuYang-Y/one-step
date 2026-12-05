package com.qingke.desk.hosting

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.EnumMap
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 虚拟屏持有服务。
 *
 * 同时支持：
 * 1. 兼容旧版单槽位托管（[switchTarget] / [attach]）；
 * 2. **MiStep 多任务并发虚拟屏池**（[openOrUpdateSlot] / [attachSlotSurface] / [setSlotAspect] / [injectSlotTap] 等），
 *    支持「1 个主区域 + 多个顶部真实副任务 + 1 个独立竖屏副窗」同时在线，超额槽位自动休眠与唤醒。
 */
class VdHostService : Service() {

    inner class LocalBinder : Binder() {
        val service: VdHostService get() = this@VdHostService
    }

    private class ManagedSlot(
        val slotId: String,
        var target: HostTarget,
        var aspect: SlotAspect,
        var virtualDisplay: VirtualDisplay? = null,
        var shellOwnedDisplay: Boolean = false,
        var displayId: Int = Display.INVALID_DISPLAY,
        var surfaceToken: Long = 0L,
        var surface: Surface? = null,
        var state: HostState = HostState.Idle,
        var hibernated: Boolean = false,
        var attempt: Int = 0,
        var releasing: Boolean = false,
        var lastActiveAtMs: Long = System.currentTimeMillis(),
        var buildJob: Job? = null,
        var viewportOverride: SlotViewportSpec? = null,
        var lastBackTopActivity: String? = null,
        var lastBackAtMs: Long = 0L,
        var consecutiveRootBackCount: Int = 0,
        val opMutex: Mutex = Mutex(),
        val backCheckMutex: Mutex = Mutex(),
    ) {
        val hasLiveDisplay: Boolean
            get() = (virtualDisplay != null || shellOwnedDisplay) && displayId != Display.INVALID_DISPLAY

        fun toSnapshot(viewport: SlotViewportSpec) = HostedSlotSnapshot(
            slotId = slotId,
            target = target,
            aspect = aspect,
            viewport = viewport,
            state = state,
            hibernated = hibernated,
            lastActiveAtMs = lastActiveAtMs,
        )
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val inputDispatcher = Dispatchers.IO.limitedParallelism(2)

    private val displayManager by lazy { getSystemService(DisplayManager::class.java) }
    private val shellLock = Any()
    @Volatile
    private var shellPort: ShellPort? = null
    private var legacyBuildJob: Job? = null

    // ---- Legacy 单槽位状态（保持向后兼容） ----
    private var virtualDisplay: VirtualDisplay? = null
    private var legacyShellOwnedDisplay: Boolean = false
    private var displayId: Int = Display.INVALID_DISPLAY
    private var surface: Surface? = null
    private var width: Int = 0
    private var height: Int = 0
    private var densityDpi: Int = 0
    private var target: HostTarget = HostTargets.AMAP
    private var attempt: Int = 0
    private var releasing: Boolean = false
    private var stopped: Boolean = false

    private val _state = MutableStateFlow<HostState>(HostState.Idle)
    val state: StateFlow<HostState> = _state.asStateFlow()

    // ---- MiStep 多槽位并发池 ----
    private val viewportSpecs = EnumMap<SlotAspect, SlotViewportSpec>(SlotAspect::class.java).apply {
        put(SlotAspect.LANDSCAPE, SlotAspect.LANDSCAPE.defaultSpec())
        put(SlotAspect.PORTRAIT, SlotAspect.PORTRAIT.defaultSpec())
    }
    @Volatile
    private var windowingGlobalsConfigured: Boolean = false
    private val slots = LinkedHashMap<String, ManagedSlot>()
    private val _slotsState = MutableStateFlow<Map<String, HostedSlotSnapshot>>(emptyMap())
    val slotsState: StateFlow<Map<String, HostedSlotSnapshot>> = _slotsState.asStateFlow()

    private fun specFor(aspect: SlotAspect): SlotViewportSpec =
        viewportSpecs[aspect] ?: aspect.defaultSpec()

    private fun effectiveSpecFor(entry: ManagedSlot): SlotViewportSpec =
        entry.viewportOverride ?: specFor(entry.aspect)

    val currentDisplayId: Int get() = displayId
    val currentTarget: HostTarget get() = target

    override fun onCreate() {
        super.onCreate()
        HostLog.init(this)
        HostLog.i("VdHostService created")
        promoteToForeground()
        displayManager.registerDisplayListener(displayListener, mainHandler)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopped = false
        promoteToForeground()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder {
        stopped = false
        return binder
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        HostLog.i("VdHostService onTaskRemoved -> stopHosting")
        stopHosting()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        HostLog.i("VdHostService destroy")
        stopped = true
        legacyBuildJob?.cancel()
        legacyBuildJob = null
        runCatching { displayManager.unregisterDisplayListener(displayListener) }
        val remoteIds = ArrayList<Int>()
        val remotePkgs = ArrayList<String>()
        slots.values.forEach { entry ->
            entry.buildJob?.cancel()
            entry.buildJob = null
            if (entry.shellOwnedDisplay && entry.displayId != Display.INVALID_DISPLAY) {
                remoteIds.add(entry.displayId)
                remotePkgs.add(entry.target.packageName)
            }
            runCatching { entry.virtualDisplay?.release() }
            entry.virtualDisplay = null
            entry.shellOwnedDisplay = false
            entry.displayId = Display.INVALID_DISPLAY
        }
        slots.clear()
        if (legacyShellOwnedDisplay && displayId != Display.INVALID_DISPLAY) {
            remoteIds.add(displayId)
            remotePkgs.add(target.packageName)
        }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        legacyShellOwnedDisplay = false
        displayId = Display.INVALID_DISPLAY
        scope.cancel()
        synchronized(shellLock) {
            shellPort?.releaseDisplaysAndClose(remoteIds, remotePkgs)
            shellPort = null
        }
        super.onDestroy()
    }

    // ================================================================ MiStep 多槽位接口

    fun openOrUpdateSlot(slotId: String, targetApp: HostTarget, aspect: SlotAspect) {
        stopped = false
        val now = System.currentTimeMillis()
        val existing = slots[slotId]
        if (existing != null) {
            val prevPackage = existing.target.packageName
            val targetChanged = existing.target.component != targetApp.component
            val aspectChanged = existing.aspect != aspect
            existing.target = targetApp
            existing.aspect = aspect
            existing.lastActiveAtMs = now
            if (aspectChanged) {
                val spec = specFor(aspect)
                resizeSlotDisplay(existing, spec)
                if (existing.displayId != Display.INVALID_DISPLAY) {
                    val dId = existing.displayId
                    scope.launch { configureVirtualDisplayWindowing(dId) }
                }
            }
            if (targetChanged) {
                existing.attempt = 0
                if (existing.hasLiveDisplay) {
                    val dId = existing.displayId
                    scope.launch {
                        if (prevPackage != targetApp.packageName && !isPackageHostedElsewhere(prevPackage, slotId)) {
                            ensureShell().setHostedPackageDisplay(prevPackage, Display.INVALID_DISPLAY)
                        }
                        ensureShell().setHostedPackageDisplay(targetApp.packageName, dId)
                        launchAppInSlot(existing)
                    }
                } else if (existing.surface != null) {
                    startOrRebuildSlot(existing, "切换槽位应用 ${targetApp.label}")
                }
            }
            publishSlots()
            promoteToForeground()
            return
        }

        val entry = ManagedSlot(
            slotId = slotId,
            target = targetApp,
            aspect = aspect,
            state = HostState.Starting(null, 1),
            lastActiveAtMs = now,
        )
        slots[slotId] = entry
        enforceLiveSlotBudget(protectedSlotId = slotId)
        publishSlots()
        promoteToForeground()
    }

    fun attachSlotSurface(slotId: String, token: Long, surface: Surface) {
        stopped = false
        val entry = slots[slotId] ?: return
        entry.surfaceToken = token
        entry.surface = surface
        entry.lastActiveAtMs = System.currentTimeMillis()
        val spec = effectiveSpecFor(entry)
        HostLog.i("attachSlotSurface($slotId) token=$token ${spec.logicalWidth}x${spec.logicalHeight}@${spec.densityDpi}")

        if (entry.hasLiveDisplay && !entry.hibernated) {
            if (entry.shellOwnedDisplay) {
                val dId = entry.displayId
                scope.launch {
                    entry.opMutex.withLock {
                        if (entry.displayId != dId || entry.surface !== surface) return@withLock
                        val shell = ensureShell()
                        shell.resizeVirtualDisplay(dId, spec.logicalWidth, spec.logicalHeight, spec.densityDpi)
                        shell.setVirtualDisplaySurface(dId, surface)
                    }
                }
            } else {
                entry.virtualDisplay?.let { vd ->
                    runCatching {
                        vd.resize(spec.logicalWidth, spec.logicalHeight, spec.densityDpi)
                        vd.setSurface(surface)
                    }.onFailure {
                        HostLog.w("re-attach slot $slotId surface failed: ${it.javaClass.simpleName}")
                    }
                }
            }
            publishSlots()
            return
        }

        enforceLiveSlotBudget(protectedSlotId = slotId)
        val wasLive = entry.hasLiveDisplay
        entry.hibernated = false
        entry.attempt = 0
        startOrRebuildSlot(entry, if (!wasLive) "建屏托管 ${entry.target.label}" else "唤醒槽位 ${entry.target.label}")
    }

    fun detachSlotSurface(slotId: String, token: Long) {
        val entry = slots[slotId] ?: return
        if (entry.surfaceToken != token) {
            // 新视窗已经接管此槽位（如主副窗口瞬时互换），忽略旧 TextureView 的销毁回调
            return
        }
        entry.surface = null
        if (entry.shellOwnedDisplay && entry.displayId != Display.INVALID_DISPLAY) {
            val dId = entry.displayId
            scope.launch {
                entry.opMutex.withLock {
                    if (entry.surface == null && entry.displayId == dId) {
                        ensureShell().setVirtualDisplaySurface(dId, null)
                    }
                }
            }
        } else {
            entry.virtualDisplay?.let { vd ->
                runCatching { vd.setSurface(null) }
            }
        }
    }

    fun setSlotAspect(slotId: String, aspect: SlotAspect) {
        val entry = slots[slotId] ?: return
        if (entry.aspect == aspect && entry.viewportOverride == null) return
        entry.aspect = aspect
        entry.viewportOverride = null
        entry.lastActiveAtMs = System.currentTimeMillis()
        val spec = effectiveSpecFor(entry)
        resizeSlotDisplay(entry, spec)
        if (entry.displayId != Display.INVALID_DISPLAY) {
            val dId = entry.displayId
            scope.launch { configureVirtualDisplayWindowing(dId) }
        }
        publishSlots()
    }

    fun updateSlotViewport(slotId: String, spec: SlotViewportSpec) {
        if (spec.logicalWidth <= 0 || spec.logicalHeight <= 0 || spec.densityDpi <= 0) return
        val entry = slots[slotId] ?: return
        val prev = effectiveSpecFor(entry)
        if (abs(prev.logicalWidth - spec.logicalWidth) <= 8 &&
            abs(prev.logicalHeight - spec.logicalHeight) <= 8 &&
            prev.densityDpi == spec.densityDpi
        ) {
            return
        }
        entry.viewportOverride = spec
        entry.lastActiveAtMs = System.currentTimeMillis()
        resizeSlotDisplay(entry, spec)
        publishSlots()
    }

    fun updateViewportSpec(aspect: SlotAspect, spec: SlotViewportSpec) {
        if (spec.logicalWidth <= 0 || spec.logicalHeight <= 0 || spec.densityDpi <= 0) return
        val prev = specFor(aspect)
        if (abs(prev.logicalWidth - spec.logicalWidth) <= 8 &&
            abs(prev.logicalHeight - spec.logicalHeight) <= 8 &&
            prev.densityDpi == spec.densityDpi
        ) {
            return
        }
        viewportSpecs[aspect] = spec
        HostLog.i("updateViewportSpec($aspect) -> ${spec.logicalWidth}x${spec.logicalHeight}@${spec.densityDpi}")
        var anyChanged = false
        slots.values.forEach { slot ->
            if (slot.aspect == aspect && slot.viewportOverride == null) {
                anyChanged = true
                resizeSlotDisplay(slot, spec)
            }
        }
        if (anyChanged) {
            publishSlots()
        }
    }

    private fun resizeSlotDisplay(entry: ManagedSlot, spec: SlotViewportSpec) {
        if (entry.shellOwnedDisplay && entry.displayId != Display.INVALID_DISPLAY) {
            val dId = entry.displayId
            scope.launch {
                entry.opMutex.withLock {
                    if (entry.displayId == dId) {
                        ensureShell().resizeVirtualDisplay(dId, spec.logicalWidth, spec.logicalHeight, spec.densityDpi)
                    }
                }
            }
        } else {
            entry.virtualDisplay?.let { vd ->
                runCatching { vd.resize(spec.logicalWidth, spec.logicalHeight, spec.densityDpi) }
            }
        }
    }

    private fun isPackageHostedElsewhere(packageName: String, excludeSlotId: String): Boolean {
        return slots.values.any { other ->
            other.slotId != excludeSlotId &&
                other.hasLiveDisplay &&
                !other.hibernated &&
                other.target.packageName == packageName
        }
    }

    fun touchSlot(slotId: String) {
        val entry = slots[slotId] ?: return
        entry.lastActiveAtMs = System.currentTimeMillis()
    }

    fun wakeSlot(slotId: String) {
        val entry = slots[slotId] ?: return
        if (!entry.hibernated) return
        entry.hibernated = false
        entry.attempt = 0
        entry.lastActiveAtMs = System.currentTimeMillis()
        enforceLiveSlotBudget(protectedSlotId = slotId)
        if (entry.surface != null) {
            startOrRebuildSlot(entry, "唤醒槽位 ${entry.target.label}")
        } else {
            publishSlots()
        }
    }

    fun closeSlot(slotId: String) {
        val entry = slots.remove(slotId) ?: return
        releaseSlotDisplay(entry, cancelBuildJob = false)
        publishSlots()
        if (slots.isEmpty() && virtualDisplay == null) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        } else {
            promoteToForeground()
        }
    }

    fun closeAllSlots() {
        releaseAllSlots()
        publishSlots()
        if (virtualDisplay == null) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        }
    }

    fun injectSlotTouch(
        slotId: String,
        action: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long,
    ) {
        val entry = slots[slotId] ?: return
        val dId = entry.displayId
        if (dId <= Display.DEFAULT_DISPLAY) return
        if (action == android.view.MotionEvent.ACTION_DOWN || action == android.view.MotionEvent.ACTION_UP) {
            entry.lastActiveAtMs = System.currentTimeMillis()
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                entry.consecutiveRootBackCount = 0
                entry.lastBackTopActivity = null
            }
        }
        ensureShell().injectTouchFast(dId, action, x, y, downTimeMs, eventTimeMs)
    }

    fun injectSlotMultiTouch(
        slotId: String,
        action: Int,
        pointerCount: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        downTimeMs: Long,
        eventTimeMs: Long,
    ) {
        val entry = slots[slotId] ?: return
        val dId = entry.displayId
        if (dId <= Display.DEFAULT_DISPLAY || pointerCount <= 0) return
        val masked = action and android.view.MotionEvent.ACTION_MASK
        if (masked == android.view.MotionEvent.ACTION_DOWN || masked == android.view.MotionEvent.ACTION_UP) {
            entry.lastActiveAtMs = System.currentTimeMillis()
            if (masked == android.view.MotionEvent.ACTION_DOWN) {
                entry.consecutiveRootBackCount = 0
                entry.lastBackTopActivity = null
            }
        }
        ensureShell().injectMultiTouchFast(dId, action, pointerCount, pointerIds, xs, ys, downTimeMs, eventTimeMs)
    }

    fun injectSlotTap(slotId: String, x: Int, y: Int) {
        val entry = slots[slotId] ?: return
        entry.lastActiveAtMs = System.currentTimeMillis()
        injectToDisplay(entry.displayId, "/system/bin/input -d ${entry.displayId} tap $x $y")
    }

    fun injectSlotSwipe(slotId: String, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) {
        val entry = slots[slotId] ?: return
        entry.lastActiveAtMs = System.currentTimeMillis()
        val duration = durationMs.coerceIn(MIN_SWIPE_MS, MAX_SWIPE_MS)
        injectToDisplay(entry.displayId, "/system/bin/input -d ${entry.displayId} swipe $x1 $y1 $x2 $y2 $duration")
    }

    fun injectSlotKey(slotId: String, code: Int) {
        val entry = slots[slotId] ?: return
        entry.lastActiveAtMs = System.currentTimeMillis()
        if (!ensureShell().injectKeyFast(entry.displayId, code)) {
            injectToDisplay(entry.displayId, "/system/bin/input -d ${entry.displayId} keyevent $code")
        }
    }

    /**
     * 向指定槽位虚拟屏注入返回键，并在动画结束后检查该虚拟屏是否已无前台 Activity，
     * 或应用（如微信 `LauncherUI`）在根页面调用 `moveTaskToBack` 滞留原地；
     * 若确认已退出或连续两次根页面返回无效，则回调 [onAppExited] 回到主页面。
     */
    fun injectSlotBackOrDetectExit(slotId: String, onAppExited: () -> Unit) {
        val entry = slots[slotId] ?: return
        val dId = entry.displayId
        if (dId <= Display.DEFAULT_DISPLAY) return
        entry.lastActiveAtMs = System.currentTimeMillis()
        if (!ensureShell().injectKeyFast(dId, android.view.KeyEvent.KEYCODE_BACK)) {
            injectToDisplay(dId, "/system/bin/input -d $dId keyevent ${android.view.KeyEvent.KEYCODE_BACK}")
        }
        scope.launch {
            entry.backCheckMutex.withLock {
                delay(320L)
                if (slots[slotId] !== entry || entry.displayId != dId) return@withLock
                val res = ensureShell().exec("dumpsys activity activities | grep -E 'Display #|Task\\{|topResumedActivity|mResumedActivity'")
                if (!res.isSuccess) return@withLock
                val state = parseDisplayTopActivity(res.stdout, dId)
                val display0 = parseDisplayTopActivity(res.stdout, Display.DEFAULT_DISPLAY)
                if (slots[slotId] !== entry || entry.displayId != dId) return@withLock
                if (display0.topActivity != null && !display0.topActivity.startsWith("$packageName/")) {
                    HostLog.i("slot($slotId) display=$dId hijacked Display#0 (${display0.topActivity}) after BACK -> restore host & exit to home")
                    ensureShell().exec("am start -f 0x10020000 -n $packageName/com.qingke.desk.onestep.MainActivity")
                    onAppExited()
                    return@withLock
                }
                if (state.topActivity == null) {
                    if (state.hasVisibleTask) {
                        entry.consecutiveRootBackCount = 0
                        return@withLock
                    }
                    HostLog.i("slot($slotId) display=$dId has no topResumedActivity and no visible task after BACK -> exited")
                    onAppExited()
                    return@withLock
                }
                val now = System.currentTimeMillis()
                val sameRoot = state.taskSize <= 1 &&
                    entry.lastBackTopActivity == state.topActivity &&
                    (now - entry.lastBackAtMs) <= 1800L
                val stuckAtRoot = sameRoot && entry.consecutiveRootBackCount >= 2
                if (stuckAtRoot) {
                    HostLog.i("slot($slotId) display=$dId stuck at root ${state.topActivity} after 3x BACK -> exit to home")
                    entry.consecutiveRootBackCount = 0
                    entry.lastBackTopActivity = null
                    onAppExited()
                } else {
                    entry.lastBackTopActivity = state.topActivity
                    entry.lastBackAtMs = now
                    entry.consecutiveRootBackCount = when {
                        sameRoot -> entry.consecutiveRootBackCount + 1
                        state.taskSize <= 1 -> 1
                        else -> 0
                    }
                }
            }
        }
    }

    private fun parseDisplayTopActivity(dumpsysOut: String, displayId: Int): DisplayTopState =
        parseDisplayTopActivityState(dumpsysOut, displayId)

    fun execShellAction(command: String, onResult: (ShellResult) -> Unit = {}) {
        if (ShizukuGate.status(this) != ShizukuStatus.READY) {
            onResult(ShellResult(-1, "", "Shizuku not ready"))
            return
        }
        scope.launch {
            val res = ensureShell().exec(command)
            onResult(res)
        }
    }

    private fun enforceLiveSlotBudget(protectedSlotId: String) {
        val liveSlots = slots.values.filter { it.hasLiveDisplay && !it.hibernated }
        if (liveSlots.size < MAX_LIVE_SLOTS) return

        val candidate = liveSlots
            .filter { it.slotId != protectedSlotId }
            .sortedWith(
                compareBy<ManagedSlot> { it.surface != null }
                    .thenBy { it.lastActiveAtMs },
            )
            .firstOrNull() ?: return

        HostLog.i("hibernating slot ${candidate.slotId} (${candidate.target.label}) to respect MAX_LIVE_SLOTS=$MAX_LIVE_SLOTS")
        releaseSlotDisplay(candidate)
        candidate.hibernated = true
        candidate.state = HostState.Idle
    }

    private fun startOrRebuildSlot(entry: ManagedSlot, reason: String) {
        if (stopped) return
        val next = entry.attempt + 1
        if (next > MAX_ATTEMPTS) {
            entry.state = HostState.Failed("虚拟屏重试耗尽（$reason）")
            publishSlots()
            return
        }
        entry.attempt = next
        entry.buildJob?.cancel()
        entry.buildJob = scope.launch {
            if (next > 1) delay(REBUILD_DELAY_MS)
            if (stopped || !slots.containsKey(entry.slotId) || slots[entry.slotId] !== entry) return@launch
            buildAndLaunchSlot(entry)
        }
    }

    private suspend fun buildAndLaunchSlot(entry: ManagedSlot) {
        val status = ShizukuGate.status(this)
        if (status != ShizukuStatus.READY) {
            entry.state = HostState.Blocked(reasonFor(status))
            publishSlots()
            return
        }
        if (!entry.target.isInstalled(this)) {
            entry.state = HostState.Blocked(BlockReason.TargetMissing(entry.target.label, entry.target.packageName))
            publishSlots()
            return
        }
        val activeSurface = entry.surface
        if (activeSurface == null) {
            entry.state = HostState.Starting(null, entry.attempt)
            publishSlots()
            return
        }

        releaseSlotDisplay(entry, cancelBuildJob = false)

        val spec = effectiveSpecFor(entry)
        // 优先经由 Shizuku shell 用户服务（UID 2000）创建受信任 + 独立焦点虚拟屏，
        // 让微信朋友圈、B站视频详情、抖音设置页等二级 Activity 天然留在小窗内打开，不再跳回主屏。
        val shell = ensureShell()
        val shellDisplayId = entry.opMutex.withLock {
            shell.createVirtualDisplay(
                name = "$VD_NAME:${entry.slotId}",
                width = spec.logicalWidth,
                height = spec.logicalHeight,
                densityDpi = spec.densityDpi,
                surface = activeSurface,
            )
        }

        if (shellDisplayId > Display.DEFAULT_DISPLAY) {
            entry.virtualDisplay = null
            entry.shellOwnedDisplay = true
            entry.displayId = shellDisplayId
            HostLog.i("slot(${entry.slotId}) created trusted shell virtual display id=$shellDisplayId ${spec.logicalWidth}x${spec.logicalHeight}@${spec.densityDpi}")
        } else {
            val vd = try {
                displayManager.createVirtualDisplay(
                    "$VD_NAME:${entry.slotId}",
                    spec.logicalWidth,
                    spec.logicalHeight,
                    spec.densityDpi,
                    activeSurface,
                    VD_FLAGS,
                    null,
                    mainHandler,
                )
            } catch (t: Throwable) {
                HostLog.e("createVirtualDisplay(${entry.slotId}) failed", t)
                entry.state = HostState.Failed("创建虚拟屏失败：${t.message?.take(120) ?: t.javaClass.simpleName}")
                publishSlots()
                return
            }
            entry.virtualDisplay = vd
            entry.shellOwnedDisplay = false
            entry.displayId = vd.display.displayId
            HostLog.w("slot(${entry.slotId}) fell back to local virtual display id=${entry.displayId}")
            shell.setDisplayImePolicy(entry.displayId, 1)
        }

        entry.hibernated = false
        entry.state = HostState.Starting(entry.displayId, entry.attempt)
        publishSlots()

        // 注册防逃逸任务栈守卫：即便遇到特殊 singleTask/ROM 路由逃逸到 display 0，也会毫秒级拉回本小窗
        shell.setHostedPackageDisplay(entry.target.packageName, entry.displayId)
        configureVirtualDisplayWindowing(entry.displayId)
        launchAppInSlot(entry)
    }

    /**
     * 锁定虚拟屏自然旋转方向并开启 `ignore-orientation-request`：
     * 1. 阻止微信/抖音/哔哩哔哩等声明了 `screenOrientation="portrait"` 的应用将横屏虚拟屏旋转为 90° 竖屏，
     *    彻底消除 SurfaceFlinger 纵向塞入横屏表面时产生的约 61% 两侧大黑边与触控坐标错位；
     * 2. 配合 `sw600dp+` 密度与 `force_resizable_activities`，使应用满铺虚拟屏并激活平板/大屏横屏布局。
     */
    private suspend fun configureVirtualDisplayWindowing(targetDisplayId: Int) {
        if (targetDisplayId == Display.INVALID_DISPLAY) return
        val globalOnce = if (!windowingGlobalsConfigured) {
            windowingGlobalsConfigured = true
            "/system/bin/settings put global force_resizable_activities 1 >/dev/null 2>&1; " +
                "/system/bin/settings put global enable_freeform_support 1 >/dev/null 2>&1; "
        } else {
            ""
        }
        val cmd = buildString {
            append(globalOnce)
            append("/system/bin/wm set-fix-to-user-rotation -d ").append(targetDisplayId).append(" enabled >/dev/null 2>&1; ")
            append("/system/bin/wm user-rotation -d ").append(targetDisplayId).append(" lock 0 >/dev/null 2>&1; ")
            append("/system/bin/wm set-ignore-orientation-request -d ").append(targetDisplayId).append(" true >/dev/null 2>&1")
        }
        val res = ensureShell().exec(cmd)
        HostLog.i("configureVirtualDisplayWindowing(d=$targetDisplayId) -> ${res.summary()}")
    }

    private suspend fun launchAppInSlot(entry: ManagedSlot) {
        val id = entry.displayId
        if (id == Display.INVALID_DISPLAY) return
        val shell = ensureShell()
        val cmd = buildStartCommand(id, entry.target, clearTask = false)
        var result = shell.exec(cmd)
        HostLog.i("slot(${entry.slotId}) am start -> ${result.summary()}")

        val combined = "${result.stdout}\n${result.stderr}"
        if (result.isSuccess && combined.contains("Activity not started", ignoreCase = true)) {
            val retryCmd = buildStartCommand(id, entry.target, clearTask = true)
            result = shell.exec(retryCmd)
            HostLog.i("slot(${entry.slotId}) am start --activity-clear-task -> ${result.summary()}")
        }

        if (!result.isSuccess) {
            entry.state = HostState.Failed("拉起${entry.target.label}失败：${result.summary(120)}")
            publishSlots()
            return
        }

        delay(FIRST_FRAME_GRACE_MS)
        if (slots[entry.slotId] === entry && entry.displayId == id) {
            entry.state = HostState.Running(id, entry.attempt.coerceAtLeast(1))
            publishSlots()
        }
    }

    private fun releaseSlotDisplay(entry: ManagedSlot, cancelBuildJob: Boolean = true) {
        if (cancelBuildJob) {
            entry.buildJob?.cancel()
            entry.buildJob = null
        }
        entry.releasing = true
        val oldDisplayId = entry.displayId
        val wasShellOwned = entry.shellOwnedDisplay
        val oldPkg = entry.target.packageName
        runCatching { entry.virtualDisplay?.release() }
        entry.virtualDisplay = null
        entry.shellOwnedDisplay = false
        entry.displayId = Display.INVALID_DISPLAY
        entry.releasing = false
        if (oldDisplayId != Display.INVALID_DISPLAY) {
            val activeShell = synchronized(shellLock) { shellPort }
            if (activeShell != null) {
                scope.launch {
                    entry.opMutex.withLock {
                        if (wasShellOwned) {
                            activeShell.releaseVirtualDisplay(oldDisplayId)
                        } else if (!isPackageHostedElsewhere(oldPkg, entry.slotId)) {
                            activeShell.setHostedPackageDisplay(oldPkg, Display.INVALID_DISPLAY)
                        }
                    }
                }
            }
        }
    }

    private fun releaseAllSlots() {
        slots.values.forEach { releaseSlotDisplay(it) }
        slots.clear()
    }

    private fun publishSlots() {
        _slotsState.value = slots.mapValues { (_, v) -> v.toSnapshot(effectiveSpecFor(v)) }
    }

    // ================================================================ Legacy 单槽位接口

    fun switchTarget(newTarget: HostTarget) {
        stopped = false
        val changed = target.component != newTarget.component
        target = newTarget
        HostLog.i("switchTarget -> ${newTarget.label} (${newTarget.component})")
        promoteToForeground()

        val id = displayId
        val vd = virtualDisplay
        if (id != Display.INVALID_DISPLAY && (vd != null || legacyShellOwnedDisplay) && ShizukuGate.status(this) == ShizukuStatus.READY) {
            scope.launch {
                val cmd = buildStartCommand(id, newTarget)
                val result = ensureShell().exec(cmd)
                HostLog.i("switchTarget am start -> ${result.summary()}")
                if (result.isSuccess) {
                    _state.value = HostState.Running(id, attempt.coerceAtLeast(1))
                } else {
                    _state.value = HostState.Failed("拉起${newTarget.label}失败：${result.summary(160)}")
                }
            }
        } else if (changed && surface != null) {
            attempt = 0
            startOrRebuild("切换应用为 ${newTarget.label}")
        }
    }

    fun launchFreeformViaShell(targetApp: HostTarget, onResult: (Boolean) -> Unit = {}) {
        if (ShizukuGate.status(this) != ShizukuStatus.READY) {
            onResult(false)
            return
        }
        scope.launch {
            val shell = ensureShell()
            // 用户主动外发到主屏自由小窗/全屏前，先解除该包名的小窗防逃逸锁定
            shell.setHostedPackageDisplay(targetApp.packageName, Display.INVALID_DISPLAY)
            shell.exec("/system/bin/settings put global enable_freeform_support 1")
            val startCmd = if (targetApp.activityName.isNotBlank()) {
                "/system/bin/am start --windowingMode 5 -n ${targetApp.component}"
            } else {
                "/system/bin/monkey -p ${targetApp.packageName} -c android.intent.category.LAUNCHER 1"
            }
            val res = shell.exec(startCmd)
            HostLog.i("launchFreeformViaShell(${targetApp.label}) -> ${res.summary()}")
            onResult(res.isSuccess)
        }
    }

    fun attach(surface: Surface, width: Int, height: Int, densityDpi: Int) {
        stopped = false
        HostLog.i("attach surface ${width}x${height}@${densityDpi}")
        this.surface = surface
        this.width = width
        this.height = height
        this.densityDpi = densityDpi

        if (legacyShellOwnedDisplay && displayId != Display.INVALID_DISPLAY) {
            val dId = displayId
            scope.launch {
                val shell = ensureShell()
                shell.resizeVirtualDisplay(dId, width, height, densityDpi)
                shell.setVirtualDisplaySurface(dId, surface)
            }
            HostLog.i("re-attached to existing shell display $displayId")
            return
        }

        virtualDisplay?.let { vd ->
            if (vd.display.displayId == displayId) {
                runCatching {
                    vd.resize(width, height, densityDpi)
                    vd.setSurface(surface)
                }.onFailure { HostLog.w("re-attach surface failed: ${it.javaClass.simpleName}") }
                HostLog.i("re-attached to existing display $displayId")
                return
            }
        }

        if (displayId == Display.INVALID_DISPLAY || (virtualDisplay == null && !legacyShellOwnedDisplay)) {
            attempt = 0
            startOrRebuild("首次建屏")
        }
    }

    fun resize(width: Int, height: Int, densityDpi: Int) {
        if (width <= 0 || height <= 0) return
        if (width == this.width && height == this.height && densityDpi == this.densityDpi) return
        HostLog.i("resize ${this.width}x${this.height} -> ${width}x${height}@${densityDpi}")
        this.width = width
        this.height = height
        this.densityDpi = densityDpi
        if (legacyShellOwnedDisplay && displayId != Display.INVALID_DISPLAY) {
            val dId = displayId
            scope.launch { ensureShell().resizeVirtualDisplay(dId, width, height, densityDpi) }
        } else {
            virtualDisplay?.let { vd ->
                runCatching { vd.resize(width, height, densityDpi) }
                    .onFailure { HostLog.w("resize failed: ${it.javaClass.simpleName}") }
            }
        }
    }

    fun detachSurface() {
        HostLog.i("detach surface")
        surface = null
        if (legacyShellOwnedDisplay && displayId != Display.INVALID_DISPLAY) {
            val dId = displayId
            scope.launch { ensureShell().setVirtualDisplaySurface(dId, null) }
        } else {
            virtualDisplay?.let { vd ->
                runCatching { vd.setSurface(null) }
                    .onFailure { HostLog.w("setSurface(null) failed: ${it.javaClass.simpleName}") }
            }
        }
    }

    fun retryNow() {
        attempt = 0
        startOrRebuild("手动重试")
        slots.values.filter { it.state is HostState.Failed || it.state is HostState.Blocked }.forEach {
            it.attempt = 0
            startOrRebuildSlot(it, "手动重试")
        }
    }

    fun refreshShizuku() {
        if (stopped) return
        val status = ShizukuGate.status(this)
        HostLog.i("refresh shizuku -> $status")
        if (status != ShizukuStatus.READY) {
            _state.value = HostState.Blocked(reasonFor(status))
            slots.values.forEach {
                if (!it.hasLiveDisplay) {
                    it.state = HostState.Blocked(reasonFor(status))
                }
            }
            publishSlots()
            return
        }
        when (_state.value) {
            is HostState.Blocked, is HostState.Failed -> {
                if (surface != null) {
                    attempt = 0
                    startOrRebuild("Shizuku 恢复可用")
                }
            }

            else -> Unit
        }
        slots.values.forEach { slot ->
            if ((slot.state is HostState.Blocked || slot.state is HostState.Failed) && slot.surface != null) {
                slot.attempt = 0
                startOrRebuildSlot(slot, "Shizuku 恢复可用")
            }
        }
    }

    fun stopHosting() {
        HostLog.i("stop hosting")
        stopped = true
        legacyBuildJob?.cancel()
        legacyBuildJob = null
        val remoteIds = ArrayList<Int>()
        val remotePkgs = ArrayList<String>()
        slots.values.forEach { entry ->
            if (entry.shellOwnedDisplay && entry.displayId != Display.INVALID_DISPLAY) {
                remoteIds.add(entry.displayId)
                remotePkgs.add(entry.target.packageName)
            }
        }
        if (legacyShellOwnedDisplay && displayId != Display.INVALID_DISPLAY) {
            remoteIds.add(displayId)
            remotePkgs.add(target.packageName)
        }
        releaseAllSlots()
        publishSlots()
        releaseDisplay()
        _state.value = HostState.Idle
        synchronized(shellLock) {
            shellPort?.releaseDisplaysAndClose(remoteIds, remotePkgs)
            shellPort = null
        }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    // ---------------------------------------------------------------- 触摸注入

    fun injectTap(x: Int, y: Int) {
        injectToDisplay(displayId, "/system/bin/input -d $displayId tap $x $y")
    }

    fun injectSwipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) {
        val duration = durationMs.coerceIn(MIN_SWIPE_MS, MAX_SWIPE_MS)
        injectToDisplay(displayId, "/system/bin/input -d $displayId swipe $x1 $y1 $x2 $y2 $duration")
    }

    fun injectKey(code: Int) {
        injectToDisplay(displayId, "/system/bin/input -d $displayId keyevent $code")
    }

    private fun injectToDisplay(targetDisplayId: Int, command: String) {
        if (targetDisplayId == Display.INVALID_DISPLAY) {
            HostLog.w("inject dropped: no display ($command)")
            return
        }
        scope.launch(inputDispatcher) {
            val result = ensureShell().exec(command)
            if (result.isSuccess) {
                HostLog.d("inject ok: $command")
            } else {
                HostLog.w("inject failed: ${result.summary(200)}")
            }
        }
    }

    // ---------------------------------------------------------------- 建屏与拉起

    private fun startOrRebuild(reason: String) {
        if (stopped) return
        val next = attempt + 1
        if (next > MAX_ATTEMPTS) {
            HostLog.e("give up: $reason (already $MAX_ATTEMPTS attempts)")
            _state.value = HostState.Failed("虚拟屏反复消失，已重试 $MAX_ATTEMPTS 次仍未恢复（$reason）")
            return
        }
        attempt = next
        legacyBuildJob?.cancel()
        legacyBuildJob = scope.launch {
            HostLog.i("start/rebuild #$next: $reason")
            if (next > 1) delay(REBUILD_DELAY_MS)
            if (stopped) return@launch
            buildAndLaunch()
        }
    }

    private fun buildStartCommand(
        targetDisplayId: Int,
        appTarget: HostTarget,
        clearTask: Boolean = false,
    ): String {
        val clearFlag = if (clearTask) " --activity-clear-task -f 0x10000000" else " -f 0x10000000"
        return if (appTarget.activityName.isNotBlank()) {
            "/system/bin/am start --display $targetDisplayId$clearFlag -n ${appTarget.component}"
        } else {
            "/system/bin/am start --display $targetDisplayId$clearFlag ${appTarget.packageName}"
        }
    }

    private suspend fun buildAndLaunch() {
        val status = ShizukuGate.status(this)
        if (status != ShizukuStatus.READY) {
            HostLog.w("blocked: $status")
            _state.value = HostState.Blocked(reasonFor(status))
            return
        }
        if (!target.isInstalled(this)) {
            HostLog.w("target missing: ${target.packageName}")
            _state.value = HostState.Blocked(
                BlockReason.TargetMissing(target.label, target.packageName),
            )
            return
        }
        if (width <= 0 || height <= 0 || densityDpi <= 0) {
            HostLog.w("no surface size yet, stay in Starting")
            _state.value = HostState.Starting(displayId, attempt)
            return
        }

        releaseDisplay()

        val activeSurface = surface
        val shell = ensureShell()
        val shellDisplayId = if (activeSurface != null) {
            shell.createVirtualDisplay(VD_NAME, width, height, densityDpi, activeSurface)
        } else {
            Display.INVALID_DISPLAY
        }

        if (shellDisplayId > Display.DEFAULT_DISPLAY) {
            virtualDisplay = null
            legacyShellOwnedDisplay = true
            displayId = shellDisplayId
        } else {
            val vd = try {
                displayManager.createVirtualDisplay(
                    VD_NAME,
                    width,
                    height,
                    densityDpi,
                    activeSurface,
                    VD_FLAGS,
                    null,
                    mainHandler,
                )
            } catch (t: Throwable) {
                HostLog.e("createVirtualDisplay failed", t)
                val detail = t.message?.take(180) ?: t.javaClass.simpleName
                _state.value = HostState.Failed("创建虚拟屏失败：$detail")
                return
            }
            virtualDisplay = vd
            legacyShellOwnedDisplay = false
            displayId = vd.display.displayId
        }

        HostLog.i("virtual display created: id=$displayId shellOwned=$legacyShellOwnedDisplay ${width}x${height}@${densityDpi}")
        _state.value = HostState.Starting(displayId, attempt)

        shell.setHostedPackageDisplay(target.packageName, displayId)
        configureVirtualDisplayWindowing(displayId)
        val command = buildStartCommand(displayId, target)
        val result = shell.exec(command)
        HostLog.i("am start -> ${result.summary()}")
        if (!result.isSuccess) {
            _state.value = HostState.Failed("拉起${target.label}失败：${result.summary(160)}")
            return
        }

        delay(FIRST_FRAME_GRACE_MS)
        if (_state.value is HostState.Starting) {
            _state.value = HostState.Running(displayId, attempt)
            HostLog.i("running on display $displayId")
        }
    }

    private fun releaseDisplay() {
        releasing = true
        val oldDisplayId = displayId
        val wasShellOwned = legacyShellOwnedDisplay
        val oldPkg = target.packageName
        runCatching { virtualDisplay?.release() }
            .onFailure { HostLog.w("release failed: ${it.javaClass.simpleName}") }
        virtualDisplay = null
        legacyShellOwnedDisplay = false
        displayId = Display.INVALID_DISPLAY
        releasing = false
        if (oldDisplayId != Display.INVALID_DISPLAY) {
            val activeShell = synchronized(shellLock) { shellPort }
            if (activeShell != null) {
                scope.launch {
                    if (wasShellOwned) {
                        activeShell.releaseVirtualDisplay(oldDisplayId)
                    } else {
                        activeShell.setHostedPackageDisplay(oldPkg, Display.INVALID_DISPLAY)
                    }
                }
            }
        }
    }

    private fun ensureShell(): ShellPort = synchronized(shellLock) {
        shellPort ?: ShellPort(applicationContext).also { shellPort = it }
    }

    private fun reasonFor(status: ShizukuStatus): BlockReason = when (status) {
        ShizukuStatus.NOT_INSTALLED -> BlockReason.ShizukuNotInstalled
        ShizukuStatus.NOT_RUNNING -> BlockReason.ShizukuNotRunning
        ShizukuStatus.NOT_AUTHORIZED -> BlockReason.ShizukuNotAuthorized
        ShizukuStatus.READY -> BlockReason.ShizukuNotRunning
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(removedId: Int) {
            if (stopped) return
            if (!releasing && removedId == displayId) {
                HostLog.w("display $removedId removed -> rebuild")
                virtualDisplay = null
                legacyShellOwnedDisplay = false
                displayId = Display.INVALID_DISPLAY
                startOrRebuild("虚拟屏 $removedId 消失")
                return
            }
            val slot = slots.values.firstOrNull { !it.releasing && it.displayId == removedId }
            if (slot != null) {
                HostLog.w("slot(${slot.slotId}) display $removedId removed -> rebuild")
                slot.virtualDisplay = null
                slot.shellOwnedDisplay = false
                slot.displayId = Display.INVALID_DISPLAY
                if (slot.surface != null) {
                    startOrRebuildSlot(slot, "虚拟屏 $removedId 消失")
                }
            }
        }

        override fun onDisplayChanged(displayId: Int) = Unit
    }

    private fun promoteToForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "应用托管",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "把第三方应用画进本应用界面时的常驻通知" },
            )
        }
        val activeLabels = slots.values.map { it.target.label }
        val titleText = if (activeLabels.isNotEmpty()) {
            "多窗工作台 · 正在托管 ${activeLabels.take(3).joinToString("、")}${if (activeLabels.size > 3) " 等${activeLabels.size}个应用" else ""}"
        } else {
            "正在托管 ${target.label}"
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(titleText)
            .setContentText("多任务虚拟屏画面实时输出至桌面工作区")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

        val fgsType = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                fgsType,
            )
        }.onFailure {
            HostLog.e("startForeground failed", it)
        }
    }

    private companion object {
        const val VD_NAME = "DeskTerminal:hosting"
        const val VD_FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

        /** 最大同时保活的真实虚拟屏数量（1 主区 + 1 竖屏副窗 + 4 顶部副窗 = 6）。超额副窗自动休眠。 */
        const val MAX_LIVE_SLOTS = 6

        const val MAX_ATTEMPTS = 3
        const val REBUILD_DELAY_MS = 600L
        const val FIRST_FRAME_GRACE_MS = 650L

        const val MIN_SWIPE_MS = 50
        const val MAX_SWIPE_MS = 1200

        const val CHANNEL_ID = "desk_hosting"
        const val NOTIFICATION_ID = 9101
    }
}

internal data class DisplayTopState(
    val topActivity: String?,
    val taskSize: Int,
    val hasVisibleTask: Boolean,
)

internal fun parseDisplayTopActivityState(dumpsysOut: String, displayId: Int): DisplayTopState {
    val marker = "Display #$displayId "
    var inTargetDisplay = false
    var topActivity: String? = null
    var taskSize = 1
    var recordedTopTaskSize = false
    var hasVisibleTask = false
    for (line in dumpsysOut.lineSequence()) {
        val trimmed = line.trimStart()
        if (trimmed.startsWith("Display #")) {
            if (inTargetDisplay) break
            inTargetDisplay = trimmed.startsWith(marker) || trimmed.startsWith("Display #$displayId(")
        } else if (inTargetDisplay) {
            if (trimmed.contains("Task{") && trimmed.contains("sz=")) {
                val szStr = trimmed.substringAfter("sz=").takeWhile { it.isDigit() }
                val sz = szStr.toIntOrNull()
                if (sz != null) {
                    if (!recordedTopTaskSize) {
                        taskSize = sz
                        recordedTopTaskSize = true
                    }
                    if (sz >= 1 && trimmed.contains("visible=true")) {
                        hasVisibleTask = true
                    }
                }
            } else if (
                trimmed.startsWith("topResumedActivity=ActivityRecord") ||
                trimmed.startsWith("mResumedActivity=ActivityRecord")
            ) {
                topActivity = trimmed.substringAfter(" u0 ", trimmed).substringBefore(" ")
            }
        }
    }
    return DisplayTopState(topActivity, taskSize, hasVisibleTask)
}
