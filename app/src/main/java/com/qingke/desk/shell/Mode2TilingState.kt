package com.qingke.desk.shell

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.SlotOrientationRequest
import com.qingke.desk.hosting.SlotViewportSpec
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.computeSplitPaneViewportSpec
import com.qingke.desk.onestep.CapturedNativeTask
import com.qingke.desk.onestep.Mode2LaunchBridge
import com.qingke.desk.onestep.Mode2LaunchCommand
import java.util.concurrent.atomic.AtomicInteger

private val mode2SlotCounter = AtomicInteger(1)

private val MODE2_LANDSCAPE_HINT_PACKAGES = setOf(
    "tv.danmaku.bili",
    "com.ss.android.ugc.aweme",
    "com.google.android.youtube",
    "com.qiyi.video",
    "com.tencent.qqlive",
    "com.youku.phone",
    "com.hunantv.imgo.activity",
    "com.smile.gifmaker",
    "com.autonavi.minimap",
    "com.baidu.BaiduMap",
)

/**
 * 模式二（渐进式平铺多窗）会话状态容器：
 * 挂载在宿主根层级，用户切换控制中心或按 Home 退回桌面期间保持全部活体虚拟屏与 BSP 拓扑不断流。
 */
@Stable
internal class Mode2TilingSessionState {
    var bspRoot by mutableStateOf<BspNode?>(null)
    val slotsById = mutableStateMapOf<String, WorkspaceSlotItem>()
    var focusedSlotId by mutableStateOf<String?>(null)
    val lastActiveUptimeBySlot = mutableMapOf<String, Long>()

    /** 单窗临时放大（不销毁 BSP 树，一键还原全部多窗）。 */
    var maximizedSlotId by mutableStateOf<String?>(null)

    /** 舞台内侧滑快捷抽屉与全量 A-Z 应用面板状态。 */
    var showQuickDrawer by mutableStateOf(false)
    var showAllAppsPicker by mutableStateOf(false)
    var pendingPairNativeTask by mutableStateOf<CapturedNativeTask?>(null)

    /** 满窗后用户选择要替换的目标窗格。 */
    var pendingOverflowApp by mutableStateOf<InstalledLauncherApp?>(null)

    /** 虚拟代理输入框状态。 */
    var showVirtualProxyInput by mutableStateOf(false)
    var proxyInputTargetSlotId by mutableStateOf<String?>(null)

    /** 一步中转匣与多窗组合预设面板状态。 */
    var showTransferShelf by mutableStateOf(false)
    var showComboPresetsSheet by mutableStateOf(false)

    /** 记录上一次应用布局时的横竖屏方向，用于旋转/折叠屏展开时自动轴向转置 BSP 树。 */
    var lastOrientationPortrait by mutableStateOf<Boolean?>(null)

    /** 根页面双击返回防误关保护。 */
    var rootBackConfirmSlotId by mutableStateOf<String?>(null)
    var rootBackConfirmAtMs by mutableLongStateOf(0L)

    /** 拓扑重排/加删窗过渡遮罩触发戳（触发 180ms 纯净图标遮罩防 VirtualDisplay 闪屏）。 */
    var transitionMaskNonce by mutableLongStateOf(0L)

    val hasActivePanes: Boolean get() = bspRoot != null && slotsById.isNotEmpty()

    fun activeSlotIdsInOrder(): List<String> = bspRoot.collectLeafIds().filter { slotsById.containsKey(it) }

    fun activeSlotsInOrder(): List<WorkspaceSlotItem> = activeSlotIdsInOrder().mapNotNull { slotsById[it] }

    fun hasOverlayOpen(): Boolean =
        showQuickDrawer ||
            showAllAppsPicker ||
            pendingOverflowApp != null ||
            showVirtualProxyInput ||
            showTransferShelf ||
            showComboPresetsSheet

    fun markSlotTouched(slotId: String) {
        focusedSlotId = slotId
        lastActiveUptimeBySlot[slotId] = SystemClock.uptimeMillis()
    }

    fun triggerTransitionMask() {
        transitionMaskNonce = SystemClock.uptimeMillis()
    }

    fun syncSuspendedSummary() {
        val labels = activeSlotsInOrder().map { it.app.label }
        Mode2LaunchBridge.updateSuspendedSessionLabels(labels)
    }

    fun findSlotByAppKey(appKey: String): WorkspaceSlotItem? =
        slotsById.values.firstOrNull { it.app.appKey == appKey }

    fun oldestUntouchedSlotId(): String? {
        val ordered = activeSlotIdsInOrder()
        if (ordered.isEmpty()) return null
        return ordered.minByOrNull { id -> lastActiveUptimeBySlot[id] ?: 0L } ?: ordered.first()
    }

    fun prefersLandscape(
        context: Context,
        app: InstalledLauncherApp,
        vdController: VdHostController,
        slotId: String? = null,
    ): Boolean {
        if (app.packageName in MODE2_LANDSCAPE_HINT_PACKAGES) return true
        val runtimeOrient = slotId?.let { vdController.slotsState.value[it]?.requestedOrientation }
            ?: SlotOrientationRequest.UNSPECIFIED
        val spec = resolveAppWindowLimitSpec(context, app, runtimeOrient, StagePaneRole.PRIMARY)
        return spec.prefersLandscape
    }

    fun computeLimitsBySlot(
        context: Context,
        vdController: VdHostController,
    ): Map<String, AppWindowLimitSpec> {
        val snaps = vdController.slotsState.value
        val out = LinkedHashMap<String, AppWindowLimitSpec>(slotsById.size)
        for ((slotId, item) in slotsById) {
            val orient = snaps[slotId]?.requestedOrientation ?: SlotOrientationRequest.UNSPECIFIED
            out[slotId] = resolveAppWindowLimitSpec(context, item.app, orient, StagePaneRole.PRIMARY)
        }
        return out
    }

