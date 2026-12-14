package com.qingke.desk.hosting

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 * OneStep 多任务工作区单个虚拟屏槽位的视口方向类型。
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
    val requestedOrientation: SlotOrientationRequest = SlotOrientationRequest.UNSPECIFIED,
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
        minSide < 360 -> minOf(360f / minSide.toFloat(), 2560f / maxSide.toFloat())
        else -> 1f
    }
    val rawW = (wPx * scale).roundToInt().coerceIn(360, 2560)
    val rawH = (hPx * scale).roundToInt().coerceIn(360, 2560)
    val evenW = ((rawW + 1) / 2) * 2
    val evenH = ((rawH + 1) / 2) * 2

    val safeHostDpi = hostDensityDpi.coerceIn(160, 640)
    val scaledDpi = (safeHostDpi * (evenW.toFloat() / wPx.toFloat())).roundToInt()
    val maxDpiForMinWidth = ((evenW * 160f) / 360f).roundToInt().coerceAtLeast(160)
    val finalDpi = scaledDpi.coerceAtMost(maxDpiForMinWidth).coerceIn(160, 640)
    return SlotViewportSpec(logicalWidth = evenW, logicalHeight = evenH, densityDpi = finalDpi)
}

/**
 * 基于竖屏主屏规格构造同短边、同 DPI 的横屏播放规格（默认 16:9），
 * 保证主屏 <-> 顶部 16:9 播放区切换时 `densityDpi`、`smallestScreenWidthDp` 与 `screenLayout` 零变化，
 * 杜绝抖音/B站等应用因配置跨级触发 Activity 重建与内容刷新。
 */
fun computeMatchedLandscapeMediaSpec(
    portraitSpec: SlotViewportSpec,
    aspectRatio: Float = 16f / 9f,
): SlotViewportSpec {
    val shortSide = minOf(portraitSpec.logicalWidth, portraitSpec.logicalHeight).coerceIn(360, 1440)
    val evenH = ((shortSide + 1) / 2) * 2
    val rawW = (evenH * aspectRatio).roundToInt().coerceIn(640, 2560)
    val evenW = ((rawW + 1) / 2) * 2
    return SlotViewportSpec(
        logicalWidth = evenW,
        logicalHeight = evenH,
        densityDpi = portraitSpec.densityDpi,
    )
}

/**
 * 为「全屏模式」计算与原生整屏同比例、同视觉 dp 字号且保持 [lockedDensityDpi] 不变的逻辑分辨率，
 * 实现零黑边满屏显示且不触发 `CONFIG_DENSITY` Activity 重建。
 */
fun computeFullscreenMatchedViewportSpec(
    fullWidthPx: Int,
    fullHeightPx: Int,
    hostDensityDpi: Int,
    lockedDensityDpi: Int,
): SlotViewportSpec {
    val safeHostDpi = hostDensityDpi.coerceIn(160, 640)
    val safeLockedDpi = lockedDensityDpi.coerceIn(160, 640)
    val ratio = safeLockedDpi.toFloat() / safeHostDpi.toFloat()
    var w = fullWidthPx.coerceAtLeast(1) * ratio
    var h = fullHeightPx.coerceAtLeast(1) * ratio
    val maxSide = maxOf(w, h)
    if (maxSide > 2560f) {
        val down = 2560f / maxSide
        w *= down
        h *= down
    }
    val evenW = ((w.roundToInt().coerceIn(360, 2560) + 1) / 2) * 2
    val evenH = ((h.roundToInt().coerceIn(360, 2560) + 1) / 2) * 2
    return SlotViewportSpec(
        logicalWidth = evenW,
        logicalHeight = evenH,
        densityDpi = safeLockedDpi,
    )
}

private data class GamePackageCacheEntry(
    val lastUpdateTime: Long,
    val isGame: Boolean,
)

private const val GAME_PACKAGE_CACHE_LIMIT = 256
private val gamePackageCacheLock = Any()
private val gamePackageCache = object : LinkedHashMap<String, GamePackageCacheEntry>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GamePackageCacheEntry>?): Boolean =
        size > GAME_PACKAGE_CACHE_LIMIT
}

private val EXACT_GAME_ENGINE_LIBS = setOf(
    "libunity.so",
    "libil2cpp.so",
    "libue4.so",
    "libunreal.so",
)

fun hasGameEngineNativeLib(libNames: Collection<String>): Boolean {
    return libNames.any { rawName ->
        val name = rawName.lowercase(Locale.ROOT)
        name in EXACT_GAME_ENGINE_LIBS ||
            name.startsWith("libcocos") ||
            name.startsWith("libgodot")
    }
}

suspend fun isGamePackageAsync(context: Context, packageName: String): Boolean =
    withContext(Dispatchers.IO) { isGamePackage(context, packageName) }

@Suppress("DEPRECATION")
fun isGamePackage(context: Context, packageName: String): Boolean {
    if (packageName.isBlank()) return false
    val pm = context.packageManager
    val pkgInfo = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            pm.getPackageInfo(packageName, 0)
        }
    }.getOrNull() ?: return false

    val lastUpdated = pkgInfo.lastUpdateTime
    synchronized(gamePackageCacheLock) {
        val cached = gamePackageCache[packageName]
        if (cached != null && cached.lastUpdateTime == lastUpdated) {
            return cached.isGame
        }
    }

    val info = pkgInfo.applicationInfo ?: return false
    val detected = runCatching {
        val byCategory = info.category == ApplicationInfo.CATEGORY_GAME
        val byLegacyFlag = (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        if (byCategory || byLegacyFlag) {
            true
        } else {
            val nativeDir = info.nativeLibraryDir?.let(::File)
            val libs = nativeDir?.takeIf { it.isDirectory }?.list()?.toList().orEmpty()
            hasGameEngineNativeLib(libs)
        }
    }.getOrDefault(false)
    synchronized(gamePackageCacheLock) {
        gamePackageCache[packageName] = GamePackageCacheEntry(lastUpdated, detected)
    }
    return detected
}

fun shouldResizeViewportForFullscreen(
    currentSpec: SlotViewportSpec,
    fullscreenSpec: SlotViewportSpec,
    isGame: Boolean,
): Boolean {
    if (isGame) return false
    if (currentSpec.logicalWidth <= 0 ||
        currentSpec.logicalHeight <= 0 ||
        fullscreenSpec.logicalWidth <= 0 ||
        fullscreenSpec.logicalHeight <= 0
    ) {
        return false
    }
    val diff = abs(currentSpec.aspectRatio - fullscreenSpec.aspectRatio) / fullscreenSpec.aspectRatio
    return diff > 0.04f
}

fun shouldRebindSurfaceOnResize(
    oldWidth: Int,
    oldHeight: Int,
    newWidth: Int,
    newHeight: Int,
): Boolean {
    if (oldWidth <= 0 || oldHeight <= 0 || newWidth <= 0 || newHeight <= 0) return false
    // 仅在横竖屏方向真正翻转时才解绑重绑 Surface；同方向尺寸变化（如顶部播放区展开/收起导致高度变化）
    // 直接调用 VirtualDisplay.resize，避免 Android 15 / ColorOS 15 下 surface=null 瞬断 OFF->ON 竞态把虚拟屏根图层卡在 hidden 黑屏。
    return (oldWidth < oldHeight) != (newWidth < newHeight)
}
