package com.qingke.desk.hosting.adb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

/**
 * 接收用户在系统「无线调试 → 使用配对码配对设备」界面通过通知栏快捷回复输入的 6 位配对码。
 */
class AdbPairingReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PAIRING_REPLY) return
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = results.getCharSequence(KEY_PAIRING_CODE)?.toString()?.trim().orEmpty()
        if (code.isNotEmpty()) {
            activeCallback?.invoke(code)
        }
    }

    companion object {
        const val ACTION_PAIRING_REPLY = "com.qingke.desk.hosting.ACTION_ADB_PAIRING_REPLY"
        const val KEY_PAIRING_CODE = "pairing_code"

        @Volatile
        internal var activeCallback: ((String) -> Unit)? = null
    }
}
