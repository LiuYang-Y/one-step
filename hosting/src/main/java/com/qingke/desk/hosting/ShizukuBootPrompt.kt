package com.qingke.desk.hosting

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import kotlin.math.abs

/**
 * 「重启手机后第一次打开应用」的一次性提示闸门。
 *
 * 判定口径：
 * - 优先使用系统 [Settings.Global.BOOT_COUNT] 识别开机周期，完全不受 NTP 自动校时影响；
 * - 无法读取 `BOOT_COUNT` 时回退至 [bootId]（并允许 ±60s 校时容差）；
 * - 每个开机周期最多提示一次；[ShizukuStatus.READY] 时不提示。
 */
object ShizukuBootPrompt {

    private const val PREFS = "desk_shizuku_boot"
    private const val KEY_LAST_BOOT_COUNT = "last_boot_count"
    private const val KEY_PROMPTED_BOOT_COUNT = "prompted_boot_count"
    private const val KEY_LAST_BOOT = "last_boot_ms"
    private const val KEY_PROMPTED_BOOT = "prompted_boot_ms"
    private const val NO_BOOT = -1L
    private const val NO_BOOT_COUNT = -1
    private const val BOOT_CLOCK_TOLERANCE_MS = 60_000L

    /** 本次开机的近似时刻（epoch ms），作为无 `BOOT_COUNT` 时的回退开机周期标识。 */
    fun bootId(): Long = System.currentTimeMillis() - SystemClock.elapsedRealtime()

    private fun readBootCount(context: Context): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, NO_BOOT_COUNT)
    }.getOrDefault(NO_BOOT_COUNT)

    /**
     * 判断这一刻该不该提示。**调用即记账**，同一个开机周期内第二次调用恒为 false。
     */
    fun consume(context: Context, status: ShizukuStatus): Boolean {
        if (status == ShizukuStatus.READY) return false

        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val bootCount = readBootCount(appCtx)
        if (bootCount >= 0) {
            val lastCount = prefs.getInt(KEY_LAST_BOOT_COUNT, NO_BOOT_COUNT)
            val promptedCount = prefs.getInt(KEY_PROMPTED_BOOT_COUNT, NO_BOOT_COUNT)
            if (lastCount == bootCount && promptedCount == bootCount) {
                return false
            }
            prefs.edit {
                putInt(KEY_LAST_BOOT_COUNT, bootCount)
                putInt(KEY_PROMPTED_BOOT_COUNT, bootCount)
            }
            return true
        }

        val boot = bootId()
        val lastBoot = prefs.getLong(KEY_LAST_BOOT, NO_BOOT)
        val promptedBoot = prefs.getLong(KEY_PROMPTED_BOOT, NO_BOOT)
        val sameBootCycle = lastBoot != NO_BOOT && abs(lastBoot - boot) <= BOOT_CLOCK_TOLERANCE_MS
        if (sameBootCycle && promptedBoot != NO_BOOT && abs(promptedBoot - boot) <= BOOT_CLOCK_TOLERANCE_MS) {
            return false
        }
        prefs.edit {
            putLong(KEY_LAST_BOOT, boot)
            putLong(KEY_PROMPTED_BOOT, boot)
        }
        return true
    }

    /**
     * 仅供 debug 预览/联调：清掉记账，好让"重启后提示"这条路径能反复走到。
     */
    fun resetForDebug(context: Context) {
        if (!BuildConfig.DEBUG) return
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            remove(KEY_LAST_BOOT_COUNT)
            remove(KEY_PROMPTED_BOOT_COUNT)
            remove(KEY_LAST_BOOT)
            remove(KEY_PROMPTED_BOOT)
        }
    }
}
