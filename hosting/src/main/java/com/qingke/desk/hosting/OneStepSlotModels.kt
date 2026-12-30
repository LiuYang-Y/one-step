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
    maxLongSidePx: Int = 2560,
): SlotViewportSpec {
    val safeHostDpi = hostDensityDpi.coerceIn(160, 640)
    val safeLockedDpi = lockedDensityDpi.coerceIn(160, 640)
    val safeMaxSide = maxLongSidePx.coerceIn(2560, 3840)
    val ratio = safeLockedDpi.toFloat() / safeHostDpi.toFloat()
    var w = fullWidthPx.coerceAtLeast(1) * ratio
    var h = fullHeightPx.coerceAtLeast(1) * ratio
    val maxSide = maxOf(w, h)
    if (maxSide > safeMaxSide.toFloat()) {
        val down = safeMaxSide.toFloat() / maxSide
        w *= down
        h *= down
    }
    val evenW = ((w.roundToInt().coerceIn(360, safeMaxSide) + 1) / 2) * 2
    val evenH = ((h.roundToInt().coerceIn(360, safeMaxSide) + 1) / 2) * 2
    return SlotViewportSpec(
        logicalWidth = evenW,
        logicalHeight = evenH,
        densityDpi = safeLockedDpi,
    )
}

private val NATIVE_PORTRAIT_MEDIA_PACKAGES = setOf(
    // 抖音系：LivePlayerView 会直接读取 Application / Display #0 的物理像素宽度（如 1264px），
    // 在宽度小于物理屏的虚拟屏（如 948px）中居中绘制导致左右精准裁剪 25%。
    "com.ss.android.ugc.aweme",
    "com.ss.android.ugc.aweme.lite",
    "com.ss.android.ugc.live",
    "com.zhiliaoapp.musically",
    "com.ss.android.ugc.trill",
    // 快手系：同为纯黑底沉浸式短视频/直播流，对齐物理屏宽消除直播播放器左右裁剪。
    "com.smile.gifmaker",
    "com.kuaishou.nebula",
)

private val HOST_DENSITY_SENSITIVE_PACKAGES = setOf(
    // QQ / TIM 会在 BaseApplicationImpl.onConfigurationChanged 中调用
    // GlobalDisplayMetricsManager.checkChangeOfSysDensity()：若虚拟屏 densityDpi 与物理主屏
    // Display #0 不一致（如 421dpi vs 560dpi），一旦触发 resizeVirtualDisplay 就会主动 killProcess 自杀。
    // 将其竖屏虚拟屏对齐至物理主屏 DPI（如 1264x3334 @ 560dpi）即可在不闪退的前提下正常支持方案 2 高度缩放。
    "com.tencent.mobileqq",
    "com.tencent.tim",
    "com.tencent.minihd.qq",
)

fun shouldUseNativePortraitMediaViewport(packageName: String?): Boolean {
    if (packageName.isNullOrBlank()) return false
    return packageName.lowercase(Locale.ROOT) in NATIVE_PORTRAIT_MEDIA_PACKAGES
}

/**
 * 判断该应用在竖屏主槽位下是否应使用「物理主屏宽度与 DPI 对齐 + 零黑边满铺」视口：
 * - 抖音/快手系：避免播放器读取 Display #0 像素宽导致直播画面左右裁剪；
 * - QQ/TIM 系：避免 `densityDpi != hostDensityDpi` 在方案 2 窗口高度缩放时触发 `checkChangeOfSysDensity` 自杀。
 */
fun shouldUseHostAlignedPortraitViewport(packageName: String?): Boolean {
    if (packageName.isNullOrBlank()) return false
    val lower = packageName.lowercase(Locale.ROOT)
    return lower in NATIVE_PORTRAIT_MEDIA_PACKAGES || lower in HOST_DENSITY_SENSITIVE_PACKAGES
}

/**
 * 为抖音/快手等全屏竖屏短视频与直播应用计算「物理主屏宽度对齐 + 零黑边铺满主屏容器」的虚拟屏规格：
 * - 逻辑宽度与物理主屏一致（如 `1264px @ 560dpi`），彻底消除应用读取 `Application / Display #0` 宽度导致的直播左右裁剪；
 * - 逻辑高度严格按当前主屏容器真实宽高比等比换算（如 `948×2500` 容器 → `1264×3334 @ 560dpi`），
 *   确保抖音 100% 占满整个主屏区域、上下零黑边且画面零拉伸；
 * - 仅在极端超高分辨率设备（长边超过 `4096px` 纹理上限）时按比例封顶，保证所有主流 1080p/1.5K/2K 手机稳定运行。
 */