    /**
     * 按当前 BSP 树（或单窗放大态）重新计算并提交全部活跃虚拟屏的精确视口尺寸。
     * 跳过尺寸与方向均未变化的槽位，返回本次实际触发 resize 的 `slotId -> (logicalWidth, logicalHeight)` 映射。
     */
    fun syncAllSlotViewports(
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        vdController: VdHostController,
        limitsBySlot: Map<String, AppWindowLimitSpec>,
        topBarHeightDp: Float = MODE2_TOP_BAR_HEIGHT_DP,
    ): Map<String, Pair<Int, Int>> {
        val root = bspRoot ?: return emptyMap()
        val resizedTargets = LinkedHashMap<String, Pair<Int, Int>>()
        val snapshots = vdController.slotsState.value
        val maxId = maximizedSlotId?.takeIf { slotsById.containsKey(it) }
        if (maxId != null) {
            val slot = slotsById[maxId] ?: return emptyMap()
            val curSnap = snapshots[maxId]
            val lockedDpi = curSnap?.viewport?.densityDpi ?: 0
            val spec = buildSpecForBox(
                density = density,
                widthDp = stageWidthDp,
                heightDp = stageHeightDp,
                hostWidthPx = hostWidthPx,
                hostHeightPx = hostHeightPx,
                hostDpi = hostDpi,
                packageName = slot.app.packageName,
                lockedDpi = lockedDpi,
                topBarHeightDp = 0f,
            )
            val aspect = resolveSafeSlotAspect(slot.app.packageName, stageWidthDp > stageHeightDp * 1.08f)
            val prevVp = curSnap?.viewport
            val unchanged = prevVp != null &&
                curSnap.aspect == aspect &&
                kotlin.math.abs(prevVp.logicalWidth - spec.logicalWidth) <= 8 &&
                kotlin.math.abs(prevVp.logicalHeight - spec.logicalHeight) <= 8 &&
                prevVp.densityDpi == spec.densityDpi
            if (!unchanged) {
                vdController.switchSlotAspectWithSpec(maxId, aspect, spec, slotScoped = true)
                resizedTargets[maxId] = spec.logicalWidth to spec.logicalHeight
            }
            return resizedTargets
        }

        val layout = computeBspLayout(
            root = root,
            stageWidthDp = stageWidthDp,
            stageHeightDp = stageHeightDp,
            dividerThicknessDp = MODE2_DIVIDER_THICKNESS_DP,
            limitsBySlot = limitsBySlot,
        )
        for (box in layout.boxes) {
            val slot = slotsById[box.slotId] ?: continue
            val curSnap = snapshots[box.slotId]
            val lockedDpi = curSnap?.viewport?.densityDpi ?: 0
            val spec = buildSpecForBox(
                density = density,
                widthDp = box.widthDp,
                heightDp = box.heightDp,
                hostWidthPx = hostWidthPx,
                hostHeightPx = hostHeightPx,
                hostDpi = hostDpi,
                packageName = slot.app.packageName,
                lockedDpi = lockedDpi,
                topBarHeightDp = topBarHeightDp,
            )
            val aspect = resolveSafeSlotAspect(slot.app.packageName, box.isLandscapeBox)
            val prevVp = curSnap?.viewport
            val unchanged = prevVp != null &&
                curSnap.aspect == aspect &&
                kotlin.math.abs(prevVp.logicalWidth - spec.logicalWidth) <= 8 &&
                kotlin.math.abs(prevVp.logicalHeight - spec.logicalHeight) <= 8 &&
                prevVp.densityDpi == spec.densityDpi
            if (!unchanged) {
                vdController.switchSlotAspectWithSpec(box.slotId, aspect, spec, slotScoped = true)
                resizedTargets[box.slotId] = spec.logicalWidth to spec.logicalHeight
            }
        }
        return resizedTargets
    }

    /**
     * 渐进追加应用（0 → 1 → 2 → 3 → 4）：
     * 若命中原生直出名单直接原生全屏启动；若已存在则直接聚焦；若满窗按用户配置提示选格或自动替换。
     */
    fun addOrFocusApp(
        context: Context,
        app: InstalledLauncherApp,
        shizukuStatus: ShizukuStatus,
        nativeDirectSet: Set<String>,
        vdController: VdHostController,
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        isPortraitHost: Boolean,
        maxPanes: Int,
        autoReplaceOldest: Boolean,
        adoptFromDefaultDisplay: Boolean = false,
        onOpenShizukuGuide: () -> Unit,
        onMessage: (String) -> Unit,
    ) {
        if (app.packageName in nativeDirectSet || app.appKey in nativeDirectSet) {
            launchOnNativeDisplay(context, app.toHostTarget())
            onMessage("已使用原生屏打开「${app.label}」")
            return
        }
        if (shizukuStatus != ShizukuStatus.READY) {
            onMessage("模式二多窗需要 Shizuku / 无线调试授权")
            onOpenShizukuGuide()
            return
        }

        // 若已在舞台中运行 -> 直接聚焦不重复开窗
        val existing = findSlotByAppKey(app.appKey)
        if (existing != null && bspRoot.containsLeaf(existing.slotId)) {
            if (maximizedSlotId != null && maximizedSlotId != existing.slotId) {
                maximizedSlotId = null
            }
            markSlotTouched(existing.slotId)
            vdController.wakeSlot(existing.slotId)
            vdController.focusSlot(existing.slotId)
            onMessage("已聚焦「${app.label}」")
            return
        }

        maximizedSlotId = null
        val newSlotId = "m2-slot-${mode2SlotCounter.getAndIncrement()}"
        val newPrefersLand = prefersLandscape(context, app, vdController)
        val effectiveMax = if (maxPanes <= 0) 0 else maxPanes.coerceIn(2, 64)

        val insertRes = bspProgressiveInsert(
            root = bspRoot,
            newSlotId = newSlotId,
            newPrefersLandscape = newPrefersLand,
            existingPrefersLandscape = { sid ->
                val s = slotsById[sid]
                if (s != null) prefersLandscape(context, s.app, vdController, sid) else false
            },
            isPortraitHost = isPortraitHost,
            maxPanes = effectiveMax,
        )

        when (insertRes) {
            is BspInsertResult.AlreadyPresent -> return
            is BspInsertResult.Full -> {
                if (autoReplaceOldest) {
                    val victimId = oldestUntouchedSlotId()
                    if (victimId != null) {
                        replaceSlotApp(
                            context = context,
                            targetSlotId = victimId,
                            newApp = app,
                            vdController = vdController,
                            density = density,
                            stageWidthDp = stageWidthDp,
                            stageHeightDp = stageHeightDp,
                            hostWidthPx = hostWidthPx,
                            hostHeightPx = hostHeightPx,
                            hostDpi = hostDpi,
                            adoptFromDefaultDisplay = adoptFromDefaultDisplay,
                            onMessage = onMessage,
                        )
                    }
                } else {
                    pendingOverflowApp = app
                }
                return
            }
            is BspInsertResult.Applied -> {
                val nextRoot = insertRes.root
                val slotItem = WorkspaceSlotItem(newSlotId, app)
                if (bspRoot != null) {
                    triggerTransitionMask()
                }
                slotsById[newSlotId] = slotItem
                bspRoot = nextRoot
                markSlotTouched(newSlotId)
                ShellSettings.recordOneStepMode2RecentApp(context, app.appKey)

                val limits = computeLimitsBySlot(context, vdController)
                val layout = computeBspLayout(
                    root = nextRoot,
                    stageWidthDp = stageWidthDp,
                    stageHeightDp = stageHeightDp,
                    dividerThicknessDp = MODE2_DIVIDER_THICKNESS_DP,
                    limitsBySlot = limits,
                )
                val targetBox = layout.boxes.firstOrNull { it.slotId == newSlotId }
                    ?: BspPaneBoxDp(newSlotId, 0f, 0f, stageWidthDp, stageHeightDp)
                val newSpec = buildSpecForBox(
                    density = density,
                    widthDp = targetBox.widthDp,
                    heightDp = targetBox.heightDp,
                    hostWidthPx = hostWidthPx,
                    hostHeightPx = hostHeightPx,
                    hostDpi = hostDpi,
                    packageName = app.packageName,
                    lockedDpi = 0,
                )
                val aspect = resolveSafeSlotAspect(app.packageName, targetBox.isLandscapeBox)
                vdController.openOrUpdateSlot(
                    slotId = newSlotId,
                    targetApp = app.toHostTarget(),
                    aspect = aspect,
                    initialViewportOverride = newSpec,
                    preferAdoptDisplay0Task = adoptFromDefaultDisplay,
                )
                // 同步其余受影响的旧窗口到新几何尺寸
                for (box in layout.boxes) {
                    if (box.slotId == newSlotId) continue
                    val oldSlot = slotsById[box.slotId] ?: continue
                    val lockedDpi = vdController.slotsState.value[box.slotId]?.viewport?.densityDpi ?: 0
                    val oldSpec = buildSpecForBox(
                        density = density,
                        widthDp = box.widthDp,
                        heightDp = box.heightDp,
                        hostWidthPx = hostWidthPx,
                        hostHeightPx = hostHeightPx,
                        hostDpi = hostDpi,
                        packageName = oldSlot.app.packageName,
                        lockedDpi = lockedDpi,
                    )
                    val oldAspect = resolveSafeSlotAspect(oldSlot.app.packageName, box.isLandscapeBox)
                    vdController.switchSlotAspectWithSpec(box.slotId, oldAspect, oldSpec, slotScoped = true)
                }
                syncSuspendedSummary()
            }
        }
    }

