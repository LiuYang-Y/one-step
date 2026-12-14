package com.qingke.desk.shell

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.core.ui.DeskMotion
import com.qingke.desk.core.ui.rememberReduceMotionEnabled
import com.qingke.desk.hosting.DiagnosticCollector
import com.qingke.desk.hosting.DiagnosticUiContext
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.hosting.HostState
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.SlotOrientationRequest
import com.qingke.desk.hosting.SlotViewportSpec
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.computeAdaptiveViewportSpec
import com.qingke.desk.hosting.computeFullscreenMatchedViewportSpec
import com.qingke.desk.hosting.computeMatchedLandscapeMediaSpec
import com.qingke.desk.hosting.isGamePackage
import com.qingke.desk.hosting.isGamePackageAsync
import com.qingke.desk.hosting.shouldResizeViewportForFullscreen
import com.qingke.desk.hosting.ui.OneStepSlotSnapshotRegistry
import com.qingke.desk.onestep.BuildConfig
import com.qingke.desk.onestep.CornerQuickTriggerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

private val slotIdGenerator = AtomicInteger(1)

private val MEDIA_SUGGESTED_PACKAGES = setOf(
    "tv.danmaku.bili",
    "com.ss.android.ugc.aweme",
    "com.google.android.youtube",
    "com.qiyi.video",
    "com.tencent.qqlive",
    "com.youku.phone",
    "com.hunantv.imgo.activity",
    "com.xingin.xhs",
    "com.smile.gifmaker",
)

private val DARK_FALLBACK_BG_BRUSH = Brush.verticalGradient(
    colors = listOf(
        Color(0xFF090F1D),
        Color(0xFF101B32),
        Color(0xFF070C17),
    ),
)

@Stable
private class TransferDragPositionHolder {
    var position by mutableStateOf(Offset.Zero)
}

/**
 * One Step 一步 · 前台多任务工作区（自适应横屏平板 + 竖屏手机）。
 */
private val EmptyCaptureAppFlow: StateFlow<Pair<String, String>?> = MutableStateFlow(null)

