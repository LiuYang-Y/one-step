package com.qingke.desk.onestep

import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.shell.OneStepTransferRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 全透明无界面分享接收器：
 * 接收来自其他应用的「分享到 One Step」请求并经后台安全校验与异步 I/O 收入中转匣，
 * 随后无动画静默退出，避免阻塞主线程 ANR 或切回 MainActivity 导致虚拟屏退出。
 */
class TransferShareReceiverActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incomingIntent = intent
        lifecycleScope.launch {
            val count = try {
                OneStepTransferRepository.importFromIntentAsync(applicationContext, incomingIntent)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                HostLog.w("TransferShareReceiver import failed: ${t.javaClass.simpleName}")
                0
            }
            if (count > 0) {
                OneStepTransferRepository.notifyExternalShareReceived(count)
                Toast.makeText(applicationContext, "已收入 $count 项到一步中转匣", Toast.LENGTH_SHORT).show()
            }
            finishSilently()
        }
    }

    private fun finishSilently() {
        if (isFinishing) return
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
