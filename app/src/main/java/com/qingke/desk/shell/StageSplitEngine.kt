package com.qingke.desk.shell

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Immutable
import java.lang.reflect.Field
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.SlotOrientationRequest
import com.qingke.desk.hosting.isGamePackage
import com.qingke.desk.hosting.shouldUseHostAlignedPortraitViewport
import java.util.Locale
import kotlin.math.abs

/**
 * 主舞台多窗布局拓扑模式：
 * - [SINGLE]：传统单主窗模式（100% 保留原有体验）；
 * - [SPLIT_VERTICAL_2]：上下双窗（主屏内放入 2 个应用自由调节上下比例）；
 * - [SPLIT_1H_2V]：黄金三窗（上 1 横屏 + 下 2 竖屏左右并排，各自无级调比例）；
 * - [SPLIT_2H_2V]：T 型四窗组合（上 2 横屏上下调比例 + 下 2 竖屏左右调比例）。
 */
enum class MultiStageMode(
    val storageValue: String,
    val displayName: String,
    val shortBadge: String,
    val paneCount: Int,
) {
    SINGLE("single", "单主窗", "单窗", 1),
    SPLIT_VERTICAL_2("split_v2", "上下双窗", "2 窗", 2),
    SPLIT_1H_2V("split_1h_2v", "一横两竖", "3 窗", 3),
    SPLIT_2H_2V("split_2h_2v", "两横两竖", "4 窗", 4),
    ;

    val isMultiPane: Boolean get() = this != SINGLE

    fun paneRoles(): List<StagePaneRole> = when (this) {
        SINGLE -> listOf(StagePaneRole.PRIMARY)
        SPLIT_VERTICAL_2 -> listOf(StagePaneRole.TOP_1, StagePaneRole.BOTTOM_1)
        SPLIT_1H_2V -> listOf(StagePaneRole.TOP_1, StagePaneRole.BOTTOM_LEFT, StagePaneRole.BOTTOM_RIGHT)
        SPLIT_2H_2V -> listOf(
            StagePaneRole.TOP_1,
            StagePaneRole.TOP_2,
            StagePaneRole.BOTTOM_LEFT,
            StagePaneRole.BOTTOM_RIGHT,
        )
    }

    companion object {
        fun fromStorage(raw: String?): MultiStageMode =
            entries.firstOrNull { it.storageValue == raw } ?: SINGLE
    }
}

/**
 * 多窗主舞台中单个格子的语义角色与期望方向。
 */
enum class StagePaneRole(
    val index: Int,
    val title: String,
    val defaultAspect: SlotAspect,
) {
    PRIMARY(0, "主窗", SlotAspect.PORTRAIT),
    TOP_1(0, "上横 1", SlotAspect.LANDSCAPE),
    TOP_2(1, "上横 2", SlotAspect.LANDSCAPE),
    BOTTOM_1(1, "下主窗", SlotAspect.PORTRAIT),
    BOTTOM_LEFT(2, "下左竖", SlotAspect.PORTRAIT),
    BOTTOM_RIGHT(3, "下右竖", SlotAspect.PORTRAIT),
    ;

    fun preferredAspectFor(mode: MultiStageMode, isPortraitHost: Boolean): SlotAspect = when (mode) {
        MultiStageMode.SINGLE -> if (isPortraitHost) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        MultiStageMode.SPLIT_VERTICAL_2 -> when (this) {
            TOP_1 -> SlotAspect.LANDSCAPE
            else -> SlotAspect.PORTRAIT
        }
        MultiStageMode.SPLIT_1H_2V, MultiStageMode.SPLIT_2H_2V -> when (this) {
            TOP_1, TOP_2 -> SlotAspect.LANDSCAPE
            else -> SlotAspect.PORTRAIT
        }
    }
}

/**
 * 分割手柄标识：
 * - [TOP_VS_BOTTOM]：上下大区分界线（2 窗为上/下分界，3/4 窗为上横区/下竖区分界）；
 * - [TOP_INNER]：两横两竖模式下「上横 1 / 上横 2」之间的水平分界线；
 * - [BOTTOM_INNER]：三/四窗模式下「下左竖 / 下右竖」之间的垂直分界线。
 */
