package com.qingke.desk.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingke.desk.core.ui.rememberReduceMotionEnabled
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * 主屏 ↔ 应用抽屉双向升降联动：x 为透明度(0..1)，y 为垂直位移倍数(-1..1)。
 */
@Stable
internal class GraceHomeDrawerMotion(initialDrawerOpen: Boolean) {
    val home = Animatable(
        if (initialDrawerOpen) Offset(0f, -1f) else Offset(1f, 0f),
        Offset.VectorConverter,
    )
    val drawer = Animatable(
        if (initialDrawerOpen) Offset(1f, 0f) else Offset(0f, 1f),
        Offset.VectorConverter,
    )
    val isRunning: Boolean get() = home.isRunning || drawer.isRunning

    suspend fun snapTo(drawerOpen: Boolean) {
        home.snapTo(if (drawerOpen) Offset(0f, -1f) else Offset(1f, 0f))
        drawer.snapTo(if (drawerOpen) Offset(1f, 0f) else Offset(0f, -1f))
    }

    suspend fun animateTo(drawerOpen: Boolean) = coroutineScope {
        val incoming = if (drawerOpen) drawer else home
        val outgoing = if (drawerOpen) home else drawer
        if (incoming.value == Offset(1f, 0f) && outgoing.value.x == 0f) {
            outgoing.snapTo(Offset(0f, -1f))
            return@coroutineScope
        }
        if (incoming.value.x == 0f) {
            incoming.snapTo(Offset(0f, 1f))
        }
        launch { incoming.animateTo(Offset(1f, 0f), tween(260, easing = FastOutSlowInEasing)) }
        launch { outgoing.animateTo(Offset(0f, -1f), tween(260, easing = FastOutSlowInEasing)) }
    }
}

internal enum class GraceOrbAction {
    Search,
    AppList,
}

internal data class GraceOrbOrigin(
    val bounds: Rect,
    val velocity: Offset = Offset.Zero,
)

private val GraceOpeningEasing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
private val AlphabetGlyphShadow = Shadow(
    color = Color.Black.copy(alpha = 0.55f),
    offset = Offset(0f, 1f),
    blurRadius = 3f,
)

/**
 * 悬浮球过场动画状态机：支持贝塞尔飞行形变（Search）与径向水波纹展开（AppList）。
 */
