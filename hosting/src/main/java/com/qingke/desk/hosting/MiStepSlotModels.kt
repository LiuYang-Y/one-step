package com.qingke.desk.hosting

import kotlin.math.roundToInt

/**
 * 虚拟屏逻辑视口尺寸与像素密度规格。
 */
data class SlotViewportSpec(
    val logicalWidth: Int,
    val logicalHeight: Int,
    val densityDpi: Int,
) {
    val aspectRatio: Float
        get() = logicalWidth.toFloat() / logicalHeight.coerceAtLeast(1).toFloat()
}

/**
 * MiStep 多任务工作区单个虚拟屏槽位的视口方向类型。
 *
 * 默认规格保证：
 * - [LANDSCAPE] 最小宽度 `>= 600dp`（`1920×1080 @ 280dpi` → `1097×617dp`），触发微信/哔哩哔哩/抖音等应用的平板/大屏横屏布局；
 * - [PORTRAIT] 采用标准旗舰手机竖屏宽度（`1080×1920 @ 420dpi` → `411×731dp`），适配纯竖屏生态；
 * - 运行时可根据主区和竖屏侧窗的真实容器宽高比通过 `updateViewportSpec` 动态微调，实现零黑边、零拉伸满铺。
 */
enum class SlotAspect(
    val defaultWidth: Int,
    val defaultHeight: Int,
    val defaultDensityDpi: Int,
) {
    /** 横屏视窗（默认 `1920×1080 @ 280dpi`，`sw617dp` 大屏横屏规格）。 */
    LANDSCAPE(defaultWidth = 1920, defaultHeight = 1080, defaultDensityDpi = 280),

    /** 独立竖屏副窗（默认 `1080×1920 @ 420dpi`，`411dp` 标准手机竖屏规格）。 */
    PORTRAIT(defaultWidth = 1080, defaultHeight = 1920, defaultDensityDpi = 420),
    ;

    fun defaultSpec(): SlotViewportSpec = SlotViewportSpec(
        logicalWidth = defaultWidth,
        logicalHeight = defaultHeight,
        densityDpi = defaultDensityDpi,
    )
}

/**
 * 单个多任务虚拟屏槽位的对外只读快照。
 */
data class HostedSlotSnapshot(
    val slotId: String,
    val target: HostTarget,
    val aspect: SlotAspect,
    val viewport: SlotViewportSpec = aspect.defaultSpec(),
    val state: HostState,
    val hibernated: Boolean = false,
    val lastActiveAtMs: Long = 0L,
)

/**
 * 根据窗口容器真实像素尺寸与宿主物理屏 DPI 动态计算 1:1 像素对齐的虚拟屏逻辑分辨率与密度。
 */
fun computeAdaptiveViewportSpec(
    viewWidthPx: Int,
    viewHeightPx: Int,
    hostDensityDpi: Int = 420,
): SlotViewportSpec {
    val wPx = viewWidthPx.coerceAtLeast(1)
    val hPx = viewHeightPx.coerceAtLeast(1)
    val maxSide = maxOf(wPx, hPx)
    val minSide = minOf(wPx, hPx)
    val scale = when {
        maxSide > 2560 -> 2560f / maxSide.toFloat()
        minSide < 720 -> 720f / minSide.toFloat()
        else -> 1f
    }
    val rawW = (wPx * scale).roundToInt().coerceIn(720, 2560)
    val rawH = (hPx * scale).roundToInt().coerceIn(720, 2560)
    val evenW = ((rawW + 1) / 2) * 2
    val evenH = ((rawH + 1) / 2) * 2

    val safeHostDpi = hostDensityDpi.coerceIn(160, 640)
    val scaledDpi = (safeHostDpi * (evenW.toFloat() / wPx.toFloat())).roundToInt()
    val maxDpiForMinWidth = ((evenW * 160f) / 360f).roundToInt().coerceAtLeast(160)
    val finalDpi = scaledDpi.coerceAtMost(maxDpiForMinWidth).coerceIn(160, 640)
    return SlotViewportSpec(logicalWidth = evenW, logicalHeight = evenH, densityDpi = finalDpi)
}
