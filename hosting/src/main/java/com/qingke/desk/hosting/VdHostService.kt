package com.qingke.desk.hosting

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.EnumMap
import kotlin.math.abs
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 虚拟屏持有服务。
 *
 * 同时支持：
 * 1. 兼容旧版单槽位托管（[switchTarget] / [attach]）；
 * 2. **OneStep 多任务并发虚拟屏池**（[openOrUpdateSlot] / [attachSlotSurface] / [setSlotAspect] / [injectSlotTap] 等），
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
        var renderingPaused: Boolean = false,
        var attempt: Int = 0,
        var releasing: Boolean = false,
        var lastActiveAtMs: Long = System.currentTimeMillis(),
        var buildJob: Job? = null,
        var fixedViewport: SlotViewportSpec? = null,
        var viewportOverride: SlotViewportSpec? = null,
        var lockedDensityDpi: Int = 0,
        var appliedWidth: Int = 0,
        var appliedHeight: Int = 0,
        var appliedDensityDpi: Int = 0,
        var displayCreatedUptimeMs: Long = 0L,
        var lastBackTopActivity: String? = null,
        var lastBackAtMs: Long = 0L,
        var consecutiveRootBackCount: Int = 0,
        var surfaceBindSeq: Long = 0L,
        var imePolicy: Int = IME_POLICY_FALLBACK_DISPLAY,
        var requestedOrientation: SlotOrientationRequest = SlotOrientationRequest.UNSPECIFIED,
        var preferAdoptDisplay0Task: Boolean = false,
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
            requestedOrientation = requestedOrientation,
        )
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, throwable ->
            HostLog.e("VdHostService uncaught coroutine exception", throwable)
        },
    )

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

    // ---- OneStep 多槽位并发池 ----
    private val viewportSpecs = EnumMap<SlotAspect, SlotViewportSpec>(SlotAspect::class.java).apply {
        put(SlotAspect.LANDSCAPE, SlotAspect.LANDSCAPE.defaultSpec())
        put(SlotAspect.PORTRAIT, SlotAspect.PORTRAIT.defaultSpec())
    }
    @Volatile
    private var windowingGlobalsConfigured: Boolean = false
    private val slots = LinkedHashMap<String, ManagedSlot>()
    private var defaultImePolicy: Int = IME_POLICY_FALLBACK_DISPLAY
    private val _slotsState = MutableStateFlow<Map<String, HostedSlotSnapshot>>(emptyMap())
    val slotsState: StateFlow<Map<String, HostedSlotSnapshot>> = _slotsState.asStateFlow()

    private val _slotRootExited = MutableSharedFlow<String>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val slotRootExited: SharedFlow<String> = _slotRootExited.asSharedFlow()

    private val _hostAnomalies = MutableSharedFlow<HostAnomalyEvent>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val hostAnomalies: SharedFlow<HostAnomalyEvent> = _hostAnomalies.asSharedFlow()

    private val unexpectedDropUptimeMs = ArrayDeque<Long>()
    private var lastShellDisconnectUptimeMs: Long = 0L
    private var lastAnomalyAlertUptimeMs: Long = 0L

    @Volatile
    private var lastResumeReclaimAtMs: Long = 0L

    @Volatile
    private var hostInBackground: Boolean = false
    private var pendingBgSuspendJob: Job? = null

    /** 最大同时保活虚拟屏数量：0 表示不限制（依赖顶部闲置冻结断流省电，仅在系统极端低内存时按需休眠）。 */
    @Volatile
    private var maxLiveSlotsLimit: Int = 0

    /** 当前主舞台并发可见槽位集合（如 2/3/4 窗分屏组合），预算回收时全体受保护不被误休眠。 */
    private val stageProtectedSlotIds = LinkedHashSet<String>()

    @Volatile
    private var orientationMonitorEnabled: Boolean = false
    @Volatile
    private var hostImeVisible: Boolean = false
    @Volatile
    private var hasActiveLiveSlots: Boolean = false
    @Volatile
    private var isTouchActive: Boolean = false
    @Volatile
    private var lastOrientationProbeMs: Long = 0L
    @Volatile
    private var lastTouchActivityUptimeMs: Long = 0L
    private var lastTapUpUptimeMs: Long = 0L
    private var lastTouchDownX: Float = 0f
    private var lastTouchDownY: Float = 0f
    private var lastTouchDownMs: Long = 0L
    private var orientationLoopJob: Job? = null
    private var orientationFastProbeJob: Job? = null
    private var resumeReclaimJob: Job? = null
    private val orientationProbeMutex = Mutex()

    private fun specFor(aspect: SlotAspect): SlotViewportSpec =
        viewportSpecs[aspect] ?: aspect.defaultSpec()

    private fun effectiveSpecFor(entry: ManagedSlot): SlotViewportSpec {
        val base = entry.fixedViewport ?: entry.viewportOverride ?: specFor(entry.aspect)
        val lockedDpi = entry.lockedDensityDpi
        return if (lockedDpi > 0 && base.densityDpi != lockedDpi) {
            base.copy(densityDpi = lockedDpi)
        } else {
            base
        }
    }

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
        if (intent?.action == ACTION_STOP_HOSTING) {
            HostLog.i("VdHostService received ACTION_STOP_HOSTING")
            stopHosting()
            return START_NOT_STICKY
        }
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

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            val emergencyCap = if (maxLiveSlotsLimit > 0) minOf(maxLiveSlotsLimit, EMERGENCY_LOW_MEM_CAP) else EMERGENCY_LOW_MEM_CAP
            mainHandler.post {
                if (!stopped) {
                    enforceLiveSlotBudget(protectedSlotId = "", overrideCap = emergencyCap)
                    publishSlots()
                }
            }
        }
    }

    override fun onDestroy() {
        HostLog.i("VdHostService destroy")
        stopped = true
        resumeReclaimJob?.cancel()
        resumeReclaimJob = null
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

    // ================================================================ OneStep 多槽位接口

    fun openOrUpdateSlot(
        slotId: String,
        targetApp: HostTarget,
        aspect: SlotAspect,
        fixedViewport: SlotViewportSpec? = null,
        initialViewportOverride: SlotViewportSpec? = null,
        preferAdoptDisplay0Task: Boolean = false,
    ) {
        stopped = false
        val now = System.currentTimeMillis()
        val existing = slots[slotId]
        if (existing != null) {
            val prevPackage = existing.target.packageName
            val targetChanged = existing.target.component != targetApp.component ||
                existing.target.userId != targetApp.userId
            val aspectChanged = existing.aspect != aspect
            existing.target = targetApp
            existing.aspect = aspect
            existing.lastActiveAtMs = now
            if (preferAdoptDisplay0Task) {
                existing.preferAdoptDisplay0Task = true
            }
            if (targetChanged) {
                existing.fixedViewport = fixedViewport
                existing.viewportOverride = if (fixedViewport != null) null else initialViewportOverride
                val targetSpec = effectiveSpecFor(existing)
                existing.lockedDensityDpi = targetSpec.densityDpi
                if (abs(existing.appliedWidth - targetSpec.logicalWidth) > 8 ||
                    abs(existing.appliedHeight - targetSpec.logicalHeight) > 8 ||
                    existing.appliedDensityDpi != targetSpec.densityDpi
                ) {
                    resizeSlotDisplay(existing, targetSpec)
                }
            } else if (aspectChanged && existing.fixedViewport == null) {
                val spec = initialViewportOverride ?: specFor(aspect)
                existing.viewportOverride = initialViewportOverride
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
                        if (isPackageHostedElsewhere(targetApp.packageName, slotId)) {
                            ensureShell().setHostedPackageDisplay(targetApp.packageName, Display.INVALID_DISPLAY)
                        } else {
                            ensureShell().setHostedPackageDisplay(targetApp.packageName, dId)
                        }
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
            fixedViewport = fixedViewport,
            viewportOverride = if (fixedViewport != null) null else initialViewportOverride,
            imePolicy = defaultImePolicy,
            preferAdoptDisplay0Task = preferAdoptDisplay0Task,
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
            val lockedDpi = entry.lockedDensityDpi.takeIf { it > 0 } ?: spec.densityDpi
            val needResize = abs(entry.appliedWidth - spec.logicalWidth) > 8 ||
                abs(entry.appliedHeight - spec.logicalHeight) > 8 ||
                (entry.appliedDensityDpi > 0 && entry.appliedDensityDpi != lockedDpi)
            if (needResize) {
                entry.appliedWidth = spec.logicalWidth
                entry.appliedHeight = spec.logicalHeight
                entry.appliedDensityDpi = lockedDpi
            }
            if (hostInBackground || entry.renderingPaused) {
                HostLog.d("attachSlotSurface($slotId) deferred while paused (bg=$hostInBackground paused=${entry.renderingPaused})")
                publishSlots()
                return
            }
            if (entry.shellOwnedDisplay) {
                val dId = entry.displayId
                val bindSeq = ++entry.surfaceBindSeq
                scope.launch {
                    entry.opMutex.withLock {
                        if (entry.displayId != dId ||
                            entry.surface !== surface ||
                            entry.surfaceBindSeq != bindSeq ||
                            hostInBackground ||
                            entry.renderingPaused
                        ) {
                            return@withLock
                        }
                        val shell = ensureShell()
                        if (needResize) {
                            shell.resizeVirtualDisplay(dId, spec.logicalWidth, spec.logicalHeight, lockedDpi)
                        }
                        shell.setVirtualDisplaySurface(dId, surface)
                        if (needResize) {
                            shell.setDisplayImePolicy(dId, entry.imePolicy)
                        }
                    }
                }
            } else {
                entry.virtualDisplay?.let { vd ->
                    runCatching {
                        if (needResize) {
                            vd.resize(spec.logicalWidth, spec.logicalHeight, lockedDpi)
                        }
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
        val bindSeq = ++entry.surfaceBindSeq
        if (entry.shellOwnedDisplay && entry.displayId != Display.INVALID_DISPLAY) {
            val dId = entry.displayId
            scope.launch {
                entry.opMutex.withLock {
                    if (entry.surface == null && entry.displayId == dId && entry.surfaceBindSeq == bindSeq) {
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

    /**
     * 当新 Surface 换绑后若目标应用处于完全静止画面、超过阈值仍未向新 BufferQueue 提交首帧时，
     * 在 UI 顶层遮罩保护下轻量触发虚拟屏重合成，促使 SurfaceFlinger 立即向新 Surface 输出一帧。
     */
    fun nudgeSlotSurfaceFrame(slotId: String, token: Long) {
        if (stopped || hostInBackground) return
        val entry = slots[slotId] ?: return
        if (entry.surfaceToken != token || !entry.hasLiveDisplay || entry.hibernated || entry.releasing || entry.renderingPaused) {
            return
        }
        val surf = entry.surface ?: return
        if (!surf.isValid) return
        if (entry.shellOwnedDisplay) {
            val dId = entry.displayId
            if (dId <= Display.DEFAULT_DISPLAY) return
            scope.launch {
                if (entry.surfaceToken == token && entry.displayId == dId && !hostInBackground && !entry.renderingPaused) {
                    ensureShell().refreshVirtualDisplaySurface(dId)
                }
            }
        } else {
            entry.virtualDisplay?.let { vd ->
                runCatching {
                    vd.setSurface(null)
                    vd.setSurface(surf)
                }
            }
        }
    }

    fun setSlotAspect(slotId: String, aspect: SlotAspect) {
        switchSlotAspectWithSpec(slotId, aspect, null, slotScoped = false)
    }

    fun switchSlotAspectWithSpec(
        slotId: String,
        aspect: SlotAspect,
        spec: SlotViewportSpec? = null,
        slotScoped: Boolean = false,
    ) {
        if (!slotScoped && spec != null && spec.logicalWidth > 0 && spec.logicalHeight > 0 && spec.densityDpi > 0) {
            updateViewportSpec(aspect, spec)
        }
        val entry = slots[slotId] ?: return
        if (entry.fixedViewport != null) {
            if (entry.aspect == aspect) return
            entry.fixedViewport = null
        }
        if (spec == null && entry.aspect == aspect) {
            // 同方向收纳或主副互换时保持当前槽位的自定义 viewportOverride（例如抖音/快手原生比例）不被误清
            return
        }
        val aspectChanged = entry.aspect != aspect
        entry.aspect = aspect
        entry.viewportOverride = if (slotScoped) spec else null
        entry.lastActiveAtMs = System.currentTimeMillis()
        val resolvedSpec = effectiveSpecFor(entry)
        resizeSlotDisplay(entry, resolvedSpec, reconfigureWindowing = aspectChanged)
        publishSlots()
    }

    fun updateSlotViewport(slotId: String, spec: SlotViewportSpec) {
        if (spec.logicalWidth <= 0 || spec.logicalHeight <= 0 || spec.densityDpi <= 0) return
        val entry = slots[slotId] ?: return
        if (entry.fixedViewport != null) return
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

    fun clearSlotViewportOverride(slotId: String) {
        val entry = slots[slotId] ?: return
        if (entry.fixedViewport != null) return
        if (entry.viewportOverride == null) return
        entry.viewportOverride = null
        entry.lastActiveAtMs = System.currentTimeMillis()
        val resolved = effectiveSpecFor(entry)
        resizeSlotDisplay(entry, resolved)
        publishSlots()
    }

    fun setDefaultImePolicy(local: Boolean) {
        val desired = if (local) IME_POLICY_LOCAL else IME_POLICY_FALLBACK_DISPLAY
        defaultImePolicy = desired
        slots.keys.toList().forEach { id ->
            setSlotImePolicy(id, local)
        }
    }

    fun setHostImeVisible(visible: Boolean) {
        if (hostImeVisible == visible) return
        hostImeVisible = visible
        shellPort?.setHostImeVisibleFast(visible)
        if (visible) {
            orientationFastProbeJob?.cancel()
            orientationFastProbeJob = null
        }
    }

    fun setSlotImePolicy(slotId: String, local: Boolean) {
        val entry = slots[slotId] ?: return
        val desired = if (local) IME_POLICY_LOCAL else IME_POLICY_FALLBACK_DISPLAY
        if (entry.imePolicy == desired) return
        entry.imePolicy = desired
        val oldDisplayId = entry.displayId
        if (oldDisplayId > Display.DEFAULT_DISPLAY) {
            scope.launch {
                entry.opMutex.withLock {
                    if (entry.displayId != oldDisplayId || entry.imePolicy != desired || entry.releasing) {
                        return@withLock
                    }
                    val shell = ensureShell()
                    shell.setDisplayImePolicy(oldDisplayId, desired)
                    shell.resetVirtualDisplayFocusCacheFast()
                }
            }
        }
    }

    fun updateViewportSpec(aspect: SlotAspect, spec: SlotViewportSpec) {
        if (spec.logicalWidth <= 0 || spec.logicalHeight <= 0 || spec.densityDpi <= 0) return
        val prev = specFor(aspect)
        val specChanged = abs(prev.logicalWidth - spec.logicalWidth) > 8 ||
            abs(prev.logicalHeight - spec.logicalHeight) > 8 ||
            prev.densityDpi != spec.densityDpi
        if (specChanged) {
            viewportSpecs[aspect] = spec
            HostLog.i("updateViewportSpec($aspect) -> ${spec.logicalWidth}x${spec.logicalHeight}@${spec.densityDpi}")
        }
        var anyChanged = false
        slots.values.forEach { slot ->
            if (slot.aspect == aspect && slot.fixedViewport == null && slot.viewportOverride == null) {
                val needResize = specChanged ||
                    abs(slot.appliedWidth - spec.logicalWidth) > 8 ||
                    abs(slot.appliedHeight - spec.logicalHeight) > 8
                if (needResize) {
                    anyChanged = true
                    resizeSlotDisplay(slot, spec)
                }
            }
        }
        if (anyChanged) {
            publishSlots()
        }
    }

    private fun resizeSlotDisplay(
        entry: ManagedSlot,
        spec: SlotViewportSpec,
        reconfigureWindowing: Boolean = false,
    ) {
        val lockedDpi = entry.lockedDensityDpi.takeIf { it > 0 } ?: spec.densityDpi
        val safeW = spec.logicalWidth
        val safeH = spec.logicalHeight
        if (entry.hasLiveDisplay &&
            entry.appliedWidth == safeW &&
            entry.appliedHeight == safeH &&
            (entry.appliedDensityDpi == 0 || entry.appliedDensityDpi == lockedDpi)
        ) {
            return
        }
        val prevW = entry.appliedWidth
        val prevH = entry.appliedHeight
        entry.appliedWidth = safeW
        entry.appliedHeight = safeH
        entry.appliedDensityDpi = lockedDpi
        if (entry.shellOwnedDisplay && entry.displayId != Display.INVALID_DISPLAY) {
            val dId = entry.displayId
            val sId = entry.slotId
            scope.launch {
                entry.opMutex.withLock {
                    if (entry.displayId == dId) {
                        ensureShell().resizeVirtualDisplay(dId, safeW, safeH, lockedDpi)
                        if (reconfigureWindowing) {
                            configureVirtualDisplayWindowing(dId)
                        }
                        com.qingke.desk.hosting.ui.OneStepSlotSnapshotRegistry.markResizeCommitted(sId, safeW, safeH)
                    }
                }
            }
        } else {
            entry.virtualDisplay?.let { vd ->
                runCatching {
                    val curSurface = entry.surface
                    val needRebind = shouldRebindSurfaceOnResize(prevW, prevH, safeW, safeH)
                    if (needRebind && curSurface != null && curSurface.isValid) {
                        vd.setSurface(null)
                        vd.resize(safeW, safeH, lockedDpi)
                        vd.setSurface(curSurface)
                    } else {
                        vd.resize(safeW, safeH, lockedDpi)
                    }
                    com.qingke.desk.hosting.ui.OneStepSlotSnapshotRegistry.markResizeCommitted(entry.slotId, safeW, safeH)
                }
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

    fun ensureSlotHosted(slotId: String, refreshSurface: Boolean = false) {
        if (stopped) return
        val entry = slots[slotId] ?: return
        if (!entry.hasLiveDisplay || entry.hibernated) return
        scope.launch {
            ensureSlotHostedInternal(entry, refreshSurface = refreshSurface)
        }
    }

    fun reclaimAndRefreshSlotsOnResume(prioritySlotIds: List<String>) {
        if (stopped) return
        lastResumeReclaimAtMs = android.os.SystemClock.uptimeMillis()
        resumeReclaimJob?.cancel()
        resumeReclaimJob = scope.launch {
            delay(140L)
            val status = withContext(Dispatchers.IO) { ShizukuGate.status(this@VdHostService) }
            if (stopped || status != ShizukuStatus.READY) return@launch
            val prioritySet = prioritySlotIds.toSet()
            val orderedIds = buildList {
                prioritySlotIds.forEach { id ->
                    if (slots[id]?.let { it.hasLiveDisplay && !it.hibernated && !it.renderingPaused } == true && id !in this) {
                        add(id)
                    }
                }
                slots.values.forEach { slot ->
                    if (slot.hasLiveDisplay && !slot.hibernated && !slot.renderingPaused && slot.slotId !in this) {
                        add(slot.slotId)
                    }
                }
            }
            for (slotId in orderedIds) {
                if (stopped) return@launch
                val entry = slots[slotId] ?: continue
                val keepGoing = ensureSlotHostedInternal(
                    entry = entry,
                    refreshSurface = slotId in prioritySet,
                )
                if (!keepGoing) return@launch
            }
        }
    }

    private suspend fun ensureSlotHostedInternal(
        entry: ManagedSlot,
        refreshSurface: Boolean,
    ): Boolean {
        if (stopped || slots[entry.slotId] !== entry || !entry.hasLiveDisplay || entry.hibernated) {
            return true
        }
        val dId = entry.displayId
        if (dId <= Display.DEFAULT_DISPLAY) return true
        val statusNow = withContext(Dispatchers.IO) { ShizukuGate.status(this@VdHostService) }
        if (statusNow != ShizukuStatus.READY) {
            return true
        }
        return entry.opMutex.withLock {
            if (stopped || slots[entry.slotId] !== entry || entry.displayId != dId || entry.hibernated) {
                return@withLock true
            }
            val shell = ensureShell()
            val status = shell.reclaimPackageToDisplay(entry.target.packageName, entry.target.userId, dId)
            when (status) {
                RECLAIM_HOST_NOT_FOREGROUND -> {
                    HostLog.d("ensureSlotHosted(${entry.slotId}) skipped: host not foreground")
                    return@withLock false
                }

                RECLAIM_MOVED_FROM_DEFAULT -> {
                    HostLog.i("ensureSlotHosted(${entry.slotId}) reclaimed ${entry.target.packageName} back to display=$dId")
                    if (isPackageHostedElsewhere(entry.target.packageName, entry.slotId)) {
                        shell.setHostedPackageDisplay(entry.target.packageName, Display.INVALID_DISPLAY)
                    } else {
                        shell.setHostedPackageDisplay(entry.target.packageName, dId)
                    }
                    shell.setDisplayImePolicy(dId, entry.imePolicy)
                    configureVirtualDisplayWindowing(dId)
                    refreshSlotSurfaceLocked(entry, shell, dId)
                    delay(180L)
                    if (stopped || slots[entry.slotId] !== entry || entry.displayId != dId) {
                        return@withLock true
                    }
                    val verify = shell.execBounded(
                        "dumpsys activity activities | grep -E 'Display #|Task\\{|topResumedActivity|mResumedActivity'",
                        150_000,
                    )
                    if (verify.isSuccess) {
                        val state = parseDisplayTopActivity(verify.stdout, dId)
                        if (state.topActivity == null && !state.hasVisibleTask) {
                            HostLog.i("ensureSlotHosted(${entry.slotId}) display=$dId still inactive after move -> relaunch")
                            launchAppInSlot(entry)
                        }
                    }
                }

                RECLAIM_NOT_FOUND -> {
                    val verify = shell.execBounded(
                        "dumpsys activity activities | grep -E 'Display #|Task\\{|topResumedActivity|mResumedActivity'",
                        150_000,
                    )
                    val display0 = if (verify.isSuccess) parseDisplayTopActivity(verify.stdout, Display.DEFAULT_DISPLAY) else null
                    if (display0 != null && display0.topActivity != null && !display0.topActivity.startsWith("$packageName/")) {
                        return@withLock false
                    }
                    val targetState = if (verify.isSuccess) parseDisplayTopActivity(verify.stdout, dId) else null
                    if (targetState != null && (targetState.topActivity != null || targetState.hasVisibleTask)) {
                        if (refreshSurface) {
                            configureVirtualDisplayWindowing(dId)
                            refreshSlotSurfaceLocked(entry, shell, dId)
                        }
                    } else {
                        HostLog.i("ensureSlotHosted(${entry.slotId}) display=$dId empty -> relaunch ${entry.target.label}")
                        if (isPackageHostedElsewhere(entry.target.packageName, entry.slotId)) {
                            shell.setHostedPackageDisplay(entry.target.packageName, Display.INVALID_DISPLAY)
                        } else {
                            shell.setHostedPackageDisplay(entry.target.packageName, dId)
                        }
                        shell.setDisplayImePolicy(dId, entry.imePolicy)
                        configureVirtualDisplayWindowing(dId)
                        launchAppInSlot(entry)
                        refreshSlotSurfaceLocked(entry, shell, dId)
                    }
                }

                RECLAIM_ALREADY_HOSTED -> {
                    if (refreshSurface) {
                        configureVirtualDisplayWindowing(dId)
                        refreshSlotSurfaceLocked(entry, shell, dId)
                    }
                }
            }
            true
        }
    }

    private suspend fun refreshSlotSurfaceLocked(entry: ManagedSlot, shell: ShellPort, displayId: Int) {
        if (entry.shellOwnedDisplay) {
            shell.refreshVirtualDisplaySurface(displayId)
        } else {
            val vd = entry.virtualDisplay ?: return
            val cur = entry.surface ?: return
            if (cur.isValid) {
                runCatching {
                    vd.setSurface(null)
                    vd.setSurface(cur)
                }
            }
        }
    }

    fun focusSlot(slotId: String) {
        val entry = slots[slotId] ?: return
        val dId = entry.displayId
        if (dId <= Display.DEFAULT_DISPLAY || entry.hibernated || entry.releasing) return
        entry.lastActiveAtMs = System.currentTimeMillis()
        ensureShell().focusVirtualDisplayFast(dId)
    }

    fun clearFocusCache() {
        shellPort?.resetVirtualDisplayFocusCacheFast()
    }

    fun checkHostedHomeHijack() {
        shellPort?.checkHostedHomeHijackFast()
    }

    /**
     * 宿主退后台（onStop）时暂停全部虚拟屏渲染输出：
     * 仅解绑 Surface（setSurface(null)）并停止方向探测轮询，绝不销毁 VirtualDisplay 与内部 Task，
     * 消除后台持续渲染造成的发热与电量消耗。
     */
    fun scheduleSuspendRenderingForBackground(delayMs: Long = 1500L) {
        if (stopped || hostInBackground) return
        pendingBgSuspendJob?.cancel()
        pendingBgSuspendJob = scope.launch {
            delay(delayMs.coerceAtLeast(0L))
            pendingBgSuspendJob = null
            suspendAllRenderingForBackground()
        }
    }

    fun suspendAllRenderingForBackground() {
        pendingBgSuspendJob?.cancel()
        pendingBgSuspendJob = null
        if (stopped || hostInBackground) return
        hostInBackground = true
        orientationLoopJob?.cancel()
        orientationLoopJob = null
        orientationFastProbeJob?.cancel()
        orientationFastProbeJob = null
        val snapshot = slots.values.toList()
        HostLog.i("suspendAllRenderingForBackground(slots=${snapshot.size})")
        for (entry in snapshot) {
            if (!entry.hasLiveDisplay || entry.hibernated || entry.releasing) continue
            if (entry.shellOwnedDisplay) {
                val dId = entry.displayId
                scope.launch {
                    entry.opMutex.withLock {
                        if (hostInBackground && entry.displayId == dId && !entry.releasing) {
                            ensureShell().setVirtualDisplaySurface(dId, null)
                        }
                    }
                }
            } else {
                entry.virtualDisplay?.let { vd ->
                    runCatching { vd.setSurface(null) }
                        .onFailure { HostLog.w("bg setSurface(null) failed(${entry.slotId}): ${it.javaClass.simpleName}") }
                }
            }
        }
        if (legacyShellOwnedDisplay && displayId != Display.INVALID_DISPLAY) {
            val dId = displayId
            scope.launch {
                if (hostInBackground && displayId == dId) {
                    ensureShell().setVirtualDisplaySurface(dId, null)
                }
            }
        } else {
            virtualDisplay?.let { vd ->
                runCatching { vd.setSurface(null) }
            }
        }
    }

    /**
     * 宿主回到前台（onStart / onResume）时立即按优先级重绑所有活跃槽位 Surface 恢复渲染流。
     */
    fun resumeRenderingFromBackground(prioritySlotIds: List<String>) {
        pendingBgSuspendJob?.cancel()
        pendingBgSuspendJob = null
        if (stopped) return
        val wasBg = hostInBackground
        hostInBackground = false
        if (orientationMonitorEnabled && orientationLoopJob?.isActive != true) {
            setOrientationMonitorEnabled(true)
        }
        if (!wasBg) return
        HostLog.i("resumeRenderingFromBackground(priority=$prioritySlotIds)")
        val orderedEntries = buildList {
            val added = HashSet<String>()
            prioritySlotIds.forEach { id ->
                slots[id]?.let { entry ->
                    if (added.add(entry.slotId)) add(entry)
                }
            }
            slots.values.forEach { entry ->
                if (added.add(entry.slotId)) add(entry)
            }
        }
        for (entry in orderedEntries) {
            if (!entry.hasLiveDisplay || entry.hibernated || entry.releasing || entry.renderingPaused) continue
            val surf = entry.surface ?: continue
            if (!surf.isValid) continue
            rebindSlotSurfaceNow(entry, surf)
        }
        val legacySurface = surface
        if (legacySurface != null && legacySurface.isValid) {
            if (legacyShellOwnedDisplay && displayId != Display.INVALID_DISPLAY) {
                val dId = displayId
                scope.launch {
                    if (!hostInBackground && displayId == dId && surface === legacySurface) {
                        ensureShell().setVirtualDisplaySurface(dId, legacySurface)
                    }
                }
            } else {
                virtualDisplay?.let { vd ->
                    runCatching { vd.setSurface(legacySurface) }
                }
            }
        }
    }

    /**
     * 单槽位轻量断流（如顶部闲置副窗自动冻结）：仅 setSurface(null) 释放合成带宽，不销毁 VirtualDisplay 与内部 Task。
     */
    fun pauseSlotRendering(slotId: String) {
        val entry = slots[slotId] ?: return
        if (entry.renderingPaused) return
        entry.renderingPaused = true
        if (!entry.hasLiveDisplay || entry.hibernated || entry.releasing) return
        if (entry.shellOwnedDisplay) {
            val dId = entry.displayId
            scope.launch {
                entry.opMutex.withLock {
                    if (entry.renderingPaused && entry.displayId == dId && !entry.releasing) {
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

    /** 单槽位恢复渲染流（点击互换、触控或解锁常亮时立即重绑 Surface）。 */
    fun resumeSlotRendering(slotId: String) {
        val entry = slots[slotId] ?: return
        if (!entry.renderingPaused) return
        entry.renderingPaused = false
        entry.lastActiveAtMs = System.currentTimeMillis()
        if (hostInBackground || !entry.hasLiveDisplay || entry.hibernated || entry.releasing) return
        val surf = entry.surface ?: return
        if (!surf.isValid) return
        rebindSlotSurfaceNow(entry, surf)
    }

    private fun rebindSlotSurfaceNow(entry: ManagedSlot, surf: Surface) {
        val spec = effectiveSpecFor(entry)
        val lockedDpi = entry.lockedDensityDpi.takeIf { it > 0 } ?: spec.densityDpi
        val needResize = abs(entry.appliedWidth - spec.logicalWidth) > 8 ||
            abs(entry.appliedHeight - spec.logicalHeight) > 8 ||
            (entry.appliedDensityDpi > 0 && entry.appliedDensityDpi != lockedDpi)
        if (needResize) {
            entry.appliedWidth = spec.logicalWidth
            entry.appliedHeight = spec.logicalHeight
            entry.appliedDensityDpi = lockedDpi
        }
        if (entry.shellOwnedDisplay) {
            val dId = entry.displayId
            scope.launch {
                entry.opMutex.withLock {
                    if (hostInBackground || entry.renderingPaused || entry.releasing || entry.displayId != dId || entry.surface !== surf) {
                        return@withLock
                    }
                    val shell = ensureShell()
                    if (needResize) {
                        shell.resizeVirtualDisplay(dId, spec.logicalWidth, spec.logicalHeight, lockedDpi)
                    }
                    shell.setVirtualDisplaySurface(dId, surf)
                    shell.setDisplayImePolicy(dId, entry.imePolicy)
                }
            }
        } else {
            entry.virtualDisplay?.let { vd ->
                runCatching {
                    if (needResize) {
                        vd.resize(spec.logicalWidth, spec.logicalHeight, lockedDpi)
                    }
                    vd.setSurface(surf)
                }
            }
        }
    }

    /**
     * 一键弹射当前槽位应用至物理主屏 Display #0（解决支付/银行/生物识别/FLAG_SECURE 黑屏），
     * 优先 moveRootTaskToDisplay(taskId, 0)，失败自动降级 am start --display 0，并释放原虚拟屏槽位。
     */
    fun ejectSlotToNativeDisplay(slotId: String, onComplete: (Boolean) -> Unit = {}) {
        val entry = slots.remove(slotId)
        if (entry == null) {
            onComplete(false)
            return
        }
        entry.releasing = true
        entry.buildJob?.cancel()
        entry.buildJob = null
        publishSlots()
        if (slots.isEmpty() && virtualDisplay == null && !legacyShellOwnedDisplay) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        } else {
            promoteToForeground()
        }

        val dId = entry.displayId
        val pkg = entry.target.packageName
        val act = entry.target.activityName
        val userId = entry.target.userId.coerceAtLeast(0)
        scope.launch {
            var ejected = false
            try {
                val shellReady = withContext(Dispatchers.IO) {
                    ShizukuGate.status(this@VdHostService) == ShizukuStatus.READY
                }
                if (shellReady) {
                    val shell = ensureShell()
                    if (dId > Display.DEFAULT_DISPLAY) {
                        ejected = shell.ejectDisplayTasksToDefault(dId, pkg, userId)
                    }
                    if (!ejected && ShellCommandSecurity.isValidPackageName(pkg) && ShellCommandSecurity.isValidActivityName(act)) {
                        shell.setHostedPackageDisplay(pkg, Display.INVALID_DISPLAY)
                        val comp = ShellCommandSecurity.shellSingleQuote("$pkg/$act")
                        val fallbackCmd = "/system/bin/am start --user $userId --display 0 --windowingMode 1 -f 0x10200000 -n $comp"
                        val res = shell.exec(fallbackCmd)
                        ejected = res.isSuccess
                    } else if (ejected &&
                        needsFullscreenResetOnEject(pkg, Build.VERSION.SDK_INT) &&
                        ShellCommandSecurity.isValidPackageName(pkg) &&
                        ShellCommandSecurity.isValidActivityName(act)
                    ) {
                        val comp = ShellCommandSecurity.shellSingleQuote("$pkg/$act")
                        shell.exec("/system/bin/am start --user $userId --display 0 --windowingMode 1 -f 0x10200000 -n $comp")
                    }
                    if (ejected && dId > Display.DEFAULT_DISPLAY) {
                        // 留出短暂窗口给 ATM 完成 Task 迁移后再销毁原虚拟屏，避免误杀刚迁移的任务
                        delay(180L)
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    releaseSlotDisplay(entry, cancelBuildJob = false)
                }
                onComplete(ejected)
            }
        }
    }

    fun closeSlot(slotId: String) {
        val entry = slots.remove(slotId) ?: return
        releaseSlotDisplay(entry, cancelBuildJob = true)
        publishSlots()
        if (slots.isEmpty() && virtualDisplay == null && !legacyShellOwnedDisplay) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        } else {
            promoteToForeground()
        }
    }

    fun closeAllSlots() {
        releaseAllSlots()
        publishSlots()
        if (virtualDisplay == null && !legacyShellOwnedDisplay) {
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
        val entry = slots[slotId]
        val masked = action and android.view.MotionEvent.ACTION_MASK
        if (entry == null) {
            if (HostLog.isFileLoggingEnabled && masked != android.view.MotionEvent.ACTION_MOVE) {
                HostLog.event("VD_TOUCH", "DROPPED slot=$slotId act=$masked reason=slot_missing")
            }
            return
        }
        val dId = entry.displayId
        if (dId <= Display.DEFAULT_DISPLAY) {
            if (HostLog.isFileLoggingEnabled && masked != android.view.MotionEvent.ACTION_MOVE) {
                HostLog.event("VD_TOUCH", "DROPPED slot=$slotId display=$dId act=$masked reason=invalid_display")
            }
            return
        }
        if (entry.renderingPaused) {
            resumeSlotRendering(slotId)
        }
        if (masked == android.view.MotionEvent.ACTION_DOWN) {
            isTouchActive = true
            lastTouchActivityUptimeMs = android.os.SystemClock.uptimeMillis()
            lastTouchDownX = x
            lastTouchDownY = y
            lastTouchDownMs = eventTimeMs
            entry.lastActiveAtMs = System.currentTimeMillis()
            entry.consecutiveRootBackCount = 0
            entry.lastBackTopActivity = null
        } else if (masked == android.view.MotionEvent.ACTION_UP) {
            isTouchActive = false
            val nowUptime = android.os.SystemClock.uptimeMillis()
            val elapsedSincePrevTap = if (lastTapUpUptimeMs > 0L) (nowUptime - lastTapUpUptimeMs).coerceAtLeast(0L) else Long.MAX_VALUE
            lastTouchActivityUptimeMs = nowUptime
            entry.lastActiveAtMs = System.currentTimeMillis()
            if (isTapLikeGestureForOrientationProbe(
                    downX = lastTouchDownX,
                    downY = lastTouchDownY,
                    upX = x,
                    upY = y,
                    durationMs = eventTimeMs - lastTouchDownMs,
                )
            ) {
                lastTapUpUptimeMs = nowUptime
                val vh = entry.appliedHeight.takeIf { it > 0 } ?: effectiveSpecFor(entry).logicalHeight
                if (shouldTriggerFastOrientationProbeOnTap(
                        imePolicy = entry.imePolicy,
                        tapY = y,
                        viewportHeight = vh,
                        elapsedSincePrevTapMs = elapsedSincePrevTap,
                        isImeVisibleOnHost = hostImeVisible,
                    )
                ) {
                    scheduleFastOrientationProbe()
                }
            }
        } else if (masked == android.view.MotionEvent.ACTION_CANCEL) {
            isTouchActive = false
        }
        val sent = ensureShell().injectTouchFast(dId, action, x, y, downTimeMs, eventTimeMs)
        if (!sent && HostLog.isFileLoggingEnabled && masked != android.view.MotionEvent.ACTION_MOVE) {
            HostLog.event("VD_TOUCH", "DROPPED slot=$slotId display=$dId act=$masked reason=shell_not_bound")
        }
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
        val entry = slots[slotId]
        val masked = action and android.view.MotionEvent.ACTION_MASK
        if (entry == null) {
            if (HostLog.isFileLoggingEnabled && masked != android.view.MotionEvent.ACTION_MOVE) {
                HostLog.event("VD_TOUCH", "DROPPED slot=$slotId act=$masked reason=slot_missing")
            }
            return
        }
        val dId = entry.displayId
        if (dId <= Display.DEFAULT_DISPLAY ||
            pointerCount <= 0 ||
            pointerIds.size < pointerCount ||
            xs.size < pointerCount ||
            ys.size < pointerCount
        ) {
            if (HostLog.isFileLoggingEnabled && masked != android.view.MotionEvent.ACTION_MOVE) {
                HostLog.event("VD_TOUCH", "DROPPED slot=$slotId display=$dId act=$masked ptrs=$pointerCount reason=invalid_display_or_ptrs")
            }
            return
        }
        if (entry.renderingPaused) {
            resumeSlotRendering(slotId)
        }
        if (masked == android.view.MotionEvent.ACTION_DOWN) {
            isTouchActive = true
            lastTouchActivityUptimeMs = android.os.SystemClock.uptimeMillis()
            lastTouchDownX = xs[0]
            lastTouchDownY = ys[0]
            lastTouchDownMs = eventTimeMs
            entry.lastActiveAtMs = System.currentTimeMillis()
            entry.consecutiveRootBackCount = 0
            entry.lastBackTopActivity = null
        } else if (masked == android.view.MotionEvent.ACTION_UP) {
            isTouchActive = false
            val nowUptime = android.os.SystemClock.uptimeMillis()
            val elapsedSincePrevTap = if (lastTapUpUptimeMs > 0L) (nowUptime - lastTapUpUptimeMs).coerceAtLeast(0L) else Long.MAX_VALUE
            lastTouchActivityUptimeMs = nowUptime
            entry.lastActiveAtMs = System.currentTimeMillis()
            if (isTapLikeGestureForOrientationProbe(
                    downX = lastTouchDownX,
                    downY = lastTouchDownY,
                    upX = xs[0],
                    upY = ys[0],
                    durationMs = eventTimeMs - lastTouchDownMs,
                )
            ) {
                lastTapUpUptimeMs = nowUptime
                val vh = entry.appliedHeight.takeIf { it > 0 } ?: effectiveSpecFor(entry).logicalHeight
                if (shouldTriggerFastOrientationProbeOnTap(
                        imePolicy = entry.imePolicy,
                        tapY = ys[0],
                        viewportHeight = vh,
                        elapsedSincePrevTapMs = elapsedSincePrevTap,
                        isImeVisibleOnHost = hostImeVisible,
                    )
                ) {
                    scheduleFastOrientationProbe()
                }
            }
        } else if (masked == android.view.MotionEvent.ACTION_CANCEL) {
            isTouchActive = false
        }
        val sent = ensureShell().injectMultiTouchFast(dId, action, pointerCount, pointerIds, xs, ys, downTimeMs, eventTimeMs)
        if (!sent && HostLog.isFileLoggingEnabled && masked != android.view.MotionEvent.ACTION_MOVE) {
            HostLog.event("VD_TOUCH", "DROPPED slot=$slotId display=$dId act=$masked reason=shell_not_bound")
        }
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

    fun pasteClipboardToSlot(
        slotId: String,
        sendEnter: Boolean,
        initialDelayMs: Long = 80L,
        enterDelayMs: Long = 100L,
        onComplete: (Boolean) -> Unit = {},
    ) {
        val entry = slots[slotId]
        val dId = entry?.displayId ?: Display.INVALID_DISPLAY
        if (entry == null || dId <= Display.DEFAULT_DISPLAY) {
            onComplete(false)
            return
        }
        entry.lastActiveAtMs = System.currentTimeMillis()
        scope.launch(inputDispatcher) {
            var completed = false
            try {
                if (initialDelayMs > 0L) delay(initialDelayMs)
                val shell = ensureShell()
                if (!shell.injectKeyFast(dId, android.view.KeyEvent.KEYCODE_PASTE)) {
                    shell.exec("/system/bin/input -d $dId keyevent ${android.view.KeyEvent.KEYCODE_PASTE}")
                }
                if (sendEnter) {
                    if (enterDelayMs > 0L) delay(enterDelayMs)
                    if (!shell.injectKeyFast(dId, android.view.KeyEvent.KEYCODE_ENTER)) {
                        shell.exec("/system/bin/input -d $dId keyevent ${android.view.KeyEvent.KEYCODE_ENTER}")
                    }
                }
                completed = true
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    onComplete(completed)
                }
            }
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
        scheduleFastOrientationProbe()
        scope.launch {
            entry.backCheckMutex.withLock {
                delay(320L)
                if (slots[slotId] !== entry || entry.displayId != dId) return@withLock
                val res = ensureShell().execBounded(
                    "dumpsys activity activities | grep -E 'Display #|Task\\{|topResumedActivity|mResumedActivity|ResumedActivity:|mFocusedApp'",
                    150_000,
                )
                if (!res.isSuccess) return@withLock
                if (hostInBackground) return@withLock
                val state = parseDisplayTopActivity(res.stdout, dId)
                if (slots[slotId] !== entry || entry.displayId != dId) return@withLock
                if (state.topActivity == null && !state.hasVisibleTask) {
                    HostLog.i("slot($slotId) display=$dId has no topResumedActivity and no visible task after BACK -> exited")
                    onAppExited()
                    return@withLock
                }
                val effectiveTop = state.topActivity ?: "visible_task_unknown_top"
                val now = System.currentTimeMillis()
                val (stuckAtRoot, nextCount) = evaluateConsecutiveRootBackDecision(
                    taskSize = state.taskSize,
                    lastBackTopActivity = entry.lastBackTopActivity,
                    currentTopActivity = effectiveTop,
                    elapsedSinceLastBackMs = now - entry.lastBackAtMs,
                    previousRootBackCount = entry.consecutiveRootBackCount,
                )
                if (stuckAtRoot) {
                    HostLog.i("slot($slotId) display=$dId stuck at root $effectiveTop after 2x BACK -> exit to home")
                    entry.consecutiveRootBackCount = 0
                    entry.lastBackTopActivity = null
                    onAppExited()
                } else {
                    entry.lastBackTopActivity = effectiveTop
                    entry.lastBackAtMs = now
                    entry.consecutiveRootBackCount = nextCount
                }
            }
        }
    }

    private fun parseDisplayTopActivity(dumpsysOut: String, displayId: Int): DisplayTopState =
        parseDisplayTopActivityState(dumpsysOut, displayId)

    fun execShellAction(command: String, onResult: (ShellResult) -> Unit = {}) {
        scope.launch {
            var result = ShellResult(-1, "", "cancelled")
            try {
                val status = withContext(Dispatchers.IO) { ShizukuGate.status(this@VdHostService) }
                result = if (status != ShizukuStatus.READY) {
                    ShellResult(-1, "", "Shizuku not ready")
                } else {
                    ensureShell().exec(command)
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    onResult(result)
                }
            }
        }
    }

    fun syncDiagnosticLogging(enabled: Boolean) {
        shellPort?.syncDiagnosticLoggingEnabled(enabled)
    }

    fun isShellReady(): Boolean = ShizukuGate.status(this) == ShizukuStatus.READY

    suspend fun dumpShellDiagnosticLog(): String? {
        if (!isShellReady()) return null
        return ensureShell().dumpDiagnosticLog()
    }

    suspend fun execShellBounded(command: String, maxOutputBytes: Int = 150_000): ShellResult {
        if (!isShellReady()) return ShellResult(-1, "", "shell not ready")
        return ensureShell().execBounded(command, maxOutputBytes)
    }

    fun describeActiveSlots(): String {
        if (slots.isEmpty()) return "(no active slots)"
        return slots.values.joinToString("\n") { s ->
            val spec = effectiveSpecFor(s)
            "slot=${s.slotId} pkg=${s.target.packageName} label=${s.target.label} displayId=${s.displayId} shellOwned=${s.shellOwnedDisplay} aspect=${s.aspect} vp=${spec.logicalWidth}x${spec.logicalHeight}@${spec.densityDpi} state=${s.state} hibernated=${s.hibernated} hasSurface=${s.surface != null}"
        }
    }

    fun setMaxLiveSlots(limit: Int) {
        val normalized = if (limit <= 0) 0 else limit.coerceIn(4, 64)
        if (maxLiveSlotsLimit == normalized) return
        maxLiveSlotsLimit = normalized
        HostLog.i("setMaxLiveSlots($normalized)")
        if (normalized > 0) {
            enforceLiveSlotBudget(protectedSlotId = "")
            publishSlots()
        }
    }

    fun setProtectedLiveSlots(slotIds: Set<String>) {
        stageProtectedSlotIds.clear()
        stageProtectedSlotIds.addAll(slotIds)
    }

    private fun enforceLiveSlotBudget(protectedSlotId: String, overrideCap: Int? = null) {
        val cap = overrideCap ?: maxLiveSlotsLimit
        if (cap <= 0) return
        while (true) {
            var liveCount = 0
            var candidate: ManagedSlot? = null
            for (slot in slots.values) {
                if (!slot.hasLiveDisplay || slot.hibernated) continue
                liveCount++
                if (slot.slotId == protectedSlotId || slot.slotId in stageProtectedSlotIds) continue
                val cur = candidate
                if (cur == null || compareEvictionOrder(slot, cur) < 0) {
                    candidate = slot
                }
            }
            if (liveCount < cap || candidate == null) return

            HostLog.i("hibernating slot ${candidate.slotId} (${candidate.target.label}) to respect maxLiveSlots=$cap")
            releaseSlotDisplay(candidate)
            candidate.hibernated = true
            candidate.state = HostState.Idle
        }
    }

    private fun compareEvictionOrder(a: ManagedSlot, b: ManagedSlot): Int {
        val aHasSurface = if (a.surface != null) 1 else 0
        val bHasSurface = if (b.surface != null) 1 else 0
        if (aHasSurface != bHasSurface) return aHasSurface - bHasSurface
        return a.lastActiveAtMs.compareTo(b.lastActiveAtMs)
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
        val status = withContext(Dispatchers.IO) { ShizukuGate.status(this@VdHostService) }
        if (status != ShizukuStatus.READY) {
            entry.state = HostState.Blocked(reasonFor(status))
            publishSlots()
            return
        }
        val installed = withContext(Dispatchers.IO) { entry.target.isInstalled(this@VdHostService) }
        if (!installed) {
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
            shell.createVirtualDisplayWithPolicy(
                name = "$VD_NAME:${entry.slotId}",
                width = spec.logicalWidth,
                height = spec.logicalHeight,
                densityDpi = spec.densityDpi,
                surface = activeSurface,
                imePolicy = entry.imePolicy,
            )
        }

        if (stopped || slots[entry.slotId] !== entry || entry.surface !== activeSurface) {
            if (shellDisplayId > Display.DEFAULT_DISPLAY) {
                withContext(NonCancellable) {
                    shell.releaseVirtualDisplay(shellDisplayId)
                }
            }
            return
        }

        if (shellDisplayId > Display.DEFAULT_DISPLAY) {
            entry.virtualDisplay = null
            entry.shellOwnedDisplay = true
            entry.displayId = shellDisplayId
            entry.displayCreatedUptimeMs = android.os.SystemClock.uptimeMillis()
            entry.lockedDensityDpi = spec.densityDpi
            entry.appliedWidth = spec.logicalWidth
            entry.appliedHeight = spec.logicalHeight
            entry.appliedDensityDpi = spec.densityDpi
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
                entry.state = HostState.Failed("创建虚拟屏失败，请重试或检查授权状态")
                publishSlots()
                return
            }
            if (stopped || slots[entry.slotId] !== entry) {
                runCatching { vd.release() }
                return
            }
            entry.virtualDisplay = vd
            entry.shellOwnedDisplay = false
            entry.displayId = vd.display.displayId
            entry.displayCreatedUptimeMs = android.os.SystemClock.uptimeMillis()
            entry.lockedDensityDpi = spec.densityDpi
            entry.appliedWidth = spec.logicalWidth
            entry.appliedHeight = spec.logicalHeight
            entry.appliedDensityDpi = spec.densityDpi
            HostLog.w("slot(${entry.slotId}) fell back to local virtual display id=${entry.displayId}")
            shell.setDisplayImePolicy(entry.displayId, entry.imePolicy)
        }

        entry.hibernated = false
        entry.state = HostState.Starting(entry.displayId, entry.attempt)
        publishSlots()

        // 注册防逃逸任务栈守卫：若同包名正同时运行原版+双开多个实例，则解除单包名防逃逸绑定避免互相抢拉
        if (isPackageHostedElsewhere(entry.target.packageName, entry.slotId)) {
            shell.setHostedPackageDisplay(entry.target.packageName, Display.INVALID_DISPLAY)
        } else {
            shell.setHostedPackageDisplay(entry.target.packageName, entry.displayId)
        }
        shell.setDisplayImePolicy(entry.displayId, entry.imePolicy)
        configureVirtualDisplayWindowing(entry.displayId)
        delay(35L)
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
            append("/system/bin/wm fixed-to-user-rotation -d ").append(targetDisplayId).append(" enabled >/dev/null 2>&1; ")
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

        if (entry.preferAdoptDisplay0Task) {
            entry.preferAdoptDisplay0Task = false
            // 微信等依赖 `--windowingMode 6 (MULTI_WINDOW)` 抑制无状态栏双标题栏缺陷的应用，
            // 必须走带 windowingMode 标志的 `am start` 路径，避免直接把 Display #0 FULLSCREEN(1) 任务搬入虚拟屏触发双标题栏。
            val needsExplicitWindowingMode =
                extraWindowingModeFlagForPackage(entry.target.packageName, Build.VERSION.SDK_INT).isNotEmpty()
            if (!needsExplicitWindowingMode) {
                var reclaimStatus = shell.reclaimPackageToDisplay(entry.target.packageName, entry.target.userId, id)
                if (reclaimStatus == RECLAIM_HOST_NOT_FOREGROUND) {
                    delay(90L)
                    if (slots[entry.slotId] !== entry || entry.displayId != id) return
                    reclaimStatus = shell.reclaimPackageToDisplay(entry.target.packageName, entry.target.userId, id)
                }
                if (reclaimStatus == RECLAIM_MOVED_FROM_DEFAULT || reclaimStatus == RECLAIM_ALREADY_HOSTED) {
                    HostLog.i(
                        "slot(${entry.slotId}) adopted live Display#0 task (${entry.target.packageName}@u${entry.target.userId}) into display=$id",
                    )
                    delay(FIRST_FRAME_GRACE_MS)
                    if (slots[entry.slotId] === entry && entry.displayId == id) {
                        entry.state = HostState.Running(id, entry.attempt.coerceAtLeast(1))
                        publishSlots()
                    }
                    return
                }
            }
        }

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
            HostLog.w("slot(${entry.slotId}) launch failed: ${result.summary(240)}")
            entry.state = HostState.Failed("未能启动 ${entry.target.label}，请点击重试")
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
                val remainingSamePkg = slots.values.firstOrNull {
                    it.slotId != entry.slotId &&
                        it.hasLiveDisplay &&
                        !it.hibernated &&
                        it.target.packageName == oldPkg
                }
                scope.launch {
                    entry.opMutex.withLock {
                        if (wasShellOwned) {
                            activeShell.releaseVirtualDisplay(oldDisplayId)
                        } else if (!isPackageHostedElsewhere(oldPkg, entry.slotId)) {
                            activeShell.setHostedPackageDisplay(oldPkg, Display.INVALID_DISPLAY)
                        }
                        if (remainingSamePkg != null && !isPackageHostedElsewhere(oldPkg, remainingSamePkg.slotId)) {
                            activeShell.setHostedPackageDisplay(oldPkg, remainingSamePkg.displayId)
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
        hasActiveLiveSlots = slots.values.any { it.hasLiveDisplay && !it.hibernated }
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
                    HostLog.w("switchTarget(${newTarget.packageName}) failed: ${result.summary(240)}")
                    _state.value = HostState.Failed("未能启动 ${newTarget.label}，请点击重试")
                }
            }
        } else if (changed && surface != null) {
            attempt = 0
            startOrRebuild("切换应用为 ${newTarget.label}")
        }
    }

    fun launchFreeformViaShell(targetApp: HostTarget, onResult: (Boolean) -> Unit = {}) {
        scope.launch {
            var success = false
            try {
                val status = withContext(Dispatchers.IO) { ShizukuGate.status(this@VdHostService) }
                if (status != ShizukuStatus.READY) {
                    return@launch
                }
                if (!ShellCommandSecurity.isValidPackageName(targetApp.packageName)) {
                    HostLog.w("launchFreeformViaShell rejected invalid package: ${targetApp.packageName}")
                    return@launch
                }
                if (targetApp.activityName.isNotBlank() && !ShellCommandSecurity.isValidActivityName(targetApp.activityName)) {
                    HostLog.w("launchFreeformViaShell rejected invalid activity: ${targetApp.activityName}")
                    return@launch
                }
                val safeUserId = targetApp.userId.coerceAtLeast(0)
                val shell = ensureShell()
                // 用户主动外发到主屏自由小窗/全屏前，先解除该包名的小窗防逃逸锁定
                shell.setHostedPackageDisplay(targetApp.packageName, Display.INVALID_DISPLAY)
                shell.exec("/system/bin/settings put global enable_freeform_support 1")
                val userFlag = if (safeUserId != 0) " --user $safeUserId" else ""
                val qPkg = ShellCommandSecurity.shellSingleQuote(targetApp.packageName)
                val startCmd = when {
                    targetApp.activityName.isNotBlank() ->
                        "/system/bin/am start$userFlag --windowingMode 5 -n ${ShellCommandSecurity.shellSingleQuote(targetApp.component)}"
                    safeUserId != 0 ->
                        "/system/bin/am start$userFlag --windowingMode 5 $qPkg"
                    else ->
                        "/system/bin/monkey -p $qPkg -c android.intent.category.LAUNCHER 1"
                }
                val res = shell.exec(startCmd)
                HostLog.i("launchFreeformViaShell(${targetApp.label}) -> ${res.summary()}")
                success = res.isSuccess
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    onResult(success)
                }
            }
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
        scope.launch {
            val status = withContext(Dispatchers.IO) { ShizukuGate.status(this@VdHostService) }
            if (stopped) return@launch
            HostLog.i("refresh shizuku -> $status")
            if (status != ShizukuStatus.READY) {
                _state.value = HostState.Blocked(reasonFor(status))
                slots.values.forEach {
                    if (!it.hasLiveDisplay) {
                        it.state = HostState.Blocked(reasonFor(status))
                    }
                }
                publishSlots()
                return@launch
            }
            when (_state.value) {
                is HostState.Blocked, is HostState.Failed -> {
                    if (surface != null) {
                        attempt = 0
                        startOrRebuild("Shizuku 恢复可用")
                    }
                }

                HostState.Idle, is HostState.Starting, is HostState.Running -> Unit
            }
            slots.values.forEach { slot ->
                if ((slot.state is HostState.Blocked || slot.state is HostState.Failed) && slot.surface != null) {
                    slot.attempt = 0
                    startOrRebuildSlot(slot, "Shizuku 恢复可用")
                }
            }
        }
    }

    fun setOrientationMonitorEnabled(enabled: Boolean) {
        if (orientationMonitorEnabled == enabled && (enabled == (orientationLoopJob?.isActive == true))) {
            return
        }
        orientationMonitorEnabled = enabled
        if (!enabled) {
            orientationLoopJob?.cancel()
            orientationLoopJob = null
            orientationFastProbeJob?.cancel()
            orientationFastProbeJob = null
            return
        }
        if (orientationLoopJob?.isActive == true) return
        orientationLoopJob = scope.launch(Dispatchers.IO) {
            var idleProbesWithoutChange = 0
            while (orientationMonitorEnabled && !stopped) {
                var changed = false
                if (!isTouchActive &&
                    hasActiveLiveSlots &&
                    ShizukuGate.status(this@VdHostService) == ShizukuStatus.READY
                ) {
                    changed = probeDisplayOrientationsOnce(force = false)
                }
                val sinceTouchMs = android.os.SystemClock.uptimeMillis() - lastTouchActivityUptimeMs
                if (changed || isTouchActive || sinceTouchMs < ORIENTATION_ACTIVE_WINDOW_MS) {
                    idleProbesWithoutChange = 0
                } else {
                    idleProbesWithoutChange = (idleProbesWithoutChange + 1).coerceAtMost(10)
                }
                val nextDelayMs = if (idleProbesWithoutChange >= 3) {
                    ORIENTATION_IDLE_POLL_MS
                } else {
                    ORIENTATION_ACTIVE_POLL_MS
                }
                delay(nextDelayMs)
            }
        }
    }

    private fun scheduleFastOrientationProbe() {
        if (!orientationMonitorEnabled || stopped || hostImeVisible) return
        orientationFastProbeJob?.cancel()
        orientationFastProbeJob = scope.launch(Dispatchers.IO) {
            val delays = longArrayOf(90L, 130L, 200L)
            for (waitMs in delays) {
                delay(waitMs)
                if (!orientationMonitorEnabled || stopped || isTouchActive || hostImeVisible) return@launch
                if (probeDisplayOrientationsOnce(force = true)) {
                    return@launch
                }
            }
        }
    }

    private suspend fun probeDisplayOrientationsOnce(force: Boolean = false): Boolean {
        if (!orientationMonitorEnabled || stopped || isTouchActive || hostImeVisible) return false
        val nowUptime = android.os.SystemClock.uptimeMillis()
        if (!force && (nowUptime - lastOrientationProbeMs) < 120L) return false
        if (!hasActiveLiveSlots || ShizukuGate.status(this) != ShizukuStatus.READY) return false
        return orientationProbeMutex.withLock {
            if (!orientationMonitorEnabled || stopped || isTouchActive || hostImeVisible) return@withLock false
            // 读取不可变 StateFlow 快照获取活跃虚拟屏 ID，避免在 IO 线程直接遍历主线程 LinkedHashMap
            val liveDisplayIds = _slotsState.value.values
                .asSequence()
                .filter { !it.hibernated }
                .mapNotNull { snapshot ->
                    val dId = when (val st = snapshot.state) {
                        is HostState.Running -> st.displayId
                        is HostState.Starting -> st.displayId
                        HostState.Idle, is HostState.Blocked, is HostState.Failed -> null
                    }
                    dId?.takeIf { it > Display.DEFAULT_DISPLAY }
                }
                .distinct()
                .toList()
            if (liveDisplayIds.isEmpty()) return@withLock false

            lastOrientationProbeMs = android.os.SystemClock.uptimeMillis()
            val shell = ensureShell()
            val res = shell.execBounded(
                "dumpsys activity activities | grep -E 'Display #[0-9]+|Hist +#[0-9]+|( |^)(mState|state)=[A-Z]|( |^)(mFinishing|finishing)=|requestedOrientation=|overrideOrientation=|mOrientation=|screenOrientation='",
                150_000,
            )
            val parsed = HashMap<Int, SlotOrientationRequest>()
            if (res.isSuccess && res.stdout.isNotBlank()) {
                parsed.putAll(parseDisplayTopOrientationRequests(res.stdout))
            }
            val needsWindowFallback = liveDisplayIds.any { dId -> parsed[dId] == null }
            if (needsWindowFallback) {
                val winRes = shell.execBounded(
                    "dumpsys window displays | grep -E 'Display: mDisplayId=|mCurrentAppOrientation=|mLastOrientation=|requestedOrientation=|overrideOrientation='",
                    150_000,
                )
                if (winRes.isSuccess && winRes.stdout.isNotBlank()) {
                    val winParsed = parseWindowDisplaysOrientations(winRes.stdout)
                    for (dId in liveDisplayIds) {
                        val fallbackOrient = winParsed[dId] ?: continue
                        if (parsed[dId] == null) {
                            parsed[dId] = fallbackOrient
                        }
                    }
                }
            }
            if (parsed.isEmpty()) return@withLock false
            var changed = false
            withContext(Dispatchers.Main.immediate) {
                for (entry in slots.values) {
                    if (!entry.hasLiveDisplay || entry.hibernated) continue
                    val nextOrient = parsed[entry.displayId] ?: continue
                    if (entry.requestedOrientation != nextOrient) {
                        HostLog.d("slot(${entry.slotId}) d=${entry.displayId} orientation: ${entry.requestedOrientation} -> $nextOrient")
                        entry.requestedOrientation = nextOrient
                        changed = true
                    }
                }
                if (changed) {
                    publishSlots()
                }
            }
            changed
        }
    }

    fun stopHosting() {
        HostLog.i("stop hosting")
        stopped = true
        orientationMonitorEnabled = false
        orientationLoopJob?.cancel()
        orientationLoopJob = null
        orientationFastProbeJob?.cancel()
        orientationFastProbeJob = null
        resumeReclaimJob?.cancel()
        resumeReclaimJob = null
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
        require(targetDisplayId >= 0) { "Invalid displayId: $targetDisplayId" }
        require(ShellCommandSecurity.isValidPackageName(appTarget.packageName)) {
            "Invalid packageName: ${appTarget.packageName}"
        }
        val safeUserId = appTarget.userId.coerceAtLeast(0)
        val clearFlag = if (clearTask) " --activity-clear-task -f 0x10000000" else " -f 0x10000000"
        val userFlag = if (safeUserId != 0) " --user $safeUserId" else ""
        val windowingModeFlag = extraWindowingModeFlagForPackage(appTarget.packageName, Build.VERSION.SDK_INT)
        return if (appTarget.activityName.isNotBlank()) {
            require(ShellCommandSecurity.isValidActivityName(appTarget.activityName)) {
                "Invalid activityName: ${appTarget.activityName}"
            }
            "/system/bin/am start$userFlag --display $targetDisplayId$windowingModeFlag$clearFlag -n ${ShellCommandSecurity.shellSingleQuote(appTarget.component)}"
        } else {
            "/system/bin/am start$userFlag --display $targetDisplayId$windowingModeFlag$clearFlag ${ShellCommandSecurity.shellSingleQuote(appTarget.packageName)}"
        }
    }

    private suspend fun buildAndLaunch() {
        val status = withContext(Dispatchers.IO) { ShizukuGate.status(this@VdHostService) }
        if (status != ShizukuStatus.READY) {
            HostLog.w("blocked: $status")
            _state.value = HostState.Blocked(reasonFor(status))
            return
        }
        val installed = withContext(Dispatchers.IO) { target.isInstalled(this@VdHostService) }
        if (!installed) {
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
            shell.createVirtualDisplayWithPolicy(VD_NAME, width, height, densityDpi, activeSurface, defaultImePolicy)
        } else {
            Display.INVALID_DISPLAY
        }

        if (stopped) {
            if (shellDisplayId > Display.DEFAULT_DISPLAY) {
                withContext(NonCancellable) {
                    shell.releaseVirtualDisplay(shellDisplayId)
                }
            }
            return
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
                _state.value = HostState.Failed("创建虚拟屏失败，请重试或检查授权状态")
                return
            }
            virtualDisplay = vd
            legacyShellOwnedDisplay = false
            displayId = vd.display.displayId
        }

        HostLog.i("virtual display created: id=$displayId shellOwned=$legacyShellOwnedDisplay ${width}x${height}@${densityDpi}")
        _state.value = HostState.Starting(displayId, attempt)

        shell.setHostedPackageDisplay(target.packageName, displayId)
        shell.setDisplayImePolicy(displayId, defaultImePolicy)
        configureVirtualDisplayWindowing(displayId)
        val command = buildStartCommand(displayId, target)
        val result = shell.exec(command)
        HostLog.i("am start -> ${result.summary()}")
        if (!result.isSuccess) {
            HostLog.w("buildAndLaunch(${target.packageName}) failed: ${result.summary(240)}")
            _state.value = HostState.Failed("未能启动 ${target.label}，请点击重试")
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
        shellPort ?: ShellPort(applicationContext).also { port ->
            port.onDisplayRootExited = { exitedDisplayId, reason ->
                mainHandler.post {
                    if (stopped) return@post
                    if (reason == "stack_empty" &&
                        android.os.SystemClock.uptimeMillis() - lastResumeReclaimAtMs < 1600L
                    ) {
                        return@post
                    }
                    val entry = slots.values.firstOrNull {
                        !it.releasing && !it.hibernated && it.displayId == exitedDisplayId
                    } ?: return@post
                    HostLog.i("slot(${entry.slotId}) display=$exitedDisplayId root exited ($reason) -> notify UI")
                    _slotRootExited.tryEmit(entry.slotId)
                }
            }
            port.onShellUnexpectedDisconnect = {
                mainHandler.post {
                    if (stopped) return@post
                    val now = android.os.SystemClock.uptimeMillis()
                    lastShellDisconnectUptimeMs = now
                    val liveShellSlots = slots.values.count {
                        !it.releasing && !it.hibernated && it.shellOwnedDisplay && it.displayId > Display.DEFAULT_DISPLAY
                    }
                    val totalLive = liveShellSlots + if (!releasing && legacyShellOwnedDisplay && displayId > Display.DEFAULT_DISPLAY) 1 else 0
                    HostLog.w("ANOMALY host-shell disconnected unexpectedly while $totalLive virtual display(s) were live")
                    maybeEmitHostShellDropAnomalyLocked(
                        nowUptimeMs = now,
                        shellUnexpectedlyDisconnected = true,
                        activeLiveDisplayCount = totalLive,
                    )
                }
            }
            shellPort = port
        }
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
            val now = android.os.SystemClock.uptimeMillis()
            if (!releasing && removedId == displayId) {
                HostLog.w("display $removedId removed -> rebuild")
                recordUnexpectedDisplayDropLocked(now)
                virtualDisplay = null
                legacyShellOwnedDisplay = false
                displayId = Display.INVALID_DISPLAY
                startOrRebuild("虚拟屏 $removedId 消失")
                return
            }
            val slot = slots.values.firstOrNull { !it.releasing && it.displayId == removedId }
            if (slot != null) {
                HostLog.w("slot(${slot.slotId}) display $removedId removed -> rebuild")
                recordUnexpectedDisplayDropLocked(now)
                val livedMs = if (slot.displayCreatedUptimeMs > 0L) (now - slot.displayCreatedUptimeMs) else 0L
                val afterShellDrop = lastShellDisconnectUptimeMs > 0L && (now - lastShellDisconnectUptimeMs) in 0L..3_000L
                // 槽位曾稳定运行超过 15 秒后因外部托管服务被系统杀后台而断流时，清零重试计数，防止多次系统清理后卡死在“重试耗尽”
                if (livedMs >= STABLE_DISPLAY_RESET_ATTEMPT_MS || afterShellDrop) {
                    slot.attempt = 0
                }
                slot.virtualDisplay = null
                slot.shellOwnedDisplay = false
                slot.displayId = Display.INVALID_DISPLAY
                slot.displayCreatedUptimeMs = 0L
                if (slot.surface != null) {
                    startOrRebuildSlot(slot, "虚拟屏 $removedId 消失")
                }
            }
        }

        override fun onDisplayChanged(displayId: Int) = Unit
    }

    private fun recordUnexpectedDisplayDropLocked(nowUptimeMs: Long) {
        unexpectedDropUptimeMs.addLast(nowUptimeMs)
        while (unexpectedDropUptimeMs.isNotEmpty() &&
            nowUptimeMs - unexpectedDropUptimeMs.first() > UNEXPECTED_DROP_WINDOW_MS
        ) {
            unexpectedDropUptimeMs.removeFirst()
        }
        val recentShellDrop = lastShellDisconnectUptimeMs > 0L &&
            (nowUptimeMs - lastShellDisconnectUptimeMs) in 0L..3_000L
        maybeEmitHostShellDropAnomalyLocked(
            nowUptimeMs = nowUptimeMs,
            shellUnexpectedlyDisconnected = recentShellDrop,
            activeLiveDisplayCount = unexpectedDropUptimeMs.size,
        )
    }

    private fun maybeEmitHostShellDropAnomalyLocked(
        nowUptimeMs: Long,
        shellUnexpectedlyDisconnected: Boolean,
        activeLiveDisplayCount: Int,
    ) {
        val dropCount = unexpectedDropUptimeMs.size.coerceAtLeast(activeLiveDisplayCount)
        if (!shouldEmitHostShellDropAnomaly(
                nowUptimeMs = nowUptimeMs,
                lastAlertUptimeMs = lastAnomalyAlertUptimeMs,
                recentUnexpectedDropCount = unexpectedDropUptimeMs.size,
                shellUnexpectedlyDisconnected = shellUnexpectedlyDisconnected,
                activeLiveDisplayCount = activeLiveDisplayCount,
            )
        ) {
            return
        }
        lastAnomalyAlertUptimeMs = nowUptimeMs
        HostLog.w(
            "ANOMALY emitting host-shell drop warning (drops=$dropCount, shellDisconnected=$shellUnexpectedlyDisconnected)",
        )
        _hostAnomalies.tryEmit(
            HostAnomalyEvent(
                title = "托管服务被系统清理后台，已自动恢复窗口",
                detail = "请锁定 Shizuku / Stellar 后台并关闭省电限制，或改用内置无线调试直连",
                affectedDisplayCount = dropCount.coerceAtLeast(1),
            ),
        )
    }

    private fun resolveSelfLaunchComponent(): String {
        val resolved = runCatching {
            packageManager.getLaunchIntentForPackage(packageName)?.component?.flattenToShortString()
        }.getOrNull()
        return resolved?.takeIf { it.isNotBlank() } ?: "$packageName/com.qingke.desk.onestep.MainActivity"
    }

    private fun promoteToForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "应用托管",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "把第三方应用画进本应用界面时的常驻通知"
                    setShowBadge(false)
                },
            )
        }
        val activeLabels = slots.values.filter { !it.hibernated }.map { it.target.label }
        val titleText = when {
            activeLabels.isNotEmpty() ->
                "多窗工作台 · 正在托管 ${activeLabels.take(3).joinToString("、")}${if (activeLabels.size > 3) " 等${activeLabels.size}个应用" else ""}"
            slots.isNotEmpty() -> "多窗工作台 · 已休眠 ${slots.size} 个窗口"
            else -> "正在托管 ${target.label}"
        }
        val openHomeIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPendingIntent = openHomeIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val stopIntent = Intent(this, VdHostService::class.java).apply {
            action = ACTION_STOP_HOSTING
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val publicNotification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("多窗工作台运行中")
            .setContentText("正在托管虚拟屏窗口")
            .setSmallIcon(R.drawable.ic_stat_onestep)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(titleText)
            .setContentText("点击返回工作台，或直接停止托管")
            .setSmallIcon(R.drawable.ic_stat_onestep)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .apply {
                if (contentPendingIntent != null) {
                    setContentIntent(contentPendingIntent)
                }
            }
            .addAction(0, "停止托管", stopPendingIntent)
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
        const val ACTION_STOP_HOSTING = "com.qingke.desk.hosting.action.STOP_HOSTING"
        const val VD_NAME = "OneStep:vd"
        const val VD_FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

        /** 极端低内存（TRIM_MEMORY_RUNNING_CRITICAL）兜底保活上限，常规默认不限制挂起。 */
        const val EMERGENCY_LOW_MEM_CAP = 6

        const val MAX_ATTEMPTS = 3
        const val REBUILD_DELAY_MS = 600L
        const val FIRST_FRAME_GRACE_MS = 650L
        const val UNEXPECTED_DROP_WINDOW_MS = 1_500L
        const val STABLE_DISPLAY_RESET_ATTEMPT_MS = 15_000L
        const val ORIENTATION_ACTIVE_POLL_MS = 450L
        const val ORIENTATION_IDLE_POLL_MS = 1200L
        const val ORIENTATION_ACTIVE_WINDOW_MS = 4000L

        const val MIN_SWIPE_MS = 50
        const val MAX_SWIPE_MS = 1200

        const val CHANNEL_ID = "desk_hosting"
        const val NOTIFICATION_ID = 9101

        const val IME_POLICY_LOCAL = HOST_IME_POLICY_LOCAL
        const val IME_POLICY_FALLBACK_DISPLAY = HOST_IME_POLICY_FALLBACK_DISPLAY
    }
}

internal const val HOST_IME_POLICY_LOCAL = 0
internal const val HOST_IME_POLICY_FALLBACK_DISPLAY = 1

private val ACTIVITY_RECORD_USER_COMPONENT_REGEX = Regex("""\s+u\d+\s+([^\s}]+)""")

internal fun isTapLikeGestureForOrientationProbe(
    downX: Float,
    downY: Float,
    upX: Float,
    upY: Float,
    durationMs: Long,
): Boolean {
    if (durationMs !in 0L..600L) return false
    val dx = upX - downX
    val dy = upY - downY
    return (dx * dx + dy * dy) <= 48f * 48f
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
                trimmed.startsWith("topResumedActivity: ActivityRecord") ||
                trimmed.startsWith("mResumedActivity=ActivityRecord") ||
                trimmed.startsWith("mResumedActivity: ActivityRecord") ||
                trimmed.startsWith("ResumedActivity: ActivityRecord") ||
                trimmed.startsWith("ResumedActivity=ActivityRecord") ||
                trimmed.startsWith("mFocusedApp=ActivityRecord") ||
                trimmed.startsWith("mFocusedApp: ActivityRecord")
            ) {
                topActivity = ACTIVITY_RECORD_USER_COMPONENT_REGEX.find(trimmed)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?: trimmed.substringAfter(" u0 ", trimmed).substringBefore(" ")
            }
        }
    }
    return DisplayTopState(topActivity, taskSize, hasVisibleTask)
}

internal fun evaluateConsecutiveRootBackDecision(
    taskSize: Int,
    lastBackTopActivity: String?,
    currentTopActivity: String,
    elapsedSinceLastBackMs: Long,
    previousRootBackCount: Int,
    maxWindowMs: Long = 3500L,
): Pair<Boolean, Int> {
    val sameRoot = taskSize <= 1 &&
        lastBackTopActivity != null &&
        lastBackTopActivity == currentTopActivity &&
        elapsedSinceLastBackMs in 0L..maxWindowMs
    if (sameRoot && previousRootBackCount >= 1) {
        return true to 0
    }
    val nextCount = when {
        sameRoot -> previousRootBackCount + 1
        taskSize <= 1 -> 1
        else -> 0
    }
    return false to nextCount
}

/**
 * 判断点击抬手后是否应触发快速横竖屏方向探测：
 * - 物理屏键盘弹出期间（方案 1/2）绝不跑 `dumpsys` 抢占 WMS 全局锁；
 * - 方案 3（屏内键盘 LOCAL_IME）下点击下半屏键盘热区或 900ms 内连续敲击打字期间均跳过探测，
 *   避免每按一个字母都 fork 一次 `dumpsys activity activities` 阻塞输入法动画与响应。
 */
internal fun shouldTriggerFastOrientationProbeOnTap(
    imePolicy: Int,
    tapY: Float,
    viewportHeight: Int,
    elapsedSincePrevTapMs: Long,
    isImeVisibleOnHost: Boolean = false,
): Boolean {
    if (isImeVisibleOnHost) return false
    if (imePolicy == HOST_IME_POLICY_LOCAL) {
        if (viewportHeight > 0 && tapY >= viewportHeight * 0.54f) return false
        if (elapsedSincePrevTapMs in 0L..900L) return false
    }
    return true
}

internal fun isSamsungDevice(
    manufacturer: String? = Build.MANUFACTURER,
    brand: String? = Build.BRAND,
): Boolean =
    manufacturer.equals("samsung", ignoreCase = true) ||
        brand.equals("samsung", ignoreCase = true)

/**
 * 针对微信在无状态栏（WindowInsets.top == 0）全屏虚拟屏下回退读取 R.dimen.status_bar_height 导致双标题栏的适配缺陷：
 * - 非三星 Android 11+：使用 WINDOWING_MODE_MULTI_WINDOW (6) 启动，使 isInMultiWindowMode() == true，
 *   既走微信单栏多窗布局，又避免 WINDOWING_MODE_FREEFORM (5) 附带系统自由窗口标题条；
 * - 三星 One UI（如 Galaxy Z Fold7 / One UI 8.5 / Android 16）：对虚拟屏独立根任务强设 mode=6 会与三星多窗
 *   Insets 冲突，导致微信首页保留顶部状态栏占位而聊天页无占位，返回首页后触发 67~100ms 高频上下跳屏；
 *   因此显式使用 WINDOWING_MODE_FULLSCREEN (1)，既避免跳屏又能在覆盖安装后立即覆写旧 Task 残留的 mode=6。
 */
internal fun extraWindowingModeFlagForPackage(
    packageName: String,
    sdkInt: Int,
    manufacturer: String? = Build.MANUFACTURER,
    brand: String? = Build.BRAND,
): String {
    if (sdkInt >= Build.VERSION_CODES.R && packageName == "com.tencent.mm") {
        return if (isSamsungDevice(manufacturer, brand)) {
            " --windowingMode 1"
        } else {
            " --windowingMode 6"
        }
    }
    return ""
}

internal fun needsFullscreenResetOnEject(
    packageName: String,
    sdkInt: Int,
    manufacturer: String? = Build.MANUFACTURER,
    brand: String? = Build.BRAND,
): Boolean = extraWindowingModeFlagForPackage(
    packageName = packageName,
    sdkInt = sdkInt,
    manufacturer = manufacturer,
    brand = brand,
).contains("--windowingMode 6")
