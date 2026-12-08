package com.qingke.desk.core.data

import android.content.Context
import android.content.SharedPreferences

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
        prefs(context).edit().putBoolean(KEY_ONESTEP_MAIN_ON_RIGHT, right).apply()
        return right
    }

    fun oneStepPortraitMainOnRight(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_PORTRAIT_MAIN_ON_RIGHT, true)

    fun setOneStepPortraitMainOnRight(context: Context, right: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_ONESTEP_PORTRAIT_MAIN_ON_RIGHT, right).apply()
        return right
    }

    fun oneStepInfiniteWindows(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_INFINITE_WINDOWS, false)

    fun setOneStepInfiniteWindows(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_ONESTEP_INFINITE_WINDOWS, enabled).apply()
        return enabled
    }

    fun oneStepSwapInPlace(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_SWAP_IN_PLACE, false)

    fun setOneStepSwapInPlace(context: Context, inPlace: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_ONESTEP_SWAP_IN_PLACE, inPlace).apply()
        return inPlace
    }

    fun oneStepPinnedApps(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_PINNED_APPS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    fun setOneStepPinnedApps(context: Context, packages: List<String>): List<String> {
        val clean = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs(context).edit().putString(KEY_ONESTEP_PINNED_APPS, clean.joinToString("\n")).apply()
        return clean
    }

    fun oneStepSavedSubSlots(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ONESTEP_SUB_SLOTS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split('\n').map { it.trim() }
    }

    fun setOneStepSavedSubSlots(context: Context, serializedSlots: List<String>) {
        prefs(context).edit().putString(KEY_ONESTEP_SUB_SLOTS, serializedSlots.joinToString("\n")).apply()
    }

    fun oneStepSavedSideSlot(context: Context): String? =
        prefs(context).getString(KEY_ONESTEP_SIDE_SLOT, null)?.takeIf { it.isNotBlank() }

    fun setOneStepSavedSideSlot(context: Context, serializedSlot: String?) {
        prefs(context).edit().apply {
            if (serializedSlot.isNullOrBlank()) remove(KEY_ONESTEP_SIDE_SLOT)
            else putString(KEY_ONESTEP_SIDE_SLOT, serializedSlot)
        }.apply()
    }

    fun oneStepEdgeIndexEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_EDGE_INDEX_ENABLED, true)

    fun setOneStepEdgeIndexEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_ONESTEP_EDGE_INDEX_ENABLED, enabled).apply()
        return enabled
    }

    fun oneStepEdgeIndexSide(context: Context): SidebarSide {
        val raw = prefs(context).getString(KEY_ONESTEP_EDGE_INDEX_SIDE, SidebarSide.RIGHT.name)
        return if (raw == SidebarSide.LEFT.name) SidebarSide.LEFT else SidebarSide.RIGHT
    }

    fun setOneStepEdgeIndexSide(context: Context, side: SidebarSide): SidebarSide {
        prefs(context).edit().putString(KEY_ONESTEP_EDGE_INDEX_SIDE, side.name).apply()
        return side
    }

    fun oneStepLandscapeSideRatio(context: Context): Float =
        prefs(context)
            .getFloat(KEY_ONESTEP_LANDSCAPE_SIDE_RATIO, DEFAULT_LANDSCAPE_SIDE_RATIO)
            .coerceIn(MIN_LANDSCAPE_SIDE_RATIO, MAX_LANDSCAPE_SIDE_RATIO)

    fun setOneStepLandscapeSideRatio(context: Context, ratio: Float): Float {
        val clamped = ratio.coerceIn(MIN_LANDSCAPE_SIDE_RATIO, MAX_LANDSCAPE_SIDE_RATIO)
        prefs(context).edit().putFloat(KEY_ONESTEP_LANDSCAPE_SIDE_RATIO, clamped).apply()
        return clamped
    }

    fun oneStepAutoPromoteLandscape(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_AUTO_PROMOTE_LANDSCAPE, true)

    fun setOneStepAutoPromoteLandscape(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_ONESTEP_AUTO_PROMOTE_LANDSCAPE, enabled).apply()
        return enabled
    }

    fun oneStepPortraitMainRatio(context: Context): Float =
        prefs(context)
            .getFloat(KEY_ONESTEP_PORTRAIT_MAIN_RATIO, DEFAULT_PORTRAIT_MAIN_RATIO)
            .coerceIn(MIN_PORTRAIT_MAIN_RATIO, MAX_PORTRAIT_MAIN_RATIO)

    fun setOneStepPortraitMainRatio(context: Context, ratio: Float): Float {
        val clamped = ratio.coerceIn(MIN_PORTRAIT_MAIN_RATIO, MAX_PORTRAIT_MAIN_RATIO)
        prefs(context).edit().putFloat(KEY_ONESTEP_PORTRAIT_MAIN_RATIO, clamped).apply()
        return clamped
    }

    fun oneStepCornerTriggerEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_CORNER_TRIGGER_ENABLED, false)

    fun setOneStepCornerTriggerEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_ONESTEP_CORNER_TRIGGER_ENABLED, enabled).apply()
        return enabled
    }

    fun oneStepCornerTriggerPosition(context: Context): CornerTriggerPosition {
        val raw = prefs(context).getString(KEY_ONESTEP_CORNER_TRIGGER_POSITION, CornerTriggerPosition.TOP_RIGHT.name)
        return CornerTriggerPosition.entries.firstOrNull { it.name == raw } ?: CornerTriggerPosition.TOP_RIGHT
    }

    fun setOneStepCornerTriggerPosition(context: Context, position: CornerTriggerPosition): CornerTriggerPosition {
        prefs(context).edit().putString(KEY_ONESTEP_CORNER_TRIGGER_POSITION, position.name).apply()
        return position
    }

    fun oneStepCornerTriggerCaptureApp(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_CORNER_TRIGGER_CAPTURE_APP, true)

    fun setOneStepCornerTriggerCaptureApp(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_ONESTEP_CORNER_TRIGGER_CAPTURE_APP, enabled).apply()
        return enabled
    }

    fun oneStepCornerTriggerPauseLandscape(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ONESTEP_CORNER_TRIGGER_PAUSE_LANDSCAPE, true)

    fun setOneStepCornerTriggerPauseLandscape(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_ONESTEP_CORNER_TRIGGER_PAUSE_LANDSCAPE, enabled).apply()
        return enabled
    }

    fun oneStepCornerTriggerYRatio(context: Context): Float =
        prefs(context)
            .getFloat(KEY_ONESTEP_CORNER_TRIGGER_Y_RATIO, DEFAULT_CORNER_TRIGGER_Y_RATIO)
            .coerceIn(MIN_CORNER_TRIGGER_Y_RATIO, MAX_CORNER_TRIGGER_Y_RATIO)

    fun setOneStepCornerTriggerYRatio(context: Context, ratio: Float): Float {
        val clamped = ratio.coerceIn(MIN_CORNER_TRIGGER_Y_RATIO, MAX_CORNER_TRIGGER_Y_RATIO)
        prefs(context).edit().putFloat(KEY_ONESTEP_CORNER_TRIGGER_Y_RATIO, clamped).apply()
        return clamped
    }
}

internal fun adjustLandscapeSideRatio(
    current: Float,
    dragDeltaPx: Float,
    containerWidthPx: Float,
    mainOnRight: Boolean,
): Float {
    if (containerWidthPx <= 1f) return current
    val sign = if (mainOnRight) 1f else -1f
    return (current + sign * dragDeltaPx / containerWidthPx)
        .coerceIn(ShellSettings.MIN_LANDSCAPE_SIDE_RATIO, ShellSettings.MAX_LANDSCAPE_SIDE_RATIO)
}

internal fun adjustPortraitMainRatio(
    current: Float,
    dragDeltaPx: Float,
    containerHeightPx: Float,
    mainOnRight: Boolean,
): Float {
    if (containerHeightPx <= 1f) return current
    val sign = if (mainOnRight) -1f else 1f
    return (current + sign * dragDeltaPx / containerHeightPx)
        .coerceIn(ShellSettings.MIN_PORTRAIT_MAIN_RATIO, ShellSettings.MAX_PORTRAIT_MAIN_RATIO)
}
