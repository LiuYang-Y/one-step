package com.qingke.desk.shell

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.core.ui.DeskMotion
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.computeAdaptiveViewportSpec
import java.util.concurrent.atomic.AtomicInteger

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
) {
    val context = LocalContext.current
    val appContext = context.applicationContext

    // ---- 应用列表与固定排序 ----
    var rawApps by remember { mutableStateOf<List<InstalledLauncherApp>>(emptyList()) }
    var appRefreshNonce by remember { mutableIntStateOf(0) }
    var pinnedPackages by remember { mutableStateOf(ShellSettings.miStepPinnedApps(context)) }
    var searchQuery by remember { mutableStateOf("") }

    LaunchedEffect(appRefreshNonce) {
        rawApps = loadInstalledApps(context)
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
                compareBy<InstalledLauncherApp> { pinRank[it.packageName] ?: Int.MAX_VALUE }
                    .thenByDescending { it.categoryScore }
                    .thenBy { it.label },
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

    // ---- MiStep 工作区持久选项 ----
    var mainOnRight by remember { mutableStateOf(ShellSettings.miStepMainOnRight(context)) }
    var infiniteWindows by remember { mutableStateOf(ShellSettings.miStepInfiniteWindows(context)) }
    var swapInPlace by remember { mutableStateOf(ShellSettings.miStepSwapInPlace(context)) }
    var edgeIndexEnabled by remember { mutableStateOf(ShellSettings.miStepEdgeIndexEnabled(context)) }
    var edgeIndexSide by remember { mutableStateOf(ShellSettings.miStepEdgeIndexSide(context)) }
    var edgeIndexActive by remember { mutableStateOf(false) }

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
    var portraitSplitOpen by remember { mutableStateOf(false) }
    var landscapeSideOpen by remember { mutableStateOf(true) }
    var isPortraitMode by remember { mutableStateOf(false) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }

    val slotBounds = remember { WorkspaceSlotBounds() }

    // ---- 系统返回手势接管 ----
    BackHandler(enabled = true) {
        val activeMain = mainSlot
        val activeSide = sidePortraitSlot
        when {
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
                        portraitSplitOpen = false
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
        ShellSettings.setMiStepSavedSubSlots(context, emptyList())
        ShellSettings.setMiStepSavedSideSlot(context, null)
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
    }

    fun swapTopSlotWithMain(index: Int) {
        if (index !in topSubSlots.indices) return
        val picked = topSubSlots[index] ?: return
        val previousMain = mainSlot
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE

        vdController.setSlotAspect(picked.slotId, mainAspect)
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
            mainOnRight = ShellSettings.setMiStepMainOnRight(context, !mainOnRight)
        }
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
        }
        onMessage?.invoke("已将 ${removed.app.label} 移出副窗")
    }

    fun swapSidePortraitWithMain() {
        val side = sidePortraitSlot ?: return
        val prevMain = mainSlot
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitMode) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT

        vdController.setSlotAspect(side.slotId, mainAspect)
        if (prevMain != null) {
            vdController.setSlotAspect(prevMain.slotId, sideAspect)
            sidePortraitSlot = prevMain
        } else {
            sidePortraitSlot = null
        }
        mainSlot = side
        showingLauncherInMain = false
        if (swapInPlace) {
            mainOnRight = ShellSettings.setMiStepMainOnRight(context, !mainOnRight)
        }
    }

    fun moveMainToPortraitSlot() {
        val currentMain = mainSlot ?: run {
            if (isPortraitMode) {
                portraitSplitOpen = !portraitSplitOpen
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
            portraitSplitOpen = true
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
        if (mainSlot?.app?.packageName == app.packageName) {
            moveMainToPortraitSlot()
            return
        }
        sidePortraitSlot?.let { currentSide ->
            if (currentSide.app.packageName == app.packageName) {
                if (isPortraitMode) {
                    portraitSplitOpen = true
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

        val existingTopIdx = topSubSlots.indexOfFirst { it?.app?.packageName == app.packageName }
        val moved = topSubSlots.getOrNull(existingTopIdx)
        if (existingTopIdx >= 0 && moved != null) {
            topSubSlots[existingTopIdx] = sidePortraitSlot?.also {
                vdController.setSlotAspect(it.slotId, mainAspect)
            }
            vdController.setSlotAspect(moved.slotId, sideAspect)
            sidePortraitSlot = moved
            if (isPortraitMode) {
                portraitSplitOpen = true
            } else {
                landscapeSideOpen = true
            }
            return
        }

        val existingSide = sidePortraitSlot
        if (existingSide != null) {
            vdController.openOrUpdateSlot(existingSide.slotId, app.toHostTarget(), sideAspect)
            sidePortraitSlot = existingSide.copy(app = app)
        } else {
            val newId = "mistep-slot-${slotIdGenerator.getAndIncrement()}"
            vdController.openOrUpdateSlot(newId, app.toHostTarget(), sideAspect)
            sidePortraitSlot = WorkspaceSlotItem(newId, app)
        }
        if (isPortraitMode) {
            portraitSplitOpen = true
        } else {
            landscapeSideOpen = true
        }
    }

    fun openAppInMain(app: InstalledLauncherApp) {
        if (mainSlot?.app?.packageName == app.packageName) {
            showingLauncherInMain = false
            return
        }

        val topIdx = topSubSlots.indexOfFirst { it?.app?.packageName == app.packageName }
        if (topIdx >= 0) {
            swapTopSlotWithMain(topIdx)
            return
        }

        if (sidePortraitSlot?.app?.packageName == app.packageName) {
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
                vdController.openOrUpdateSlot(prevMain.slotId, app.toHostTarget(), targetMainAspect)
                mainSlot = prevMain.copy(app = app)
                showingLauncherInMain = false
                return
            }
        }

        val newSlotId = "mistep-slot-${slotIdGenerator.getAndIncrement()}"
        vdController.openOrUpdateSlot(newSlotId, app.toHostTarget(), targetMainAspect)
        mainSlot = WorkspaceSlotItem(newSlotId, app)
        showingLauncherInMain = false
    }

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val cutout = WindowInsets.displayCutout
    val cutoutLeft = with(density) { cutout.getLeft(density, layoutDirection).toDp() }
    val cutoutRight = with(density) { cutout.getRight(density, layoutDirection).toDp() }
    val cutoutTop = with(density) { cutout.getTop(density).toDp() }
    val cutoutBottom = with(density) { cutout.getBottom(density).toDp() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { slotBounds.rootOrigin = it.boundsInRoot().topLeft }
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

        val topSafePad = if (isPortraitLayout) cutoutTop else 0.dp
        val bottomSafePad = if (isPortraitLayout) cutoutBottom else 0.dp
        val startSafePad = if (!isPortraitLayout) cutoutLeft else 0.dp
        val endSafePad = if (!isPortraitLayout) cutoutRight else 0.dp
        val gap = 1.dp
        val effectiveWidth = (totalWidth - startSafePad - endSafePad).coerceAtLeast(240.dp)
        val bodyHeight = (totalHeight - topSafePad - bottomSafePad).coerceAtLeast(200.dp)

        val showPortraitSplit = isPortraitLayout && (portraitSplitOpen || sidePortraitSlot != null)
        val showLandscapeSide = !isPortraitLayout && (landscapeSideOpen || sidePortraitSlot != null)
        val initialSideHeight = if (isPortraitLayout) {
            ((bodyHeight - gap * 2) * 0.35f - 26.dp).coerceAtLeast(120.dp)
        } else {
            (bodyHeight - 26.dp).coerceAtLeast(124.dp)
        }
        val sidePaneWidth = (initialSideHeight * (9f / 15.5f))
            .coerceIn(effectiveWidth * 0.24f, effectiveWidth * 0.29f)
        val mainColumnWidth = if (isPortraitLayout || !showLandscapeSide) {
            effectiveWidth
        } else {
            (effectiveWidth - sidePaneWidth - gap).coerceAtLeast(220.dp)
        }
        val topCellWidth = ((mainColumnWidth - gap * (FIXED_TOP_SLOT_COUNT - 1)) / FIXED_TOP_SLOT_COUNT)
            .coerceAtLeast(48.dp)
        val mainBarHeight = 24.dp
        val availableStackHeight = (bodyHeight - gap - mainBarHeight).coerceAtLeast(150.dp)
        val topRowHeight = (availableStackHeight * (topCellWidth / (mainColumnWidth + topCellWidth)))
            .coerceIn(68.dp, 180.dp)
        val sideViewportHeight = if (isPortraitLayout) {
            ((bodyHeight - topRowHeight - gap * 2) * 0.43f - 26.dp).coerceAtLeast(120.dp)
        } else {
            (bodyHeight - 26.dp).coerceAtLeast(124.dp)
        }
        val mainStageHeight = if (isPortraitLayout) {
            val remaining = (bodyHeight - topRowHeight - gap).coerceAtLeast(160.dp)
            if (showPortraitSplit) (remaining * 0.56f).coerceAtLeast(140.dp) else remaining
        } else {
            (bodyHeight - topRowHeight - gap).coerceAtLeast(110.dp)
        }

        val hostDpi = context.resources.displayMetrics.densityDpi
        val landscapeSpec = remember(isPortraitLayout, mainColumnWidth, mainStageHeight, effectiveWidth, sideViewportHeight, hostDpi, density) {
            with(density) {
                if (isPortraitLayout) {
                    computeAdaptiveViewportSpec(effectiveWidth.roundToPx(), sideViewportHeight.roundToPx(), hostDpi)
                } else {
                    computeAdaptiveViewportSpec(mainColumnWidth.roundToPx(), (mainStageHeight - mainBarHeight).coerceAtLeast(110.dp).roundToPx(), hostDpi)
                }
            }
        }
        val fullPortraitStageHeight = (bodyHeight - topRowHeight - gap - mainBarHeight).coerceAtLeast(160.dp)
        val portraitSpec = remember(isPortraitLayout, mainColumnWidth, fullPortraitStageHeight, sidePaneWidth, sideViewportHeight, hostDpi, density) {
            with(density) {
                if (isPortraitLayout) {
                    computeAdaptiveViewportSpec(mainColumnWidth.roundToPx(), fullPortraitStageHeight.roundToPx(), hostDpi)
                } else {
                    computeAdaptiveViewportSpec(sidePaneWidth.roundToPx(), sideViewportHeight.roundToPx(), hostDpi)
                }
            }
        }
        LaunchedEffect(landscapeSpec, portraitSpec) {
            vdController.updateViewportSpec(SlotAspect.LANDSCAPE, landscapeSpec)
            vdController.updateViewportSpec(SlotAspect.PORTRAIT, portraitSpec)
        }

        val mainAspect = if (isPortraitLayout) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitLayout) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
        val activePackages = buildSet {
            mainSlot?.app?.packageName?.let(::add)
            topSubSlots.forEach { it?.app?.packageName?.let(::add) }
            sidePortraitSlot?.app?.packageName?.let(::add)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topSafePad, bottom = bottomSafePad, start = startSafePad, end = endSafePad)
                .onGloballyPositioned { slotBounds.update(FullscreenZone, it.boundsInRoot()) },
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            @Composable
            fun RenderMainStage(stageModifier: Modifier) {
                MiStepMainStage(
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
                MiStepPortraitSidePane(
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
                        portraitSplitOpen = false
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
                    MiStepTopSubTaskStrip(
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
                    )

                    if (showPortraitSplit) {
                        if (mainOnRight) {
                            SideSecondaryPane(Modifier.weight(0.43f).fillMaxWidth())
                            RenderMainStage(Modifier.weight(0.57f).fillMaxWidth())
                        } else {
                            RenderMainStage(Modifier.weight(0.57f).fillMaxWidth())
                            SideSecondaryPane(Modifier.weight(0.43f).fillMaxWidth())
                        }
                    } else {
                        RenderMainStage(Modifier.weight(1f).fillMaxWidth())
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
                            MiStepTopSubTaskStrip(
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
                            )
                            RenderMainStage(Modifier.weight(1f).fillMaxWidth())
                        }
                    }

                    if (!showLandscapeSide) {
                        MainWorkspaceColumn(Modifier.weight(1f).fillMaxHeight())
                    } else if (mainOnRight) {
                        SideSecondaryPane(Modifier.width(sidePaneWidth).fillMaxHeight())
                        MainWorkspaceColumn(Modifier.weight(1f).fillMaxHeight())
                    } else {
                        MainWorkspaceColumn(Modifier.weight(1f).fillMaxHeight())
                        SideSecondaryPane(Modifier.width(sidePaneWidth).fillMaxHeight())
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
                            visible = true,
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

        UnifiedLiveSlotsLayer(
            placements = livePlacements,
            bounds = slotBounds,
            isPortraitLayout = isPortraitLayout,
            vdController = vdController,
            onOpenShizukuGuide = onOpenShizukuGuide,
            onTopTap = { idx -> swapTopSlotWithMain(idx) },
            onTopDismiss = { idx -> dismissTopSlot(idx) },
            onMainStash = { stashMainToTopSlot(null) },
            onMainMoveToSide = { moveMainToPortraitSlot() },
            onMainShowLauncher = { showingLauncherInMain = true },
            onMainToggleFullscreen = { mainFullscreen = !mainFullscreen },
            onMainClose = {
                mainSlot?.let { vdController.closeSlot(it.slotId) }
                mainSlot = null
                showingLauncherInMain = true
            },
            onSideSwapWithMain = { swapSidePortraitWithMain() },
            onSideClose = {
                sidePortraitSlot?.let { vdController.closeSlot(it.slotId) }
                sidePortraitSlot = null
                portraitSplitOpen = false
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
            suppressed = showWorkspaceSettings || showPinPickerDialog,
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
            MiStepWorkspaceOptionsSheet(
                infiniteWindows = infiniteWindows,
                onInfiniteWindowsChange = { enabled ->
                    infiniteWindows = ShellSettings.setMiStepInfiniteWindows(context, enabled)
                    ensureFourBaseSlots()
                },
                swapInPlace = swapInPlace,
                onSwapInPlaceChange = { inPlace ->
                    swapInPlace = ShellSettings.setMiStepSwapInPlace(context, inPlace)
                },
                edgeIndexEnabled = edgeIndexEnabled,
                onEdgeIndexEnabledChange = { enabled ->
                    edgeIndexEnabled = ShellSettings.setMiStepEdgeIndexEnabled(context, enabled)
                },
                edgeIndexSide = edgeIndexSide,
                onEdgeIndexSideChange = { side ->
                    edgeIndexSide = ShellSettings.setMiStepEdgeIndexSide(context, side)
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
                    if (isPortraitMode && !portraitSplitOpen && sidePortraitSlot == null) {
                        portraitSplitOpen = true
                    } else {
                        mainOnRight = ShellSettings.setMiStepMainOnRight(context, !mainOnRight)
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
                onDismiss = { showWorkspaceSettings = false },
            )
        }

        if (showPinPickerDialog) {
            Box(modifier = Modifier.fillMaxSize().zIndex(35f)) {
                MiStepPinAppsDialog(
                    allApps = rawApps,
                    initialPinned = pinnedPackages,
                    onSave = { updated ->
                        pinnedPackages = ShellSettings.setMiStepPinnedApps(context, updated)
                        showPinPickerDialog = false
                        onMessage?.invoke("已固定 ${updated.size} 个常用应用")
                    },
                    onDismiss = { showPinPickerDialog = false },
                )
            }
        }
    }
}