enum class SplitDividerId {
    TOP_VS_BOTTOM,
    TOP_INNER,
    BOTTOM_INNER,
}

/**
 * 主舞台实时可调比例状态（非固定档位，可在应用动态限度内连续无级调节）。
 */
@Immutable
data class StageSplitRatios(
    /** 上区占总高度比例（2 窗默认 0.36，3 窗默认 0.30，4 窗默认 0.46）。 */
    val topSectionRatio: Float = 0.38f,
    /** 4 窗模式下，上横 1 占上区总高度比例（默认 0.52）。 */
    val topInnerRatio: Float = 0.52f,
    /** 3/4 窗模式下，下左竖屏占总宽度比例（默认 0.50）。 */
    val bottomLeftRatio: Float = 0.50f,
) {
    companion object {
        fun defaultFor(mode: MultiStageMode): StageSplitRatios = when (mode) {
            MultiStageMode.SINGLE -> StageSplitRatios()
            MultiStageMode.SPLIT_VERTICAL_2 -> StageSplitRatios(topSectionRatio = 0.36f)
            MultiStageMode.SPLIT_1H_2V -> StageSplitRatios(topSectionRatio = 0.30f, bottomLeftRatio = 0.50f)
            MultiStageMode.SPLIT_2H_2V -> StageSplitRatios(
                topSectionRatio = 0.46f,
                topInnerRatio = 0.52f,
                bottomLeftRatio = 0.50f,
            )
        }
    }
}

/**
 * 探测到的单个应用窗口调节限度（结合 Manifest WindowLayout、屏幕方向、游戏特征与可读底线）。
 */
@Immutable
data class AppWindowLimitSpec(
    val minWidthDp: Float,
    val minHeightDp: Float,
    val maxWidthDp: Float = Float.POSITIVE_INFINITY,
    val maxHeightDp: Float = Float.POSITIVE_INFINITY,
    val minAspectRatio: Float? = null,
    val maxAspectRatio: Float? = null,
    val prefersLandscape: Boolean = false,
    val prefersPortrait: Boolean = false,
    val avoidOrientationFlip: Boolean = false,
    val sourceTag: String = "adaptive",
)

/**
 * 某条分割线在当前容器与相邻应用约束下的实时合法拖动范围与软吸附点。
 */
@Immutable
data class DividerDragRange(
    val minRatio: Float,
    val maxRatio: Float,
    val softSnapRatios: List<Float> = emptyList(),
    val orientationFlipRatio: Float? = null,
) {
    fun clamp(value: Float): Float {
        if (!value.isFinite()) return ((minRatio + maxRatio) * 0.5f)
        val lo = minOf(minRatio, maxRatio)
        val hi = maxOf(minRatio, maxRatio)
        return value.coerceIn(lo, hi)
    }
}

/**
 * 计算出的单格布局几何（单位 dp）。
 */
@Immutable
data class StagePaneBoxDp(
    val role: StagePaneRole,
    val leftDp: Float,
    val topDp: Float,
    val widthDp: Float,
    val heightDp: Float,
)

/**
 * 可保存、可一键按组合打开的多窗预设模型。
 */