fun computeNativePortraitMediaViewportSpec(
    hostWidthPx: Int,
    hostHeightPx: Int,
    hostDensityDpi: Int,
    viewWidthPx: Int,
    viewHeightPx: Int,
): SlotViewportSpec {
    if (hostWidthPx <= 0 || hostHeightPx <= 0 || hostWidthPx >= hostHeightPx) {
        return computeAdaptiveViewportSpec(viewWidthPx, viewHeightPx, hostDensityDpi)
    }
    val safeHostW = hostWidthPx.coerceAtLeast(360)
    val safeHostDpi = hostDensityDpi.coerceIn(160, 640)
    val safeViewW = viewWidthPx.coerceAtLeast(1)
    val safeViewH = viewHeightPx.coerceAtLeast(1)

    val desiredH = (safeHostW.toFloat() * (safeViewH.toFloat() / safeViewW.toFloat())).roundToInt()
    val targetH = desiredH.coerceAtLeast(safeHostW + 4)

    val maxSupportedSide = 4096
    val maxSide = maxOf(safeHostW, targetH)
    val scale = if (maxSide > maxSupportedSide) maxSupportedSide.toFloat() / maxSide.toFloat() else 1f
    val rawW = (safeHostW * scale).roundToInt().coerceIn(360, maxSupportedSide)
    val rawH = (targetH * scale).roundToInt().coerceIn(360, maxSupportedSide)
    val evenW = ((rawW + 1) / 2) * 2
    val evenH = ((rawH + 1) / 2) * 2
    val scaledDpi = (safeHostDpi * (evenW.toFloat() / safeHostW.toFloat())).roundToInt()
    val maxDpiForMinWidth = ((evenW * 160f) / 360f).roundToInt().coerceAtLeast(160)
    val finalDpi = scaledDpi.coerceAtMost(maxDpiForMinWidth).coerceIn(160, 640)
    return SlotViewportSpec(
        logicalWidth = evenW,
        logicalHeight = evenH,
        densityDpi = finalDpi,
    )
}

/**
 * 为「方案 2：虚拟屏高度缩放 (adjustResize)」计算键盘弹出期间的临时逻辑视口规格：
 * - 严格保持 [baseSpec] 的 `logicalWidth` 与 `densityDpi` 不变，避免触发 `CONFIG_DENSITY` / 宽度分级重建；
 * - 按键盘扣减后的真实容器宽高比等比缩放 `logicalHeight`；
 * - 若原视口为竖屏（`logicalWidth < logicalHeight`），将缩放后高度下限钳制在 `logicalWidth + 4`，
 *   彻底杜绝在顶屏展开等较矮窗口里弹出大键盘时误把竖屏应用翻转为横屏（触发 `ORIENTATION` 重建或黑屏）。
 */
