package com.qingke.desk.onestep

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import com.qingke.desk.shell.OneStepTransferRepository

/**
 * 全透明无界面分享接收器：
 * 接收来自其他应用的「分享到 One Step」请求并收入中转匣，随后无动画静默退出，
 * 避免切回 MainActivity 任务栈导致当前虚拟屏应用退出到桌面。
 */
class TransferShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val count = OneStepTransferRepository.importFromIntent(applicationContext, intent)
        if (count > 0) {
            OneStepTransferRepository.notifyExternalShareReceived(count)
            Toast.makeText(applicationContext, "已收入 $count 项到一步中转匣", Toast.LENGTH_SHORT).show()
        }
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
