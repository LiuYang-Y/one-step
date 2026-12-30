package com.qingke.desk.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingke.desk.core.data.WorkspaceKeyboardMode
import com.qingke.desk.core.ui.rememberReduceMotionEnabled
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Immutable
private data class KeyboardModeSpec(
    val kbLabel: String,
    val kbBadge: String,
    val kbBadgeBg: Color,
)

private fun keyboardModeSpecOf(mode: WorkspaceKeyboardMode): KeyboardModeSpec = when (mode) {
    WorkspaceKeyboardMode.ADJUST_PAN -> KeyboardModeSpec(
        kbLabel = "物理屏全宽键盘",
        kbBadge = "锚定抬升",
        kbBadgeBg = Color(0xFF10B981),
    )

    WorkspaceKeyboardMode.ADJUST_RESIZE -> KeyboardModeSpec(
        kbLabel = "物理屏全宽键盘",
        kbBadge = "高度重排",
        kbBadgeBg = Color(0xFF3B82F6),
    )

    WorkspaceKeyboardMode.LOCAL_IME -> KeyboardModeSpec(
        kbLabel = "主屏内原生键盘",
        kbBadge = "75%主窗宽",
        kbBadgeBg = Color(0xFF0284C7),
    )
}

/**
 * 工作区设置页中的「主屏键盘适配方案」三选一与交互动画演示组件：
 * - 完整演示方案 1（底部抬升）、方案 2（高度重排 + 重排微闪）、方案 3（主窗同宽屏内键盘 + 连打高亮）；
 * - 仅展示简洁分段切换与交互动画演示（点击仿真微信输入框可手动切换弹出/收起，切换方案自动恢复循环演示）。
 */