    /**
     * 王牌路径：原生应用（如微信）内侧滑选第二个应用（如抖音）→ 一步直达双窗（图 3）！
     * 原生微信通过 `preferAdoptDisplay0Task = true` 走 `reclaimPackageToDisplay` 无损迁入活体聊天页。
     */
    fun launchNativeSplitPair(
        context: Context,
        nativeApp: InstalledLauncherApp,
        addedApp: InstalledLauncherApp,
        shizukuStatus: ShizukuStatus,
        nativeDirectSet: Set<String>,
        vdController: VdHostController,
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        isPortraitHost: Boolean,
        onOpenShizukuGuide: () -> Unit,
        onMessage: (String) -> Unit,
    ) {
        if (addedApp.packageName in nativeDirectSet || addedApp.appKey in nativeDirectSet) {
            launchOnNativeDisplay(context, addedApp.toHostTarget())
            onMessage("已使用原生屏打开「${addedApp.label}」")
            return
        }
        if (shizukuStatus != ShizukuStatus.READY) {
            onMessage("一步双窗需要 Shizuku / 无线调试授权")
            onOpenShizukuGuide()
            return
        }

        // 先温和清理旧的无关槽位（复用已存在的 nativeApp / addedApp 槽位避免重复建屏）
        val keepKeys = setOf(nativeApp.appKey, addedApp.appKey)
        val oldSlots = slotsById.values.toList()
        oldSlots.forEach { old ->
            if (old.app.appKey !in keepKeys) {
                vdController.closeSlot(old.slotId)
                slotsById.remove(old.slotId)
                lastActiveUptimeBySlot.remove(old.slotId)
            }
        }
        maximizedSlotId = null
        pendingOverflowApp = null

        val reusedNative = findSlotByAppKey(nativeApp.appKey)
        val reusedAdded = findSlotByAppKey(addedApp.appKey)
        val nativeSlotId = reusedNative?.slotId ?: "m2-slot-${mode2SlotCounter.getAndIncrement()}"
        val addedSlotId = reusedAdded?.slotId ?: "m2-slot-${mode2SlotCounter.getAndIncrement()}"

        val nativeSlot = reusedNative ?: WorkspaceSlotItem(nativeSlotId, nativeApp)
        val addedSlot = reusedAdded ?: WorkspaceSlotItem(addedSlotId, addedApp)
        slotsById[nativeSlotId] = nativeSlot
        slotsById[addedSlotId] = addedSlot

        val nativeLand = prefersLandscape(context, nativeApp, vdController, nativeSlotId)
        val addedLand = prefersLandscape(context, addedApp, vdController, addedSlotId)

        // 按图 2 -> 图 3 智能布局：横屏/视听类置顶 42%，否则新选应用置顶 48%
        val pairTree = if (isPortraitHost) {
            when {
                addedLand && !nativeLand -> BspNode.Branch(
                    nextBspBranchId(),
                    BspSplitAxis.VERTICAL,
                    0.42f,
                    BspNode.Leaf(addedSlotId),
                    BspNode.Leaf(nativeSlotId),
                )
                nativeLand && !addedLand -> BspNode.Branch(
                    nextBspBranchId(),
                    BspSplitAxis.VERTICAL,
                    0.42f,
                    BspNode.Leaf(nativeSlotId),
                    BspNode.Leaf(addedSlotId),
                )
                else -> BspNode.Branch(
                    nextBspBranchId(),
                    BspSplitAxis.VERTICAL,
                    0.48f,
                    BspNode.Leaf(addedSlotId),
                    BspNode.Leaf(nativeSlotId),
                )
            }
        } else {
            BspNode.Branch(
                nextBspBranchId(),
                BspSplitAxis.HORIZONTAL,
                0.50f,
                BspNode.Leaf(nativeSlotId),
                BspNode.Leaf(addedSlotId),
            )
        }

        triggerTransitionMask()
        bspRoot = pairTree
        markSlotTouched(nativeSlotId)
        markSlotTouched(addedSlotId)
        ShellSettings.recordOneStepMode2RecentApp(context, nativeApp.appKey)
        ShellSettings.recordOneStepMode2RecentApp(context, addedApp.appKey)

        val limits = computeLimitsBySlot(context, vdController)
        val layout = computeBspLayout(
            root = pairTree,
            stageWidthDp = stageWidthDp,
            stageHeightDp = stageHeightDp,
            dividerThicknessDp = MODE2_DIVIDER_THICKNESS_DP,
            limitsBySlot = limits,
        )

        fun ensureHosted(slot: WorkspaceSlotItem, reused: Boolean, adoptNative: Boolean) {
            val box = layout.boxes.firstOrNull { it.slotId == slot.slotId }
                ?: BspPaneBoxDp(slot.slotId, 0f, 0f, stageWidthDp, stageHeightDp * 0.5f)
            val lockedDpi = if (reused) vdController.slotsState.value[slot.slotId]?.viewport?.densityDpi ?: 0 else 0
            val spec = buildSpecForBox(
                density = density,
                widthDp = box.widthDp,
                heightDp = box.heightDp,
                hostWidthPx = hostWidthPx,
                hostHeightPx = hostHeightPx,
                hostDpi = hostDpi,
                packageName = slot.app.packageName,
                lockedDpi = lockedDpi,
            )
            val aspect = resolveSafeSlotAspect(slot.app.packageName, box.isLandscapeBox)
            if (reused) {
                vdController.switchSlotAspectWithSpec(slot.slotId, aspect, spec, slotScoped = true)
                vdController.wakeSlot(slot.slotId)
                vdController.ensureSlotHosted(slot.slotId, refreshSurface = false)
            } else {
                vdController.openOrUpdateSlot(
                    slotId = slot.slotId,
                    targetApp = slot.app.toHostTarget(),
                    aspect = aspect,
                    initialViewportOverride = spec,
                    preferAdoptDisplay0Task = adoptNative,
                )
            }
        }

        // 先迁入原生前台应用（微信）抢占活体 Task，再并行拉起新增应用（抖音）
        ensureHosted(nativeSlot, reused = reusedNative != null, adoptNative = true)
        ensureHosted(addedSlot, reused = reusedAdded != null, adoptNative = false)
        syncSuspendedSummary()
    }

