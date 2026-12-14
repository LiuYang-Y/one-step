package com.qingke.desk.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.qingke.desk.core.ui.rememberReduceMotionEnabled
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.ui.OneStepSlotSnapshotRegistry
import com.qingke.desk.hosting.ui.OneStepSlotView
import com.qingke.desk.hosting.ui.SlotRenderMode
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

internal val CalmDecelerateEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

internal enum class TransitionZoneType {
    MAIN,
    SIDE,
    TOP,
    TOP_STRIP,
    FULLSCREEN,
}

@Immutable
internal data class TransitionZoneKey(
    val type: TransitionZoneType,
    val index: Int = -1,
)

internal val MainZone = TransitionZoneKey(TransitionZoneType.MAIN)
internal val SideZone = TransitionZoneKey(TransitionZoneType.SIDE)
internal val TopStripZone = TransitionZoneKey(TransitionZoneType.TOP_STRIP)
internal val FullscreenZone = TransitionZoneKey(TransitionZoneType.FULLSCREEN)
internal fun topZone(index: Int): TransitionZoneKey = TransitionZoneKey(TransitionZoneType.TOP, index)

internal enum class LiveSlotRole {
    TOP,
    MAIN,
    SIDE,
}

@Immutable
internal data class LiveSlotPlacement(
    val slot: WorkspaceSlotItem,
    val role: LiveSlotRole,
    val zoneKey: TransitionZoneKey,
    val slotAspect: SlotAspect,
    val visible: Boolean,
    val topIndex: Int = -1,
    val isFullscreen: Boolean = false,
)

@Stable
internal class WorkspaceSlotBounds {
    private val rawRects = mutableStateMapOf<TransitionZoneKey, Rect>()
    var rootOrigin by mutableStateOf(Offset.Zero)
    var topStripScrollPx by mutableFloatStateOf(0f)
    var topStripScrollState: ScrollState? = null
    var topStripCellWidthPx by mutableFloatStateOf(0f)
    var topStripCellHeightPx by mutableFloatStateOf(0f)
    var topStripGapPx by mutableFloatStateOf(0f)
    var topStripInfinite by mutableStateOf(false)
    var topStripVertical by mutableStateOf(false)

    fun update(key: TransitionZoneKey, boundsInRoot: Rect) {
        if (!boundsInRoot.isEmpty) {
            rawRects[key] = boundsInRoot
        }
    }

    fun currentTopStripScrollPx(): Float =
        if (topStripInfinite) (topStripScrollState?.value?.toFloat() ?: topStripScrollPx) else 0f

    fun unScrolledRelativeRect(key: TransitionZoneKey): Rect? {
        if (topStripInfinite && key.type == TransitionZoneType.TOP && key.index >= 0) {
            val stripRaw = rawRects[TopStripZone]
            if (stripRaw != null && !stripRaw.isEmpty) {
                val strip = stripRaw.translate(-rootOrigin)
                if (topStripVertical) {
                    val cellH = topStripCellHeightPx
                    if (cellH > 1f) {
                        val top = strip.top + key.index * (cellH + topStripGapPx)
                        return Rect(strip.left, top, strip.right, top + cellH)
                    }
                } else {
                    val cellW = topStripCellWidthPx
                    if (cellW > 1f) {
                        val left = strip.left + key.index * (cellW + topStripGapPx)
                        return Rect(left, strip.top, left + cellW, strip.bottom)
                    }
                }
            }
        }
        val raw = rawRects[key] ?: return null
        if (raw.isEmpty) return null
        return raw.translate(-rootOrigin)
    }

    fun relativeRect(key: TransitionZoneKey): Rect? {
        val base = unScrolledRelativeRect(key) ?: return null
        if (topStripInfinite && key.type == TransitionZoneType.TOP && key.index >= 0) {
            val scroll = currentTopStripScrollPx()
            if (scroll != 0f) {
                return if (topStripVertical) base.translate(0f, -scroll) else base.translate(-scroll, 0f)
            }
        }
        return base
    }
}

/**
 * 统一活体槽位舞台（Unified Live Slot Stage）：
 * 所有活跃虚拟屏槽位均以 `key(slot.slotId)` 扁平挂载在同一层，每个槽位始终持有唯一的
 * `OneStepSlotView(TextureView)`。主屏/顶部副窗/侧边竖屏副窗之间切换时，直接对活体
 * `TextureView` 做近临界阻尼弹簧 `graphicsLayer` 形变与位移，零重建、零重影、零闪烁。
 */
internal sealed interface TopDragDropTarget {
    data class TopSlot(val index: Int) : TopDragDropTarget
    data object MainStage : TopDragDropTarget
    data object SideStage : TopDragDropTarget
}

internal fun resolveTopDragDropTarget(
    fromIndex: Int,
    slotCount: Int,
    dragCenter: Offset,
    topSlotRects: Map<Int, Rect>,
    topStripRect: Rect?,
    mainRect: Rect?,
    sideRect: Rect?,
    verticalStrip: Boolean = false,
): TopDragDropTarget? {
    val inStripBand = if (topStripRect != null) {
        if (verticalStrip) {
            dragCenter.x >= topStripRect.left - 28f && dragCenter.x <= topStripRect.right + 28f &&
                dragCenter.y >= topStripRect.top - 24f && dragCenter.y <= topStripRect.bottom + 24f
        } else {
            dragCenter.y >= topStripRect.top - 28f && dragCenter.y <= topStripRect.bottom + 28f
        }
    } else {
        false
    }
    if (inStripBand) {
        var matchedIdx: Int? = null
        var bestDist = Float.MAX_VALUE
        for (idx in 0 until slotCount) {
            val r = topSlotRects[idx] ?: continue
            if (verticalStrip) {
                if (dragCenter.y >= r.top && dragCenter.y <= r.bottom) {
                    matchedIdx = idx
                    break
                }
                val centerY = (r.top + r.bottom) * 0.5f
                val dist = abs(dragCenter.y - centerY)
                if (dist < bestDist) {
                    bestDist = dist
                    matchedIdx = idx
                }
            } else {
                if (dragCenter.x >= r.left && dragCenter.x <= r.right) {
                    matchedIdx = idx
                    break
                }
                val centerX = (r.left + r.right) * 0.5f
                val dist = abs(dragCenter.x - centerX)
                if (dist < bestDist) {
                    bestDist = dist
                    matchedIdx = idx
                }
            }
        }
        return if (matchedIdx != null && matchedIdx != fromIndex) {
            TopDragDropTarget.TopSlot(matchedIdx)
        } else {
            null
        }
    }
    if (sideRect != null && sideRect.contains(dragCenter)) {
        return TopDragDropTarget.SideStage
    }
    if (mainRect != null && mainRect.contains(dragCenter)) {
        return TopDragDropTarget.MainStage
    }
    return null
}