fun computeImeResizedViewportSpec(
    baseSpec: SlotViewportSpec,
    shrunkViewWidthPx: Int,
    shrunkViewHeightPx: Int,
): SlotViewportSpec {
    if (baseSpec.logicalWidth <= 0 || baseSpec.logicalHeight <= 0 ||
        shrunkViewWidthPx <= 0 || shrunkViewHeightPx <= 0
    ) {
        return baseSpec
    }
    val rawH = (baseSpec.logicalWidth.toFloat() * (shrunkViewHeightPx.toFloat() / shrunkViewWidthPx.toFloat())).roundToInt()
    val minH = if (baseSpec.logicalWidth < baseSpec.logicalHeight) {
        (baseSpec.logicalWidth + 4).coerceAtMost(baseSpec.logicalHeight)
    } else {
        360.coerceAtMost(baseSpec.logicalHeight)
    }
    val clampedH = rawH.coerceIn(minH, baseSpec.logicalHeight)
    val evenH = ((clampedH + 1) / 2) * 2
    val finalH = evenH.coerceIn(minH, baseSpec.logicalHeight)
    return baseSpec.copy(logicalHeight = finalH)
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

fun shouldSkipImeDisplayResize(
    packageName: String?,
    isGame: Boolean,
): Boolean {
    if (isGame) return true
    if (packageName.isNullOrBlank()) return false
    // QQ / TIM 聊天页（NTQQ AIO）在收到窗口高度变化的 onConfigurationChanged 后，
    // 会在约 22ms 内主动调用 InsetsController.hide(ime()) 强制收起软键盘；
    // 因此方案 2 下对其跳过 resizeVirtualDisplay，自动走底部锚定抬升（物理屏全宽键盘稳稳弹出不收起）。
    return packageName.lowercase(Locale.ROOT) in HOST_DENSITY_SENSITIVE_PACKAGES
}

/** 托管服务异常事件（例如 Shizuku / Stellar 被系统内存清理器杀后台导致所有虚拟屏集体消失）。 */
data class HostAnomalyEvent(
    val title: String,
    val detail: String,
    val affectedDisplayCount: Int,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * 判断是否应发出「托管服务被系统清理后台」异常预警：
 * - `30_000ms` 内仅告警一次防止刷屏；
 * - 触发条件：远端 `host-shell` 意外断连且当前存在活跃虚拟屏，或 1500ms 窗口内有 ≥2 个活跃虚拟屏集体非主动消失。
 */
internal fun shouldEmitHostShellDropAnomaly(
    nowUptimeMs: Long,
    lastAlertUptimeMs: Long,
    recentUnexpectedDropCount: Int,
    shellUnexpectedlyDisconnected: Boolean,
    activeLiveDisplayCount: Int,
    cooldownMs: Long = 30_000L,
): Boolean {
    if (lastAlertUptimeMs > 0L && (nowUptimeMs - lastAlertUptimeMs) in 0L until cooldownMs) {
        return false
    }
    if (shellUnexpectedlyDisconnected && activeLiveDisplayCount >= 1) {
        return true
    }
    return recentUnexpectedDropCount >= 2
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

/**
 * 为多窗分屏舞台中的单个窗格计算安全且零拉伸的逻辑视口规格：
 * - 命中 QQ/TIM 或抖音/快手等密度敏感应用时，严格保持物理主屏 DPI 对齐，仅按真实容器比例换算逻辑宽高，
 *   防止拖动调比例时触发 `checkChangeOfSysDensity()` 自杀闪退或直播画面左右裁剪；
 * - 若该槽位已建屏并锁定了 [lockedDensityDpi]（>0），则在调比例时锁定 DPI 不变，仅调整逻辑宽高，
 *   消除 `CONFIG_DENSITY` Activity 重建；
 * - 若为新槽位冷启动（`lockedDensityDpi <= 0`），按真实容器像素与 `>= 360dp` 最小宽度保底一步建屏到位。
 */
fun computeSplitPaneViewportSpec(
    packageName: String?,
    paneWidthPx: Int,
    paneHeightPx: Int,
    hostWidthPx: Int,
    hostHeightPx: Int,
    hostDensityDpi: Int,
    lockedDensityDpi: Int = 0,
    preferLandscape: Boolean = paneWidthPx >= paneHeightPx,
): SlotViewportSpec {
    val safeW = paneWidthPx.coerceAtLeast(1)
    val safeH = paneHeightPx.coerceAtLeast(1)
    val safeHostDpi = hostDensityDpi.coerceIn(160, 640)
    val paneAspect = safeW.toFloat() / safeH.toFloat()

    if (shouldUseHostAlignedPortraitViewport(packageName)) {
        val shortHost = minOf(hostWidthPx.coerceAtLeast(360), hostHeightPx.coerceAtLeast(360))
        if (preferLandscape && paneAspect >= 1f) {
            val evenH = ((shortHost.coerceIn(360, 1440) + 1) / 2) * 2
            val rawW = (evenH * paneAspect).roundToInt().coerceIn(evenH + 4, 3200)
            val evenW = ((rawW + 1) / 2) * 2
            return SlotViewportSpec(evenW, evenH, safeHostDpi)
        }
        return computeNativePortraitMediaViewportSpec(
            hostWidthPx = shortHost,
            hostHeightPx = maxOf(hostWidthPx, hostHeightPx).coerceAtLeast(shortHost + 4),
            hostDensityDpi = safeHostDpi,
            viewWidthPx = safeW,
            viewHeightPx = safeH,
        )
    }

    if (lockedDensityDpi > 0) {
        val safeLockedDpi = lockedDensityDpi.coerceIn(160, 640)
        // 保持逻辑宽度不低于 360dp，避免窄窗触发应用排版崩溃，同时保持精确宽高比零拉伸
        val minLogicalW = ((360f * safeLockedDpi) / 160f).roundToInt().coerceIn(360, 1440)
        val ratioFromDpi = safeLockedDpi.toFloat() / safeHostDpi.toFloat()
        var targetW = (safeW * ratioFromDpi).coerceAtLeast(minLogicalW.toFloat())
        var targetH = targetW / paneAspect
        val maxSide = maxOf(targetW, targetH)
        if (maxSide > 2560f) {
            val down = 2560f / maxSide
            targetW *= down
            targetH *= down
        }
        val evenW = ((targetW.roundToInt().coerceIn(360, 2560) + 1) / 2) * 2
        val evenH = ((targetH.roundToInt().coerceIn(360, 2560) + 1) / 2) * 2
        return SlotViewportSpec(evenW, evenH, safeLockedDpi)
    }

    return computeAdaptiveViewportSpec(
        viewWidthPx = safeW,
        viewHeightPx = safeH,
        hostDensityDpi = safeHostDpi,
    )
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
