package com.qingke.desk.hosting

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 双文件轮转写入器（无 Android Framework 依赖，便于单元测试）。
 *
 * 复用 [BufferedOutputStream] 避免每行重复 open/close，写入后即时 flush；
 * 超过 [maxBytes] 时先关闭流再将 [activeFile] 轮转为 [prevFile]，再开启新 [activeFile]。
 */
internal class RotatingLogWriter(
    val activeFile: File,
    val prevFile: File,
    val maxBytes: Long = 1024L * 1024L,
) : Closeable {
    private var outStream: BufferedOutputStream? = null
    private var currentBytes: Long = 0L

    @Synchronized
    fun appendLine(line: String) {
        val bytes = line.toByteArray(Charsets.UTF_8)
        if (outStream != null && !activeFile.exists()) {
            closeStreamLocked()
        }
        val existingBytes = if (outStream != null) {
            currentBytes
        } else if (activeFile.exists()) {
            activeFile.length()
        } else {
            0L
        }
        if (activeFile.exists() && existingBytes + bytes.size > maxBytes) {
            closeStreamLocked()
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
        val stream = ensureStreamLocked()
        stream.write(bytes)
        stream.flush()
        currentBytes += bytes.size
    }

    @Synchronized
    fun orderedExistingFiles(): List<File> {
        runCatching { outStream?.flush() }
        return listOf(prevFile, activeFile).filter { it.exists() && it.length() > 0L }
    }

    @Synchronized
    fun clear() {
        closeStreamLocked()
        runCatching { activeFile.delete() }
        runCatching { prevFile.delete() }
    }

    @Synchronized
    override fun close() {
        closeStreamLocked()
    }

    private fun ensureStreamLocked(): BufferedOutputStream {
        outStream?.let { return it }
        activeFile.parentFile?.mkdirs()
        currentBytes = if (activeFile.exists()) activeFile.length() else 0L
        return BufferedOutputStream(FileOutputStream(activeFile, true), 4096).also {
            outStream = it
        }
    }

    private fun closeStreamLocked() {
        val stream = outStream
        outStream = null
        currentBytes = 0L
        if (stream != null) {
            runCatching { stream.flush() }
            runCatching { stream.close() }
        }
    }
}

/**
 * :hosting 与 :app 共用的诊断日志出口。
 *
 * - 常规信息输出到 Logcat（[d] 在 Release 且未开启落盘时短路以减少热路径开销）；
 * - 落盘开关 [isFileLoggingEnabled] 默认关闭，开启后在应用私有目录 `filesDir/hosting` 下双文件轮转落盘，
 *   并在工作区设置中支持一键脱敏导出/分享。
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
    private var initialized: Boolean = false

    @Volatile
    private var rootDir: File? = null

    @Volatile
    private var writer: RotatingLogWriter? = null

    @Volatile
    var isFileLoggingEnabled: Boolean = false
        private set

    fun init(context: Context) {
        if (initialized && writer != null && rootDir != null) return
        val appCtx = context.applicationContext
        val dir = File(appCtx.filesDir, DIR_NAME)
        rootDir = dir
        if (writer == null) {
            writer = RotatingLogWriter(
                activeFile = File(dir, FILE_NAME),
                prevFile = File(dir, PREV_FILE_NAME),
                maxBytes = MAX_BYTES,
            )
        }
        initialized = true
        // 避免在 Application/Activity.onCreate 主线程同步读写磁盘与 mkdirs，延迟到日志写线程初始化开关并清理旧外部目录遗留
        writerExecutor.execute {
            runCatching {
                val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                isFileLoggingEnabled = prefs.getBoolean(KEY_FILE_LOGGING_ENABLED, false)
                if (isFileLoggingEnabled) {
                    dir.mkdirs()
                }
                cleanupLegacyExternalLogs(appCtx)
            }.onFailure {
                Log.w(TAG, "async log init failed: ${it.javaClass.simpleName}")
            }
        }
    }

    private fun cleanupLegacyExternalLogs(appCtx: Context) {
        runCatching {
            val legacyExt = appCtx.getExternalFilesDir(null)?.let { File(it, DIR_NAME) }
            if (legacyExt != null && legacyExt.exists() && legacyExt.canonicalPath != rootDir?.canonicalPath) {
                legacyExt.deleteRecursively()
            }
        }
    }

    fun setFileLoggingEnabled(context: Context, enabled: Boolean): Boolean {
        init(context)
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit { putBoolean(KEY_FILE_LOGGING_ENABLED, enabled) }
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
            writerExecutor.execute { runCatching { writer?.close() } }
        }
        return enabled
    }

    fun d(message: String) {
        if (!BuildConfig.DEBUG && !isFileLoggingEnabled) return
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
        val base = rootDir ?: File(context.applicationContext.filesDir, DIR_NAME)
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
        val appCtx = context.applicationContext
        val snapDir = snapshotsDir(appCtx)
        runCatching {
            writerExecutor.submit {
                writer?.clear()
                snapDir.listFiles()?.forEach { runCatching { it.delete() } }
                cleanupLegacyExternalLogs(appCtx)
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
