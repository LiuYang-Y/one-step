package com.qingke.desk.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.ui.MiStepSlotView
import kotlin.math.abs
import kotlin.math.roundToInt

internal val CalmDecelerateEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

internal enum class TransitionZoneType {
    MAIN,
    SIDE,
    TOP,
    FULLSCREEN,
}

internal data class TransitionZoneKey(
    val type: TransitionZoneType,
    val index: Int = -1,
)

internal val MainZone = TransitionZoneKey(TransitionZoneType.MAIN)
internal val SideZone = TransitionZoneKey(TransitionZoneType.SIDE)
internal val FullscreenZone = TransitionZoneKey(TransitionZoneType.FULLSCREEN)
internal fun topZone(index: Int): TransitionZoneKey = TransitionZoneKey(TransitionZoneType.TOP, index)

internal enum class LiveSlotRole {
    TOP,
    MAIN,
    SIDE,
}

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

    fun update(key: TransitionZoneKey, boundsInRoot: Rect) {
        if (!boundsInRoot.isEmpty) {
            rawRects[key] = boundsInRoot
        }
    }

    fun relativeRect(key: TransitionZoneKey): Rect? {
        val raw = rawRects[key] ?: return null
        if (raw.isEmpty) return null
        return raw.translate(-rootOrigin)
    }
}

/**
 * 统一活体槽位舞台（Unified Live Slot Stage）：
 * 所有活跃虚拟屏槽位均以 `key(slot.slotId)` 扁平挂载在同一层，每个槽位始终持有唯一的
 * `MiStepSlotView(TextureView)`。主屏/顶部副窗/侧边竖屏副窗之间切换时，直接对活体
 * `TextureView` 做近临界阻尼弹簧 `graphicsLayer` 形变与位移，零重建、零重影、零闪烁。
 */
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
                    onTopTap = { onTopTap(placement.topIndex) },
                    onTopDismiss = { onTopDismiss(placement.topIndex) },
                    onMainStash = onMainStash,
                    onMainMoveToSide = onMainMoveToSide,
                    onMainShowLauncher = onMainShowLauncher,
                    onMainToggleFullscreen = onMainToggleFullscreen,
                    onMainClose = onMainClose,
                    onSideSwapWithMain = onSideSwapWithMain,
                    onSideClose = onSideClose,
                )
            }
        }
    }
}