@Immutable
data class WorkspaceComboPreset(
    val id: String,
    val name: String,
    val mode: MultiStageMode,
    /** 按 [MultiStageMode.paneRoles] 顺序保存的应用 key（`packageName` 或 `packageName@userId`，空串表示空槽）。 */
    val appKeys: List<String>,
    val ratios: StageSplitRatios = StageSplitRatios.defaultFor(mode),
) {
    fun serialize(): String {
        val safeId = id.replace("|", "_").replace("\n", "")
        val safeName = name.replace("|", " ").replace("\n", " ").trim().ifEmpty { mode.displayName }
        val appsJoined = appKeys.joinToString(",") { it.replace(",", "").replace("|", "").trim() }
        return listOf(
            safeId,
            safeName,
            mode.storageValue,
            appsJoined,
            "%.4f".format(Locale.ROOT, ratios.topSectionRatio),
            "%.4f".format(Locale.ROOT, ratios.topInnerRatio),
            "%.4f".format(Locale.ROOT, ratios.bottomLeftRatio),
        ).joinToString("|")
    }

    companion object {
        fun deserialize(raw: String): WorkspaceComboPreset? {
            val parts = raw.split("|")
            if (parts.size < 4) return null
            val id = parts[0].trim().ifEmpty { return null }
            val name = parts[1].trim().ifEmpty { return null }
            val mode = MultiStageMode.fromStorage(parts[2].trim())
            if (!mode.isMultiPane) return null
            val keys = parts[3].split(",").map { it.trim() }
            val defaults = StageSplitRatios.defaultFor(mode)
            val topR = parts.getOrNull(4)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: defaults.topSectionRatio
            val topInnerR = parts.getOrNull(5)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: defaults.topInnerRatio
            val bottomLeftR = parts.getOrNull(6)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: defaults.bottomLeftRatio
            val padded = List(mode.paneCount) { idx -> keys.getOrNull(idx).orEmpty() }
            return WorkspaceComboPreset(
                id = id,
                name = name,
                mode = mode,
                appKeys = padded,
                ratios = StageSplitRatios(
                    topSectionRatio = topR.coerceIn(0.14f, 0.86f),
                    topInnerRatio = topInnerR.coerceIn(0.16f, 0.84f),
                    bottomLeftRatio = bottomLeftR.coerceIn(0.18f, 0.82f),
                ),
            )
        }
    }
}

private val activityMinAspectField: Field? by lazy {
    runCatching { ActivityInfo::class.java.getField("minAspectRatio") }.getOrNull()
}
private val activityMaxAspectField: Field? by lazy {
    runCatching { ActivityInfo::class.java.getField("maxAspectRatio") }.getOrNull()
}

/**
 * 检测应用真实窗口调节限度（L1 Manifest WindowLayout + 运行时方向 + 游戏/敏感包 + L2 物理可读安全包络）。
 */
