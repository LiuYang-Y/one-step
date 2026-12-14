package com.qingke.desk.core.ui

import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 独立工程内的轻量半透明磨砂玻璃容器与动效工具。
 */
@Composable
fun DeskLiquidGlassBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    shape: Shape? = null,
    showBorder: Boolean = true,
    tintColor: Color = Color(0xFF0C1424),
    tintAlpha: Float = 0.78f,
    content: @Composable BoxScope.() -> Unit,
) {
    val resolvedShape = shape ?: remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val safeAlpha = tintAlpha.coerceIn(0f, 1f)
    val borderMod = if (showBorder) {
        Modifier.border(0.8.dp, Color.White.copy(alpha = 0.16f), resolvedShape)
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .clip(resolvedShape)
            .background(tintColor.copy(alpha = safeAlpha))
            .then(borderMod),
        content = content,
    )
}

/**
 * 读取系统「移除动画 / 动画时长缩放为 0」偏好，便于动效与过场遵循系统无障碍设置。
 */
@Composable
fun rememberReduceMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
            scale <= 0f
        }.getOrDefault(false)
    }
}

object DeskMotion {
    private val ExpandFadeEnter: EnterTransition =
        fadeIn(tween(180)) + expandVertically(tween(200))

    private val CollapseFadeExit: ExitTransition =
        fadeOut(tween(150)) + shrinkVertically(tween(180))

    fun expandFadeEnter(): EnterTransition = ExpandFadeEnter

    fun collapseFadeExit(): ExitTransition = CollapseFadeExit
}
