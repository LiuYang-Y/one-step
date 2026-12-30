package com.qingke.desk.shell

import android.Manifest
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qingke.desk.core.data.CornerTriggerPosition
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.core.data.SidebarSide
import com.qingke.desk.core.data.WorkspaceKeyboardMode
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.ui.OneStepSlotSnapshotRegistry
import com.qingke.desk.hosting.ui.OneStepSlotView
import com.qingke.desk.onestep.CornerQuickTriggerService
import com.qingke.desk.onestep.Mode2LaunchCommand
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private sealed interface PaneDragDropTarget {
    data class WindowDock(
        val targetSlotId: String,
        val edge: BspDockEdge,
        val previewBox: BspPaneBoxDp,
        val tooSmall: Boolean,
    ) : PaneDragDropTarget

    data class Win11SnapZone(
        val template: Win11SnapTemplate,
        val zoneIndex: Int,
    ) : PaneDragDropTarget
}

private data class ActivePaneDragState(
    val draggedSlotId: String,
    val pointerInStagePx: Offset,
    val dropTarget: PaneDragDropTarget? = null,
)

private data class ActiveIndexIconDragState(
    val app: InstalledLauncherApp,
    val pointerInStagePx: Offset,
    val dropTarget: PaneDragDropTarget.WindowDock? = null,
)

private data class ActiveBspDividerDrag(
    val divider: BspDividerSpec,
    val baseTree: BspNode,
    /** 仅包含本次拖动真正会改变尺寸的子树叶子，无关窗格全程无遮挡继续实时播放。 */
    val affectedSlotIds: Set<String>,
    val initialRatio: Float,
    /** 真实未吸附的手指跟手累计比例（绝不被磁吸覆写，彻底杜绝卡死在 50% 拖不动）。 */
    val rawRatio: Float,
    /** 磁吸后的展示与提交比例。 */
    val currentRatio: Float,
    val isProgrammaticAnimate: Boolean = false,
    val hitBoundary: Boolean = false,
    val snappedLabel: String? = null,
)

private data class SeamlessResizeOverlaySnapshot(
    val boxes: List<BspPaneBoxDp>,
    val clipLeftDp: Float,
    val clipTopDp: Float,
    val clipWidthDp: Float,
    val clipHeightDp: Float,
    val isDragging: Boolean,
    val dragProgress: Float,
    val hitBoundary: Boolean,
    val ratioPercentA: Int?,
    val snappedLabel: String?,
)

/**
 * 模式二（渐进式平铺多窗）纯净工作舞台：
 * - 图 2 → 图 3 → 图 4 → 4 窗自动演进与关窗自动回缩；
 * - 宽度自适应 32dp 精简顶栏，支持长按应用栏三合一重排（互换 / 边缘切分 / 顶部 Win11 Snap 模板条）；
 * - 舞台内同款侧边浮条 + 6–8 置顶高频抽屉 + 底部 A–Z 全部应用检索；
 * - 下半屏打字智能上推避让 + 悬浮虚拟代理输入框 + 根返回双击防误关。
 */
