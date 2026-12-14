package com.qingke.desk.core.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import java.util.Locale

enum class SidebarSide {
    LEFT,
    RIGHT,
}

enum class CornerTriggerPosition {
    TOP_RIGHT,
    TOP_LEFT,
    BOTH,
}

/**
 * One Step 工作区轻量本地偏好持久化。
 */
object ShellSettings {
    private const val PREF_NAME = "onestep_workspace_prefs"
    private const val KEY_ONESTEP_MAIN_ON_RIGHT = "onestep_main_on_right"
    private const val KEY_ONESTEP_PORTRAIT_MAIN_ON_RIGHT = "onestep_portrait_main_on_right"
    private const val KEY_ONESTEP_INFINITE_WINDOWS = "onestep_infinite_windows"
    private const val KEY_ONESTEP_SWAP_IN_PLACE = "onestep_swap_in_place"
    private const val KEY_ONESTEP_PINNED_APPS = "onestep_pinned_apps"
    private const val KEY_ONESTEP_SUB_SLOTS = "onestep_sub_slots"
    private const val KEY_ONESTEP_SIDE_SLOT = "onestep_side_slot"
    private const val KEY_ONESTEP_EDGE_INDEX_ENABLED = "onestep_edge_index_enabled"
    private const val KEY_ONESTEP_EDGE_INDEX_SIDE = "onestep_edge_index_side"
    private const val KEY_ONESTEP_LANDSCAPE_SIDE_RATIO = "onestep_landscape_side_ratio"
    private const val KEY_ONESTEP_PORTRAIT_MAIN_RATIO = "onestep_portrait_main_ratio"
    private const val KEY_ONESTEP_AUTO_PROMOTE_LANDSCAPE = "onestep_auto_promote_landscape"
    private const val KEY_ONESTEP_CORNER_TRIGGER_ENABLED = "onestep_corner_trigger_enabled"
    private const val KEY_ONESTEP_CORNER_TRIGGER_POSITION = "onestep_corner_trigger_position"
    private const val KEY_ONESTEP_CORNER_TRIGGER_CAPTURE_APP = "onestep_corner_trigger_capture_app"
    private const val KEY_ONESTEP_CORNER_TRIGGER_PAUSE_LANDSCAPE = "onestep_corner_trigger_pause_landscape"
    private const val KEY_ONESTEP_CORNER_TRIGGER_Y_RATIO = "onestep_corner_trigger_y_ratio"
    private const val KEY_ONESTEP_WALLPAPER_BACKGROUND = "onestep_wallpaper_background"
    private const val KEY_ONESTEP_NATIVE_DIRECT_APPS = "onestep_native_direct_apps"
    private const val KEY_ONESTEP_NATIVE_DIRECT_INIT = "onestep_native_direct_init"
    private const val KEY_ONESTEP_SURFACE_VIEW_ENGINE = "onestep_surface_view_engine_v3"
    private const val KEY_ONESTEP_AUTO_FREEZE_TOP_SLOTS = "onestep_auto_freeze_top_slots"
    private const val KEY_ONESTEP_GESTURE_BAR_AVOIDANCE = "onestep_gesture_bar_avoidance"
    private const val KEY_ONESTEP_AUTO_HIDE_THREE_BUTTON_NAV = "onestep_auto_hide_three_button_nav"
    private const val KEY_ONESTEP_KEEP_STATUS_BAR = "onestep_keep_status_bar"
    private const val KEY_ONESTEP_MAX_LIVE_SLOTS = "onestep_max_live_slots"
    private const val KEY_ONESTEP_FORCE_HIGH_REFRESH_RATE = "onestep_force_high_refresh_rate"
    private const val KEY_SAVED_ORIGINAL_MIN_REFRESH_RATE = "onestep_saved_orig_min_refresh_rate"
    const val SENTINEL_DELETE_REFRESH_RATE = "__DELETE__"

