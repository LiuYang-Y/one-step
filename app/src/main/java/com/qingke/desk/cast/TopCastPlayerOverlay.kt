package com.qingke.desk.cast

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import java.util.Locale

@Stable
internal class TopCastPlayerActions(
    val onAttachSurface: (Surface) -> Unit = {},
    val onDetachSurface: (Surface) -> Unit = {},
    val onTogglePlayPause: () -> Unit = {},
    val onSeekTo: (Long) -> Unit = {},
    val onCycleSpeed: () -> Unit = {},
    val onToggleMute: () -> Unit = {},
    val onStopCast: () -> Unit = {},
)

/**
 * 顶屏 / 侧屏原生 DLNA 投屏播放舞台：
 * - 基于 TextureView 渲染，完美适配顶屏弹簧展开/收起动画与弹窗遮罩，不出现 SurfaceView 穿洞；
 * - 轻触显隐极简控制层（3.5s 自动淡出），支持暂停/续播、拖动进度、倍速、独立静音、收起与结束投屏。
 */
@Composable
internal fun TopCastPlayerStage(
    state: TopCastState,
    actions: TopCastPlayerActions,
    onCollapse: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    TopCastPlayerStage(
        state = state,
        onAttachSurface = actions.onAttachSurface,
        onDetachSurface = actions.onDetachSurface,
        onTogglePlayPause = actions.onTogglePlayPause,
        onSeekTo = actions.onSeekTo,
        onCycleSpeed = actions.onCycleSpeed,
        onToggleMute = actions.onToggleMute,
        onStopCast = actions.onStopCast,
        onCollapse = onCollapse,
        modifier = modifier,
    )
}

