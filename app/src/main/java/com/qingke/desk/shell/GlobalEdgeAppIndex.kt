package com.qingke.desk.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.qingke.desk.core.data.SidebarSide
import com.qingke.desk.core.ui.rememberReduceMotionEnabled
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private val EdgeGlyphShadow = Shadow(
    color = Color.Black.copy(alpha = 0.65f),
    offset = Offset(0f, 1f),
    blurRadius = 3f,
)

@Stable
private class EdgeIndexScrubState(initialY: Float) {
    var anchorYInHost by mutableFloatStateOf(initialY)
    var externalFingerY by mutableFloatStateOf(initialY)
    var externalInwardPx by mutableFloatStateOf(0f)
    var externalWaveActive by mutableStateOf(false)
    var groupHeightPx by mutableFloatStateOf(0f)
}

private class EdgeIndexGeometry {
    var handleOriginInRoot: Offset = Offset.Zero
    var hostRectInRoot: Rect = Rect.Zero
    var railRectInRoot: Rect = Rect.Zero
    val iconRects = HashMap<String, Rect>()
}

private enum class EdgeIndexPhase {
    IDLE,
    SCRUBBING,
    PINNED,
}

internal enum class EdgeGestureDecision {
    UNDECIDED,
    ACTIVATE,
    YIELD_TO_SYSTEM,
}