@Stable
internal class GraceOrbTransition(
    val action: GraceOrbAction,
    val origin: GraceOrbOrigin,
    private val durationMillis: Int = 460,
) {
    val progress = Animatable(0f)
    var viewport by mutableStateOf(Rect.Zero)
    var searchBounds by mutableStateOf(Rect.Zero)

    val fraction: Float get() = progress.value.coerceIn(0f, 1f)
    val searchBackground: Float get() = graceSmoothStep(0.04f, 0.78f, fraction)
    val searchBarAlpha: Float get() = graceSmoothStep(0.84f, 0.94f, fraction)
    val searchResultsAlpha: Float get() = graceSmoothStep(0.58f, 0.98f, fraction)

    suspend fun animate() {
        withTimeoutOrNull(350) {
            snapshotFlow {
                !viewport.isEmpty && (action != GraceOrbAction.Search || !searchBounds.isEmpty)
            }.first { it }
        }
        val velocity = if (action == GraceOrbAction.Search) {
            val tangent = (searchControls().first - origin.bounds.center) * 3f
            ((origin.velocity.x * tangent.x + origin.velocity.y * tangent.y) /
                (tangent.x * tangent.x + tangent.y * tangent.y).coerceAtLeast(1f)).coerceIn(0f, 2.5f)
        } else {
            (origin.velocity.getDistance() / viewport.height.coerceAtLeast(1f)).coerceIn(0f, 2.5f)
        }
        val duration = durationMillis.coerceIn(100, 1500)
        val initialSlope = velocity * duration / 1_000f
        val easing = Easing { time ->
            val remaining = 1f - time
            val coast = initialSlope * time * remaining * remaining * remaining * remaining
            (GraceOpeningEasing.transform(time) + coast).coerceIn(0f, 1f)
        }
        progress.animateTo(1f, tween(duration, easing = easing))
    }

    fun searchControls(): Pair<Offset, Offset> {
        val from = origin.bounds.center
        val to = searchBounds.takeUnless { it.isEmpty }?.center ?: from
        val lift = (from.y - to.y).coerceAtLeast(0f) * 0.72f
        val momentum = origin.velocity * 0.16f
        val bend = Offset(
            momentum.x.coerceIn(-viewport.width * 0.24f, viewport.width * 0.24f),
            momentum.y.coerceIn(-viewport.height * 0.16f, viewport.height * 0.16f),
        )
        return (from + Offset(bend.x, -lift + bend.y)) to
            (to + Offset((from.x - to.x) * 0.85f + bend.x * 0.2f, 0f))
    }

    fun revealCenter(): Offset {
        val p = fraction
        val limit = origin.bounds.maxDimension * 3f
        val drift = origin.velocity * (0.16f * p * (1f - p) * (1f - p))
        return origin.bounds.center + Offset(
            drift.x.coerceIn(-limit, limit),
            drift.y.coerceIn(-limit, limit),
        )
    }

    fun revealRadius(softEdge: Float): Float {
        val center = revealCenter()
        val farthest = maxOf(
            (viewport.topLeft - center).getDistance(),
            (viewport.topRight - center).getDistance(),
            (viewport.bottomLeft - center).getDistance(),
            (viewport.bottomRight - center).getDistance(),
        ) + softEdge
        return graceMix(origin.bounds.maxDimension / 2f, farthest, fraction)
    }

    fun revealEdge(maximum: Float): Float =
        graceMix(maximum / 26f, maximum, graceSmoothStep(0f, 0.25f, fraction))
}

/**
 * 互补柔边径向水波纹遮罩：reveal=true 用于新页揭示，reveal=false 用于旧页退场。
 */
@Composable
internal fun Modifier.graceRadialReveal(
    transition: GraceOrbTransition?,
    reveal: Boolean,
): Modifier {
    val positionHolder = remember { OrbPositionHolder() }
    if (transition == null) return this
    return onGloballyPositioned { positionHolder.position = it.positionInRoot() }
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val edge = transition.revealEdge(52.dp.toPx())
            drawRect(
                brush = graceRevealBrush(
                    center = transition.revealCenter() - positionHolder.position,
                    radius = transition.revealRadius(edge),
                    edge = edge,
                ),
                blendMode = if (reveal) BlendMode.DstIn else BlendMode.DstOut,
            )
        }
}

private class OrbPositionHolder {
    var position: Offset = Offset.Zero
}

/**
 * 悬浮球过场视觉覆盖层：消费过场期间触摸，渲染贝塞尔形变球或水波纹光晕。
 */