@Composable
internal fun KeyboardModeSettingSection(
    selectedMode: WorkspaceKeyboardMode,
    onSelectMode: (WorkspaceKeyboardMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotionEnabled()
    var previewMode by remember(selectedMode) { mutableStateOf(selectedMode) }
    val hasPendingChange = previewMode != selectedMode
    val spec = remember(previewMode) { keyboardModeSpecOf(previewMode) }
    var kbOpen by remember { mutableStateOf(true) }
    var autoPlay by remember { mutableStateOf(true) }
    var replayNonce by remember { mutableIntStateOf(0) }
    var replayFromClosed by remember { mutableStateOf(true) }

    val kbProgress = remember { Animatable(if (reduceMotion) 1f else 0f) }
    val relayoutFlashAlpha = remember { Animatable(0f) }
    var activeKeyStep by remember { mutableIntStateOf(-1) }

    // 自动循环演示：每 2.2s 在弹出与收起间切换
    LaunchedEffect(previewMode, autoPlay, replayNonce) {
        if (!autoPlay) return@LaunchedEffect
        delay(2_200L)
        while (autoPlay) {
            replayFromClosed = false
            kbOpen = !kbOpen
            delay(2_200L)
        }
    }

    // 单一真相源协程驱动所有动画（键盘滑入/滑出、方案 2 重排微闪、方案 3 键位连打高亮），避免多协程竞态
    LaunchedEffect(previewMode, kbOpen, replayNonce, reduceMotion) {
        activeKeyStep = -1
        relayoutFlashAlpha.snapTo(0f)
        val shouldReset = replayFromClosed
        replayFromClosed = false
        val target = if (kbOpen) 1f else 0f
        if (reduceMotion) {
            kbProgress.snapTo(target)
        } else {
            if (shouldReset && kbOpen) {
                kbProgress.snapTo(0f)
                delay(60L)
            }
            kbProgress.animateTo(target, tween(durationMillis = 420, easing = CalmDecelerateEasing))
        }
        if (kbOpen && previewMode == WorkspaceKeyboardMode.ADJUST_RESIZE && !reduceMotion) {
            relayoutFlashAlpha.snapTo(0f)
            relayoutFlashAlpha.animateTo(0.42f, tween(durationMillis = 110, easing = FastOutSlowInEasing))
            relayoutFlashAlpha.animateTo(0f, tween(durationMillis = 220, easing = FastOutSlowInEasing))
        }
        if (kbOpen && previewMode == WorkspaceKeyboardMode.LOCAL_IME) {
            val tapSeq = intArrayOf(2, 9, 5, 11)
            var idx = 0
            while (true) {
                activeKeyStep = tapSeq[idx % tapSeq.size]
                delay(280L)
                activeKeyStep = -1
                delay(220L)
                idx++
            }
        }
    }

    val manualToggleKb: () -> Unit = {
        autoPlay = false
        replayFromClosed = false
        kbOpen = !kbOpen
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SettingsSegmentedControl(
            options = listOf(
                WorkspaceKeyboardMode.ADJUST_PAN to "方案1 底部抬升",
                WorkspaceKeyboardMode.ADJUST_RESIZE to "方案2 高度缩放",
                WorkspaceKeyboardMode.LOCAL_IME to "方案3 屏内键盘",
            ),
            selected = previewMode,
            onSelect = { next ->
                previewMode = next
                autoPlay = true
                replayFromClosed = true
                kbOpen = true
                replayNonce++
            },
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF0B1325))
                .border(0.7.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val phoneWidth = minOf(176.dp, maxWidth.coerceAtLeast(136.dp))
            val phoneHeight = phoneWidth * (298f / 176f)
            SimulatedKeyboardPhone(
                mode = previewMode,
                spec = spec,
                kbOpen = kbOpen,
                kbProgressProvider = { kbProgress.value },
                flashAlphaProvider = { relayoutFlashAlpha.value },
                activeKeyIndex = activeKeyStep,
                phoneWidth = phoneWidth,
                phoneHeight = phoneHeight,
                onToggleKeyboard = manualToggleKb,
            )
        }

        AnimatedVisibility(
            visible = hasPendingChange,
            enter = expandVertically(tween(180)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(150)) + fadeOut(tween(150)),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(0.34f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(0.7.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) {
                            previewMode = selectedMode
                            autoPlay = true
                            replayFromClosed = true
                            kbOpen = true
                            replayNonce++
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "取消",
                        color = Color.White.copy(alpha = 0.82f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(0.66f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color(0xFF2563EB), Color(0xFF0284C7)),
                            ),
                        )
                        .clickable(role = Role.Button) {
                            onSelectMode(previewMode)
                        }
                        .padding(vertical = 10.dp, horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "应用并重启生效",
                        color = Color.White,
                        fontSize = 12.sp,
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
private fun SimulatedKeyboardPhone(
    mode: WorkspaceKeyboardMode,
    spec: KeyboardModeSpec,
    kbOpen: Boolean,
    kbProgressProvider: () -> Float,
    flashAlphaProvider: () -> Float,
    activeKeyIndex: Int,
    phoneWidth: Dp,
    phoneHeight: Dp,
    onToggleKeyboard: () -> Unit,
) {
    val density = LocalDensity.current
    val topMediaHeight = phoneHeight * 0.245f
    val topBarHeight = 16.dp
    val sideRailWidth = phoneWidth * 0.255f
    val mainChromeHeight = 16.dp
    val kbHeight = phoneHeight * 0.315f
    val mainFullViewportHeight = (phoneHeight - topMediaHeight - mainChromeHeight).coerceAtLeast(80.dp)

    val kbHeightPx = with(density) { kbHeight.toPx() }
    val mainFullViewportPx = with(density) { mainFullViewportHeight.toPx() }
    val sideRailWidthPx = with(density) { sideRailWidth.toPx() }
    val phoneWidthPx = with(density) { phoneWidth.toPx() }

    val reduceMotion = rememberReduceMotionEnabled()
    val pulseTransition = rememberInfiniteTransition(label = "kbInputPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = if (reduceMotion) 0.45f else 0.25f,
        targetValue = if (reduceMotion) 0.45f else 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 950, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseAlpha",
    )

    Box(
        modifier = Modifier
            .size(width = phoneWidth, height = phoneHeight)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF0A101E))
            .border(1.8.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(20.dp)),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 顶部 16:9 播放区
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(topMediaHeight)
                    .background(Color(0xFF0F172A)),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF1D3557), Color(0xFF0F172A), Color(0xFF1E293B)),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "16:9 顶屏视频",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 8.sp,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = 6.dp, top = 4.dp),
                    )
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.size(8.dp)) {
                            val p = Path().apply {
                                moveTo(size.width * 0.2f, 0f)
                                lineTo(size.width, size.height * 0.5f)
                                lineTo(size.width * 0.2f, size.height)
                                close()
                            }
                            drawPath(p, color = Color(0xFF7DD3FC))
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(topBarHeight)
                        .background(Color(0xFF111A2E))
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "B站",
                        color = Color(0xFFBAE6FD),
                        fontSize = 8.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "回主屏 · 收起",
                        color = Color(0xFFBAE6FD).copy(alpha = 0.75f),
                        fontSize = 7.5.sp,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.7.dp)
                    .background(Color.White.copy(alpha = 0.12f)),
            )

            // 下方多窗工作区：左副窗轨 + 右主舞台
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                // 左侧副窗栏
                Column(
                    modifier = Modifier
                        .width(sideRailWidth)
                        .fillMaxHeight()
                        .background(Color(0xFF090F1D))
                        .padding(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    MiniSideSlotCard(
                        label = "酷安",
                        iconColor = Color(0xFF10B981),
                        modifier = Modifier.weight(1f),
                    )
                    MiniSideSlotCard(
                        label = "小红书",
                        iconColor = Color(0xFFF43F5E),
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(4.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "+",
                            color = Color.White.copy(alpha = 0.42f),
                            fontSize = 10.sp,
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .width(0.7.dp)
                        .fillMaxHeight()
                        .background(Color.White.copy(alpha = 0.10f)),
                )

                // 右侧主舞台（微信）
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(Color(0xFF0A0F1C)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(mainChromeHeight)
                            .background(Color(0xFF111A2E))
                            .padding(horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "微信",
                            color = Color(0xFF6EE7B7),
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "中转 · 全屏",
                            color = Color(0xFF7DD3FC).copy(alpha = 0.85f),
                            fontSize = 7.5.sp,
                        )
                    }

                    // 主屏可视视口：三种方案在此呈现不同几何动效
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .layout { measurable, constraints ->
                                val p = kbProgressProvider().coerceIn(0f, 1f)
                                val targetH = (mainFullViewportPx - kbHeightPx * p)
                                    .roundToInt()
                                    .coerceIn(1, constraints.maxHeight.coerceAtLeast(1))
                                val placeable = measurable.measure(
                                    constraints.copy(minHeight = targetH, maxHeight = targetH),
                                )
                                layout(placeable.width, targetH) {
                                    placeable.place(0, 0)
                                }
                            }
                            .clipToBounds()
                            .background(Color(0xFF161C26)),
                    ) {
                        // 方案 1：微信整页保持满高并通过 translationY 向上平滑抬升；
                        // 方案 2 / 方案 3：微信整页随父视口高度实时重排（顶栏固定不动）。
                        val wechatPageModifier = if (mode == WorkspaceKeyboardMode.ADJUST_PAN) {
                            Modifier
                                .fillMaxWidth()
                                .layout { measurable, constraints ->
                                    val fullH = mainFullViewportPx.roundToInt().coerceAtLeast(1)
                                    val placeable = measurable.measure(
                                        constraints.copy(minHeight = fullH, maxHeight = fullH),
                                    )
                                    layout(placeable.width, constraints.maxHeight) {
                                        placeable.place(0, 0)
                                    }
                                }
                                .graphicsLayer {
                                    translationY = -kbHeightPx * kbProgressProvider().coerceIn(0f, 1f)
                                }
                        } else {
                            Modifier.fillMaxSize()
                        }

                        Column(
                            modifier = wechatPageModifier.background(Color(0xFF161C26)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(20.dp)
                                    .background(Color(0xFF1F2937))
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "← 讨论群",
                                    color = Color.White.copy(alpha = 0.92f),
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = "···",
                                    color = Color.White.copy(alpha = 0.50f),
                                    fontSize = 8.sp,
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .clipToBounds()
                                    .padding(horizontal = 5.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom),
                            ) {
                                MiniChatBubble(text = "今晚一起开黑吗？", fromMe = false)
                                MiniChatBubble(text = "马上来，刚回消息", fromMe = true)
                                MiniChatBubble(text = "等你拉房间！", fromMe = false)
                            }

                            // 微信打字栏（点击可直接触发弹出/收起）
                            val previewInputText = when {
                                !kbOpen -> "点此打字…"
                                mode == WorkspaceKeyboardMode.LOCAL_IME && activeKeyIndex >= 0 -> "马上来，等我|"
                                else -> "马上来，等我一|"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(24.dp)
                                    .background(Color(0xFF1E2636))
                                    .clickable(role = Role.Button, onClick = onToggleKeyboard)
                                    .padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(16.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFF0F172A))
                                        .drawBehind {
                                            drawRoundRect(
                                                color = Color(0xFF38BDF8).copy(alpha = pulseAlpha),
                                                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                                                style = Stroke(width = 1.dp.toPx()),
                                            )
                                        }
                                        .padding(horizontal = 4.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    Text(
                                        text = previewInputText,
                                        color = Color(0xFFBAE6FD),
                                        fontSize = 7.8.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .height(16.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFF059669))
                                        .padding(horizontal = 5.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "发",
                                        color = Color.White,
                                        fontSize = 7.8.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }

                        // 方案 1：顶栏暂上移徽章
                        if (mode == WorkspaceKeyboardMode.ADJUST_PAN) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 3.dp, end = 3.dp)
                                    .graphicsLayer {
                                        alpha = kbProgressProvider().coerceIn(0f, 1f)
                                    }
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFFF59E0B).copy(alpha = 0.92f))
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    text = "顶栏暂上移",
                                    color = Color(0xFF0B1220),
                                    fontSize = 7.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }

                        // 方案 2：重排白色微闪遮罩
                        if (mode == WorkspaceKeyboardMode.ADJUST_RESIZE) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = flashAlphaProvider().coerceIn(0f, 1f) }
                                    .background(Color.White),
                            )
                        }
                    }
                }
            }
        }

        // 模拟软键盘叠层：方案 1/2 为物理屏全宽，方案 3 严格贴合右侧 75% 主窗宽
        val isLocal = mode == WorkspaceKeyboardMode.LOCAL_IME
        val kbLeftPx = if (isLocal) sideRailWidthPx.roundToInt() else 0
        val kbWidthDp = with(density) {
            (if (isLocal) (phoneWidthPx - sideRailWidthPx) else phoneWidthPx).coerceAtLeast(1f).toDp()
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .offset { IntOffset(kbLeftPx, 0) }
                .width(kbWidthDp)
                .height(kbHeight)
                .graphicsLayer {
                    val p = kbProgressProvider().coerceIn(0f, 1f)
                    translationY = (1f - p) * (kbHeightPx + 6f)
                }
                .background(Color(0xFF1E2533))
                .border(0.8.dp, Color(0xFF38BDF8).copy(alpha = 0.40f))
                .padding(horizontal = 5.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = spec.kbLabel,
                    color = Color(0xFFBAE6FD),
                    fontSize = 7.2.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(spec.kbBadgeBg)
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = spec.kbBadge,
                        color = Color.White,
                        fontSize = 6.8.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                ) {
                    for (i in 0 until 7) {
                        val lit = isLocal && activeKeyIndex == i
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(13.dp)
                                .clip(RoundedCornerShape(2.5.dp))
                                .background(
                                    if (lit) Color(0xFF38BDF8).copy(alpha = 0.85f)
                                    else Color.White.copy(alpha = 0.16f),
                                ),
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                ) {
                    for (i in 7 until 13) {
                        val lit = isLocal && activeKeyIndex == i
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(13.dp)
                                .clip(RoundedCornerShape(2.5.dp))
                                .background(
                                    if (lit) Color(0xFF38BDF8).copy(alpha = 0.85f)
                                    else Color.White.copy(alpha = 0.16f),
                                ),
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(20.dp)
                            .height(13.dp)
                            .clip(RoundedCornerShape(2.5.dp))
                            .background(Color.White.copy(alpha = 0.10f)),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(13.dp)
                            .clip(RoundedCornerShape(2.5.dp))
                            .background(Color.White.copy(alpha = 0.22f)),
                    )
                    Box(
                        modifier = Modifier
                            .width(28.dp)
                            .height(13.dp)
                            .clip(RoundedCornerShape(2.5.dp))
                            .background(Color(0xFF3B82F6).copy(alpha = 0.88f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniSideSlotCard(
    label: String,
    iconColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFF162038))
            .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(4.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(11.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(iconColor),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.80f),
            fontSize = 7.2.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun MiniChatBubble(
    text: String,
    fromMe: Boolean,
) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (fromMe) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .clip(
                    RoundedCornerShape(
                        topStart = if (fromMe) 6.dp else 2.dp,
                        topEnd = if (fromMe) 2.dp else 6.dp,
                        bottomStart = 6.dp,
                        bottomEnd = 6.dp,
                    ),
                )
                .background(if (fromMe) Color(0xFF16A34A) else Color(0xFF273244))
                .padding(horizontal = 5.dp, vertical = 3.dp),
        ) {
            Text(
                text = text,
                color = if (fromMe) Color.White else Color.White.copy(alpha = 0.88f),
                fontSize = 7.6.sp,
                lineHeight = 9.8.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
