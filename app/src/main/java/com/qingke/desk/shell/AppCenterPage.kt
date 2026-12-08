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
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.core.data.adjustPortraitMainRatio
import com.qingke.desk.core.ui.DeskMotion
import com.qingke.desk.hosting.DiagnosticCollector
import com.qingke.desk.hosting.DiagnosticUiContext
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.SlotOrientationRequest
import com.qingke.desk.hosting.SlotViewportSpec
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.computeAdaptiveViewportSpec
import com.qingke.desk.hosting.computeFullscreenMatchedViewportSpec
import com.qingke.desk.hosting.computeMatchedLandscapeMediaSpec
import com.qingke.desk.hosting.ui.OneStepSlotSnapshotRegistry
import com.qingke.desk.onestep.BuildConfig
import com.qingke.desk.onestep.CornerQuickTriggerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

private val slotIdGenerator = AtomicInteger(1)

/**
 * One Step 一步 · 前台多任务工作区（自适应横屏平板 + 竖屏手机）。
 */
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
    incomingTransferEvent: StateFlow<Int> = MutableStateFlow(0),
    incomingCaptureApp: StateFlow<Pair<String, String>?> = MutableStateFlow(null),
    onConsumeCaptureApp: () -> Unit = {},
) {
    val context = LocalContext.current
    val appContext = context.applicationContext

    // ---- 应用列表与固定排序 ----
    var rawApps by remember { mutableStateOf<List<InstalledLauncherApp>>(emptyList()) }
    var appRefreshNonce by remember { mutableIntStateOf(0) }
    var pinnedPackages by remember { mutableStateOf(ShellSettings.oneStepPinnedApps(context)) }
    var searchQuery by remember { mutableStateOf("") }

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
    var swapInPlace by remember { mutableStateOf(ShellSettings.oneStepSwapInPlace(context)) }
    var autoPromoteLandscape by remember { mutableStateOf(ShellSettings.oneStepAutoPromoteLandscape(context)) }
    var edgeIndexEnabled by remember { mutableStateOf(ShellSettings.oneStepEdgeIndexEnabled(context)) }
    var edgeIndexSide by remember { mutableStateOf(ShellSettings.oneStepEdgeIndexSide(context)) }
    var edgeIndexActive by remember { mutableStateOf(false) }
    var cornerTriggerEnabled by remember { mutableStateOf(ShellSettings.oneStepCornerTriggerEnabled(context)) }
    var cornerTriggerPosition by remember { mutableStateOf(ShellSettings.oneStepCornerTriggerPosition(context)) }
    var cornerTriggerCaptureApp by remember { mutableStateOf(ShellSettings.oneStepCornerTriggerCaptureApp(context)) }
    var cornerTriggerPauseLandscape by remember { mutableStateOf(ShellSettings.oneStepCornerTriggerPauseLandscape(context)) }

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
    val slotsSnapshots by vdController.slotsState.collectAsStateWithLifecycle()
    val landscapeSideRatio = ShellSettings.DEFAULT_LANDSCAPE_SIDE_RATIO
    var portraitMainRatio by remember { mutableFloatStateOf(ShellSettings.oneStepPortraitMainRatio(context)) }
    var activeTopDropTarget by remember { mutableStateOf<TopDragDropTarget?>(null) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }

    // ---- 路线 1：宿主悬浮输入条状态 ----
    var inputBarTarget by remember { mutableStateOf<WorkspaceSlotItem?>(null) }
    var inputBarText by remember { mutableStateOf("") }
    var inputBarKeepOpen by remember { mutableStateOf(false) }
    var inputBarFocusTrigger by remember { mutableIntStateOf(0) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    // ---- 一步中转匣与跨窗拖拽状态 ----
    var showTransferShelf by remember { mutableStateOf(false) }
    var transferTab by remember { mutableStateOf(TransferShelfTab.RECENT_IMAGES) }
    val transferItems by OneStepTransferRepository.items.collectAsStateWithLifecycle()
    val clipboardHistoryItems by OneStepTransferRepository.clipboardItems.collectAsStateWithLifecycle()
    val externalShareNonce by OneStepTransferRepository.externalShareEvent.collectAsStateWithLifecycle()
    var recentImages by remember { mutableStateOf<List<TransferShelfItem>>(emptyList()) }
    var recentFiles by remember { mutableStateOf<List<TransferShelfItem>>(emptyList()) }
    var hasMediaPermission by remember { mutableStateOf(OneStepTransferRepository.hasMediaReadPermission(context)) }
    val quickDropAppRects = remember { mutableStateMapOf<String, androidx.compose.ui.geometry.Rect>() }
    var draggingTransferItem by remember { mutableStateOf<TransferShelfItem?>(null) }
    var draggingTransferPos by remember { mutableStateOf(Offset.Zero) }
    var draggingTransferTarget by remember { mutableStateOf<TransferDropTarget?>(null) }
    val incomingTransferNonce by incomingTransferEvent.collectAsStateWithLifecycle()
    val pendingCaptureApp by incomingCaptureApp.collectAsStateWithLifecycle()

    val mediaSuggestedApps = remember(orderedApps) {
        val mediaPkgs = setOf(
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
        orderedApps.sortedBy { if (it.packageName in mediaPkgs) 0 else 1 }.take(8)
    }

    LaunchedEffect(isPortraitMode, autoPromoteLandscape) {
        vdController.setOrientationMonitorEnabled(isPortraitMode && autoPromoteLandscape)
    }
    DisposableEffect(vdController) {
        onDispose { vdController.setOrientationMonitorEnabled(false) }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var wasInBackground = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> wasInBackground = true
                Lifecycle.Event.ON_START -> {
                    if (wasInBackground) {
                        wasInBackground = false
                        portraitMediaCollapsed = true
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(mainSlot, sidePortraitSlot, showingLauncherInMain, portraitMediaCollapsed, isPortraitMode) {
        val resolved = resolveActiveInputTarget(
            currentTarget = inputBarTarget,
            mainSlot = mainSlot,
            showingLauncherInMain = showingLauncherInMain,
            sideSlot = sidePortraitSlot,
        )
        inputBarTarget = if (isPortraitMode && portraitMediaCollapsed && resolved?.slotId == sidePortraitSlot?.slotId) {
            null
        } else {
            resolved
        }
    }

    // ---- 诊断日志、无抢焦抓拍与导出状态 ----
    val diagScope = rememberCoroutineScope()
    var diagnosticLogEnabled by remember { mutableStateOf(HostLog.isFileLoggingEnabled) }
    var diagnosticSnapshotCount by remember { mutableIntStateOf(HostLog.snapshotFiles(context).size) }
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

    LaunchedEffect(incomingTransferNonce, externalShareNonce) {
        if (incomingTransferNonce > 0 || externalShareNonce > 0) {
            transferTab = TransferShelfTab.SHARED
            showTransferShelf = true
        }
    }

    LaunchedEffect(showTransferShelf, transferTab, hasMediaPermission) {
        if (!showTransferShelf) return@LaunchedEffect
        OneStepTransferRepository.captureClipboardIfChanged(context)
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
        hasOverlay = showWorkspaceSettings || showPinPickerDialog || edgeIndexActive || inputBarTarget != null,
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
            val res = runCatching {
                DiagnosticCollector.captureAndSaveSnapshot(
                    context = context,
                    trigger = trigger,
                    uiContext = buildDiagnosticUiContext(),
                    vdController = vdController,
                )
            }.getOrNull()
            isCapturingSnapshot = false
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

    DisposableEffect(Unit) {
        registerVolumeSnapshotTrigger { triggerQuickSnapshot("volume_down_x3", showToast = true) }
        onDispose { registerVolumeSnapshotTrigger(null) }
    }

    val slotBounds = remember { WorkspaceSlotBounds() }
    val topStripScrollState = rememberScrollState()
    var topStripFlingJob by remember { mutableStateOf<Job?>(null) }
    slotBounds.topStripScrollState = topStripScrollState
    LaunchedEffect(infiniteWindows, topSubSlots.size) {
        if (infiniteWindows && topSubSlots.size > FIXED_TOP_SLOT_COUNT) {
            delay(60L)
            topStripScrollState.animateScrollTo(topStripScrollState.maxValue)
        }
    }

    // ---- 系统返回手势接管 ----
    BackHandler(enabled = true) {
        val activeMain = mainSlot
        val activeSide = sidePortraitSlot
        when {
            inputBarTarget != null -> {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
                inputBarTarget = null
            }
            showPinPickerDialog -> showPinPickerDialog = false
            showWorkspaceSettings -> showWorkspaceSettings = false
            !showingLauncherInMain && activeMain != null -> {
                vdController.injectSlotBackOrDetectExit(activeMain.slotId) {
                    if (mainSlot?.slotId == activeMain.slotId) {
                        vdController.closeSlot(activeMain.slotId)
                        mainSlot = null
                        showingLauncherInMain = true
                        lastBackPressMs = 0L
                    }
                }
            }
            activeSide != null -> {
                vdController.injectSlotBackOrDetectExit(activeSide.slotId) {
                    if (sidePortraitSlot?.slotId == activeSide.slotId) {
                        vdController.closeSlot(activeSide.slotId)
                        sidePortraitSlot = null
                        lastBackPressMs = 0L
                    }
                }
            }
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs <= 2000L) {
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
        val currentMain = mainSlot
        if (currentMain == null || showingLauncherInMain) {
            showingLauncherInMain = true
            onMessage?.invoke("请先在主区域点击打开一个应用，再点「＋」收纳进副窗")
            return
        }
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        vdController.setSlotAspect(currentMain.slotId, mainAspect)
        val idx = targetIndex ?: topSubSlots.indexOfFirst { it == null }
        if (idx in topSubSlots.indices && topSubSlots[idx] == null) {
            topSubSlots[idx] = currentMain
        } else if (infiniteWindows) {
            topSubSlots.add(currentMain)
        } else {
            onMessage?.invoke("副窗格已满，可在工作区设置中开启「无限小窗」")
            return
        }
        mainSlot = null
        showingLauncherInMain = true
        compactTopSubSlots()
    }

    fun swapTopSlotWithMain(index: Int) {
        if (index !in topSubSlots.indices) return
        val picked = topSubSlots[index] ?: return
        val previousMain = mainSlot
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE

        vdController.setSlotAspect(picked.slotId, mainAspect)
        vdController.wakeSlot(picked.slotId)
        vdController.touchSlot(picked.slotId)

        if (previousMain != null) {
            vdController.setSlotAspect(previousMain.slotId, mainAspect)
            topSubSlots[index] = previousMain
        } else {
            topSubSlots[index] = null
        }
        mainSlot = picked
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

    fun dismissTopSlot(index: Int) {
        if (index !in topSubSlots.indices) return
        val removed = topSubSlots[index] ?: return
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

        vdController.setSlotAspect(side.slotId, mainAspect)
        vdController.wakeSlot(side.slotId)
        if (prevMain != null) {
            vdController.setSlotAspect(prevMain.slotId, sideAspect)
            sidePortraitSlot = prevMain
        } else {
            sidePortraitSlot = null
        }
        mainSlot = side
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

        vdController.setSlotAspect(picked.slotId, sideAspect)
        vdController.wakeSlot(picked.slotId)
        if (prevSide != null) {
            vdController.setSlotAspect(prevSide.slotId, mainAspect)
            topSubSlots[topIndex] = prevSide
        } else {
            topSubSlots[topIndex] = null
        }
        sidePortraitSlot = picked
        if (isPortraitMode) {
            portraitMediaCollapsed = false
        } else {
            landscapeSideOpen = true
        }
        compactTopSubSlots()
    }

    fun moveMainToPortraitSlot() {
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

        vdController.setSlotAspect(currentMain.slotId, sideAspect)
        sidePortraitSlot = currentMain
        if (isPortraitMode) {
            portraitMediaCollapsed = false
        } else {
            landscapeSideOpen = true
        }
        if (prevSide != null) {
            vdController.setSlotAspect(prevSide.slotId, mainAspect)
            mainSlot = prevSide
            showingLauncherInMain = false
        } else {
            mainSlot = null
            showingLauncherInMain = true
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
            topSubSlots[existingTopIdx] = sidePortraitSlot?.also {
                vdController.setSlotAspect(it.slotId, mainAspect)
            }
            vdController.setSlotAspect(moved.slotId, sideAspect)
            sidePortraitSlot = moved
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
        } else {
            val newId = "onestep-slot-${slotIdGenerator.getAndIncrement()}"
            vdController.openOrUpdateSlot(newId, app.toHostTarget(), sideAspect)
            sidePortraitSlot = WorkspaceSlotItem(newId, app)
        }
        if (isPortraitMode) {
            portraitMediaCollapsed = false
        } else {
            landscapeSideOpen = true
        }
    }

    fun openAppInMain(app: InstalledLauncherApp) {
        if (mainSlot?.app?.appKey == app.appKey) {
            showingLauncherInMain = false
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

        if (shizukuStatus != ShizukuStatus.READY) {
            val ok = launchNativeFreeform(context, app.toHostTarget())
            if (!ok) {
                onMessage?.invoke("Shizuku 未授权，无法启用多窗内嵌，请先授权 Shizuku")
                onOpenShizukuGuide()
            } else {
                onMessage?.invoke("Shizuku 未就绪，已通过系统小窗拉起 ${app.label}")
            }
            return
        }

        val targetMainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val fixedViewport = if (!isPortraitMode && com.qingke.desk.hosting.isGamePackage(context, app.packageName)) {
            latestGameLandscapeFixedSpec[0]
        } else {
            null
        }
        val prevMain = mainSlot
        if (prevMain != null) {
            val emptyIdx = topSubSlots.indexOfFirst { it == null }
            if (emptyIdx >= 0) {
                vdController.setSlotAspect(prevMain.slotId, targetMainAspect)
                topSubSlots[emptyIdx] = prevMain
            } else if (infiniteWindows) {
                vdController.setSlotAspect(prevMain.slotId, targetMainAspect)
                topSubSlots.add(prevMain)
            } else {
                vdController.openOrUpdateSlot(prevMain.slotId, app.toHostTarget(), targetMainAspect, fixedViewport)
                mainSlot = prevMain.copy(app = app)
                showingLauncherInMain = false
                return
            }
        }

        val newSlotId = "onestep-slot-${slotIdGenerator.getAndIncrement()}"
        vdController.openOrUpdateSlot(newSlotId, app.toHostTarget(), targetMainAspect, fixedViewport)
        mainSlot = WorkspaceSlotItem(newSlotId, app)
        showingLauncherInMain = false
    }

    LaunchedEffect(pendingCaptureApp, rawApps) {
        val cap = pendingCaptureApp ?: return@LaunchedEffect
        val matched = rawApps.firstOrNull { it.packageName == cap.first && it.userId == 0 }
            ?: InstalledLauncherApp(
                packageName = cap.first,
                activityName = cap.second,
                label = cap.first.substringAfterLast('.'),
                categoryScore = 10,
            )
        onConsumeCaptureApp()
        openAppInMain(matched)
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
                val initialOrient = slotsSnapshots[targetSlotId]?.requestedOrientation ?: SlotOrientationRequest.UNSPECIFIED
                if (shouldSendBackBeforeDemote(initialOrient, initiatedByManualReturn)) {
                    vdController.injectSlotKey(targetSlotId, android.view.KeyEvent.KEYCODE_BACK)
                    var waitedMs = 0L
                    while (waitedMs < 180L) {
                        delay(35L)
                        waitedMs += 35L
                        val latestOrient = slotsSnapshots[targetSlotId]?.requestedOrientation
                        if (latestOrient != SlotOrientationRequest.LANDSCAPE) break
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
        slotsSnapshots,
        mainSlot,
        sidePortraitSlot,
        showingLauncherInMain,
        mainFullscreen,
        isPortraitMode,
        autoPromoteLandscape,
        isDemotingTopMedia,
    ) {
        if (sidePortraitSlot?.slotId != autoPromotedMediaSlotId) {
            autoPromotedMediaSlotId = null
        }
        val activeMain = mainSlot
        val activeTopMedia = sidePortraitSlot
        val mainId = activeMain?.slotId
        val topId = activeTopMedia?.slotId
        val mainOrient = mainId?.let { slotsSnapshots[it]?.requestedOrientation } ?: SlotOrientationRequest.UNSPECIFIED
        val prevMainOrient = mainId?.let { lastSeenSlotOrientations[it] } ?: SlotOrientationRequest.UNSPECIFIED
        val topOrient = topId?.let { slotsSnapshots[it]?.requestedOrientation } ?: SlotOrientationRequest.UNSPECIFIED

        if (mainId != null) {
            lastSeenSlotOrientations[mainId] = mainOrient
        }
        if (topId != null) {
            lastSeenSlotOrientations[topId] = topOrient
        }
        lastSeenSlotOrientations.keys.retainAll(slotsSnapshots.keys)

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

    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned {
                val rect = it.boundsInRoot()
                slotBounds.rootOrigin = rect.topLeft
                slotBounds.update(FullscreenZone, rect)
            }
            .testTag(HOME_APPS_CARD_TAG),
    ) {
        val totalWidth = maxWidth
        val totalHeight = maxHeight
        val isPortraitLayout = totalHeight > totalWidth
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
        val portraitCutoutBarHeight = maxOf(cutoutTopDp, 28.dp)
        val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
        val effectiveBottomPad = if (showingLauncherInMain) imeBottomDp else 0.dp
        val gap = if (isPortraitLayout) 0.dp else 1.dp
        val effectiveWidth = totalWidth.coerceAtLeast(240.dp)
        val bodyHeight = totalHeight.coerceAtLeast(200.dp)

        val showLandscapeSide = !isPortraitLayout && (landscapeSideOpen || sidePortraitSlot != null)
        val splitHandleThickness = 0.dp
        val sidePaneWidth = if (showLandscapeSide) {
            val usableW = (effectiveWidth - splitHandleThickness).coerceAtLeast(240.dp)
            val maxSideW = (usableW - 200.dp).coerceAtLeast(160.dp)
            (usableW * landscapeSideRatio).coerceIn(160.dp, maxSideW)
        } else {
            (effectiveWidth * landscapeSideRatio).coerceIn(160.dp, 320.dp)
        }
        val mainColumnWidth = if (isPortraitLayout || !showLandscapeSide) {
            effectiveWidth
        } else {
            (effectiveWidth - sidePaneWidth - splitHandleThickness).coerceAtLeast(200.dp)
        }
        val topCellWidth = ((mainColumnWidth - gap * (FIXED_TOP_SLOT_COUNT - 1)) / FIXED_TOP_SLOT_COUNT)
            .coerceAtLeast(48.dp)
        val mainBarHeight = 24.dp
        val availableStackHeight = (bodyHeight - gap - mainBarHeight).coerceAtLeast(150.dp)
        val topRowHeight = (availableStackHeight * (topCellWidth / (mainColumnWidth + topCellWidth)))
            .coerceIn(68.dp, 180.dp)

        val portraitMediaBarHeight = 24.dp
        val portraitMetrics = computePortraitCinemaMetrics(
            effectiveWidthDp = effectiveWidth.value,
            bodyHeightDp = bodyHeight.value,
            gapDp = gap.value,
            mediaCollapsed = portraitMediaCollapsed,
            mediaBarHeightDp = portraitMediaBarHeight.value,
            collapsedBarHeightDp = portraitCutoutBarHeight.value,
        )
        val expandedPortraitMetrics = computePortraitCinemaMetrics(
            effectiveWidthDp = effectiveWidth.value,
            bodyHeightDp = bodyHeight.value,
            gapDp = gap.value,
            mediaCollapsed = false,
            mediaBarHeightDp = portraitMediaBarHeight.value,
            collapsedBarHeightDp = portraitCutoutBarHeight.value,
        )
        val topMediaBarHeight = portraitCutoutBarHeight
        val topMediaTotalHeight = portraitMetrics.topMediaTotalHeightDp.dp
        val animatedTopMediaTotalHeight by animateDpAsState(
            targetValue = topMediaTotalHeight,
            animationSpec = spring(dampingRatio = 0.88f, stiffness = 460f),
            label = "topMediaHeight",
        )
        val portraitSideRailWidth = portraitMetrics.sideRailWidthDp.dp
        val portraitMainStageWidth = portraitMetrics.mainStageWidthDp.dp
        val portraitBottomHeight = portraitMetrics.bottomHeightDp.dp
        val sideViewportHeight = if (isPortraitLayout) {
            expandedPortraitMetrics.topMediaVideoHeightDp.dp.coerceAtLeast(110.dp)
        } else {
            (bodyHeight - 26.dp).coerceAtLeast(124.dp)
        }
        val mainStageHeight = if (isPortraitLayout) {
            portraitBottomHeight
        } else {
            (bodyHeight - topRowHeight - gap).coerceAtLeast(110.dp)
        }

        val hostDpi = context.resources.displayMetrics.densityDpi
        val fullPortraitStageHeight = (portraitBottomHeight - mainBarHeight).coerceAtLeast(160.dp)
        val collapsedPortraitMetrics = computePortraitCinemaMetrics(
            effectiveWidthDp = effectiveWidth.value,
            bodyHeightDp = bodyHeight.value,
            gapDp = gap.value,
            mediaCollapsed = true,
            mediaBarHeightDp = portraitMediaBarHeight.value,
            collapsedBarHeightDp = portraitCutoutBarHeight.value,
        )
        val collapsedPortraitStageHeight = (collapsedPortraitMetrics.bottomHeightDp.dp - mainBarHeight).coerceAtLeast(160.dp)
        val portraitSpec = remember(isPortraitLayout, portraitMainStageWidth, fullPortraitStageHeight, sidePaneWidth, sideViewportHeight, hostDpi, density) {
            with(density) {
                if (isPortraitLayout) {
                    computeAdaptiveViewportSpec(portraitMainStageWidth.roundToPx(), fullPortraitStageHeight.roundToPx(), hostDpi)
                } else {
                    computeAdaptiveViewportSpec(sidePaneWidth.roundToPx(), sideViewportHeight.roundToPx(), hostDpi)
                }
            }
        }
        val collapsedPortraitSpec = remember(portraitMainStageWidth, collapsedPortraitStageHeight, hostDpi, density) {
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
                    computeAdaptiveViewportSpec(mainColumnWidth.roundToPx(), (mainStageHeight - mainBarHeight).coerceAtLeast(110.dp).roundToPx(), hostDpi)
                }
            }
        }
        if (isPortraitLayout) {
            targetCinemaSpecs[0] = landscapeSpec
            targetCinemaSpecs[1] = collapsedPortraitSpec
        }
        LaunchedEffect(landscapeSpec, portraitSpec) {
            vdController.updateViewportSpec(SlotAspect.LANDSCAPE, landscapeSpec)
            vdController.updateViewportSpec(SlotAspect.PORTRAIT, portraitSpec)
        }

        val mainBaseSpec = if (isPortraitLayout) portraitSpec else landscapeSpec
        val gameLandscapeFixedSpec = remember(totalWidth, totalHeight, hostDpi, density) {
            with(density) {
                computeAdaptiveViewportSpec(
                    viewWidthPx = totalWidth.roundToPx(),
                    viewHeightPx = totalHeight.roundToPx(),
                    hostDensityDpi = hostDpi,
                )
            }
        }
        latestGameLandscapeFixedSpec[0] = gameLandscapeFixedSpec
        val fullscreenMainSpec = remember(totalWidth, totalHeight, hostDpi, mainBaseSpec.densityDpi, density) {
            with(density) {
                computeFullscreenMatchedViewportSpec(
                    fullWidthPx = totalWidth.roundToPx(),
                    fullHeightPx = totalHeight.roundToPx(),
                    hostDensityDpi = hostDpi,
                    lockedDensityDpi = mainBaseSpec.densityDpi,
                )
            }
        }
        var fullscreenOverrideSlotId by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(mainFullscreen, showingLauncherInMain, mainSlot?.slotId, fullscreenMainSpec) {
            val targetFsId = if (mainFullscreen && !showingLauncherInMain) mainSlot?.slotId else null
            val prevFsId = fullscreenOverrideSlotId
            if (prevFsId != null && prevFsId != targetFsId) {
                vdController.clearSlotViewportOverride(prevFsId)
            }
            if (targetFsId != null) {
                val currentSlotSpec = vdController.slotsState.value[targetFsId]?.viewport ?: mainBaseSpec
                val isGame = mainSlot?.let { com.qingke.desk.hosting.isGamePackage(context, it.app.packageName) } == true
                if (com.qingke.desk.hosting.shouldResizeViewportForFullscreen(currentSlotSpec, fullscreenMainSpec, isGame)) {
                    vdController.updateSlotViewport(targetFsId, fullscreenMainSpec)
                    fullscreenOverrideSlotId = targetFsId
                } else {
                    if (prevFsId == targetFsId) {
                        vdController.clearSlotViewportOverride(targetFsId)
                    }
                    fullscreenOverrideSlotId = null
                }
            } else {
                fullscreenOverrideSlotId = null
            }
        }

        val mainAspect = if (isPortraitLayout) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitLayout) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
        val activePackages = buildSet {
            mainSlot?.app?.appKey?.let(::add)
            topSubSlots.forEach { it?.app?.appKey?.let(::add) }
            sidePortraitSlot?.app?.appKey?.let(::add)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = effectiveBottomPad),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            @Composable
            fun RenderMainStage(stageModifier: Modifier) {
                OneStepMainStage(
                    modifier = stageModifier,
                    mainSlot = mainSlot,
                    slotAspect = mainAspect,
                    isPortraitLayout = isPortraitLayout,
                    showingLauncher = showingLauncherInMain || mainSlot == null,
                    hasOverlay = showWorkspaceSettings || showPinPickerDialog || edgeIndexActive,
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
                    onShowLauncher = { showingLauncherInMain = true },
                    onStashMain = { stashMainToTopSlot(null) },
                    onMoveMainToPortrait = { moveMainToPortraitSlot() },
                    onOpenSettings = { showWorkspaceSettings = true },
                    onOpenTransfer = { showTransferShelf = !showTransferShelf },
                    transferItemCount = transferItems.size,
                    onCloseMain = {
                        mainSlot?.let { vdController.closeSlot(it.slotId) }
                        mainSlot = null
                        showingLauncherInMain = true
                    },
                    hideBuiltInAlphabetRail = edgeIndexEnabled,
                    transitionBounds = slotBounds,
                )
            }

            @Composable
            fun SideSecondaryPane(paneModifier: Modifier) {
                OneStepPortraitSidePane(
                    modifier = paneModifier,
                    slot = sidePortraitSlot,
                    slotAspect = sideAspect,
                    paneTitle = if (isPortraitLayout) "竖屏双窗副区" else "独立竖屏小窗",
                    suggestedApps = orderedApps.take(8),
                    mainHasApp = mainSlot != null,
                    vdController = vdController,
                    onOpenShizukuGuide = onOpenShizukuGuide,
                    onPickApp = { launchInSidePortrait(it) },
                    onMoveMainToPortrait = { moveMainToPortraitSlot() },
                    onSwapWithMain = { swapSidePortraitWithMain() },
                    onClosePortrait = {
                        sidePortraitSlot?.let { vdController.closeSlot(it.slotId) }
                        sidePortraitSlot = null
                        landscapeSideOpen = false
                    },
                    transitionBounds = slotBounds,
                )
            }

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
                        totalHeight = animatedTopMediaTotalHeight,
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
                        onToggleCollapsed = { portraitMediaCollapsed = !portraitMediaCollapsed },
                        transitionBounds = slotBounds,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        val subRail: @Composable () -> Unit = {
                            OneStepVerticalSubTaskRail(
                                width = portraitSideRailWidth,
                                gap = gap,
                                slots = topSubSlots,
                                infiniteWindows = infiniteWindows,
                                mainHasLiveApp = mainSlot != null && !showingLauncherInMain,
                                onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                                transitionBounds = slotBounds,
                                scrollState = topStripScrollState,
                                highlightedDropIndex = (activeTopDropTarget as? TopDragDropTarget.TopSlot)?.index,
                                modifier = Modifier.fillMaxHeight(),
                            )
                        }
                        if (portraitMainOnRight) {
                            subRail()
                            RenderMainStage(Modifier.weight(1f).fillMaxHeight())
                        } else {
                            RenderMainStage(Modifier.weight(1f).fillMaxHeight())
                            subRail()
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
                    @Composable
                    fun MainWorkspaceColumn(colModifier: Modifier) {
                        Column(
                            modifier = colModifier,
                            verticalArrangement = Arrangement.spacedBy(gap),
                        ) {
                            OneStepTopSubTaskStrip(
                                height = topRowHeight,
                                gap = gap,
                                slots = topSubSlots,
                                slotAspect = mainAspect,
                                infiniteWindows = infiniteWindows,
                                mainHasLiveApp = mainSlot != null && !showingLauncherInMain,
                                vdController = vdController,
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                                transitionBounds = slotBounds,
                                scrollState = topStripScrollState,
                                highlightedDropIndex = (activeTopDropTarget as? TopDragDropTarget.TopSlot)?.index,
                            )
                            RenderMainStage(Modifier.weight(1f).fillMaxWidth())
                        }
                    }

                    if (!showLandscapeSide) {
                        MainWorkspaceColumn(Modifier.weight(1f).fillMaxHeight())
                    } else {
                        if (mainOnRight) {
                            SideSecondaryPane(Modifier.width(sidePaneWidth).fillMaxHeight())
                            MainWorkspaceColumn(Modifier.weight(1f).fillMaxHeight())
                        } else {
                            MainWorkspaceColumn(Modifier.weight(1f).fillMaxHeight())
                            SideSecondaryPane(Modifier.width(sidePaneWidth).fillMaxHeight())
                        }
                    }
                }
            }
        }

        val livePlacements = buildList {
            val seen = HashSet<String>()
            topSubSlots.forEachIndexed { idx, slot ->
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
                            imeBottomAnchored = false,
                            imeElevated = false,
                        ),
                    )
                }
            }
        }

        slotBounds.topStripVertical = isPortraitLayout
        UnifiedLiveSlotsLayer(
            placements = livePlacements,
            bounds = slotBounds,
            isPortraitLayout = isPortraitLayout,
            vdController = vdController,
            onOpenShizukuGuide = onOpenShizukuGuide,
            topSlotCount = topSubSlots.size,
            verticalSubStrip = isPortraitLayout,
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
            onTopHorizontalScrollDelta = if (infiniteWindows && !isPortraitLayout) {
                { dx ->
                    topStripFlingJob?.cancel()
                    topStripScrollState.dispatchRawDelta(-dx)
                }
            } else {
                null
            },
            onTopHorizontalScrollEnd = if (infiniteWindows && !isPortraitLayout) {
                { velX ->
                    if (kotlin.math.abs(velX) > 220f) {
                        topStripFlingJob?.cancel()
                        topStripFlingJob = diagScope.launch {
                            var prev = 0f
                            AnimationState(initialValue = 0f, initialVelocity = -velX).animateDecay(
                                animationSpec = exponentialDecay(frictionMultiplier = 1.6f),
                            ) {
                                val delta = value - prev
                                prev = value
                                val consumed = topStripScrollState.dispatchRawDelta(delta)
                                if (kotlin.math.abs(consumed) < 0.5f && kotlin.math.abs(delta) > 1f) {
                                    cancelAnimation()
                                }
                            }
                        }
                    }
                }
            } else {
                null
            },
            onTopVerticalScrollDelta = if (infiniteWindows && isPortraitLayout) {
                { dy ->
                    topStripFlingJob?.cancel()
                    topStripScrollState.dispatchRawDelta(-dy)
                }
            } else {
                null
            },
            onTopVerticalScrollEnd = if (infiniteWindows && isPortraitLayout) {
                { velY ->
                    if (kotlin.math.abs(velY) > 220f) {
                        topStripFlingJob?.cancel()
                        topStripFlingJob = diagScope.launch {
                            var prev = 0f
                            AnimationState(initialValue = 0f, initialVelocity = -velY).animateDecay(
                                animationSpec = exponentialDecay(frictionMultiplier = 1.6f),
                            ) {
                                val delta = value - prev
                                prev = value
                                val consumed = topStripScrollState.dispatchRawDelta(delta)
                                if (kotlin.math.abs(consumed) < 0.5f && kotlin.math.abs(delta) > 1f) {
                                    cancelAnimation()
                                }
                            }
                        }
                    }
                }
            } else {
                null
            },
            onMainStash = { stashMainToTopSlot(null) },
            onMainMoveToSide = { moveMainToPortraitSlot() },
            onMainShowLauncher = { showingLauncherInMain = true },
            onMainToggleFullscreen = { mainFullscreen = !mainFullscreen },
            onMainOpenInput = {
                mainSlot?.let { slot ->
                    inputBarTarget = slot
                    inputBarFocusTrigger++
                }
            },
            onMainOpenTransfer = { showTransferShelf = !showTransferShelf },
            onMainClose = {
                mainSlot?.let { vdController.closeSlot(it.slotId) }
                mainSlot = null
                showingLauncherInMain = true
            },
            onSideSwapWithMain = {
                val side = sidePortraitSlot
                val sideOrient = side?.slotId?.let { slotsSnapshots[it]?.requestedOrientation }
                if (isPortraitLayout &&
                    side != null &&
                    (side.slotId == autoPromotedMediaSlotId || sideOrient == SlotOrientationRequest.LANDSCAPE)
                ) {
                    demoteTopMediaToMainAfterPortrait(side.slotId, initiatedByManualReturn = true)
                } else {
                    swapSidePortraitWithMain()
                }
            },
            onSideOpenInput = {
                sidePortraitSlot?.let { slot ->
                    inputBarTarget = slot
                    inputBarFocusTrigger++
                }
            },
            onSideToggleCollapse = if (isPortraitLayout) {
                { portraitMediaCollapsed = true }
            } else {
                null
            },
            onSideClose = {
                sidePortraitSlot?.let { vdController.closeSlot(it.slotId) }
                sidePortraitSlot = null
                landscapeSideOpen = false
            },
        )

        val isMainFullscreenActive = mainFullscreen && !showingLauncherInMain
        val activeMainBounds = slotBounds.relativeRect(
            if (isMainFullscreenActive) FullscreenZone else MainZone,
        )
        val edgeIndexTopInset = if (!isMainFullscreenActive && !showingLauncherInMain && mainSlot != null) 26.dp else 8.dp

        GlobalEdgeAppIndexOverlay(
            enabled = edgeIndexEnabled,
            side = edgeIndexSide,
            suppressed = showWorkspaceSettings || showPinPickerDialog || inputBarTarget != null,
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

        AnimatedVisibility(
            visible = showWorkspaceSettings,
            enter = DeskMotion.expandFadeEnter(),
            exit = DeskMotion.collapseFadeExit(),
            modifier = Modifier.zIndex(30f),
        ) {
            OneStepWorkspaceOptionsSheet(
                infiniteWindows = infiniteWindows,
                onInfiniteWindowsChange = { enabled ->
                    infiniteWindows = ShellSettings.setOneStepInfiniteWindows(context, enabled)
                    ensureFourBaseSlots()
                },
                swapInPlace = swapInPlace,
                onSwapInPlaceChange = { inPlace ->
                    swapInPlace = ShellSettings.setOneStepSwapInPlace(context, inPlace)
                },
                autoPromoteLandscape = autoPromoteLandscape,
                onAutoPromoteLandscapeChange = { enabled ->
                    autoPromoteLandscape = ShellSettings.setOneStepAutoPromoteLandscape(context, enabled)
                },
                edgeIndexEnabled = edgeIndexEnabled,
                onEdgeIndexEnabledChange = { enabled ->
                    edgeIndexEnabled = ShellSettings.setOneStepEdgeIndexEnabled(context, enabled)
                },
                edgeIndexSide = edgeIndexSide,
                onEdgeIndexSideChange = { side ->
                    edgeIndexSide = ShellSettings.setOneStepEdgeIndexSide(context, side)
                },
                cornerTriggerEnabled = cornerTriggerEnabled,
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
                                            Uri.parse("package:${context.packageName}"),
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                                onMessage?.invoke("请先授予「显示在其他应用上层」权限后返回")
                            }
                        }
                    }
                },
                cornerTriggerPosition = cornerTriggerPosition,
                onCornerTriggerPositionChange = { pos ->
                    cornerTriggerPosition = ShellSettings.setOneStepCornerTriggerPosition(context, pos)
                    CornerQuickTriggerService.sync(context)
                },
                cornerTriggerCaptureApp = cornerTriggerCaptureApp,
                onCornerTriggerCaptureAppChange = { enabled ->
                    cornerTriggerCaptureApp = ShellSettings.setOneStepCornerTriggerCaptureApp(context, enabled)
                },
                cornerTriggerPauseLandscape = cornerTriggerPauseLandscape,
                onCornerTriggerPauseLandscapeChange = { enabled ->
                    cornerTriggerPauseLandscape = ShellSettings.setOneStepCornerTriggerPauseLandscape(context, enabled)
                    CornerQuickTriggerService.sync(context)
                },
                shizukuStatus = shizukuStatus,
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
                onClearAllSlots = {
                    vdController.closeAllSlots()
                    mainSlot = null
                    sidePortraitSlot = null
                    topSubSlots.clear()
                    repeat(FIXED_TOP_SLOT_COUNT) { topSubSlots.add(null) }
                    showingLauncherInMain = true
                    showWorkspaceSettings = false
                },
                diagnosticLogEnabled = diagnosticLogEnabled,
                onDiagnosticLogEnabledChange = { enabled ->
                    diagnosticLogEnabled = vdController.setDiagnosticLoggingEnabled(enabled)
                    onMessage?.invoke(
                        if (enabled) "诊断日志已开启，可点顶部「抓拍」或连按3次音量下键留存现场"
                        else "诊断日志已关闭",
                    )
                },
                diagnosticSnapshotCount = diagnosticSnapshotCount,
                diagnosticBusy = isExportingLogs || isCapturingSnapshot,
                onExportAndShareLogs = {
                    if (!isExportingLogs) {
                        isExportingLogs = true
                        diagScope.launch {
                            val zip = runCatching {
                                DiagnosticCollector.exportDiagnosticZip(
                                    context = context,
                                    uiContext = buildDiagnosticUiContext(),
                                    vdController = vdController,
                                )
                            }.getOrNull()
                            isExportingLogs = false
                            if (zip != null && zip.exists()) {
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    zip,
                                )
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
                            } else {
                                onMessage?.invoke("打包诊断日志失败")
                            }
                        }
                    }
                },
                onSaveLogsToDevice = {
                    if (!isExportingLogs) {
                        isExportingLogs = true
                        diagScope.launch {
                            val zip = runCatching {
                                DiagnosticCollector.exportDiagnosticZip(
                                    context = context,
                                    uiContext = buildDiagnosticUiContext(),
                                    vdController = vdController,
                                )
                            }.getOrNull()
                            isExportingLogs = false
                            if (zip != null && zip.exists()) {
                                pendingSafZipFile = zip
                                safExportLauncher.launch(zip.name)
                            } else {
                                onMessage?.invoke("打包诊断日志失败")
                            }
                        }
                    }
                },
                onCopyDiagnosticSummary = {
                    if (!isExportingLogs) {
                        isExportingLogs = true
                        diagScope.launch {
                            val text = runCatching {
                                DiagnosticCollector.buildSummaryText(
                                    context = context,
                                    uiContext = buildDiagnosticUiContext(),
                                    vdController = vdController,
                                )
                            }.getOrNull()
                            isExportingLogs = false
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
        }

        if (diagnosticLogEnabled && !showWorkspaceSettings && !showPinPickerDialog) {
            DiagnosticQuickCapturePill(
                snapshotCount = diagnosticSnapshotCount,
                capturing = isCapturingSnapshot,
                badgeText = quickCaptureBadge,
                onCapture = { triggerQuickSnapshot("pill_tap", showToast = false) },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp)
                    .zIndex(25f),
            )
        }

        val activeInputTarget = inputBarTarget
        fun dispatchFloatingInput(sendEnter: Boolean, useExistingClipboard: Boolean = false) {
            val target = inputBarTarget ?: return
            if (!useExistingClipboard) {
                if (inputBarText.isEmpty()) return
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("OneStepInput", inputBarText))
                inputBarText = ""
            }
            val keepOpen = inputBarKeepOpen && sendEnter && !useExistingClipboard
            focusManager.clearFocus(force = true)
            if (!keepOpen) {
                keyboardController?.hide()
                inputBarTarget = null
            }
            vdController.pasteClipboardToSlot(
                slotId = target.slotId,
                sendEnter = sendEnter,
                initialDelayMs = 80L,
                enterDelayMs = 100L,
            ) { ok ->
                if (!ok) {
                    onMessage?.invoke("发送失败，内容已复制到剪贴板，可长按粘贴")
                } else if (keepOpen && inputBarTarget?.slotId == target.slotId) {
                    diagScope.launch {
                        delay(180L)
                        inputBarFocusTrigger++
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = activeInputTarget != null,
            enter = DeskMotion.expandFadeEnter(),
            exit = DeskMotion.collapseFadeExit(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .zIndex(29f),
        ) {
            if (activeInputTarget != null) {
                OneStepFloatingInputBar(
                    targetLabel = activeInputTarget.app.label,
                    targetPackage = activeInputTarget.app.packageName,
                    targetActivity = activeInputTarget.app.activityName,
                    targetUserId = activeInputTarget.app.userId,
                    text = inputBarText,
                    onTextChange = { inputBarText = it },
                    keepOpenOnSend = inputBarKeepOpen,
                    onKeepOpenOnSendChange = { inputBarKeepOpen = it },
                    onPasteOnly = { dispatchFloatingInput(sendEnter = false) },
                    onSend = { dispatchFloatingInput(sendEnter = true) },
                    onPasteExistingClipboard = { dispatchFloatingInput(sendEnter = false, useExistingClipboard = true) },
                    onDeleteChar = { vdController.deleteCharInSlot(activeInputTarget.slotId) },
                    onClearTargetInput = { vdController.clearInputInSlot(activeInputTarget.slotId) },
                    onSendEnterOnly = { vdController.injectSlotKey(activeInputTarget.slotId, android.view.KeyEvent.KEYCODE_ENTER) },
                    onDismiss = {
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                        inputBarTarget = null
                    },
                    focusTrigger = inputBarFocusTrigger,
                )
            }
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

        val activeTransferTargets = buildList {
            if (!showingLauncherInMain) mainSlot?.let(::add)
            sidePortraitSlot?.let(::add)
            topSubSlots.forEach { it?.let(::add) }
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
                    .padding(top = 8.dp, start = 10.dp, end = 10.dp)
                    .zIndex(38f),
            )
        }

        AnimatedVisibility(
            visible = showTransferShelf && !showWorkspaceSettings && !showPinPickerDialog && activeInputTarget == null,
            enter = DeskMotion.expandFadeEnter(),
            exit = DeskMotion.collapseFadeExit(),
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
                    val bmp = OneStepSlotSnapshotRegistry.captureBitmap(src.slotId)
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
                },
                onPickImages = { pickImagesLauncher.launch("image/*") },
                onPickFiles = { pickFilesLauncher.launch(arrayOf("*/*")) },
                onRefreshClipboard = {
                    val imported = OneStepTransferRepository.captureClipboardIfChanged(context)
                    onMessage?.invoke(
                        if (imported != null) "已读取剪贴板「${imported.title}」" else "剪贴板为空",
                    )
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
                    draggingTransferPos = pos
                    draggingTransferTarget = null
                },
                onDragMove = { pos ->
                    draggingTransferPos = pos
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
                                    val deadline = System.currentTimeMillis() + 2200L
                                    while (System.currentTimeMillis() < deadline) {
                                        val sId = mainSlot?.takeIf { it.app.appKey == dropTarget.app.appKey }?.slotId
                                        val snap = sId?.let { vdController.slotsState.value[it] }
                                        val readyId = when (val st = snap?.state) {
                                            is com.qingke.desk.hosting.HostState.Running -> st.displayId
                                            is com.qingke.desk.hosting.HostState.Starting -> st.displayId
                                            else -> null
                                        }
                                        if (sId != null && readyId != null && readyId > 0) {
                                            targetSlotId = sId
                                            delay(260L)
                                            break
                                        }
                                        delay(120L)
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
                    position = draggingTransferPos,
                    targetLabel = draggingTransferTarget?.targetApp?.label,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticQuickCapturePill(
    snapshotCount: Int,
    capturing: Boolean,
    badgeText: String?,
    onCapture: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    val label = when {
        capturing -> "抓拍中…"
        badgeText != null -> badgeText
        snapshotCount > 0 -> "抓拍($snapshotCount)"
        else -> "抓拍"
    }
    Row(
        modifier = modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    offsetX += dragAmount.x
                    offsetY += dragAmount.y
                }
            }
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xB80F172A))
            .border(0.8.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(999.dp))
            .clickable(enabled = !capturing, onClick = onCapture)
            .padding(horizontal = 9.dp, vertical = 4.dp),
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
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
