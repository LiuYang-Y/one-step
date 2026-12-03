package com.qingke.desk.hosting

import android.content.Context
import android.util.Log
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/**
 * :hosting 的日志出口。
 *
 * **为什么除了 Logcat 还要写文件**：部分测试设备的 `adb logcat` 输出受限，
 * 调试日志不易捞出。所以把日志同时落到应用的外部私有目录，方便取证。
 *
 * **为什么只在 debug 构建落盘**：写文件是调试手段，不是功能。
 * [BuildConfig.DEBUG] 在 release 里恒为 false，整段分支会被编译期剔除，
 * 正式包不会在用户的存储里留下任何日志。
 *
 * 取日志：
 *   adb pull /sdcard/Android/data/com.qingke.onestep/files/hosting/hosting.log
 */
object HostLog {

    private const val TAG = "DeskHosting"
    private const val DIR_NAME = "hosting"
    private const val FILE_NAME = "hosting.log"

    /** 单文件上限，超过就从头覆写。真机实验一轮几十 KB 足够，不搞滚动归档。 */
    private const val MAX_BYTES = 512 * 1024

    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)
    private val writerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "host-log-writer").apply { isDaemon = true }
    }

    @Volatile
    private var logFile: File? = null

    fun init(context: Context) {
        if (!BuildConfig.DEBUG) return
        runCatching {
            val dir = File(context.getExternalFilesDir(null), DIR_NAME).apply { mkdirs() }
            logFile = File(dir, FILE_NAME)
        }.onFailure {
            Log.w(TAG, "log file unavailable: ${it.javaClass.simpleName}")
            logFile = null
        }
    }

    fun d(message: String) {
        Log.d(TAG, message)
        append("D", message)
    }

    fun i(message: String) {
        Log.i(TAG, message)
        append("I", message)
    }

    fun w(message: String) {
        Log.w(TAG, message)
        append("W", message)
    }

    fun e(message: String, throwable: Throwable? = null) {
        Log.e(TAG, message, throwable)
        append("E", message + (throwable?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: ""))
    }

    private fun append(level: String, message: String) {
        if (!BuildConfig.DEBUG) return
        val file = logFile ?: return
        val timestamp = timeFormat.format(LocalTime.now())
        writerExecutor.execute {
            runCatching {
                val line = "$timestamp $level $message\n"
                if (file.exists() && file.length() > MAX_BYTES) {
                    file.writeText(line)
                } else {
                    file.appendText(line)
                }
            }
        }
    }
}