    /** 原地替换指定窗格为新应用，保持拓扑比例不变。 */
    fun replaceSlotApp(
        context: Context,
        targetSlotId: String,
        newApp: InstalledLauncherApp,
        vdController: VdHostController,
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        adoptFromDefaultDisplay: Boolean = false,
        onMessage: (String) -> Unit,
    ) {
        val root = bspRoot ?: return
        if (!root.containsLeaf(targetSlotId)) return
        val existing = findSlotByAppKey(newApp.appKey)
        if (existing != null && existing.slotId != targetSlotId && root.containsLeaf(existing.slotId)) {
            // 若目标应用已在另一格运行 -> 直接两格互换
            bspRoot = bspSwapLeaves(root, targetSlotId, existing.slotId)
            markSlotTouched(existing.slotId)
            triggerTransitionMask()
            syncAllSlotViewports(
                density, stageWidthDp, stageHeightDp, hostWidthPx, hostHeightPx, hostDpi,
                vdController, computeLimitsBySlot(context, vdController),
            )
            syncSuspendedSummary()
            return
        }

        val newSlotId = "m2-slot-${mode2SlotCounter.getAndIncrement()}"
        val newItem = WorkspaceSlotItem(newSlotId, newApp)
        val replacedTree = bspReplaceLeaf(root, targetSlotId, newSlotId) ?: return

        triggerTransitionMask()
        vdController.closeSlot(targetSlotId)
        slotsById.remove(targetSlotId)
        lastActiveUptimeBySlot.remove(targetSlotId)
        slotsById[newSlotId] = newItem
        bspRoot = replacedTree
        markSlotTouched(newSlotId)
        ShellSettings.recordOneStepMode2RecentApp(context, newApp.appKey)

        val limits = computeLimitsBySlot(context, vdController)
        val layout = computeBspLayout(replacedTree, stageWidthDp, stageHeightDp, MODE2_DIVIDER_THICKNESS_DP, limits)
        val box = layout.boxes.firstOrNull { it.slotId == newSlotId }
            ?: BspPaneBoxDp(newSlotId, 0f, 0f, stageWidthDp, stageHeightDp)
        val spec = buildSpecForBox(
            density, box.widthDp, box.heightDp, hostWidthPx, hostHeightPx, hostDpi, newApp.packageName, 0,
        )
        vdController.openOrUpdateSlot(
            slotId = newSlotId,
            targetApp = newApp.toHostTarget(),
            aspect = resolveSafeSlotAspect(newApp.packageName, box.isLandscapeBox),
            initialViewportOverride = spec,
            preferAdoptDisplay0Task = adoptFromDefaultDisplay,
        )
        syncSuspendedSummary()
        onMessage("已替换为「${newApp.label}」")
    }