    /**
     * 预置建议走原生物理屏 Display #0 直出的高风控/硬件直通应用包名：
     * 覆盖常见支付、国有/股份制银行、证券与系统相机（首次启动仅自动勾选本机已安装项，用户可自由修改）。
     */
    val DEFAULT_NATIVE_DIRECT_PACKAGES: Set<String> = setOf(
        // 支付与金融基础设施
        "com.eg.android.AlipayGphone",
        "com.unionpay",
        "com.jd.jrapp",
        // 主流银行 App（高风控 / FLAG_SECURE / 生物识别）
        "com.icbc",
        "com.android.bankabc",
        "com.chinamworld.main",
        "com.chinamworld.bocmbci",
        "com.bankcomm.Bankcomm",
        "cmb.pb",
        "com.yitong.mbank.psbc",
        "com.pingan.paces.ccms",
        "com.ecitic.bank.mobile",
        "com.cib.cibmb",
        "com.spdbccc.app",
        "cn.com.spdb.mobilebank.per",
        "com.cebbank.mobile.cemb",
        "com.cmbc.cc.mbank",
        "cn.com.cmbc.newmbank",
        "com.cgbchina.xpt",
        "com.hxb.mobile.client",
        // 常见系统相机（避免虚拟屏相机预览/方向异常）
        "com.android.camera",
        "com.android.camera2",
        "com.google.android.GoogleCamera",
        "com.huawei.camera",
        "com.hihonor.camera",
        "com.oplus.camera",
        "com.oneplus.camera",
        "com.coloros.camera",
        "com.miui.camera",
        "com.sec.android.app.camera",
        "com.vivo.camera",
    )

    const val DEFAULT_CORNER_TRIGGER_Y_RATIO = 0.34f
    const val MIN_CORNER_TRIGGER_Y_RATIO = 0.15f
    const val MAX_CORNER_TRIGGER_Y_RATIO = 0.78f

    const val DEFAULT_LANDSCAPE_SIDE_RATIO = 0.27f
    const val MIN_LANDSCAPE_SIDE_RATIO = 0.22f
    const val MAX_LANDSCAPE_SIDE_RATIO = 0.55f

    const val DEFAULT_PORTRAIT_MAIN_RATIO = 0.57f
    const val MIN_PORTRAIT_MAIN_RATIO = 0.30f
    const val MAX_PORTRAIT_MAIN_RATIO = 0.75f

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun oneStepMainOnRight(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_MAIN_ON_RIGHT, false)