internal fun evaluateEdgeTriggerGesture(
    deltaX: Float,
    deltaY: Float,
    isRightSide: Boolean,
    elapsedMs: Long,
    verticalThresholdPx: Float,
    yieldHorizontalThresholdPx: Float,
    holdMaxMovePx: Float,
    holdActivateMs: Long = 180L,
): EdgeGestureDecision {
    val inwardDelta = if (isRightSide) -deltaX else deltaX
    if (elapsedMs < holdActivateMs &&
        inwardDelta >= yieldHorizontalThresholdPx &&
        abs(deltaX) > abs(deltaY) * 1.15f
    ) {
        return EdgeGestureDecision.YIELD_TO_SYSTEM
    }
    if (abs(deltaY) >= verticalThresholdPx && abs(deltaY) >= abs(deltaX) * 1.45f) {
        return EdgeGestureDecision.ACTIVATE
    }
    if (elapsedMs >= holdActivateMs && hypot(deltaX.toDouble(), deltaY.toDouble()) <= holdMaxMovePx) {
        return EdgeGestureDecision.ACTIVATE
    }
    return EdgeGestureDecision.UNDECIDED
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GlobalEdgeAppIndexOverlay(
    enabled: Boolean,
    side: SidebarSide,
    suppressed: Boolean,
    hostBounds: Rect?,
    topInset: Dp,
    apps: List<InstalledLauncherApp>,
    activePackages: Set<String>,
    onActiveChange: (Boolean) -> Unit,
    onLaunchInMain: (InstalledLauncherApp) -> Unit,
    onLaunchInSide: (InstalledLauncherApp) -> Unit,
    showIdleVisualBar: Boolean = true,
    pinnedHintText: String = "轻点主屏 · 长按副窗",
    onIconDragStart: ((app: InstalledLauncherApp, pointerInRoot: Offset) -> Unit)? = null,
    onIconDragMove: ((app: InstalledLauncherApp, pointerInRoot: Offset) -> Unit)? = null,
    onIconDragEnd: ((app: InstalledLauncherApp, pointerInRoot: Offset, cancelled: Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val currentOnActiveChange by rememberUpdatedState(onActiveChange)
    val currentOnLaunchInMain by rememberUpdatedState(onLaunchInMain)
    val currentOnLaunchInSide by rememberUpdatedState(onLaunchInSide)
    val currentOnIconDragStart by rememberUpdatedState(onIconDragStart)
    val currentOnIconDragMove by rememberUpdatedState(onIconDragMove)
    val currentOnIconDragEnd by rememberUpdatedState(onIconDragEnd)

    if (!enabled || hostBounds == null || hostBounds.isEmpty) {
        LaunchedEffect(enabled, hostBounds) {
            currentOnActiveChange(false)
        }
        return
    }

    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val reduceMotion = rememberReduceMotionEnabled()

    var phase by remember { mutableStateOf(EdgeIndexPhase.IDLE) }
    var selectedLetter by remember { mutableStateOf('A') }
    val scrubState = remember { EdgeIndexScrubState(hostBounds.height * 0.5f) }
    var hoveredAppKey by remember { mutableStateOf<String?>(null) }
    var draggingOutApp by remember { mutableStateOf<InstalledLauncherApp?>(null) }

    val geometry = remember { EdgeIndexGeometry() }

    DisposableEffect(Unit) {
        onDispose { currentOnActiveChange(false) }
    }

    LaunchedEffect(suppressed) {
        if (suppressed && draggingOutApp == null) {
            phase = EdgeIndexPhase.IDLE
            scrubState.externalWaveActive = false
            hoveredAppKey = null
        }
    }

    LaunchedEffect(phase, draggingOutApp) {
        currentOnActiveChange(phase != EdgeIndexPhase.IDLE || draggingOutApp != null)
    }

    LaunchedEffect(selectedLetter) {
        geometry.iconRects.clear()
    }

    BackHandler(enabled = phase == EdgeIndexPhase.PINNED) {
        phase = EdgeIndexPhase.IDLE
        scrubState.externalWaveActive = false
        hoveredAppKey = null
    }

    val groupedApps = remember(apps) {
        val map = LinkedHashMap<Char, List<InstalledLauncherApp>>()
        val byChar = apps.groupBy { it.indexChar }
        for (c in 'A'..'Z') {
            val list = byChar[c]
            if (!list.isNullOrEmpty()) {
                map[c] = list
            }
        }
        val other = byChar['#']
        if (!other.isNullOrEmpty()) {
            map['#'] = other
        }
        map
    }
    val currentGroupedApps by rememberUpdatedState(groupedApps)
    val currentSelectedLetter by rememberUpdatedState(selectedLetter)
    val iconShape = remember { RoundedCornerShape(12.dp) }

    val letters = remember(groupedApps) { groupedApps.keys.toList() }
    LaunchedEffect(letters) {
        if (letters.isNotEmpty() && selectedLetter !in letters) {
            selectedLetter = letters.first()
        }
    }

    val currentApps = groupedApps[selectedLetter].orEmpty()
    val revealProgressState = animateFloatAsState(
        targetValue = if (phase != EdgeIndexPhase.IDLE) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.88f, stiffness = 520f),
        label = "globalEdgeIndexReveal",
    )
    val showOverlay by remember {
        derivedStateOf { phase != EdgeIndexPhase.IDLE || revealProgressState.value > 0.01f }
    }
    val hideOverlayVisuals = draggingOutApp != null

    val hostWidthDp = with(density) { hostBounds.width.toDp() }
    val hostHeightDp = with(density) { hostBounds.height.toDp() }

    Box(
        modifier = modifier
            .offset { IntOffset(hostBounds.left.roundToInt(), hostBounds.top.roundToInt()) }
            .size(hostWidthDp, hostHeightDp)
            .clipToBounds()
            .onGloballyPositioned { geometry.hostRectInRoot = it.boundsInRoot() },
    ) {
        if (showOverlay) {
            val centerFocusX = if (side == SidebarSide.RIGHT) {
                hostBounds.width * 0.72f
            } else {
                hostBounds.width * 0.28f
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = if (hideOverlayVisuals) 0f else 1f }
                    .drawBehind {
                        val r = revealProgressState.value
                        if (r > 0.001f) {
                            drawRect(
                                brush = Brush.radialGradient(
                                    0f to Color(0x6B080D16).copy(alpha = 0.42f * r),
                                    1f to Color(0x3D080D16).copy(alpha = 0.24f * r),
                                    center = Offset(centerFocusX, scrubState.anchorYInHost.coerceIn(0f, hostBounds.height)),
                                    radius = maxOf(hostBounds.width, hostBounds.height).coerceAtLeast(1f) * 0.9f,
                                ),
                            )
                        }
                    }
                    .then(
                        if (phase == EdgeIndexPhase.PINNED) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    phase = EdgeIndexPhase.IDLE
                                    scrubState.externalWaveActive = false
                                    hoveredAppKey = null
                                },
                            )
                        } else {
                            Modifier
                        },
                    ),
            ) {
                val usableWidthDp = (hostWidthDp - 52.dp).coerceAtLeast(160.dp)
                val iconSize = if (hostHeightDp < 360.dp || usableWidthDp < 240.dp) 42.dp else 46.dp
                val iconGap = 10.dp
                val maxPerRow = ((usableWidthDp.value + iconGap.value) / (iconSize.value + iconGap.value))
                    .toInt()
                    .coerceIn(3, 5)
                val usableHeightDp = (hostHeightDp - topInset - 72.dp).coerceAtLeast(160.dp)
                val maxRows = ((usableHeightDp.value + iconGap.value) / (iconSize.value + iconGap.value))
                    .toInt()
                    .coerceIn(3, 8)
                val maxVisibleIcons = maxPerRow * maxRows
                val shownApps = currentApps.take(maxVisibleIcons)

                val topSafePx = with(density) { (topInset + 8.dp).toPx() }
                val bottomSafePx = with(density) { 12.dp.toPx() }
                val animatedGroupTopY = remember { Animatable(hostBounds.height * 0.5f) }
                LaunchedEffect(scrubState, hostBounds.height, topSafePx, bottomSafePx) {
                    snapshotFlow {
                        (scrubState.anchorYInHost - scrubState.groupHeightPx * 0.42f).coerceIn(
                            topSafePx,
                            (hostBounds.height - scrubState.groupHeightPx - bottomSafePx).coerceAtLeast(topSafePx),
                        )
                    }.collectLatest { target ->
                        animatedGroupTopY.animateTo(
                            targetValue = target,
                            animationSpec = spring(dampingRatio = 0.88f, stiffness = 820f),
                        )
                    }
                }

                val hoveredApp = if (hoveredAppKey != null) {
                    shownApps.firstOrNull { it.uniqueUiKey == hoveredAppKey }
                } else {
                    null
                }

                // 随手指 Y 轴丝滑跟动的「无框悬浮大字母 + 纯图标浮空阵」
                Column(
                    modifier = Modifier
                        .align(if (side == SidebarSide.RIGHT) Alignment.TopEnd else Alignment.TopStart)
                        .padding(
                            start = if (side == SidebarSide.LEFT) 58.dp else 12.dp,
                            end = if (side == SidebarSide.RIGHT) 58.dp else 12.dp,
                        )
                        .offset { IntOffset(0, animatedGroupTopY.value.roundToInt()) }
                        .onSizeChanged { scrubState.groupHeightPx = it.height.toFloat() }
                        .graphicsLayer {
                            val r = revealProgressState.value
                            alpha = r
                            val s = 0.92f + 0.08f * r
                            scaleX = s
                            scaleY = s
                        },
                    horizontalAlignment = if (side == SidebarSide.RIGHT) Alignment.End else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 顶部悬浮大字母 + 悬停应用名轻胶囊
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (side == SidebarSide.RIGHT && hoveredApp != null) {
                            HoverAppLabelPill(hoveredApp.label)
                        }
                        if (side == SidebarSide.RIGHT && phase == EdgeIndexPhase.PINNED && hoveredApp == null) {
                            PinnedHintRow(
                                hintText = pinnedHintText,
                                onClose = {
                                    phase = EdgeIndexPhase.IDLE
                                    scrubState.externalWaveActive = false
                                    hoveredAppKey = null
                                },
                            )
                        }
                        Text(
                            text = selectedLetter.toString(),
                            style = TextStyle(
                                color = Color.White,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Normal,
                                shadow = Shadow(
                                    color = Color.Black.copy(alpha = 0.65f),
                                    offset = Offset(0f, 2f),
                                    blurRadius = 6f,
                                ),
                            ),
                        )
                        if (side == SidebarSide.LEFT && hoveredApp != null) {
                            HoverAppLabelPill(hoveredApp.label)
                        }
                        if (side == SidebarSide.LEFT && phase == EdgeIndexPhase.PINNED && hoveredApp == null) {
                            PinnedHintRow(
                                hintText = pinnedHintText,
                                onClose = {
                                    phase = EdgeIndexPhase.IDLE
                                    scrubState.externalWaveActive = false
                                    hoveredAppKey = null
                                },
                            )
                        }
                    }

                    // 纯圆角图标浮空阵
                    AnimatedContent(
                        targetState = selectedLetter,
                        transitionSpec = {
                            fadeIn(tween(120)) togetherWith fadeOut(tween(90))
                        },
                        label = "floatingIconGrid",
                    ) { letter ->
                        val letterApps = groupedApps[letter].orEmpty().take(maxVisibleIcons)
                        val letterRows = letterApps.chunked(maxPerRow)
                        Column(
                            horizontalAlignment = if (side == SidebarSide.RIGHT) Alignment.End else Alignment.Start,
                            verticalArrangement = Arrangement.spacedBy(iconGap),
                        ) {
                            letterRows.forEach { rowApps ->
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(iconGap),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    rowApps.forEach { app ->
                                        val appKey = app.uniqueUiKey
                                        val isHovered = hoveredAppKey == appKey
                                        val hasAnyHover = hoveredAppKey != null
                                        val isRunning = app.appKey in activePackages

                                        val hoverProgressState = animateFloatAsState(
                                            targetValue = if (isHovered) 1f else 0f,
                                            animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.62f, stiffness = 560f),
                                            label = "iconHover",
                                        )
                                        val dimScale = if (hasAnyHover && !isHovered) 0.96f else 1f

                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier
                                                .zIndex(if (isHovered) 5f else 1f)
                                                .onGloballyPositioned { coords ->
                                                    geometry.iconRects[appKey] = coords.boundsInRoot()
                                                }
                                                .graphicsLayer {
                                                    val hp = hoverProgressState.value
                                                    val s = dimScale + 0.26f * hp
                                                    scaleX = s
                                                    scaleY = s
                                                    translationY = -with(density) { 8.dp.toPx() } * hp
                                                    // 滑动或悬停期间所有图标始终 100% 保持原色亮度，不随侧边条或悬停变暗
                                                    alpha = 1f
                                                }
                                                .then(
                                                    if (phase == EdgeIndexPhase.PINNED && currentOnIconDragStart != null) {
                                                        Modifier.pointerInput(app.uniqueUiKey, phase) {
                                                            val slopPx = viewConfig.touchSlop
                                                            val dragThresholdPx = with(density) { 14.dp.toPx() }
                                                            val longPressMs = 200L
                                                            awaitEachGesture {
                                                                val down = awaitFirstDown(requireUnconsumed = false)
                                                                val pointerId = down.id
                                                                val downTime = down.uptimeMillis
                                                                val baseOrigin = geometry.iconRects[appKey]?.topLeft ?: Offset.Zero
                                                                var change = down
                                                                var longPressed = false
                                                                var draggedOut = false
                                                                var maxMovePx = 0f

                                                                fun rootPoint(local: Offset): Offset = baseOrigin + local

                                                                try {
                                                                    while (true) {
                                                                        val nextEv = if (!longPressed) {
                                                                            val remain = (longPressMs - (change.uptimeMillis - downTime)).coerceAtLeast(16L)
                                                                            withTimeoutOrNull(remain) { awaitPointerEvent() }
                                                                        } else {
                                                                            awaitPointerEvent()
                                                                        }
                                                                        if (nextEv == null) {
                                                                            if (!longPressed && maxMovePx <= slopPx * 1.4f) {
                                                                                longPressed = true
                                                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                                draggingOutApp = app
                                                                                currentOnIconDragStart?.invoke(app, rootPoint(change.position))
                                                                            }
                                                                            continue
                                                                        }
                                                                        val next = nextEv.changes.firstOrNull { it.id == pointerId } ?: break
                                                                        change = next
                                                                        val dist = hypot(
                                                                            (change.position.x - down.position.x).toDouble(),
                                                                            (change.position.y - down.position.y).toDouble(),
                                                                        ).toFloat()
                                                                        if (dist > maxMovePx) maxMovePx = dist

                                                                        if (!change.pressed) {
                                                                            change.consume()
                                                                            break
                                                                        }
                                                                        if (!longPressed && dist > dragThresholdPx) {
                                                                            // 直接按住拖出图标也立即进入定向拖放态
                                                                            longPressed = true
                                                                            draggedOut = true
                                                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                            draggingOutApp = app
                                                                            currentOnIconDragStart?.invoke(app, rootPoint(change.position))
                                                                        }
                                                                        if (longPressed) {
                                                                            change.consume()
                                                                            if (dist >= dragThresholdPx) draggedOut = true
                                                                            currentOnIconDragMove?.invoke(app, rootPoint(change.position))
                                                                        }
                                                                    }
                                                                } finally {
                                                                    val finalPt = rootPoint(change.position)
                                                                    if (longPressed) {
                                                                        draggingOutApp = null
                                                                        phase = EdgeIndexPhase.IDLE
                                                                        scrubState.externalWaveActive = false
                                                                        hoveredAppKey = null
                                                                        if (draggedOut) {
                                                                            currentOnIconDragEnd?.invoke(app, finalPt, false)
                                                                        } else {
                                                                            currentOnIconDragEnd?.invoke(app, finalPt, true)
                                                                            currentOnLaunchInSide(app)
                                                                        }
                                                                    } else if (maxMovePx <= slopPx * 1.4f) {
                                                                        phase = EdgeIndexPhase.IDLE
                                                                        scrubState.externalWaveActive = false
                                                                        hoveredAppKey = null
                                                                        currentOnLaunchInMain(app)
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    } else if (phase == EdgeIndexPhase.PINNED) {
                                                        Modifier.combinedClickable(
                                                            interactionSource = remember { MutableInteractionSource() },
                                                            indication = null,
                                                            onClick = {
                                                                phase = EdgeIndexPhase.IDLE
                                                                scrubState.externalWaveActive = false
                                                                hoveredAppKey = null
                                                                currentOnLaunchInMain(app)
                                                            },
                                                            onLongClick = {
                                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                                phase = EdgeIndexPhase.IDLE
                                                                scrubState.externalWaveActive = false
                                                                hoveredAppKey = null
                                                                currentOnLaunchInSide(app)
                                                            },
                                                        )
                                                    } else {
                                                        Modifier
                                                    },
                                                ),
                                        ) {
                                            val iconBmp = rememberAppIcon(app.packageName, app.activityName, app.userId)
                                            Box(
                                                modifier = Modifier
                                                    .size(iconSize)
                                                    .shadow(if (isHovered) 12.dp else 6.dp, iconShape)
                                                    .clip(iconShape)
                                                    .background(if (iconBmp != null) Color.Transparent else Color(0xFF1E293B))
                                                    .drawWithContent {
                                                        drawContent()
                                                        val hp = hoverProgressState.value
                                                        if (hp > 0.01f) {
                                                            val strokePx = 1.8.dp.toPx()
                                                            val radiusPx = 12.dp.toPx()
                                                            drawRoundRect(
                                                                color = Color.White.copy(alpha = 0.92f * hp),
                                                                cornerRadius = CornerRadius(radiusPx, radiusPx),
                                                                style = Stroke(width = strokePx),
                                                            )
                                                        }
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (iconBmp != null) {
                                                    Image(
                                                        bitmap = iconBmp,
                                                        contentDescription = app.label,
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                } else {
                                                    Text(
                                                        text = app.label.take(1),
                                                        color = Color.White,
                                                        fontSize = 16.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                }
                                            }
                                            if (isRunning) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(4.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(0xFF60A5FA)),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 结合原桌面高斯波浪曲线的贴边字母轨
                if (letters.isNotEmpty()) {
                    GraceCurveEdgeAlphabetRail(
                        letters = letters,
                        side = side,
                        selectedLetter = selectedLetter,
                        scrubState = scrubState,
                        onRailBoundsChanged = { geometry.railRectInRoot = it },
                        onSelectLetter = { ch ->
                            if (selectedLetter != ch) {
                                selectedLetter = ch
                                hoveredAppKey = null
                            }
                        },
                        onFingerYChanged = { localY ->
                            scrubState.anchorYInHost = (geometry.railRectInRoot.top - geometry.hostRectInRoot.top) + localY
                        },
                        modifier = Modifier
                            .align(if (side == SidebarSide.RIGHT) Alignment.CenterEnd else Alignment.CenterStart)
                            .padding(
                                top = topInset + 8.dp,
                                bottom = 10.dp,
                                start = if (side == SidebarSide.LEFT) 4.dp else 0.dp,
                                end = if (side == SidebarSide.RIGHT) 4.dp else 0.dp,
                            )
                            .width(24.dp)
                            .fillMaxHeight(),
                    )
                }
            }
        }

        // 收窄边缘触发热区并避让系统边缘返回手势（纵向沿边滑动或轻按 180ms 呼出，水平向内滑立即放行系统返回）
        val handleAlignment = if (side == SidebarSide.RIGHT) Alignment.CenterEnd else Alignment.CenterStart
        Box(
            modifier = Modifier
                .align(handleAlignment)
                .padding(top = topInset, bottom = 8.dp)
                .width(16.dp)
                .fillMaxHeight(0.64f)
                .onGloballyPositioned { geometry.handleOriginInRoot = it.positionInRoot() }
                .pointerInput(side, letters, suppressed, hostBounds) {
                    if (suppressed || letters.isEmpty()) return@pointerInput
                    val verticalActivationPx = with(density) { 24.dp.toPx() }
                    val yieldHorizontalPx = with(density) { 10.dp.toPx() }
                    val holdMaxMovePx = with(density) { 14.dp.toPx() }
                    val holdActivateMs = 180L
                    val lockInwardPx = with(density) { 48.dp.toPx() }
                    val unlockInwardPx = with(density) { 36.dp.toPx() }
                    val inflateHitPx = with(density) { 6.dp.toPx() }
                    val snapMarginPx = with(density) { 18.dp.toPx() }
                    val dragOutMarginPx = with(density) { 28.dp.toPx() }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val pointerId = down.id
                        var change = down
                        var activated = false
                        var letterLocked = false
                        var lastLetterIdx = -1
                        var lastHoveredKey: String? = null
                        var scrubDragCandidate: InstalledLauncherApp? = null
                        var activeScrubDragApp: InstalledLauncherApp? = null
                        var lastPointerInRoot = Offset.Zero
                        val downTimeMs = down.uptimeMillis

                        fun activateAt(pos: Offset) {
                            activated = true
                            phase = EdgeIndexPhase.SCRUBBING
                            scrubState.externalWaveActive = true
                            hoveredAppKey = null
                            val pointerInRoot = geometry.handleOriginInRoot + pos
                            scrubState.anchorYInHost = (pointerInRoot.y - geometry.hostRectInRoot.top).coerceIn(0f, hostBounds.height)
                            val activeRailRect = if (!geometry.railRectInRoot.isEmpty) geometry.railRectInRoot else geometry.hostRectInRoot
                            val railHeight = activeRailRect.height.coerceAtLeast(1f)
                            scrubState.externalFingerY = (pointerInRoot.y - activeRailRect.top).coerceIn(0f, railHeight)
                            scrubState.externalInwardPx = 0f
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }

                        try {
                            while (true) {
                                val nextEvent = if (!activated) {
                                    val remainingMs = (holdActivateMs - (change.uptimeMillis - downTimeMs)).coerceAtLeast(16L)
                                    withTimeoutOrNull(remainingMs) { awaitPointerEvent() }
                                } else {
                                    awaitPointerEvent()
                                }

                                if (nextEvent == null) {
                                    if (!activated) {
                                        val delta = change.position - down.position
                                        val decision = evaluateEdgeTriggerGesture(
                                            deltaX = delta.x,
                                            deltaY = delta.y,
                                            isRightSide = side == SidebarSide.RIGHT,
                                            elapsedMs = holdActivateMs,
                                            verticalThresholdPx = verticalActivationPx,
                                            yieldHorizontalThresholdPx = yieldHorizontalPx,
                                            holdMaxMovePx = holdMaxMovePx,
                                            holdActivateMs = holdActivateMs,
                                        )
                                        if (decision == EdgeGestureDecision.ACTIVATE) {
                                            activateAt(change.position)
                                        }
                                    }
                                    continue
                                }

                                val next = nextEvent.changes.firstOrNull { it.id == pointerId } ?: break
                                change = next
                                if (!change.pressed) {
                                    if (activated) change.consume()
                                    break
                                }

                                val delta = change.position - down.position
                                if (!activated) {
                                    val elapsed = (change.uptimeMillis - downTimeMs).coerceAtLeast(0L)
                                    when (
                                        evaluateEdgeTriggerGesture(
                                            deltaX = delta.x,
                                            deltaY = delta.y,
                                            isRightSide = side == SidebarSide.RIGHT,
                                            elapsedMs = elapsed,
                                            verticalThresholdPx = verticalActivationPx,
                                            yieldHorizontalThresholdPx = yieldHorizontalPx,
                                            holdMaxMovePx = holdMaxMovePx,
                                            holdActivateMs = holdActivateMs,
                                        )
                                    ) {
                                        EdgeGestureDecision.YIELD_TO_SYSTEM -> break
                                        EdgeGestureDecision.ACTIVATE -> activateAt(change.position)
                                        EdgeGestureDecision.UNDECIDED -> continue
                                    }
                                }

                                change.consume()
                                val pointerInRoot = geometry.handleOriginInRoot + change.position
                                lastPointerInRoot = pointerInRoot
                                scrubState.anchorYInHost = (pointerInRoot.y - geometry.hostRectInRoot.top).coerceIn(0f, hostBounds.height)

                                val activeRailRect = if (!geometry.railRectInRoot.isEmpty) geometry.railRectInRoot else geometry.hostRectInRoot
                                val railHeight = activeRailRect.height.coerceAtLeast(1f)
                                val localY = (pointerInRoot.y - activeRailRect.top).coerceIn(0f, railHeight)
                                scrubState.externalFingerY = localY

                                val inwardPx = if (side == SidebarSide.RIGHT) {
                                    (activeRailRect.right - pointerInRoot.x).coerceAtLeast(0f)
                                } else {
                                    (pointerInRoot.x - activeRailRect.left).coerceAtLeast(0f)
                                }
                                scrubState.externalInwardPx = inwardPx

                                // 已进入一指连贯拖放态：实时把坐标送给舞台窗口落点预览
                                val curScrubDrag = activeScrubDragApp
                                if (curScrubDrag != null) {
                                    if (inwardPx <= unlockInwardPx) {
                                        // 拖回字母轨取消拖放并恢复选字母
                                        activeScrubDragApp = null
                                        draggingOutApp = null
                                        letterLocked = false
                                        scrubState.externalWaveActive = true
                                        hoveredAppKey = null
                                        lastHoveredKey = null
                                        scrubDragCandidate = null
                                        currentOnIconDragEnd?.invoke(curScrubDrag, pointerInRoot, true)
                                    } else {
                                        currentOnIconDragMove?.invoke(curScrubDrag, pointerInRoot)
                                    }
                                    continue
                                }

                                if (!letterLocked && inwardPx >= lockInwardPx) {
                                    letterLocked = true
                                    scrubState.externalWaveActive = false
                                } else if (letterLocked && inwardPx <= unlockInwardPx) {
                                    letterLocked = false
                                    scrubState.externalWaveActive = true
                                    hoveredAppKey = null
                                    lastHoveredKey = null
                                    scrubDragCandidate = null
                                }

                                if (!letterLocked) {
                                    val idx = ((localY / railHeight) * letters.size)
                                        .toInt()
                                        .coerceIn(0, letters.lastIndex)
                                    if (idx != lastLetterIdx) {
                                        lastLetterIdx = idx
                                        selectedLetter = letters[idx]
                                        hoveredAppKey = null
                                        lastHoveredKey = null
                                        scrubDragCandidate = null
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                } else {
                                    val hitKey = findBestIconHit(
                                        pointerInRoot = pointerInRoot,
                                        iconRects = geometry.iconRects,
                                        inflatePx = inflateHitPx,
                                        snapMarginPx = snapMarginPx,
                                    )
                                    if (hitKey != null) {
                                        hoveredAppKey = hitKey
                                        if (hitKey != lastHoveredKey) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                        lastHoveredKey = hitKey
                                        scrubDragCandidate = currentGroupedApps[currentSelectedLetter]
                                            ?.firstOrNull { it.uniqueUiKey == hitKey }
                                    } else {
                                        val candidate = scrubDragCandidate
                                        val canDragOut = candidate != null &&
                                            currentOnIconDragStart != null &&
                                            isPointerOutsideIconGroup(pointerInRoot, geometry.iconRects, dragOutMarginPx)
                                        if (canDragOut && candidate != null) {
                                            activeScrubDragApp = candidate
                                            draggingOutApp = candidate
                                            hoveredAppKey = null
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            currentOnIconDragStart?.invoke(candidate, pointerInRoot)
                                        } else {
                                            hoveredAppKey = null
                                            lastHoveredKey = null
                                        }
                                    }
                                }
                            }
                        } finally {
                            scrubState.externalWaveActive = false
                            val finishedDrag = activeScrubDragApp
                            if (finishedDrag != null) {
                                draggingOutApp = null
                                phase = EdgeIndexPhase.IDLE
                                hoveredAppKey = null
                                currentOnIconDragEnd?.invoke(finishedDrag, lastPointerInRoot, false)
                            } else if (activated) {
                                val targetKey = hoveredAppKey
                                val activeList = currentGroupedApps[currentSelectedLetter].orEmpty()
                                val hitApp = if (targetKey != null) {
                                    activeList.firstOrNull { it.uniqueUiKey == targetKey }
                                } else {
                                    null
                                }
                                when {
                                    hitApp != null -> {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        phase = EdgeIndexPhase.IDLE
                                        hoveredAppKey = null
                                        currentOnLaunchInMain(hitApp)
                                    }
                                    !letterLocked && activeList.size == 1 -> {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        phase = EdgeIndexPhase.IDLE
                                        hoveredAppKey = null
                                        currentOnLaunchInMain(activeList.first())
                                    }
                                    !letterLocked && activeList.size > 1 -> {
                                        phase = EdgeIndexPhase.PINNED
                                        hoveredAppKey = null
                                    }
                                    else -> {
                                        phase = EdgeIndexPhase.IDLE
                                        hoveredAppKey = null
                                    }
                                }
                            }
                        }
                    }
                },
            contentAlignment = if (side == SidebarSide.RIGHT) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            // 仅对中间 104dp 抓手胶囊做系统手势排斥，其余边缘 100% 留给系统返回手势
            Box(
                modifier = Modifier
                    .width(16.dp)
                    .height(104.dp)
                    .systemGestureExclusion(),
                contentAlignment = if (side == SidebarSide.RIGHT) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                if (showIdleVisualBar) {
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .width(3.dp)
                            .height(42.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = if (phase == EdgeIndexPhase.IDLE) 0.20f else 0f)),
                    )
                }
            }
        }
    }
}

private fun isPointerOutsideIconGroup(
    pointerInRoot: Offset,
    iconRects: Map<String, Rect>,
    marginPx: Float,
): Boolean {
    if (iconRects.isEmpty()) return false
    var minLeft = Float.POSITIVE_INFINITY
    var minTop = Float.POSITIVE_INFINITY
    var maxRight = Float.NEGATIVE_INFINITY
    var maxBottom = Float.NEGATIVE_INFINITY
    for (r in iconRects.values) {
        if (r.left < minLeft) minLeft = r.left
        if (r.top < minTop) minTop = r.top
        if (r.right > maxRight) maxRight = r.right
        if (r.bottom > maxBottom) maxBottom = r.bottom
    }
    return !Rect(minLeft, minTop, maxRight, maxBottom).inflate(marginPx).contains(pointerInRoot)
}

private fun findBestIconHit(
    pointerInRoot: Offset,
    iconRects: Map<String, Rect>,
    inflatePx: Float,
    snapMarginPx: Float,
): String? {
    if (iconRects.isEmpty()) return null
    iconRects.entries.firstOrNull { it.value.inflate(inflatePx).contains(pointerInRoot) }?.let {
        return it.key
    }

    var minLeft = Float.POSITIVE_INFINITY
    var minTop = Float.POSITIVE_INFINITY
    var maxRight = Float.NEGATIVE_INFINITY
    var maxBottom = Float.NEGATIVE_INFINITY
    for (r in iconRects.values) {
        if (r.left < minLeft) minLeft = r.left
        if (r.top < minTop) minTop = r.top
        if (r.right > maxRight) maxRight = r.right
        if (r.bottom > maxBottom) maxBottom = r.bottom
    }
    val groupBounds = Rect(minLeft, minTop, maxRight, maxBottom).inflate(snapMarginPx)
    if (!groupBounds.contains(pointerInRoot)) return null

    var bestKey: String? = null
    var bestDist = Float.POSITIVE_INFINITY
    for ((k, r) in iconRects) {
        val dx = pointerInRoot.x - r.center.x
        val dy = pointerInRoot.y - r.center.y
        val dist = dx * dx + dy * dy
        if (dist < bestDist) {
            bestDist = dist
            bestKey = k
        }
    }
    return bestKey
}

@Composable
private fun HoverAppLabelPill(label: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xA80F172A))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PinnedHintRow(
    hintText: String,
    onClose: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0x990F172A))
            .padding(start = 10.dp, end = 2.dp),
    ) {
        Text(
            text = hintText,
            color = Color.White.copy(alpha = 0.84f),
            fontSize = 10.5.sp,
        )
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "关闭边缘索引", onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "关闭",
                tint = Color.White.copy(alpha = 0.90f),
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Stable
private class InternalRailScrubState {
    var active by mutableStateOf(false)
    var fingerY by mutableFloatStateOf(0f)
    var inwardPx by mutableFloatStateOf(0f)
    var selectedIndex by mutableIntStateOf(0)
}

@Composable
private fun GraceCurveEdgeAlphabetRail(
    letters: List<Char>,
    side: SidebarSide,
    selectedLetter: Char,
    scrubState: EdgeIndexScrubState,
    onRailBoundsChanged: (Rect) -> Unit,
    onSelectLetter: (Char) -> Unit,
    onFingerYChanged: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (letters.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val reduceMotion = rememberReduceMotionEnabled()
    val currentOnRailBoundsChanged by rememberUpdatedState(onRailBoundsChanged)
    val currentOnSelectLetter by rememberUpdatedState(onSelectLetter)
    val currentOnFingerYChanged by rememberUpdatedState(onFingerYChanged)

    var railHeightPx by remember { mutableFloatStateOf(1f) }
    var railWidthPx by remember { mutableFloatStateOf(with(density) { 24.dp.toPx() }) }
    val internalState = remember { InternalRailScrubState() }

    val waveActive by remember(scrubState) {
        derivedStateOf { internalState.active || scrubState.externalWaveActive }
    }

    val waveProgressState = animateFloatAsState(
        targetValue = if (waveActive) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.86f, stiffness = 700f),
        label = "edgeCurveWave",
    )

    val waveRadiusPx = with(density) { 74.dp.toPx() }
    val basePullPx = with(density) { 30.dp.toPx() }
    val directionSign = if (side == SidebarSide.RIGHT) -1f else 1f

    Box(
        modifier = modifier
            .onGloballyPositioned { currentOnRailBoundsChanged(it.boundsInRoot()) }
            .onSizeChanged {
                railHeightPx = it.height.toFloat().coerceAtLeast(1f)
                railWidthPx = it.width.toFloat().coerceAtLeast(1f)
            }
            .pointerInput(letters, side) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val pointerId = down.id
                    var change = down
                    var previousIndex = -1
                    internalState.active = true
                    try {
                        while (true) {
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val y = change.position.y.coerceIn(0f, railHeightPx)
                            internalState.fingerY = y
                            internalState.inwardPx = if (side == SidebarSide.RIGHT) {
                                (railWidthPx - change.position.x).coerceAtLeast(0f)
                            } else {
                                change.position.x.coerceAtLeast(0f)
                            }
                            currentOnFingerYChanged(y)
                            val index = ((y / railHeightPx.coerceAtLeast(1f)) * letters.size)
                                .toInt()
                                .coerceIn(0, letters.lastIndex)
                            internalState.selectedIndex = index
                            if (index != previousIndex) {
                                previousIndex = index
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnSelectLetter(letters[index])
                            }
                            change.consume()
                            change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: break
                        }
                    } finally {
                        internalState.active = false
                    }
                }
            },
    ) {
        val cellHeightPx = railHeightPx / letters.size.coerceAtLeast(1)
        val cellHeightDp = with(density) { cellHeightPx.toDp() }
        val sparseDisplay = cellHeightDp < 13.dp && letters.size > 14

        letters.forEachIndexed { index, ch ->
            GraceCurveEdgeLetterItem(
                ch = ch,
                index = index,
                lastIndex = letters.lastIndex,
                selectedLetter = selectedLetter,
                sparseDisplay = sparseDisplay,
                cellHeightPx = cellHeightPx,
                cellHeightDp = cellHeightDp,
                internalState = internalState,
                scrubState = scrubState,
                waveActive = waveActive,
                waveProgressState = waveProgressState,
                waveRadiusPx = waveRadiusPx,
                basePullPx = basePullPx,
                directionSign = directionSign,
                reduceMotion = reduceMotion,
                modifier = Modifier.align(if (side == SidebarSide.RIGHT) Alignment.TopEnd else Alignment.TopStart),
            )
        }
    }
}

@Composable
private fun GraceCurveEdgeLetterItem(
    ch: Char,
    index: Int,
    lastIndex: Int,
    selectedLetter: Char,
    sparseDisplay: Boolean,
    cellHeightPx: Float,
    cellHeightDp: Dp,
    internalState: InternalRailScrubState,
    scrubState: EdgeIndexScrubState,
    waveActive: Boolean,
    waveProgressState: State<Float>,
    waveRadiusPx: Float,
    basePullPx: Float,
    directionSign: Float,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val isSelected by remember(internalState, index, ch, selectedLetter) {
        derivedStateOf {
            if (internalState.active) internalState.selectedIndex == index else ch == selectedLetter
        }
    }
    val showChar = !sparseDisplay || isSelected || index == 0 || index == lastIndex || index % 2 == 0
    val itemCenterY = (index + 0.5f) * cellHeightPx
    Box(
        modifier = modifier
            .width(24.dp)
            .height(cellHeightDp)
            .offset { IntOffset(0, (index * cellHeightPx).roundToInt()) }
            .graphicsLayer {
                if (reduceMotion) {
                    translationX = 0f
                    scaleX = 1f
                    scaleY = 1f
                } else {
                    val activeFingerY = if (internalState.active) internalState.fingerY else scrubState.externalFingerY
                    val activeInwardPx = if (internalState.active) internalState.inwardPx else scrubState.externalInwardPx
                    val wp = waveProgressState.value
                    val gaussian = computeAlphabetWaveFactor(itemCenterY, activeFingerY, waveRadiusPx)
                    translationX = computeAlphabetWaveDisplacementPx(
                        itemCenterY = itemCenterY,
                        fingerY = activeFingerY,
                        waveRadiusPx = waveRadiusPx,
                        basePullPx = basePullPx,
                        inwardDistancePx = activeInwardPx,
                        waveProgress = wp,
                        directionSign = directionSign,
                        inwardMultiplier = 0.25f,
                        maxExtraPullPx = basePullPx * 0.6f,
                    )
                    val s = 1f + 0.35f * gaussian * wp
                    scaleX = s
                    scaleY = s
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (showChar) ch.toString() else "·",
            color = when {
                isSelected && waveActive -> Color(0xFF93C5FD)
                isSelected -> Color.White
                else -> Color.White.copy(alpha = if (showChar) 0.92f else 0.56f)
            },
            style = TextStyle(
                fontSize = if (isSelected) 11.5.sp else 9.5.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                shadow = EdgeGlyphShadow,
            ),
            modifier = Modifier.wrapContentSize(unbounded = true),
            maxLines = 1,
        )
    }
}