@Composable
fun AppCenterPage(
    shizukuStatus: ShizukuStatus,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onMessage: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    onInitialAppsReady: (() -> Unit)? = null,
    hasWindowFocusProvider: () -> Boolean = { true },
    registerVolumeSnapshotTrigger: ((() -> Unit)?) -> Unit = {},
    incomingCaptureApp: StateFlow<Pair<String, String>?> = EmptyCaptureAppFlow,
    onConsumeCaptureApp: () -> Unit = {},
    onWallpaperBackgroundChanged: (Boolean) -> Unit = {},
    onSystemBarsConfigChanged: () -> Unit = {},
    onHostFocusNeedChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val appContext = context.applicationContext

    // ---- 应用列表与固定排序 ----
    var rawApps by remember { mutableStateOf<List<InstalledLauncherApp>>(emptyList()) }
    var appRefreshNonce by remember { mutableIntStateOf(0) }
    var pinnedPackages by remember { mutableStateOf(ShellSettings.oneStepPinnedApps(context)) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(appRefreshNonce, shizukuStatus) {
        val shellExec: (suspend (String) -> String?)? = if (shizukuStatus == ShizukuStatus.READY) {
            { cmd ->
                val res = vdController.execShellBounded(cmd)
                if (res.isSuccess) res.stdout else null
            }
        } else {
            null
        }
        rawApps = loadInstalledApps(context, shellExec = shellExec)
        if (appRefreshNonce == 0) {
            onInitialAppsReady?.invoke()
        }
    }

    DisposableEffect(appContext) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val pkg = intent?.data?.schemeSpecificPart
                if (!pkg.isNullOrBlank()) {
                    AppIconCache.invalidatePackage(pkg)
                }
                appRefreshNonce++
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    val orderedApps = remember(rawApps, pinnedPackages) {
        if (pinnedPackages.isEmpty()) {
            rawApps
        } else {
            val pinRank = pinnedPackages.withIndex().associate { it.value to it.index }
            rawApps.sortedWith(
                compareBy<InstalledLauncherApp> { pinRank[it.appKey] ?: pinRank[it.packageName] ?: Int.MAX_VALUE }
                    .thenByDescending { it.categoryScore }
                    .thenBy { it.label }
                    .thenBy { it.userId },
            )
        }
    }

    val filteredApps = remember(orderedApps, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) orderedApps
        else orderedApps.filter {
            it.label.contains(q, ignoreCase = true) ||
                it.pinyinFull.contains(q, ignoreCase = true) ||
                it.pinyinInitials.contains(q, ignoreCase = true) ||
                it.packageName.contains(q, ignoreCase = true)
        }
    }

    // ---- OneStep 工作区持久选项 ----
    var mainOnRight by remember { mutableStateOf(ShellSettings.oneStepMainOnRight(context)) }
    var portraitMainOnRight by remember { mutableStateOf(ShellSettings.oneStepPortraitMainOnRight(context)) }
    var infiniteWindows by remember { mutableStateOf(ShellSettings.oneStepInfiniteWindows(context)) }
    var maxLiveSlots by remember { mutableIntStateOf(ShellSettings.oneStepMaxLiveSlots(context)) }
    LaunchedEffect(vdController, maxLiveSlots) {
        vdController.setMaxLiveSlots(maxLiveSlots)
    }
    var swapInPlace by remember { mutableStateOf(ShellSettings.oneStepSwapInPlace(context)) }
    var autoPromoteLandscape by remember { mutableStateOf(ShellSettings.oneStepAutoPromoteLandscape(context)) }
    var edgeIndexEnabled by remember { mutableStateOf(ShellSettings.oneStepEdgeIndexEnabled(context)) }
    var edgeIndexSide by remember { mutableStateOf(ShellSettings.oneStepEdgeIndexSide(context)) }
    var edgeIndexActive by remember { mutableStateOf(false) }
    var cornerTriggerEnabled by remember { mutableStateOf(ShellSettings.oneStepCornerTriggerEnabled(context)) }
    var cornerTriggerPosition by remember { mutableStateOf(ShellSettings.oneStepCornerTriggerPosition(context)) }
    var cornerTriggerCaptureApp by remember { mutableStateOf(ShellSettings.oneStepCornerTriggerCaptureApp(context)) }
    var cornerTriggerPauseLandscape by remember { mutableStateOf(ShellSettings.oneStepCornerTriggerPauseLandscape(context)) }
    var wallpaperBackground by remember { mutableStateOf(ShellSettings.oneStepWallpaperBackground(context)) }
    var gestureBarAvoidance by remember { mutableStateOf(ShellSettings.oneStepGestureBarAvoidance(context)) }
    var autoHideThreeButtonNav by remember { mutableStateOf(ShellSettings.oneStepAutoHideThreeButtonNav(context)) }
    var keepStatusBar by remember { mutableStateOf(ShellSettings.oneStepKeepStatusBar(context)) }
    var useSurfaceViewEngine by remember { mutableStateOf(ShellSettings.oneStepSurfaceViewEngine(context)) }
    var forceHighRefreshRate by remember { mutableStateOf(ShellSettings.oneStepForceHighRefreshRate(context)) }
    var autoFreezeTopSlots by remember { mutableStateOf(ShellSettings.oneStepAutoFreezeTopSlots(context)) }
    var nativeDirectPackages by remember { mutableStateOf(ShellSettings.oneStepNativeDirectApps(context)) }
    LaunchedEffect(rawApps) {
        if (rawApps.isNotEmpty()) {
            nativeDirectPackages = ShellSettings.initDefaultNativeDirectAppsIfNeeded(
                context = context,
                installedPackages = rawApps.map { it.packageName },
            )
        }
    }
    val nativeDirectSet = remember(nativeDirectPackages) { nativeDirectPackages.toSet() }

    // ---- 核心多任务槽位状态 ----
    var mainSlot by remember { mutableStateOf<WorkspaceSlotItem?>(null) }
    var showingLauncherInMain by remember { mutableStateOf(true) }
    var mainFullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(mainSlot, showingLauncherInMain) {
        if (mainSlot == null || showingLauncherInMain) {
            mainFullscreen = false
        }
    }
    val topSubSlots = remember {
        mutableStateListOf<WorkspaceSlotItem?>(null, null, null, null)
    }
    var sidePortraitSlot by remember { mutableStateOf<WorkspaceSlotItem?>(null) }

    // ---- 浮层与分屏状态 ----
    var showWorkspaceSettings by remember { mutableStateOf(false) }
    var showPinPickerDialog by remember { mutableStateOf(false) }
    var showNativeDirectPickerDialog by remember { mutableStateOf(false) }
    var lastTouchedSlotId by remember { mutableStateOf<String?>(null) }
    var portraitMediaCollapsed by remember { mutableStateOf(true) }
    var landscapeSideOpen by remember { mutableStateOf(true) }
    var isPortraitMode by remember { mutableStateOf(false) }
    var autoPromotedMediaSlotId by remember { mutableStateOf<String?>(null) }
    var promoteCooldownUntilMs by remember { mutableLongStateOf(0L) }
    var demoteCooldownUntilMs by remember { mutableLongStateOf(0L) }
    var isDemotingTopMedia by remember { mutableStateOf(false) }
    var demoteTopMediaJob by remember { mutableStateOf<Job?>(null) }
    val targetCinemaSpecs = remember { arrayOfNulls<SlotViewportSpec>(2) }
    val latestGameLandscapeFixedSpec = remember { arrayOfNulls<SlotViewportSpec>(1) }
    val lastSeenSlotOrientations = remember { mutableMapOf<String, SlotOrientationRequest>() }
    var activeMainDisplayId by remember { mutableIntStateOf(-1) }
    val landscapeSideRatio = ShellSettings.DEFAULT_LANDSCAPE_SIDE_RATIO
    var activeTopDropTarget by remember { mutableStateOf<TopDragDropTarget?>(null) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }

    // ---- SurfaceView 动画末帧截图与顶部闲置小窗自动冻结状态 ----
    val transitionSnapshots = remember { mutableStateMapOf<String, ImageBitmap>() }
    val transitionSnapJobs = remember { mutableMapOf<String, Job>() }
    val topSlotLastActiveUptimeMs = remember { mutableMapOf<String, Long>() }
    val topSlotFrozenThumbs = remember { mutableStateMapOf<String, ImageBitmap>() }
    var pinnedLiveTopSlotIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    // ---- 一步中转匣与跨窗拖拽状态 ----
    var showTransferShelf by rememberSaveable { mutableStateOf(false) }
    var transferTab by rememberSaveable { mutableStateOf(TransferShelfTab.RECENT_IMAGES) }
    val transferItems by OneStepTransferRepository.items.collectAsStateWithLifecycle()
    val clipboardHistoryItems by OneStepTransferRepository.clipboardItems.collectAsStateWithLifecycle()
    val externalShareNonce by OneStepTransferRepository.externalShareEvent.collectAsStateWithLifecycle()
    var recentImages by remember { mutableStateOf<List<TransferShelfItem>>(emptyList()) }
    var recentFiles by remember { mutableStateOf<List<TransferShelfItem>>(emptyList()) }
    var hasMediaPermission by remember { mutableStateOf(OneStepTransferRepository.hasMediaReadPermission(context)) }
    val quickDropAppRects = remember { mutableStateMapOf<String, androidx.compose.ui.geometry.Rect>() }
    var draggingTransferItem by remember { mutableStateOf<TransferShelfItem?>(null) }
    val transferDragPosHolder = remember { TransferDragPositionHolder() }
    var draggingTransferTarget by remember { mutableStateOf<TransferDropTarget?>(null) }
    val pendingCaptureApp by incomingCaptureApp.collectAsStateWithLifecycle()

    val mediaSuggestedApps = remember(orderedApps) {
        val preferred = ArrayList<InstalledLauncherApp>(8)
        val others = ArrayList<InstalledLauncherApp>(8)
        for (app in orderedApps) {
            if (app.packageName in MEDIA_SUGGESTED_PACKAGES) {
                if (preferred.size < 8) preferred.add(app)
            } else if (others.size < 8) {
                others.add(app)
            }
            if (preferred.size == 8) break
        }
        if (preferred.size >= 8) preferred else (preferred + others).take(8)
    }
    val sideSuggestedApps = remember(orderedApps) { orderedApps.take(8) }

    var isHostForeground by remember { mutableStateOf(true) }
    LaunchedEffect(isPortraitMode, autoPromoteLandscape, isHostForeground) {
        if (!isPortraitMode || !autoPromoteLandscape || !isHostForeground) {
            vdController.setOrientationMonitorEnabled(false)
        } else {
            delay(380L)
            vdController.setOrientationMonitorEnabled(true)
        }
    }
    val activeInteractiveSlotId = resolveBackTargetSlotId(
        lastTouchedSlotId = lastTouchedSlotId,
        mainSlotId = mainSlot?.slotId,
        showingLauncherInMain = showingLauncherInMain,
        sideSlotId = sidePortraitSlot?.slotId,
        sideVisible = if (isPortraitMode) !portraitMediaCollapsed else landscapeSideOpen,
    )
    LaunchedEffect(vdController, activeInteractiveSlotId) {
        if (activeInteractiveSlotId == null) {
            activeMainDisplayId = -1
            return@LaunchedEffect
        }
        vdController.slotsState.collect { snapshots ->
            val nextId = when (val st = snapshots[activeInteractiveSlotId]?.state) {
                is HostState.Running -> st.displayId
                else -> -1
            }
            if (activeMainDisplayId != nextId) {
                activeMainDisplayId = nextId
            }
        }
    }
    val hostNeedsWindowFocus = shizukuStatus != ShizukuStatus.READY ||
        activeInteractiveSlotId == null ||
        activeMainDisplayId <= 0 ||
        showWorkspaceSettings ||
        showPinPickerDialog ||
        showNativeDirectPickerDialog ||
        showTransferShelf ||
        edgeIndexActive
    LaunchedEffect(hostNeedsWindowFocus) {
        onHostFocusNeedChanged(hostNeedsWindowFocus)
    }
    LaunchedEffect(hostNeedsWindowFocus, activeInteractiveSlotId, activeMainDisplayId, isHostForeground) {
        val targetSlotId = activeInteractiveSlotId ?: return@LaunchedEffect
        if (!hostNeedsWindowFocus && isHostForeground) {
            vdController.focusSlot(targetSlotId)
        }
    }
    LaunchedEffect(vdController) {
        vdController.slotRootExited.collect { exitedSlotId ->
            if (isDemotingTopMedia) return@collect
            val curMain = mainSlot
            if (!showingLauncherInMain && curMain?.slotId == exitedSlotId) {
                vdController.closeSlot(exitedSlotId)
                mainSlot = null
                mainFullscreen = false
                showingLauncherInMain = true
                lastBackPressMs = 0L
                return@collect
            }
            val curSide = sidePortraitSlot
            if (curSide?.slotId == exitedSlotId) {
                vdController.closeSlot(exitedSlotId)
                sidePortraitSlot = null
                landscapeSideOpen = false
                if (autoPromotedMediaSlotId == exitedSlotId) {
                    autoPromotedMediaSlotId = null
                    portraitMediaCollapsed = true
                }
                lastBackPressMs = 0L
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose { onHostFocusNeedChanged(true) }
    }
    val topSubSlotIds = topSubSlots.map { it?.slotId }
    LaunchedEffect(mainSlot?.slotId, sidePortraitSlot?.slotId, topSubSlotIds) {
        // 方案三（屏内键盘）：所有虚拟屏统一使用 DISPLAY_IME_POLICY_LOCAL，软键盘在对应虚拟屏内弹出并由应用原生适配
        mainSlot?.let { vdController.setSlotImePolicy(it.slotId, local = true) }
        sidePortraitSlot?.let { vdController.setSlotImePolicy(it.slotId, local = true) }
        topSubSlots.forEach { slot ->
            slot?.let { vdController.setSlotImePolicy(it.slotId, local = true) }
        }
    }
    DisposableEffect(vdController) {
        onDispose {
            vdController.setOrientationMonitorEnabled(false)
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var wasInBackground = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    wasInBackground = true
                    isHostForeground = false
                    // 退后台增加 1500ms 防抖再断流，避免短暂被系统桌面闪断时把仍在运行的副窗打黑
                    vdController.scheduleSuspendRenderingForBackground(1500L)
                }
                Lifecycle.Event.ON_START -> {
                    if (wasInBackground) {
                        if (sidePortraitSlot == null) {
                            portraitMediaCollapsed = true
                        }
                        val priority = buildList {
                            if (!showingLauncherInMain) {
                                mainSlot?.slotId?.let(::add)
                            }
                            sidePortraitSlot?.slotId?.let(::add)
                            topSubSlots.forEach { it?.slotId?.let(::add) }
                        }
                        vdController.resumeRenderingFromBackground(priority)
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    isHostForeground = true
                    if (wasInBackground) {
                        wasInBackground = false
                        // 回到前台时恢复全部虚拟屏渲染，同时刷新顶部冻结小窗状态以便重新计时
                        val nowUptime = SystemClock.uptimeMillis()
                        topSlotFrozenThumbs.clear()
                        topSubSlots.forEach { slot ->
                            if (slot != null) topSlotLastActiveUptimeMs[slot.slotId] = nowUptime
                        }
                        val priority = buildList {
                            sidePortraitSlot?.slotId?.let(::add)
                            if (!showingLauncherInMain) {
                                mainSlot?.slotId?.let(::add)
                            }
                            topSubSlots.forEach { it?.slotId?.let(::add) }
                        }
                        vdController.resumeRenderingFromBackground(priority)
                        vdController.reclaimAndRefreshSlotsOnResume(priority)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 工作区内临时锁定最高刷新率（防 ColorOS 等 LTPO ROM 在看视频/切微信时把主屏压到 60/90Hz），退后台/退出自动还原原值
    LaunchedEffect(forceHighRefreshRate, isHostForeground, shizukuStatus) {
        if (shizukuStatus != ShizukuStatus.READY) return@LaunchedEffect
        val maxFps = runCatching {
            val disp = (context as? Activity)?.let { act ->
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    act.display
                } else {
                    @Suppress("DEPRECATION")
                    act.windowManager.defaultDisplay
                }
            }
            disp?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 120f
        }.getOrDefault(120f).coerceIn(60f, 240f)

        if (forceHighRefreshRate && isHostForeground) {
            if (ShellSettings.savedOriginalMinRefreshRate(context) == null) {
                val curRes = vdController.execShellBounded("/system/bin/settings get system min_refresh_rate")
                if (curRes.isSuccess) {
                    val backup = com.qingke.desk.core.data.sanitizeMinRefreshRateBackup(curRes.stdout, maxFps)
                    if (backup != null) {
                        ShellSettings.saveOriginalMinRefreshRateIfAbsent(context, backup)
                    }
                }
            }
            val targetFpsStr = "${maxFps.roundToInt()}.0"
            vdController.execShellBounded("/system/bin/settings put system min_refresh_rate $targetFpsStr")
        } else {
            val saved = ShellSettings.savedOriginalMinRefreshRate(context)
            val restoreCmd = com.qingke.desk.core.data.buildMinRefreshRateRestoreCommand(saved)
            if (restoreCmd != null) {
                val res = vdController.execShellBounded(restoreCmd)
                if (res.isSuccess) {
                    ShellSettings.clearSavedOriginalMinRefreshRate(context)
                }
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            val saved = ShellSettings.savedOriginalMinRefreshRate(context)
            val restoreCmd = com.qingke.desk.core.data.buildMinRefreshRateRestoreCommand(saved)
            if (restoreCmd != null) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    val res = vdController.execShellBounded(restoreCmd)
                    if (res.isSuccess) {
                        ShellSettings.clearSavedOriginalMinRefreshRate(appContext)
                    }
                }
            }
        }
    }

    // ---- 诊断日志、无抢焦抓拍与导出状态 ----
    val diagScope = rememberCoroutineScope()

    suspend fun captureSlotSnapshotBitmap(slotId: String, maxLongEdgePx: Int): ImageBitmap? =
        withTimeoutOrNull(65L) {
            suspendCancellableCoroutine { cont ->
                OneStepSlotSnapshotRegistry.captureBitmapAsync(
                    slotId = slotId,
                    maxLongEdgePx = maxLongEdgePx,
                    timeoutMs = 55L,
                ) { bmp ->
                    if (cont.isActive) {
                        cont.resume(bmp?.asImageBitmap())
                    }
                }
            }
        }

    fun runWithTransitionSnapshots(slotIds: List<String>, action: () -> Unit) {
        val uniqueIds = slotIds.distinct()
        if (!useSurfaceViewEngine || uniqueIds.isEmpty()) {
            action()
            return
        }
        diagScope.launch {
            val capturedIds = ArrayList<String>(uniqueIds.size)
            for (id in uniqueIds) {
                val snap = captureSlotSnapshotBitmap(id, maxLongEdgePx = 1280)
                if (snap != null) {
                    transitionSnapshots[id] = snap
                    capturedIds.add(id)
                }
            }
            action()
            for (id in capturedIds) {
                transitionSnapJobs.remove(id)?.cancel()
                transitionSnapJobs[id] = diagScope.launch {
                    delay(950L)
                    transitionSnapshots.remove(id)
                    transitionSnapJobs.remove(id)
                }
            }
        }
    }

    fun consumeTransitionSnapshot(slotId: String) {
        transitionSnapJobs.remove(slotId)?.cancel()
        transitionSnapshots.remove(slotId)
    }

    fun wakeTopSlot(slotId: String, markActive: Boolean = true) {
        if (markActive) {
            topSlotLastActiveUptimeMs[slotId] = SystemClock.uptimeMillis()
        }
        val wasFrozen = topSlotFrozenThumbs.remove(slotId) != null
        if (wasFrozen) {
            vdController.resumeSlotRendering(slotId)
        }
    }

    fun unfreezeAllTopSlots() {
        val now = SystemClock.uptimeMillis()
        val frozenIds = topSlotFrozenThumbs.keys.toList()
        topSlotFrozenThumbs.clear()
        frozenIds.forEach { id ->
            topSlotLastActiveUptimeMs[id] = now
            vdController.resumeSlotRendering(id)
        }
    }

    fun toggleTopSlotKeepLive(slotId: String) {
        val nowPinned = if (slotId in pinnedLiveTopSlotIds) {
            pinnedLiveTopSlotIds - slotId
        } else {
            pinnedLiveTopSlotIds + slotId
        }
        pinnedLiveTopSlotIds = nowPinned
        if (slotId in nowPinned) {
            wakeTopSlot(slotId, markActive = true)
            onMessage?.invoke("已锁定该副窗保持实时刷新")
        } else {
            topSlotLastActiveUptimeMs[slotId] = SystemClock.uptimeMillis()
            onMessage?.invoke("已恢复该副窗闲置自动冻结")
        }
    }

    // 同步顶部副窗活跃时间，并清理离开顶部的冻结快照（若其进入主窗/侧窗则立刻恢复渲染流）
    LaunchedEffect(topSubSlotIds) {
        val activeTopSet = topSubSlotIds.filterNotNull().toSet()
        val now = SystemClock.uptimeMillis()
        activeTopSet.forEach { id ->
            topSlotLastActiveUptimeMs.putIfAbsent(id, now)
        }
        topSlotLastActiveUptimeMs.keys.retainAll(activeTopSet)
        val staleFrozen = topSlotFrozenThumbs.keys.filter { it !in activeTopSet }
        staleFrozen.forEach { id ->
            topSlotFrozenThumbs.remove(id)
            vdController.resumeSlotRendering(id)
        }
        val allLiveIds = buildSet {
            addAll(activeTopSet)
            mainSlot?.slotId?.let(::add)
            sidePortraitSlot?.slotId?.let(::add)
        }
        if (pinnedLiveTopSlotIds.any { it !in allLiveIds }) {
            pinnedLiveTopSlotIds = pinnedLiveTopSlotIds.intersect(allLiveIds)
        }
    }

    // 顶部闲置副窗自动冻结定时扫描：超过 10 秒无交互则截静态缩略图并解绑 Surface 省电，释放合成带宽给主舞台
    LaunchedEffect(autoFreezeTopSlots, isHostForeground, topSubSlotIds) {
        if (!autoFreezeTopSlots) {
            unfreezeAllTopSlots()
            return@LaunchedEffect
        }
        val currentTopIds = topSubSlotIds.filterNotNull()
        if (!isHostForeground || currentTopIds.isEmpty()) return@LaunchedEffect
        while (true) {
            delay(2_000L)
            val now = SystemClock.uptimeMillis()
            val candidateIds = topSubSlots.mapNotNull { it?.slotId }
            for (slotId in candidateIds) {
                val lastActive = topSlotLastActiveUptimeMs.getOrPut(slotId) { now }
                val shouldFreeze = shouldFreezeIdleTopSlot(
                    autoFreezeEnabled = autoFreezeTopSlots,
                    isPinnedLive = slotId in pinnedLiveTopSlotIds,
                    isAlreadyFrozen = slotId in topSlotFrozenThumbs,
                    isHostForeground = isHostForeground,
                    nowUptimeMs = now,
                    lastActiveUptimeMs = lastActive,
                )
                if (!shouldFreeze) continue
                val thumb = captureSlotSnapshotBitmap(slotId, maxLongEdgePx = 480) ?: continue
                val stillTopAndEligible = autoFreezeTopSlots &&
                    isHostForeground &&
                    slotId !in pinnedLiveTopSlotIds &&
                    slotId !in topSlotFrozenThumbs &&
                    topSubSlots.any { it?.slotId == slotId }
                if (stillTopAndEligible) {
                    topSlotFrozenThumbs[slotId] = thumb
                    vdController.pauseSlotRendering(slotId)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            transitionSnapJobs.values.forEach { it.cancel() }
            transitionSnapJobs.clear()
            transitionSnapshots.clear()
            topSlotFrozenThumbs.clear()
        }
    }
    var diagnosticLogEnabled by remember { mutableStateOf(HostLog.isFileLoggingEnabled) }
    var diagnosticSnapshotCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(appContext) {
        diagnosticSnapshotCount = withContext(Dispatchers.IO) {
            HostLog.snapshotFiles(appContext).size
        }
    }
    var isCapturingSnapshot by remember { mutableStateOf(false) }
    var isExportingLogs by remember { mutableStateOf(false) }
    var quickCaptureBadge by remember { mutableStateOf<String?>(null) }
    var pendingSafZipFile by remember { mutableStateOf<File?>(null) }

    val safExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val src = pendingSafZipFile
        pendingSafZipFile = null
        if (uri != null && src != null && src.exists()) {
            diagScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            src.inputStream().use { input -> input.copyTo(out) }
                        } != null
                    }.getOrDefault(false)
                }
                onMessage?.invoke(if (ok) "诊断日志已保存到本地" else "保存失败，请重试")
            }
        }
    }

    val pickImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            diagScope.launch {
                val count = OneStepTransferRepository.importUris(context, uris)
                if (count > 0) {
                    showTransferShelf = true
                    onMessage?.invoke("已添加 $count 张图片到一步中转匣")
                }
            }
        }
    }

    val pickFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            diagScope.launch {
                val count = OneStepTransferRepository.importUris(context, uris)
                if (count > 0) {
                    showTransferShelf = true
                    onMessage?.invoke("已添加 $count 个文件到一步中转匣")
                }
            }
        }
    }

    val requestMediaPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasMediaPermission = OneStepTransferRepository.hasMediaReadPermission(context)
    }

    LaunchedEffect(externalShareNonce) {
        if (externalShareNonce > 0) {
            transferTab = TransferShelfTab.SHARED
            showTransferShelf = true
        }
    }

    LaunchedEffect(showTransferShelf, transferTab, hasMediaPermission) {
        if (!showTransferShelf) return@LaunchedEffect
        OneStepTransferRepository.captureClipboardIfChangedAsync(context)
        if (hasMediaPermission) {
            when (transferTab) {
                TransferShelfTab.RECENT_IMAGES -> recentImages = OneStepTransferRepository.queryRecentImages(context)
                TransferShelfTab.RECENT_FILES -> recentFiles = OneStepTransferRepository.queryRecentFiles(context)
                else -> Unit
            }
        }
    }

    fun buildDiagnosticUiContext() = DiagnosticUiContext(
        shizukuStatus = shizukuStatus.name,
        isPortraitMode = isPortraitMode,
        mainSlotLabel = mainSlot?.app?.label,
        showingLauncherInMain = showingLauncherInMain,
        mainFullscreen = mainFullscreen,
        hasOverlay = showWorkspaceSettings || showPinPickerDialog || showTransferShelf || edgeIndexActive,
        edgeIndexActive = edgeIndexActive,
        activityHasWindowFocus = hasWindowFocusProvider(),
        appVersionName = BuildConfig.VERSION_NAME,
        appVersionCode = BuildConfig.VERSION_CODE.toLong(),
        isDebugBuild = BuildConfig.DEBUG,
    )

    fun triggerQuickSnapshot(trigger: String, showToast: Boolean) {
        if (isCapturingSnapshot) return
        isCapturingSnapshot = true
        diagScope.launch {
            val res = try {
                runCatching {
                    DiagnosticCollector.captureAndSaveSnapshot(
                        context = context,
                        trigger = trigger,
                        uiContext = buildDiagnosticUiContext(),
                        vdController = vdController,
                    )
                }.getOrNull()
            } finally {
                isCapturingSnapshot = false
            }
            if (res != null) {
                diagnosticSnapshotCount = res.totalSnapshots
                quickCaptureBadge = "已抓拍 #${res.totalSnapshots}"
                if (showToast) {
                    onMessage?.invoke(
                        "已抓拍现场 #${res.totalSnapshots}（${if (res.shellUsed) "含系统焦点" else "仅应用"}）",
                    )
                }
                delay(2400L)
                quickCaptureBadge = null
            } else if (showToast) {
                onMessage?.invoke("抓拍现场失败")
            }
        }
    }

    fun exportDiagnosticZipAsync(onReady: (File) -> Unit) {
        if (isExportingLogs) return
        isExportingLogs = true
        diagScope.launch {
            val zip = try {
                runCatching {
                    DiagnosticCollector.exportDiagnosticZip(
                        context = context,
                        uiContext = buildDiagnosticUiContext(),
                        vdController = vdController,
                    )
                }.getOrNull()
            } finally {
                isExportingLogs = false
            }
            if (zip != null && zip.exists()) {
                onReady(zip)
            } else {
                onMessage?.invoke("打包诊断日志失败")
            }
        }
    }

    val latestVolumeSnapshotTrigger by rememberUpdatedState {
        triggerQuickSnapshot("volume_down_x3", showToast = true)
    }
    DisposableEffect(Unit) {
        registerVolumeSnapshotTrigger { latestVolumeSnapshotTrigger() }
        onDispose { registerVolumeSnapshotTrigger(null) }
    }

    val slotBounds = remember { WorkspaceSlotBounds() }
    val topStripScrollState = rememberScrollState()
    var topStripFlingJob by remember { mutableStateOf<Job?>(null) }
    SideEffect {
        slotBounds.topStripScrollState = topStripScrollState
    }

    fun launchTopStripFling(velocity: Float) {
        if (abs(velocity) <= 220f) return
        topStripFlingJob?.cancel()
        topStripFlingJob = diagScope.launch {
            var prev = 0f
            AnimationState(initialValue = 0f, initialVelocity = -velocity).animateDecay(
                animationSpec = exponentialDecay(frictionMultiplier = 1.6f),
            ) {
                val delta = value - prev
                prev = value
                val consumed = topStripScrollState.dispatchRawDelta(delta)
                if (abs(consumed) < 0.5f && abs(delta) > 1f) {
                    cancelAnimation()
                }
            }
        }
    }
    LaunchedEffect(infiniteWindows, topSubSlots.size) {
        if (infiniteWindows && topSubSlots.size > FIXED_TOP_SLOT_COUNT) {
            delay(60L)
            topStripScrollState.animateScrollTo(topStripScrollState.maxValue)
        }
    }

    // ---- 系统返回手势接管（优先路由给最后触摸的活跃虚拟屏） ----
    BackHandler(enabled = true) {
        val activeMain = mainSlot
        val activeSide = sidePortraitSlot
        val targetSlotId = resolveBackTargetSlotId(
            lastTouchedSlotId = lastTouchedSlotId,
            mainSlotId = activeMain?.slotId,
            showingLauncherInMain = showingLauncherInMain,
            sideSlotId = activeSide?.slotId,
            sideVisible = if (isPortraitMode) !portraitMediaCollapsed else landscapeSideOpen,
        )
        when {
            showPinPickerDialog -> showPinPickerDialog = false
            showNativeDirectPickerDialog -> showNativeDirectPickerDialog = false
            showWorkspaceSettings -> showWorkspaceSettings = false
            showTransferShelf -> showTransferShelf = false
            targetSlotId != null && targetSlotId == activeMain?.slotId -> {
                vdController.injectSlotBackOrDetectExit(activeMain.slotId) {
                    if (mainSlot?.slotId == activeMain.slotId) {
                        vdController.closeSlot(activeMain.slotId)
                        mainSlot = null
                        mainFullscreen = false
                        showingLauncherInMain = true
                        if (lastTouchedSlotId == activeMain.slotId) {
                            lastTouchedSlotId = sidePortraitSlot?.slotId
                        }
                        lastBackPressMs = 0L
                    }
                }
            }
            targetSlotId != null && targetSlotId == activeSide?.slotId -> {
                vdController.injectSlotBackOrDetectExit(activeSide.slotId) {
                    if (sidePortraitSlot?.slotId == activeSide.slotId) {
                        vdController.closeSlot(activeSide.slotId)
                        sidePortraitSlot = null
                        landscapeSideOpen = false
                        if (autoPromotedMediaSlotId == activeSide.slotId) {
                            autoPromotedMediaSlotId = null
                            portraitMediaCollapsed = true
                        }
                        if (lastTouchedSlotId == activeSide.slotId) {
                            lastTouchedSlotId = mainSlot?.takeIf { !showingLauncherInMain }?.slotId
                        }
                        lastBackPressMs = 0L
                    }
                }
            }
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs <= 2000L) {
                    vdController.suspendAllRenderingForBackground()
                    (context as? Activity)?.finish()
                } else {
                    lastBackPressMs = now
                    onMessage?.invoke("再按一次退出 One Step")
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        ShellSettings.setOneStepSavedSubSlots(context, emptyList())
        ShellSettings.setOneStepSavedSideSlot(context, null)
    }

    fun compactTopSubSlots() {
        val compacted = compactSubSlots(
            slots = topSubSlots,
            minSize = FIXED_TOP_SLOT_COUNT,
            infiniteWindows = infiniteWindows,
        )
        if (compacted.size == topSubSlots.size && compacted.indices.all { topSubSlots[it] == compacted[it] }) {
            return
        }
        topSubSlots.clear()
        topSubSlots.addAll(compacted)
    }

    fun ensureFourBaseSlots() {
        while (topSubSlots.size < FIXED_TOP_SLOT_COUNT) {
            topSubSlots.add(null)
        }
        if (!infiniteWindows && topSubSlots.size > FIXED_TOP_SLOT_COUNT) {
            for (i in topSubSlots.lastIndex downTo FIXED_TOP_SLOT_COUNT) {
                if (topSubSlots[i] == null) {
                    topSubSlots.removeAt(i)
                }
            }
        }
        compactTopSubSlots()
    }

    fun stashMainToTopSlot(targetIndex: Int?) {
        if (shizukuStatus != ShizukuStatus.READY) {
            onMessage?.invoke("多窗收纳需要 Shizuku / 无线调试授权，正在打开激活引导")
            onOpenShizukuGuide()
            return
        }
        val currentMain = mainSlot
        if (currentMain == null || showingLauncherInMain) {
            showingLauncherInMain = true
            onMessage?.invoke("请先在主区域点击打开一个应用，再点「＋」收纳进副窗")
            return
        }
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val idx = targetIndex ?: topSubSlots.indexOfFirst { it == null }
        val canPlace = (idx in topSubSlots.indices && topSubSlots[idx] == null) || infiniteWindows
        if (!canPlace) {
            onMessage?.invoke("副窗格已满，可在工作区设置中开启「无限小窗」")
            return
        }
        runWithTransitionSnapshots(listOf(currentMain.slotId)) {
            if (mainSlot?.slotId != currentMain.slotId) return@runWithTransitionSnapshots
            vdController.setSlotAspect(currentMain.slotId, mainAspect)
            val resolvedIdx = targetIndex ?: topSubSlots.indexOfFirst { it == null }
            if (resolvedIdx in topSubSlots.indices && topSubSlots[resolvedIdx] == null) {
                topSubSlots[resolvedIdx] = currentMain
            } else if (infiniteWindows) {
                topSubSlots.add(currentMain)
            } else {
                return@runWithTransitionSnapshots
            }
            topSlotLastActiveUptimeMs[currentMain.slotId] = SystemClock.uptimeMillis()
            mainSlot = null
            showingLauncherInMain = true
            compactTopSubSlots()
        }
    }

    fun swapTopSlotWithMain(index: Int) {
        if (index !in topSubSlots.indices) return
        val picked = topSubSlots[index] ?: return
        val previousMain = mainSlot
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val snapIds = buildList {
            if (previousMain != null && !showingLauncherInMain) add(previousMain.slotId)
        }
        runWithTransitionSnapshots(snapIds) {
            if (index !in topSubSlots.indices || topSubSlots[index]?.slotId != picked.slotId) return@runWithTransitionSnapshots
            wakeTopSlot(picked.slotId, markActive = false)
            vdController.setSlotAspect(picked.slotId, mainAspect)
            vdController.wakeSlot(picked.slotId)
            vdController.touchSlot(picked.slotId)
            vdController.ensureSlotHosted(picked.slotId, refreshSurface = false)

            val curMain = mainSlot
            if (curMain != null) {
                vdController.setSlotAspect(curMain.slotId, mainAspect)
                topSubSlots[index] = curMain
                topSlotLastActiveUptimeMs[curMain.slotId] = SystemClock.uptimeMillis()
            } else {
                topSubSlots[index] = null
            }
            mainSlot = picked
            lastTouchedSlotId = picked.slotId
            showingLauncherInMain = false

            if (swapInPlace) {
                if (isPortraitMode) {
                    portraitMainOnRight = ShellSettings.setOneStepPortraitMainOnRight(context, !portraitMainOnRight)
                } else {
                    mainOnRight = ShellSettings.setOneStepMainOnRight(context, !mainOnRight)
                }
            }
            compactTopSubSlots()
        }
    }

    fun dismissTopSlot(index: Int) {
        if (index !in topSubSlots.indices) return
        val removed = topSubSlots[index] ?: return
        topSlotFrozenThumbs.remove(removed.slotId)
        topSlotLastActiveUptimeMs.remove(removed.slotId)
        pinnedLiveTopSlotIds = pinnedLiveTopSlotIds - removed.slotId
        vdController.closeSlot(removed.slotId)
        if (infiniteWindows && topSubSlots.size > FIXED_TOP_SLOT_COUNT) {
            topSubSlots.removeAt(index)
            ensureFourBaseSlots()
        } else {
            topSubSlots[index] = null
            compactTopSubSlots()
        }
        onMessage?.invoke("已将 ${removed.app.label} 移出副窗")
    }

    fun swapSidePortraitWithMain() {
        val side = sidePortraitSlot ?: return
        val prevMain = mainSlot
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitMode) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
        val snapIds = buildList {
            add(side.slotId)
            if (prevMain != null && !showingLauncherInMain) add(prevMain.slotId)
        }
        runWithTransitionSnapshots(snapIds) {
            val curSide = sidePortraitSlot?.takeIf { it.slotId == side.slotId } ?: return@runWithTransitionSnapshots
            val curMain = mainSlot
            vdController.setSlotAspect(curSide.slotId, mainAspect)
            vdController.wakeSlot(curSide.slotId)
            vdController.ensureSlotHosted(curSide.slotId, refreshSurface = false)
            if (curMain != null) {
                vdController.setSlotAspect(curMain.slotId, sideAspect)
                sidePortraitSlot = curMain
            } else {
                sidePortraitSlot = null
            }
            mainSlot = curSide
            lastTouchedSlotId = curSide.slotId
            showingLauncherInMain = false
            if (swapInPlace) {
                if (isPortraitMode) {
                    portraitMainOnRight = ShellSettings.setOneStepPortraitMainOnRight(context, !portraitMainOnRight)
                } else {
                    mainOnRight = ShellSettings.setOneStepMainOnRight(context, !mainOnRight)
                }
            }
            compactTopSubSlots()
        }
    }

    fun reorderOrSwapTopSlots(fromIndex: Int, toIndex: Int) {
        if (fromIndex == toIndex) return
        if (fromIndex !in topSubSlots.indices || toIndex !in topSubSlots.indices) return
        val fromItem = topSubSlots[fromIndex] ?: return
        val toItem = topSubSlots[toIndex]
        topSubSlots[toIndex] = fromItem
        topSubSlots[fromIndex] = toItem
        compactTopSubSlots()
    }

    fun swapTopSlotWithSide(topIndex: Int) {
        if (topIndex !in topSubSlots.indices) return
        val picked = topSubSlots[topIndex] ?: return
        val prevSide = sidePortraitSlot
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitMode) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
        val snapIds = buildList {
            if (prevSide != null) add(prevSide.slotId)
        }
        runWithTransitionSnapshots(snapIds) {
            if (topIndex !in topSubSlots.indices || topSubSlots[topIndex]?.slotId != picked.slotId) return@runWithTransitionSnapshots
            wakeTopSlot(picked.slotId, markActive = false)
            vdController.setSlotAspect(picked.slotId, sideAspect)
            vdController.wakeSlot(picked.slotId)
            val curSide = sidePortraitSlot
            if (curSide != null) {
                vdController.setSlotAspect(curSide.slotId, mainAspect)
                topSubSlots[topIndex] = curSide
                topSlotLastActiveUptimeMs[curSide.slotId] = SystemClock.uptimeMillis()
            } else {
                topSubSlots[topIndex] = null
            }
            sidePortraitSlot = picked
            lastTouchedSlotId = picked.slotId
            if (isPortraitMode) {
                portraitMediaCollapsed = false
            } else {
                landscapeSideOpen = true
            }
            compactTopSubSlots()
        }
    }

    fun ejectSlotToNative(slot: WorkspaceSlotItem, fromMain: Boolean) {
        if (fromMain) {
            if (mainSlot?.slotId == slot.slotId) {
                mainSlot = null
                mainFullscreen = false
                showingLauncherInMain = true
            }
        } else {
            if (sidePortraitSlot?.slotId == slot.slotId) {
                sidePortraitSlot = null
                landscapeSideOpen = false
                if (autoPromotedMediaSlotId == slot.slotId) {
                    autoPromotedMediaSlotId = null
                    portraitMediaCollapsed = true
                }
            }
        }
        if (lastTouchedSlotId == slot.slotId) {
            lastTouchedSlotId = if (fromMain) sidePortraitSlot?.slotId else mainSlot?.takeIf { !showingLauncherInMain }?.slotId
        }
        vdController.ejectSlotToNativeDisplay(slot.slotId) { ok ->
            if (!ok) {
                val localOk = launchOnNativeDisplay(context, slot.app.toHostTarget())
                if (!localOk) {
                    onMessage?.invoke("无法在原生屏打开 ${slot.app.label}")
                }
            }
        }
        onMessage?.invoke("已将 ${slot.app.label} 切回原生主屏")
    }

    fun moveMainToPortraitSlot() {
        if (shizukuStatus != ShizukuStatus.READY) {
            onMessage?.invoke("侧窗多任务需要 Shizuku / 无线调试授权，正在打开激活引导")
            onOpenShizukuGuide()
            return
        }
        val currentMain = mainSlot ?: run {
            if (isPortraitMode) {
                portraitMediaCollapsed = !portraitMediaCollapsed
            } else {
                landscapeSideOpen = !landscapeSideOpen
            }
            return
        }
        val prevSide = sidePortraitSlot
        val sideAspect = if (isPortraitMode) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val snapIds = buildList {
            if (!showingLauncherInMain) add(currentMain.slotId)
            if (prevSide != null) add(prevSide.slotId)
        }
        runWithTransitionSnapshots(snapIds) {
            if (mainSlot?.slotId != currentMain.slotId) return@runWithTransitionSnapshots
            val curSide = sidePortraitSlot
            vdController.setSlotAspect(currentMain.slotId, sideAspect)
            sidePortraitSlot = currentMain
            if (isPortraitMode) {
                portraitMediaCollapsed = false
            } else {
                landscapeSideOpen = true
            }
            if (curSide != null) {
                vdController.setSlotAspect(curSide.slotId, mainAspect)
                mainSlot = curSide
                lastTouchedSlotId = curSide.slotId
                showingLauncherInMain = false
            } else {
                mainSlot = null
                lastTouchedSlotId = currentMain.slotId
                showingLauncherInMain = true
            }
        }
    }

    fun launchInSidePortrait(app: InstalledLauncherApp) {
        if (mainSlot?.app?.appKey == app.appKey) {
            moveMainToPortraitSlot()
            return
        }
        sidePortraitSlot?.let { currentSide ->
            if (currentSide.app.appKey == app.appKey) {
                if (isPortraitMode) {
                    portraitMediaCollapsed = false
                } else {
                    landscapeSideOpen = true
                }
                vdController.touchSlot(currentSide.slotId)
                return
            }
        }
        if (shizukuStatus != ShizukuStatus.READY) {
            onMessage?.invoke("竖屏内嵌副窗需要 Shizuku 授权，正在打开授权引导")
            onOpenShizukuGuide()
            return
        }
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitMode) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT

        val existingTopIdx = topSubSlots.indexOfFirst { it?.app?.appKey == app.appKey }
        val moved = topSubSlots.getOrNull(existingTopIdx)
        if (existingTopIdx >= 0 && moved != null) {
            wakeTopSlot(moved.slotId, markActive = false)
            topSubSlots[existingTopIdx] = sidePortraitSlot?.also {
                vdController.setSlotAspect(it.slotId, mainAspect)
                topSlotLastActiveUptimeMs[it.slotId] = SystemClock.uptimeMillis()
            }
            vdController.setSlotAspect(moved.slotId, sideAspect)
            sidePortraitSlot = moved
            lastTouchedSlotId = moved.slotId
            if (isPortraitMode) {
                portraitMediaCollapsed = false
            } else {
                landscapeSideOpen = true
            }
            compactTopSubSlots()
            return
        }

        val existingSide = sidePortraitSlot
        if (existingSide != null) {
            vdController.openOrUpdateSlot(existingSide.slotId, app.toHostTarget(), sideAspect)
            sidePortraitSlot = existingSide.copy(app = app)
            lastTouchedSlotId = existingSide.slotId
        } else {
            val newId = "onestep-slot-${slotIdGenerator.getAndIncrement()}"
            vdController.openOrUpdateSlot(newId, app.toHostTarget(), sideAspect)
            sidePortraitSlot = WorkspaceSlotItem(newId, app)
            lastTouchedSlotId = newId
        }
        if (isPortraitMode) {
            portraitMediaCollapsed = false
        } else {
            landscapeSideOpen = true
        }
    }

    fun openAppInMain(app: InstalledLauncherApp) {
        // 原生屏直出名单（支付/银行/相机等高风控应用）直接走 Display #0 原生启动，不进虚拟屏
        if (app.packageName in nativeDirectSet || app.appKey in nativeDirectSet) {
            val ok = launchOnNativeDisplay(context, app.toHostTarget())
            if (!ok) {
                onMessage?.invoke("无法在原生屏打开 ${app.label}")
            }
            return
        }

        if (mainSlot?.app?.appKey == app.appKey) {
            showingLauncherInMain = false
            mainSlot?.slotId?.let { id ->
                lastTouchedSlotId = id
                vdController.ensureSlotHosted(id, refreshSurface = false)
            }
            return
        }

        val topIdx = topSubSlots.indexOfFirst { it?.app?.appKey == app.appKey }
        if (topIdx >= 0) {
            swapTopSlotWithMain(topIdx)
            return
        }

        if (sidePortraitSlot?.app?.appKey == app.appKey) {
            swapSidePortraitWithMain()
            return
        }

        // Shizuku 未运行/未授权时无感降级为标准原生全屏启动，不强行阻塞引导页
        if (shizukuStatus != ShizukuStatus.READY) {
            val ok = launchOnNativeDisplay(context, app.toHostTarget())
            if (!ok) {
                onMessage?.invoke("无法启动 ${app.label}")
            }
            return
        }

        val targetMainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val fixedViewport = if (!isPortraitMode && isGamePackage(context, app.packageName)) {
            latestGameLandscapeFixedSpec[0]
        } else {
            null
        }
        val prevMain = mainSlot
        if (prevMain != null) {
            val emptyIdx = topSubSlots.indexOfFirst { it == null }
            if (emptyIdx >= 0 || infiniteWindows) {
                val snapIds = if (!showingLauncherInMain) listOf(prevMain.slotId) else emptyList()
                runWithTransitionSnapshots(snapIds) {
                    val curMain = mainSlot
                    if (curMain?.slotId == prevMain.slotId) {
                        val slotIdx = topSubSlots.indexOfFirst { it == null }
                        if (slotIdx >= 0) {
                            vdController.setSlotAspect(curMain.slotId, targetMainAspect)
                            topSubSlots[slotIdx] = curMain
                            topSlotLastActiveUptimeMs[curMain.slotId] = SystemClock.uptimeMillis()
                        } else if (infiniteWindows) {
                            vdController.setSlotAspect(curMain.slotId, targetMainAspect)
                            topSubSlots.add(curMain)
                            topSlotLastActiveUptimeMs[curMain.slotId] = SystemClock.uptimeMillis()
                        }
                    }
                    val newSlotId = "onestep-slot-${slotIdGenerator.getAndIncrement()}"
                    vdController.openOrUpdateSlot(newSlotId, app.toHostTarget(), targetMainAspect, fixedViewport)
                    mainSlot = WorkspaceSlotItem(newSlotId, app)
                    lastTouchedSlotId = newSlotId
                    showingLauncherInMain = false
                }
                return
            } else {
                vdController.openOrUpdateSlot(prevMain.slotId, app.toHostTarget(), targetMainAspect, fixedViewport)
                mainSlot = prevMain.copy(app = app)
                lastTouchedSlotId = prevMain.slotId
                showingLauncherInMain = false
                return
            }
        }

        val newSlotId = "onestep-slot-${slotIdGenerator.getAndIncrement()}"
        vdController.openOrUpdateSlot(newSlotId, app.toHostTarget(), targetMainAspect, fixedViewport)
        mainSlot = WorkspaceSlotItem(newSlotId, app)
        lastTouchedSlotId = newSlotId
        showingLauncherInMain = false
    }

    LaunchedEffect(pendingCaptureApp, rawApps.isEmpty(), shizukuStatus) {
        val cap = pendingCaptureApp ?: return@LaunchedEffect
        // 冷启动时 Shizuku 状态可能在 50~400ms 后才刷新为 READY，避免过早走原生降级把应用弹回主屏
        if (shizukuStatus != ShizukuStatus.READY) {
            delay(1_200L)
            if (shizukuStatus != ShizukuStatus.READY) {
                onConsumeCaptureApp()
                return@LaunchedEffect
            }
        }
        if (rawApps.isEmpty()) {
            delay(500L)
        }
        val matched = rawApps.firstOrNull { it.packageName == cap.first && it.userId == 0 }
            ?: InstalledLauncherApp(
                packageName = cap.first,
                activityName = cap.second,
                label = cap.first.substringAfterLast('.'),
                categoryScore = 10,
            )
        onConsumeCaptureApp()
        openAppInMain(matched)
        showingLauncherInMain = false
    }

    fun promoteMainToTopMediaAuto(targetSlotId: String) {
        val currentMain = mainSlot?.takeIf { it.slotId == targetSlotId } ?: return
        val prevMedia = sidePortraitSlot
        portraitMediaCollapsed = false
        vdController.switchSlotAspectWithSpec(currentMain.slotId, SlotAspect.LANDSCAPE, targetCinemaSpecs[0])
        sidePortraitSlot = currentMain
        if (prevMedia != null) {
            vdController.setSlotAspect(prevMedia.slotId, SlotAspect.PORTRAIT)
            val emptyIdx = topSubSlots.indexOfFirst { it == null }
            if (emptyIdx >= 0) {
                topSubSlots[emptyIdx] = prevMedia
                mainSlot = null
                showingLauncherInMain = true
            } else if (infiniteWindows) {
                topSubSlots.add(prevMedia)
                mainSlot = null
                showingLauncherInMain = true
            } else {
                mainSlot = prevMedia
                showingLauncherInMain = false
            }
        } else {
            mainSlot = null
            showingLauncherInMain = true
        }
        autoPromotedMediaSlotId = currentMain.slotId
        promoteCooldownUntilMs = System.currentTimeMillis() + 650L
        onMessage?.invoke("检测到横屏播放，已升入顶部 16:9 播放区")
    }

    fun demoteTopMediaToMainAfterPortrait(
        targetSlotId: String,
        initiatedByManualReturn: Boolean = false,
    ) {
        if (isDemotingTopMedia) return
        if (sidePortraitSlot?.slotId != targetSlotId) return
        isDemotingTopMedia = true
        demoteTopMediaJob?.cancel()
        demoteTopMediaJob = diagScope.launch {
            try {
                val initialOrient = vdController.slotsState.value[targetSlotId]?.requestedOrientation
                    ?: SlotOrientationRequest.UNSPECIFIED
                if (shouldSendBackBeforeDemote(initialOrient, initiatedByManualReturn)) {
                    vdController.injectSlotKey(targetSlotId, android.view.KeyEvent.KEYCODE_BACK)
                    withTimeoutOrNull(180L) {
                        vdController.slotsState.first {
                            it[targetSlotId]?.requestedOrientation != SlotOrientationRequest.LANDSCAPE
                        }
                    }
                }
                if (sidePortraitSlot?.slotId != targetSlotId) return@launch

                vdController.switchSlotAspectWithSpec(targetSlotId, SlotAspect.PORTRAIT, targetCinemaSpecs[1])
                delay(70L)

                val currentMedia = sidePortraitSlot?.takeIf { it.slotId == targetSlotId } ?: return@launch
                val existingMain = mainSlot
                if (existingMain != null) {
                    vdController.setSlotAspect(existingMain.slotId, SlotAspect.PORTRAIT)
                    val emptyIdx = topSubSlots.indexOfFirst { it == null }
                    if (emptyIdx >= 0) {
                        topSubSlots[emptyIdx] = existingMain
                    } else if (infiniteWindows) {
                        topSubSlots.add(existingMain)
                    } else if (topSubSlots.isNotEmpty()) {
                        val replaceIdx = topSubSlots.lastIndex
                        topSubSlots[replaceIdx]?.let { vdController.closeSlot(it.slotId) }
                        topSubSlots[replaceIdx] = existingMain
                    }
                }
                vdController.wakeSlot(currentMedia.slotId)
                mainSlot = currentMedia
                showingLauncherInMain = false
                sidePortraitSlot = null
                portraitMediaCollapsed = true
                autoPromotedMediaSlotId = null
                demoteCooldownUntilMs = System.currentTimeMillis() + 750L
                onMessage?.invoke("已切回竖屏并返回主屏")
            } finally {
                isDemotingTopMedia = false
            }
        }
    }

    LaunchedEffect(
        vdController,
        mainSlot?.slotId,
        sidePortraitSlot?.slotId,
        showingLauncherInMain,
        mainFullscreen,
        isPortraitMode,
        autoPromoteLandscape,
        isDemotingTopMedia,
    ) {
        if (sidePortraitSlot?.slotId != autoPromotedMediaSlotId) {
            autoPromotedMediaSlotId = null
        }
        vdController.slotsState.collect { snapshots ->
            val mainId = mainSlot?.slotId
            val topId = sidePortraitSlot?.slotId
            val mainOrient = mainId?.let { snapshots[it]?.requestedOrientation } ?: SlotOrientationRequest.UNSPECIFIED
            val prevMainOrient = mainId?.let { lastSeenSlotOrientations[it] } ?: SlotOrientationRequest.UNSPECIFIED
            val topOrient = topId?.let { snapshots[it]?.requestedOrientation } ?: SlotOrientationRequest.UNSPECIFIED

            if (mainId != null) {
                lastSeenSlotOrientations[mainId] = mainOrient
            }
            if (topId != null) {
                lastSeenSlotOrientations[topId] = topOrient
            }
            lastSeenSlotOrientations.keys.retainAll(snapshots.keys)

            when (
                val action = evaluateAutoMediaOrientationAction(
                    enabled = autoPromoteLandscape,
                    isPortraitLayout = isPortraitMode,
                    showingLauncherInMain = showingLauncherInMain,
                    mainFullscreen = mainFullscreen,
                    mainSlotId = mainId,
                    mainOrientation = mainOrient,
                    previousMainOrientation = prevMainOrient,
                    topMediaSlotId = topId,
                    topMediaOrientation = topOrient,
                    autoPromotedMediaSlotId = autoPromotedMediaSlotId,
                    nowMs = System.currentTimeMillis(),
                    promoteCooldownUntilMs = promoteCooldownUntilMs,
                    demoteCooldownUntilMs = demoteCooldownUntilMs,
                    isTransitioning = isDemotingTopMedia,
                )
            ) {
                is AutoMediaOrientationAction.PromoteMainToTopMedia -> promoteMainToTopMediaAuto(action.slotId)
                is AutoMediaOrientationAction.DemoteTopMediaToMainAndCollapse ->
                    demoteTopMediaToMainAfterPortrait(action.slotId, initiatedByManualReturn = false)
                AutoMediaOrientationAction.None -> Unit
            }
        }
    }

    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val reduceMotion = rememberReduceMotionEnabled()

    var rootContainerRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (!wallpaperBackground) {
                    Modifier.background(DARK_FALLBACK_BG_BRUSH)
                } else {
                    Modifier
                },
            )
            .onGloballyPositioned {
                val rect = it.boundsInRoot()
                slotBounds.rootOrigin = rect.topLeft
                rootContainerRect = rect
            }
            .testTag(HOME_APPS_CARD_TAG),
    ) {
        val totalWidth = maxWidth
        val totalHeight = maxHeight
        val isPortraitLayout = totalHeight > totalWidth
        val isCompactPhoneLandscape = isCompactPhoneLandscapeLayout(totalWidth.value, totalHeight.value)
        val useVerticalSubStrip = isPortraitLayout || isCompactPhoneLandscape
        LaunchedEffect(isPortraitLayout) {
            isPortraitMode = isPortraitLayout
        }

        LaunchedEffect(isPortraitLayout) {
            val mainAspect = if (isPortraitLayout) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
            val sideAspect = if (isPortraitLayout) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
            mainSlot?.let { vdController.setSlotAspect(it.slotId, mainAspect) }
            topSubSlots.forEach { slot -> slot?.let { vdController.setSlotAspect(it.slotId, mainAspect) } }
            sidePortraitSlot?.let { vdController.setSlotAspect(it.slotId, sideAspect) }
        }

        val cutoutTopDp = with(density) { WindowInsets.displayCutout.getTop(density).toDp() }
        val statusBarHeightDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
        // 状态栏采用全透明悬浮叠加（与系统沉浸视频/桌面一致），不推低顶部内容也不绘制黑底条
        val topSafeInsetDp = 0.dp
        // 顶部收起条高度严格与系统状态栏/挖孔高度一致
        val portraitCutoutBarHeight = maxOf(statusBarHeightDp, cutoutTopDp, 32.dp)
        var mainIsGame by remember { mutableStateOf(false) }
        val mainPackageName = mainSlot?.app?.packageName
        LaunchedEffect(mainPackageName) {
            mainIsGame = if (mainPackageName != null) {
                isGamePackageAsync(appContext, mainPackageName)
            } else {
                false
            }
        }
        val gap = if (isPortraitLayout) 0.dp else 1.dp
        val effectiveWidth = totalWidth.coerceAtLeast(240.dp)
        val navBarBottomDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
        // 全面屏小白条开启避让时，以及三键导航栏未收起可见时，底部预留安全留白防止遮挡应用底部功能键
        val bottomNavAvoidDp = when {
            navBarBottomDp <= 0.dp -> 0.dp
            gestureBarAvoidance -> navBarBottomDp
            navBarBottomDp >= 36.dp -> navBarBottomDp
            else -> 0.dp
        }
        val fullscreenBottomTrimDp = if (mainIsGame) 0.dp else bottomNavAvoidDp
        SideEffect {
            val rect = rootContainerRect
            if (rect != null) {
                val trimPx = with(density) { fullscreenBottomTrimDp.toPx() }
                val trimmedBottom = (rect.bottom - trimPx).coerceAtLeast(rect.top + 1f)
                slotBounds.update(
                    FullscreenZone,
                    rect.copy(bottom = trimmedBottom),
                )
            }
        }
        val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
        val effectiveBottomPad = if (showingLauncherInMain) maxOf(imeBottomDp, bottomNavAvoidDp) else bottomNavAvoidDp
        val bodyHeight = (totalHeight - topSafeInsetDp).coerceAtLeast(200.dp)

        val showLandscapeSide = !isPortraitLayout && (landscapeSideOpen || sidePortraitSlot != null)
        val splitHandleThickness = 0.dp
        // 手机横屏左侧 4 格竖排等比缩略副窗：未开右侧竖屏窗时占 20%（精确 1:4 等比于右侧 80% 主舞台）；开启侧窗时略收敛至 16%
        val compactLandscapeRailWidth = if (showLandscapeSide) {
            (effectiveWidth * 0.16f).coerceIn(112.dp, 168.dp)
        } else {
            (effectiveWidth * 0.20f).coerceIn(136.dp, 210.dp)
        }
        val sidePaneWidth = if (showLandscapeSide) {
            if (isCompactPhoneLandscape) {
                val usableW = (effectiveWidth - compactLandscapeRailWidth - gap * 2).coerceAtLeast(240.dp)
                val maxSideW = (usableW - 220.dp).coerceAtLeast(180.dp)
                val minSideW = 210.dp.coerceAtMost(maxSideW)
                (usableW * landscapeSideRatio).coerceIn(minSideW, maxSideW)
            } else {
                val usableW = (effectiveWidth - splitHandleThickness).coerceAtLeast(240.dp)
                val maxSideW = (usableW - 200.dp).coerceAtLeast(160.dp)
                (usableW * landscapeSideRatio).coerceIn(160.dp, maxSideW)
            }
        } else {
            (effectiveWidth * landscapeSideRatio).coerceIn(160.dp, 320.dp)
        }
        val mainColumnWidth = when {
            isPortraitLayout -> effectiveWidth
            isCompactPhoneLandscape && !showLandscapeSide ->
                (effectiveWidth - compactLandscapeRailWidth - gap).coerceAtLeast(220.dp)
            isCompactPhoneLandscape ->
                (effectiveWidth - compactLandscapeRailWidth - sidePaneWidth - gap * 2).coerceAtLeast(220.dp)
            !showLandscapeSide -> effectiveWidth
            else -> (effectiveWidth - sidePaneWidth - splitHandleThickness).coerceAtLeast(200.dp)
        }
        val topCellWidth = ((mainColumnWidth - gap * (FIXED_TOP_SLOT_COUNT - 1)) / FIXED_TOP_SLOT_COUNT)
            .coerceAtLeast(48.dp)
        val mainBarHeight = 24.dp
        val availableStackHeight = (bodyHeight - gap - mainBarHeight).coerceAtLeast(150.dp)
        val topRowHeight = (availableStackHeight * (topCellWidth / (mainColumnWidth + topCellWidth)))
            .coerceIn(68.dp, 180.dp)

        val portraitMediaBarHeight = 30.dp
        val portraitMetrics = remember(isPortraitLayout, effectiveWidth, bodyHeight, gap, portraitMediaCollapsed, portraitCutoutBarHeight) {
            if (isPortraitLayout) {
                computePortraitCinemaMetrics(
                    effectiveWidthDp = effectiveWidth.value,
                    bodyHeightDp = bodyHeight.value,
                    gapDp = gap.value,
                    mediaCollapsed = portraitMediaCollapsed,
                    mediaBarHeightDp = portraitMediaBarHeight.value,
                    collapsedBarHeightDp = portraitCutoutBarHeight.value,
                )
            } else {
                null
            }
        }
        val expandedPortraitMetrics = remember(isPortraitLayout, effectiveWidth, bodyHeight, gap, portraitCutoutBarHeight) {
            if (isPortraitLayout) {
                computePortraitCinemaMetrics(
                    effectiveWidthDp = effectiveWidth.value,
                    bodyHeightDp = bodyHeight.value,
                    gapDp = gap.value,
                    mediaCollapsed = false,
                    mediaBarHeightDp = portraitMediaBarHeight.value,
                    collapsedBarHeightDp = portraitCutoutBarHeight.value,
                )
            } else {
                null
            }
        }
        val collapsedPortraitMetrics = remember(isPortraitLayout, effectiveWidth, bodyHeight, gap, portraitCutoutBarHeight) {
            if (isPortraitLayout) {
                computePortraitCinemaMetrics(
                    effectiveWidthDp = effectiveWidth.value,
                    bodyHeightDp = bodyHeight.value,
                    gapDp = gap.value,
                    mediaCollapsed = true,
                    mediaBarHeightDp = portraitMediaBarHeight.value,
                    collapsedBarHeightDp = portraitCutoutBarHeight.value,
                )
            } else {
                null
            }
        }
        val topMediaBarHeight = portraitCutoutBarHeight
        val topMediaTotalHeight = (portraitMetrics?.topMediaTotalHeightDp ?: portraitCutoutBarHeight.value).dp
        val animatedTopMediaTotalHeight by animateDpAsState(
            targetValue = topMediaTotalHeight,
            animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.88f, stiffness = 460f),
            label = "topMediaHeight",
        )
        val portraitSideRailWidth = (portraitMetrics?.sideRailWidthDp ?: 96f).dp
        val portraitMainStageWidth = (portraitMetrics?.mainStageWidthDp ?: effectiveWidth.value).dp
        val portraitBottomHeight = (portraitMetrics?.bottomHeightDp ?: bodyHeight.value).dp
        val sideViewportHeight = if (isPortraitLayout) {
            (expandedPortraitMetrics?.topMediaVideoHeightDp ?: 110f).dp.coerceAtLeast(110.dp)
        } else {
            (bodyHeight - 26.dp - bottomNavAvoidDp).coerceAtLeast(124.dp)
        }
        val mainStageHeight = when {
            isPortraitLayout -> portraitBottomHeight
            isCompactPhoneLandscape -> bodyHeight
            else -> (bodyHeight - topRowHeight - gap).coerceAtLeast(110.dp)
        }

        val hostDpi = configuration.densityDpi.takeIf { it > 0 } ?: 420
        val fullPortraitStageHeight = (portraitBottomHeight - mainBarHeight - bottomNavAvoidDp).coerceAtLeast(160.dp)
        val collapsedPortraitStageHeight = ((collapsedPortraitMetrics?.bottomHeightDp ?: bodyHeight.value).dp - mainBarHeight - bottomNavAvoidDp).coerceAtLeast(160.dp)
        val portraitSpec = remember(isPortraitLayout, portraitMainStageWidth, fullPortraitStageHeight, sidePaneWidth, sideViewportHeight, hostDpi, density) {
            with(density) {
                if (isPortraitLayout) {
                    computeAdaptiveViewportSpec(portraitMainStageWidth.roundToPx(), fullPortraitStageHeight.roundToPx(), hostDpi)
                } else {
                    computeAdaptiveViewportSpec(sidePaneWidth.roundToPx(), sideViewportHeight.roundToPx(), hostDpi)
                }
            }
        }
        val collapsedPortraitSpec = remember(isPortraitLayout, portraitMainStageWidth, collapsedPortraitStageHeight, hostDpi, density) {
            with(density) {
                computeAdaptiveViewportSpec(portraitMainStageWidth.roundToPx(), collapsedPortraitStageHeight.roundToPx(), hostDpi)
            }
        }
        val landscapeSpec = remember(isPortraitLayout, mainColumnWidth, mainStageHeight, effectiveWidth, sideViewportHeight, portraitSpec, hostDpi, density) {
            with(density) {
                if (isPortraitLayout) {
                    val mediaRatio = (effectiveWidth.value / sideViewportHeight.value.coerceAtLeast(1f)).coerceIn(1.5f, 2.0f)
                    computeMatchedLandscapeMediaSpec(portraitSpec, mediaRatio)
                } else {
                    computeAdaptiveViewportSpec(mainColumnWidth.roundToPx(), (mainStageHeight - mainBarHeight - bottomNavAvoidDp).coerceAtLeast(110.dp).roundToPx(), hostDpi)
                }
            }
        }
        val gameLandscapeFixedSpec = remember(totalWidth, totalHeight, hostDpi, density) {
            with(density) {
                computeAdaptiveViewportSpec(
                    viewWidthPx = totalWidth.roundToPx(),
                    viewHeightPx = totalHeight.roundToPx(),
                    hostDensityDpi = hostDpi,
                )
            }
        }
        SideEffect {
            if (isPortraitLayout) {
                targetCinemaSpecs[0] = landscapeSpec
                targetCinemaSpecs[1] = collapsedPortraitSpec
            }
            latestGameLandscapeFixedSpec[0] = gameLandscapeFixedSpec
            slotBounds.topStripVertical = useVerticalSubStrip
        }
        LaunchedEffect(landscapeSpec, portraitSpec) {
            vdController.updateViewportSpec(SlotAspect.LANDSCAPE, landscapeSpec)
            vdController.updateViewportSpec(SlotAspect.PORTRAIT, portraitSpec)
        }

        val mainBaseSpec = if (isPortraitLayout) portraitSpec else landscapeSpec
        val fullscreenMainSpec = remember(totalWidth, totalHeight, fullscreenBottomTrimDp, hostDpi, mainBaseSpec.densityDpi, density) {
            with(density) {
                computeFullscreenMatchedViewportSpec(
                    fullWidthPx = totalWidth.roundToPx(),
                    fullHeightPx = (totalHeight - fullscreenBottomTrimDp).coerceAtLeast(200.dp).roundToPx(),
                    hostDensityDpi = hostDpi,
                    lockedDensityDpi = mainBaseSpec.densityDpi,
                )
            }
        }
        var viewportOverrideSlotId by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(
            mainFullscreen,
            showingLauncherInMain,
            mainSlot?.slotId,
            fullscreenMainSpec,
            mainBaseSpec,
            mainIsGame,
        ) {
            val targetId = if (!showingLauncherInMain) mainSlot?.slotId else null
            val prevId = viewportOverrideSlotId
            if (prevId != null && prevId != targetId) {
                vdController.clearSlotViewportOverride(prevId)
            }
            if (targetId == null) {
                viewportOverrideSlotId = null
                return@LaunchedEffect
            }
            val currentSlotSpec = vdController.slotsState.value[targetId]?.viewport ?: mainBaseSpec
            val wantsFullscreenSpec = mainFullscreen &&
                shouldResizeViewportForFullscreen(currentSlotSpec, fullscreenMainSpec, mainIsGame)
            if (wantsFullscreenSpec) {
                vdController.updateSlotViewport(targetId, fullscreenMainSpec)
                viewportOverrideSlotId = targetId
            } else {
                if (prevId == targetId) {
                    vdController.clearSlotViewportOverride(targetId)
                }
                viewportOverrideSlotId = null
            }
        }

        val mainAspect = if (isPortraitLayout) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitLayout) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
        val topSubSlotsList = topSubSlots.toList()
        val activePackages = remember(mainSlot, sidePortraitSlot, topSubSlotsList) {
            buildSet {
                mainSlot?.app?.appKey?.let(::add)
                topSubSlotsList.forEach { it?.app?.appKey?.let(::add) }
                sidePortraitSlot?.app?.appKey?.let(::add)
            }
        }
        val anyOverlayOpen = showWorkspaceSettings ||
            showPinPickerDialog ||
            showNativeDirectPickerDialog ||
            showTransferShelf ||
            edgeIndexActive

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topSafeInsetDp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            if (isPortraitLayout) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    OneStepTopMediaStage(
                        slot = sidePortraitSlot,
                        collapsed = portraitMediaCollapsed,
                        totalHeight = animatedTopMediaTotalHeight.coerceAtLeast(0.dp),
                        barHeight = topMediaBarHeight,
                        suggestedApps = mediaSuggestedApps,
                        mainHasApp = mainSlot != null && !showingLauncherInMain,
                        onPickApp = { app ->
                            portraitMediaCollapsed = false
                            launchInSidePortrait(app)
                        },
                        onMoveMainToMedia = {
                            portraitMediaCollapsed = false
                            moveMainToPortraitSlot()
                        },
                        onToggleCollapsed = {
                            val nextCollapsed = !portraitMediaCollapsed
                            portraitMediaCollapsed = nextCollapsed
                            if (!nextCollapsed) {
                                sidePortraitSlot?.slotId?.let { vdController.ensureSlotHosted(it, refreshSurface = true) }
                            }
                        },
                        transitionBounds = slotBounds,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        if (portraitMainOnRight) {
                            OneStepVerticalSubTaskRail(
                                width = portraitSideRailWidth,
                                gap = gap,
                                slots = topSubSlotsList,
                                infiniteWindows = infiniteWindows,
                                mainHasLiveApp = mainSlot != null && !showingLauncherInMain,
                                onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                                transitionBounds = slotBounds,
                                scrollState = topStripScrollState,
                                highlightedDropIndex = (activeTopDropTarget as? TopDragDropTarget.TopSlot)?.index,
                                modifier = Modifier.fillMaxHeight(),
                            )
                            OneStepMainStage(
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                mainSlot = mainSlot,
                                isPortraitLayout = true,
                                showingLauncher = showingLauncherInMain || mainSlot == null,
                                hasOverlay = anyOverlayOpen,
                                apps = filteredApps,
                                pinnedPackages = pinnedPackages,
                                activePackages = activePackages,
                                searchQuery = searchQuery,
                                onSearchQueryChange = { searchQuery = it },
                                shizukuStatus = shizukuStatus,
                                vdController = vdController,
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                onAppClick = { openAppInMain(it) },
                                onAppLongClick = { showPinPickerDialog = true },
                                onResumeMainApp = { showingLauncherInMain = false },
                                onOpenSettings = { showWorkspaceSettings = true },
                                onOpenTransfer = { showTransferShelf = !showTransferShelf },
                                transferItemCount = transferItems.size,
                                hideBuiltInAlphabetRail = edgeIndexEnabled,
                                transitionBounds = slotBounds,
                                onExpandCollapsedTopMedia = if (portraitMediaCollapsed && sidePortraitSlot != null) {
                                    {
                                        portraitMediaCollapsed = false
                                        sidePortraitSlot?.slotId?.let { vdController.ensureSlotHosted(it, refreshSurface = true) }
                                    }
                                } else {
                                    null
                                },
                                bottomNavAvoidDp = bottomNavAvoidDp,
                                launcherBottomPadding = effectiveBottomPad,
                            )
                        } else {
                            OneStepMainStage(
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                mainSlot = mainSlot,
                                isPortraitLayout = true,
                                showingLauncher = showingLauncherInMain || mainSlot == null,
                                hasOverlay = anyOverlayOpen,
                                apps = filteredApps,
                                pinnedPackages = pinnedPackages,
                                activePackages = activePackages,
                                searchQuery = searchQuery,
                                onSearchQueryChange = { searchQuery = it },
                                shizukuStatus = shizukuStatus,
                                vdController = vdController,
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                onAppClick = { openAppInMain(it) },
                                onAppLongClick = { showPinPickerDialog = true },
                                onResumeMainApp = { showingLauncherInMain = false },
                                onOpenSettings = { showWorkspaceSettings = true },
                                onOpenTransfer = { showTransferShelf = !showTransferShelf },
                                transferItemCount = transferItems.size,
                                hideBuiltInAlphabetRail = edgeIndexEnabled,
                                transitionBounds = slotBounds,
                                onExpandCollapsedTopMedia = if (portraitMediaCollapsed && sidePortraitSlot != null) {
                                    {
                                        portraitMediaCollapsed = false
                                        sidePortraitSlot?.slotId?.let { vdController.ensureSlotHosted(it, refreshSurface = true) }
                                    }
                                } else {
                                    null
                                },
                                bottomNavAvoidDp = bottomNavAvoidDp,
                                launcherBottomPadding = effectiveBottomPad,
                            )
                            OneStepVerticalSubTaskRail(
                                width = portraitSideRailWidth,
                                gap = gap,
                                slots = topSubSlotsList,
                                infiniteWindows = infiniteWindows,
                                mainHasLiveApp = mainSlot != null && !showingLauncherInMain,
                                onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                                transitionBounds = slotBounds,
                                scrollState = topStripScrollState,
                                highlightedDropIndex = (activeTopDropTarget as? TopDragDropTarget.TopSlot)?.index,
                                modifier = Modifier.fillMaxHeight(),
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    if (isCompactPhoneLandscape) {
                        if (!mainOnRight) {
                            OneStepVerticalSubTaskRail(
                                width = compactLandscapeRailWidth,
                                gap = gap,
                                slots = topSubSlotsList,
                                infiniteWindows = infiniteWindows,
                                mainHasLiveApp = mainSlot != null && !showingLauncherInMain,
                                onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                                visibleSlotCount = FIXED_TOP_SLOT_COUNT,
                                transitionBounds = slotBounds,
                                scrollState = topStripScrollState,
                                highlightedDropIndex = (activeTopDropTarget as? TopDragDropTarget.TopSlot)?.index,
                                modifier = Modifier.fillMaxHeight(),
                            )
                            OneStepMainStage(
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                mainSlot = mainSlot,
                                isPortraitLayout = false,
                                showingLauncher = showingLauncherInMain || mainSlot == null,
                                hasOverlay = anyOverlayOpen,
                                apps = filteredApps,
                                pinnedPackages = pinnedPackages,
                                activePackages = activePackages,
                                searchQuery = searchQuery,
                                onSearchQueryChange = { searchQuery = it },
                                shizukuStatus = shizukuStatus,
                                vdController = vdController,
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                onAppClick = { openAppInMain(it) },
                                onAppLongClick = { showPinPickerDialog = true },
                                onResumeMainApp = { showingLauncherInMain = false },
                                onOpenSettings = { showWorkspaceSettings = true },
                                onOpenTransfer = { showTransferShelf = !showTransferShelf },
                                transferItemCount = transferItems.size,
                                hideBuiltInAlphabetRail = edgeIndexEnabled,
                                transitionBounds = slotBounds,
                                onOpenLandscapeSide = if (!showLandscapeSide) {
                                    { landscapeSideOpen = true }
                                } else {
                                    null
                                },
                                bottomNavAvoidDp = bottomNavAvoidDp,
                                launcherBottomPadding = effectiveBottomPad,
                            )
                            if (showLandscapeSide) {
                                OneStepPortraitSidePane(
                                    modifier = Modifier.width(sidePaneWidth).fillMaxHeight(),
                                    slot = sidePortraitSlot,
                                    paneTitle = "独立竖屏小窗",
                                    suggestedApps = sideSuggestedApps,
                                    mainHasApp = mainSlot != null,
                                    onPickApp = { launchInSidePortrait(it) },
                                    onMoveMainToPortrait = { moveMainToPortraitSlot() },
                                    onClosePortrait = {
                                        sidePortraitSlot?.let { vdController.closeSlot(it.slotId) }
                                        sidePortraitSlot = null
                                        landscapeSideOpen = false
                                    },
                                    transitionBounds = slotBounds,
                                    bottomNavAvoidDp = bottomNavAvoidDp,
                                )
                            }
                        } else {
                            if (showLandscapeSide) {
                                OneStepPortraitSidePane(
                                    modifier = Modifier.width(sidePaneWidth).fillMaxHeight(),
                                    slot = sidePortraitSlot,
                                    paneTitle = "独立竖屏小窗",
                                    suggestedApps = sideSuggestedApps,
                                    mainHasApp = mainSlot != null,
                                    onPickApp = { launchInSidePortrait(it) },
                                    onMoveMainToPortrait = { moveMainToPortraitSlot() },
                                    onClosePortrait = {
                                        sidePortraitSlot?.let { vdController.closeSlot(it.slotId) }
                                        sidePortraitSlot = null
                                        landscapeSideOpen = false
                                    },
                                    transitionBounds = slotBounds,
                                    bottomNavAvoidDp = bottomNavAvoidDp,
                                )
                            }
                            OneStepMainStage(
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                mainSlot = mainSlot,
                                isPortraitLayout = false,
                                showingLauncher = showingLauncherInMain || mainSlot == null,
                                hasOverlay = anyOverlayOpen,
                                apps = filteredApps,
                                pinnedPackages = pinnedPackages,
                                activePackages = activePackages,
                                searchQuery = searchQuery,
                                onSearchQueryChange = { searchQuery = it },
                                shizukuStatus = shizukuStatus,
                                vdController = vdController,
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                onAppClick = { openAppInMain(it) },
                                onAppLongClick = { showPinPickerDialog = true },
                                onResumeMainApp = { showingLauncherInMain = false },
                                onOpenSettings = { showWorkspaceSettings = true },
                                onOpenTransfer = { showTransferShelf = !showTransferShelf },
                                transferItemCount = transferItems.size,
                                hideBuiltInAlphabetRail = edgeIndexEnabled,
                                transitionBounds = slotBounds,
                                onOpenLandscapeSide = if (!showLandscapeSide) {
                                    { landscapeSideOpen = true }
                                } else {
                                    null
                                },
                                bottomNavAvoidDp = bottomNavAvoidDp,
                                launcherBottomPadding = effectiveBottomPad,
                            )
                            OneStepVerticalSubTaskRail(
                                width = compactLandscapeRailWidth,
                                gap = gap,
                                slots = topSubSlotsList,
                                infiniteWindows = infiniteWindows,
                                mainHasLiveApp = mainSlot != null && !showingLauncherInMain,
                                onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                                visibleSlotCount = FIXED_TOP_SLOT_COUNT,
                                transitionBounds = slotBounds,
                                scrollState = topStripScrollState,
                                highlightedDropIndex = (activeTopDropTarget as? TopDragDropTarget.TopSlot)?.index,
                                modifier = Modifier.fillMaxHeight(),
                            )
                        }
                    } else if (!showLandscapeSide) {
                        LandscapeMainWorkspaceColumn(
                            topRowHeight = topRowHeight,
                            gap = gap,
                            topSubSlots = topSubSlotsList,
                            infiniteWindows = infiniteWindows,
                            mainSlot = mainSlot,
                            showingLauncher = showingLauncherInMain || mainSlot == null,
                            hasOverlay = anyOverlayOpen,
                            filteredApps = filteredApps,
                            pinnedPackages = pinnedPackages,
                            activePackages = activePackages,
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            shizukuStatus = shizukuStatus,
                            vdController = vdController,
                            onOpenShizukuGuide = onOpenShizukuGuide,
                            onAppClick = { openAppInMain(it) },
                            onAppLongClick = { showPinPickerDialog = true },
                            onResumeMainApp = { showingLauncherInMain = false },
                            onOpenSettings = { showWorkspaceSettings = true },
                            onOpenTransfer = { showTransferShelf = !showTransferShelf },
                            transferItemCount = transferItems.size,
                            hideBuiltInAlphabetRail = edgeIndexEnabled,
                            onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                            slotBounds = slotBounds,
                            topStripScrollState = topStripScrollState,
                            highlightedDropIndex = (activeTopDropTarget as? TopDragDropTarget.TopSlot)?.index,
                            onOpenLandscapeSide = if (!showLandscapeSide) {
                                { landscapeSideOpen = true }
                            } else {
                                null
                            },
                            bottomNavAvoidDp = bottomNavAvoidDp,
                            launcherBottomPadding = effectiveBottomPad,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    } else if (mainOnRight) {
                        OneStepPortraitSidePane(
                            modifier = Modifier.width(sidePaneWidth).fillMaxHeight(),
                            slot = sidePortraitSlot,
                            paneTitle = "独立竖屏小窗",
                            suggestedApps = sideSuggestedApps,
                            mainHasApp = mainSlot != null,
                            onPickApp = { launchInSidePortrait(it) },
                            onMoveMainToPortrait = { moveMainToPortraitSlot() },
                            onClosePortrait = {
                                sidePortraitSlot?.let { vdController.closeSlot(it.slotId) }
                                sidePortraitSlot = null
                                landscapeSideOpen = false
                            },
                            transitionBounds = slotBounds,
                            bottomNavAvoidDp = bottomNavAvoidDp,
                        )
                        LandscapeMainWorkspaceColumn(
                            topRowHeight = topRowHeight,
                            gap = gap,
                            topSubSlots = topSubSlotsList,
                            infiniteWindows = infiniteWindows,
                            mainSlot = mainSlot,
                            showingLauncher = showingLauncherInMain || mainSlot == null,
                            hasOverlay = anyOverlayOpen,
                            filteredApps = filteredApps,
                            pinnedPackages = pinnedPackages,
                            activePackages = activePackages,
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            shizukuStatus = shizukuStatus,
                            vdController = vdController,
                            onOpenShizukuGuide = onOpenShizukuGuide,
                            onAppClick = { openAppInMain(it) },
                            onAppLongClick = { showPinPickerDialog = true },
                            onResumeMainApp = { showingLauncherInMain = false },
                            onOpenSettings = { showWorkspaceSettings = true },
                            onOpenTransfer = { showTransferShelf = !showTransferShelf },
                            transferItemCount = transferItems.size,
                            hideBuiltInAlphabetRail = edgeIndexEnabled,
                            onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                            slotBounds = slotBounds,
                            topStripScrollState = topStripScrollState,
                            highlightedDropIndex = (activeTopDropTarget as? TopDragDropTarget.TopSlot)?.index,
                            onOpenLandscapeSide = if (!showLandscapeSide) {
                                { landscapeSideOpen = true }
                            } else {
                                null
                            },
                            bottomNavAvoidDp = bottomNavAvoidDp,
                            launcherBottomPadding = effectiveBottomPad,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    } else {
                        LandscapeMainWorkspaceColumn(
                            topRowHeight = topRowHeight,
                            gap = gap,
                            topSubSlots = topSubSlotsList,
                            infiniteWindows = infiniteWindows,
                            mainSlot = mainSlot,
                            showingLauncher = showingLauncherInMain || mainSlot == null,
                            hasOverlay = anyOverlayOpen,
                            filteredApps = filteredApps,
                            pinnedPackages = pinnedPackages,
                            activePackages = activePackages,
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            shizukuStatus = shizukuStatus,
                            vdController = vdController,
                            onOpenShizukuGuide = onOpenShizukuGuide,
                            onAppClick = { openAppInMain(it) },
                            onAppLongClick = { showPinPickerDialog = true },
                            onResumeMainApp = { showingLauncherInMain = false },
                            onOpenSettings = { showWorkspaceSettings = true },
                            onOpenTransfer = { showTransferShelf = !showTransferShelf },
                            transferItemCount = transferItems.size,
                            hideBuiltInAlphabetRail = edgeIndexEnabled,
                            onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                            slotBounds = slotBounds,
                            topStripScrollState = topStripScrollState,
                            highlightedDropIndex = (activeTopDropTarget as? TopDragDropTarget.TopSlot)?.index,
                            onOpenLandscapeSide = if (!showLandscapeSide) {
                                { landscapeSideOpen = true }
                            } else {
                                null
                            },
                            bottomNavAvoidDp = bottomNavAvoidDp,
                            launcherBottomPadding = effectiveBottomPad,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                        OneStepPortraitSidePane(
                            modifier = Modifier.width(sidePaneWidth).fillMaxHeight(),
                            slot = sidePortraitSlot,
                            paneTitle = "独立竖屏小窗",
                            suggestedApps = sideSuggestedApps,
                            mainHasApp = mainSlot != null,
                            onPickApp = { launchInSidePortrait(it) },
                            onMoveMainToPortrait = { moveMainToPortraitSlot() },
                            onClosePortrait = {
                                sidePortraitSlot?.let { vdController.closeSlot(it.slotId) }
                                sidePortraitSlot = null
                                landscapeSideOpen = false
                            },
                            transitionBounds = slotBounds,
                            bottomNavAvoidDp = bottomNavAvoidDp,
                        )
                    }
                }
            }
        }

        val livePlacements = remember(
            topSubSlotsList,
            sidePortraitSlot,
            mainSlot,
            mainAspect,
            sideAspect,
            isPortraitLayout,
            portraitMediaCollapsed,
            mainFullscreen,
            showingLauncherInMain,
        ) {
            buildList {
                val seen = HashSet<String>()
                topSubSlotsList.forEachIndexed { idx, slot ->
                    if (slot != null && seen.add(slot.slotId)) {
                        add(
                            LiveSlotPlacement(
                                slot = slot,
                                role = LiveSlotRole.TOP,
                                zoneKey = topZone(idx),
                                slotAspect = mainAspect,
                                visible = true,
                                topIndex = idx,
                            ),
                        )
                    }
                }
                sidePortraitSlot?.let { slot ->
                    if (seen.add(slot.slotId)) {
                        add(
                            LiveSlotPlacement(
                                slot = slot,
                                role = LiveSlotRole.SIDE,
                                zoneKey = SideZone,
                                slotAspect = sideAspect,
                                visible = !isPortraitLayout || !portraitMediaCollapsed,
                            ),
                        )
                    }
                }
                mainSlot?.let { slot ->
                    if (seen.add(slot.slotId)) {
                        val isMainFullscreenActive = mainFullscreen && !showingLauncherInMain
                        add(
                            LiveSlotPlacement(
                                slot = slot,
                                role = LiveSlotRole.MAIN,
                                zoneKey = if (isMainFullscreenActive) FullscreenZone else MainZone,
                                slotAspect = mainAspect,
                                visible = !showingLauncherInMain,
                                isFullscreen = isMainFullscreenActive,
                            ),
                        )
                    }
                }
            }
        }

        UnifiedLiveSlotsLayer(
            placements = livePlacements,
            bounds = slotBounds,
            isPortraitLayout = isPortraitLayout,
            vdController = vdController,
            onOpenShizukuGuide = onOpenShizukuGuide,
            topSlotCount = topSubSlots.size,
            verticalSubStrip = useVerticalSubStrip,
            instantLayoutSync = false,
            activeDropTarget = activeTopDropTarget,
            onTopDragTargetChange = { activeTopDropTarget = it },
            onTopDragEdgeScroll = { dx -> topStripScrollState.dispatchRawDelta(dx) },
            onTopDropOnTop = { from, to -> reorderOrSwapTopSlots(from, to) },
            onTopDropOnMain = { from -> swapTopSlotWithMain(from) },
            onTopDropOnSide = { from ->
                portraitMediaCollapsed = false
                swapTopSlotWithSide(from)
            },
            onTopTap = { idx -> swapTopSlotWithMain(idx) },
            onTopDismiss = { idx -> dismissTopSlot(idx) },
            onTopHorizontalScrollDelta = if (infiniteWindows && !useVerticalSubStrip) {
                { dx ->
                    topStripFlingJob?.cancel()
                    topStripScrollState.dispatchRawDelta(-dx)
                }
            } else {
                null
            },
            onTopHorizontalScrollEnd = if (infiniteWindows && !useVerticalSubStrip) {
                { velX -> launchTopStripFling(velX) }
            } else {
                null
            },
            onTopVerticalScrollDelta = if (infiniteWindows && useVerticalSubStrip) {
                { dy ->
                    topStripFlingJob?.cancel()
                    topStripScrollState.dispatchRawDelta(-dy)
                }
            } else {
                null
            },
            onTopVerticalScrollEnd = if (infiniteWindows && useVerticalSubStrip) {
                { velY -> launchTopStripFling(velY) }
            } else {
                null
            },
            onMainStash = { stashMainToTopSlot(null) },
            onMainMoveToSide = { moveMainToPortraitSlot() },
            onMainShowLauncher = {
                val targetId = mainSlot?.slotId
                runWithTransitionSnapshots(listOfNotNull(targetId)) {
                    showingLauncherInMain = true
                }
            },
            onMainToggleFullscreen = {
                val targetId = mainSlot?.slotId
                runWithTransitionSnapshots(listOfNotNull(targetId)) {
                    mainFullscreen = !mainFullscreen
                }
            },
            onMainOpenTransfer = { showTransferShelf = !showTransferShelf },
            onMainEjectToNative = {
                mainSlot?.let { ejectSlotToNative(it, fromMain = true) }
            },
            onMainClose = {
                val closingId = mainSlot?.slotId
                mainSlot?.let { vdController.closeSlot(it.slotId) }
                mainSlot = null
                mainFullscreen = false
                showingLauncherInMain = true
                if (closingId != null && lastTouchedSlotId == closingId) {
                    lastTouchedSlotId = sidePortraitSlot?.slotId
                }
            },
            onSideSwapWithMain = {
                val side = sidePortraitSlot
                val sideOrient = side?.slotId?.let { vdController.slotsState.value[it]?.requestedOrientation }
                if (isPortraitLayout &&
                    side != null &&
                    (side.slotId == autoPromotedMediaSlotId || sideOrient == SlotOrientationRequest.LANDSCAPE)
                ) {
                    demoteTopMediaToMainAfterPortrait(side.slotId, initiatedByManualReturn = true)
                } else {
                    swapSidePortraitWithMain()
                }
            },
            onSideEjectToNative = {
                sidePortraitSlot?.let { ejectSlotToNative(it, fromMain = false) }
            },
            onSideToggleCollapse = if (isPortraitLayout) {
                { portraitMediaCollapsed = true }
            } else {
                null
            },
            onMainExpandCollapsedTopMedia = if (isPortraitLayout && portraitMediaCollapsed && sidePortraitSlot != null) {
                {
                    portraitMediaCollapsed = false
                    sidePortraitSlot?.slotId?.let { vdController.ensureSlotHosted(it, refreshSurface = true) }
                }
            } else {
                null
            },
            onSideClose = {
                val closingId = sidePortraitSlot?.slotId
                sidePortraitSlot?.let { vdController.closeSlot(it.slotId) }
                sidePortraitSlot = null
                landscapeSideOpen = false
                if (closingId != null && lastTouchedSlotId == closingId) {
                    lastTouchedSlotId = mainSlot?.takeIf { !showingLauncherInMain }?.slotId
                }
            },
            onSlotInteracted = { touchedId ->
                if (lastTouchedSlotId != touchedId) {
                    lastTouchedSlotId = touchedId
                }
                vdController.focusSlot(touchedId)
            },
            useSurfaceViewEngine = useSurfaceViewEngine,
            transitionSnapshots = transitionSnapshots,
            onConsumeTransitionSnapshot = { slotId -> consumeTransitionSnapshot(slotId) },
            frozenTopThumbs = topSlotFrozenThumbs,
            pinnedLiveTopSlotIds = pinnedLiveTopSlotIds,
            showKeepLivePinButton = autoFreezeTopSlots,
            onToggleTopSlotKeepLive = { slotId -> toggleTopSlotKeepLive(slotId) },
            onTopSlotWakeInteraction = { slotId -> wakeTopSlot(slotId, markActive = true) },
        )

        val isMainFullscreenActive = mainFullscreen && !showingLauncherInMain
        val activeMainBounds = slotBounds.relativeRect(
            if (isMainFullscreenActive) FullscreenZone else MainZone,
        )
        val edgeIndexTopInset = if (!isMainFullscreenActive && !showingLauncherInMain && mainSlot != null) 26.dp else 8.dp

        GlobalEdgeAppIndexOverlay(
            enabled = edgeIndexEnabled,
            side = edgeIndexSide,
            suppressed = showWorkspaceSettings || showPinPickerDialog || showNativeDirectPickerDialog || showTransferShelf,
            hostBounds = activeMainBounds,
            topInset = edgeIndexTopInset,
            apps = orderedApps,
            activePackages = activePackages,
            onActiveChange = { edgeIndexActive = it },
            onLaunchInMain = { app -> openAppInMain(app) },
            onLaunchInSide = { app ->
                mainFullscreen = false
                launchInSidePortrait(app)
            },
            modifier = Modifier.zIndex(20f),
        )

        val bottomNavBackdropPlan = resolveBottomNavBackdropPlan(
            bottomNavAvoidDp = bottomNavAvoidDp.value,
            isPortraitLayout = isPortraitLayout,
            mainHasLiveApp = mainSlot != null && !showingLauncherInMain,
            mainFullscreen = mainFullscreen,
            mainIsGame = mainIsGame,
            portraitMainOnRight = portraitMainOnRight,
            showLandscapeSide = showLandscapeSide,
            sideHasLiveApp = sidePortraitSlot != null,
            landscapeMainOnRight = mainOnRight,
        )
        val mainSampleSlotId = if (bottomNavAvoidDp > 0.dp && !showingLauncherInMain) mainSlot?.slotId else null
        val sideSampleSlotId = if (bottomNavAvoidDp > 0.dp && showLandscapeSide) sidePortraitSlot?.slotId else null
        var mainBottomColorRaw by remember(mainSampleSlotId) { mutableStateOf<Color?>(null) }
        var sideBottomColorRaw by remember(sideSampleSlotId) { mutableStateOf<Color?>(null) }

        LaunchedEffect(mainSampleSlotId, isHostForeground) {
            if (mainSampleSlotId == null || !isHostForeground) return@LaunchedEffect
            while (true) {
                val sample = OneStepSlotSnapshotRegistry.sampleTinyBitmapPixels(mainSampleSlotId, 16)
                val argb = if (sample != null) {
                    computeBottomEdgeMedianColor(sample.first, sample.second, sample.third)
                } else {
                    val bmp = withTimeoutOrNull(80L) {
                        suspendCancellableCoroutine<android.graphics.Bitmap?> { cont ->
                            OneStepSlotSnapshotRegistry.captureBitmapAsync(
                                slotId = mainSampleSlotId,
                                maxLongEdgePx = 24,
                                timeoutMs = 60L,
                            ) { captured ->
                                if (cont.isActive) cont.resume(captured)
                                else runCatching { captured?.recycle() }
                            }
                        }
                    }
                    if (bmp != null) {
                        try {
                            val w = bmp.width
                            val h = bmp.height
                            val px = IntArray(w * h)
                            bmp.getPixels(px, 0, w, 0, 0, w, h)
                            computeBottomEdgeMedianColor(px, w, h)
                        } finally {
                            runCatching { bmp.recycle() }
                        }
                    } else {
                        null
                    }
                }
                if (argb != null) {
                    mainBottomColorRaw = Color(argb)
                }
                delay(350L)
            }
        }

        LaunchedEffect(sideSampleSlotId, isHostForeground) {
            if (sideSampleSlotId == null || !isHostForeground) return@LaunchedEffect
            while (true) {
                val sample = OneStepSlotSnapshotRegistry.sampleTinyBitmapPixels(sideSampleSlotId, 16)
                val argb = if (sample != null) {
                    computeBottomEdgeMedianColor(sample.first, sample.second, sample.third)
                } else {
                    null
                }
                if (argb != null) {
                    sideBottomColorRaw = Color(argb)
                }
                delay(450L)
            }
        }

        val animatedMainBottomColor by animateColorAsState(
            targetValue = mainBottomColorRaw ?: Color.Transparent,
            animationSpec = tween(durationMillis = 160),
            label = "mainBottomNavColor",
        )
        val animatedSideBottomColor by animateColorAsState(
            targetValue = sideBottomColorRaw ?: Color.Transparent,
            animationSpec = tween(durationMillis = 160),
            label = "sideBottomNavColor",
        )

        if (bottomNavAvoidDp > 0.dp) {
            if (bottomNavBackdropPlan.showFullWidthBackdrop && mainFullscreen) {
                if (animatedMainBottomColor.alpha > 0f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(bottomNavAvoidDp)
                            .background(animatedMainBottomColor)
                            .zIndex(18f),
                    )
                }
            } else if (isCompactPhoneLandscape) {
                // 手机横屏三栏（竖轨 + 主舞台 + 可选侧窗）：用同宽 Row 像素级对齐每个窗口底部原底色，竖轨保持透明沉浸
                val mainColor = if (bottomNavBackdropPlan.showMainBackdrop || bottomNavBackdropPlan.showFullWidthBackdrop) {
                    animatedMainBottomColor
                } else {
                    Color.Transparent
                }
                val sideColor = if (bottomNavBackdropPlan.showSideBackdrop || bottomNavBackdropPlan.showFullWidthBackdrop) {
                    animatedSideBottomColor
                } else {
                    Color.Transparent
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(bottomNavAvoidDp)
                        .zIndex(18f),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    if (!mainOnRight) {
                        Box(modifier = Modifier.width(compactLandscapeRailWidth).fillMaxHeight())
                        Box(modifier = Modifier.weight(1f).fillMaxHeight().background(mainColor))
                        if (showLandscapeSide) {
                            Box(modifier = Modifier.width(sidePaneWidth).fillMaxHeight().background(sideColor))
                        }
                    } else {
                        if (showLandscapeSide) {
                            Box(modifier = Modifier.width(sidePaneWidth).fillMaxHeight().background(sideColor))
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxHeight().background(mainColor))
                        Box(modifier = Modifier.width(compactLandscapeRailWidth).fillMaxHeight())
                    }
                }
            } else if (bottomNavBackdropPlan.showFullWidthBackdrop) {
                if (animatedMainBottomColor.alpha > 0f) {
                    Box(
                        modifier = Modifier
                            .align(if (mainOnRight) Alignment.BottomEnd else Alignment.BottomStart)
                            .width(mainColumnWidth)
                            .height(bottomNavAvoidDp)
                            .background(animatedMainBottomColor)
                            .zIndex(18f),
                    )
                }
                if (animatedSideBottomColor.alpha > 0f) {
                    Box(
                        modifier = Modifier
                            .align(if (mainOnRight) Alignment.BottomStart else Alignment.BottomEnd)
                            .width(sidePaneWidth)
                            .height(bottomNavAvoidDp)
                            .background(animatedSideBottomColor)
                            .zIndex(18f),
                    )
                }
            } else {
                if (bottomNavBackdropPlan.showMainBackdrop && animatedMainBottomColor.alpha > 0f) {
                    Box(
                        modifier = Modifier
                            .align(if (bottomNavBackdropPlan.mainAlignEnd) Alignment.BottomEnd else Alignment.BottomStart)
                            .width(if (isPortraitLayout) portraitMainStageWidth else mainColumnWidth)
                            .height(bottomNavAvoidDp)
                            .background(animatedMainBottomColor)
                            .zIndex(18f),
                    )
                }
                if (bottomNavBackdropPlan.showSideBackdrop && animatedSideBottomColor.alpha > 0f) {
                    Box(
                        modifier = Modifier
                            .align(if (bottomNavBackdropPlan.sideAlignEnd) Alignment.BottomEnd else Alignment.BottomStart)
                            .width(sidePaneWidth)
                            .height(bottomNavAvoidDp)
                            .background(animatedSideBottomColor)
                            .zIndex(18f),
                    )
                }
            }
        }

        val optionsUiState = WorkspaceOptionsUiState(
            infiniteWindows = infiniteWindows,
            maxLiveSlots = maxLiveSlots,
            swapInPlace = swapInPlace,
            autoPromoteLandscape = autoPromoteLandscape,
            edgeIndexEnabled = edgeIndexEnabled,
            edgeIndexSide = edgeIndexSide,
            cornerTriggerEnabled = cornerTriggerEnabled,
            cornerTriggerPosition = cornerTriggerPosition,
            cornerTriggerCaptureApp = cornerTriggerCaptureApp,
            cornerTriggerPauseLandscape = cornerTriggerPauseLandscape,
            wallpaperBackground = wallpaperBackground,
            gestureBarAvoidance = gestureBarAvoidance,
            autoHideThreeButtonNav = autoHideThreeButtonNav,
            keepStatusBar = keepStatusBar,
            useSurfaceViewEngine = useSurfaceViewEngine,
            forceHighRefreshRate = forceHighRefreshRate,
            autoFreezeTopSlots = autoFreezeTopSlots,
            nativeDirectAppCount = nativeDirectPackages.size,
            shizukuStatus = shizukuStatus,
            diagnosticLogEnabled = diagnosticLogEnabled,
            diagnosticSnapshotCount = diagnosticSnapshotCount,
            diagnosticBusy = isExportingLogs || isCapturingSnapshot,
        )
        val optionsCallbacks = WorkspaceOptionsCallbacks(
            onInfiniteWindowsChange = { enabled ->
                infiniteWindows = ShellSettings.setOneStepInfiniteWindows(context, enabled)
                ensureFourBaseSlots()
            },
            onMaxLiveSlotsChange = { limit ->
                maxLiveSlots = ShellSettings.setOneStepMaxLiveSlots(context, limit)
                vdController.setMaxLiveSlots(maxLiveSlots)
                onMessage?.invoke(
                    if (maxLiveSlots <= 0) "已设为不限制小窗保活（闲置仅冻结断流，不主动挂起）"
                    else "小窗同时保活上限已设为 $maxLiveSlots 个",
                )
            },
            onSwapInPlaceChange = { inPlace ->
                swapInPlace = ShellSettings.setOneStepSwapInPlace(context, inPlace)
            },
            onAutoPromoteLandscapeChange = { enabled ->
                autoPromoteLandscape = ShellSettings.setOneStepAutoPromoteLandscape(context, enabled)
            },
            onEdgeIndexEnabledChange = { enabled ->
                edgeIndexEnabled = ShellSettings.setOneStepEdgeIndexEnabled(context, enabled)
            },
            onEdgeIndexSideChange = { side ->
                edgeIndexSide = ShellSettings.setOneStepEdgeIndexSide(context, side)
            },
            onCornerTriggerEnabledChange = { enabled ->
                if (!enabled) {
                    cornerTriggerEnabled = ShellSettings.setOneStepCornerTriggerEnabled(context, false)
                    CornerQuickTriggerService.sync(context)
                } else {
                    diagScope.launch {
                        var granted = Settings.canDrawOverlays(context)
                        if (!granted && shizukuStatus == ShizukuStatus.READY) {
                            vdController.execShellBounded("/system/bin/appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
                            granted = Settings.canDrawOverlays(context)
                        }
                        if (granted) {
                            cornerTriggerEnabled = ShellSettings.setOneStepCornerTriggerEnabled(context, true)
                            CornerQuickTriggerService.sync(context)
                            onMessage?.invoke("已开启角落斜滑快捷触发")
                        } else {
                            cornerTriggerEnabled = ShellSettings.setOneStepCornerTriggerEnabled(context, true)
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        "package:${context.packageName}".toUri(),
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                            onMessage?.invoke("请先授予「显示在其他应用上层」权限后返回")
                        }
                    }
                }
            },
            onCornerTriggerPositionChange = { pos ->
                cornerTriggerPosition = ShellSettings.setOneStepCornerTriggerPosition(context, pos)
                CornerQuickTriggerService.sync(context)
            },
            onCornerTriggerCaptureAppChange = { enabled ->
                cornerTriggerCaptureApp = ShellSettings.setOneStepCornerTriggerCaptureApp(context, enabled)
            },
            onCornerTriggerPauseLandscapeChange = { enabled ->
                cornerTriggerPauseLandscape = ShellSettings.setOneStepCornerTriggerPauseLandscape(context, enabled)
                CornerQuickTriggerService.sync(context)
            },
            onWallpaperBackgroundChange = { enabled ->
                wallpaperBackground = ShellSettings.setOneStepWallpaperBackground(context, enabled)
                onWallpaperBackgroundChanged(enabled)
            },
            onGestureBarAvoidanceChange = { enabled ->
                gestureBarAvoidance = ShellSettings.setOneStepGestureBarAvoidance(context, enabled)
                onMessage?.invoke(if (enabled) "已开启底部小白条避让" else "已关闭底部小白条避让")
            },
            onAutoHideThreeButtonNavChange = { enabled ->
                autoHideThreeButtonNav = ShellSettings.setOneStepAutoHideThreeButtonNav(context, enabled)
                onSystemBarsConfigChanged()
                onMessage?.invoke(if (enabled) "三大金刚键将自动沉浸收起" else "已关闭三大金刚键自动收起")
            },
            onKeepStatusBarChange = { enabled ->
                keepStatusBar = ShellSettings.setOneStepKeepStatusBar(context, enabled)
                onSystemBarsConfigChanged()
                onMessage?.invoke(if (enabled) "已开启状态栏常驻显示" else "已关闭状态栏常驻（全屏沉浸）")
            },
            onUseSurfaceViewEngineChange = { enabled ->
                useSurfaceViewEngine = ShellSettings.setOneStepSurfaceViewEngine(context, enabled)
                onMessage?.invoke(
                    if (enabled) "已切换为 SurfaceView 硬件直出引擎（流畅优先）"
                    else "已切换为 TextureView 引擎（兼容优先）",
                )
            },
            onForceHighRefreshRateChange = { enabled ->
                forceHighRefreshRate = ShellSettings.setOneStepForceHighRefreshRate(context, enabled)
                onMessage?.invoke(
                    if (enabled) "已开启工作区内锁高刷（退后台自动还原）"
                    else "已关闭锁高刷并还原系统刷新率",
                )
            },
            onAutoFreezeTopSlotsChange = { enabled ->
                autoFreezeTopSlots = ShellSettings.setOneStepAutoFreezeTopSlots(context, enabled)
                if (!enabled) {
                    unfreezeAllTopSlots()
                    onMessage?.invoke("已关闭顶部闲置自动冻结，所有副窗保持实时刷新")
                } else {
                    val now = SystemClock.uptimeMillis()
                    topSubSlots.forEach { slot ->
                        if (slot != null) topSlotLastActiveUptimeMs[slot.slotId] = now
                    }
                    onMessage?.invoke("已开启顶部闲置自动冻结（10秒无交互省电冻结）")
                }
            },
            onRequestShizuku = {
                if (shizukuStatus == ShizukuStatus.NOT_AUTHORIZED) {
                    vdController.requestShizukuPermission()
                } else {
                    onOpenShizukuGuide()
                }
            },
            onFlipLayout = {
                if (isPortraitMode) {
                    portraitMainOnRight = ShellSettings.setOneStepPortraitMainOnRight(context, !portraitMainOnRight)
                } else {
                    mainOnRight = ShellSettings.setOneStepMainOnRight(context, !mainOnRight)
                }
            },
            onCustomizePinnedApps = {
                showWorkspaceSettings = false
                showPinPickerDialog = true
            },
            onCustomizeNativeDirectApps = {
                showWorkspaceSettings = false
                showNativeDirectPickerDialog = true
            },
            onClearAllSlots = {
                vdController.closeAllSlots()
                mainSlot = null
                mainFullscreen = false
                sidePortraitSlot = null
                topSubSlots.clear()
                repeat(FIXED_TOP_SLOT_COUNT) { topSubSlots.add(null) }
                topSlotFrozenThumbs.clear()
                topSlotLastActiveUptimeMs.clear()
                pinnedLiveTopSlotIds = emptySet()
                transitionSnapshots.clear()
                showingLauncherInMain = true
                showWorkspaceSettings = false
            },
            onDiagnosticLogEnabledChange = { enabled ->
                diagnosticLogEnabled = vdController.setDiagnosticLoggingEnabled(enabled)
                onMessage?.invoke(
                    if (enabled) "诊断日志已开启，可点顶部「抓拍」或连按3次音量下键留存现场"
                    else "诊断日志已关闭",
                )
            },
            onExportAndShareLogs = {
                exportDiagnosticZipAsync { zip ->
                    val uri = runCatching {
                        FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            zip,
                        )
                    }.getOrNull()
                    if (uri == null) {
                        onMessage?.invoke("无法生成诊断分享链接")
                        return@exportDiagnosticZipAsync
                    }
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "One Step 诊断日志 (${zip.name})")
                        clipData = ClipData.newRawUri("One Step 诊断日志", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(shareIntent, "分享诊断日志"))
                    }.onFailure {
                        onMessage?.invoke("未找到可分享的应用")
                    }
                }
            },
            onSaveLogsToDevice = {
                exportDiagnosticZipAsync { zip ->
                    pendingSafZipFile = zip
                    safExportLauncher.launch(zip.name)
                }
            },
            onCopyDiagnosticSummary = {
                if (!isExportingLogs) {
                    isExportingLogs = true
                    diagScope.launch {
                        val text = try {
                            runCatching {
                                DiagnosticCollector.buildSummaryText(
                                    context = context,
                                    uiContext = buildDiagnosticUiContext(),
                                    vdController = vdController,
                                )
                            }.getOrNull()
                        } finally {
                            isExportingLogs = false
                        }
                        if (!text.isNullOrBlank()) {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("One Step 诊断摘要", text))
                            onMessage?.invoke("诊断摘要已复制到剪贴板")
                        } else {
                            onMessage?.invoke("生成诊断摘要失败")
                        }
                    }
                }
            },
            onClearDiagnosticLogs = {
                diagScope.launch {
                    withContext(Dispatchers.IO) { HostLog.clearAll(context) }
                    diagnosticSnapshotCount = 0
                    onMessage?.invoke("已清空诊断日志与现场快照")
                }
            },
            onDismiss = { showWorkspaceSettings = false },
        )

        AnimatedVisibility(
            visible = showWorkspaceSettings,
            enter = DeskMotion.expandFadeEnter(),
            exit = DeskMotion.collapseFadeExit(),
            label = "workspaceSettingsSheet",
            modifier = Modifier.zIndex(30f),
        ) {
            OneStepWorkspaceOptionsSheet(
                state = optionsUiState,
                callbacks = optionsCallbacks,
            )
        }

        if (diagnosticLogEnabled && !showWorkspaceSettings && !showPinPickerDialog && !showNativeDirectPickerDialog) {
            val maxDragXPx = with(density) { (totalWidth * 0.42f).toPx() }
            val maxDragYPx = with(density) { (totalHeight - 80.dp).coerceAtLeast(120.dp).toPx() }
            DiagnosticQuickCapturePill(
                snapshotCount = diagnosticSnapshotCount,
                capturing = isCapturingSnapshot,
                badgeText = quickCaptureBadge,
                maxDragXPx = maxDragXPx,
                maxDragYPx = maxDragYPx,
                onCapture = { triggerQuickSnapshot("pill_tap", showToast = false) },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .displayCutoutPadding()
                    .padding(top = 52.dp, end = 10.dp)
                    .zIndex(25f),
            )
        }

        if (showPinPickerDialog) {
            Box(modifier = Modifier.fillMaxSize().zIndex(35f)) {
                OneStepPinAppsDialog(
                    allApps = rawApps,
                    initialPinned = pinnedPackages,
                    onSave = { updated ->
                        pinnedPackages = ShellSettings.setOneStepPinnedApps(context, updated)
                        showPinPickerDialog = false
                        onMessage?.invoke("已固定 ${updated.size} 个常用应用")
                    },
                    onDismiss = { showPinPickerDialog = false },
                )
            }
        }

        if (showNativeDirectPickerDialog) {
            Box(modifier = Modifier.fillMaxSize().zIndex(35f)) {
                OneStepPinAppsDialog(
                    allApps = rawApps,
                    initialPinned = nativeDirectPackages,
                    titlePrefix = "原生屏直出名单",
                    subtitle = "名单内应用从主页或搜索栏打开时将直接走物理主屏（Display 0），避免支付/银行/生物识别或相机异常。",
                    usePackageNameKey = true,
                    onSave = { updated ->
                        nativeDirectPackages = ShellSettings.setOneStepNativeDirectApps(context, updated)
                        showNativeDirectPickerDialog = false
                        onMessage?.invoke("已更新原生屏直出名单（共 ${updated.size} 项）")
                    },
                    onDismiss = { showNativeDirectPickerDialog = false },
                )
            }
        }

        val activeTransferTargets = remember(showingLauncherInMain, mainSlot, sidePortraitSlot, topSubSlotsList) {
            buildList {
                if (!showingLauncherInMain) mainSlot?.let(::add)
                sidePortraitSlot?.let(::add)
                topSubSlotsList.forEach { it?.let(::add) }
            }
        }
        val quickDropApps = remember(orderedApps, pinnedPackages) {
            orderedApps.take(10)
        }
        val activeDropTarget = draggingTransferTarget
        if (draggingTransferItem != null && activeDropTarget != null) {
            val highlightRect = when (activeDropTarget) {
                is TransferDropTarget.QuickApp -> null
                is TransferDropTarget.MainSlot -> slotBounds.relativeRect(if (mainFullscreen) FullscreenZone else MainZone)
                is TransferDropTarget.SideSlot -> slotBounds.relativeRect(SideZone)
                is TransferDropTarget.TopSlot -> slotBounds.relativeRect(topZone(activeDropTarget.index))
            }
            if (highlightRect != null) {
                val hlWidthDp = with(density) { highlightRect.width.toDp() }
                val hlHeightDp = with(density) { highlightRect.height.toDp() }
                Box(
                    modifier = Modifier
                        .zIndex(27f)
                        .offset { IntOffset(highlightRect.left.roundToInt(), highlightRect.top.roundToInt()) }
                        .size(hlWidthDp, hlHeightDp)
                        .border(2.5.dp, Color(0xFF60A5FA), RoundedCornerShape(8.dp))
                        .background(Color(0xFF3B82F6).copy(alpha = 0.14f)),
                )
            }
        }

        if (draggingTransferItem != null && quickDropApps.isNotEmpty()) {
            OneStepQuickDropAppBar(
                quickApps = quickDropApps,
                hoveredAppKey = (activeDropTarget as? TransferDropTarget.QuickApp)?.app?.uniqueUiKey,
                onAppBoundsChanged = { key, rect -> quickDropAppRects[key] = rect },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .displayCutoutPadding()
                    .padding(top = 8.dp, start = 10.dp, end = 10.dp)
                    .zIndex(38f),
            )
        }

        AnimatedVisibility(
            visible = showTransferShelf && !showWorkspaceSettings && !showPinPickerDialog,
            enter = DeskMotion.expandFadeEnter(),
            exit = DeskMotion.collapseFadeExit(),
            label = "transferShelfOverlay",
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .zIndex(26f),
        ) {
            val captureSourceSlot = if (!showingLauncherInMain && mainSlot != null) mainSlot else sidePortraitSlot
            OneStepTransferOverlay(
                activeTab = transferTab,
                onSelectTab = { transferTab = it },
                recentImages = recentImages,
                recentFiles = recentFiles,
                clipboardItems = clipboardHistoryItems,
                sharedItems = transferItems,
                hasMediaPermission = hasMediaPermission,
                canCaptureCurrentScreen = captureSourceSlot != null,
                activeTargets = activeTransferTargets,
                onRequestMediaPermission = {
                    diagScope.launch {
                        if (shizukuStatus == ShizukuStatus.READY) {
                            val permCmd = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                "/system/bin/pm grant ${context.packageName} ${Manifest.permission.READ_MEDIA_IMAGES}"
                            } else {
                                "/system/bin/pm grant ${context.packageName} ${Manifest.permission.READ_EXTERNAL_STORAGE}"
                            }
                            vdController.execShellBounded(permCmd)
                            hasMediaPermission = OneStepTransferRepository.hasMediaReadPermission(context)
                        }
                        if (!hasMediaPermission) {
                            val perms = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                            } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
                            } else {
                                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                            }
                            requestMediaPermissionLauncher.launch(perms)
                        }
                    }
                },
                onCaptureCurrentScreen = {
                    val src = captureSourceSlot ?: return@OneStepTransferOverlay
                    OneStepSlotSnapshotRegistry.captureBitmapAsync(src.slotId) { bmp ->
                        if (bmp == null) {
                            onMessage?.invoke("当前窗口暂无可抓取画面")
                        } else {
                            diagScope.launch {
                                val item = OneStepTransferRepository.importBitmapSnapshot(context, bmp, src.app.label)
                                if (item != null) {
                                    transferTab = TransferShelfTab.SHARED
                                    onMessage?.invoke("已抓取「${src.app.label}」画面，按住卡片可拖给任意窗口")
                                }
                            }
                        }
                    }
                },
                onPickImages = { pickImagesLauncher.launch("image/*") },
                onPickFiles = { pickFilesLauncher.launch(arrayOf("*/*")) },
                onRefreshClipboard = {
                    diagScope.launch {
                        val imported = OneStepTransferRepository.captureClipboardIfChangedAsync(context)
                        onMessage?.invoke(
                            if (imported != null) "已读取剪贴板「${imported.title}」" else "剪贴板为空",
                        )
                    }
                },
                onRemoveItem = { id -> OneStepTransferRepository.remove(context, id) },
                onClearAll = { OneStepTransferRepository.clearAll(context) },
                onClose = { showTransferShelf = false },
                onQuickDeliver = { item, slot, pasteDirectly ->
                    diagScope.launch {
                        val (_, msg) = deliverTransferItemToSlot(
                            context = context,
                            item = item,
                            targetApp = slot.app,
                            targetSlotId = slot.slotId,
                            vdController = vdController,
                            pasteTextDirectly = pasteDirectly,
                        )
                        onMessage?.invoke(msg)
                    }
                },
                onDragStart = { item, pos ->
                    draggingTransferItem = item
                    transferDragPosHolder.position = pos
                    draggingTransferTarget = null
                },
                onDragMove = { pos ->
                    transferDragPosHolder.position = pos
                    val mainRect = if (!showingLauncherInMain) {
                        slotBounds.relativeRect(if (mainFullscreen) FullscreenZone else MainZone)
                    } else {
                        null
                    }
                    val sideRect = slotBounds.relativeRect(SideZone)
                    val topRects = buildMap {
                        for (i in topSubSlots.indices) {
                            slotBounds.relativeRect(topZone(i))?.let { put(i, it) }
                        }
                    }
                    draggingTransferTarget = resolveTransferDropTarget(
                        dropPoint = pos,
                        mainSlot = if (!showingLauncherInMain) mainSlot else null,
                        mainRect = mainRect,
                        sideSlot = sidePortraitSlot,
                        sideRect = sideRect,
                        topSlots = topSubSlots,
                        topRects = topRects,
                        quickApps = quickDropApps,
                        quickAppRects = quickDropAppRects,
                    )
                },
                onDragEnd = { item, pos ->
                    val dropTarget = draggingTransferTarget
                    draggingTransferItem = null
                    draggingTransferTarget = null
                    if (pos.x >= 0f && pos.y >= 0f && dropTarget != null) {
                        diagScope.launch {
                            var targetSlotId = dropTarget.targetSlotId
                            if (dropTarget is TransferDropTarget.QuickApp) {
                                val existingSlot = activeTransferTargets.firstOrNull {
                                    it.app.appKey == dropTarget.app.appKey
                                }
                                if (existingSlot != null) {
                                    targetSlotId = existingSlot.slotId
                                } else {
                                    openAppInMain(dropTarget.app)
                                    val readySlotId = withTimeoutOrNull(2_200L) {
                                        vdController.slotsState.first { snapshots ->
                                            val sId = mainSlot?.takeIf { it.app.appKey == dropTarget.app.appKey }?.slotId
                                            val st = sId?.let { snapshots[it]?.state }
                                            val dId = when (st) {
                                                is HostState.Running -> st.displayId
                                                is HostState.Starting -> st.displayId
                                                else -> null
                                            }
                                            sId != null && dId != null && dId > 0
                                        }
                                        mainSlot?.takeIf { it.app.appKey == dropTarget.app.appKey }?.slotId
                                    }
                                    if (readySlotId != null) {
                                        targetSlotId = readySlotId
                                        delay(260L)
                                    }
                                }
                            }
                            val (_, msg) = deliverTransferItemToSlot(
                                context = context,
                                item = item,
                                targetApp = dropTarget.targetApp,
                                targetSlotId = targetSlotId,
                                vdController = vdController,
                                pasteTextDirectly = item.kind == TransferItemKind.TEXT && dropTarget !is TransferDropTarget.QuickApp,
                            )
                            onMessage?.invoke(msg)
                        }
                    }
                },
            )
        }

        val activeDragItem = draggingTransferItem
        if (activeDragItem != null) {
            Box(modifier = Modifier.fillMaxSize().zIndex(40f)) {
                TransferDragGhost(
                    item = activeDragItem,
                    positionProvider = { transferDragPosHolder.position },
                    targetLabel = draggingTransferTarget?.targetApp?.label,
                )
            }
        }
    }
}