    fun setOneStepMainOnRight(context: Context, right: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_MAIN_ON_RIGHT, right) }
        return right
    }

    fun oneStepPortraitMainOnRight(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_PORTRAIT_MAIN_ON_RIGHT, true)

    fun setOneStepPortraitMainOnRight(context: Context, right: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_PORTRAIT_MAIN_ON_RIGHT, right) }
        return right
    }

    fun oneStepInfiniteWindows(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_INFINITE_WINDOWS, false)

    fun setOneStepInfiniteWindows(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_INFINITE_WINDOWS, enabled) }
        return enabled
    }

    fun oneStepSwapInPlace(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_SWAP_IN_PLACE, false)

    fun setOneStepSwapInPlace(context: Context, inPlace: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_SWAP_IN_PLACE, inPlace) }
        return inPlace
    }

    fun oneStepPinnedApps(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_PINNED_APPS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    }

    fun setOneStepPinnedApps(context: Context, packages: List<String>): List<String> {
        val clean = packages
            .map { it.replace("\r", "").replace("\n", "").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        prefs(context).edit { putString(KEY_ONESTEP_PINNED_APPS, clean.joinToString("\n")) }
        return clean
    }

    fun oneStepSavedSubSlots(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_SUB_SLOTS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().map { it.trim() }.toList()
    }

    fun setOneStepSavedSubSlots(context: Context, serializedSlots: List<String>) {
        val clean = serializedSlots.map { it.replace("\r", "").replace("\n", "").trim() }
        prefs(context).edit { putString(KEY_ONESTEP_SUB_SLOTS, clean.joinToString("\n")) }
    }

    fun oneStepSavedSideSlot(context: Context): String? =
        prefs(context).getString(KEY_ONESTEP_SIDE_SLOT, null)?.takeIf { it.isNotBlank() }

    fun setOneStepSavedSideSlot(context: Context, serializedSlot: String?) {
        prefs(context).edit {
            if (serializedSlot.isNullOrBlank()) {
                remove(KEY_ONESTEP_SIDE_SLOT)
            } else {
                putString(KEY_ONESTEP_SIDE_SLOT, serializedSlot)
            }
        }
    }

    fun oneStepEdgeIndexEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_EDGE_INDEX_ENABLED, true)

    fun setOneStepEdgeIndexEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_EDGE_INDEX_ENABLED, enabled) }
        return enabled
    }

    fun oneStepEdgeIndexSide(context: Context): SidebarSide {
        val raw = prefs(context).getString(KEY_ONESTEP_EDGE_INDEX_SIDE, SidebarSide.RIGHT.name)
        return if (raw == SidebarSide.LEFT.name) SidebarSide.LEFT else SidebarSide.RIGHT
    }

    fun setOneStepEdgeIndexSide(context: Context, side: SidebarSide): SidebarSide {
        prefs(context).edit { putString(KEY_ONESTEP_EDGE_INDEX_SIDE, side.name) }
        return side
    }

    fun oneStepLandscapeSideRatio(context: Context): Float =
        prefs(context)
            .getFloat(KEY_ONESTEP_LANDSCAPE_SIDE_RATIO, DEFAULT_LANDSCAPE_SIDE_RATIO)
            .safeCoerceIn(MIN_LANDSCAPE_SIDE_RATIO, MAX_LANDSCAPE_SIDE_RATIO, DEFAULT_LANDSCAPE_SIDE_RATIO)

    fun setOneStepLandscapeSideRatio(context: Context, ratio: Float): Float {
        val clamped = ratio.safeCoerceIn(
            MIN_LANDSCAPE_SIDE_RATIO,
            MAX_LANDSCAPE_SIDE_RATIO,
            DEFAULT_LANDSCAPE_SIDE_RATIO,
        )
        prefs(context).edit { putFloat(KEY_ONESTEP_LANDSCAPE_SIDE_RATIO, clamped) }
        return clamped
    }

    fun oneStepAutoPromoteLandscape(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_AUTO_PROMOTE_LANDSCAPE, true)

    fun setOneStepAutoPromoteLandscape(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_AUTO_PROMOTE_LANDSCAPE, enabled) }
        return enabled
    }

    fun oneStepPortraitMainRatio(context: Context): Float =
        prefs(context)
            .getFloat(KEY_ONESTEP_PORTRAIT_MAIN_RATIO, DEFAULT_PORTRAIT_MAIN_RATIO)
            .safeCoerceIn(MIN_PORTRAIT_MAIN_RATIO, MAX_PORTRAIT_MAIN_RATIO, DEFAULT_PORTRAIT_MAIN_RATIO)

    fun setOneStepPortraitMainRatio(context: Context, ratio: Float): Float {
        val clamped = ratio.safeCoerceIn(
            MIN_PORTRAIT_MAIN_RATIO,
            MAX_PORTRAIT_MAIN_RATIO,
            DEFAULT_PORTRAIT_MAIN_RATIO,
        )
        prefs(context).edit { putFloat(KEY_ONESTEP_PORTRAIT_MAIN_RATIO, clamped) }
        return clamped
    }

    fun oneStepCornerTriggerEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_CORNER_TRIGGER_ENABLED, false)

    fun setOneStepCornerTriggerEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_CORNER_TRIGGER_ENABLED, enabled) }
        return enabled
    }

    fun oneStepCornerTriggerPosition(context: Context): CornerTriggerPosition {
        val raw = prefs(context).getString(KEY_ONESTEP_CORNER_TRIGGER_POSITION, CornerTriggerPosition.TOP_RIGHT.name)
        return CornerTriggerPosition.entries.firstOrNull { it.name == raw } ?: CornerTriggerPosition.TOP_RIGHT
    }

    fun setOneStepCornerTriggerPosition(context: Context, position: CornerTriggerPosition): CornerTriggerPosition {
        prefs(context).edit { putString(KEY_ONESTEP_CORNER_TRIGGER_POSITION, position.name) }
        return position
    }

    fun oneStepCornerTriggerCaptureApp(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_CORNER_TRIGGER_CAPTURE_APP, true)

    fun setOneStepCornerTriggerCaptureApp(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_CORNER_TRIGGER_CAPTURE_APP, enabled) }
        return enabled
    }

    fun oneStepCornerTriggerPauseLandscape(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_CORNER_TRIGGER_PAUSE_LANDSCAPE, true)

    fun setOneStepCornerTriggerPauseLandscape(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_CORNER_TRIGGER_PAUSE_LANDSCAPE, enabled) }
        return enabled
    }

    fun oneStepCornerTriggerYRatio(context: Context): Float =
        prefs(context)
            .getFloat(KEY_ONESTEP_CORNER_TRIGGER_Y_RATIO, DEFAULT_CORNER_TRIGGER_Y_RATIO)
            .safeCoerceIn(MIN_CORNER_TRIGGER_Y_RATIO, MAX_CORNER_TRIGGER_Y_RATIO, DEFAULT_CORNER_TRIGGER_Y_RATIO)

    fun setOneStepCornerTriggerYRatio(context: Context, ratio: Float): Float {
        val clamped = ratio.safeCoerceIn(
            MIN_CORNER_TRIGGER_Y_RATIO,
            MAX_CORNER_TRIGGER_Y_RATIO,
            DEFAULT_CORNER_TRIGGER_Y_RATIO,
        )
        prefs(context).edit { putFloat(KEY_ONESTEP_CORNER_TRIGGER_Y_RATIO, clamped) }
        return clamped
    }

    fun oneStepWallpaperBackground(context: Context): Boolean {
        val defaultShowWallpaper = !isOpaqueBackgroundRecommendedDevice(Build.MANUFACTURER, Build.BRAND)
        return prefs(context).getBoolean(KEY_ONESTEP_WALLPAPER_BACKGROUND, defaultShowWallpaper)
    }

    fun setOneStepWallpaperBackground(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_WALLPAPER_BACKGROUND, enabled) }
        return enabled
    }

    fun oneStepNativeDirectApps(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_NATIVE_DIRECT_APPS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    }

    fun setOneStepNativeDirectApps(context: Context, packages: List<String>): List<String> {
        val clean = packages
            .map { it.replace("\r", "").replace("\n", "").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        prefs(context).edit {
            putString(KEY_ONESTEP_NATIVE_DIRECT_APPS, clean.joinToString("\n"))
            putBoolean(KEY_ONESTEP_NATIVE_DIRECT_INIT, true)
        }
        return clean
    }

    /**
     * 首次运行且用户尚未配置过直出名单时，自动把本机已安装的常见支付/银行/相机应用预置进名单一次；
     * 用户后续可自由取消勾选或清空，不会再次覆盖。
     */
    fun initDefaultNativeDirectAppsIfNeeded(
        context: Context,
        installedPackages: Collection<String>,
    ): List<String> {
        val p = prefs(context)
        if (p.getBoolean(KEY_ONESTEP_NATIVE_DIRECT_INIT, false)) {
            return oneStepNativeDirectApps(context)
        }
        val matched = installedPackages
            .filter { isDefaultNativeDirectPackage(it) }
            .distinct()
        return setOneStepNativeDirectApps(context, matched)
    }

    fun oneStepSurfaceViewEngine(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_SURFACE_VIEW_ENGINE, false)

    fun setOneStepSurfaceViewEngine(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_SURFACE_VIEW_ENGINE, enabled) }
        return enabled
    }

    fun oneStepAutoFreezeTopSlots(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_AUTO_FREEZE_TOP_SLOTS, true)

    fun setOneStepAutoFreezeTopSlots(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_AUTO_FREEZE_TOP_SLOTS, enabled) }
        return enabled
    }

    fun oneStepGestureBarAvoidance(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_GESTURE_BAR_AVOIDANCE, true)

    fun setOneStepGestureBarAvoidance(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_GESTURE_BAR_AVOIDANCE, enabled) }
        return enabled
    }

    fun oneStepAutoHideThreeButtonNav(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_AUTO_HIDE_THREE_BUTTON_NAV, true)

    fun setOneStepAutoHideThreeButtonNav(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_AUTO_HIDE_THREE_BUTTON_NAV, enabled) }
        return enabled
    }

    fun oneStepKeepStatusBar(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_KEEP_STATUS_BAR, false)

    fun setOneStepKeepStatusBar(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_KEEP_STATUS_BAR, enabled) }
        return enabled
    }

    /** 最大同时保活虚拟屏上限：0 表示不限制（默认），可选 8 / 12 / 16 / 0。 */
    fun oneStepMaxLiveSlots(context: Context): Int =
        prefs(context).getInt(KEY_ONESTEP_MAX_LIVE_SLOTS, 0)

    fun setOneStepMaxLiveSlots(context: Context, limit: Int): Int {
        val normalized = if (limit <= 0) 0 else limit.coerceIn(4, 64)
        prefs(context).edit { putInt(KEY_ONESTEP_MAX_LIVE_SLOTS, normalized) }
        return normalized
    }

    /** 工作区内临时锁定最高刷新率（默认关闭；开启后进前台锁高刷、退后台自动还原原值）。 */
    fun oneStepForceHighRefreshRate(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_FORCE_HIGH_REFRESH_RATE, false)

    fun setOneStepForceHighRefreshRate(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_FORCE_HIGH_REFRESH_RATE, enabled) }
        return enabled
    }

    fun savedOriginalMinRefreshRate(context: Context): String? =
        prefs(context).getString(KEY_SAVED_ORIGINAL_MIN_REFRESH_RATE, null)

    fun saveOriginalMinRefreshRateIfAbsent(context: Context, sanitizedValue: String) {
        val p = prefs(context)
        if (!p.contains(KEY_SAVED_ORIGINAL_MIN_REFRESH_RATE)) {
            p.edit { putString(KEY_SAVED_ORIGINAL_MIN_REFRESH_RATE, sanitizedValue) }
        }
    }

    fun clearSavedOriginalMinRefreshRate(context: Context) {
        prefs(context).edit { remove(KEY_SAVED_ORIGINAL_MIN_REFRESH_RATE) }
    }
}

