package com.qingke.desk.core.data

import android.content.Context
import android.content.SharedPreferences

enum class SidebarSide {
    LEFT,
    RIGHT,
}

/**
 * One Step 工作区轻量本地偏好持久化。
 */
object ShellSettings {
    private const val PREF_NAME = "onestep_workspace_prefs"
    private const val KEY_MISTEP_MAIN_ON_RIGHT = "mistep_main_on_right"
    private const val KEY_MISTEP_INFINITE_WINDOWS = "mistep_infinite_windows"
    private const val KEY_MISTEP_SWAP_IN_PLACE = "mistep_swap_in_place"
    private const val KEY_MISTEP_PINNED_APPS = "mistep_pinned_apps"
    private const val KEY_MISTEP_SUB_SLOTS = "mistep_sub_slots"
    private const val KEY_MISTEP_SIDE_SLOT = "mistep_side_slot"
    private const val KEY_MISTEP_EDGE_INDEX_ENABLED = "mistep_edge_index_enabled"
    private const val KEY_MISTEP_EDGE_INDEX_SIDE = "mistep_edge_index_side"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun miStepMainOnRight(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MISTEP_MAIN_ON_RIGHT, false)

    fun setMiStepMainOnRight(context: Context, right: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_MISTEP_MAIN_ON_RIGHT, right).apply()
        return right
    }

    fun miStepInfiniteWindows(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MISTEP_INFINITE_WINDOWS, false)

    fun setMiStepInfiniteWindows(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_MISTEP_INFINITE_WINDOWS, enabled).apply()
        return enabled
    }

    fun miStepSwapInPlace(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MISTEP_SWAP_IN_PLACE, false)

    fun setMiStepSwapInPlace(context: Context, inPlace: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_MISTEP_SWAP_IN_PLACE, inPlace).apply()
        return inPlace
    }

    fun miStepPinnedApps(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_MISTEP_PINNED_APPS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    fun setMiStepPinnedApps(context: Context, packages: List<String>): List<String> {
        val clean = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs(context).edit().putString(KEY_MISTEP_PINNED_APPS, clean.joinToString("\n")).apply()
        return clean
    }

    fun miStepSavedSubSlots(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_MISTEP_SUB_SLOTS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split('\n').map { it.trim() }
    }

    fun setMiStepSavedSubSlots(context: Context, serializedSlots: List<String>) {
        prefs(context).edit().putString(KEY_MISTEP_SUB_SLOTS, serializedSlots.joinToString("\n")).apply()
    }

    fun miStepSavedSideSlot(context: Context): String? =
        prefs(context).getString(KEY_MISTEP_SIDE_SLOT, null)?.takeIf { it.isNotBlank() }

    fun setMiStepSavedSideSlot(context: Context, serializedSlot: String?) {
        prefs(context).edit().apply {
            if (serializedSlot.isNullOrBlank()) remove(KEY_MISTEP_SIDE_SLOT)
            else putString(KEY_MISTEP_SIDE_SLOT, serializedSlot)
        }.apply()
    }

    fun miStepEdgeIndexEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MISTEP_EDGE_INDEX_ENABLED, true)

    fun setMiStepEdgeIndexEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit().putBoolean(KEY_MISTEP_EDGE_INDEX_ENABLED, enabled).apply()
        return enabled
    }

    fun miStepEdgeIndexSide(context: Context): SidebarSide {
        val raw = prefs(context).getString(KEY_MISTEP_EDGE_INDEX_SIDE, SidebarSide.RIGHT.name)
        return if (raw == SidebarSide.LEFT.name) SidebarSide.LEFT else SidebarSide.RIGHT
    }

    fun setMiStepEdgeIndexSide(context: Context, side: SidebarSide): SidebarSide {
        prefs(context).edit().putString(KEY_MISTEP_EDGE_INDEX_SIDE, side.name).apply()
        return side
    }
}