@Composable
internal fun GraceOrbTransitionOverlay(transition: GraceOrbTransition) {
    val orbColor = Color(0xFF2563EB)
    val searchFieldColor = Color(0xFF0F172A).copy(alpha = 0.88f)
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { transition.viewport = it.boundsInRoot() }
            .pointerInput(transition) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        val p = transition.fraction
        val root = transition.viewport.topLeft
        when (transition.action) {
            GraceOrbAction.Search -> {
                val source = transition.origin.bounds
                val target = transition.searchBounds.takeUnless { it.isEmpty } ?: source
                val from = source.center
                val to = target.center
                val (control1, control2) = transition.searchControls()
                val center = graceBezier(from, control1, control2, to, p) - root
                val tangent = graceBezierTangent(from, control1, control2, to, p)
                val morph = graceSmoothStep(0.66f, 0.98f, p)
                val departure = graceSmoothStep(0f, 0.14f, p)
                val speed = tangent.getDistance() * transition.progress.velocity.coerceAtLeast(0f)
                val pull = (speed / (source.height.coerceAtLeast(1f) * 32f)).coerceIn(0f, 0.3f) *
                    departure * (1f - morph)
                val diameter = graceMix(source.height, target.height, p)
                val width = graceMix(graceMix(source.width, diameter, departure) * (1f + pull), target.width, morph)
                val height = graceMix(diameter / (1f + pull * 0.55f), target.height, morph)
                val angle = (atan2(tangent.y, tangent.x) * 180f / Math.PI.toFloat()) * departure *
                    (1f - graceSmoothStep(0.44f, 0.66f, p))
                val alpha = 1f - graceSmoothStep(0.94f, 1f, p)
                withTransform({ rotate(angle, center) }) {
                    drawRoundRect(
                        color = lerp(orbColor, searchFieldColor, morph).copy(alpha = alpha),
                        topLeft = center - Offset(width / 2f, height / 2f),
                        size = Size(width, height),
                        cornerRadius = CornerRadius(graceMix(width / 2f, height / 2f, morph), height / 2f),
                    )
                }
            }

            GraceOrbAction.AppList -> {
                val edge = transition.revealEdge(52.dp.toPx())
                val center = transition.revealCenter() - root
                val radius = transition.revealRadius(edge)
                val remainingFill = (1f - p / 0.48f).coerceIn(0f, 1f)
                drawRect(
                    brush = graceRevealBrush(center, radius, edge, orbColor),
                    alpha = remainingFill * remainingFill * remainingFill,
                )
            }
        }
    }
}

@Stable
private class OrbTrackingHolder {
    var bounds: Rect = Rect.Zero
    var releaseVelocity: Offset = Offset.Zero
    var reboundJob: Job? = null
    var visualMovement by mutableStateOf(Offset.Zero)
    var visualScaleX by mutableFloatStateOf(1f)
    var visualScaleY by mutableFloatStateOf(1f)
}

/**
 * 右下角弹性橡皮筋悬浮球：支持轻点进入搜索、上滑水波纹展开全部应用、长按打开设置。
 */