private val SAFE_REFRESH_RATE_REGEX = Regex("""^[0-9]+(\.[0-9]+)?$""")

/**
 * 清洗 `settings get system min_refresh_rate` 输出用于备份：
 * - 若为 "null" 或空，返回 [ShellSettings.SENTINEL_DELETE_REFRESH_RATE]（还原时执行 delete）；
 * - 若为合法数值且小于目标锁定高刷值（避免把上次崩溃残留的 120 误当原值覆盖），返回该数值；
 * - 其它非法输出返回 null。
 */
internal fun sanitizeMinRefreshRateBackup(rawStdout: String, targetLockFps: Float): String? {
    val clean = rawStdout.trim()
    if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) {
        return ShellSettings.SENTINEL_DELETE_REFRESH_RATE
    }
    if (!SAFE_REFRESH_RATE_REGEX.matches(clean)) return null
    val parsed = clean.toFloatOrNull() ?: return null
    if (parsed >= targetLockFps - 1f) return null
    return clean
}

internal fun buildMinRefreshRateRestoreCommand(savedValue: String?): String? {
    val clean = savedValue?.trim().orEmpty()
    if (clean.isEmpty()) return null
    if (clean == ShellSettings.SENTINEL_DELETE_REFRESH_RATE) {
        return "/system/bin/settings delete system min_refresh_rate"
    }
    if (!SAFE_REFRESH_RATE_REGEX.matches(clean)) return null
    return "/system/bin/settings put system min_refresh_rate $clean"
}

