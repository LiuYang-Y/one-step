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

enum class OneStepWorkspaceMode(val storageValue: String) {
    /** 模式一：经典一步工作台（图 1：左侧/顶部收纳主区 + 顶屏播放 + 主窗口）。 */
    CLASSIC_WORKBENCH("classic"),

    /** 模式二：渐进式平铺多窗（图 2→3→4：后台侧滑待命，按需 1→2→3→4 窗生长与自动回缩）。 */
    PROGRESSIVE_TILING("tiling"),
    ;

    companion object {
        fun fromStorage(raw: String?): OneStepWorkspaceMode =
            entries.firstOrNull { it.storageValue == raw } ?: CLASSIC_WORKBENCH
    }
}

enum class WorkspaceKeyboardMode(val storageValue: String) {
    /** 方案 1：底部锚定抬升（adjustPan）— 物理屏全宽键盘 + 主屏视觉平滑抬升，零闪烁全机兼容 */
    ADJUST_PAN("adjust_pan"),

    /** 方案 2：虚拟屏高度缩放（adjustResize）— 物理屏全宽键盘 + 主屏逻辑高度动态重排，保留顶栏 */
    ADJUST_RESIZE("adjust_resize"),

    /** 方案 3：虚拟屏内原生键盘（IME_POLICY_LOCAL）— 键盘挂载在虚拟屏内，宽度贴合主屏不挡副窗 */
    LOCAL_IME("local_ime"),
    ;

    companion object {
        fun fromStorage(raw: String?): WorkspaceKeyboardMode =
            entries.firstOrNull { it.storageValue == raw } ?: ADJUST_PAN
    }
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
    private const val KEY_ONESTEP_HIDDEN_APPS = "onestep_hidden_apps_v1"
    private const val KEY_ONESTEP_SUB_SLOTS = "onestep_sub_slots"
    private const val KEY_ONESTEP_SIDE_SLOT = "onestep_side_slot"
    private const val KEY_ONESTEP_EDGE_INDEX_ENABLED = "onestep_edge_index_enabled"
    private const val KEY_ONESTEP_EDGE_INDEX_SIDE = "onestep_edge_index_side"
    private const val KEY_ONESTEP_LANDSCAPE_SIDE_RATIO = "onestep_landscape_side_ratio"
    private const val KEY_ONESTEP_PORTRAIT_MAIN_RATIO = "onestep_portrait_main_ratio"
    private const val KEY_ONESTEP_AUTO_PROMOTE_LANDSCAPE = "onestep_auto_promote_landscape"
    private const val KEY_ONESTEP_TOP_CAST_DLNA_ENABLED = "onestep_top_cast_dlna_enabled"
    private const val KEY_ONESTEP_TOP_CAST_IGNORE_AUDIO_FOCUS = "onestep_top_cast_ignore_audio_focus"
    private const val KEY_ONESTEP_CORNER_TRIGGER_ENABLED = "onestep_corner_trigger_enabled"
    private const val KEY_ONESTEP_CORNER_TRIGGER_POSITION = "onestep_corner_trigger_position"
    private const val KEY_ONESTEP_CORNER_TRIGGER_CAPTURE_APP = "onestep_corner_trigger_capture_app"
    private const val KEY_ONESTEP_CORNER_TRIGGER_PAUSE_LANDSCAPE = "onestep_corner_trigger_pause_landscape"
    private const val KEY_ONESTEP_CORNER_TRIGGER_Y_RATIO = "onestep_corner_trigger_y_ratio"
    private const val KEY_ONESTEP_WALLPAPER_BACKGROUND = "onestep_wallpaper_background"
    private const val KEY_ONESTEP_NATIVE_DIRECT_APPS = "onestep_native_direct_apps"
    private const val KEY_ONESTEP_NATIVE_DIRECT_INIT = "onestep_native_direct_init"
    private const val KEY_ONESTEP_AUTO_FREEZE_TOP_SLOTS = "onestep_auto_freeze_top_slots"
    private const val KEY_ONESTEP_GESTURE_BAR_AVOIDANCE = "onestep_gesture_bar_avoidance"
    private const val KEY_ONESTEP_AUTO_HIDE_THREE_BUTTON_NAV = "onestep_auto_hide_three_button_nav"
    private const val KEY_ONESTEP_KEEP_STATUS_BAR = "onestep_keep_status_bar"
    private const val KEY_ONESTEP_KEYBOARD_MODE = "onestep_keyboard_mode"
    private const val KEY_ONESTEP_MAX_LIVE_SLOTS = "onestep_max_live_slots"
    private const val KEY_ONESTEP_FORCE_HIGH_REFRESH_RATE = "onestep_force_high_refresh_rate"
    private const val KEY_SAVED_ORIGINAL_MIN_REFRESH_RATE = "onestep_saved_orig_min_refresh_rate"
    private const val KEY_ONESTEP_COMBO_PRESETS = "onestep_combo_presets_v1"
    private const val KEY_ONESTEP_PROXY_INPUT_HINT_DISMISSED = "onestep_proxy_input_hint_dismissed"
    private const val KEY_ONESTEP_WORKSPACE_MODE = "onestep_workspace_mode_v1"
    private const val KEY_ONESTEP_HAS_PICKED_MODE = "onestep_has_picked_mode_v1"
    private const val KEY_ONESTEP_MODE1_SKIP_HUB = "onestep_mode1_skip_hub_v1"
    private const val KEY_ONESTEP_MODE2_MAX_PANES = "onestep_mode2_max_panes_v1"
    private const val KEY_ONESTEP_MODE2_AUTO_REPLACE_OLDEST = "onestep_mode2_auto_replace_oldest_v1"
    private const val KEY_ONESTEP_MODE2_RECENT_APPS = "onestep_mode2_recent_apps_v1"
    private const val KEY_ONESTEP_MODE2_COMBO_PRESETS = "onestep_mode2_combo_presets_v1"
    private const val KEY_ONESTEP_MODE2_DESKTOP_INTERCEPT_ENABLED = "onestep_mode2_desktop_intercept_enabled_v1"
    private const val KEY_ONESTEP_MODE2_DESKTOP_INTERCEPT_WHITELIST = "onestep_mode2_desktop_intercept_whitelist_v1"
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