@Composable
internal fun TopCastPlayerStage(
    state: TopCastState,
    onAttachSurface: (Surface) -> Unit,
    onDetachSurface: (Surface) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleMute: () -> Unit,
    onStopCast: () -> Unit,
    onCollapse: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var controlsNonce by remember { mutableIntStateOf(0) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(controlsVisible, controlsNonce, state.isPlaying, isScrubbing) {
        if (controlsVisible && state.isPlaying && !isScrubbing) {
            delay(3_500L)
            controlsVisible = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                controlsNonce++
                controlsVisible = !controlsVisible
            },
    ) {
        val surfaceHolder = remember { arrayOfNulls<Surface>(1) }
        val matrixCache = remember { Matrix() }
        val lastDims = remember { IntArray(4) } // viewW, viewH, videoW, videoH

        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = true
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            applyVideoFitCenterIfChanged(this@apply, width, height, state.videoWidth, state.videoHeight, matrixCache, lastDims)
                            val s = Surface(st)
                            surfaceHolder[0] = s
                            onAttachSurface(s)
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                            applyVideoFitCenterIfChanged(this@apply, width, height, state.videoWidth, state.videoHeight, matrixCache, lastDims)
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            surfaceHolder[0]?.let { s ->
                                onDetachSurface(s)
                                s.release()
                            }
                            surfaceHolder[0] = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            update = { view ->
                applyVideoFitCenterIfChanged(view, view.width, view.height, state.videoWidth, state.videoHeight, matrixCache, lastDims)
            },
            onRelease = { view ->
                view.surfaceTextureListener = null
                surfaceHolder[0]?.let { s ->
                    onDetachSurface(s)
                    s.release()
                }
                surfaceHolder[0] = null
            },
        )

        if (state.isBuffering && state.error == null) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(28.dp),
                color = Color(0xFF60A5FA),
                strokeWidth = 2.5.dp,
            )
        }

        if (state.error != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC111827))
                    .border(0.8.dp, Color(0xFFF87171).copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = state.error,
                    color = Color(0xFFFCA5A5),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        AnimatedVisibility(
            visible = controlsVisible || !state.isPlaying || state.error != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 顶部栏：标题 + 静音 + 收起 + 结束投屏
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                            ),
                        )
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tv,
                            contentDescription = null,
                            tint = Color(0xFF60A5FA),
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = state.mediaTitle.ifBlank { "TV 投屏播放中" },
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        TopCastCircleAction(
                            icon = if (state.muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (state.muted) "取消静音" else "静音",
                            tint = if (state.muted) Color(0xFFFBBF24) else Color.White,
                            onClick = {
                                controlsNonce++
                                onToggleMute()
                            },
                        )
                        if (onCollapse != null) {
                            TopCastCircleAction(
                                icon = Icons.Default.KeyboardArrowUp,
                                contentDescription = "收起顶屏",
                                tint = Color(0xFF93C5FD),
                                onClick = onCollapse,
                            )
                        }
                        TopCastCircleAction(
                            icon = Icons.Default.Close,
                            contentDescription = "结束投屏",
                            tint = Color(0xFFFCA5A5),
                            onClick = onStopCast,
                        )
                    }
                }

                // 底部紧凑控制条：播放/暂停 + 进度条 + 倍速
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                            ),
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TopCastCircleAction(
                        icon = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (state.isPlaying) "暂停" else "播放",
                        tint = Color.White,
                        onClick = {
                            controlsNonce++
                            onTogglePlayPause()
                        },
                    )

                    val durationMs = state.durationMs
                    val shownFraction = if (isScrubbing) {
                        scrubFraction
                    } else if (durationMs > 0L) {
                        (state.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    val shownPosMs = if (isScrubbing && durationMs > 0L) {
                        (scrubFraction * durationMs).toLong()
                    } else {
                        state.positionMs
                    }

                    Text(
                        text = formatShortTime(shownPosMs),
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 9.5.sp,
                    )

                    if (durationMs > 0L) {
                        Slider(
                            value = shownFraction,
                            onValueChange = { frac ->
                                controlsNonce++
                                isScrubbing = true
                                scrubFraction = frac
                            },
                            onValueChangeFinished = {
                                val target = (scrubFraction * durationMs).toLong()
                                isScrubbing = false
                                onSeekTo(target)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(22.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFF60A5FA),
                                activeTrackColor = Color(0xFF3B82F6),
                                inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                            ),
                        )
                        Text(
                            text = formatShortTime(durationMs),
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 9.5.sp,
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "直播 / 流媒体",
                                color = Color(0xFF93C5FD),
                                fontSize = 9.5.sp,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .clickable(role = Role.Button) {
                                controlsNonce++
                                onCycleSpeed()
                            }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = formatSpeedLabel(state.playbackSpeed),
                            color = Color.White,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TopCastCircleAction(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.48f))
            .border(0.6.dp, Color.White.copy(alpha = 0.18f), CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(14.dp),
        )
    }
}

private fun applyVideoFitCenterIfChanged(
    view: TextureView,
    viewW: Int,
    viewH: Int,
    videoW: Int,
    videoH: Int,
    matrix: Matrix,
    lastDims: IntArray,
) {
    if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return
    if (lastDims[0] == viewW && lastDims[1] == viewH && lastDims[2] == videoW && lastDims[3] == videoH) {
        return
    }
    lastDims[0] = viewW
    lastDims[1] = viewH
    lastDims[2] = videoW
    lastDims[3] = videoH

    val viewRatio = viewW.toFloat() / viewH.toFloat()
    val videoRatio = videoW.toFloat() / videoH.toFloat()
    var scaleX = 1f
    var scaleY = 1f
    if (videoRatio > viewRatio) {
        scaleY = viewRatio / videoRatio
    } else {
        scaleX = videoRatio / viewRatio
    }
    matrix.reset()
    matrix.setScale(scaleX, scaleY, viewW * 0.5f, viewH * 0.5f)
    view.setTransform(matrix)
}

internal fun formatShortTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

internal fun formatSpeedLabel(speed: Float): String {
    val clean = speed.coerceIn(0.5f, 3f)
    return if (kotlin.math.abs(clean - clean.toInt()) < 0.01f) {
        "${clean.toInt()}.0x"
    } else {
        val hundredths = kotlin.math.round(clean * 100f).toInt()
        if (hundredths % 10 == 0) {
            String.format(Locale.US, "%.1fx", clean)
        } else {
            String.format(Locale.US, "%.2fx", clean)
        }
    }
}