@Composable
private fun LandscapeMainWorkspaceColumn(
    topRowHeight: androidx.compose.ui.unit.Dp,
    gap: androidx.compose.ui.unit.Dp,
    topSubSlots: List<WorkspaceSlotItem?>,
    infiniteWindows: Boolean,
    mainSlot: WorkspaceSlotItem?,
    showingLauncher: Boolean,
    hasOverlay: Boolean,
    filteredApps: List<InstalledLauncherApp>,
    pinnedPackages: List<String>,
    activePackages: Set<String>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    shizukuStatus: ShizukuStatus,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onAppClick: (InstalledLauncherApp) -> Unit,
    onAppLongClick: () -> Unit,
    onResumeMainApp: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTransfer: () -> Unit,
    transferItemCount: Int,
    hideBuiltInAlphabetRail: Boolean,
    onStashFromMain: (Int?) -> Unit,
    slotBounds: WorkspaceSlotBounds,
    topStripScrollState: androidx.compose.foundation.ScrollState,
    highlightedDropIndex: Int?,
    onOpenLandscapeSide: (() -> Unit)? = null,
    bottomNavAvoidDp: androidx.compose.ui.unit.Dp = 0.dp,
    launcherBottomPadding: androidx.compose.ui.unit.Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        OneStepTopSubTaskStrip(
            height = topRowHeight,
            gap = gap,
            slots = topSubSlots,
            infiniteWindows = infiniteWindows,
            mainHasLiveApp = mainSlot != null && !showingLauncher,
            onStashFromMain = onStashFromMain,
            transitionBounds = slotBounds,
            scrollState = topStripScrollState,
            highlightedDropIndex = highlightedDropIndex,
        )
        OneStepMainStage(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            mainSlot = mainSlot,
            isPortraitLayout = false,
            showingLauncher = showingLauncher,
            hasOverlay = hasOverlay,
            apps = filteredApps,
            pinnedPackages = pinnedPackages,
            activePackages = activePackages,
            searchQuery = searchQuery,
            onSearchQueryChange = onSearchQueryChange,
            shizukuStatus = shizukuStatus,
            vdController = vdController,
            onOpenShizukuGuide = onOpenShizukuGuide,
            onAppClick = onAppClick,
            onAppLongClick = onAppLongClick,
            onResumeMainApp = onResumeMainApp,
            onOpenSettings = onOpenSettings,
            onOpenTransfer = onOpenTransfer,
            transferItemCount = transferItemCount,
            hideBuiltInAlphabetRail = hideBuiltInAlphabetRail,
            transitionBounds = slotBounds,
            onOpenLandscapeSide = onOpenLandscapeSide,
            bottomNavAvoidDp = bottomNavAvoidDp,
            launcherBottomPadding = launcherBottomPadding,
        )
    }
}

@Composable
private fun DiagnosticQuickCapturePill(
    snapshotCount: Int,
    capturing: Boolean,
    badgeText: String?,
    maxDragXPx: Float,
    maxDragYPx: Float,
    onCapture: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    val clampedX = offsetX.coerceIn(-maxDragXPx, maxDragXPx)
    val clampedY = offsetY.coerceIn(0f, maxDragYPx)
    val label = when {
        capturing -> "抓拍中…"
        badgeText != null -> badgeText
        snapshotCount > 0 -> "抓拍($snapshotCount)"
        else -> "抓拍"
    }
    Row(
        modifier = modifier
            .offset { IntOffset(clampedX.roundToInt(), clampedY.roundToInt()) }
            .pointerInput(maxDragXPx, maxDragYPx) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    offsetX = (offsetX + dragAmount.x).coerceIn(-maxDragXPx, maxDragXPx)
                    offsetY = (offsetY + dragAmount.y).coerceIn(0f, maxDragYPx)
                }
            }
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xB80F172A))
            .border(0.8.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(999.dp))
            .clickable(enabled = !capturing, role = Role.Button, onClick = onCapture)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (capturing) Color(0xFFFBBF24) else Color(0xFFEF4444)),
        )
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.92f),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
