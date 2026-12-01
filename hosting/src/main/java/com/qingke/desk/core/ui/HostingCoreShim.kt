package com.qingke.desk.core.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 独立导出工程的轻量尺寸常量（供 `:hosting` 与主工作区复用）。
 */
object DeskDimens {
    val statusChipHeight: Dp = 32.dp
    val statusChipText = 12.sp
}

object AdaptiveDimens {
    fun noticeMaxWidth(availableWidthDp: Float): Dp =
        (availableWidthDp * 0.82f).coerceIn(280f, 520f).dp
}