    /**
     * 从侧滑全局索引直接拖拽应用到指定窗口：
     * - [BspDockEdge.CENTER]：原地替换该窗口应用（若应用已在别格则直接互换）；
     * - [BspDockEdge.TOP]/[BspDockEdge.BOTTOM]/[BspDockEdge.LEFT]/[BspDockEdge.RIGHT]：
     *   在目标窗口指定边缘定向切分落位（若已在舞台中则移动并贴靠）。
     */
    fun insertAppAtTargetEdge(
        context: Context,
        app: InstalledLauncherApp,
        targetSlotId: String,
        edge: BspDockEdge,
        shizukuStatus: ShizukuStatus,
        nativeDirectSet: Set<String>,
        vdController: VdHostController,
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        maxPanes: Int,
        autoReplaceOldest: Boolean,
        onOpenShizukuGuide: () -> Unit,
        onMessage: (String) -> Unit,
    ) {
        if (app.packageName in nativeDirectSet || app.appKey in nativeDirectSet) {
            launchOnNativeDisplay(context, app.toHostTarget())
            onMessage("已使用原生屏打开「${app.label}」")
            return
        }
        if (shizukuStatus != ShizukuStatus.READY) {
            onMessage("定向分屏需要 Shizuku / 无线调试授权")
            onOpenShizukuGuide()
            return
        }
        val root = bspRoot ?: return
        if (!root.containsLeaf(targetSlotId)) return

        if (edge == BspDockEdge.CENTER) {
            replaceSlotApp(
                context = context,
                targetSlotId = targetSlotId,
                newApp = app,
                vdController = vdController,
                density = density,
                stageWidthDp = stageWidthDp,
                stageHeightDp = stageHeightDp,
                hostWidthPx = hostWidthPx,
                hostHeightPx = hostHeightPx,
                hostDpi = hostDpi,
                onMessage = onMessage,
            )
            return
        }

        // 若该应用已在舞台中 -> 转为移动并贴靠到目标窗边缘
        val existing = findSlotByAppKey(app.appKey)
        if (existing != null && root.containsLeaf(existing.slotId)) {
            if (existing.slotId == targetSlotId) {
                markSlotTouched(existing.slotId)
                vdController.focusSlot(existing.slotId)
                return
            }
            val moveRes = bspMoveAndDock(
                root = root,
                draggedSlotId = existing.slotId,
                targetSlotId = targetSlotId,
                edge = edge,
                stageWidthDp = stageWidthDp,
                stageHeightDp = stageHeightDp,
                dividerThicknessDp = MODE2_DIVIDER_THICKNESS_DP,
            )
            when (moveRes) {
                is BspDockResult.Applied -> {
                    maximizedSlotId = null
                    triggerTransitionMask()
                    bspRoot = moveRes.root
                    markSlotTouched(existing.slotId)
                    syncAllSlotViewports(
                        density, stageWidthDp, stageHeightDp, hostWidthPx, hostHeightPx, hostDpi,
                        vdController, computeLimitsBySlot(context, vdController),
                    )
                    syncSuspendedSummary()
                }
                BspDockResult.RejectedTooSmall -> onMessage("该方向空间不足，可改为拖至中心互换")
                BspDockResult.NoOp -> Unit
            }
            return
        }

        // 检查同屏窗口数量上限
        val effectiveMax = if (maxPanes <= 0) 0 else maxPanes.coerceIn(2, 64)
        if (effectiveMax > 0 && root.leafCount() >= effectiveMax) {
            if (autoReplaceOldest) {
                replaceSlotApp(
                    context = context,
                    targetSlotId = targetSlotId,
                    newApp = app,
                    vdController = vdController,
                    density = density,
                    stageWidthDp = stageWidthDp,
                    stageHeightDp = stageHeightDp,
                    hostWidthPx = hostWidthPx,
                    hostHeightPx = hostHeightPx,
                    hostDpi = hostDpi,
                    onMessage = onMessage,
                )
            } else {
                pendingOverflowApp = app
            }
            return
        }

        val newSlotId = "m2-slot-${mode2SlotCounter.getAndIncrement()}"
        val dockRes = bspInsertAtEdge(
            root = root,
            newSlotId = newSlotId,
            targetSlotId = targetSlotId,
            edge = edge,
            stageWidthDp = stageWidthDp,
            stageHeightDp = stageHeightDp,
            dividerThicknessDp = MODE2_DIVIDER_THICKNESS_DP,
        )
        when (dockRes) {
            BspDockResult.RejectedTooSmall -> {
                onMessage("该方向空间不足，可改为拖至中心直接替换该窗")
                return
            }
            BspDockResult.NoOp -> return
            is BspDockResult.Applied -> {
                maximizedSlotId = null
                triggerTransitionMask()
                slotsById[newSlotId] = WorkspaceSlotItem(newSlotId, app)
                bspRoot = dockRes.root
                markSlotTouched(newSlotId)
                ShellSettings.recordOneStepMode2RecentApp(context, app.appKey)

                val limits = computeLimitsBySlot(context, vdController)
                val layout = computeBspLayout(
                    root = dockRes.root,
                    stageWidthDp = stageWidthDp,
                    stageHeightDp = stageHeightDp,
                    dividerThicknessDp = MODE2_DIVIDER_THICKNESS_DP,
                    limitsBySlot = limits,
                )
                val newBox = layout.boxes.firstOrNull { it.slotId == newSlotId }
                    ?: BspPaneBoxDp(newSlotId, 0f, 0f, stageWidthDp, stageHeightDp)
                val newSpec = buildSpecForBox(
                    density, newBox.widthDp, newBox.heightDp, hostWidthPx, hostHeightPx, hostDpi, app.packageName, 0,
                )
                vdController.openOrUpdateSlot(
                    slotId = newSlotId,
                    targetApp = app.toHostTarget(),
                    aspect = resolveSafeSlotAspect(app.packageName, newBox.isLandscapeBox),
                    initialViewportOverride = newSpec,
                    preferAdoptDisplay0Task = false,
                )
                for (box in layout.boxes) {
                    if (box.slotId == newSlotId) continue
                    val oldSlot = slotsById[box.slotId] ?: continue
                    val lockedDpi = vdController.slotsState.value[box.slotId]?.viewport?.densityDpi ?: 0
                    val oldSpec = buildSpecForBox(
                        density, box.widthDp, box.heightDp, hostWidthPx, hostHeightPx, hostDpi, oldSlot.app.packageName, lockedDpi,
                    )
                    vdController.switchSlotAspectWithSpec(
                        box.slotId,
                        resolveSafeSlotAspect(oldSlot.app.packageName, box.isLandscapeBox),
                        oldSpec,
                        slotScoped = true,
                    )
                }
                syncSuspendedSummary()
            }
        }
    }

    /**
     * 屏幕方向变化（竖屏 ↔ 横屏 / 折叠屏展开收折）时自动轴向转置 BSP 树：
     * 保留全部活体虚拟屏不断流，例如竖屏「上 1 下 2」自动映射为横屏「左 1 右 2」。
     */
    fun applyOrientationChangeAndSync(
        isPortraitHost: Boolean,
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        vdController: VdHostController,
        limitsBySlot: Map<String, AppWindowLimitSpec>,
    ) {
        val prev = lastOrientationPortrait
        lastOrientationPortrait = isPortraitHost
        if (!hasActivePanes) return
        if (prev != null && prev != isPortraitHost && bspRoot.leafCount() >= 2) {
            bspRoot = bspTransposeAxes(bspRoot)
            triggerTransitionMask()
        }
        syncAllSlotViewports(
            density = density,
            stageWidthDp = stageWidthDp,
            stageHeightDp = stageHeightDp,
            hostWidthPx = hostWidthPx,
            hostHeightPx = hostHeightPx,
            hostDpi = hostDpi,
            vdController = vdController,
            limitsBySlot = limitsBySlot,
        )
    }

    /** 将当前多窗布局打包成可持久化的 [Mode2ComboPreset]。 */
    fun buildCurrentComboPreset(customName: String? = null): Mode2ComboPreset? {
        val root = bspRoot ?: return null
        val orderedApps = activeSlotsInOrder()
        if (orderedApps.size < 2) return null
        val autoName = customName?.trim().orEmpty().ifEmpty {
            orderedApps.take(3).joinToString(" + ") { it.app.label } +
                if (orderedApps.size > 3) " 等${orderedApps.size}窗" else ""
        }
        return Mode2ComboPreset.fromBsp(
            id = "m2p-${System.currentTimeMillis()}",
            name = autoName,
            root = root,
            appKeyForSlot = { slotId -> slotsById[slotId]?.app?.appKey },
        )
    }