@Composable
internal fun UnifiedLiveSlotsLayer(
    placements: List<LiveSlotPlacement>,
    bounds: WorkspaceSlotBounds,
    isPortraitLayout: Boolean,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onTopTap: (Int) -> Unit,
    onTopDismiss: (Int) -> Unit,
    onMainStash: () -> Unit,
    onMainMoveToSide: () -> Unit,
    onMainShowLauncher: () -> Unit,
    onMainToggleFullscreen: () -> Unit,
    onMainClose: () -> Unit,
    onSideSwapWithMain: () -> Unit,
    onSideClose: () -> Unit,
    modifier: Modifier = Modifier,
    topSlotCount: Int = 4,
    verticalSubStrip: Boolean = false,
    instantLayoutSync: Boolean = false,
    activeDropTarget: TopDragDropTarget? = null,
    onTopDragTargetChange: (TopDragDropTarget?) -> Unit = {},
    onTopDragEdgeScroll: (Float) -> Unit = {},
    onTopDropOnTop: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> },
    onTopDropOnMain: (fromIndex: Int) -> Unit = {},
    onTopDropOnSide: (fromIndex: Int) -> Unit = {},
    onTopHorizontalScrollDelta: ((Float) -> Unit)? = null,
    onTopHorizontalScrollEnd: ((Float) -> Unit)? = null,
    onTopVerticalScrollDelta: ((Float) -> Unit)? = null,
    onTopVerticalScrollEnd: ((Float) -> Unit)? = null,
    onMainOpenTransfer: () -> Unit = {},
    onMainEjectToNative: () -> Unit = {},
    onSideEjectToNative: () -> Unit = {},
    onSideToggleCollapse: (() -> Unit)? = null,
    onMainExpandCollapsedTopMedia: (() -> Unit)? = null,
    onSlotInteracted: (String) -> Unit = {},
    useSurfaceViewEngine: Boolean = false,
    transitionSnapshots: Map<String, ImageBitmap> = emptyMap(),
    onConsumeTransitionSnapshot: (String) -> Unit = {},
    frozenTopThumbs: Map<String, ImageBitmap> = emptyMap(),
    pinnedLiveTopSlotIds: Set<String> = emptySet(),
    showKeepLivePinButton: Boolean = true,
    onToggleTopSlotKeepLive: (String) -> Unit = {},
    onTopSlotWakeInteraction: (String) -> Unit = {},
) {
    Box(modifier = modifier.fillMaxSize()) {
        for (placement in placements) {
            key(placement.slot.slotId) {
                AnimatedLiveSlotCard(
                    placement = placement,
                    bounds = bounds,
                    isPortraitLayout = isPortraitLayout,
                    vdController = vdController,
                    onOpenShizukuGuide = onOpenShizukuGuide,
                    topSlotCount = topSlotCount,
                    verticalSubStrip = verticalSubStrip,
                    instantLayoutSync = instantLayoutSync,
                    activeDropTarget = activeDropTarget,
                    onTopDragTargetChange = onTopDragTargetChange,
                    onTopDragEdgeScroll = onTopDragEdgeScroll,
                    onTopDropOnTop = onTopDropOnTop,
                    onTopDropOnMain = onTopDropOnMain,
                    onTopDropOnSide = onTopDropOnSide,
                    onTopTap = {
                        onTopSlotWakeInteraction(placement.slot.slotId)
                        onTopTap(placement.topIndex)
                    },
                    onTopDismiss = {
                        onTopSlotWakeInteraction(placement.slot.slotId)
                        onTopDismiss(placement.topIndex)
                    },
                    onTopHorizontalScrollDelta = onTopHorizontalScrollDelta,
                    onTopHorizontalScrollEnd = onTopHorizontalScrollEnd,
                    onTopVerticalScrollDelta = onTopVerticalScrollDelta,
                    onTopVerticalScrollEnd = onTopVerticalScrollEnd,
                    onMainStash = onMainStash,
                    onMainMoveToSide = onMainMoveToSide,
                    onMainShowLauncher = onMainShowLauncher,
                    onMainToggleFullscreen = onMainToggleFullscreen,
                    onMainOpenTransfer = onMainOpenTransfer,
                    onMainEjectToNative = onMainEjectToNative,
                    onMainClose = onMainClose,
                    onSideSwapWithMain = onSideSwapWithMain,
                    onSideEjectToNative = onSideEjectToNative,
                    onSideToggleCollapse = onSideToggleCollapse,
                    onMainExpandCollapsedTopMedia = onMainExpandCollapsedTopMedia,
                    onSideClose = onSideClose,
                    onSlotInteracted = onSlotInteracted,
                    useSurfaceViewEngine = useSurfaceViewEngine,
                    externalTransitionSnapshot = transitionSnapshots[placement.slot.slotId],
                    onConsumeTransitionSnapshot = { onConsumeTransitionSnapshot(placement.slot.slotId) },
                    frozenTopThumb = if (placement.role == LiveSlotRole.TOP) frozenTopThumbs[placement.slot.slotId] else null,
                    isTopSlotPinnedLive = placement.slot.slotId in pinnedLiveTopSlotIds,
                    showKeepLivePinButton = showKeepLivePinButton,
                    onToggleTopSlotKeepLive = { onToggleTopSlotKeepLive(placement.slot.slotId) },
                    onTopSlotWakeInteraction = { onTopSlotWakeInteraction(placement.slot.slotId) },
                )
            }
        }
    }
}

