package com.qingke.desk.hosting

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 双文件轮转写入器（无 Android Framework 依赖，便于单元测试）。
 *
 * 超过 [maxBytes] 时将 [activeFile] 轮转为 [prevFile]，再开启新 [activeFile]，
 * 保证至少保留最近两段完整日志，避免单文件覆写截断丢失复现前文。
 */
internal class RotatingLogWriter(
    val activeFile: File,
    val prevFile: File,
    val maxBytes: Long = 1024L * 1024L,
) {
    fun appendLine(line: String) {
        val bytesLen = line.toByteArray(Charsets.UTF_8).size
        activeFile.parentFile?.mkdirs()
        if (activeFile.exists() && activeFile.length() + bytesLen > maxBytes) {
            if (prevFile.exists()) {
                prevFile.delete()
            }
            if (!activeFile.renameTo(prevFile)) {
                runCatching {
                    activeFile.copyTo(prevFile, overwrite = true)
                    activeFile.delete()
                }
            }
        }
        activeFile.appendText(line, Charsets.UTF_8)
    }

    fun orderedExistingFiles(): List<File> =
        listOf(prevFile, activeFile).filter { it.exists() && it.length() > 0L }

    fun clear() {
        runCatching { activeFile.delete() }
        runCatching { prevFile.delete() }
    }
}

/**
 * :hosting 与 :app 共用的诊断日志出口。
 *
 * - 常规信息始终输出到 Logcat；
 * - 落盘开关 [isFileLoggingEnabled] 默认关闭，开启后在任意构建（含 Release）下以双文件轮转落盘，
 *   并在工作区设置中支持一键导出/分享。
 */
object HostLog {

    private const val TAG = "DeskHosting"
    private const val PREF_NAME = "onestep_diag_prefs"
    private const val KEY_FILE_LOGGING_ENABLED = "file_logging_enabled"
    private const val DIR_NAME = "hosting"
    private const val SNAPSHOTS_DIR_NAME = "snapshots"
    private const val FILE_NAME = "hosting.log"
    private const val PREV_FILE_NAME = "hosting.prev.log"
    private const val MAX_BYTES = 1024L * 1024L

    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private val writerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "host-log-writer").apply { isDaemon = true }
    }

    @Volatile
    private var rootDir: File? = null

    @Volatile
    private var writer: RotatingLogWriter? = null

    @Volatile
    var isFileLoggingEnabled: Boolean = false
        private set

    fun init(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        isFileLoggingEnabled = prefs.getBoolean(KEY_FILE_LOGGING_ENABLED, false)
        if (writer != null && rootDir != null) return
        runCatching {
            val baseDir = appCtx.getExternalFilesDir(null) ?: appCtx.filesDir
            val dir = File(baseDir, DIR_NAME).apply { mkdirs() }
            rootDir = dir
            writer = RotatingLogWriter(
                activeFile = File(dir, FILE_NAME),
                prevFile = File(dir, PREV_FILE_NAME),
                maxBytes = MAX_BYTES,
            )
        }.onFailure {
            Log.w(TAG, "log file unavailable: ${it.javaClass.simpleName}")
            writer = null
        }
    }

    fun setFileLoggingEnabled(context: Context, enabled: Boolean): Boolean {
        init(context)
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_FILE_LOGGING_ENABLED, enabled).apply()
        if (enabled) {
            isFileLoggingEnabled = true
            append(
                "I",
                "[DIAG] logging ENABLED | model=${Build.MANUFACTURER}/${Build.MODEL} sdk=${Build.VERSION.SDK_INT}(${Build.VERSION.RELEASE}) at=${timeFormat.format(LocalDateTime.now())}",
            )
        } else {
            if (isFileLoggingEnabled) {
                append("I", "[DIAG] logging DISABLED at=${timeFormat.format(LocalDateTime.now())}")
            }
            isFileLoggingEnabled = false
        }
        return enabled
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

    /**
     * 诊断专用结构化事件：仅在 [isFileLoggingEnabled] 为 true 时输出，关闭时零开销短路。
     */
    fun event(category: String, message: String) {
        if (!isFileLoggingEnabled) return
        val formatted = "[$category] $message"
        Log.i(TAG, formatted)
        append("I", formatted)
    }

    fun flushBlocking(timeoutMs: Long = 1500L) {
        runCatching {
            writerExecutor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }

    fun collectLogFiles(context: Context): List<File> {
        init(context)
        flushBlocking()
        return writer?.orderedExistingFiles().orEmpty()
    }

    fun snapshotsDir(context: Context): File {
        init(context)
        val base = rootDir ?: File(context.applicationContext.getExternalFilesDir(null) ?: context.applicationContext.filesDir, DIR_NAME)
        return File(base, SNAPSHOTS_DIR_NAME).apply { mkdirs() }
    }

    fun snapshotFiles(context: Context): List<File> {
        val dir = snapshotsDir(context)
        return dir.listFiles { file -> file.isFile && file.name.endsWith(".txt") }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    fun clearAll(context: Context) {
        init(context)
        val snapDir = snapshotsDir(context)
        runCatching {
            writerExecutor.submit {
                writer?.clear()
                snapDir.listFiles()?.forEach { runCatching { it.delete() } }
            }.get(1500L, TimeUnit.MILLISECONDS)
        }
    }

    private fun append(level: String, message: String) {
        if (!isFileLoggingEnabled) return
        val logWriter = writer ?: return
        val timestamp = timeFormat.format(LocalDateTime.now())
        writerExecutor.execute {
            runCatching {
                logWriter.appendLine("$timestamp $level $message\n")
            }
        }
    }
}