internal fun resolveAppWindowLimitSpec(
    context: Context,
    app: InstalledLauncherApp?,
    runtimeOrientation: SlotOrientationRequest = SlotOrientationRequest.UNSPECIFIED,
    role: StagePaneRole = StagePaneRole.PRIMARY,
): AppWindowLimitSpec {
    if (app == null) {
        return computeAppWindowLimitSpec(
            manifestMinWidthDp = 0f,
            manifestMinHeightDp = 0f,
            manifestMinAspect = null,
            manifestMaxAspect = null,
            manifestOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            runtimeOrientation = runtimeOrientation,
            isGame = false,
            isDensitySensitive = false,
            role = role,
        )
    }

    val pm = context.packageManager
    val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    val activityInfo = runCatching {
        val cn = ComponentName(app.packageName, app.activityName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getActivityInfo(cn, PackageManager.ComponentInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getActivityInfo(cn, 0)
        }
    }.getOrNull()

    var manifestMinW = 0f
    var manifestMinH = 0f
    var manifestMinAspect: Float? = null
    var manifestMaxAspect: Float? = null
    val manifestOrient = activityInfo?.screenOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    if (activityInfo != null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            activityInfo.windowLayout?.let { wl ->
                if (wl.minWidth > 0) manifestMinW = wl.minWidth / density
                if (wl.minHeight > 0) manifestMinH = wl.minHeight / density
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val minA = runCatching { activityMinAspectField?.getFloat(activityInfo) ?: 0f }.getOrDefault(0f)
            if (minA > 0.2f && minA.isFinite()) manifestMinAspect = minA
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val maxA = runCatching { activityMaxAspectField?.getFloat(activityInfo) ?: 0f }.getOrDefault(0f)
            if (maxA > 0.2f && maxA.isFinite()) manifestMaxAspect = maxA
        }
    }

    val isGame = isGamePackage(context, app.packageName)
    val isDensitySensitive = shouldUseHostAlignedPortraitViewport(app.packageName)

    return computeAppWindowLimitSpec(
        manifestMinWidthDp = manifestMinW,
        manifestMinHeightDp = manifestMinH,
        manifestMinAspect = manifestMinAspect,
        manifestMaxAspect = manifestMaxAspect,
        manifestOrientation = manifestOrient,
        runtimeOrientation = runtimeOrientation,
        isGame = isGame,
        isDensitySensitive = isDensitySensitive,
        role = role,
    )
}

/**
 * 纯函数版本的应用窗口限度解算器（便于全量单元测试）：
 * 既尊重应用 Manifest / 运行时声明，又确保 Virtual Display 微缩模式下不锁死用户手拖自由度。
 */
internal fun computeAppWindowLimitSpec(
    manifestMinWidthDp: Float,
    manifestMinHeightDp: Float,
    manifestMinAspect: Float?,
    manifestMaxAspect: Float?,
    manifestOrientation: Int,
    runtimeOrientation: SlotOrientationRequest,
    isGame: Boolean,
    isDensitySensitive: Boolean,
    role: StagePaneRole,
): AppWindowLimitSpec {
    val manifestLandscape = manifestOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
        manifestOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
        manifestOrientation == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE ||
        manifestOrientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
    val manifestPortrait = manifestOrientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT ||
        manifestOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT ||
        manifestOrientation == ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT ||
        manifestOrientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT

    val prefersLandscape = runtimeOrientation == SlotOrientationRequest.LANDSCAPE ||
        manifestLandscape ||
        (isGame && role != StagePaneRole.BOTTOM_LEFT && role != StagePaneRole.BOTTOM_RIGHT)
    val prefersPortrait = !prefersLandscape && (
        runtimeOrientation == SlotOrientationRequest.PORTRAIT ||
            manifestPortrait ||
            role == StagePaneRole.BOTTOM_LEFT ||
            role == StagePaneRole.BOTTOM_RIGHT ||
            role == StagePaneRole.BOTTOM_1
        )

    // Virtual Display 可通过缩放承接比原生屏更小的物理格，因此将 Manifest 声明的超大最小尺寸做安全折算，
    // 既体现应用自身声明差异，又避免动辄 360dp 的声明直接锁死手机双竖屏左右调节。
    val scaledManifestMinW = if (manifestMinWidthDp > 0f) (manifestMinWidthDp * 0.45f).coerceIn(104f, 190f) else 0f
    val scaledManifestMinH = if (manifestMinHeightDp > 0f) (manifestMinHeightDp * 0.45f).coerceIn(104f, 210f) else 0f

    val baseMinW = when {
        isDensitySensitive -> 124f
        isGame -> 150f
        prefersLandscape -> 140f
        else -> 112f
    }
    val baseMinH = when {
        isGame -> 136f
        prefersLandscape -> 108f
        isDensitySensitive -> 150f
        else -> 132f
    }

    val minW = maxOf(baseMinW, scaledManifestMinW)
    val minH = maxOf(baseMinH, scaledManifestMinH)
    val tag = when {
        manifestMinWidthDp > 0f || manifestMinHeightDp > 0f -> "manifest+adaptive"
        isGame -> "game"
        isDensitySensitive -> "density-guard"
        runtimeOrientation != SlotOrientationRequest.UNSPECIFIED -> "runtime-orientation"
        else -> "adaptive"
    }

    return AppWindowLimitSpec(
        minWidthDp = minW,
        minHeightDp = minH,
        minAspectRatio = manifestMinAspect,
        maxAspectRatio = manifestMaxAspect,
        prefersLandscape = prefersLandscape,
        prefersPortrait = prefersPortrait,
        avoidOrientationFlip = isGame || isDensitySensitive || prefersLandscape,
        sourceTag = tag,
    )
}

/**
 * 计算任意一条分割线在当前屏幕容器和相邻应用限度下的真实连续可拖动区间 [minRatio, maxRatio]：
 * 不锁定固定档位，只要在上下/左右两个相邻应用的限度交集内均可逐像素自由调节。
 */
internal fun computeDividerDragRange(
    dividerId: SplitDividerId,
    mode: MultiStageMode,
    stageWidthDp: Float,
    stageHeightDp: Float,
    currentRatios: StageSplitRatios,
    paneLimits: Map<StagePaneRole, AppWindowLimitSpec>,
    dividerThicknessDp: Float = 8f,
): DividerDragRange {
    val safeW = stageWidthDp.coerceAtLeast(220f)
    val safeH = stageHeightDp.coerceAtLeast(260f)

    return when (dividerId) {
        SplitDividerId.TOP_VS_BOTTOM -> {
            val usableH = (safeH - dividerThicknessDp).coerceAtLeast(180f)
            val topMinH = when (mode) {
                MultiStageMode.SPLIT_2H_2V -> {
                    val t1 = paneLimits[StagePaneRole.TOP_1]?.minHeightDp ?: 108f
                    val t2 = paneLimits[StagePaneRole.TOP_2]?.minHeightDp ?: 108f
                    t1 + t2 + dividerThicknessDp
                }
                else -> paneLimits[StagePaneRole.TOP_1]?.minHeightDp ?: 108f
            }
            val bottomMinH = when (mode) {
                MultiStageMode.SPLIT_VERTICAL_2 -> paneLimits[StagePaneRole.BOTTOM_1]?.minHeightDp ?: 132f
                MultiStageMode.SPLIT_1H_2V, MultiStageMode.SPLIT_2H_2V -> maxOf(
                    paneLimits[StagePaneRole.BOTTOM_LEFT]?.minHeightDp ?: 140f,
                    paneLimits[StagePaneRole.BOTTOM_RIGHT]?.minHeightDp ?: 140f,
                )
                MultiStageMode.SINGLE -> 140f
            }
            val rawMin = (topMinH / usableH).coerceIn(0.14f, 0.72f)
            val rawMax = (1f - bottomMinH / usableH).coerceIn(0.28f, 0.86f)
            val (minR, maxR) = normalizeRatioBounds(rawMin, rawMax)

            val snaps = buildList {
                // 为横屏视频提供 16:9 软吸附参考点（不限制手拖，仅靠近时轻微吸附）
                val video16By9 = (safeW * 9f / 16f) / usableH
                if (mode == MultiStageMode.SPLIT_2H_2V) {
                    val double16By9 = (video16By9 * 2f).coerceIn(minR, maxR)
                    if (double16By9 in (minR + 0.03f)..(maxR - 0.03f)) add(double16By9)
                } else if (video16By9 in (minR + 0.03f)..(maxR - 0.03f)) {
                    add(video16By9)
                }
                if (0.50f in (minR + 0.03f)..(maxR - 0.03f)) add(0.50f)
            }
            // 计算下窗格刚好跨过“高 == 宽”翻转线的参考位置，供拖拽软阻尼提醒
            val bottomWidth = if (mode == MultiStageMode.SPLIT_VERTICAL_2) {
                safeW
            } else {
                maxOf(
                    (safeW - dividerThicknessDp) * currentRatios.bottomLeftRatio,
                    (safeW - dividerThicknessDp) * (1f - currentRatios.bottomLeftRatio),
                )
            }
            val flipCandidate = 1f - (bottomWidth / usableH)
            val flipRatio = flipCandidate.takeIf { it in (minR + 0.03f)..(maxR - 0.03f) }
            DividerDragRange(minR, maxR, snaps, flipRatio)
        }

        SplitDividerId.TOP_INNER -> {
            val topAreaH = ((safeH - dividerThicknessDp) * currentRatios.topSectionRatio - dividerThicknessDp)
                .coerceAtLeast(160f)
            val t1Min = paneLimits[StagePaneRole.TOP_1]?.minHeightDp ?: 104f
            val t2Min = paneLimits[StagePaneRole.TOP_2]?.minHeightDp ?: 104f
            val rawMin = (t1Min / topAreaH).coerceIn(0.18f, 0.65f)
            val rawMax = (1f - t2Min / topAreaH).coerceIn(0.35f, 0.82f)
            val (minR, maxR) = normalizeRatioBounds(rawMin, rawMax)
            val snaps = if (0.50f in (minR + 0.03f)..(maxR - 0.03f)) listOf(0.50f) else emptyList()
            DividerDragRange(minR, maxR, snaps, orientationFlipRatio = null)
        }

        SplitDividerId.BOTTOM_INNER -> {
            val usableW = (safeW - dividerThicknessDp).coerceAtLeast(180f)
            val leftMin = paneLimits[StagePaneRole.BOTTOM_LEFT]?.minWidthDp ?: 112f
            val rightMin = paneLimits[StagePaneRole.BOTTOM_RIGHT]?.minWidthDp ?: 112f
            val rawMin = (leftMin / usableW).coerceIn(0.20f, 0.62f)
            val rawMax = (1f - rightMin / usableW).coerceIn(0.38f, 0.80f)
            val (minR, maxR) = normalizeRatioBounds(rawMin, rawMax)
            val snaps = buildList {
                if (0.50f in (minR + 0.03f)..(maxR - 0.03f)) add(0.50f)
                if (0.68f in (minR + 0.03f)..(maxR - 0.03f)) add(0.68f)
                if (0.32f in (minR + 0.03f)..(maxR - 0.03f)) add(0.32f)
            }
            DividerDragRange(minR, maxR, snaps, orientationFlipRatio = null)
        }
    }
}

private fun normalizeRatioBounds(rawMin: Float, rawMax: Float): Pair<Float, Float> {
    if (rawMin <= rawMax - 0.04f) {
        return rawMin to rawMax
    }
    val mid = ((rawMin + rawMax) * 0.5f).coerceIn(0.25f, 0.75f)
    return (mid - 0.05f).coerceAtLeast(0.14f) to (mid + 0.05f).coerceAtMost(0.86f)
}

/**
 * 拖动松手或轻靠近吸附点时的柔和磁吸（只对 1.6% 极近邻吸附，完全不干扰自由手拖）。
 */
internal fun applySoftSnapIfClose(
    ratio: Float,
    range: DividerDragRange,
    snapThreshold: Float = 0.016f,
): Pair<Float, Boolean> {
    val clamped = range.clamp(ratio)
    for (snap in range.softSnapRatios) {
        if (abs(clamped - snap) <= snapThreshold) {
            return range.clamp(snap) to true
        }
    }
    return clamped to false
}

/**
 * 计算当前模式下各窗格的精确矩形（单位 dp），确保无重叠、无露缝、无负值。
 */
internal fun computeMultiStageBoxesDp(
    mode: MultiStageMode,
    stageWidthDp: Float,
    stageHeightDp: Float,
    ratios: StageSplitRatios,
    dividerThicknessDp: Float = 8f,
): List<StagePaneBoxDp> {
    val safeW = stageWidthDp.coerceAtLeast(100f)
    val safeH = stageHeightDp.coerceAtLeast(100f)
    val gap = dividerThicknessDp.coerceIn(0f, 20f)
    return when (mode) {
        MultiStageMode.SINGLE -> listOf(
            StagePaneBoxDp(StagePaneRole.PRIMARY, 0f, 0f, safeW, safeH),
        )

        MultiStageMode.SPLIT_VERTICAL_2 -> {
            val usableH = (safeH - gap).coerceAtLeast(40f)
            val topH = (usableH * ratios.topSectionRatio.coerceIn(0.14f, 0.86f))
            val botH = (usableH - topH).coerceAtLeast(20f)
            listOf(
                StagePaneBoxDp(StagePaneRole.TOP_1, 0f, 0f, safeW, topH),
                StagePaneBoxDp(StagePaneRole.BOTTOM_1, 0f, topH + gap, safeW, botH),
            )
        }

        MultiStageMode.SPLIT_1H_2V -> {
            val usableH = (safeH - gap).coerceAtLeast(40f)
            val topH = (usableH * ratios.topSectionRatio.coerceIn(0.14f, 0.86f))
            val botH = (usableH - topH).coerceAtLeast(20f)
            val usableW = (safeW - gap).coerceAtLeast(40f)
            val leftW = (usableW * ratios.bottomLeftRatio.coerceIn(0.18f, 0.82f))
            val rightW = (usableW - leftW).coerceAtLeast(20f)
            val botTop = topH + gap
            listOf(
                StagePaneBoxDp(StagePaneRole.TOP_1, 0f, 0f, safeW, topH),
                StagePaneBoxDp(StagePaneRole.BOTTOM_LEFT, 0f, botTop, leftW, botH),
                StagePaneBoxDp(StagePaneRole.BOTTOM_RIGHT, leftW + gap, botTop, rightW, botH),
            )
        }

        MultiStageMode.SPLIT_2H_2V -> {
            val usableH = (safeH - gap).coerceAtLeast(60f)
            val topSectionH = (usableH * ratios.topSectionRatio.coerceIn(0.20f, 0.80f))
            val topUsableH = (topSectionH - gap).coerceAtLeast(40f)
            val top1H = (topUsableH * ratios.topInnerRatio.coerceIn(0.18f, 0.82f))
            val top2H = (topUsableH - top1H).coerceAtLeast(20f)
            val botTop = topSectionH + gap
            val botH = (usableH - topSectionH).coerceAtLeast(20f)

            val usableW = (safeW - gap).coerceAtLeast(40f)
            val leftW = (usableW * ratios.bottomLeftRatio.coerceIn(0.18f, 0.82f))
            val rightW = (usableW - leftW).coerceAtLeast(20f)
            listOf(
                StagePaneBoxDp(StagePaneRole.TOP_1, 0f, 0f, safeW, top1H),
                StagePaneBoxDp(StagePaneRole.TOP_2, 0f, top1H + gap, safeW, top2H),
                StagePaneBoxDp(StagePaneRole.BOTTOM_LEFT, 0f, botTop, leftW, botH),
                StagePaneBoxDp(StagePaneRole.BOTTOM_RIGHT, leftW + gap, botTop, rightW, botH),
            )
        }
    }
}

/**
 * 基于本机已安装应用自动生成开箱即用的组合建议（如「两横两竖影院聊」「一横两竖」「上下双窗」），
 * 让用户首次打开就能一键体验组合分屏，同时可随时编辑或新建。
 */
internal fun buildSuggestedComboPresets(apps: List<InstalledLauncherApp>): List<WorkspaceComboPreset> {
    if (apps.isEmpty()) return emptyList()
    fun pickFirst(vararg pkgs: String, exclude: Set<String> = emptySet()): InstalledLauncherApp? {
        for (p in pkgs) {
            apps.firstOrNull { it.packageName == p && it.appKey !in exclude }?.let { return it }
        }
        return apps.firstOrNull { it.appKey !in exclude }
    }

    val used = mutableSetOf<String>()
    val videoApp = pickFirst(
        "tv.danmaku.bili",
        "com.ss.android.ugc.aweme",
        "com.qiyi.video",
        "com.tencent.qqlive",
        "com.google.android.youtube",
        exclude = used,
    )?.also { used.add(it.appKey) }

    val musicApp = pickFirst(
        "com.tencent.qqmusic",
        "com.netease.cloudmusic",
        "com.luna.music",
        "com.kugou.android",
        "com.ximalaya.ting.android",
        exclude = used,
    )?.also { used.add(it.appKey) }

    val chatPrimary = pickFirst(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.xingin.xhs",
        exclude = used,
    )?.also { used.add(it.appKey) }

    val chatSecondary = pickFirst(
        "com.tencent.mobileqq",
        "com.tencent.mm",
        "com.xingin.xhs",
        "com.autonavi.minimap",
        exclude = used,
    )?.also { used.add(it.appKey) }

    val presets = mutableListOf<WorkspaceComboPreset>()
    if (videoApp != null && chatPrimary != null) {
        presets.add(
            WorkspaceComboPreset(
                id = "suggested-v2",
                name = "${videoApp.label} + ${chatPrimary.label}",
                mode = MultiStageMode.SPLIT_VERTICAL_2,
                appKeys = listOf(videoApp.appKey, chatPrimary.appKey),
                ratios = StageSplitRatios.defaultFor(MultiStageMode.SPLIT_VERTICAL_2),
            ),
        )
    }
    if (videoApp != null && chatPrimary != null && chatSecondary != null) {
        presets.add(
            WorkspaceComboPreset(
                id = "suggested-1h2v",
                name = "一横两竖 · 追剧双聊",
                mode = MultiStageMode.SPLIT_1H_2V,
                appKeys = listOf(videoApp.appKey, chatPrimary.appKey, chatSecondary.appKey),
                ratios = StageSplitRatios.defaultFor(MultiStageMode.SPLIT_1H_2V),
            ),
        )
    }
    if (videoApp != null && musicApp != null && chatPrimary != null && chatSecondary != null) {
        presets.add(
            WorkspaceComboPreset(
                id = "suggested-2h2v",
                name = "两横两竖 · 满配工作台",
                mode = MultiStageMode.SPLIT_2H_2V,
                appKeys = listOf(videoApp.appKey, musicApp.appKey, chatPrimary.appKey, chatSecondary.appKey),
                ratios = StageSplitRatios.defaultFor(MultiStageMode.SPLIT_2H_2V),
            ),
        )
    }
    return presets
}