    /**
     * 按叶子为 `appKey` 的 BSP 拓扑一键恢复/切换整屏多窗组合（同时支持模式二预设与模式一转换预设）。
     */
    fun launchBspAppKeyTree(
        appKeyTree: BspNode,
        presetName: String,
        context: Context,
        allApps: List<InstalledLauncherApp>,
        shizukuStatus: ShizukuStatus,
        nativeDirectSet: Set<String>,
        vdController: VdHostController,
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        onOpenShizukuGuide: () -> Unit,
        onMessage: (String) -> Unit,
    ) {
        if (shizukuStatus != ShizukuStatus.READY) {
            onMessage("加载多窗组合需要 Shizuku / 无线调试授权")
            onOpenShizukuGuide()
            return
        }
        val appByKey = allApps.associateBy { it.appKey }
        val appByPkg = allApps.filter { it.userId == 0 }.associateBy { it.packageName }
        val targetAppsByKey = LinkedHashMap<String, InstalledLauncherApp>()
        for (rawKey in appKeyTree.collectLeafIds()) {
            val resolved = appByKey[rawKey] ?: appByPkg[rawKey.substringBefore('@')] ?: continue
            if (resolved.packageName in nativeDirectSet || resolved.appKey in nativeDirectSet) continue
            targetAppsByKey[rawKey] = resolved
        }
        if (targetAppsByKey.size < 2) {
            onMessage("该组合中可用多窗应用不足 2 个（已卸载或在原生直出名单中）")
            return
        }

        // 复用已活着的对应应用槽位，温和关闭其它无关槽位
        val desiredAppKeys = targetAppsByKey.values.map { it.appKey }.toSet()
        slotsById.values.toList().forEach { old ->
            if (old.app.appKey !in desiredAppKeys) {
                vdController.closeSlot(old.slotId)
                slotsById.remove(old.slotId)
                lastActiveUptimeBySlot.remove(old.slotId)
            }
        }
        maximizedSlotId = null
        pendingOverflowApp = null

        val assignedSlotIds = LinkedHashMap<String, WorkspaceSlotItem>()
        val reusedIds = HashSet<String>()
        for ((leafKey, app) in targetAppsByKey) {
            val reused = findSlotByAppKey(app.appKey)?.takeIf { it.slotId !in reusedIds }
            val slotId = reused?.slotId ?: "m2-slot-${mode2SlotCounter.getAndIncrement()}"
            val item = reused ?: WorkspaceSlotItem(slotId, app)
            if (reused != null) reusedIds.add(slotId)
            slotsById[slotId] = item
            assignedSlotIds[leafKey] = item
        }

        fun remapToSlots(node: BspNode): BspNode? = when (node) {
            is BspNode.Leaf -> assignedSlotIds[node.slotId]?.let { BspNode.Leaf(it.slotId) }
            is BspNode.Branch -> {
                val f = remapToSlots(node.first)
                val s = remapToSlots(node.second)
                when {
                    f == null -> s
                    s == null -> f
                    else -> node.copy(branchId = nextBspBranchId(), first = f, second = s)
                }
            }
        }

        val finalTree = remapToSlots(appKeyTree) ?: return
        triggerTransitionMask()
        bspRoot = finalTree
        val orderedIds = finalTree.collectLeafIds()
        orderedIds.forEach { markSlotTouched(it) }

        val limits = computeLimitsBySlot(context, vdController)
        val layout = computeBspLayout(finalTree, stageWidthDp, stageHeightDp, MODE2_DIVIDER_THICKNESS_DP, limits)
        for (box in layout.boxes) {
            val slot = slotsById[box.slotId] ?: continue
            val isReused = box.slotId in reusedIds
            val lockedDpi = if (isReused) vdController.slotsState.value[box.slotId]?.viewport?.densityDpi ?: 0 else 0
            val spec = buildSpecForBox(
                density, box.widthDp, box.heightDp, hostWidthPx, hostHeightPx, hostDpi, slot.app.packageName, lockedDpi,
            )
            val aspect = resolveSafeSlotAspect(slot.app.packageName, box.isLandscapeBox)
            if (isReused) {
                vdController.switchSlotAspectWithSpec(box.slotId, aspect, spec, slotScoped = true)
                vdController.wakeSlot(box.slotId)
                vdController.ensureSlotHosted(box.slotId, refreshSurface = false)
            } else {
                vdController.openOrUpdateSlot(
                    slotId = box.slotId,
                    targetApp = slot.app.toHostTarget(),
                    aspect = aspect,
                    initialViewportOverride = spec,
                    preferAdoptDisplay0Task = false,
                )
            }
            ShellSettings.recordOneStepMode2RecentApp(context, slot.app.appKey)
        }
        syncSuspendedSummary()
        onMessage("已启动组合「$presetName」")
    }

    /**
     * 关闭指定窗格并自动回缩布局：
     * - 若剩余 ≥ 2 个窗口：自动无缝回缩并同步全部视口（4 → 3 → 2）；
     * - 若只剩最后 1 个窗口：直接将该唯一窗口无损弹射回原生物理主屏 Display #0 全屏运行，清空虚拟屏会话；
     * - 若已 0 窗：返回 true 通知宿主回到系统桌面。
     */
    fun closeSlotAndCollapse(
        context: Context,
        slotId: String,
        vdController: VdHostController,
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        closeUnderlyingSlot: Boolean = true,
        autoEjectLastSingleToNative: Boolean = true,
    ): Boolean {
        val nextTree = bspRemoveLeaf(bspRoot, slotId)
        if (closeUnderlyingSlot) {
            vdController.closeSlot(slotId)
        }
        slotsById.remove(slotId)
        lastActiveUptimeBySlot.remove(slotId)
        if (maximizedSlotId == slotId) maximizedSlotId = null
        if (rootBackConfirmSlotId == slotId) rootBackConfirmSlotId = null

        if (nextTree == null) {
            bspRoot = null
            focusedSlotId = null
            syncSuspendedSummary()
            return true
        }

        // 只剩最后 1 个软件 -> 直接无损弹射回原生物理主屏全屏运行
        if (autoEjectLastSingleToNative && nextTree is BspNode.Leaf) {
            val soleSlot = slotsById[nextTree.slotId]
            bspRoot = null
            slotsById.clear()
            lastActiveUptimeBySlot.clear()
            focusedSlotId = null
            maximizedSlotId = null
            rootBackConfirmSlotId = null
            pendingOverflowApp = null
            showQuickDrawer = false
            showAllAppsPicker = false
            showVirtualProxyInput = false
            syncSuspendedSummary()

            if (soleSlot != null) {
                vdController.ejectSlotToNativeDisplay(soleSlot.slotId) { ok ->
                    if (!ok) {
                        launchNativeAppWithCloneFallback(context, soleSlot.app.toHostTarget(), vdController)
                    }
                }
                // 已把原生应用置前，不要再把宿主 moveTaskToBack 误切回桌面
                return false
            }
            return true
        }

        bspRoot = nextTree
        triggerTransitionMask()
        if (focusedSlotId == slotId || focusedSlotId == null) {
            focusedSlotId = nextTree.collectLeafIds().firstOrNull()
        }
        syncAllSlotViewports(
            density, stageWidthDp, stageHeightDp, hostWidthPx, hostHeightPx, hostDpi,
            vdController, computeLimitsBySlot(context, vdController),
        )
        syncSuspendedSummary()
        return false
    }

