package com.qingke.desk.hosting.adb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.qingke.desk.hosting.HostLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 接收用户在系统「无线调试 → 使用配对码配对设备」界面通过通知栏快捷回复输入的 6 位配对码。
 */
class AdbPairingReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PAIRING_REPLY) return
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = results.getCharSequence(KEY_PAIRING_CODE)?.toString()?.trim().orEmpty()
        if (code.isEmpty()) return

        val pendingResult = goAsync()
        val appCtx = context.applicationContext
        receiverScope.launch {
            try {
                val handler = activeSubmitHandler
                if (handler != null) {
                    val job = handler(code)
                    withTimeoutOrNull(REPLY_TIMEOUT_MS) { job?.join() }
                } else {
                    val legacy = activeCallback
                    if (legacy != null) {
                        legacy(code)
                    } else {
                        // 进程被后台回收后重建：临时拉起独立 ShizukuAutoSetup 完成本次通知栏配对
                        val tempSetup = ShizukuAutoSetup(appCtx)
                        try {
                            tempSetup.startDiscovery()
                            val job = tempSetup.submitPairingCodeWithJob(code, fromNotification = true)
                            withTimeoutOrNull(REPLY_TIMEOUT_MS) { job?.join() }
                        } finally {
                            tempSetup.close()
                        }
                    }
                }
            } catch (t: Throwable) {
                HostLog.w("AdbPairingReplyReceiver failed: ${t.javaClass.simpleName}")
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    companion object {
        const val ACTION_PAIRING_REPLY = "com.qingke.desk.hosting.ACTION_ADB_PAIRING_REPLY"
        const val KEY_PAIRING_CODE = "pairing_code"
        private const val REPLY_TIMEOUT_MS = 25_000L
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        internal var activeCallback: ((String) -> Unit)? = null

        @Volatile
        internal var activeSubmitHandler: ((String) -> Job?)? = null
    }
}