@Composable
private fun AnimatedLiveSlotCard(
    placement: LiveSlotPlacement,
    bounds: WorkspaceSlotBounds,
    isPortraitLayout: Boolean,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onTopTap: () -> Unit,
    onTopDismiss: () -> Unit,
    onMainStash: () -> Unit,
    onMainMoveToSide: () -> Unit,
    onMainShowLauncher: () -> Unit,
    onMainToggleFullscreen: () -> Unit,
    onMainClose: () -> Unit,
    onSideSwapWithMain: () -> Unit,
    onSideClose: () -> Unit,
) {
    val targetRect = bounds.relativeRect(placement.zoneKey) ?: return
    if (targetRect.width <= 1f || targetRect.height <= 1f) return

    val density = LocalDensity.current
    var prevRect by remember { mutableStateOf<Rect?>(null) }
    var animFromRect by remember { mutableStateOf<Rect?>(null) }
    var animToRect by remember { mutableStateOf<Rect?>(null) }
    val moveProgress = remember { Animatable(1f) }
    var movingToMain by remember { mutableStateOf(false) }

    val enterProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enterProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 260, easing = CalmDecelerateEasing),
        )
    }

    val rectChanged = prevRect?.let { prev ->
        abs(prev.left - targetRect.left) > 3f ||
            abs(prev.top - targetRect.top) > 3f ||
            abs(prev.width - targetRect.width) > 3f ||
            abs(prev.height - targetRect.height) > 3f
    } ?: false

    if (prevRect == null) {
        prevRect = targetRect
    } else if (rectChanged) {
        val currentVisual = if (moveProgress.value < 0.999f && animFromRect != null && animToRect != null) {
            lerpRect(animFromRect!!, animToRect!!, moveProgress.value)
        } else {
            prevRect!!
        }
        animFromRect = currentVisual
        animToRect = targetRect
        movingToMain = placement.role == LiveSlotRole.MAIN
        prevRect = targetRect
    }

    LaunchedEffect(targetRect) {
        val from = animFromRect
        val to = animToRect
        if (from != null && to != null && to == targetRect) {
            moveProgress.snapTo(0f)
            moveProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.92f, stiffness = 320f),
            )
            animFromRect = null
            animToRect = null
        }
    }

    val visProgress by animateFloatAsState(
        targetValue = if (placement.visible) 1f else 0f,
        animationSpec = tween(durationMillis = 220, easing = CalmDecelerateEasing),
        label = "slotVisibility",
    )

    val p = moveProgress.value.coerceIn(0f, 1f)
    val activeFrom = animFromRect
    val curRect = if (activeFrom != null && p < 0.999f) {
        lerpRect(activeFrom, targetRect, p)
    } else {
        targetRect
    }

    val isMoving = activeFrom != null && p < 0.99f
    val cardZIndex = when {
        isMoving -> if (movingToMain) 4f else 2f
        placement.isFullscreen -> 3f
        placement.role == LiveSlotRole.MAIN -> 1.5f
        placement.role == LiveSlotRole.SIDE -> 1.2f
        else -> 0.5f
    }

    val enterP = enterProgress.value.coerceIn(0f, 1f)
    val enterScale = 0.95f + 0.05f * enterP
    val visScale = 0.97f + 0.03f * visProgress
    val cornerDp = if (placement.role == LiveSlotRole.TOP) 6.dp else 0.dp
    val topBarHeight = when (placement.role) {
        LiveSlotRole.MAIN -> if (placement.isFullscreen) 0.dp else 24.dp
        LiveSlotRole.SIDE -> 26.dp
        LiveSlotRole.TOP -> 0.dp
    }
    val chromeAlpha = smoothWindow(0.55f, 1f, p) * visProgress

    val widthDp = with(density) { targetRect.width.toDp() }
    val heightDp = with(density) { targetRect.height.toDp() }

    Box(
        modifier = Modifier
            .zIndex(cardZIndex)
            .offset { IntOffset(targetRect.left.roundToInt(), targetRect.top.roundToInt()) }
            .size(width = widthDp, height = heightDp)
            .graphicsLayer {
                translationX = (curRect.left + curRect.width * 0.5f) - (targetRect.left + targetRect.width * 0.5f)
                translationY = (curRect.top + curRect.height * 0.5f) - (targetRect.top + targetRect.height * 0.5f)
                scaleX = (curRect.width / targetRect.width.coerceAtLeast(1f)) * enterScale * visScale
                scaleY = (curRect.height / targetRect.height.coerceAtLeast(1f)) * enterScale * visScale
                alpha = enterP * visProgress
                shape = RoundedCornerShape(cornerDp)
                clip = true
                shadowElevation = if (isMoving) 18f else 0f
            }
            .background(Color.Black),
    ) {
        // 唯一持久挂载的 MiStepSlotView：在 TOP / MAIN / SIDE 切换全程保持同一组合节点，绝不销毁重建
        MiStepSlotView(
            controller = vdController,
            slotId = placement.slot.slotId,
            aspect = placement.slotAspect,
            interactive = placement.role != LiveSlotRole.TOP,
            touchEnabled = placement.visible && visProgress > 0.5f,
            compactStatus = placement.role == LiveSlotRole.TOP,
            onTapCard = if (placement.role == LiveSlotRole.TOP) onTopTap else null,
            onSwipeOutDismiss = if (placement.role == LiveSlotRole.TOP) onTopDismiss else null,
            onOpenShizukuGuide = onOpenShizukuGuide,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topBarHeight),
        )

        when (placement.role) {
            LiveSlotRole.MAIN -> {
                if (placement.isFullscreen) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 10.dp)
                            .graphicsLayer { alpha = chromeAlpha }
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
                            icon = Icons.Default.FullscreenExit,
                            label = "退出全屏",
                            tint = Color(0xFF93C5FD),
                            onClick = onMainToggleFullscreen,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(24.dp)
                            .graphicsLayer { alpha = chromeAlpha }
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
                        val mainIconBmp = rememberAppIcon(placement.slot.app.packageName, placement.slot.app.activityName)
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
                        LiveStageAction(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            label = null,
                            contentDesc = "返回",
                            onClick = { vdController.injectSlotBackOrDetectExit(placement.slot.slotId, onMainClose) },
                        )
                        LiveStageAction(
                            icon = Icons.Default.VerticalAlignTop,
                            label = "收纳",
                            tint = Color(0xFF93C5FD),
                            onClick = onMainStash,
                        )
                        LiveStageAction(
                            icon = Icons.Default.Smartphone,
                            label = if (isPortraitLayout) "双窗" else "竖屏",
                            tint = Color(0xFF6EE7B7),
                            onClick = onMainMoveToSide,
                        )
                        LiveStageAction(
                            icon = Icons.Default.Apps,
                            label = "应用",
                            onClick = onMainShowLauncher,
                        )
                        LiveStageAction(
                            icon = Icons.Default.Fullscreen,
                            label = "全屏",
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
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(26.dp)
                        .graphicsLayer { alpha = chromeAlpha }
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
                        val sideIconBmp = rememberAppIcon(placement.slot.app.packageName, placement.slot.app.activityName)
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

            LiveSlotRole.TOP -> {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .graphicsLayer { alpha = chromeAlpha }
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val cardIconBmp = rememberAppIcon(placement.slot.app.packageName, placement.slot.app.activityName)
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

                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(16.dp)
                        .graphicsLayer { alpha = chromeAlpha }
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.52f))
                        .clickable(onClick = onTopDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "移出副窗",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(10.dp),
                    )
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
            .clickable(onClick = onClick)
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