    /** 弹射指定窗格回原生物理主屏 Display #0；若场上仅剩 1 窗则一并清理，让弹出的应用独占原生全屏。 */
    fun ejectSlotToNative(
        context: Context,
        slotId: String,
        vdController: VdHostController,
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        onMessage: (String) -> Unit,
    ): Boolean {
        val item = slotsById[slotId] ?: return false
        val remainingCountAfter = (bspRoot.leafCount() - 1).coerceAtLeast(0)
        vdController.ejectSlotToNativeDisplay(slotId) { ok ->
            if (!ok) {
                launchNativeAppWithCloneFallback(context, item.app.toHostTarget(), vdController) { localOk ->
                    if (!localOk) {
                        onMessage("无法在原生屏打开「${item.app.label}」")
                    }
                }
            }
        }
        onMessage("已将「${item.app.label}」切回原生全屏")
        if (remainingCountAfter <= 1) {
            // 释放剩余单窗，不把第二个应用再弹出来盖住用户刚选的原生全屏应用
            slotsById.keys.filter { it != slotId }.forEach { vdController.closeSlot(it) }
            slotsById.clear()
            lastActiveUptimeBySlot.clear()
            bspRoot = null
            focusedSlotId = null
            maximizedSlotId = null
            syncSuspendedSummary()
            return false
        }
        return closeSlotAndCollapse(
            context = context,
            slotId = slotId,
            vdController = vdController,
            density = density,
            stageWidthDp = stageWidthDp,
            stageHeightDp = stageHeightDp,
            hostWidthPx = hostWidthPx,
            hostHeightPx = hostHeightPx,
            hostDpi = hostDpi,
            closeUnderlyingSlot = false,
            autoEjectLastSingleToNative = false,
        )
    }

    fun closeAll(vdController: VdHostController) {
        slotsById.keys.toList().forEach { vdController.closeSlot(it) }
        slotsById.clear()
        lastActiveUptimeBySlot.clear()
        bspRoot = null
        focusedSlotId = null
        maximizedSlotId = null
        pendingOverflowApp = null
        showQuickDrawer = false
        showAllAppsPicker = false
        showVirtualProxyInput = false
        showTransferShelf = false
        showComboPresetsSheet = false
        lastOrientationPortrait = null
        syncSuspendedSummary()
    }

