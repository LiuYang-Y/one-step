package com.qingke.desk.hosting

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.view.Surface
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 界面侧到 [VdHostService] 的控制器把手。
 *
 * 同时支持单槽位托管与 **OneStep 多槽位并发虚拟屏工作区**。
 */
class VdHostController(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, throwable ->
            HostLog.e("VdHostController uncaught coroutine exception", throwable)
        },
    )

    @Volatile
    private var isDestroyed: Boolean = false

    init {
        HostLog.init(appContext)
    }

    private var service: VdHostService? = null
    private var connection: ServiceConnection? = null
    private var forwardJob: Job? = null
    private var slotsForwardJob: Job? = null
    private var rootExitForwardJob: Job? = null
    private var anomalyForwardJob: Job? = null
    private var pendingTarget: HostTarget? = null

    private data class AttachRequest(
        val surface: Surface,
        val width: Int,
        val height: Int,
        val densityDpi: Int,
    )

    private data class PendingSlotAction(
        val slotId: String? = null,
        val attachToken: Long? = null,
        val action: (VdHostService) -> Unit,
    )

    private var pendingAttach: AttachRequest? = null
    private val pendingSlotActions = ArrayDeque<PendingSlotAction>()
    private val cachedViewportSpecs = mutableMapOf<SlotAspect, SlotViewportSpec>()
    private var orientationMonitorEnabled: Boolean = false
    private var maxLiveSlotsLimit: Int = 0
    private var protectedLiveSlotIds: Set<String> = emptySet()
    private var defaultImePolicyLocal: Boolean = false
    private var hostImeVisible: Boolean = false

    private val _state = MutableStateFlow<HostState>(HostState.Idle)
    val state: StateFlow<HostState> = _state.asStateFlow()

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

    private val _target = MutableStateFlow(HostTargets.AMAP)
    val target: StateFlow<HostTarget> = _target.asStateFlow()

    val currentTargetLabel: String get() = _target.value.label

    fun bind() {
        if (isDestroyed) return
        if (connection != null && service != null) return
        if (connection != null) return
        val intent = Intent(appContext, VdHostService::class.java)
        runCatching {
            ContextCompat.startForegroundService(appContext, intent)
        }.onFailure {
            HostLog.e("startForegroundService failed", it)
        }

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val svc = (binder as? VdHostService.LocalBinder)?.service ?: return
                service = svc
                HostLog.i("VdHostService connected")
                forwardJob?.cancel()
                forwardJob = scope.launch {
                    svc.state.collect { _state.value = it }
                }
                slotsForwardJob?.cancel()
                slotsForwardJob = scope.launch {
                    svc.slotsState.collect { _slotsState.value = it }
                }
                rootExitForwardJob?.cancel()
                rootExitForwardJob = scope.launch {
                    svc.slotRootExited.collect { _slotRootExited.tryEmit(it) }
                }
                anomalyForwardJob?.cancel()
                anomalyForwardJob = scope.launch {
                    svc.hostAnomalies.collect { _hostAnomalies.tryEmit(it) }
                }
                pendingTarget?.let { t ->
                    pendingTarget = null
                    svc.switchTarget(t)
                }
                pendingAttach?.let {
                    pendingAttach = null
                    svc.attach(it.surface, it.width, it.height, it.densityDpi)
                }
                for ((aspect, spec) in cachedViewportSpecs) {
                    svc.updateViewportSpec(aspect, spec)
                }
                svc.setOrientationMonitorEnabled(orientationMonitorEnabled)
                svc.setMaxLiveSlots(maxLiveSlotsLimit)
                svc.setProtectedLiveSlots(protectedLiveSlotIds)
                svc.setDefaultImePolicy(defaultImePolicyLocal)
                svc.setHostImeVisible(hostImeVisible)
                while (pendingSlotActions.isNotEmpty()) {
                    val pending = pendingSlotActions.removeFirst()
                    pending.action(svc)
                }
                svc.refreshShizuku()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                HostLog.w("VdHostService disconnected")
                service = null
                forwardJob?.cancel()
                slotsForwardJob?.cancel()
                rootExitForwardJob?.cancel()
                anomalyForwardJob?.cancel()
            }
        }
        connection = conn
        appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
    }

    fun unbind() {
        val conn = connection ?: return
        connection = null
        forwardJob?.cancel()
        forwardJob = null
        slotsForwardJob?.cancel()
        slotsForwardJob = null
        rootExitForwardJob?.cancel()
        rootExitForwardJob = null
        anomalyForwardJob?.cancel()
        anomalyForwardJob = null
        service = null
        runCatching { appContext.unbindService(conn) }
            .onFailure { HostLog.w("unbind failed: ${it.javaClass.simpleName}") }
    }

    fun destroy() {
        isDestroyed = true
        pendingAttach = null
        pendingTarget = null
        pendingSlotActions.clear()
        unbind()
        scope.cancel()
    }

    private fun withService(
        slotId: String? = null,
        attachToken: Long? = null,
        action: (VdHostService) -> Unit,
    ) {
        if (isDestroyed) return
        val svc = service
        if (svc != null) {
            action(svc)
        } else {
            if (pendingSlotActions.size >= MAX_PENDING_SLOT_ACTIONS) {
                pendingSlotActions.removeFirst()
            }
            pendingSlotActions.addLast(PendingSlotAction(slotId, attachToken, action))
            bind()
        }
    }

    // ---------------------------------------------------------------- OneStep 多槽位操作

    fun openOrUpdateSlot(
        slotId: String,
        targetApp: HostTarget,
        aspect: SlotAspect,
        fixedViewport: SlotViewportSpec? = null,
        initialViewportOverride: SlotViewportSpec? = null,
        preferAdoptDisplay0Task: Boolean = false,
    ) {
        withService(slotId = slotId) {
            it.openOrUpdateSlot(
                slotId = slotId,
                targetApp = targetApp,
                aspect = aspect,
                fixedViewport = fixedViewport,
                initialViewportOverride = initialViewportOverride,
                preferAdoptDisplay0Task = preferAdoptDisplay0Task,
            )
        }
    }

    fun attachSlotSurface(slotId: String, token: Long, surface: Surface) {
        withService(slotId = slotId, attachToken = token) { it.attachSlotSurface(slotId, token, surface) }
    }

    fun detachSlotSurface(slotId: String, token: Long) {
        pendingSlotActions.removeAll { it.slotId == slotId && it.attachToken == token }
        service?.detachSlotSurface(slotId, token)
    }

    fun nudgeSlotSurfaceFrame(slotId: String, token: Long) {
        service?.nudgeSlotSurfaceFrame(slotId, token)
    }

    fun setSlotAspect(slotId: String, aspect: SlotAspect) {
        withService(slotId = slotId) { it.setSlotAspect(slotId, aspect) }
    }

    fun switchSlotAspectWithSpec(
        slotId: String,
        aspect: SlotAspect,
        spec: SlotViewportSpec? = null,
        slotScoped: Boolean = false,
    ) {
        withService(slotId = slotId) { it.switchSlotAspectWithSpec(slotId, aspect, spec, slotScoped) }
    }

    fun setDefaultImePolicy(local: Boolean) {
        defaultImePolicyLocal = local
        service?.setDefaultImePolicy(local)
    }

    fun setSlotImePolicy(slotId: String, local: Boolean) {
        withService(slotId = slotId) { it.setSlotImePolicy(slotId, local) }
    }

    fun setHostImeVisible(visible: Boolean) {
        if (hostImeVisible == visible) return
        hostImeVisible = visible
        service?.setHostImeVisible(visible)
    }

    fun setOrientationMonitorEnabled(enabled: Boolean) {
        orientationMonitorEnabled = enabled
        service?.setOrientationMonitorEnabled(enabled)
    }

    fun setMaxLiveSlots(limit: Int) {
        maxLiveSlotsLimit = if (limit <= 0) 0 else limit.coerceIn(4, 64)
        service?.setMaxLiveSlots(maxLiveSlotsLimit)
    }

    fun setProtectedLiveSlots(slotIds: Set<String>) {
        if (protectedLiveSlotIds == slotIds) return
        protectedLiveSlotIds = slotIds.toSet()
        service?.setProtectedLiveSlots(protectedLiveSlotIds)
    }

    fun updateSlotViewport(slotId: String, spec: SlotViewportSpec) {
        withService(slotId = slotId) { it.updateSlotViewport(slotId, spec) }
    }

    fun clearSlotViewportOverride(slotId: String) {
        withService(slotId = slotId) { it.clearSlotViewportOverride(slotId) }
    }

    fun updateViewportSpec(aspect: SlotAspect, spec: SlotViewportSpec) {
        cachedViewportSpecs[aspect] = spec
        service?.updateViewportSpec(aspect, spec)
    }

    fun touchSlot(slotId: String) {
        service?.touchSlot(slotId)
    }

    fun focusSlot(slotId: String) {
        service?.focusSlot(slotId)
    }

    fun clearFocusCache() {
        service?.clearFocusCache()
    }

    fun checkHostedHomeHijack() {
        service?.checkHostedHomeHijack()
    }

    fun wakeSlot(slotId: String) {
        withService(slotId = slotId) { it.wakeSlot(slotId) }
    }

    fun ensureSlotHosted(slotId: String, refreshSurface: Boolean = false) {
        service?.ensureSlotHosted(slotId, refreshSurface)
    }

    fun reclaimAndRefreshSlotsOnResume(prioritySlotIds: List<String>) {
        service?.reclaimAndRefreshSlotsOnResume(prioritySlotIds)
    }

    fun suspendAllRenderingForBackground() {
        service?.suspendAllRenderingForBackground()
    }

    fun scheduleSuspendRenderingForBackground(delayMs: Long = 1500L) {
        service?.scheduleSuspendRenderingForBackground(delayMs)
    }

    fun resumeRenderingFromBackground(prioritySlotIds: List<String>) {
        service?.resumeRenderingFromBackground(prioritySlotIds)
    }

    fun pauseSlotRendering(slotId: String) {
        service?.pauseSlotRendering(slotId)
    }

    fun resumeSlotRendering(slotId: String) {
        service?.resumeSlotRendering(slotId)
    }

    fun ejectSlotToNativeDisplay(slotId: String, onComplete: (Boolean) -> Unit = {}) {
        pendingSlotActions.removeAll { it.slotId == slotId }
        val svc = service
        if (svc == null) {
            onComplete(false)
            return
        }
        svc.ejectSlotToNativeDisplay(slotId, onComplete)
    }

    fun closeSlot(slotId: String) {
        pendingSlotActions.removeAll { it.slotId == slotId }
        service?.closeSlot(slotId)
    }

    fun closeAllSlots() {
        pendingSlotActions.removeAll { it.slotId != null }
        service?.closeAllSlots()
    }

    fun injectSlotTouch(
        slotId: String,
        action: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long,
    ) {
        service?.injectSlotTouch(slotId, action, x, y, downTimeMs, eventTimeMs)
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
        service?.injectSlotMultiTouch(slotId, action, pointerCount, pointerIds, xs, ys, downTimeMs, eventTimeMs)
    }

    fun injectSlotTap(slotId: String, x: Int, y: Int) {
        service?.injectSlotTap(slotId, x, y)
    }

    fun injectSlotSwipe(slotId: String, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) {
        service?.injectSlotSwipe(slotId, x1, y1, x2, y2, durationMs)
    }

    fun injectSlotKey(slotId: String, code: Int) {
        service?.injectSlotKey(slotId, code)
    }

    fun pasteClipboardToSlot(
        slotId: String,
        sendEnter: Boolean,
        initialDelayMs: Long = 80L,
        enterDelayMs: Long = 100L,
        onComplete: (Boolean) -> Unit = {},
    ) {
        val svc = service
        if (svc == null) {
            onComplete(false)
            return
        }
        svc.pasteClipboardToSlot(slotId, sendEnter, initialDelayMs, enterDelayMs, onComplete)
    }

    fun injectSlotBackOrDetectExit(slotId: String, onAppExited: () -> Unit) {
        service?.injectSlotBackOrDetectExit(slotId, onAppExited)
    }

    fun execShellAction(command: String, onResult: (ShellResult) -> Unit = {}) {
        if (isDestroyed) {
            onResult(ShellResult(-1, "", "controller destroyed"))
            return
        }
        withService { it.execShellAction(command, onResult) }
    }

    fun setDiagnosticLoggingEnabled(enabled: Boolean): Boolean {
        val result = HostLog.setFileLoggingEnabled(appContext, enabled)
        service?.syncDiagnosticLogging(result)
        return result
    }

    fun isShellReady(): Boolean = service?.isShellReady() == true || ShizukuGate.status(appContext) == ShizukuStatus.READY

    fun describeActiveSlots(): String = service?.describeActiveSlots() ?: "(service not bound)"

    suspend fun dumpShellDiagnosticLog(): String? = service?.dumpShellDiagnosticLog()

    suspend fun execShellBounded(command: String, maxOutputBytes: Int = 150_000): ShellResult =
        service?.execShellBounded(command, maxOutputBytes) ?: ShellResult(-1, "", "service not bound")

    // ---------------------------------------------------------------- Legacy 单槽位操作

    fun switchTarget(newTarget: HostTarget) {
        if (isDestroyed) return
        _target.value = newTarget
        val svc = service
        if (svc == null) {
            pendingTarget = newTarget
            bind()
            return
        }
        svc.switchTarget(newTarget)
    }

    fun launchFreeformViaShell(targetApp: HostTarget, onResult: (Boolean) -> Unit = {}) {
        if (isDestroyed) {
            onResult(false)
            return
        }
        withService { it.launchFreeformViaShell(targetApp, onResult) }
    }

    fun attach(surface: Surface, width: Int, height: Int, densityDpi: Int) {
        if (isDestroyed) return
        val svc = service
        if (svc == null) {
            pendingAttach = AttachRequest(surface, width, height, densityDpi)
            HostLog.i("attach buffered until service binds")
            bind()
            return
        }
        svc.attach(surface, width, height, densityDpi)
    }

    fun detachSurface() {
        pendingAttach = null
        service?.detachSurface()
    }

    fun resize(width: Int, height: Int, densityDpi: Int) {
        service?.resize(width, height, densityDpi)
    }

    fun injectTap(x: Int, y: Int) = service?.injectTap(x, y)
    fun injectSwipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) =
        service?.injectSwipe(x1, y1, x2, y2, durationMs)
    fun injectKey(code: Int) = service?.injectKey(code)

    fun refresh() {
        service?.refreshShizuku()
    }

    fun retryNow() {
        service?.retryNow()
    }

    fun stopHosting() {
        pendingAttach = null
        pendingTarget = null
        pendingSlotActions.clear()
        service?.stopHosting() ?: run {
            val intent = Intent(appContext, VdHostService::class.java)
            appContext.stopService(intent)
        }
        _state.value = HostState.Idle
        _slotsState.value = emptyMap()
    }

    fun requestShizukuPermission() {
        ShizukuGate.requestPermission()
    }

    private companion object {
        const val MAX_PENDING_SLOT_ACTIONS = 64
    }
}
