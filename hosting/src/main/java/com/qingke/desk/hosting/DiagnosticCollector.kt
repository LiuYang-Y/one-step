package com.qingke.desk.hosting

import android.content.Context
import android.os.Build
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 诊断文本脱敏器（纯 Kotlin，便于 JVM 单元测试）。
 *
 * 在快照落盘与 Zip 导出前移除一次性令牌、UUID、6 位配对码以及 Intent URI 查询参数。
 */
internal object DiagnosticRedactor {
    private val TOKEN_KV_REGEX = Regex("""(?i)\b(token|auth|secret|password|passwd|apikey|api_key|bearer)\s*[=:]\s*([^\s,;&"'}\]]+)""")
    private val UUID_REGEX = Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""")
    private val PAIRING_CODE_REGEX = Regex("""(?i)(pairing[_\s-]*code|pair(?:ing)?|配对码)\s*[:=：]?\s*(\d{3}[\s-]?\d{3})\b""")
    private val INTENT_DAT_QUERY_REGEX = Regex("""(\bdat=[^\s}?]+)\?[^\s}]+""")
    private val EXTRAS_KV_REGEX = Regex("""(?i)\b(android\.intent\.extra\.TEXT|EXTRA_TEXT|clipboard|cookie)\s*[=:]\s*([^\r\n}]+)""")

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var out = TOKEN_KV_REGEX.replace(text) { m -> "${m.groupValues[1]}=[REDACTED]" }
        out = UUID_REGEX.replace(out, "[REDACTED_UUID]")
        out = PAIRING_CODE_REGEX.replace(out) { m -> "${m.groupValues[1]}=[REDACTED_CODE]" }
        out = INTENT_DAT_QUERY_REGEX.replace(out) { m -> "${m.groupValues[1]}?[REDACTED]" }
        out = EXTRAS_KV_REGEX.replace(out) { m -> "${m.groupValues[1]}=[REDACTED]" }
        return out
    }
}

data class SnapshotCaptureResult(
    val file: File,
    val shellUsed: Boolean,
    val focusBrief: String,
    val totalSnapshots: Int,
)

data class DiagnosticUiContext(
    val shizukuStatus: String,
    val isPortraitMode: Boolean,
    val mainSlotLabel: String?,
    val showingLauncherInMain: Boolean,
    val mainFullscreen: Boolean,
    val hasOverlay: Boolean,
    val edgeIndexActive: Boolean,
    val activityHasWindowFocus: Boolean,
    val appVersionName: String,
    val appVersionCode: Long,
    val isDebugBuild: Boolean,
)

/**
 * 诊断现场抓拍、摘要生成与本地 Zip 打包工具。
 */
object DiagnosticCollector {

    private const val MAX_SNAPSHOTS = 10
    private const val MAX_EXPORT_ZIPS = 3
    private const val RETENTION_MS = 7L * 24L * 60L * 60L * 1000L
    private const val SELF_LOGCAT_MAX_CHARS = 128_000
    private const val SELF_LOGCAT_TIMEOUT_MS = 3_000L
    private val fileTimeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.ROOT)
    private val zipTimeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)
    private val headerTimeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)

    private const val CMD_LOGCAT_WHITELIST =
        "/system/bin/logcat -d -v threadtime -t 1200 -s HostShellService:V DeskHosting:V InputDispatcher:V InputTransport:V InputReader:V WindowManager:V ActivityTaskManager:V DisplayManager:V DisplayManagerService:V InputMethodManagerService:V *:S"
    private const val CMD_DUMPSYS_WINDOW_DISPLAYS = "/system/bin/dumpsys window displays"
    private const val CMD_DUMPSYS_WINDOW_WINDOWS =
        "/system/bin/dumpsys window windows | grep -E 'Window #|Display:|displayId|mCurrentFocus|mFocusedApp|mIme|mInputMethod|mHasSurface|mViewVisibility|isOnScreen|ty=|fl=|TouchableRegion|Frames:'"
    private const val CMD_DUMPSYS_WINDOW_WINDOWS_FALLBACK = "/system/bin/dumpsys window windows"
    private const val CMD_DUMPSYS_DISPLAY =
        "/system/bin/dumpsys display | grep -E 'DisplayDevice|DisplayDeviceInfo|Logical Display|Display #|mDisplayId|mState|flags=|uniqueId|DeskTerminal|VirtualDisplay|mCurrentLayerStack|touch|focus'"
    private const val CMD_DUMPSYS_DISPLAY_FALLBACK = "/system/bin/dumpsys display"
    private const val CMD_DUMPSYS_INPUT = "/system/bin/dumpsys input | sed -n '/Input Dispatcher State/,\$p'"
    private const val CMD_DUMPSYS_INPUT_FALLBACK = "/system/bin/dumpsys input"
    private const val CMD_DUMPSYS_ACTIVITIES =
        "/system/bin/dumpsys activity activities | grep -E 'Display #|Task\\{|topResumedActivity|mResumedActivity|mFocusedDisplay|ResumedActivity'"
    private const val CMD_EMBEDDED_SHELL_BOOT_LOG =
        "/system/bin/tail -c 32768 /data/local/tmp/onestep_shell.log 2>/dev/null"

    suspend fun captureAndSaveSnapshot(
        context: Context,
        trigger: String,
        uiContext: DiagnosticUiContext,
        vdController: VdHostController,
    ): SnapshotCaptureResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val snapDir = HostLog.snapshotsDir(appCtx)
        val safeTrigger = trigger.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val fileName = "snapshot_${fileTimeFormat.format(LocalDateTime.now())}_$safeTrigger.txt"
        val outFile = File(snapDir, fileName)

        val shellReady = vdController.isShellReady()
        val bundle = collectLiveSystemBundle(uiContext, vdController, shellReady)
        outFile.writeText(DiagnosticRedactor.redact(bundle.fullText), Charsets.UTF_8)

        pruneStaleFiles(snapDir, ".txt")
        val allSnapshots = HostLog.snapshotFiles(appCtx)
        if (allSnapshots.size > MAX_SNAPSHOTS) {
            allSnapshots.take(allSnapshots.size - MAX_SNAPSHOTS).forEach { old ->
                runCatching { old.delete() }
            }
        }
        val finalCount = HostLog.snapshotFiles(appCtx).size
        HostLog.event(
            "DIAG",
            "snapshot saved file=${outFile.name} trigger=$trigger shell=$shellReady total=$finalCount focus=[${bundle.focusBrief.replace('\n', ';')}]",
        )
        SnapshotCaptureResult(
            file = outFile,
            shellUsed = shellReady,
            focusBrief = bundle.focusBrief,
            totalSnapshots = finalCount,
        )
    }

    suspend fun buildSummaryText(
        context: Context,
        uiContext: DiagnosticUiContext,
        vdController: VdHostController,
    ): String = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val shellReady = vdController.isShellReady()
        val snapshots = HostLog.snapshotFiles(appCtx)
        val logFiles = HostLog.collectLogFiles(appCtx)
        val shellRing = if (shellReady) vdController.dumpShellDiagnosticLog().orEmpty() else ""

        val keyLines = ArrayDeque<String>(32)
        for (file in logFiles) {
            runCatching {
                file.useLines(Charsets.UTF_8) { seq ->
                    seq.forEach { line ->
                        val isKey = line.contains(" W ") ||
                            line.contains(" E ") ||
                            line.contains("DROPPED") ||
                            line.contains("BLOCKED") ||
                            line.contains("res=false") ||
                            line.contains("note=") ||
                            line.contains("containment") ||
                            line.contains("createVirtualDisplay") ||
                            line.contains("[ACT_FOCUS]") ||
                            line.contains("[DIAG]")
                        if (isKey) {
                            if (keyLines.size >= 30) keyLines.removeFirst()
                            keyLines.addLast(line)
                        }
                    }
                }
            }
        }

        val shellTail = if (shellRing.isNotBlank()) {
            shellRing.lineSequence().toList().takeLast(20).joinToString("\n")
        } else {
            "(shell ring empty or unavailable)"
        }

        val lastSnapshotBrief = snapshots.lastOrNull()?.let { f ->
            runCatching {
                f.useLines(Charsets.UTF_8) { seq ->
                    seq.firstOrNull { it.startsWith("focusBrief=") } ?: "(no focusBrief)"
                }
            }.getOrNull()
        } ?: "(no snapshot)"

        DiagnosticRedactor.redact(
            buildString {
                appendLine("=== One Step 诊断摘要 ===")
                appendLine("time=${headerTimeFormat.format(LocalDateTime.now())}")
                appendLine(buildDeviceHeader(appCtx, uiContext, shellReady))
                appendLine("snapshots=${snapshots.size} lastSnapshot=${snapshots.lastOrNull()?.name ?: "none"} $lastSnapshotBrief")
                appendLine()
                appendLine("--- Active Slots ---")
                appendLine(vdController.describeActiveSlots())
                appendLine()
                appendLine("--- Recent Key App Logs (${keyLines.size}) ---")
                if (keyLines.isEmpty()) appendLine("(none)") else keyLines.forEach { appendLine(it) }
                appendLine()
                appendLine("--- Shell Ring Tail ---")
                appendLine(shellTail)
            },
        )
    }

    suspend fun exportDiagnosticZip(
        context: Context,
        uiContext: DiagnosticUiContext,
        vdController: VdHostController,
    ): File = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val exportDir = File(appCtx.cacheDir, "diagnostic_exports").apply { mkdirs() }
        pruneStaleFiles(exportDir, ".zip")
        pruneStaleFiles(HostLog.snapshotsDir(appCtx), ".txt")

        val existingZips = exportDir.listFiles { f -> f.isFile && f.name.endsWith(".zip") }
            ?.sortedBy { it.name }
            .orEmpty()
        if (existingZips.size >= MAX_EXPORT_ZIPS) {
            existingZips.take(existingZips.size - MAX_EXPORT_ZIPS + 1).forEach { runCatching { it.delete() } }
        }

        val zipFile = File(exportDir, "onestep-diag-${zipTimeFormat.format(LocalDateTime.now())}.zip")
        val summary = buildSummaryText(appCtx, uiContext, vdController)
        val logFiles = HostLog.collectLogFiles(appCtx)
        val shellReady = vdController.isShellReady()
        val snapshots = HostLog.snapshotFiles(appCtx)

        zipFile.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            writeRedactedTextEntry(zos, "summary.txt", summary)

            for (f in logFiles) {
                val entryName = if (f.name == "hosting.prev.log") "app_hosting.prev.log" else "app_hosting.log"
                writeRedactedFileEntry(zos, entryName, f)
            }

            if (shellReady) {
                val shellRing = vdController.dumpShellDiagnosticLog().orEmpty()
                if (shellRing.isNotBlank()) {
                    writeRedactedTextEntry(zos, "shell_ring.log", shellRing)
                }
                val bootRes = vdController.execShellBounded(CMD_EMBEDDED_SHELL_BOOT_LOG, 36_000)
                if (bootRes.stdout.isNotBlank()) {
                    writeRedactedTextEntry(zos, "embedded_shell_boot.log", bootRes.stdout)
                }
            }

            for (snap in snapshots) {
                writeRedactedFileEntry(zos, "snapshots/${snap.name}", snap)
            }

            if (snapshots.isEmpty()) {
                val live = collectLiveSystemBundle(uiContext, vdController, shellReady)
                writeRedactedTextEntry(zos, "export_live_snapshot.txt", live.fullText)
            } else if (shellReady) {
                val logcatRes = vdController.execShellBounded(CMD_LOGCAT_WHITELIST, 160_000)
                if (logcatRes.stdout.isNotBlank()) {
                    writeRedactedTextEntry(zos, "export_live_logcat.txt", logcatRes.stdout)
                }
            }
        }
        zipFile
    }

    private fun writeRedactedTextEntry(zos: ZipOutputStream, entryName: String, content: String) {
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(DiagnosticRedactor.redact(content).toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun writeRedactedFileEntry(zos: ZipOutputStream, entryName: String, file: File) {
        if (!file.exists() || !file.isFile) return
        runCatching {
            zos.putNextEntry(ZipEntry(entryName))
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    val redacted = DiagnosticRedactor.redact(line)
                    zos.write(redacted.toByteArray(Charsets.UTF_8))
                    zos.write('\n'.code)
                    line = reader.readLine()
                }
            }
            zos.closeEntry()
        }.onFailure {
            runCatching { zos.closeEntry() }
        }
    }

    private fun pruneStaleFiles(dir: File, suffix: String) {
        val cutoff = System.currentTimeMillis() - RETENTION_MS
        dir.listFiles { f -> f.isFile && f.name.endsWith(suffix) }?.forEach { file ->
            if (file.lastModified() in 1L until cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    internal fun writeEntriesToZip(targetZip: File, entries: Map<String, ByteArray>) {
        targetZip.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZip))).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }

    internal fun extractFocusBrief(windowDisplaysOut: String, inputOut: String): String {
        val picked = ArrayList<String>(6)
        for (line in windowDisplaysOut.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("mCurrentFocus=") || t.startsWith("mFocusedApp=")) {
                picked.add(t)
                if (picked.size >= 4) break
            }
        }
        for (line in inputOut.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("FocusedDisplay:") || t.startsWith("FocusedWindows:") || t.startsWith("FocusedApplications:")) {
                picked.add(t)
                if (picked.size >= 8) break
            }
        }
        return if (picked.isEmpty()) "(focus info not found)" else picked.joinToString("\n")
    }

    private data class LiveSystemBundle(
        val fullText: String,
        val focusBrief: String,
    )

    private suspend fun collectLiveSystemBundle(
        uiContext: DiagnosticUiContext,
        vdController: VdHostController,
        shellReady: Boolean,
    ): LiveSystemBundle {
        val shellRing = if (shellReady) vdController.dumpShellDiagnosticLog().orEmpty() else ""

        val winDisplays = if (shellReady) {
            vdController.execShellBounded(CMD_DUMPSYS_WINDOW_DISPLAYS, 120_000)
        } else {
            ShellResult(-1, "[DEGRADED] shell not ready", "")
        }

        val winWindows = if (shellReady) {
            val filtered = vdController.execShellBounded(CMD_DUMPSYS_WINDOW_WINDOWS, 160_000)
            if (filtered.stdout.isBlank() && !filtered.isSuccess) {
                vdController.execShellBounded(CMD_DUMPSYS_WINDOW_WINDOWS_FALLBACK, 140_000)
            } else {
                filtered
            }
        } else {
            ShellResult(-1, "[DEGRADED] shell not ready", "")
        }

        val displayDump = if (shellReady) {
            val filtered = vdController.execShellBounded(CMD_DUMPSYS_DISPLAY, 140_000)
            if (filtered.stdout.isBlank()) {
                vdController.execShellBounded(CMD_DUMPSYS_DISPLAY_FALLBACK, 140_000)
            } else {
                filtered
            }
        } else {
            ShellResult(-1, "[DEGRADED] shell not ready", "")
        }

        val inputDump = if (shellReady) {
            val filtered = vdController.execShellBounded(CMD_DUMPSYS_INPUT, 160_000)
            if (filtered.stdout.isBlank()) {
                vdController.execShellBounded(CMD_DUMPSYS_INPUT_FALLBACK, 160_000)
            } else {
                filtered
            }
        } else {
            ShellResult(-1, "[DEGRADED] shell not ready", "")
        }

        val activitiesDump = if (shellReady) {
            vdController.execShellBounded(CMD_DUMPSYS_ACTIVITIES, 80_000)
        } else {
            ShellResult(-1, "[DEGRADED] shell not ready", "")
        }

        val logcatOut = if (shellReady) {
            vdController.execShellBounded(CMD_LOGCAT_WHITELIST, 160_000).let {
                if (it.stdout.isNotBlank()) it.stdout else "[empty stdout exit=${it.exitCode} err=${it.stderr}]"
            }
        } else {
            collectSelfProcessLogcat()
        }

        val focusBrief = if (shellReady) {
            extractFocusBrief(winDisplays.stdout, inputDump.stdout)
        } else {
            "(degraded: shell not ready)"
        }

        val text = buildString {
            appendLine("=== One Step Diagnostic Snapshot ===")
            appendLine("capturedAt=${headerTimeFormat.format(LocalDateTime.now())}")
            appendLine("focusBrief=${focusBrief.replace('\n', ' ')}")
            appendLine("ui.shizuku=${uiContext.shizukuStatus} portrait=${uiContext.isPortraitMode} mainSlot=${uiContext.mainSlotLabel ?: "none"} showingLauncher=${uiContext.showingLauncherInMain} fullscreen=${uiContext.mainFullscreen} hasOverlay=${uiContext.hasOverlay} edgeIndex=${uiContext.edgeIndexActive} winFocus=${uiContext.activityHasWindowFocus}")
            appendLine("app.version=${uiContext.appVersionName}(${uiContext.appVersionCode}) debug=${uiContext.isDebugBuild} shellReady=$shellReady")
            appendLine("device=${Build.MANUFACTURER}/${Build.BRAND}/${Build.MODEL} android=${Build.VERSION.RELEASE}(SDK ${Build.VERSION.SDK_INT}) patch=${Build.VERSION.SECURITY_PATCH} fp=${Build.FINGERPRINT}")
            appendLine()
            appendLine("--- Active Slots ---")
            appendLine(vdController.describeActiveSlots())
            appendLine()
            appendLine("--- Focus Brief ---")
            appendLine(focusBrief)
            appendLine()
            appendLine("--- HostShellService Ring Log ---")
            appendLine(if (shellRing.isBlank()) "(empty or unavailable)" else shellRing)
            appendLine()
            appendSection("dumpsys window displays", winDisplays)
            appendSection("dumpsys window windows", winWindows)
            appendSection("dumpsys display", displayDump)
            appendSection("dumpsys input", inputDump)
            appendSection("dumpsys activity activities", activitiesDump)
            appendLine("=== logcat ===")
            appendLine(logcatOut)
        }

        return LiveSystemBundle(fullText = text, focusBrief = focusBrief)
    }

    private fun StringBuilder.appendSection(title: String, res: ShellResult) {
        appendLine("=== $title (exit=${res.exitCode}) ===")
        if (res.stdout.isNotBlank()) appendLine(res.stdout)
        if (res.stderr.isNotBlank()) appendLine("[stderr] ${res.stderr}")
        appendLine()
    }

    private fun buildDeviceHeader(context: Context, uiContext: DiagnosticUiContext, shellReady: Boolean): String {
        val dm = context.resources.displayMetrics
        return "device=${Build.MANUFACTURER}/${Build.MODEL} android=${Build.VERSION.RELEASE}(SDK ${Build.VERSION.SDK_INT}) screen=${dm.widthPixels}x${dm.heightPixels}@${dm.densityDpi} app=${uiContext.appVersionName}(${uiContext.appVersionCode}) debug=${uiContext.isDebugBuild} shizuku=${uiContext.shizukuStatus} shellReady=$shellReady"
    }

    private fun collectSelfProcessLogcat(): String {
        var proc: java.lang.Process? = null
        return try {
            proc = ProcessBuilder(
                "/system/bin/logcat",
                "-d",
                "-v",
                "threadtime",
                "-t",
                "400",
                "--pid=${Process.myPid()}",
            ).redirectErrorStream(true).start()
            val sb = StringBuilder()
            val readerThread = Thread(
                {
                    runCatching {
                        proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                            val buf = CharArray(4096)
                            while (sb.length < SELF_LOGCAT_MAX_CHARS) {
                                val n = reader.read(buf)
                                if (n <= 0) break
                                val remain = SELF_LOGCAT_MAX_CHARS - sb.length
                                sb.append(buf, 0, minOf(n, remain))
                            }
                        }
                    }
                },
                "diag-self-logcat",
            ).apply {
                isDaemon = true
                start()
            }
            val exited = proc.waitFor(SELF_LOGCAT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!exited) {
                proc.destroyForcibly()
                runCatching { proc.inputStream.close() }
            }
            readerThread.join(500L)
            "[DEGRADED self-pid logcat]\n$sb"
        } catch (t: Throwable) {
            "[DEGRADED self-pid logcat failed: ${t.javaClass.simpleName}: ${t.message}]"
        } finally {
            runCatching { proc?.destroyForcibly() }
        }
    }
}
