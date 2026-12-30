package com.qingke.desk.onestep

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process

/**
 * 运行于独立 `:restart` 临时进程的透明重启跳板 Activity：
 * - 在主进程已同步落盘配置并释放全部虚拟屏后，由前台主进程拉起本页（100% 符合 Android 15~17 BAL 规则）；
 * - 干净终止旧主进程，再由本前台页拉起全新冷启动的 [MainActivity]，彻底消除动态切换 `imePolicy`
 *   与 `FLAG_ALT_FOCUSABLE_IM` 残留的 WMS/IMMS 脏状态，最后销毁自身不占后台内存。
 */
class AppRestartActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var restarted = false
    private val launchMainRunnable = Runnable {
        if (restarted || isFinishing || isDestroyed) return@Runnable
        restarted = true
        val launchIntent = Intent.makeRestartActivityTask(
            ComponentName(this, MainActivity::class.java),
        )
        runCatching { startActivity(launchIntent) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        finish()
        mainHandler.postDelayed({ Process.killProcess(Process.myPid()) }, 180L)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mainPid = intent?.getIntExtra(EXTRA_MAIN_PID, -1) ?: -1
        if (mainPid > 0 && mainPid != Process.myPid()) {
            runCatching { Process.killProcess(mainPid) }
        }
        mainHandler.postDelayed(launchMainRunnable, 90L)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(launchMainRunnable)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_MAIN_PID = "extra_main_pid"

        fun createIntent(context: Context, mainPid: Int): Intent =
            Intent(context, AppRestartActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                putExtra(EXTRA_MAIN_PID, mainPid)
            }
    }
}
