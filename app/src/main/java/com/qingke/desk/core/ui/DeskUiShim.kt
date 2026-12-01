package com.qingke.desk.core.ui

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 独立工程内的轻量半透明磨砂玻璃容器与动效工具。
 */
@Composable
fun DeskLiquidGlassBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    shape: Shape = RoundedCornerShape(cornerRadius),
    showBorder: Boolean = true,
    tintColor: Color = Color(0xFF0C1424),
    tintAlpha: Float = 0.78f,
    content: @Composable BoxScope.() -> Unit,
) {
    val borderMod = if (showBorder) {
        Modifier.border(0.8.dp, Color.White.copy(alpha = 0.16f), shape)
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(tintColor.copy(alpha = tintAlpha))
            .then(borderMod),
        content = content,
    )
}

object DeskMotion {
    fun expandFadeEnter(): EnterTransition =
        fadeIn(tween(180)) + expandVertically(tween(200))

    fun collapseFadeExit(): ExitTransition =
        fadeOut(tween(150)) + shrinkVertically(tween(180))
}