@Composable
internal fun GraceFloatingOrb(
    hidden: Boolean,
    onTap: (GraceOrbOrigin) -> Unit,
    onSwipeUp: (GraceOrbOrigin) -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotionEnabled()
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnSwipeUp by rememberUpdatedState(onSwipeUp)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val resistanceDistance = with(density) { 72.dp.toPx() }
    val swipeThreshold = with(density) { 20.dp.toPx() }
    val orbSize = 48.dp

    val holder = remember { OrbTrackingHolder() }
    val tracker = remember { VelocityTracker() }

    fun currentOrigin(): GraceOrbOrigin {
        val b = holder.bounds
        val movement = holder.visualMovement
        val visualCenter = b.center + movement
        val halfSize = Offset(b.width * holder.visualScaleX / 2f, b.height * holder.visualScaleY / 2f)
        return GraceOrbOrigin(
            bounds = Rect(visualCenter - halfSize, visualCenter + halfSize),
            velocity = holder.releaseVelocity,
        )
    }

    Box(
        modifier = modifier
            .size(orbSize)
            .semantics {
                role = Role.Button
                contentDescription = "搜索应用"
                customActions = listOf(
                    CustomAccessibilityAction("展开全部应用") {
                        currentOnSwipeUp(currentOrigin())
                        true
                    },
                    CustomAccessibilityAction("打开工作区设置") {
                        currentOnLongPress()
                        true
                    },
                )
            }
            .onGloballyPositioned { holder.bounds = it.boundsInRoot() }
            .pointerInput(reduceMotion) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    holder.reboundJob?.cancel()
                    holder.reboundJob = null
                    holder.releaseVelocity = Offset.Zero
                    tracker.resetTracking()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change != null) {
                                tracker.addPosition(change.uptimeMillis, change.position)
                                val velocity = tracker.calculateVelocity()
                                val drag = change.position - down.position
                                val length = drag.getDistance()
                                val resistance = 1f + length / resistanceDistance
                                val raw = Offset(velocity.x, velocity.y)
                                holder.releaseVelocity = raw * (0.42f / resistance) - if (length > 0f) {
                                    drag * (0.42f * (drag.x * raw.x + drag.y * raw.y) /
                                        (resistanceDistance * resistance * resistance * length))
                                } else {
                                    Offset.Zero
                                }
                            }
                            val held = change?.pressed == true && event.changes.count { it.pressed } == 1
                            if (held && !reduceMotion) {
                                val displacement = change.position - down.position
                                val distance = displacement.getDistance()
                                val stretch = (distance / resistanceDistance).coerceIn(0f, 1f) * 0.08f
                                holder.visualMovement = displacement * (0.42f / (1f + distance / resistanceDistance))
                                holder.visualScaleX = 0.92f + if (abs(displacement.x) > abs(displacement.y)) stretch else 0f
                                holder.visualScaleY = 0.92f + if (abs(displacement.y) >= abs(displacement.x)) stretch else 0f
                            }
                        } while (held)
                    } finally {
                        holder.reboundJob?.cancel()
                        holder.reboundJob = scope.launch {
                            if (reduceMotion) {
                                holder.visualMovement = Offset.Zero
                                holder.visualScaleX = 1f
                                holder.visualScaleY = 1f
                            } else {
                                val startMove = holder.visualMovement
                                val startScaleX = holder.visualScaleX
                                val startScaleY = holder.visualScaleY
                                coroutineScope {
                                    launch {
                                        animate(
                                            typeConverter = Offset.VectorConverter,
                                            initialValue = startMove,
                                            targetValue = Offset.Zero,
                                            animationSpec = spring(dampingRatio = 0.58f, stiffness = 420f),
                                        ) { value, _ -> holder.visualMovement = value }
                                    }
                                    launch {
                                        animate(
                                            initialValue = startScaleX,
                                            targetValue = 1f,
                                            animationSpec = spring(dampingRatio = 0.6f, stiffness = 650f),
                                        ) { value, _ -> holder.visualScaleX = value }
                                    }
                                    launch {
                                        animate(
                                            initialValue = startScaleY,
                                            targetValue = 1f,
                                            animationSpec = spring(dampingRatio = 0.6f, stiffness = 650f),
                                        ) { value, _ -> holder.visualScaleY = value }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .pointerInput(swipeThreshold) {
                var travel = Offset.Zero
                detectDragGestures(
                    onDragStart = { travel = Offset.Zero },
                    onDragCancel = { travel = Offset.Zero },
                    onDragEnd = {
                        if (travel.getDistance() >= swipeThreshold && abs(travel.y) >= abs(travel.x) && travel.y < 0f) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnSwipeUp(currentOrigin())
                        }
                        travel = Offset.Zero
                    },
                ) { change, amount ->
                    change.consume()
                    travel += amount
                }
            }
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { currentOnTap(currentOrigin()) },
                onLongClick = { currentOnLongPress() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = if (hidden) 0f else 1f
                    val m = holder.visualMovement
                    translationX = m.x
                    translationY = m.y
                    scaleX = holder.visualScaleX
                    scaleY = holder.visualScaleY
                }
                .shadow(10.dp, CircleShape)
                .clip(CircleShape)
                .background(Color(0xFF2563EB).copy(alpha = 0.92f))
                .border(1.dp, Color(0xFF93C5FD).copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "搜索或上滑展开全部应用",
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Stable
private class GraceScrubState {
    var active by mutableStateOf(false)
    var fingerY by mutableFloatStateOf(0f)
    var inwardDistance by mutableFloatStateOf(0f)
    var selectedIndex by mutableIntStateOf(0)
}

/**
 * 零重组绘制层物理高斯波浪滑轨：
 * 拖拽全程在 graphicsLayer 绘制阶段计算高斯波浪偏移，不触发字母项重组。
 */
@Composable
internal fun GraceWaveAlphabetRail(
    letters: List<Char>,
    selectedLetter: Char,
    onSelectLetter: (Char) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (letters.isEmpty()) return
    val haptic by rememberUpdatedState(LocalHapticFeedback.current)
    val currentOnSelect by rememberUpdatedState(onSelectLetter)
    val density = LocalDensity.current
    val reduceMotion = rememberReduceMotionEnabled()

    var railHeightPx by remember { mutableFloatStateOf(1f) }
    var railWidthPx by remember { mutableFloatStateOf(with(density) { 36.dp.toPx() }) }
    val state = remember { GraceScrubState() }

    val waveRadius = with(density) { 82.dp.toPx() }
    val basePull = with(density) { 50.dp.toPx() }
    val indicatorSize = with(density) { 46.dp.toPx() }
    val indicatorGap = with(density) { 14.dp.toPx() }
    val glyphHalfWidth = with(density) { 9.dp.toPx() }

    val waveState = animateFloatAsState(
        targetValue = if (state.active) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.86f, stiffness = 700f),
        label = "graceAlphabetWave",
    )

    Box(
        modifier = modifier
            .onSizeChanged {
                railHeightPx = it.height.toFloat().coerceAtLeast(1f)
                railWidthPx = it.width.toFloat().coerceAtLeast(1f)
            }
            .pointerInput(letters) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val pointerId = down.id
                    var change = down
                    var previousIndex = -1
                    state.active = true
                    try {
                        while (true) {
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val y = change.position.y.coerceIn(0f, railHeightPx)
                            state.fingerY = y
                            state.inwardDistance = (railWidthPx - change.position.x).coerceAtLeast(0f)
                            val index = ((y / railHeightPx.coerceAtLeast(1f)) * letters.size)
                                .toInt()
                                .coerceIn(0, letters.lastIndex)
                            state.selectedIndex = index
                            if (index != previousIndex) {
                                previousIndex = index
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnSelect(letters[index])
                            }
                            change.consume()
                            change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: break
                        }
                    } finally {
                        state.active = false
                    }
                }
            },
    ) {
        val cellHeightPx = railHeightPx / letters.size.coerceAtLeast(1)
        val cellHeightDp = with(density) { cellHeightPx.toDp() }
        val sparseDisplay = cellHeightDp < 13.dp && letters.size > 14

        letters.forEachIndexed { index, ch ->
            GraceWaveAlphabetLetterItem(
                ch = ch,
                index = index,
                lastIndex = letters.lastIndex,
                selectedLetter = selectedLetter,
                sparseDisplay = sparseDisplay,
                cellHeightPx = cellHeightPx,
                cellHeightDp = cellHeightDp,
                state = state,
                waveState = waveState,
                waveRadius = waveRadius,
                basePull = basePull,
                reduceMotion = reduceMotion,
                modifier = Modifier.align(Alignment.TopEnd),
            )
        }

        // 左侧跟随手指的大字母气泡
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(46.dp)
                .graphicsLayer {
                    val w = waveState.value
                    val extraPull = (state.inwardDistance * 0.35f).coerceIn(0f, basePull)
                    val pull = if (reduceMotion) 0f else (basePull + extraPull) * w
                    translationX = -(indicatorSize + glyphHalfWidth + indicatorGap - railWidthPx / 2f + pull)
                    translationY = (state.fingerY - indicatorSize / 2f)
                        .coerceIn(0f, (railHeightPx - indicatorSize).coerceAtLeast(0f))
                    alpha = w
                    val s = if (reduceMotion) 1f else 0.85f + w * 0.15f
                    scaleX = s
                    scaleY = s
                }
                .shadow(10.dp, CircleShape)
                .clip(CircleShape)
                .background(Color(0xFF1E3A8A).copy(alpha = 0.92f))
                .border(1.dp, Color(0xFF93C5FD).copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            GraceWaveIndicatorGlyph(letters = letters, state = state)
        }
    }
}

@Composable
private fun GraceWaveIndicatorGlyph(
    letters: List<Char>,
    state: GraceScrubState,
) {
    val ch = letters.getOrNull(state.selectedIndex) ?: '★'
    Text(
        text = ch.toString(),
        color = Color.White,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun GraceWaveAlphabetLetterItem(
    ch: Char,
    index: Int,
    lastIndex: Int,
    selectedLetter: Char,
    sparseDisplay: Boolean,
    cellHeightPx: Float,
    cellHeightDp: Dp,
    state: GraceScrubState,
    waveState: State<Float>,
    waveRadius: Float,
    basePull: Float,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val isActiveMatch by remember(state, index) {
        derivedStateOf { state.active && state.selectedIndex == index }
    }
    val isSelected by remember(state, index, ch, selectedLetter) {
        derivedStateOf { if (state.active) state.selectedIndex == index else ch == selectedLetter }
    }
    val showChar = !sparseDisplay || isSelected || index == 0 || index == lastIndex || index % 2 == 0

    Box(
        modifier = modifier
            .width(34.dp)
            .height(cellHeightDp)
            .offset { IntOffset(0, (index * cellHeightPx).roundToInt()) }
            .graphicsLayer {
                translationX = if (reduceMotion) {
                    0f
                } else {
                    computeAlphabetWaveDisplacementPx(
                        itemCenterY = (index + 0.5f) * cellHeightPx,
                        fingerY = state.fingerY,
                        waveRadiusPx = waveRadius,
                        basePullPx = basePull,
                        inwardDistancePx = state.inwardDistance,
                        waveProgress = waveState.value,
                        directionSign = -1f,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (showChar) ch.toString() else "·",
            color = when {
                isActiveMatch -> Color(0xFF93C5FD)
                isSelected -> Color(0xFF60A5FA)
                else -> Color.White.copy(alpha = if (showChar) 0.72f else 0.42f)
            },
            style = TextStyle(
                fontSize = 10.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                shadow = AlphabetGlyphShadow,
            ),
            modifier = Modifier.wrapContentSize(unbounded = true),
            maxLines = 1,
        )
    }
}

private fun graceRevealBrush(
    center: Offset,
    radius: Float,
    edge: Float,
    color: Color = Color.White,
): Brush = Brush.radialGradient(
    0f to color,
    (1f - edge / radius.coerceAtLeast(0.5f)).coerceIn(0f, 0.999f) to color,
    1f to color.copy(alpha = 0f),
    center = center,
    radius = radius.coerceAtLeast(0.5f),
)

private fun graceBezier(a: Offset, b: Offset, c: Offset, d: Offset, t: Float): Offset {
    val u = 1f - t
    return a * (u * u * u) + b * (3f * u * u * t) + c * (3f * u * t * t) + d * (t * t * t)
}

private fun graceBezierTangent(a: Offset, b: Offset, c: Offset, d: Offset, t: Float): Offset {
    val u = 1f - t
    return (b - a) * (3f * u * u) + (c - b) * (6f * u * t) + (d - c) * (3f * t * t)
}

private fun graceMix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun graceSmoothStep(start: Float, end: Float, value: Float): Float {
    val t = ((value - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun computeAlphabetWaveFactor(
    itemCenterY: Float,
    fingerY: Float,
    waveRadiusPx: Float,
): Float {
    val safeRadius = waveRadiusPx.coerceAtLeast(1f)
    val distance = itemCenterY - fingerY
    return exp(-(distance * distance) / (2f * safeRadius * safeRadius))
}

internal fun computeAlphabetWaveDisplacementPx(
    itemCenterY: Float,
    fingerY: Float,
    waveRadiusPx: Float,
    basePullPx: Float,
    inwardDistancePx: Float,
    waveProgress: Float,
    directionSign: Float,
    inwardMultiplier: Float = 0.35f,
    maxExtraPullPx: Float = basePullPx,
): Float {
    val gaussian = computeAlphabetWaveFactor(itemCenterY, fingerY, waveRadiusPx)
    val extraPull = (inwardDistancePx * inwardMultiplier).coerceIn(0f, maxExtraPullPx)
    return directionSign * (basePullPx + extraPull) * gaussian * waveProgress
}