    fun executeIncomingCommand(
        cmd: Mode2LaunchCommand,
        context: Context,
        allApps: List<InstalledLauncherApp>,
        shizukuStatus: ShizukuStatus,
        nativeDirectSet: Set<String>,
        vdController: VdHostController,
        density: Density,
        stageWidthDp: Float,
        stageHeightDp: Float,
        hostWidthPx: Int,
        hostHeightPx: Int,
        hostDpi: Int,
        isPortraitHost: Boolean,
        maxPanes: Int,
        autoReplaceOldest: Boolean,
        onOpenShizukuGuide: () -> Unit,
        onOpenControlHub: () -> Unit,
        onMessage: (String) -> Unit,
    ) {
        fun resolveApp(pkg: String, act: String, userId: Int, fallbackLabel: String): InstalledLauncherApp {
            return allApps.firstOrNull { it.packageName == pkg && it.userId == userId }
                ?: allApps.firstOrNull { it.packageName == pkg && it.userId == 0 }?.copy(userId = userId)
                ?: InstalledLauncherApp(
                    packageName = pkg,
                    activityName = act,
                    label = fallbackLabel.ifBlank { pkg.substringAfterLast('.') },
                    categoryScore = 10,
                    userId = userId,
                )
        }

        when (cmd) {
            is Mode2LaunchCommand.OpenSingle -> {
                val target = resolveApp(cmd.packageName, cmd.activityName, cmd.userId, cmd.label)
                // 非白名单显式接管的单应用启动且场上无活跃多窗时，直接原生全屏运行不套虚拟屏壳
                if (!hasActivePanes && !cmd.adoptFromDefaultDisplay) {
                    ShellSettings.recordOneStepMode2RecentApp(context, target.appKey)
                    launchNativeAppWithCloneFallback(context, target.toHostTarget(), vdController)
                    return
                }
                addOrFocusApp(
                    context = context,
                    app = target,
                    shizukuStatus = shizukuStatus,
                    nativeDirectSet = nativeDirectSet,
                    vdController = vdController,
                    density = density,
                    stageWidthDp = stageWidthDp,
                    stageHeightDp = stageHeightDp,
                    hostWidthPx = hostWidthPx,
                    hostHeightPx = hostHeightPx,
                    hostDpi = hostDpi,
                    isPortraitHost = isPortraitHost,
                    maxPanes = maxPanes,
                    autoReplaceOldest = autoReplaceOldest,
                    adoptFromDefaultDisplay = cmd.adoptFromDefaultDisplay,
                    onOpenShizukuGuide = onOpenShizukuGuide,
                    onMessage = onMessage,
                )
            }

            is Mode2LaunchCommand.SplitNativePair -> {
                val nativeApp = resolveApp(
                    cmd.nativeTask.packageName,
                    cmd.nativeTask.activityName,
                    cmd.nativeTask.userId,
                    cmd.nativeTask.label,
                )
                val addedApp = resolveApp(
                    cmd.addedPackage,
                    cmd.addedActivity,
                    cmd.addedUserId,
                    cmd.addedLabel,
                )
                launchNativeSplitPair(
                    context = context,
                    nativeApp = nativeApp,
                    addedApp = addedApp,
                    shizukuStatus = shizukuStatus,
                    nativeDirectSet = nativeDirectSet,
                    vdController = vdController,
                    density = density,
                    stageWidthDp = stageWidthDp,
                    stageHeightDp = stageHeightDp,
                    hostWidthPx = hostWidthPx,
                    hostHeightPx = hostHeightPx,
                    hostDpi = hostDpi,
                    isPortraitHost = isPortraitHost,
                    onOpenShizukuGuide = onOpenShizukuGuide,
                    onMessage = onMessage,
                )
            }

            Mode2LaunchCommand.RestoreSession -> {
                showQuickDrawer = false
                showAllAppsPicker = false
                activeSlotsInOrder().forEach { slot ->
                    vdController.wakeSlot(slot.slotId)
                }
            }

            is Mode2LaunchCommand.OpenAllAppsIndex -> {
                pendingPairNativeTask = cmd.pairWithNativeTask
                showQuickDrawer = false
                showAllAppsPicker = true
            }

            Mode2LaunchCommand.OpenControlHub -> {
                onOpenControlHub()
            }

            Mode2LaunchCommand.OpenShizukuGuide -> {
                onOpenShizukuGuide()
            }

            is Mode2LaunchCommand.LaunchComboPreset -> {
                val mode2Preset = ShellSettings.oneStepMode2ComboPresets(context)
                    .mapNotNull { Mode2ComboPreset.deserialize(it) }
                    .firstOrNull { it.id == cmd.presetId }
                if (mode2Preset != null) {
                    val tree = deserializeBspTreeOfAppKeys(mode2Preset.serializedTree)
                    if (tree != null) {
                        launchBspAppKeyTree(
                            appKeyTree = tree,
                            presetName = mode2Preset.name,
                            context = context,
                            allApps = allApps,
                            shizukuStatus = shizukuStatus,
                            nativeDirectSet = nativeDirectSet,
                            vdController = vdController,
                            density = density,
                            stageWidthDp = stageWidthDp,
                            stageHeightDp = stageHeightDp,
                            hostWidthPx = hostWidthPx,
                            hostHeightPx = hostHeightPx,
                            hostDpi = hostDpi,
                            onOpenShizukuGuide = onOpenShizukuGuide,
                            onMessage = onMessage,
                        )
                        return
                    }
                }
                val mode1Preset = ShellSettings.oneStepSavedComboPresets(context)
                    .mapNotNull { WorkspaceComboPreset.deserialize(it) }
                    .firstOrNull { it.id == cmd.presetId }
                val converted = mode1Preset?.let { workspaceComboPresetToBspAppKeyTree(it) }
                if (mode1Preset != null && converted != null) {
                    launchBspAppKeyTree(
                        appKeyTree = converted,
                        presetName = mode1Preset.name,
                        context = context,
                        allApps = allApps,
                        shizukuStatus = shizukuStatus,
                        nativeDirectSet = nativeDirectSet,
                        vdController = vdController,
                        density = density,
                        stageWidthDp = stageWidthDp,
                        stageHeightDp = stageHeightDp,
                        hostWidthPx = hostWidthPx,
                        hostHeightPx = hostHeightPx,
                        hostDpi = hostDpi,
                        onOpenShizukuGuide = onOpenShizukuGuide,
                        onMessage = onMessage,
                    )
                } else {
                    onMessage("未找到对应的多窗组合预设")
                }
            }
        }
    }

    private fun launchNativeAppWithCloneFallback(
        context: Context,
        target: com.qingke.desk.hosting.HostTarget,
        vdController: VdHostController,
        onComplete: (Boolean) -> Unit = {},
    ) {
        if (target.userId != 0 && findUserHandle(context, target.userId) == null && vdController.isShellReady()) {
            val cmd = buildShellStartUserAppCommand(target)
            if (cmd != null) {
                vdController.execShellAction(cmd) { res ->
                    if (res.isSuccess) {
                        onComplete(true)
                    } else {
                        onComplete(launchOnNativeDisplay(context, target))
                    }
                }
                return
            }
        }
        onComplete(launchOnNativeDisplay(context, target))
    }

    companion object {
        const val MODE2_TOP_BAR_HEIGHT_DP = 28f
        const val MODE2_DIVIDER_THICKNESS_DP = 3.5f

        /** 微信等纯竖屏聊天生态避免误落入 `SlotAspect.LANDSCAPE (sw617dp)` 触发平板/大屏双栏布局。 */
        fun resolveSafeSlotAspect(packageName: String?, isLandscapeBox: Boolean): SlotAspect {
            if (packageName == "com.tencent.mm" || packageName == "com.tencent.wework") {
                return SlotAspect.PORTRAIT
            }
            return if (isLandscapeBox) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
        }

        fun buildSpecForBox(
            density: Density,
            widthDp: Float,
            heightDp: Float,
            hostWidthPx: Int,
            hostHeightPx: Int,
            hostDpi: Int,
            packageName: String?,
            lockedDpi: Int,
            topBarHeightDp: Float = MODE2_TOP_BAR_HEIGHT_DP,
        ): SlotViewportSpec {
            val contentHDp = (heightDp - topBarHeightDp).coerceAtLeast(96f)
            val isPortraitLockedChat = packageName == "com.tencent.mm" || packageName == "com.tencent.wework"
            return with(density) {
                val rawPaneW = widthDp.dp.roundToPx().coerceAtLeast(120)
                val rawPaneH = contentHDp.dp.roundToPx().coerceAtLeast(120)
                val baseSpec = computeSplitPaneViewportSpec(
                    packageName = packageName,
                    paneWidthPx = rawPaneW,
                    paneHeightPx = rawPaneH,
                    hostWidthPx = hostWidthPx.coerceAtLeast(360),
                    hostHeightPx = hostHeightPx.coerceAtLeast(360),
                    hostDensityDpi = hostDpi,
                    lockedDensityDpi = lockedDpi,
                    preferLandscape = !isPortraitLockedChat && (widthDp > contentHDp * 1.08f),
                )
                if (isPortraitLockedChat && baseSpec.logicalWidth >= baseSpec.logicalHeight) {
                    // 微信在逻辑宽 >= 逻辑高（横屏方向）下会激活平板左右双栏模式；保证逻辑高度略大于逻辑宽度锁住竖屏单栏
                    val evenH = ((baseSpec.logicalWidth + 6) / 2) * 2
                    baseSpec.copy(logicalHeight = evenH)
                } else {
                    baseSpec
                }
            }
        }
    }
}