    /** 隐私隐藏应用 key 列表（保存 `packageName` 或分身 `packageName@userId`；模式一与模式二共用）。 */
    fun oneStepHiddenApps(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_HIDDEN_APPS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    }

    fun setOneStepHiddenApps(context: Context, appKeys: List<String>): List<String> {
        val clean = appKeys
            .map { it.replace("\r", "").replace("\n", "").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        prefs(context).edit { putString(KEY_ONESTEP_HIDDEN_APPS, clean.joinToString("\n")) }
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

    /** 顶屏接收局域网/同机 DLNA TV 投屏（默认开启，可随时一键关闭）。 */
    fun oneStepTopCastDlnaEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_TOP_CAST_DLNA_ENABLED, true)

    fun setOneStepTopCastDlnaEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_TOP_CAST_DLNA_ENABLED, enabled) }
        return enabled
    }

    /** 顶屏投屏播放时忽略音频焦点抢占，避免主屏刷短视频/微信语音打断顶屏播放。 */
    fun oneStepTopCastIgnoreAudioFocus(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_TOP_CAST_IGNORE_AUDIO_FOCUS, true)

    fun setOneStepTopCastIgnoreAudioFocus(context: Context, ignore: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_TOP_CAST_IGNORE_AUDIO_FOCUS, ignore) }
        return ignore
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

    /** 主屏软键盘适配方案：默认采用最稳零闪烁的「方案 1：底部锚定抬升 (adjustPan)」。 */
    fun oneStepKeyboardMode(context: Context): WorkspaceKeyboardMode =
        WorkspaceKeyboardMode.fromStorage(prefs(context).getString(KEY_ONESTEP_KEYBOARD_MODE, null))

    fun setOneStepKeyboardMode(context: Context, mode: WorkspaceKeyboardMode): WorkspaceKeyboardMode {
        // 同步 commit 落盘，确保切换键盘方案后立即冷重启进程时不丢失最新配置
        prefs(context).edit(commit = true) { putString(KEY_ONESTEP_KEYBOARD_MODE, mode.storageValue) }
        return mode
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

    /** 已保存的多窗应用组合预设列表（逐行序列化）。 */
    fun oneStepSavedComboPresets(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_COMBO_PRESETS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    }

    fun setOneStepSavedComboPresets(context: Context, serializedPresets: List<String>): List<String> {
        val clean = serializedPresets
            .map { it.replace("\r", "").replace("\n", "").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        prefs(context).edit { putString(KEY_ONESTEP_COMBO_PRESETS, clean.joinToString("\n")) }
        return clean
    }

    /** 虚拟代理输入框中的“搭配输入法悬浮键盘”轻提示是否已关闭。 */
    fun oneStepProxyInputFloatHintDismissed(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_PROXY_INPUT_HINT_DISMISSED, false)

    fun setOneStepProxyInputFloatHintDismissed(context: Context, dismissed: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_PROXY_INPUT_HINT_DISMISSED, dismissed) }
        return dismissed
    }

    /** 当前生效的一步工作区模式（模式一经典工作台 vs 模式二渐进平铺多窗）。 */
    fun oneStepWorkspaceMode(context: Context): OneStepWorkspaceMode =
        OneStepWorkspaceMode.fromStorage(prefs(context).getString(KEY_ONESTEP_WORKSPACE_MODE, null))

    fun setOneStepWorkspaceMode(context: Context, mode: OneStepWorkspaceMode): OneStepWorkspaceMode {
        prefs(context).edit {
            putString(KEY_ONESTEP_WORKSPACE_MODE, mode.storageValue)
            putBoolean(KEY_ONESTEP_HAS_PICKED_MODE, true)
        }
        return mode
    }

    fun oneStepHasPickedMode(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_HAS_PICKED_MODE, false)

    /** 选择模式一后，下次点击桌面图标是否跳过控制中心直接进入工作台（默认开启）。 */
    fun oneStepMode1SkipHub(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_MODE1_SKIP_HUB, true)

    fun setOneStepMode1SkipHub(context: Context, skip: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_MODE1_SKIP_HUB, skip) }
        return skip
    }

    /** 模式二同屏窗口上限：0 表示不限制（默认），可选 4 / 8 / 0。 */
    fun oneStepMode2MaxPanes(context: Context): Int =
        prefs(context).getInt(KEY_ONESTEP_MODE2_MAX_PANES, 0)

    fun setOneStepMode2MaxPanes(context: Context, maxPanes: Int): Int {
        val normalized = if (maxPanes <= 0) 0 else maxPanes.coerceIn(2, 64)
        prefs(context).edit { putInt(KEY_ONESTEP_MODE2_MAX_PANES, normalized) }
        return normalized
    }

    /** 模式二满窗后继续侧滑是否自动替换最久未触摸窗口（false 表示提示选择要替换的格）。 */
    fun oneStepMode2AutoReplaceOldest(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_MODE2_AUTO_REPLACE_OLDEST, false)

    fun setOneStepMode2AutoReplaceOldest(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_MODE2_AUTO_REPLACE_OLDEST, enabled) }
        return enabled
    }

    /** 模式二侧滑抽屉记录的最近常用应用 key 列表（最多保留 12 条）。 */
    fun oneStepMode2RecentApps(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_MODE2_RECENT_APPS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    }

    fun recordOneStepMode2RecentApp(context: Context, appKey: String): List<String> {
        val cleanKey = appKey.replace("\r", "").replace("\n", "").trim()
        if (cleanKey.isEmpty()) return oneStepMode2RecentApps(context)
        val updated = (listOf(cleanKey) + oneStepMode2RecentApps(context).filterNot { it == cleanKey }).take(12)
        prefs(context).edit { putString(KEY_ONESTEP_MODE2_RECENT_APPS, updated.joinToString("\n")) }
        return updated
    }

    /** 模式二已保存的 BSP 多窗组合预设（逐行序列化）。 */
    fun oneStepMode2ComboPresets(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_MODE2_COMBO_PRESETS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    }

    fun setOneStepMode2ComboPresets(context: Context, serializedPresets: List<String>): List<String> {
        val clean = serializedPresets
            .map { it.replace("\r", "").replace("\n", "").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        prefs(context).edit { putString(KEY_ONESTEP_MODE2_COMBO_PRESETS, clean.joinToString("\n")) }
        return clean
    }

    /** 实验性：在系统桌面点击白名单应用图标时，自动将其接管进模式二多窗会话（默认关闭）。 */
    fun oneStepMode2DesktopInterceptEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_MODE2_DESKTOP_INTERCEPT_ENABLED, false)

    fun setOneStepMode2DesktopInterceptEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit { putBoolean(KEY_ONESTEP_MODE2_DESKTOP_INTERCEPT_ENABLED, enabled) }
        return enabled
    }

    /** 实验性桌面点击接管白名单（保存包名或 `packageName@userId`，默认空；生效时强制跳过原生直出名单）。 */
    fun oneStepMode2DesktopInterceptWhitelist(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_MODE2_DESKTOP_INTERCEPT_WHITELIST, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    }

    fun setOneStepMode2DesktopInterceptWhitelist(context: Context, keys: List<String>): List<String> {
        val clean = keys.map { it.replace("\r", "").replace("\n", "").trim() }.filter { it.isNotEmpty() }.distinct()
        prefs(context).edit { putString(KEY_ONESTEP_MODE2_DESKTOP_INTERCEPT_WHITELIST, clean.joinToString("\n")) }
        return clean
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