internal fun isDefaultNativeDirectPackage(packageName: String): Boolean {
    val clean = packageName.trim()
    if (clean.isEmpty()) return false
    if (clean in ShellSettings.DEFAULT_NATIVE_DIRECT_PACKAGES) return true
    val lower = clean.lowercase(Locale.ROOT)
    return lower.endsWith(".camera") ||
        lower.contains(".bank") ||
        lower.contains("mobilebank") ||
        lower.contains("ebank")
}

internal fun Float.safeCoerceIn(min: Float, max: Float, fallback: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

internal fun isOpaqueBackgroundRecommendedDevice(
    manufacturer: String?,
    brand: String?,
): Boolean {
    val m = manufacturer?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val b = brand?.trim()?.lowercase(Locale.ROOT).orEmpty()
    return m.contains("honor") || b.contains("honor") || m.contains("huawei") || b.contains("huawei")
}

internal fun adjustLandscapeSideRatio(
    current: Float,
    dragDeltaPx: Float,
    containerWidthPx: Float,
    mainOnRight: Boolean,
): Float {
    val safeCurrent = current.safeCoerceIn(
        ShellSettings.MIN_LANDSCAPE_SIDE_RATIO,
        ShellSettings.MAX_LANDSCAPE_SIDE_RATIO,
        ShellSettings.DEFAULT_LANDSCAPE_SIDE_RATIO,
    )
    if (!containerWidthPx.isFinite() || containerWidthPx <= 1f || !dragDeltaPx.isFinite()) return safeCurrent
    val sign = if (mainOnRight) 1f else -1f
    return (safeCurrent + sign * dragDeltaPx / containerWidthPx)
        .safeCoerceIn(
            ShellSettings.MIN_LANDSCAPE_SIDE_RATIO,
            ShellSettings.MAX_LANDSCAPE_SIDE_RATIO,
            safeCurrent,
        )
}

internal fun adjustPortraitMainRatio(
    current: Float,
    dragDeltaPx: Float,
    containerHeightPx: Float,
    mainOnRight: Boolean,
): Float {
    val safeCurrent = current.safeCoerceIn(
        ShellSettings.MIN_PORTRAIT_MAIN_RATIO,
        ShellSettings.MAX_PORTRAIT_MAIN_RATIO,
        ShellSettings.DEFAULT_PORTRAIT_MAIN_RATIO,
    )
    if (!containerHeightPx.isFinite() || containerHeightPx <= 1f || !dragDeltaPx.isFinite()) return safeCurrent
    val sign = if (mainOnRight) -1f else 1f
    return (safeCurrent + sign * dragDeltaPx / containerHeightPx)
        .safeCoerceIn(
            ShellSettings.MIN_PORTRAIT_MAIN_RATIO,
            ShellSettings.MAX_PORTRAIT_MAIN_RATIO,
            safeCurrent,
        )
}