@Composable
internal fun Mode2TilingWorkspaceScreen(
    session: Mode2TilingSessionState,
    shizukuStatus: ShizukuStatus,
    vdController: VdHostController,
    allApps: List<InstalledLauncherApp>,
    hiddenAppKeys: List<String> = emptyList(),
    incomingCommand: StateFlow<Mode2LaunchCommand?>,
    onConsumeIncomingCommand: () -> Unit,
    onOpenShizukuGuide: () -> Unit,
    onOpenControlHub: () -> Unit,
    onExitToDesktop: () -> Unit,
    onHostAllowImeTargetChanged: (Boolean) -> Unit,
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current

    val isPortraitHost = config.orientation != Configuration.ORIENTATION_LANDSCAPE
    val hostDpi = config.densityDpi.coerceAtLeast(160)
    val hostWidthPx = with(density) { config.screenWidthDp.dp.roundToPx().coerceAtLeast(360) }
    val hostHeightPx = with(density) { config.screenHeightDp.dp.roundToPx().coerceAtLeast(360) }

    val triggerPosition = remember(session.showAllAppsPicker) { ShellSettings.oneStepCornerTriggerPosition(context) }
    val edgeIndexSide = remember(triggerPosition) {
        if (triggerPosition == CornerTriggerPosition.TOP_LEFT) SidebarSide.LEFT
        else ShellSettings.oneStepEdgeIndexSide(context)
    }
    var edgeIndexActive by remember { mutableStateOf(false) }
    val maxPanes = remember(session.bspRoot) { ShellSettings.oneStepMode2MaxPanes(context) }
    val autoReplaceOldest = remember(session.bspRoot) { ShellSettings.oneStepMode2AutoReplaceOldest(context) }
    val nativeDirectSet = remember(allApps.size) { ShellSettings.oneStepNativeDirectApps(context).toSet() }
    val hiddenAppSet = remember(hiddenAppKeys) { hiddenAppKeys.toSet() }
    val visibleApps = remember(allApps, hiddenAppSet) { filterVisibleApps(allApps, hiddenAppSet) }
    val keyboardMode = remember { ShellSettings.oneStepKeyboardMode(context) }

    // 保护所有模式二活跃槽位不被预算回收
    val activeSlotIds = session.activeSlotIdsInOrder()
    LaunchedEffect(vdController, activeSlotIds) {
        vdController.setProtectedLiveSlots(activeSlotIds.toSet())
        session.syncSuspendedSummary()
    }

    // ---- 一步中转匣状态与系统选择器 ----
    var transferTab by remember { mutableStateOf(TransferShelfTab.RECENT_IMAGES) }
    var hasMediaPermission by remember { mutableStateOf(OneStepTransferRepository.hasMediaReadPermission(context)) }
    var recentImages by remember { mutableStateOf<List<TransferShelfItem>>(emptyList()) }
    var recentFiles by remember { mutableStateOf<List<TransferShelfItem>>(emptyList()) }
    val transferItems by OneStepTransferRepository.items.collectAsStateWithLifecycle()
    val clipboardHistoryItems by OneStepTransferRepository.clipboardItems.collectAsStateWithLifecycle()
    val externalShareNonce by OneStepTransferRepository.externalShareEvent.collectAsStateWithLifecycle()
    var draggingTransferItem by remember { mutableStateOf<TransferShelfItem?>(null) }
    var draggingTransferPosInStage by remember { mutableStateOf(Offset.Zero) }
    var draggingTransferTargetSlot by remember { mutableStateOf<WorkspaceSlotItem?>(null) }

    val pickImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val count = OneStepTransferRepository.importUris(context, uris)
                if (count > 0) {
                    transferTab = TransferShelfTab.SHARED
                    session.showTransferShelf = true
                    onMessage("已添加 $count 张图片到一步中转匣")
                }
            }
        }
    }

    val pickFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val count = OneStepTransferRepository.importUris(context, uris)
                if (count > 0) {
                    transferTab = TransferShelfTab.SHARED
                    session.showTransferShelf = true
                    onMessage("已添加 $count 个文件到一步中转匣")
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
        if (externalShareNonce > 0 && session.hasActivePanes) {
            transferTab = TransferShelfTab.SHARED
            session.showTransferShelf = true
        }
    }

    LaunchedEffect(session.showTransferShelf, transferTab, hasMediaPermission) {
        if (!session.showTransferShelf) return@LaunchedEffect
        OneStepTransferRepository.captureClipboardIfChangedAsync(context)
        if (hasMediaPermission) {
            when (transferTab) {
                TransferShelfTab.RECENT_IMAGES -> recentImages = OneStepTransferRepository.queryRecentImages(context)
                TransferShelfTab.RECENT_FILES -> recentFiles = OneStepTransferRepository.queryRecentFiles(context)
                else -> Unit
            }
        }
    }

    // ---- 模式二已保存组合预设 & 兼容读取模式一组合 ----
    var savedMode2Presets by remember {
        mutableStateOf(
            ShellSettings.oneStepMode2ComboPresets(context).mapNotNull { Mode2ComboPreset.deserialize(it) },
        )
    }
    var savedMode1Presets by remember {
        mutableStateOf(
            ShellSettings.oneStepSavedComboPresets(context).mapNotNull { WorkspaceComboPreset.deserialize(it) },
        )
    }
    LaunchedEffect(session.showComboPresetsSheet) {
        if (session.showComboPresetsSheet) {
            savedMode2Presets = ShellSettings.oneStepMode2ComboPresets(context).mapNotNull { Mode2ComboPreset.deserialize(it) }
            savedMode1Presets = ShellSettings.oneStepSavedComboPresets(context).mapNotNull { WorkspaceComboPreset.deserialize(it) }
        }
    }

    // 键盘策略同步
    LaunchedEffect(
        vdController,
        keyboardMode,
        activeSlotIds,
        session.showAllAppsPicker,
        session.showVirtualProxyInput,
        session.showTransferShelf,
        session.showComboPresetsSheet,
    ) {
        val useLocal = keyboardMode == WorkspaceKeyboardMode.LOCAL_IME
        vdController.setDefaultImePolicy(useLocal)
        activeSlotIds.forEach { vdController.setSlotImePolicy(it, useLocal) }
        onHostAllowImeTargetChanged(!useLocal || session.hasOverlayOpen())
    }

    // 与模式一多窗舞台一致：顶边从 0.dp 满铺至挖孔两侧不留顶部黑条；浮层按需避让挖孔高度
    val statusTopDp = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val cutoutTopDp = with(density) { WindowInsets.displayCutout.getTop(this).toDp() }
    val overlayCutoutSafeTopDp = maxOf(statusTopDp, cutoutTopDp)
    val navBottomDp = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val bottomSafeDp = if (ShellSettings.oneStepGestureBarAvoidance(context)) navBottomDp else 0.dp
    val imeVisible = imeBottomDp > navBottomDp + 36.dp

    LaunchedEffect(vdController, imeVisible) {
        vdController.setHostImeVisible(imeVisible)
    }

    // 监听槽位根返回退出 -> 2 秒内二次确认防误关
    var rootBackHintText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(rootBackHintText) {
        if (rootBackHintText != null) {
            delay(2_100L)
            rootBackHintText = null
        }
    }

    // 实时毛玻璃遮罩过渡状态（调比例局部覆盖 + 松手等待新帧到达再溶解淡出）
    val resizeSnapshots = remember { mutableStateMapOf<String, ImageBitmap>() }
    var activeDividerDrag by remember { mutableStateOf<ActiveBspDividerDrag?>(null) }
    var settlingOverlay by remember { mutableStateOf<SeamlessResizeOverlaySnapshot?>(null) }
    var lastRenderedOverlay by remember { mutableStateOf<SeamlessResizeOverlaySnapshot?>(null) }
    var settlingJob by remember { mutableStateOf<Job?>(null) }
    var doubleTapAnimJob by remember { mutableStateOf<Job?>(null) }
    var showTransitionMask by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            settlingJob?.cancel()
            doubleTapAnimJob?.cancel()
            resizeSnapshots.clear()
        }
    }

    fun captureSnapshotsForSlots(slotIds: Collection<String>) {
        for (sid in slotIds) {
            val blurred = captureBlurredResizeMaskBitmap(sid)
            if (blurred != null) {
                resizeSnapshots[sid] = blurred.asImageBitmap()
            } else {
                resizeSnapshots.remove(sid)
            }
        }
    }

    LaunchedEffect(session.transitionMaskNonce) {
        if (session.transitionMaskNonce > 0L) {
            captureSnapshotsForSlots(session.slotsById.keys)
            showTransitionMask = true
            delay(210L)
            showTransitionMask = false
            delay(240L)
            if (activeDividerDrag == null && settlingOverlay == null && !showTransitionMask) {
                resizeSnapshots.clear()
                lastRenderedOverlay = null
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF070B14))
            .padding(bottom = bottomSafeDp),
    ) {
        val stageW = maxWidth.value.coerceAtLeast(220f)
        val stageH = maxHeight.value.coerceAtLeast(260f)
        val stageLimits = session.computeLimitsBySlot(context, vdController)

        // 消费来自桌面外悬浮抽屉的一次性指令（含「原生微信内侧滑一步进图 3」）
        val pendingCmd by incomingCommand.collectAsStateWithLifecycle()
        LaunchedEffect(pendingCmd, shizukuStatus, allApps.isEmpty(), stageW, stageH) {
            val cmd = pendingCmd ?: return@LaunchedEffect
            if (cmd !is Mode2LaunchCommand.OpenControlHub && shizukuStatus != ShizukuStatus.READY) {
                delay(900L)
                if (shizukuStatus != ShizukuStatus.READY) {
                    onConsumeIncomingCommand()
                    onMessage("托管通道未就绪，请先授权 Shizuku / 无线调试")
                    onOpenShizukuGuide()
                    return@LaunchedEffect
                }
            }
            if (allApps.isEmpty()) {
                delay(350L)
            }
            onConsumeIncomingCommand()
            session.executeIncomingCommand(
                cmd = cmd,
                context = context,
                allApps = allApps,
                shizukuStatus = shizukuStatus,
                nativeDirectSet = nativeDirectSet,
                vdController = vdController,
                density = density,
                stageWidthDp = stageW,
                stageHeightDp = stageH,
                hostWidthPx = hostWidthPx,
                hostHeightPx = hostHeightPx,
                hostDpi = hostDpi,
                isPortraitHost = isPortraitHost,
                maxPanes = maxPanes,
                autoReplaceOldest = autoReplaceOldest,
                onOpenShizukuGuide = onOpenShizukuGuide,
                onOpenControlHub = onOpenControlHub,
                onMessage = onMessage,
            )
        }

        // 屏幕旋转 / 折叠屏尺寸变化时自动轴向转置 BSP 树并同步全部虚拟屏不断流
        LaunchedEffect(stageW.roundToInt(), stageH.roundToInt(), isPortraitHost) {
            session.applyOrientationChangeAndSync(
                isPortraitHost = isPortraitHost,
                density = density,
                stageWidthDp = stageW,
                stageHeightDp = stageH,
                hostWidthPx = hostWidthPx,
                hostHeightPx = hostHeightPx,
                hostDpi = hostDpi,
                vdController = vdController,
                limitsBySlot = stageLimits,
            )
        }

        // 监听底层根页面返回退出事件
        LaunchedEffect(vdController, stageW, stageH) {
            vdController.slotRootExited.collect { exitedSlotId ->
                val item = session.slotsById[exitedSlotId] ?: return@collect
                val now = SystemClock.uptimeMillis()
                if (session.rootBackConfirmSlotId == exitedSlotId && now - session.rootBackConfirmAtMs <= 2_200L) {
                    session.rootBackConfirmSlotId = null
                    rootBackHintText = null
                    val emptyNow = session.closeSlotAndCollapse(
                        context, exitedSlotId, vdController, density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi,
                    )
                    if (emptyNow) onExitToDesktop()
                } else {
                    session.rootBackConfirmSlotId = exitedSlotId
                    session.rootBackConfirmAtMs = now
                    rootBackHintText = "再按一次返回将关闭「${item.app.label}」分屏"
                }
            }
        }

        // 系统返回键路由：优先关闭顶层浮层 -> 退出单窗放大 -> 投递给当前焦点窗口
        BackHandler(enabled = true) {
            when {
                session.pendingOverflowApp != null -> session.pendingOverflowApp = null
                session.showComboPresetsSheet -> session.showComboPresetsSheet = false
                session.showTransferShelf -> session.showTransferShelf = false
                session.showVirtualProxyInput -> session.showVirtualProxyInput = false
                session.showAllAppsPicker -> {
                    session.showAllAppsPicker = false
                    session.pendingPairNativeTask = null
                    if (!session.hasActivePanes) onExitToDesktop()
                }
                session.showQuickDrawer -> session.showQuickDrawer = false
                session.maximizedSlotId != null -> {
                    session.maximizedSlotId = null
                    session.triggerTransitionMask()
                    session.syncAllSlotViewports(
                        density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, vdController, stageLimits,
                    )
                }
                else -> {
                    val targetId = session.focusedSlotId?.takeIf { session.slotsById.containsKey(it) }
                        ?: session.activeSlotIdsInOrder().firstOrNull()
                    if (targetId != null) {
                        vdController.injectSlotBackOrDetectExit(targetId) {
                            val now = SystemClock.uptimeMillis()
                            val label = session.slotsById[targetId]?.app?.label ?: "应用"
                            if (session.rootBackConfirmSlotId == targetId && now - session.rootBackConfirmAtMs <= 2_200L) {
                                session.rootBackConfirmSlotId = null
                                rootBackHintText = null
                                val emptyNow = session.closeSlotAndCollapse(
                                    context, targetId, vdController, density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi,
                                )
                                if (emptyNow) onExitToDesktop()
                            } else {
                                session.rootBackConfirmSlotId = targetId
                                session.rootBackConfirmAtMs = now
                                rootBackHintText = "再按一次返回将关闭「$label」分屏"
                            }
                        }
                    } else {
                        onExitToDesktop()
                    }
                }
            }
        }

        // ---- 计算当前平铺布局 ----
        val currentRoot = session.bspRoot
        val maxSlotId = session.maximizedSlotId?.takeIf { session.slotsById.containsKey(it) }
        val activeLayout = remember(currentRoot, maxSlotId, stageW, stageH, stageLimits) {
            when {
                maxSlotId != null -> BspLayoutResult(
                    boxes = listOf(BspPaneBoxDp(maxSlotId, 0f, 0f, stageW, stageH)),
                    dividers = emptyList(),
                )
                currentRoot != null -> computeBspLayout(
                    root = currentRoot,
                    stageWidthDp = stageW,
                    stageHeightDp = stageH,
                    dividerThicknessDp = Mode2TilingSessionState.MODE2_DIVIDER_THICKNESS_DP,
                    limitsBySlot = stageLimits,
                )
                else -> BspLayoutResult(emptyList(), emptyList())
            }
        }

        // ---- 状态：顶栏长按重排拖拽、索引拖入目标窗 & 分割线平滑拖拽 ----
        var activePaneDrag by remember { mutableStateOf<ActivePaneDragState?>(null) }
        var activeIndexDrag by remember { mutableStateOf<ActiveIndexIconDragState?>(null) }
        val dragVisualRatio = remember { Animatable(0.5f) }
        var dragVisualBranchId by remember { mutableStateOf<String?>(null) }
        val snapZoneRectsInStage = remember { mutableStateMapOf<Pair<String, Int>, Rect>() }
        var stageOriginInRoot by remember { mutableStateOf(Offset.Zero) }
        var stageBoundsInLocal by remember { mutableStateOf<Rect?>(null) }

        fun commitDividerResizeSmoothly(
            targetTree: BspNode,
            divider: BspDividerSpec,
            affectedIds: Set<String>,
            finalRatio: Float,
            changed: Boolean,
        ) {
            val clipL = if (divider.parentWidthDp > 1f) divider.parentLeftDp else 0f
            val clipT = if (divider.parentHeightDp > 1f) divider.parentTopDp else 0f
            val clipW = if (divider.parentWidthDp > 1f) divider.parentWidthDp else stageW
            val clipH = if (divider.parentHeightDp > 1f) divider.parentHeightDp else stageH

            if (!changed) {
                activeDividerDrag = null
                settlingOverlay = null
                settlingJob?.cancel()
                settlingJob = scope.launch {
                    delay(240L)
                    if (activeDividerDrag == null && settlingOverlay == null && !showTransitionMask) {
                        resizeSnapshots.clear()
                    }
                }
                return
            }

            val finalBoxes = computeBspLayout(
                root = targetTree,
                stageWidthDp = stageW,
                stageHeightDp = stageH,
                dividerThicknessDp = Mode2TilingSessionState.MODE2_DIVIDER_THICKNESS_DP,
                limitsBySlot = stageLimits,
            ).boxes.filter { it.slotId in affectedIds }

            val pctA = (finalRatio * 100f).roundToInt().coerceIn(1, 99)
            // 零帧间隙接管 activeDividerDrag，保持最终尺寸的实时截图直到新分辨率首帧真正提交
            settlingOverlay = SeamlessResizeOverlaySnapshot(
                boxes = finalBoxes,
                clipLeftDp = clipL,
                clipTopDp = clipT,
                clipWidthDp = clipW,
                clipHeightDp = clipH,
                isDragging = false,
                dragProgress = 0.35f,
                hitBoundary = false,
                ratioPercentA = pctA,
                snappedLabel = null,
            )
            activeDividerDrag = null

            val preSeq = OneStepSlotSnapshotRegistry.currentFrameSeq()
            session.bspRoot = targetTree
            val resizedTargets = session.syncAllSlotViewports(
                density = density,
                stageWidthDp = stageW,
                stageHeightDp = stageH,
                hostWidthPx = hostWidthPx,
                hostHeightPx = hostHeightPx,
                hostDpi = hostDpi,
                vdController = vdController,
                limitsBySlot = stageLimits,
            )

            settlingJob?.cancel()
            settlingJob = scope.launch {
                OneStepSlotSnapshotRegistry.awaitFreshFramesAfterResize(
                    expectedSizes = resizedTargets,
                    sinceSeq = preSeq,
                    minHoldMs = 100L,
                    maxTimeoutMs = 440L,
                )
                settlingOverlay = null
                // 等待淡出动画彻底播完后再回收截图，防止交叉溶解中途突然变黑
                delay(260L)
                if (activeDividerDrag == null && settlingOverlay == null && !showTransitionMask) {
                    resizeSnapshots.clear()
                    lastRenderedOverlay = null
                }
            }
        }

        val snapTemplates = remember(activeLayout.boxes.size, isPortraitHost) {
            win11SnapTemplatesFor(activeLayout.boxes.size, isPortraitHost)
        }

        // 下半屏打字智能上推偏移（策略 A）：当焦点窗底部被物理软键盘遮挡时，临时平滑抬升舞台
        val focusedBox = activeLayout.boxes.firstOrNull { it.slotId == session.focusedSlotId }
        val imeOverlapDp = if (
            imeVisible &&
            !session.showVirtualProxyInput &&
            !session.hasOverlayOpen() &&
            keyboardMode != WorkspaceKeyboardMode.LOCAL_IME &&
            focusedBox != null
        ) {
            val keyboardTopInStageDp = stageH - (imeBottomDp - bottomSafeDp).value.coerceAtLeast(0f)
            val neededLift = (focusedBox.bottomDp - keyboardTopInStageDp).coerceAtLeast(0f)
            neededLift.coerceAtMost((focusedBox.topDp).coerceAtLeast(0f))
        } else {
            0f
        }
        val animatedImeLiftDp by animateDpAsState(
            targetValue = imeOverlapDp.dp,
            animationSpec = tween(170),
            label = "mode2ImeLift",
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    val b = coords.boundsInRoot()
                    stageOriginInRoot = b.topLeft
                    stageBoundsInLocal = Rect(0f, 0f, b.width, b.height)
                },
        ) {
            // ---- 空态（例如刚点「A-Z 全部应用」进来但还没选应用） ----
            if (activeLayout.boxes.isEmpty() && !session.showAllAppsPicker) {
                Mode2EmptyFallbackView(
                    onOpenDrawer = { session.showAllAppsPicker = true },
                    onOpenControlHub = onOpenControlHub,
                    onExitToDesktop = onExitToDesktop,
                )
            }

            // ---- 1. 活体平铺窗口层（key(slotId) 扁平挂载，零重建不断流） ----
            val isDraggingAnyPane = activePaneDrag != null || activeIndexDrag != null
            activeLayout.boxes.forEach { box ->
                val slot = session.slotsById[box.slotId] ?: return@forEach
                val isFocused = session.focusedSlotId == slot.slotId || activeLayout.boxes.size == 1
                val isBeingDragged = activePaneDrag?.draggedSlotId == slot.slotId
                val isTransferHovered = draggingTransferTargetSlot?.slotId == slot.slotId
                val liftThisPane = if (isFocused && imeOverlapDp > 1f) animatedImeLiftDp else 0.dp
                val paneZ = when {
                    isFocused && imeOverlapDp > 1f -> 14f
                    isFocused -> 4f
                    else -> 2f
                }

                key(slot.slotId) {
                    val slotAspect = Mode2TilingSessionState.resolveSafeSlotAspect(slot.app.packageName, box.isLandscapeBox)
                    val paneOriginX = with(density) { box.leftDp.dp.toPx() }
                    val paneOriginY = with(density) { box.topDp.dp.toPx() }

                    Column(
                        modifier = Modifier
                            .offset(x = box.leftDp.dp, y = (box.topDp.dp - liftThisPane).coerceAtLeast(0.dp))
                            .size(width = box.widthDp.dp, height = box.heightDp.dp)
                            .zIndex(paneZ)
                            .graphicsLayer {
                                alpha = when {
                                    isBeingDragged -> 0.42f
                                    isDraggingAnyPane -> 0.78f
                                    else -> 1f
                                }
                            }
                            .background(Color.Black)
                            .then(
                                when {
                                    isTransferHovered -> Modifier.border(2.dp, Color(0xFF60A5FA))
                                    isFocused && activeLayout.boxes.size > 1 ->
                                        Modifier.border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
                                    else -> Modifier
                                },
                            ),
                    ) {
                        val isThisMaximized = maxSlotId == slot.slotId
                        if (!isThisMaximized) {
                            Mode2PaneTitleBar(
                                slot = slot,
                                paneWidthDp = box.widthDp,
                                isFocused = isFocused,
                                isMaximized = false,
                                canRearrange = activeLayout.boxes.size >= 2,
                            onFocus = {
                                session.markSlotTouched(slot.slotId)
                                vdController.focusSlot(slot.slotId)
                            },
                            onOpenProxyInput = {
                                session.markSlotTouched(slot.slotId)
                                session.proxyInputTargetSlotId = slot.slotId
                                session.showVirtualProxyInput = true
                            },
                            onToggleMaximize = {
                                session.maximizedSlotId = if (maxSlotId == slot.slotId) null else slot.slotId
                                session.markSlotTouched(slot.slotId)
                                session.triggerTransitionMask()
                                session.syncAllSlotViewports(
                                    density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, vdController, stageLimits,
                                )
                            },
                            onOpenTransferShelf = {
                                session.markSlotTouched(slot.slotId)
                                session.showTransferShelf = true
                            },
                            onOpenComboPresets = {
                                session.markSlotTouched(slot.slotId)
                                session.showComboPresetsSheet = true
                            },
                            onEjectNative = {
                                val emptyNow = session.ejectSlotToNative(
                                    context, slot.slotId, vdController, density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, onMessage,
                                )
                                if (emptyNow) onExitToDesktop()
                            },
                            onOpenControlHub = onOpenControlHub,
                            onClose = {
                                val emptyNow = session.closeSlotAndCollapse(
                                    context, slot.slotId, vdController, density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi,
                                )
                                if (emptyNow) onExitToDesktop()
                            },
                            onDragStart = { localPos ->
                                if (activeLayout.boxes.size < 2) return@Mode2PaneTitleBar
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                activePaneDrag = ActivePaneDragState(
                                    draggedSlotId = slot.slotId,
                                    pointerInStagePx = Offset(paneOriginX + localPos.x, paneOriginY + localPos.y),
                                )
                            },
                            onDragBy = { deltaPx ->
                                val cur = activePaneDrag ?: return@Mode2PaneTitleBar
                                val nextPt = cur.pointerInStagePx + deltaPx
                                val nextTarget = resolvePaneDragTarget(
                                    draggedSlotId = cur.draggedSlotId,
                                    pointerInStagePx = nextPt,
                                    density = density,
                                    root = currentRoot,
                                    boxes = activeLayout.boxes,
                                    snapTemplates = snapTemplates,
                                    snapZoneRects = snapZoneRectsInStage,
                                    stageWidthDp = stageW,
                                    stageHeightDp = stageH,
                                )
                                if (nextTarget != cur.dropTarget && nextTarget != null) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                activePaneDrag = cur.copy(pointerInStagePx = nextPt, dropTarget = nextTarget)
                            },
                            onDragEnd = { cancelled ->
                                val finished = activePaneDrag
                                activePaneDrag = null
                                if (cancelled || finished == null || currentRoot == null) return@Mode2PaneTitleBar
                                when (val drop = finished.dropTarget) {
                                    is PaneDragDropTarget.Win11SnapZone -> {
                                        val ordered = session.activeSlotIdsInOrder()
                                        val built = applyWin11SnapTemplate(
                                            template = drop.template,
                                            currentOrderedSlotIds = ordered,
                                            draggedSlotId = finished.draggedSlotId,
                                            targetZoneIndex = drop.zoneIndex,
                                        )
                                        if (built != null) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            session.triggerTransitionMask()
                                            session.bspRoot = built
                                            session.markSlotTouched(finished.draggedSlotId)
                                            session.syncAllSlotViewports(
                                                density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, vdController, stageLimits,
                                            )
                                            session.syncSuspendedSummary()
                                        }
                                    }
                                    is PaneDragDropTarget.WindowDock -> {
                                        if (drop.tooSmall) {
                                            onMessage("该方向空间不足，可改为拖至中心互换或使用顶部布局模板")
                                        } else {
                                            val dockRes = bspMoveAndDock(
                                                root = currentRoot,
                                                draggedSlotId = finished.draggedSlotId,
                                                targetSlotId = drop.targetSlotId,
                                                edge = drop.edge,
                                                stageWidthDp = stageW,
                                                stageHeightDp = stageH,
                                                dividerThicknessDp = Mode2TilingSessionState.MODE2_DIVIDER_THICKNESS_DP,
                                            )
                                            if (dockRes is BspDockResult.Applied) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                session.triggerTransitionMask()
                                                session.bspRoot = dockRes.root
                                                session.markSlotTouched(finished.draggedSlotId)
                                                session.syncAllSlotViewports(
                                                    density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, vdController, stageLimits,
                                                )
                                                session.syncSuspendedSummary()
                                            }
                                        }
                                    }
                                    null -> Unit
                                }
                            },
                        )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            OneStepSlotView(
                                controller = vdController,
                                slotId = slot.slotId,
                                aspect = slotAspect,
                                interactive = !isDraggingAnyPane && activeDividerDrag == null && settlingOverlay == null && !session.hasOverlayOpen(),
                                onSlotTouched = {
                                    session.markSlotTouched(slot.slotId)
                                    vdController.focusSlot(slot.slotId)
                                },
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                imeBottomAnchored = isFocused && imeOverlapDp > 1f,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }

            // ---- 1b. 单窗临时全屏放大时，隐藏 32dp 顶栏并在右上角悬浮一颗小巧「还原多窗」胶囊 ----
            if (maxSlotId != null) {
                val totalPaneCount = currentRoot.leafCount().coerceAtLeast(2)
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xCC0F172A),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = overlayCutoutSafeTopDp + 8.dp, end = 12.dp)
                        .zIndex(26f)
                        .border(0.8.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(999.dp))
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(role = Role.Button) {
                            session.maximizedSlotId = null
                            session.triggerTransitionMask()
                            session.syncAllSlotViewports(
                                density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, vdController, stageLimits,
                            )
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.FullscreenExit,
                            contentDescription = "还原多窗",
                            tint = Color(0xFF93C5FD),
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "还原 $totalPaneCount 窗",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // ---- 2. 正在下半屏回复时的顶部一键收起键盘胶囊 ----
            if (imeOverlapDp > 1f && focusedBox != null) {
                val label = session.slotsById[focusedBox.slotId]?.app?.label ?: "应用"
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = overlayCutoutSafeTopDp + 6.dp)
                        .zIndex(24f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f))
                        .clickable(role = Role.Button) { keyboardController?.hide() }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "收起软键盘",
                        tint = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "正在回复「$label」· 点此收起键盘还原分屏",
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // ---- 3a. 预先计算当前活跃的毛玻璃无缝遮罩快照（统一驱动遮罩窗格、子分割线显隐与独立比例胶囊） ----
            val liveOverlaySnapshot: SeamlessResizeOverlaySnapshot? = when {
                activeDividerDrag != null -> {
                    val drag = activeDividerDrag!!
                    // 手动拖动直读 currentRatio（120Hz 0 延迟 1:1 跟手，绝不被高频取消饿死）；
                    // 仅双击自动均分等程序动画使用 dragVisualRatio 缓动插值。
                    val rawVisual = if (drag.isProgrammaticAnimate && dragVisualBranchId == drag.divider.branchId) {
                        dragVisualRatio.value
                    } else {
                        drag.currentRatio
                    }
                    val smoothRatio = rawVisual.coerceIn(drag.divider.minRatio, drag.divider.maxRatio)
                    val previewTree = bspUpdateBranchRatio(drag.baseTree, drag.divider.branchId, smoothRatio)
                        ?: drag.baseTree
                    val previewBoxes = computeBspLayout(
                        root = previewTree,
                        stageWidthDp = stageW,
                        stageHeightDp = stageH,
                        dividerThicknessDp = Mode2TilingSessionState.MODE2_DIVIDER_THICKNESS_DP,
                        limitsBySlot = stageLimits,
                    ).boxes.filter { it.slotId in drag.affectedSlotIds }
                    val clipL = if (drag.divider.parentWidthDp > 1f) drag.divider.parentLeftDp else 0f
                    val clipT = if (drag.divider.parentHeightDp > 1f) drag.divider.parentTopDp else 0f
                    val clipW = if (drag.divider.parentWidthDp > 1f) drag.divider.parentWidthDp else stageW
                    val clipH = if (drag.divider.parentHeightDp > 1f) drag.divider.parentHeightDp else stageH
                    val dragDelta = abs(smoothRatio - drag.initialRatio)
                    val dragIntensity = (dragDelta / 0.08f).coerceIn(0f, 1f)
                    SeamlessResizeOverlaySnapshot(
                        boxes = previewBoxes,
                        clipLeftDp = clipL,
                        clipTopDp = clipT,
                        clipWidthDp = clipW,
                        clipHeightDp = clipH,
                        isDragging = true,
                        dragProgress = dragIntensity,
                        hitBoundary = drag.hitBoundary,
                        ratioPercentA = (smoothRatio * 100f).roundToInt().coerceIn(1, 99),
                        snappedLabel = drag.snappedLabel,
                    )
                }
                settlingOverlay != null -> settlingOverlay
                showTransitionMask -> SeamlessResizeOverlaySnapshot(
                    boxes = activeLayout.boxes,
                    clipLeftDp = 0f,
                    clipTopDp = 0f,
                    clipWidthDp = stageW,
                    clipHeightDp = stageH,
                    isDragging = false,
                    dragProgress = 0.28f,
                    hitBoundary = false,
                    ratioPercentA = null,
                    snappedLabel = null,
                )
                else -> null
            }
            if (liveOverlaySnapshot != null) {
                lastRenderedOverlay = liveOverlaySnapshot
            }

            // ---- 3b. BSP 动态无级分割线层 ----
            // 重要：触控热区始终锚定在 activeLayout.dividers（拖动期热区本身不位移，避免 Compose 相对坐标反馈抵消），
            // 视觉条与毛玻璃遮罩严格共享同一比例值；受影响子树内部的静止子分割线在遮罩期间隐藏，避免旧黑线穿透遮罩。
            if (activeLayout.dividers.isNotEmpty() && !isDraggingAnyPane && maxSlotId == null) {
                activeLayout.dividers.forEach { div ->
                    val activeDragForThis = activeDividerDrag?.takeIf { it.divider.branchId == div.branchId }
                    val isThisDragging = activeDragForThis != null
                    val coveredByMask = !isThisDragging &&
                        liveOverlaySnapshot != null &&
                        div.isCoveredByRect(
                            left = liveOverlaySnapshot.clipLeftDp,
                            top = liveOverlaySnapshot.clipTopDp,
                            width = liveOverlaySnapshot.clipWidthDp,
                            height = liveOverlaySnapshot.clipHeightDp,
                        )
                    val visualDeltaDp = if (activeDragForThis != null) {
                        val effectiveVisual = if (activeDragForThis.isProgrammaticAnimate && dragVisualBranchId == div.branchId) {
                            dragVisualRatio.value
                        } else {
                            activeDragForThis.currentRatio
                        }
                        (effectiveVisual - div.currentRatio) * div.parentUsableSpanDp
                    } else {
                        0f
                    }
                    BspDividerHandle(
                        divider = div,
                        active = isThisDragging,
                        hideVisual = coveredByMask,
                        visualDeltaDp = visualDeltaDp,
                        onDoubleTap = {
                            val root = session.bspRoot ?: return@BspDividerHandle
                            val targetR = if (abs(div.currentRatio - 0.50f) > 0.05f) div.clamp(0.50f) else div.clamp(0.38f)
                            if (abs(targetR - div.currentRatio) < 0.005f) return@BspDividerHandle
                            val updated = bspUpdateBranchRatio(root, div.branchId, targetR) ?: return@BspDividerHandle
                            val affectedIds = bspAffectedLeafIdsForBranch(root, div.branchId)
                            doubleTapAnimJob?.cancel()
                            settlingJob?.cancel()
                            val wasSettling = settlingOverlay != null
                            settlingOverlay = null
                            if (!wasSettling) {
                                captureSnapshotsForSlots(affectedIds)
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            dragVisualBranchId = null
                            activeDividerDrag = ActiveBspDividerDrag(
                                divider = div,
                                baseTree = root,
                                affectedSlotIds = affectedIds,
                                initialRatio = div.currentRatio,
                                rawRatio = targetR,
                                currentRatio = targetR,
                                isProgrammaticAnimate = true,
                                snappedLabel = if (abs(targetR - 0.50f) <= 0.015f) "50% 均分" else "推荐比例",
                            )
                            doubleTapAnimJob = scope.launch {
                                dragVisualRatio.snapTo(div.currentRatio)
                                dragVisualBranchId = div.branchId
                                dragVisualRatio.animateTo(
                                    targetValue = targetR,
                                    animationSpec = tween(durationMillis = 190, easing = CalmDecelerateEasing),
                                )
                                commitDividerResizeSmoothly(
                                    targetTree = updated,
                                    divider = div,
                                    affectedIds = affectedIds,
                                    finalRatio = targetR,
                                    changed = true,
                                )
                            }
                        },
                        onDragStart = {
                            val root = session.bspRoot ?: return@BspDividerHandle
                            doubleTapAnimJob?.cancel()
                            settlingJob?.cancel()
                            val wasSettling = settlingOverlay != null
                            settlingOverlay = null
                            val affectedIds = bspAffectedLeafIdsForBranch(root, div.branchId)
                            if (!wasSettling) {
                                captureSnapshotsForSlots(affectedIds)
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            dragVisualBranchId = null
                            activeDividerDrag = ActiveBspDividerDrag(
                                divider = div,
                                baseTree = root,
                                affectedSlotIds = affectedIds,
                                initialRatio = div.currentRatio,
                                rawRatio = div.currentRatio,
                                currentRatio = div.currentRatio,
                            )
                        },
                        onDragDeltaPx = { deltaPx ->
                            val cur = activeDividerDrag ?: return@BspDividerHandle
                            if (cur.isProgrammaticAnimate) return@BspDividerHandle
                            val deltaDp = with(density) { deltaPx.toDp().value }
                            val step = cur.divider.computeDragStep(
                                prevUnclampedRatio = cur.rawRatio,
                                deltaDp = deltaDp,
                                snapThreshold = 0.014f,
                            )
                            if (step.hitBoundary && !cur.hitBoundary) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            } else if (step.isSnapped && cur.snappedLabel == null) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            val hint = when {
                                step.hitBoundary -> "已达应用限度"
                                step.isSnapped && abs(step.finalRatio - 0.50f) <= 0.015f -> "50% 均分"
                                step.isSnapped -> "推荐比例"
                                else -> null
                            }
                            activeDividerDrag = cur.copy(
                                rawRatio = step.unclampedRatio,
                                currentRatio = step.finalRatio,
                                hitBoundary = step.hitBoundary,
                                snappedLabel = hint,
                            )
                        },
                        onDragEnd = {
                            val finished = activeDividerDrag ?: return@BspDividerHandle
                            if (finished.isProgrammaticAnimate) return@BspDividerHandle
                            val finalRatio = finished.currentRatio
                            val changed = abs(finalRatio - finished.initialRatio) >= 0.003f
                            val committedTree = bspUpdateBranchRatio(finished.baseTree, finished.divider.branchId, finalRatio)
                                ?: finished.baseTree
                            commitDividerResizeSmoothly(
                                targetTree = committedTree,
                                divider = finished.divider,
                                affectedIds = finished.affectedSlotIds,
                                finalRatio = finalRatio,
                                changed = changed,
                            )
                        },
                        modifier = Modifier.zIndex(
                            when {
                                isThisDragging -> 23f
                                coveredByMask -> 19f
                                else -> 21f
                            },
                        ),
                    )
                }
            }

            // ---- 4. 局部毛玻璃无缝过渡层（未受影响窗格继续实时播放，松手等新帧就绪后柔和溶解淡出） ----
            AnimatedVisibility(
                visible = liveOverlaySnapshot != null,
                enter = fadeIn(tween(durationMillis = 90, easing = CalmDecelerateEasing)),
                exit = fadeOut(tween(durationMillis = 220, easing = CalmDecelerateEasing)),
                label = "mode2SeamlessResizeMask",
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(20f),
            ) {
                val snap = liveOverlaySnapshot ?: lastRenderedOverlay
                if (snap != null) {
                    Mode2SeamlessResizeOverlay(
                        overlay = snap,
                        slotsById = session.slotsById,
                        focusedSlotId = session.focusedSlotId,
                        snapshots = resizeSnapshots,
                    )
                }
            }

            // ---- 4b. 居中柔和比例胶囊（置于 zIndex=24f 高于拖动线 zIndex=23f，绝不被 50% 处的分割线划穿） ----
            val ratioOverlay = liveOverlaySnapshot ?: lastRenderedOverlay
            if (ratioOverlay != null) {
                Mode2ResizeRatioPillOverlay(
                    overlay = ratioOverlay,
                    visible = liveOverlaySnapshot?.isDragging == true && liveOverlaySnapshot.ratioPercentA != null,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(24f),
                )
            }

            // ---- 5. 长按应用栏拖动三合一重排浮层（顶部 Win11 Snap 拓扑条 + 预览框 + 跟手浮卡） ----
            val dragState = activePaneDrag
            if (dragState != null) {
                Mode2PaneDragOverlay(
                    dragState = dragState,
                    draggedSlot = session.slotsById[dragState.draggedSlotId],
                    slotsById = session.slotsById,
                    snapTemplates = snapTemplates,
                    stageWidthDp = stageW,
                    stageHeightDp = stageH,
                    topSafeBarPaddingDp = overlayCutoutSafeTopDp,
                    stageOriginInRoot = stageOriginInRoot,
                    onUpdateSnapZoneRect = { key, rect -> snapZoneRectsInStage[key] = rect },
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(28f),
                )
            }

            // ---- 5b. 从全局侧滑索引直接拖入窗口定向替换 / 四边切分预览浮层 ----
            val indexDrag = activeIndexDrag
            if (indexDrag != null) {
                Mode2IndexIconDragOverlay(
                    dragState = indexDrag,
                    slotsById = session.slotsById,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(29f),
                )
            }

            // ---- 6. 舞台内统一使用原版边缘侧滑 A–Z 高斯波浪字母索引（支持轻点追加 & 拖拽到指定窗定向替换/切分） ----
            GlobalEdgeAppIndexOverlay(
                enabled = activeLayout.boxes.isNotEmpty(),
                side = edgeIndexSide,
                suppressed = activePaneDrag != null ||
                    activeDividerDrag != null ||
                    session.hasOverlayOpen(),
                hostBounds = stageBoundsInLocal,
                topInset = Mode2TilingSessionState.MODE2_TOP_BAR_HEIGHT_DP.dp,
                apps = visibleApps,
                activePackages = session.slotsById.values.map { it.app.appKey }.toSet(),
                onActiveChange = { edgeIndexActive = it },
                onLaunchInMain = { app ->
                    session.addOrFocusApp(
                        context = context,
                        app = app,
                        shizukuStatus = shizukuStatus,
                        nativeDirectSet = nativeDirectSet,
                        vdController = vdController,
                        density = density,
                        stageWidthDp = stageW,
                        stageHeightDp = stageH,
                        hostWidthPx = hostWidthPx,
                        hostHeightPx = hostHeightPx,
                        hostDpi = hostDpi,
                        isPortraitHost = isPortraitHost,
                        maxPanes = maxPanes,
                        autoReplaceOldest = autoReplaceOldest,
                        onOpenShizukuGuide = onOpenShizukuGuide,
                        onMessage = onMessage,
                    )
                },
                onLaunchInSide = { app ->
                    val targetId = session.focusedSlotId?.takeIf { session.slotsById.containsKey(it) }
                        ?: session.activeSlotIdsInOrder().firstOrNull()
                    if (targetId != null) {
                        session.replaceSlotApp(
                            context, targetId, app, vdController, density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, onMessage = onMessage,
                        )
                    } else {
                        session.addOrFocusApp(
                            context, app, shizukuStatus, nativeDirectSet, vdController, density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi,
                            isPortraitHost, maxPanes, autoReplaceOldest, onOpenShizukuGuide = onOpenShizukuGuide, onMessage = onMessage,
                        )
                    }
                },
                showIdleVisualBar = true,
                pinnedHintText = "轻点追加 · 拖至窗口替换/切分",
                onIconDragStart = { app, pointerInRoot ->
                    val ptInStage = pointerInRoot - stageOriginInRoot
                    val target = resolveIndexIconDropTarget(
                        pointerInStagePx = ptInStage,
                        density = density,
                        root = currentRoot,
                        boxes = activeLayout.boxes,
                        stageWidthDp = stageW,
                        stageHeightDp = stageH,
                    )
                    activeIndexDrag = ActiveIndexIconDragState(
                        app = app,
                        pointerInStagePx = ptInStage,
                        dropTarget = target,
                    )
                },
                onIconDragMove = { app, pointerInRoot ->
                    val ptInStage = pointerInRoot - stageOriginInRoot
                    val prev = activeIndexDrag
                    val target = resolveIndexIconDropTarget(
                        pointerInStagePx = ptInStage,
                        density = density,
                        root = currentRoot,
                        boxes = activeLayout.boxes,
                        stageWidthDp = stageW,
                        stageHeightDp = stageH,
                    )
                    if (target != prev?.dropTarget && target != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    activeIndexDrag = ActiveIndexIconDragState(
                        app = app,
                        pointerInStagePx = ptInStage,
                        dropTarget = target,
                    )
                },
                onIconDragEnd = { app, pointerInRoot, cancelled ->
                    val finished = activeIndexDrag
                    activeIndexDrag = null
                    if (cancelled) return@GlobalEdgeAppIndexOverlay
                    val ptInStage = pointerInRoot - stageOriginInRoot
                    val drop = finished?.dropTarget ?: resolveIndexIconDropTarget(
                        pointerInStagePx = ptInStage,
                        density = density,
                        root = currentRoot,
                        boxes = activeLayout.boxes,
                        stageWidthDp = stageW,
                        stageHeightDp = stageH,
                    )
                    if (drop != null) {
                        if (drop.tooSmall) {
                            onMessage("该方向空间不足，可改为拖至窗口中心直接替换")
                        } else {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            session.insertAppAtTargetEdge(
                                context = context,
                                app = app,
                                targetSlotId = drop.targetSlotId,
                                edge = drop.edge,
                                shizukuStatus = shizukuStatus,
                                nativeDirectSet = nativeDirectSet,
                                vdController = vdController,
                                density = density,
                                stageWidthDp = stageW,
                                stageHeightDp = stageH,
                                hostWidthPx = hostWidthPx,
                                hostHeightPx = hostHeightPx,
                                hostDpi = hostDpi,
                                maxPanes = maxPanes,
                                autoReplaceOldest = autoReplaceOldest,
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                onMessage = onMessage,
                            )
                        }
                    } else {
                        session.addOrFocusApp(
                            context = context,
                            app = app,
                            shizukuStatus = shizukuStatus,
                            nativeDirectSet = nativeDirectSet,
                            vdController = vdController,
                            density = density,
                            stageWidthDp = stageW,
                            stageHeightDp = stageH,
                            hostWidthPx = hostWidthPx,
                            hostHeightPx = hostHeightPx,
                            hostDpi = hostDpi,
                            isPortraitHost = isPortraitHost,
                            maxPanes = maxPanes,
                            autoReplaceOldest = autoReplaceOldest,
                            onOpenShizukuGuide = onOpenShizukuGuide,
                            onMessage = onMessage,
                        )
                    }
                },
                modifier = Modifier.zIndex(25f),
            )

            // ---- 8. 全量 A–Z 可搜索应用面板 ----
            if (session.showAllAppsPicker) {
                val pairNative = session.pendingPairNativeTask
                Mode2AllAppsPickerOverlay(
                    title = if (pairNative != null) "选择应用与「${pairNative.label}」双窗分屏" else "A–Z 全部应用 · 点选追加分屏",
                    allApps = visibleApps,
                    runningAppKeys = session.slotsById.values.map { it.app.appKey }.toSet(),
                    onPick = { app ->
                        session.showAllAppsPicker = false
                        session.pendingPairNativeTask = null
                        if (pairNative != null) {
                            val nativeInstalled = allApps.firstOrNull {
                                it.packageName == pairNative.packageName && it.userId == pairNative.userId
                            } ?: InstalledLauncherApp(
                                packageName = pairNative.packageName,
                                activityName = pairNative.activityName,
                                label = pairNative.label,
                                categoryScore = 10,
                                userId = pairNative.userId,
                            )
                            session.launchNativeSplitPair(
                                context, nativeInstalled, app, shizukuStatus, nativeDirectSet, vdController, density,
                                stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, isPortraitHost, onOpenShizukuGuide, onMessage,
                            )
                        } else if (!session.hasActivePanes) {
                            ShellSettings.recordOneStepMode2RecentApp(context, app.appKey)
                            launchOnNativeDisplay(context, app.toHostTarget())
                        } else {
                            session.addOrFocusApp(
                                context, app, shizukuStatus, nativeDirectSet, vdController, density,
                                stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, isPortraitHost,
                                maxPanes, autoReplaceOldest, onOpenShizukuGuide = onOpenShizukuGuide, onMessage = onMessage,
                            )
                        }
                    },
                    onDismiss = {
                        session.showAllAppsPicker = false
                        session.pendingPairNativeTask = null
                        if (!session.hasActivePanes) onExitToDesktop()
                    },
                    modifier = Modifier.zIndex(35f),
                )
            }

            // ---- 9. 满窗溢出选格替换蒙层 ----
            val overflowApp = session.pendingOverflowApp
            if (overflowApp != null) {
                Mode2OverflowReplaceOverlay(
                    incomingApp = overflowApp,
                    boxes = activeLayout.boxes,
                    slotsById = session.slotsById,
                    onReplaceSlot = { victimId ->
                        session.pendingOverflowApp = null
                        session.replaceSlotApp(
                            context, victimId, overflowApp, vdController, density, stageW, stageH, hostWidthPx, hostHeightPx, hostDpi, onMessage = onMessage,
                        )
                    },
                    onDismiss = { session.pendingOverflowApp = null },
                    modifier = Modifier.zIndex(36f),
                )
            }

            // ---- 11. 悬浮虚拟代理输入框（策略 B：看视频零遮挡回复） ----
            AnimatedVisibility(
                visible = session.showVirtualProxyInput && !session.showQuickDrawer && !session.showAllAppsPicker,
                enter = fadeIn(tween(140)) + slideInVertically(tween(170)) { it / 2 },
                exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { it / 2 },
                label = "mode2ProxyInput",
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(34f),
            ) {
                val targets = session.activeSlotsInOrder()
                VirtualProxyInputOverlay(
                    targets = targets,
                    selectedSlotId = session.proxyInputTargetSlotId ?: session.focusedSlotId ?: targets.firstOrNull()?.slotId,
                    onSelectTarget = { sid ->
                        session.proxyInputTargetSlotId = sid
                        session.markSlotTouched(sid)
                        vdController.focusSlot(sid)
                    },
                    showFloatKeyboardHint = !ShellSettings.oneStepProxyInputFloatHintDismissed(context),
                    onDismissFloatKeyboardHint = {
                        ShellSettings.setOneStepProxyInputFloatHintDismissed(context, true)
                    },
                    onSendText = { targetId, textContent, sendEnter ->
                        scope.launch {
                            val ok = deliverProxyTextToSlot(context, vdController, targetId, textContent, sendEnter)
                            if (!ok) {
                                onMessage("回传失败：请先点一下目标窗口内的输入框")
                            }
                        }
                    },
                    onClose = { session.showVirtualProxyInput = false },
                )
            }

            // ---- 11b. 一步中转匣（跨窗口拖放发图/文件/剪贴板，与模式一完全共用底层仓库） ----
            AnimatedVisibility(
                visible = session.showTransferShelf && !session.showAllAppsPicker && !session.showComboPresetsSheet,
                enter = fadeIn(tween(140)) + slideInVertically(tween(170)) { it / 2 },
                exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { it / 2 },
                label = "mode2TransferShelf",
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(34f),
            ) {
                val activeTargets = session.activeSlotsInOrder()
                val captureSource = session.focusedSlotId?.let { session.slotsById[it] } ?: activeTargets.firstOrNull()
                OneStepTransferOverlay(
                    activeTab = transferTab,
                    onSelectTab = { transferTab = it },
                    recentImages = recentImages,
                    recentFiles = recentFiles,
                    clipboardItems = clipboardHistoryItems,
                    sharedItems = transferItems,
                    hasMediaPermission = hasMediaPermission,
                    canCaptureCurrentScreen = captureSource != null,
                    activeTargets = activeTargets,
                    onRequestMediaPermission = {
                        scope.launch {
                            if (shizukuStatus == ShizukuStatus.READY) {
                                val permCmd = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    "/system/bin/pm grant ${context.packageName} ${Manifest.permission.READ_MEDIA_IMAGES}"
                                } else {
                                    "/system/bin/pm grant ${context.packageName} ${Manifest.permission.READ_EXTERNAL_STORAGE}"
                                }
                                vdController.execShellBounded(permCmd)
                                hasMediaPermission = OneStepTransferRepository.hasMediaReadPermission(context)
                            }
                            if (!hasMediaPermission) {
                                val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                    arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
                                } else {
                                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                                }
                                requestMediaPermissionLauncher.launch(perms)
                            }
                        }
                    },
                    onCaptureCurrentScreen = {
                        val src = captureSource ?: return@OneStepTransferOverlay
                        val bmp = OneStepSlotSnapshotRegistry.captureBitmap(src.slotId)
                        if (bmp == null) {
                            onMessage("当前窗口暂无可抓取画面")
                        } else {
                            scope.launch {
                                val item = OneStepTransferRepository.importBitmapSnapshot(context, bmp, src.app.label)
                                if (item != null) {
                                    transferTab = TransferShelfTab.SHARED
                                    onMessage("已抓取「${src.app.label}」画面，按住卡片可拖给任意窗口")
                                }
                            }
                        }
                    },
                    onPickImages = { pickImagesLauncher.launch("image/*") },
                    onPickFiles = { pickFilesLauncher.launch(arrayOf("*/*")) },
                    onRefreshClipboard = {
                        scope.launch {
                            val imported = OneStepTransferRepository.captureClipboardIfChangedAsync(context)
                            onMessage(if (imported != null) "已读取剪贴板「${imported.title}」" else "剪贴板为空")
                        }
                    },
                    onRemoveItem = { id -> OneStepTransferRepository.remove(context, id) },
                    onClearAll = { OneStepTransferRepository.clearAll(context) },
                    onClose = { session.showTransferShelf = false },
                    onQuickDeliver = { item, slot, pasteDirectly ->
                        scope.launch {
                            val (_, msg) = deliverTransferItemToSlot(
                                context = context,
                                item = item,
                                targetApp = slot.app,
                                targetSlotId = slot.slotId,
                                vdController = vdController,
                                pasteTextDirectly = pasteDirectly,
                            )
                            onMessage(msg)
                        }
                    },
                    onDragStart = { item, posInRoot ->
                        val localPos = posInRoot - stageOriginInRoot
                        draggingTransferItem = item
                        draggingTransferPosInStage = localPos
                        draggingTransferTargetSlot = resolveTransferSlotAtPoint(
                            pointerInStagePx = localPos,
                            density = density,
                            boxes = activeLayout.boxes,
                            slotsById = session.slotsById,
                        )
                    },
                    onDragMove = { posInRoot ->
                        val localPos = posInRoot - stageOriginInRoot
                        draggingTransferPosInStage = localPos
                        draggingTransferTargetSlot = resolveTransferSlotAtPoint(
                            pointerInStagePx = localPos,
                            density = density,
                            boxes = activeLayout.boxes,
                            slotsById = session.slotsById,
                        )
                    },
                    onDragEnd = { item, posInRoot ->
                        val localPos = posInRoot - stageOriginInRoot
                        val targetSlot = draggingTransferTargetSlot ?: resolveTransferSlotAtPoint(
                            pointerInStagePx = localPos,
                            density = density,
                            boxes = activeLayout.boxes,
                            slotsById = session.slotsById,
                        )
                        draggingTransferItem = null
                        draggingTransferTargetSlot = null
                        if (posInRoot.x >= 0f && posInRoot.y >= 0f && targetSlot != null) {
                            scope.launch {
                                val (_, msg) = deliverTransferItemToSlot(
                                    context = context,
                                    item = item,
                                    targetApp = targetSlot.app,
                                    targetSlotId = targetSlot.slotId,
                                    vdController = vdController,
                                    pasteTextDirectly = item.kind == TransferItemKind.TEXT,
                                )
                                onMessage(msg)
                            }
                        }
                    },
                )
            }

            // ---- 11c. 中转卡片跟手浮标 ----
            val activeTransferGhost = draggingTransferItem
            if (activeTransferGhost != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(40f),
                ) {
                    TransferDragGhost(
                        item = activeTransferGhost,
                        positionProvider = { draggingTransferPosInStage },
                        targetLabel = draggingTransferTargetSlot?.app?.label,
                    )
                }
            }

            // ---- 11d. 多窗组合预设保存与一键加载弹窗 ----
            if (session.showComboPresetsSheet) {
                Mode2ComboPresetsSheet(
                    canSaveCurrent = session.activeSlotsInOrder().size >= 2,
                    defaultSaveName = session.activeSlotsInOrder().take(3).joinToString(" + ") { it.app.label } +
                        if (session.activeSlotsInOrder().size > 3) " 等${session.activeSlotsInOrder().size}窗" else "",
                    mode2Presets = savedMode2Presets,
                    mode1Presets = savedMode1Presets,
                    allApps = allApps,
                    onSaveCurrent = { customName ->
                        val built = session.buildCurrentComboPreset(customName)
                        if (built == null) {
                            onMessage("至少打开 2 个窗口才能保存多窗组合")
                        } else {
                            val updated = listOf(built) + savedMode2Presets.filterNot { it.id == built.id }
                            ShellSettings.setOneStepMode2ComboPresets(context, updated.map { it.serialize() })
                            savedMode2Presets = updated
                            onMessage("已保存组合「${built.name}」")
                        }
                    },
                    onLaunchMode2Preset = { preset ->
                        session.showComboPresetsSheet = false
                        val tree = deserializeBspTreeOfAppKeys(preset.serializedTree)
                        if (tree != null) {
                            session.launchBspAppKeyTree(
                                appKeyTree = tree,
                                presetName = preset.name,
                                context = context,
                                allApps = allApps,
                                shizukuStatus = shizukuStatus,
                                nativeDirectSet = nativeDirectSet,
                                vdController = vdController,
                                density = density,
                                stageWidthDp = stageW,
                                stageHeightDp = stageH,
                                hostWidthPx = hostWidthPx,
                                hostHeightPx = hostHeightPx,
                                hostDpi = hostDpi,
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                onMessage = onMessage,
                            )
                        }
                    },
                    onDeleteMode2Preset = { presetId ->
                        val updated = savedMode2Presets.filterNot { it.id == presetId }
                        ShellSettings.setOneStepMode2ComboPresets(context, updated.map { it.serialize() })
                        savedMode2Presets = updated
                        onMessage("已删除组合预设")
                    },
                    onLaunchMode1Preset = { preset ->
                        session.showComboPresetsSheet = false
                        val tree = workspaceComboPresetToBspAppKeyTree(preset)
                        if (tree != null) {
                            session.launchBspAppKeyTree(
                                appKeyTree = tree,
                                presetName = preset.name,
                                context = context,
                                allApps = allApps,
                                shizukuStatus = shizukuStatus,
                                nativeDirectSet = nativeDirectSet,
                                vdController = vdController,
                                density = density,
                                stageWidthDp = stageW,
                                stageHeightDp = stageH,
                                hostWidthPx = hostWidthPx,
                                hostHeightPx = hostHeightPx,
                                hostDpi = hostDpi,
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                onMessage = onMessage,
                            )
                        }
                    },
                    onDismiss = { session.showComboPresetsSheet = false },
                    modifier = Modifier.zIndex(37f),
                )
            }

            // ---- 12. 根页面双按返回防误关轻提示 ----
            AnimatedVisibility(
                visible = rootBackHintText != null,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
                    .zIndex(38f),
            ) {
                rootBackHintText?.let { tip ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f),
                        shadowElevation = 10.dp,
                    ) {
                        Text(
                            text = tip,
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Mode2PaneTitleBar(
    slot: WorkspaceSlotItem,
    paneWidthDp: Float,
    isFocused: Boolean,
    isMaximized: Boolean,
    canRearrange: Boolean,
    onFocus: () -> Unit,
    onOpenProxyInput: () -> Unit,
    onToggleMaximize: () -> Unit,
    onOpenTransferShelf: () -> Unit,
    onOpenComboPresets: () -> Unit,
    onEjectNative: () -> Unit,
    onOpenControlHub: () -> Unit,
    onClose: () -> Unit,
    onDragStart: (Offset) -> Unit,
    onDragBy: (Offset) -> Unit,
    onDragEnd: (cancelled: Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isNarrow = paneWidthDp < 260f
    var menuExpanded by remember { mutableStateOf(false) }

    val curOnDragStart by rememberUpdatedState(onDragStart)
    val curOnDragBy by rememberUpdatedState(onDragBy)
    val curOnDragEnd by rememberUpdatedState(onDragEnd)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(Mode2TilingSessionState.MODE2_TOP_BAR_HEIGHT_DP.dp)
            .background(if (isFocused) Color(0xFF1B2740) else Color(0xFF111827))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // 左侧图标与应用名区域：取消居中横线，直接长按图标/标题区即可拖动重排
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .semantics {
                    contentDescription = if (canRearrange) {
                        "${slot.app.label} 图标与标题，长按即可拖动互换位置或贴边分屏"
                    } else {
                        "${slot.app.label} 标题栏"
                    }
                }
                .pointerInput(slot.slotId, canRearrange) {
                    detectTapGestures(onTap = { onFocus() })
                }
                .then(
                    if (canRearrange) {
                        Modifier.pointerInput(slot.slotId) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { startOffset -> curOnDragStart(startOffset) },
                                onDragEnd = { curOnDragEnd(false) },
                                onDragCancel = { curOnDragEnd(true) },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    curOnDragBy(dragAmount)
                                },
                            )
                        }
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 2.dp),
        ) {
            if (isFocused) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(scheme.primary),
                )
            }
            val iconBmp = rememberAppIcon(slot.app.packageName, slot.app.activityName, slot.app.userId)
            if (iconBmp != null) {
                Image(
                    bitmap = iconBmp,
                    contentDescription = null,
                    modifier = Modifier
                        .size(16.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
            }
            Text(
                text = slot.app.label,
                color = scheme.onSurface,
                fontSize = if (isNarrow) 10.5.sp else 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }

        // 右侧精简功能按钮区（系统侧滑手势负责返回，无需在顶栏占位置放左箭头）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            if (!isNarrow) {
                PaneBarIconButton(
                    icon = Icons.Default.Keyboard,
                    contentDesc = "虚拟代理输入框",
                    tint = scheme.primary,
                    onClick = onOpenProxyInput,
                )
                PaneBarIconButton(
                    icon = if (isMaximized) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                    contentDesc = if (isMaximized) "还原多窗" else "放大单窗",
                    tint = scheme.secondary,
                    onClick = onToggleMaximize,
                )
            }
            Box {
                PaneBarIconButton(
                    icon = Icons.Default.MoreHoriz,
                    contentDesc = "更多操作",
                    tint = scheme.onSurfaceVariant,
                    onClick = { menuExpanded = true },
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = Color(0xFF162033),
                ) {
                    if (isNarrow) {
                        DropdownMenuItem(
                            text = { Text("虚拟代理输入框", color = Color.White, fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Keyboard, null, tint = scheme.primary, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                menuExpanded = false
                                onOpenProxyInput()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(if (isMaximized) "还原多窗" else "单窗放大", color = Color.White, fontSize = 13.sp) },
                            leadingIcon = { Icon(if (isMaximized) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, null, tint = scheme.secondary, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                menuExpanded = false
                                onToggleMaximize()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("一步中转匣（发图/文件/剪贴板）", color = Color.White, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.AttachFile, null, tint = Color(0xFF93C5FD), modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onOpenTransferShelf()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("保存 / 加载多窗组合", color = Color.White, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Bookmarks, null, tint = Color(0xFFA7F3D0), modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onOpenComboPresets()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("切回原生全屏", color = Color.White, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onEjectNative()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("模式控制中心与设置", color = Color.White, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Settings, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onOpenControlHub()
                        },
                    )
                }
            }
            PaneBarIconButton(
                icon = Icons.Default.Close,
                contentDesc = "关闭窗口",
                tint = Color(0xFFFCA5A5),
                onClick = onClose,
            )
        }
    }
}

@Composable
private fun PaneBarIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDesc: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = 30.dp, height = 30.dp)
            .clip(RoundedCornerShape(7.dp))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
    }
}

private fun resolveTransferSlotAtPoint(
    pointerInStagePx: Offset,
    density: androidx.compose.ui.unit.Density,
    boxes: List<BspPaneBoxDp>,
    slotsById: Map<String, WorkspaceSlotItem>,
): WorkspaceSlotItem? {
    val pxDpX = with(density) { pointerInStagePx.x.toDp().value }
    val pxDpY = with(density) { pointerInStagePx.y.toDp().value }
    val box = boxes.firstOrNull { b ->
        pxDpX >= b.leftDp && pxDpX <= b.rightDp && pxDpY >= b.topDp && pxDpY <= b.bottomDp
    } ?: return null
    return slotsById[box.slotId]
}

private fun resolveIndexIconDropTarget(
    pointerInStagePx: Offset,
    density: androidx.compose.ui.unit.Density,
    root: BspNode?,
    boxes: List<BspPaneBoxDp>,
    stageWidthDp: Float,
    stageHeightDp: Float,
): PaneDragDropTarget.WindowDock? {
    val pxDpX = with(density) { pointerInStagePx.x.toDp().value }
    val pxDpY = with(density) { pointerInStagePx.y.toDp().value }
    val hitBox = boxes.firstOrNull { b ->
        pxDpX >= b.leftDp && pxDpX <= b.rightDp && pxDpY >= b.topDp && pxDpY <= b.bottomDp
    } ?: return null

    val edge = resolveDockEdgeInRect(
        pointX = pxDpX,
        pointY = pxDpY,
        left = hitBox.leftDp,
        top = hitBox.topDp,
        width = hitBox.widthDp,
        height = hitBox.heightDp,
    )
    val preview = when (edge) {
        BspDockEdge.CENTER -> hitBox
        BspDockEdge.TOP -> hitBox.copy(heightDp = hitBox.heightDp * 0.5f)
        BspDockEdge.BOTTOM -> hitBox.copy(topDp = hitBox.topDp + hitBox.heightDp * 0.5f, heightDp = hitBox.heightDp * 0.5f)
        BspDockEdge.LEFT -> hitBox.copy(widthDp = hitBox.widthDp * 0.5f)
        BspDockEdge.RIGHT -> hitBox.copy(leftDp = hitBox.leftDp + hitBox.widthDp * 0.5f, widthDp = hitBox.widthDp * 0.5f)
    }
    val tooSmall = if (edge == BspDockEdge.CENTER || root == null) {
        false
    } else {
        bspInsertAtEdge(
            root = root,
            newSlotId = "__preview_new__",
            targetSlotId = hitBox.slotId,
            edge = edge,
            stageWidthDp = stageWidthDp,
            stageHeightDp = stageHeightDp,
            dividerThicknessDp = Mode2TilingSessionState.MODE2_DIVIDER_THICKNESS_DP,
        ) is BspDockResult.RejectedTooSmall
    }
    return PaneDragDropTarget.WindowDock(
        targetSlotId = hitBox.slotId,
        edge = edge,
        previewBox = preview,
        tooSmall = tooSmall,
    )
}

private fun resolvePaneDragTarget(
    draggedSlotId: String,
    pointerInStagePx: Offset,
    density: androidx.compose.ui.unit.Density,
    root: BspNode?,
    boxes: List<BspPaneBoxDp>,
    snapTemplates: List<Win11SnapTemplate>,
    snapZoneRects: Map<Pair<String, Int>, Rect>,
    stageWidthDp: Float,
    stageHeightDp: Float,
): PaneDragDropTarget? {
    // 1. 优先命中顶部 Win11 Snap 拓扑条
    for (template in snapTemplates) {
        for (idx in template.previewZones.indices) {
            val rect = snapZoneRects[template.id to idx] ?: continue
            if (rect.inflate(4f).contains(pointerInStagePx)) {
                return PaneDragDropTarget.Win11SnapZone(template, idx)
            }
        }
    }

    // 2. 命中其它窗口的中心互换或四边贴靠区
    val pxDpX = with(density) { pointerInStagePx.x.toDp().value }
    val pxDpY = with(density) { pointerInStagePx.y.toDp().value }
    val hitBox = boxes.firstOrNull { b ->
        b.slotId != draggedSlotId &&
            pxDpX >= b.leftDp && pxDpX <= b.rightDp &&
            pxDpY >= b.topDp && pxDpY <= b.bottomDp
    } ?: return null

    val edge = resolveDockEdgeInRect(
        pointX = pxDpX,
        pointY = pxDpY,
        left = hitBox.leftDp,
        top = hitBox.topDp,
        width = hitBox.widthDp,
        height = hitBox.heightDp,
    )
    val previewBox = when (edge) {
        BspDockEdge.CENTER -> hitBox
        BspDockEdge.TOP -> hitBox.copy(heightDp = hitBox.heightDp * 0.48f)
        BspDockEdge.BOTTOM -> hitBox.copy(topDp = hitBox.topDp + hitBox.heightDp * 0.52f, heightDp = hitBox.heightDp * 0.48f)
        BspDockEdge.LEFT -> hitBox.copy(widthDp = hitBox.widthDp * 0.50f)
        BspDockEdge.RIGHT -> hitBox.copy(leftDp = hitBox.leftDp + hitBox.widthDp * 0.50f, widthDp = hitBox.widthDp * 0.50f)
    }
    val tooSmall = if (edge == BspDockEdge.CENTER || root == null) {
        false
    } else {
        bspMoveAndDock(
            root = root,
            draggedSlotId = draggedSlotId,
            targetSlotId = hitBox.slotId,
            edge = edge,
            stageWidthDp = stageWidthDp,
            stageHeightDp = stageHeightDp,
            dividerThicknessDp = Mode2TilingSessionState.MODE2_DIVIDER_THICKNESS_DP,
        ) is BspDockResult.RejectedTooSmall
    }
    return PaneDragDropTarget.WindowDock(hitBox.slotId, edge, previewBox, tooSmall)
}

@Composable
private fun Mode2PaneDragOverlay(
    dragState: ActivePaneDragState,
    draggedSlot: WorkspaceSlotItem?,
    slotsById: Map<String, WorkspaceSlotItem>,
    snapTemplates: List<Win11SnapTemplate>,
    stageWidthDp: Float,
    stageHeightDp: Float,
    topSafeBarPaddingDp: Dp,
    stageOriginInRoot: Offset,
    onUpdateSnapZoneRect: (Pair<String, Int>, Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier = modifier) {
        // ---- 1. 落点预览轮廓 ----
        when (val target = dragState.dropTarget) {
            is PaneDragDropTarget.WindowDock -> {
                val accent = if (target.tooSmall) Color(0xFFF59E0B) else scheme.primary
                val targetLabel = slotsById[target.targetSlotId]?.app?.label ?: "窗口"
                val hint = when {
                    target.tooSmall -> "空间不足，请拖至中心互换或使用顶部布局"
                    target.edge == BspDockEdge.CENTER -> "与「$targetLabel」互换位置"
                    target.edge == BspDockEdge.TOP -> "停靠在「$targetLabel」上方"
                    target.edge == BspDockEdge.BOTTOM -> "停靠在「$targetLabel」下方"
                    target.edge == BspDockEdge.LEFT -> "停靠在「$targetLabel」左侧"
                    else -> "停靠在「$targetLabel」右侧"
                }
                Box(
                    modifier = Modifier
                        .offset(x = target.previewBox.leftDp.dp, y = target.previewBox.topDp.dp)
                        .size(width = target.previewBox.widthDp.dp, height = target.previewBox.heightDp.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.24f))
                        .border(2.dp, accent, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xE80F172A),
                        modifier = Modifier.border(1.dp, accent.copy(alpha = 0.8f), RoundedCornerShape(999.dp)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (target.edge == BspDockEdge.CENTER) {
                                Icon(Icons.Default.SwapHoriz, null, tint = accent, modifier = Modifier.size(15.dp))
                            }
                            Text(
                                text = hint,
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            is PaneDragDropTarget.Win11SnapZone -> {
                val zone = target.template.previewZones.getOrNull(target.zoneIndex)
                if (zone != null) {
                    val leftDp = stageWidthDp * zone.left
                    val topDp = stageHeightDp * zone.top
                    val widthDp = stageWidthDp * (zone.right - zone.left)
                    val heightDp = stageHeightDp * (zone.bottom - zone.top)
                    Box(
                        modifier = Modifier
                            .offset(x = leftDp.dp, y = topDp.dp)
                            .size(width = widthDp.dp, height = heightDp.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(scheme.primary.copy(alpha = 0.26f))
                            .border(2.dp, scheme.primary, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "${target.template.label} · 放入此区",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0xE80F172A))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            null -> Unit
        }

        // ---- 2. 顶部 Win11 Snap 缩略拓扑条 ----
        if (snapTemplates.isNotEmpty()) {
            val activeSnap = dragState.dropTarget as? PaneDragDropTarget.Win11SnapZone
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xF5111B2E),
                shadowElevation = 18.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = topSafeBarPaddingDp + 8.dp, start = 10.dp, end = 10.dp)
                    .border(1.dp, scheme.primary.copy(alpha = 0.45f), RoundedCornerShape(18.dp)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "拖入顶部 Win11 布局区 · 或拖至任意窗口中心互换 / 边缘停靠",
                        color = Color(0xFFBFDBFE),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        snapTemplates.forEach { template ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(width = 62.dp, height = 46.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF0A1120))
                                        .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
                                        .padding(3.dp),
                                ) {
                                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                        val tw = maxWidth.value
                                        val th = maxHeight.value
                                        template.previewZones.forEachIndexed { idx, z ->
                                            val hovered = activeSnap?.template?.id == template.id && activeSnap.zoneIndex == idx
                                            val gap = 1.5f
                                            val zl = tw * z.left + gap * 0.5f
                                            val zt = th * z.top + gap * 0.5f
                                            val zw = (tw * (z.right - z.left) - gap).coerceAtLeast(8f)
                                            val zh = (th * (z.bottom - z.top) - gap).coerceAtLeast(8f)
                                            Box(
                                                modifier = Modifier
                                                    .offset(x = zl.dp, y = zt.dp)
                                                    .size(width = zw.dp, height = zh.dp)
                                                    .onGloballyPositioned { coords ->
                                                        val b = coords.boundsInRoot()
                                                        onUpdateSnapZoneRect(
                                                            template.id to idx,
                                                            b.translate(-stageOriginInRoot),
                                                        )
                                                    }
                                                    .clip(RoundedCornerShape(3.5.dp))
                                                    .background(
                                                        if (hovered) scheme.primary
                                                        else Color(0xFF283753),
                                                    ),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = template.label,
                                    color = if (activeSnap?.template?.id == template.id) scheme.primary else Color.White.copy(alpha = 0.72f),
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }
        }

        // ---- 3. 跟随手指的轻量浮卡（136×38dp，视野通透不挡手） ----
        if (draggedSlot != null) {
            val density = LocalDensity.current
            val cardW = with(density) { 140.dp.toPx() }
            val cardH = with(density) { 38.dp.toPx() }
            val offsetX = (dragState.pointerInStagePx.x - cardW * 0.5f).roundToInt()
            val offsetY = (dragState.pointerInStagePx.y - cardH * 1.15f).roundToInt()

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xF51E293B),
                shadowElevation = 18.dp,
                modifier = Modifier
                    .offset { IntOffset(offsetX, offsetY) }
                    .border(1.4.dp, scheme.primary, RoundedCornerShape(999.dp)),
            ) {
                Row(
                    modifier = Modifier
                        .height(38.dp)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    val bmp = rememberAppIcon(draggedSlot.app.packageName, draggedSlot.app.activityName, draggedSlot.app.userId)
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = null,
                            modifier = Modifier
                                .size(20.dp)
                                .clip(RoundedCornerShape(5.dp)),
                        )
                    }
                    Text(
                        text = draggedSlot.app.label,
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun BspDividerHandle(
    divider: BspDividerSpec,
    active: Boolean,
    hideVisual: Boolean = false,
    visualDeltaDp: Float,
    onDoubleTap: () -> Unit,
    onDragStart: () -> Unit,
    onDragDeltaPx: (Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val gapDp = Mode2TilingSessionState.MODE2_DIVIDER_THICKNESS_DP
    val pillLong by animateDpAsState(if (active) 46.dp else 26.dp, tween(130), label = "bspPillLen")
    val pillShort by animateDpAsState(if (active) 3.8.dp else 2.2.dp, tween(130), label = "bspPillThick")
    val visualDeltaPx = with(density) { visualDeltaDp.dp.toPx() }

    val curDoubleTap by rememberUpdatedState(onDoubleTap)
    val curStart by rememberUpdatedState(onDragStart)
    val curDelta by rememberUpdatedState(onDragDeltaPx)
    val curEnd by rememberUpdatedState(onDragEnd)

    // 视觉缝隙仅 3.5dp，不可见触摸热区仍保持 ~24dp 灵敏好拖；拖动期热区固定，仅视觉轨道随手指平移
    val touchExpand = 10f
    val boxMod = if (divider.isHorizontalLine) {
        modifier
            .offset(x = divider.leftDp.dp, y = (divider.topDp - touchExpand).coerceAtLeast(0f).dp)
            .size(width = divider.lengthDp.dp, height = (gapDp + touchExpand * 2f).dp)
    } else {
        modifier
            .offset(x = (divider.leftDp - touchExpand).coerceAtLeast(0f).dp, y = divider.topDp.dp)
            .size(width = (gapDp + touchExpand * 2f).dp, height = divider.lengthDp.dp)
    }

    Box(
        modifier = boxMod
            .semantics {
                role = Role.Button
                contentDescription = if (divider.isHorizontalLine) "上下拖动调节窗口比例" else "左右拖动调节窗口比例"
            }
            .pointerInput(divider.branchId) {
                detectTapGestures(onDoubleTap = { curDoubleTap() })
            }
            .pointerInput(divider.branchId, divider.isHorizontalLine) {
                detectDragGestures(
                    onDragStart = { curStart() },
                    onDragEnd = { curEnd() },
                    onDragCancel = { curEnd() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        curDelta(if (divider.isHorizontalLine) dragAmount.y else dragAmount.x)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = (
                if (divider.isHorizontalLine) {
                    Modifier
                        .graphicsLayer {
                            translationY = visualDeltaPx
                            alpha = if (hideVisual) 0f else 1f
                        }
                        .fillMaxWidth()
                        .height(gapDp.dp)
                        .background(if (active) scheme.primary.copy(alpha = 0.36f) else Color(0xFF070B14))
                } else {
                    Modifier
                        .graphicsLayer {
                            translationX = visualDeltaPx
                            alpha = if (hideVisual) 0f else 1f
                        }
                        .fillMaxHeight()
                        .width(gapDp.dp)
                        .background(if (active) scheme.primary.copy(alpha = 0.36f) else Color(0xFF070B14))
                }
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(
                        width = if (divider.isHorizontalLine) pillLong else pillShort,
                        height = if (divider.isHorizontalLine) pillShort else pillLong,
                    )
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (active) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.56f)),
            )
        }
    }
}

/**
 * 对 ARGB 像素数组做分离式滑动窗口盒式模糊（O(W*H) 与半径无关，2 遍即近似高质量高斯毛玻璃）：
 * 用于在拖动开始瞬间为每个受影响窗格一次性生成极低内存的柔和毛玻璃遮罩，拖动全程 0 模糊计算、120Hz 零掉帧。
 */
internal fun blurArgbPixelsInPlace(
    pixels: IntArray,
    width: Int,
    height: Int,
    radius: Int,
    passes: Int = 2,
) {
    if (width <= 1 || height <= 1 || radius <= 0 || passes <= 0) return
    val pixelCount = width * height
    if (pixels.size < pixelCount) return

    val r = radius.coerceIn(1, 24)
    val windowSize = r * 2 + 1
    val halfWindow = windowSize / 2
    val tmp = IntArray(pixelCount)
    val maxX = width - 1
    val maxY = height - 1

    repeat(passes.coerceAtMost(4)) {
        // 水平滑动窗口
        for (y in 0 until height) {
            val rowOffset = y * width
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (dx in -r..r) {
                val px = pixels[rowOffset + dx.coerceIn(0, maxX)]
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (x in 0 until width) {
                val outR = (rSum + halfWindow) / windowSize
                val outG = (gSum + halfWindow) / windowSize
                val outB = (bSum + halfWindow) / windowSize
                tmp[rowOffset + x] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB

                val removePx = pixels[rowOffset + (x - r).coerceIn(0, maxX)]
                val addPx = pixels[rowOffset + (x + r + 1).coerceIn(0, maxX)]
                rSum += ((addPx ushr 16) and 0xFF) - ((removePx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((removePx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (removePx and 0xFF)
            }
        }

        // 垂直滑动窗口
        for (x in 0 until width) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (dy in -r..r) {
                val px = tmp[dy.coerceIn(0, maxY) * width + x]
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (y in 0 until height) {
                val outR = (rSum + halfWindow) / windowSize
                val outG = (gSum + halfWindow) / windowSize
                val outB = (bSum + halfWindow) / windowSize
                pixels[y * width + x] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB

                val removePx = tmp[(y - r).coerceIn(0, maxY) * width + x]
                val addPx = tmp[(y + r + 1).coerceIn(0, maxY) * width + x]
                rSum += ((addPx ushr 16) and 0xFF) - ((removePx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((removePx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (removePx and 0xFF)
            }
        }
    }
}

private fun captureBlurredResizeMaskBitmap(
    slotId: String,
    maxLongEdgePx: Int = 112,
    blurRadius: Int = 8,
): Bitmap? {
    val raw = OneStepSlotSnapshotRegistry.captureBitmap(slotId, maxLongEdgePx = maxLongEdgePx) ?: return null
    val w = raw.width
    val h = raw.height
    if (w <= 1 || h <= 1) return raw
    val target = if (raw.isMutable && raw.config == Bitmap.Config.ARGB_8888) {
        raw
    } else {
        val copied = runCatching { raw.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
        if (copied != null) {
            runCatching { raw.recycle() }
            copied
        } else {
            return raw
        }
    }
    return runCatching {
        val pixels = IntArray(w * h)
        target.getPixels(pixels, 0, w, 0, 0, w, h)
        blurArgbPixelsInPlace(pixels, w, h, radius = blurRadius, passes = 3)
        target.setPixels(pixels, 0, w, 0, 0, w, h)
        target
    }.getOrDefault(target)
}

/**
 * 局部毛玻璃无缝遮罩过渡层：
 * - 仅覆盖受当前分割线影响的局部子树矩形，无关窗口全程零遮挡继续 120Hz 实时运行；
 * - 每个受影响窗格使用一次性预模糊的高斯毛玻璃截屏作为底色（保留各软件原始色调氛围、彻底虚化文字防裁切杂乱），
 *   叠加磨砂半透明遮罩、玻璃高光渐变、清晰窗格描边与居中应用图标/名称，既有明确的独立遮罩感又与真实画面无缝衔接；
 * - 松手后保持磨砂遮罩直至新分辨率首帧提交到 TextureView，再以 220ms 柔和交叉溶解露出清晰实况画面。
 */
@Composable
private fun Mode2SeamlessResizeOverlay(
    overlay: SeamlessResizeOverlaySnapshot,
    slotsById: Map<String, WorkspaceSlotItem>,
    focusedSlotId: String?,
    snapshots: Map<String, ImageBitmap>,
) {
    val scheme = MaterialTheme.colorScheme
    val targetScrimAlpha = if (overlay.isDragging) {
        0.56f + 0.08f * overlay.dragProgress
    } else {
        0.54f
    }
    val scrimAlpha by animateFloatAsState(
        targetValue = targetScrimAlpha,
        animationSpec = tween(durationMillis = 120),
        label = "resizeScrimAlpha",
    )
    val badgeAlpha by animateFloatAsState(
        targetValue = if (overlay.isDragging) (0.94f + 0.06f * overlay.dragProgress) else 0.88f,
        animationSpec = tween(durationMillis = 120),
        label = "resizeBadgeAlpha",
    )
    val glassHighlightBrush = remember {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.14f),
            0.38f to Color.White.copy(alpha = 0.03f),
            1f to Color.Black.copy(alpha = 0.16f),
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 仅在受影响的子树包围盒内铺底幕，绝不遮盖其它未受影响的窗口
        Box(
            modifier = Modifier
                .offset(x = overlay.clipLeftDp.dp, y = overlay.clipTopDp.dp)
                .size(width = overlay.clipWidthDp.dp, height = overlay.clipHeightDp.dp)
                .background(Color(0xFF070B14)),
        )

        overlay.boxes.forEach { box ->
            val slot = slotsById[box.slotId]
            val snapshotBmp = snapshots[box.slotId]
            val isFocused = box.slotId == focusedSlotId
            val paneShape = RoundedCornerShape(10.dp)
            val borderColor = when {
                overlay.hitBoundary -> scheme.tertiary.copy(alpha = 0.88f)
                overlay.isDragging && isFocused -> scheme.primary.copy(alpha = 0.78f)
                overlay.isDragging -> Color.White.copy(alpha = 0.28f)
                else -> Color.White.copy(alpha = 0.18f)
            }

            Column(
                modifier = Modifier
                    .offset(x = box.leftDp.dp, y = box.topDp.dp)
                    .size(width = box.widthDp.dp, height = box.heightDp.dp)
                    .clip(paneShape)
                    .background(Color(0xFF141E30))
                    .border(1.dp, borderColor, paneShape),
            ) {
                // 保持与真实窗口 1:1 一致的 28dp 标题栏骨架，彻底消除顶栏跳闪
                if (slot != null && box.heightDp > Mode2TilingSessionState.MODE2_TOP_BAR_HEIGHT_DP + 20f) {
                    val isNarrow = box.widthDp < 260f
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(Mode2TilingSessionState.MODE2_TOP_BAR_HEIGHT_DP.dp)
                            .background(if (isFocused) Color(0xFF1B2740) else Color(0xFF111827))
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (isFocused) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(scheme.primary),
                            )
                        }
                        val barIconBmp = rememberAppIcon(slot.app.packageName, slot.app.activityName, slot.app.userId)
                        if (barIconBmp != null) {
                            Image(
                                bitmap = barIconBmp,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                            )
                        }
                        Text(
                            text = slot.app.label,
                            color = scheme.onSurface,
                            fontSize = if (isNarrow) 10.5.sp else 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }

                // 内容区：预模糊毛玻璃底图 + 磨砂暗化遮罩 + 顶部玻璃高光 + 居中应用徽章与名称
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color(0xFF0C1424)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (snapshotBmp != null) {
                        Image(
                            bitmap = snapshotBmp,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF162135).copy(alpha = if (snapshotBmp != null) scrimAlpha else 0.90f))
                            .background(glassHighlightBrush),
                    )

                    val contentHeightDp = (box.heightDp - Mode2TilingSessionState.MODE2_TOP_BAR_HEIGHT_DP).coerceAtLeast(24f)
                    val iconSize = (minOf(box.widthDp, contentHeightDp) * 0.28f).coerceIn(36f, 54f).dp
                    val showLabel = contentHeightDp >= 104f && box.widthDp >= 96f
                    val showIconAlpha = if (snapshotBmp == null) 0.96f else badgeAlpha
                    if (showIconAlpha > 0.02f && slot != null) {
                        val appIconBmp = rememberAppIcon(slot.app.packageName, slot.app.activityName, slot.app.userId)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .padding(horizontal = 10.dp)
                                .graphicsLayer { alpha = showIconAlpha },
                        ) {
                            if (appIconBmp != null) {
                                Surface(
                                    shape = RoundedCornerShape(iconSize * 0.28f),
                                    color = Color(0xD9111B2E),
                                    shadowElevation = 12.dp,
                                    modifier = Modifier
                                        .size(iconSize + 12.dp)
                                        .border(
                                            width = 0.8.dp,
                                            color = Color.White.copy(alpha = 0.20f),
                                            shape = RoundedCornerShape(iconSize * 0.28f),
                                        ),
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(6.dp)) {
                                        Image(
                                            bitmap = appIconBmp,
                                            contentDescription = slot.app.label,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(iconSize * 0.22f)),
                                        )
                                    }
                                }
                            }
                            if (showLabel) {
                                Text(
                                    text = slot.app.label,
                                    color = Color.White.copy(alpha = 0.92f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

    }
}

@Composable
private fun Mode2ResizeRatioPillOverlay(
    overlay: SeamlessResizeOverlaySnapshot,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .offset(x = overlay.clipLeftDp.dp, y = overlay.clipTopDp.dp)
                .size(width = overlay.clipWidthDp.dp, height = overlay.clipHeightDp.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visible = visible && overlay.ratioPercentA != null,
                enter = fadeIn(tween(90)) + scaleIn(tween(110), initialScale = 0.92f),
                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.95f),
                label = "mode2RatioPill",
            ) {
                val pctA = overlay.ratioPercentA ?: 50
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xEB0F172A),
                    shadowElevation = 14.dp,
                    modifier = Modifier.border(
                        width = 0.9.dp,
                        color = if (overlay.hitBoundary) scheme.tertiary.copy(alpha = 0.85f)
                        else scheme.primary.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(999.dp),
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "$pctA% / ${100 - pctA}%",
                            color = Color.White,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        overlay.snappedLabel?.let { hint ->
                            Text(
                                text = hint,
                                color = if (overlay.hitBoundary) scheme.tertiary else Color(0xFF93C5FD),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Mode2IndexIconDragOverlay(
    dragState: ActiveIndexIconDragState,
    slotsById: Map<String, WorkspaceSlotItem>,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier = modifier) {
        val target = dragState.dropTarget
        if (target != null) {
            val accent = if (target.tooSmall) Color(0xFFF59E0B) else scheme.primary
            val targetLabel = slotsById[target.targetSlotId]?.app?.label ?: "窗口"
            val hint = when {
                target.tooSmall -> "空间不足，请拖至中心直接替换「$targetLabel」"
                target.edge == BspDockEdge.CENTER -> "松手替换「$targetLabel」"
                target.edge == BspDockEdge.TOP -> "切分到「$targetLabel」上方"
                target.edge == BspDockEdge.BOTTOM -> "切分到「$targetLabel」下方"
                target.edge == BspDockEdge.LEFT -> "切分到「$targetLabel」左侧"
                else -> "切分到「$targetLabel」右侧"
            }
            Box(
                modifier = Modifier
                    .offset(x = target.previewBox.leftDp.dp, y = target.previewBox.topDp.dp)
                    .size(width = target.previewBox.widthDp.dp, height = target.previewBox.heightDp.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent.copy(alpha = 0.24f))
                    .border(2.dp, accent, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xE80F172A),
                    modifier = Modifier.border(1.dp, accent.copy(alpha = 0.8f), RoundedCornerShape(999.dp)),
                ) {
                    Text(
                        text = hint,
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // 跟手应用浮卡
        val density = LocalDensity.current
        val cardW = with(density) { 146.dp.toPx() }
        val cardH = with(density) { 38.dp.toPx() }
        val offsetX = (dragState.pointerInStagePx.x - cardW * 0.5f).roundToInt()
        val offsetY = (dragState.pointerInStagePx.y - cardH * 1.25f).roundToInt()
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = Color(0xF51E293B),
            shadowElevation = 18.dp,
            modifier = Modifier
                .offset { IntOffset(offsetX, offsetY) }
                .border(1.4.dp, scheme.primary, RoundedCornerShape(999.dp)),
        ) {
            Row(
                modifier = Modifier
                    .height(38.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                val bmp = rememberAppIcon(dragState.app.packageName, dragState.app.activityName, dragState.app.userId)
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(5.dp)),
                    )
                }
                Text(
                    text = dragState.app.label,
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Mode2ComboPresetsSheet(
    canSaveCurrent: Boolean,
    defaultSaveName: String,
    mode2Presets: List<Mode2ComboPreset>,
    mode1Presets: List<WorkspaceComboPreset>,
    allApps: List<InstalledLauncherApp>,
    onSaveCurrent: (String) -> Unit,
    onLaunchMode2Preset: (Mode2ComboPreset) -> Unit,
    onDeleteMode2Preset: (String) -> Unit,
    onLaunchMode1Preset: (WorkspaceComboPreset) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    var nameInput by remember(defaultSaveName) { mutableStateOf(defaultSaveName) }
    val appByKey = remember(allApps) { allApps.associateBy { it.appKey } }
    val appByPkg = remember(allApps) { allApps.filter { it.userId == 0 }.associateBy { it.packageName } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.58f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .padding(horizontal = 16.dp, vertical = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFA10192B),
            shadowElevation = 20.dp,
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .fillMaxHeight(0.76f)
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(22.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Default.Bookmarks, null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                        Text("多窗组合预设", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                    PaneBarIconButton(Icons.Default.Close, "关闭", Color.White.copy(alpha = 0.8f), onDismiss)
                }

                if (canSaveCurrent) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF172238))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BasicTextField(
                            value = nameInput,
                            onValueChange = { nameInput = it.take(28) },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                            cursorBrush = SolidColor(scheme.primary),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (nameInput.isEmpty()) {
                                    Text("输入当前组合名称", color = Color.White.copy(alpha = 0.45f), fontSize = 13.sp)
                                }
                                inner()
                            },
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(scheme.primary)
                                .clickable(role = Role.Button) { onSaveCurrent(nameInput) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Default.Save, null, tint = scheme.onPrimary, modifier = Modifier.size(14.dp))
                            Text("保存当前", color = scheme.onPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (mode2Presets.isEmpty() && mode1Presets.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 32.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "还没有保存的多窗组合，调整好当前分屏后点击上方「保存当前」即可一键复用",
                                    color = scheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }

                    if (mode2Presets.isNotEmpty()) {
                        item {
                            Text("模式二自定义组合（保留精确布局与比例）", color = scheme.onSurfaceVariant, fontSize = 11.sp)
                        }
                        items(mode2Presets, key = { it.id }) { preset ->
                            val previewBoxes = remember(preset.serializedTree) {
                                val tree = deserializeBspTreeOfAppKeys(preset.serializedTree)
                                if (tree != null) {
                                    computeBspLayout(tree, 56f, 44f, dividerThicknessDp = 1.5f).boxes
                                } else {
                                    emptyList()
                                }
                            }
                            val appNames = remember(preset.appKeys, appByKey, appByPkg) {
                                preset.appKeys.joinToString(" · ") { key ->
                                    appByKey[key]?.label ?: appByPkg[key.substringBefore('@')]?.label ?: key.substringAfterLast('.')
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF152035))
                                    .border(0.8.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
                                    .clickable(role = Role.Button) { onLaunchMode2Preset(preset) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(width = 56.dp, height = 44.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(Color(0xFF0A1120))
                                        .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(7.dp)),
                                ) {
                                    previewBoxes.forEach { b ->
                                        Box(
                                            modifier = Modifier
                                                .offset(x = b.leftDp.dp, y = b.topDp.dp)
                                                .size(width = b.widthDp.coerceAtLeast(4f).dp, height = b.heightDp.coerceAtLeast(4f).dp)
                                                .padding(1.dp)
                                                .clip(RoundedCornerShape(2.5.dp))
                                                .background(scheme.primary.copy(alpha = 0.65f)),
                                        )
                                    }
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = "${preset.name}（${preset.appKeys.size} 窗）",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = appNames,
                                        color = scheme.onSurfaceVariant,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                PaneBarIconButton(
                                    icon = Icons.Default.PlayArrow,
                                    contentDesc = "启动组合",
                                    tint = scheme.primary,
                                    onClick = { onLaunchMode2Preset(preset) },
                                )
                                PaneBarIconButton(
                                    icon = Icons.Default.DeleteOutline,
                                    contentDesc = "删除组合",
                                    tint = Color(0xFFFCA5A5),
                                    onClick = { onDeleteMode2Preset(preset.id) },
                                )
                            }
                        }
                    }

                    if (mode1Presets.isNotEmpty()) {
                        item {
                            Text("来自模式一的已存组合（一键导入加载）", color = scheme.onSurfaceVariant, fontSize = 11.sp)
                        }
                        items(mode1Presets, key = { "m1-${it.id}" }) { preset ->
                            val appNames = remember(preset.appKeys, appByKey, appByPkg) {
                                preset.appKeys.filter { it.isNotBlank() }.joinToString(" · ") { key ->
                                    appByKey[key]?.label ?: appByPkg[key.substringBefore('@')]?.label ?: key.substringAfterLast('.')
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF131D30))
                                    .clickable(role = Role.Button) { onLaunchMode1Preset(preset) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "${preset.name}（${preset.mode.displayName}）",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = appNames,
                                        color = scheme.onSurfaceVariant,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(Icons.Default.PlayArrow, null, tint = scheme.secondary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Mode2AllAppsPickerOverlay(
    title: String,
    allApps: List<InstalledLauncherApp>,
    runningAppKeys: Set<String>,
    onPick: (InstalledLauncherApp) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    var selectedLetter by remember { mutableStateOf<Char?>(null) }

    val letters = remember(allApps) {
        allApps.map { it.indexChar }.distinct().sortedWith(compareBy<Char> { it == '#' }.thenBy { it })
    }
    val shown = remember(allApps, query, selectedLetter) {
        val q = query.trim()
        allApps.filter { app ->
            val matchLetter = selectedLetter == null || app.indexChar == selectedLetter
            val matchQuery = q.isEmpty() ||
                app.label.contains(q, ignoreCase = true) ||
                app.pinyinFull.contains(q, ignoreCase = true) ||
                app.pinyinInitials.contains(q, ignoreCase = true) ||
                app.packageName.contains(q, ignoreCase = true)
            matchLetter && matchQuery
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .padding(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFA0E1728),
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(22.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = title,
                        color = Color.White,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    PaneBarIconButton(Icons.Default.Close, "关闭", Color.White.copy(alpha = 0.8f), onDismiss)
                }

                // 搜索框
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1A253B))
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.Search, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text("搜索应用名或拼音首字母…", color = scheme.onSurfaceVariant.copy(alpha = 0.7f), fontSize = 13.sp)
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = {
                                query = it
                                if (it.isNotEmpty()) selectedLetter = null
                            },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                            cursorBrush = SolidColor(scheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                // A-Z 快速过滤行
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        contentPadding = PaddingValues(bottom = 8.dp),
                    ) {
                        items(shown, key = { it.uniqueUiKey }) { app ->
                            val running = app.appKey in runningAppKeys
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF141E33))
                                    .clickable(role = Role.Button) { onPick(app) }
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                val bmp = rememberAppIcon(app.packageName, app.activityName, app.userId)
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(RoundedCornerShape(8.dp)),
                                    )
                                }
                                Text(
                                    text = app.label,
                                    color = Color.White,
                                    fontSize = 13.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (running) {
                                    Text(
                                        text = "已打开",
                                        color = scheme.primary,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    // 右侧紧凑 A-Z 字母索引轨
                    LazyColumn(
                        modifier = Modifier
                            .width(26.dp)
                            .fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        item {
                            Text(
                                text = "全",
                                color = if (selectedLetter == null) scheme.primary else Color.White.copy(alpha = 0.6f),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { selectedLetter = null }
                                    .padding(vertical = 3.dp, horizontal = 4.dp),
                            )
                        }
                        items(letters) { ch ->
                            val active = selectedLetter == ch
                            Text(
                                text = ch.toString(),
                                color = if (active) scheme.onPrimary else Color.White.copy(alpha = 0.72f),
                                fontSize = 10.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (active) scheme.primary else Color.Transparent)
                                    .clickable { selectedLetter = if (active) null else ch }
                                    .padding(vertical = 2.dp, horizontal = 5.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Mode2OverflowReplaceOverlay(
    incomingApp: InstalledLauncherApp,
    boxes: List<BspPaneBoxDp>,
    slotsById: Map<String, WorkspaceSlotItem>,
    onReplaceSlot: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.52f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        boxes.forEach { box ->
            val slot = slotsById[box.slotId] ?: return@forEach
            Box(
                modifier = Modifier
                    .offset(x = box.leftDp.dp, y = box.topDp.dp)
                    .size(width = box.widthDp.dp, height = box.heightDp.dp)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xD9111C30))
                    .border(1.8.dp, scheme.primary, RoundedCornerShape(16.dp))
                    .clickable(role = Role.Button) { onReplaceSlot(box.slotId) },
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "替换「${slot.app.label}」",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "放入「${incomingApp.label}」",
                        color = scheme.primary,
                        fontSize = 11.sp,
                    )
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = scheme.inverseSurface,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 18.dp),
        ) {
            Text(
                text = "同屏已达上限 · 点选上方任意窗口替换为「${incomingApp.label}」",
                color = scheme.inverseOnSurface,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun Mode2EmptyFallbackView(
    onOpenDrawer: () -> Unit,
    onOpenControlHub: () -> Unit,
    onExitToDesktop: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Text("当前无活跃平铺窗口", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("从侧边小白条上下滑动呼出全局索引，即可连续打开多窗", color = scheme.onSurfaceVariant, fontSize = 12.5.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClick = onOpenDrawer),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(Icons.Default.Add, null, tint = scheme.onPrimary, modifier = Modifier.size(16.dp))
                        Text("打开应用", color = scheme.onPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.surfaceContainerHigh,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClick = onOpenControlHub),
                ) {
                    Text(
                        text = "控制中心",
                        color = scheme.onSurface,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.surfaceContainerHigh,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClick = onExitToDesktop),
                ) {
                    Text(
                        text = "回桌面",
                        color = scheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}