private class SlotCardMotionHolder {
    var prevRect: Rect? = null
    var lastRenderedRect: Rect? = null
    var prevTopIndex: Int = -1
    var animFromRect: Rect? = null
    var animToRect: Rect? = null
    var movingToMain: Boolean = false
    var lastRenderMode: SlotRenderMode? = null
    var pendingBridgeBitmap: ImageBitmap? = null
    @Volatile
    var usePendingStart: Boolean = false
}

@Stable
private class SlotDragOffsetState {
    var offset by mutableStateOf(Offset.Zero)
}

@Composable
private fun AnimatedLiveSlotCard(
    placement: LiveSlotPlacement,
    bounds: WorkspaceSlotBounds,
    isPortraitLayout: Boolean,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    topSlotCount: Int,
    verticalSubStrip: Boolean,
    instantLayoutSync: Boolean,
    activeDropTarget: TopDragDropTarget?,
    onTopDragTargetChange: (TopDragDropTarget?) -> Unit,
    onTopDragEdgeScroll: (Float) -> Unit,
    onTopDropOnTop: (fromIndex: Int, toIndex: Int) -> Unit,
    onTopDropOnMain: (fromIndex: Int) -> Unit,
    onTopDropOnSide: (fromIndex: Int) -> Unit,
    onTopTap: () -> Unit,
    onTopDismiss: () -> Unit,
    onTopHorizontalScrollDelta: ((Float) -> Unit)?,
    onTopHorizontalScrollEnd: ((Float) -> Unit)?,
    onTopVerticalScrollDelta: ((Float) -> Unit)?,
    onTopVerticalScrollEnd: ((Float) -> Unit)?,
    onMainStash: () -> Unit,
    onMainMoveToSide: () -> Unit,
    onMainShowLauncher: () -> Unit,
    onMainToggleFullscreen: () -> Unit,
    onMainOpenTransfer: () -> Unit = {},
    onMainEjectToNative: () -> Unit = {},
    onMainClose: () -> Unit,
    onSideSwapWithMain: () -> Unit,
    onSideEjectToNative: () -> Unit = {},
    onSideToggleCollapse: (() -> Unit)?,
    onMainExpandCollapsedTopMedia: (() -> Unit)? = null,
    onSideClose: () -> Unit,
    onSlotInteracted: (String) -> Unit = {},
    useSurfaceViewEngine: Boolean = false,
    externalTransitionSnapshot: ImageBitmap? = null,
    onConsumeTransitionSnapshot: () -> Unit = {},
    frozenTopThumb: ImageBitmap? = null,
    isTopSlotPinnedLive: Boolean = false,
    showKeepLivePinButton: Boolean = true,
    onToggleTopSlotKeepLive: () -> Unit = {},
    onTopSlotWakeInteraction: () -> Unit = {},
) {
    val baseRect = bounds.unScrolledRelativeRect(placement.zoneKey) ?: return
    if (baseRect.width <= 1f || baseRect.height <= 1f) return

    val density = LocalDensity.current
    val reduceMotion = rememberReduceMotionEnabled()
    val holder = remember { SlotCardMotionHolder() }
    val moveProgress = remember { Animatable(1f) }
    var isAnimatingMove by remember { mutableStateOf(false) }
    var moveAnimNonce by remember { mutableIntStateOf(0) }

    val currentOnTopDragTargetChange by rememberUpdatedState(onTopDragTargetChange)
    val currentOnTopDragEdgeScroll by rememberUpdatedState(onTopDragEdgeScroll)
    val currentOnTopDropOnTop by rememberUpdatedState(onTopDropOnTop)
    val currentOnTopDropOnMain by rememberUpdatedState(onTopDropOnMain)
    val currentOnTopDropOnSide by rememberUpdatedState(onTopDropOnSide)
    val currentOnTopSlotWakeInteraction by rememberUpdatedState(onTopSlotWakeInteraction)
    val currentOnConsumeTransitionSnapshot by rememberUpdatedState(onConsumeTransitionSnapshot)

    var isDragging by remember { mutableStateOf(false) }
    val dragState = remember { SlotDragOffsetState() }
    var localBridgeSnap by remember { mutableStateOf<ImageBitmap?>(null) }

    fun resolveTargetRect(): Rect {
        if (placement.role == LiveSlotRole.TOP && bounds.topStripInfinite) {
            val scroll = bounds.currentTopStripScrollPx()
            if (scroll != 0f) {
                return if (bounds.topStripVertical) baseRect.translate(0f, -scroll) else baseRect.translate(-scroll, 0f)
            }
        }
        return baseRect
    }

    fun readMoveProgress(): Float {
        val progress = moveProgress.value.coerceIn(0f, 1f)
        return if (holder.usePendingStart) 0f else progress
    }

    fun readChromeMoveProgress(): Float {
        val progress = moveProgress.value.coerceIn(0f, 1f)
        if (holder.animFromRect == null && !isAnimatingMove) return 1f
        return if (holder.usePendingStart) 0f else progress
    }

    fun resolveCurRect(target: Rect): Rect {
        val from = holder.animFromRect ?: return target
        val p = readMoveProgress()
        return if (p < 0.999f) lerpRect(from, target, p) else target
    }

    val enterProgress = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(reduceMotion) {
        if (reduceMotion) {
            enterProgress.snapTo(1f)
        } else if (enterProgress.value < 1f) {
            enterProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 260, easing = CalmDecelerateEasing),
            )
        }
    }

    // 先在组合期同步计算位置变更与待启动插值起点，确保第 0 帧即准确获知 activelyMoving，绝不提前抢跑切换 SurfaceView
    val prevSnapshot = holder.prevRect
    val rectChanged = prevSnapshot != null && (
        abs(prevSnapshot.left - baseRect.left) > 3f ||
            abs(prevSnapshot.top - baseRect.top) > 3f ||
            abs(prevSnapshot.width - baseRect.width) > 3f ||
            abs(prevSnapshot.height - baseRect.height) > 3f
        )

    if (prevSnapshot == null) {
        holder.prevRect = baseRect
        holder.prevTopIndex = placement.topIndex
    } else if (rectChanged) {
        val heightOnlyChange = abs(prevSnapshot.left - baseRect.left) <= 3f &&
            abs(prevSnapshot.top - baseRect.top) <= 3f &&
            abs(prevSnapshot.width - baseRect.width) <= 3f
        val topScrollOnly = placement.role == LiveSlotRole.TOP &&
            holder.prevTopIndex == placement.topIndex &&
            abs(prevSnapshot.width - baseRect.width) <= 3f &&
            abs(prevSnapshot.height - baseRect.height) <= 3f &&
            (if (verticalSubStrip) abs(prevSnapshot.left - baseRect.left) <= 3f else abs(prevSnapshot.top - baseRect.top) <= 3f)
        holder.prevTopIndex = placement.topIndex
        if (reduceMotion || instantLayoutSync || heightOnlyChange || topScrollOnly) {
            holder.prevRect = baseRect
            holder.animFromRect = null
            holder.animToRect = null
            holder.usePendingStart = false
        } else {
            val targetNow = resolveTargetRect()
            val currentVisual = holder.lastRenderedRect ?: prevSnapshot
            holder.animFromRect = currentVisual
            holder.animToRect = targetNow
            holder.usePendingStart = true
            holder.movingToMain = placement.role == LiveSlotRole.MAIN
            holder.prevRect = baseRect
        }
    }

    LaunchedEffect(baseRect, moveAnimNonce, reduceMotion) {
        val from = holder.animFromRect
        val to = holder.animToRect
        if (!reduceMotion && from != null && to != null) {
            isAnimatingMove = true
            moveProgress.snapTo(0f)
            holder.usePendingStart = false
            try {
                moveProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(dampingRatio = 0.90f, stiffness = 400f),
                )
            } finally {
                holder.usePendingStart = false
                holder.animFromRect = null
                holder.animToRect = null
                isAnimatingMove = false
            }
        } else {
            holder.usePendingStart = false
            holder.animFromRect = null
            holder.animToRect = null
            isAnimatingMove = false
            if (moveProgress.value < 0.999f) {
                moveProgress.snapTo(1f)
            }
        }
    }

    val visProgressState = animateFloatAsState(
        targetValue = if (placement.visible) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else tween(durationMillis = 220, easing = CalmDecelerateEasing),
        label = "slotVisibility",
    )

    val activelyMoving = isAnimatingMove || isDragging || holder.usePendingStart || holder.animFromRect != null
    val fullyOpaqueVisible = placement.visible && visProgressState.value > 0.98f && enterProgress.value > 0.98f
    var settledForSurfaceView by remember { mutableStateOf(false) }
    val canSettleInStage = useSurfaceViewEngine &&
        placement.role != LiveSlotRole.TOP &&
        fullyOpaqueVisible &&
        !activelyMoving
    LaunchedEffect(canSettleInStage) {
        if (!canSettleInStage) {
            settledForSurfaceView = false
        } else {
            delay(280L)
            settledForSurfaceView = true
        }
    }

    val renderMode = resolveSlotRenderMode(
        useSurfaceViewEngine = useSurfaceViewEngine,
        isTopSlot = placement.role == LiveSlotRole.TOP,
        isVisibleAndOpaque = fullyOpaqueVisible,
        isAnimatingOrDragging = activelyMoving,
        isSettledInStage = settledForSurfaceView,
        wasTextureView = holder.lastRenderMode == null || holder.lastRenderMode == SlotRenderMode.TEXTURE_VIEW,
    )
    if (holder.lastRenderMode == SlotRenderMode.TEXTURE_VIEW &&
        renderMode == SlotRenderMode.SURFACE_VIEW &&
        externalTransitionSnapshot == null
    ) {
        val captured = OneStepSlotSnapshotRegistry.captureBitmap(
            slotId = placement.slot.slotId,
            maxLongEdgePx = 1280,
        )?.asImageBitmap()
        if (captured != null) {
            holder.pendingBridgeBitmap = captured
        }
    }
    holder.lastRenderMode = renderMode

    LaunchedEffect(renderMode) {
        val pending = holder.pendingBridgeBitmap
        if (pending != null) {
            localBridgeSnap = pending
            holder.pendingBridgeBitmap = null
        }
    }

    // 本地升格垫帧最大安全超时兜底（正常由 onFirstFrameRendered 提前精准撤下）
    LaunchedEffect(localBridgeSnap) {
        val snap = localBridgeSnap ?: return@LaunchedEffect
        delay(750L)
        if (localBridgeSnap === snap) {
            localBridgeSnap = null
        }
    }

    val activeTransitionSnap = externalTransitionSnapshot ?: localBridgeSnap ?: holder.pendingBridgeBitmap
    val hideSurfaceDuringTransition = renderMode == SlotRenderMode.SURFACE_VIEW &&
        activelyMoving &&
        externalTransitionSnapshot != null

    var engineFirstFrameReady by remember(renderMode, hideSurfaceDuringTransition) {
        mutableStateOf(false)
    }
    LaunchedEffect(engineFirstFrameReady, activelyMoving, externalTransitionSnapshot != null, localBridgeSnap != null) {
        if (engineFirstFrameReady && !activelyMoving) {
            // 新渲染层真实首帧已上屏且位移动画已结束，多留 1 帧合成缓冲后无缝撤下过渡截图
            delay(16L)
            localBridgeSnap = null
            holder.pendingBridgeBitmap = null
            if (externalTransitionSnapshot != null) {
                currentOnConsumeTransitionSnapshot()
            }
        }
    }

    val cardZIndex = when {
        isDragging -> 12f
        isAnimatingMove -> if (holder.movingToMain) 4f else 2f
        placement.isFullscreen -> 3f
        placement.role == LiveSlotRole.MAIN -> 1.5f
        placement.role == LiveSlotRole.SIDE -> 1.2f
        else -> 0.5f
    }

    val isDropTargetHighlighted = !isDragging && when (placement.role) {
        LiveSlotRole.TOP -> activeDropTarget == TopDragDropTarget.TopSlot(placement.topIndex)
        LiveSlotRole.MAIN -> activeDropTarget == TopDragDropTarget.MainStage
        LiveSlotRole.SIDE -> activeDropTarget == TopDragDropTarget.SideStage
    }
    val dragScaleState = animateFloatAsState(
        targetValue = when {
            isDragging -> 1.07f
            isDropTargetHighlighted && placement.role == LiveSlotRole.TOP -> 0.95f
            else -> 1f
        },
        animationSpec = if (reduceMotion) snap() else tween(durationMillis = 120),
        label = "slotDragScale",
    )

    val cornerDp = if (placement.role == LiveSlotRole.TOP && !isPortraitLayout) 6.dp else 0.dp
    val cardShape = remember(cornerDp) { RoundedCornerShape(cornerDp) }
    val topBarHeight = when (placement.role) {
        LiveSlotRole.MAIN -> if (placement.isFullscreen) 0.dp else 24.dp
        LiveSlotRole.SIDE -> if (isPortraitLayout) 0.dp else 26.dp
        LiveSlotRole.TOP -> 0.dp
    }
    val bottomBarHeight = if (placement.role == LiveSlotRole.SIDE && isPortraitLayout) 30.dp else 0.dp

    val widthDp = with(density) { baseRect.width.toDp() }
    val heightDp = with(density) { baseRect.height.toDp() }

    val isTopClippedOut by remember(bounds, placement.role, placement.zoneKey, baseRect, isDragging, isAnimatingMove) {
        derivedStateOf {
            if (isDragging || isAnimatingMove || placement.role != LiveSlotRole.TOP) return@derivedStateOf false
            val strip = bounds.relativeRect(TopStripZone) ?: return@derivedStateOf false
            val cur = resolveCurRect(resolveTargetRect())
            val visL = (strip.left - cur.left).coerceIn(0f, cur.width)
            val visR = (strip.right - cur.left).coerceIn(0f, cur.width)
            val visT = (strip.top - cur.top).coerceIn(0f, cur.height)
            val visB = (strip.bottom - cur.top).coerceIn(0f, cur.height)
            (visR - visL) <= 1f || (visB - visT) <= 1f
        }
    }
    val isVisibleEnough by remember {
        derivedStateOf { visProgressState.value > 0.5f }
    }
    val effectivelyHidden by remember(placement.visible) {
        derivedStateOf { !placement.visible && visProgressState.value <= 0.02f }
    }

    val clipBoundsProvider: (() -> android.graphics.Rect?)? = remember(
        bounds,
        placement.role,
        placement.zoneKey,
        baseRect,
        isDragging,
        isAnimatingMove,
    ) {
        if (placement.role != LiveSlotRole.TOP || isDragging || isAnimatingMove) {
            null
        } else {
            {
                val strip = bounds.relativeRect(TopStripZone)
                if (strip == null) {
                    null
                } else {
                    val cur = resolveCurRect(resolveTargetRect())
                    val visL = (strip.left - cur.left).coerceIn(0f, cur.width)
                    val visR = (strip.right - cur.left).coerceIn(0f, cur.width)
                    val visT = (strip.top - cur.top).coerceIn(0f, cur.height)
                    val visB = (strip.bottom - cur.top).coerceIn(0f, cur.height)
                    val clippedOut = (visR - visL) <= 1f || (visB - visT) <= 1f
                    if (!clippedOut && (
                            visL > 0.5f ||
                                visR < cur.width - 0.5f ||
                                visT > 0.5f ||
                                visB < cur.height - 0.5f
                            )
                    ) {
                        android.graphics.Rect(
                            visL.roundToInt(),
                            visT.roundToInt(),
                            visR.roundToInt(),
                            visB.roundToInt(),
                        )
                    } else {
                        null
                    }
                }
            }
        }
    }

    fun computeDropTarget(dx: Float, dy: Float): TopDragDropTarget? {
        if (placement.role != LiveSlotRole.TOP) return null
        val cur = resolveCurRect(resolveTargetRect())
        val center = cur.center + Offset(dx, dy)
        val topRects = buildMap {
            for (i in 0 until topSlotCount) {
                bounds.relativeRect(topZone(i))?.let { put(i, it) }
            }
        }
        return resolveTopDragDropTarget(
            fromIndex = placement.topIndex,
            slotCount = topSlotCount,
            dragCenter = center,
            topSlotRects = topRects,
            topStripRect = bounds.relativeRect(TopStripZone),
            mainRect = bounds.relativeRect(MainZone),
            sideRect = bounds.relativeRect(SideZone),
            verticalStrip = verticalSubStrip,
        )
    }

    LaunchedEffect(isDragging, verticalSubStrip) {
        if (!isDragging || !bounds.topStripInfinite) return@LaunchedEffect
        val edgePx = with(density) { 36.dp.toPx() }
        val scrollStepPx = with(density) { 10.dp.toPx() }
        while (isDragging) {
            val strip = bounds.relativeRect(TopStripZone)
            if (strip != null) {
                val cur = resolveCurRect(resolveTargetRect())
                val offset = dragState.offset
                val step = if (verticalSubStrip) {
                    val centerY = cur.center.y + offset.y
                    when {
                        centerY < strip.top + edgePx -> -scrollStepPx
                        centerY > strip.bottom - edgePx -> scrollStepPx
                        else -> 0f
                    }
                } else {
                    val centerX = cur.center.x + offset.x
                    when {
                        centerX < strip.left + edgePx -> -scrollStepPx
                        centerX > strip.right - edgePx -> scrollStepPx
                        else -> 0f
                    }
                }
                if (step != 0f) {
                    currentOnTopDragEdgeScroll(step)
                }
            }
            delay(16L)
        }
    }

    Box(
        modifier = Modifier
            .zIndex(if (effectivelyHidden) -1f else cardZIndex)
            .offset {
                if (effectivelyHidden) {
                    // 收起/隐藏完毕后将卡片几何位置移出屏幕外：既保持 TextureView Surface 在树中不断流（音频继续播、再展开 0ms 秒显），
                    // 又彻底避免透明层留在原位拦截顶部收起栏或主副窗口的触摸点击。
                    IntOffset(-20000, -20000)
                } else {
                    val t = resolveTargetRect()
                    IntOffset(t.left.roundToInt(), t.top.roundToInt())
                }
            }
            .size(width = widthDp, height = heightDp)
            .graphicsLayer {
                val t = resolveTargetRect()
                val cur = resolveCurRect(t)
                holder.lastRenderedRect = cur
                val offset = if (isDragging) dragState.offset else Offset.Zero
                val enterP = enterProgress.value.coerceIn(0f, 1f)
                val enterScale = 0.95f + 0.05f * enterP
                val visP = visProgressState.value
                val visScale = 0.97f + 0.03f * visP
                val ds = dragScaleState.value
                translationX = (cur.left + cur.width * 0.5f) - (t.left + t.width * 0.5f) + offset.x
                translationY = (cur.top + cur.height * 0.5f) - (t.top + t.height * 0.5f) + offset.y
                scaleX = (cur.width / t.width.coerceAtLeast(1f)) * enterScale * visScale * ds
                scaleY = (cur.height / t.height.coerceAtLeast(1f)) * enterScale * visScale * ds
                alpha = if (isTopClippedOut) 0f else enterP * visP
                shape = cardShape
                clip = true
                shadowElevation = when {
                    isDragging -> 24f
                    isAnimatingMove -> 18f
                    else -> 0f
                }
            }
            .then(
                if (isDragging || isDropTargetHighlighted) {
                    Modifier.border(
                        width = 2.dp,
                        color = if (isDragging) Color(0xFF60A5FA) else Color(0xFF38BDF8),
                        shape = cardShape,
                    )
                } else {
                    Modifier
                },
            )
            .drawWithContent {
                val strip = if (!isDragging && !isAnimatingMove && placement.role == LiveSlotRole.TOP) {
                    bounds.relativeRect(TopStripZone)
                } else {
                    null
                }
                if (strip != null && !isTopClippedOut) {
                    val cur = resolveCurRect(resolveTargetRect())
                    val visL = (strip.left - cur.left).coerceIn(0f, cur.width)
                    val visR = (strip.right - cur.left).coerceIn(0f, cur.width)
                    val visT = (strip.top - cur.top).coerceIn(0f, cur.height)
                    val visB = (strip.bottom - cur.top).coerceIn(0f, cur.height)
                    clipRect(
                        left = visL,
                        top = visT,
                        right = visR,
                        bottom = visB,
                    ) {
                        this@drawWithContent.drawContent()
                    }
                } else {
                    drawContent()
                }
            }
            .background(Color.Black),
    ) {
        // 唯一持久挂载的 OneStepSlotView：主舞台/侧窗可走 HWC SurfaceView，顶部副窗走 TextureView，互换与引擎热切绝不断流
        OneStepSlotView(
            controller = vdController,
            slotId = placement.slot.slotId,
            aspect = placement.slotAspect,
            interactive = placement.role != LiveSlotRole.TOP,
            touchEnabled = placement.visible && isVisibleEnough && !isTopClippedOut,
            compactStatus = placement.role == LiveSlotRole.TOP,
            renderMode = renderMode,
            hideSurfaceDuringTransition = hideSurfaceDuringTransition,
            onFirstFrameRendered = { engineFirstFrameReady = true },
            onTapCard = if (placement.role == LiveSlotRole.TOP) onTopTap else null,
            onSwipeOutDismiss = if (placement.role == LiveSlotRole.TOP) onTopDismiss else null,
            onHorizontalScrollDelta = if (placement.role == LiveSlotRole.TOP && !verticalSubStrip) onTopHorizontalScrollDelta else null,
            onHorizontalScrollEnd = if (placement.role == LiveSlotRole.TOP && !verticalSubStrip) onTopHorizontalScrollEnd else null,
            onVerticalScrollDelta = if (placement.role == LiveSlotRole.TOP && verticalSubStrip) onTopVerticalScrollDelta else null,
            onVerticalScrollEnd = if (placement.role == LiveSlotRole.TOP && verticalSubStrip) onTopVerticalScrollEnd else null,
            swipeDismissHorizontally = placement.role == LiveSlotRole.TOP && verticalSubStrip,
            onLongPressDragStart = if (placement.role == LiveSlotRole.TOP) {
                {
                    currentOnTopSlotWakeInteraction()
                    isDragging = true
                    dragState.offset = Offset.Zero
                    currentOnTopDragTargetChange(null)
                }
            } else {
                null
            },
            onLongPressDragMove = if (placement.role == LiveSlotRole.TOP) {
                { dx, dy ->
                    dragState.offset = Offset(dx, dy)
                    currentOnTopDragTargetChange(computeDropTarget(dx, dy))
                }
            } else {
                null
            },
            onLongPressDragEnd = if (placement.role == LiveSlotRole.TOP) {
                { dx, dy, cancelled ->
                    val targetNow = resolveTargetRect()
                    val dropVisualRect = resolveCurRect(targetNow).translate(dx, dy)
                    val finalTarget = if (cancelled) null else computeDropTarget(dx, dy)
                    isDragging = false
                    dragState.offset = Offset.Zero
                    currentOnTopDragTargetChange(null)
                    holder.prevRect = baseRect
                    holder.animFromRect = dropVisualRect
                    holder.animToRect = targetNow
                    holder.usePendingStart = !reduceMotion
                    moveAnimNonce++
                    when (finalTarget) {
                        is TopDragDropTarget.TopSlot -> currentOnTopDropOnTop(placement.topIndex, finalTarget.index)
                        TopDragDropTarget.MainStage -> currentOnTopDropOnMain(placement.topIndex)
                        TopDragDropTarget.SideStage -> currentOnTopDropOnSide(placement.topIndex)
                        null -> Unit
                    }
                }
            } else {
                null
            },
            deferViewportResize = instantLayoutSync,
            onSlotTouched = if (placement.role != LiveSlotRole.TOP) {
                { onSlotInteracted(placement.slot.slotId) }
            } else {
                null
            },
            clipBoundsInView = null,
            clipBoundsProvider = clipBoundsProvider,
            onOpenShizukuGuide = onOpenShizukuGuide,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topBarHeight, bottom = bottomBarHeight),
        )

        if (activeTransitionSnap != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topBarHeight, bottom = bottomBarHeight)
                    .background(Color(0xFF070B12)),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = activeTransitionSnap,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else if (frozenTopThumb != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF070B12)),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = frozenTopThumb,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (!effectivelyHidden) {
            when (placement.role) {
                LiveSlotRole.MAIN -> {
                if (placement.isFullscreen) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .displayCutoutPadding()
                            .padding(top = 8.dp, end = 10.dp)
                            .graphicsLayer {
                                val p = readChromeMoveProgress()
                                alpha = smoothWindow(0.55f, 1f, p) * visProgressState.value
                            }
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xCC0F172A))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        LiveStageAction(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            label = null,
                            contentDesc = "返回",
                            onClick = { vdController.injectSlotBackOrDetectExit(placement.slot.slotId, onMainClose) },
                        )
                        LiveStageAction(
                            icon = Icons.AutoMirrored.Filled.OpenInNew,
                            label = "原生",
                            contentDesc = "弹射回原生屏",
                            tint = Color(0xFFFBBF24),
                            onClick = onMainEjectToNative,
                        )
                        LiveStageAction(
                            icon = Icons.Default.FullscreenExit,
                            label = "退出全屏",
                            tint = Color(0xFF93C5FD),
                            onClick = onMainToggleFullscreen,
                        )
                    }
                } else {
                    val compactMainBar = widthDp < 280.dp
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .heightIn(min = 24.dp)
                            .graphicsLayer {
                                val p = readChromeMoveProgress()
                                alpha = smoothWindow(0.55f, 1f, p) * visProgressState.value
                            }
                            .background(Color(0xFF111A2E))
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            val mainIconBmp = rememberAppIcon(placement.slot.app.packageName, placement.slot.app.activityName, placement.slot.app.userId)
                            if (mainIconBmp != null) {
                                Image(
                                    bitmap = mainIconBmp,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(13.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                )
                            }
                            Text(
                                text = placement.slot.app.label,
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (isPortraitLayout && onMainExpandCollapsedTopMedia != null) {
                                LiveStageAction(
                                    icon = Icons.Default.KeyboardArrowDown,
                                    label = "顶屏",
                                    contentDesc = "展开顶部播放区",
                                    tint = Color(0xFF6EE7B7),
                                    onClick = onMainExpandCollapsedTopMedia,
                                )
                            }
                            LiveStageAction(
                                icon = Icons.Default.AttachFile,
                                label = if (compactMainBar) null else "中转",
                                contentDesc = "一步中转匣",
                                tint = Color(0xFF93C5FD),
                                onClick = onMainOpenTransfer,
                            )
                            LiveStageAction(
                                icon = Icons.Default.VerticalAlignTop,
                                label = if (compactMainBar) null else "收纳",
                                contentDesc = "收纳到副窗",
                                tint = Color(0xFF93C5FD),
                                onClick = onMainStash,
                            )
                            if (!isPortraitLayout) {
                                LiveStageAction(
                                    icon = Icons.Default.Smartphone,
                                    label = if (compactMainBar) null else "竖屏",
                                    contentDesc = "移入竖屏副窗",
                                    tint = Color(0xFF6EE7B7),
                                    onClick = onMainMoveToSide,
                                )
                            }
                            LiveStageAction(
                                icon = Icons.AutoMirrored.Filled.OpenInNew,
                                label = if (compactMainBar) null else "原生",
                                contentDesc = "弹射回原生屏",
                                tint = Color(0xFFFBBF24),
                                onClick = onMainEjectToNative,
                            )
                            LiveStageAction(
                                icon = Icons.Default.Fullscreen,
                                label = if (compactMainBar) null else "全屏",
                                contentDesc = "切换全屏",
                                tint = Color(0xFF93C5FD),
                                onClick = onMainToggleFullscreen,
                            )
                            LiveStageAction(
                                icon = Icons.Default.Close,
                                label = null,
                                contentDesc = "关闭",
                                tint = Color(0xFFFCA5A5),
                                onClick = onMainClose,
                            )
                        }
                    }
                }
            }

            LiveSlotRole.SIDE -> {
                if (isPortraitLayout) {
                    val compactSideBar = widthDp < 300.dp
                    val collapseThresholdPx = with(density) { 18.dp.toPx() }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(30.dp)
                            .graphicsLayer {
                                val p = readChromeMoveProgress()
                                alpha = smoothWindow(0.55f, 1f, p) * visProgressState.value
                            }
                            .background(Color(0xFF111A2E))
                            .then(
                                if (onSideToggleCollapse != null) {
                                    Modifier.pointerInput(onSideToggleCollapse) {
                                        var totalDy = 0f
                                        var triggered = false
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                totalDy = 0f
                                                triggered = false
                                            },
                                            onVerticalDrag = { _, dragAmount ->
                                                totalDy += dragAmount
                                                if (!triggered && totalDy < -collapseThresholdPx) {
                                                    triggered = true
                                                    onSideToggleCollapse()
                                                }
                                            },
                                        )
                                    }
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                val sideIconBmp = rememberAppIcon(
                                    placement.slot.app.packageName,
                                    placement.slot.app.activityName,
                                    placement.slot.app.userId,
                                )
                                if (sideIconBmp != null) {
                                    Image(
                                        bitmap = sideIconBmp,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(RoundedCornerShape(3.dp)),
                                    )
                                }
                                Text(
                                    text = placement.slot.app.label,
                                    color = Color.White.copy(alpha = 0.90f),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                LiveStageAction(
                                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                                    label = if (compactSideBar) null else "返回",
                                    contentDesc = "副窗返回",
                                    tint = Color(0xFF93C5FD),
                                    onClick = { vdController.injectSlotBackOrDetectExit(placement.slot.slotId, onSideClose) },
                                )
                                LiveStageAction(
                                    icon = Icons.Default.SwapHoriz,
                                    label = if (compactSideBar) null else "回主屏",
                                    contentDesc = "与主区域交换",
                                    tint = Color(0xFF6EE7B7),
                                    onClick = onSideSwapWithMain,
                                )
                                LiveStageAction(
                                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                                    label = if (compactSideBar) null else "原生",
                                    contentDesc = "弹射回原生屏",
                                    tint = Color(0xFFFBBF24),
                                    onClick = onSideEjectToNative,
                                )
                                if (onSideToggleCollapse != null) {
                                    // 醒目易按的独立蓝底收起胶囊（也支持在底栏直接上滑收起）
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(Color(0xFF3B82F6).copy(alpha = 0.30f))
                                            .border(0.6.dp, Color(0xFF60A5FA).copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                            .clickable(role = Role.Button, onClick = onSideToggleCollapse)
                                            .padding(horizontal = 9.dp, vertical = 3.5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.KeyboardArrowUp,
                                            contentDescription = "收起播放区",
                                            tint = Color(0xFFBFDBFE),
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "收起",
                                            color = Color(0xFFEFF6FF),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                LiveStageAction(
                                    icon = Icons.Default.Close,
                                    label = null,
                                    contentDesc = "关闭副窗",
                                    tint = Color(0xFFFCA5A5),
                                    onClick = onSideClose,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(0.5.dp)
                                .background(Color.White.copy(alpha = 0.12f)),
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .heightIn(min = 26.dp)
                            .graphicsLayer {
                                val p = readChromeMoveProgress()
                                alpha = smoothWindow(0.55f, 1f, p) * visProgressState.value
                            }
                            .background(Color(0xFF111A2E))
                            .padding(start = 8.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            val sideIconBmp = rememberAppIcon(placement.slot.app.packageName, placement.slot.app.activityName, placement.slot.app.userId)
                            if (sideIconBmp != null) {
                                Image(
                                    bitmap = sideIconBmp,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(13.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                )
                            }
                            Text(
                                text = placement.slot.app.label,
                                color = Color.White,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            HeaderIconBtn(
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDesc = "副窗返回",
                                onClick = { vdController.injectSlotBackOrDetectExit(placement.slot.slotId, onSideClose) },
                            )
                            HeaderIconBtn(
                                icon = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDesc = "弹射回原生屏",
                                active = true,
                                activeTint = Color(0xFFFBBF24),
                                onClick = onSideEjectToNative,
                            )
                            HeaderIconBtn(
                                icon = Icons.Default.SwapHoriz,
                                contentDesc = "与主区域交换",
                                onClick = onSideSwapWithMain,
                            )
                            HeaderIconBtn(
                                icon = Icons.Default.Close,
                                contentDesc = "关闭副窗",
                                onClick = onSideClose,
                            )
                        }
                    }
                }
            }

            LiveSlotRole.TOP -> {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .graphicsLayer {
                            val p = readChromeMoveProgress()
                            alpha = smoothWindow(0.55f, 1f, p) * visProgressState.value
                        }
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val cardIconBmp = rememberAppIcon(placement.slot.app.packageName, placement.slot.app.activityName, placement.slot.app.userId)
                    if (cardIconBmp != null) {
                        Image(
                            bitmap = cardIconBmp,
                            contentDescription = null,
                            modifier = Modifier
                                .size(11.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    }
                    Text(
                        text = placement.slot.app.label,
                        color = Color.White,
                        fontSize = 9.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (frozenTopThumb != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(4.dp)
                            .graphicsLayer {
                                val p = readChromeMoveProgress()
                                alpha = smoothWindow(0.55f, 1f, p) * visProgressState.value
                            }
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 5.dp, vertical = 1.5.dp),
                    ) {
                        Text(
                            text = "省电冻结",
                            color = Color(0xFF93C5FD),
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .graphicsLayer {
                            val p = readChromeMoveProgress()
                            alpha = smoothWindow(0.55f, 1f, p) * visProgressState.value
                        },
                    verticalAlignment = Alignment.Top,
                ) {
                    if (showKeepLivePinButton || isTopSlotPinnedLive) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = if (isTopSlotPinnedLive) "取消保持实时刷新" else "锁定保持实时刷新",
                                    onClick = onToggleTopSlotKeepLive,
                                ),
                            contentAlignment = Alignment.TopEnd,
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 4.dp, end = 1.dp)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isTopSlotPinnedLive) {
                                            Color(0xCC0284C7)
                                        } else {
                                            Color.Black.copy(alpha = 0.56f)
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (isTopSlotPinnedLive) Icons.Default.Lock else Icons.Default.LockOpen,
                                    contentDescription = if (isTopSlotPinnedLive) "已锁定保持实时刷新" else "锁定保持实时刷新",
                                    tint = if (isTopSlotPinnedLive) Color.White else Color.White.copy(alpha = 0.78f),
                                    modifier = Modifier.size(10.dp),
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "移出副窗",
                                onClick = onTopDismiss,
                            ),
                        contentAlignment = Alignment.TopEnd,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 4.dp, end = 4.dp)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.56f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "移出副窗",
                                tint = Color.White.copy(alpha = 0.90f),
                                modifier = Modifier.size(11.dp),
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
private fun LiveStageAction(
    icon: ImageVector,
    label: String?,
    contentDesc: String? = label,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 5.dp, vertical = 2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = tint,
            modifier = Modifier.size(12.dp),
        )
        if (label != null) {
            Text(
                text = label,
                color = tint,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

private fun lerpRect(a: Rect, b: Rect, t: Float): Rect = Rect(
    left = a.left + (b.left - a.left) * t,
    top = a.top + (b.top - a.top) * t,
    right = a.right + (b.right - a.right) * t,
    bottom = a.bottom + (b.bottom - a.bottom) * t,
)

private fun smoothWindow(start: Float, end: Float, value: Float): Float {
    val t = ((value - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
