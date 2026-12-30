package com.qingke.desk.onestep

import com.qingke.desk.hosting.ShellCommandSecurity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

internal data class CapturedNativeTask(
    val packageName: String,
    val activityName: String,
    val userId: Int = 0,
    val label: String,
) {
    val appKey: String get() = if (userId == 0) packageName else "$packageName@$userId"
}

internal sealed interface Mode2LaunchCommand {
    /** 打开单个应用（桌面侧滑进图 2，或从原生微信点「仅收容进图 2」）。 */
    data class OpenSingle(
        val packageName: String,
        val activityName: String,
        val userId: Int = 0,
        val label: String,
        val adoptFromDefaultDisplay: Boolean = false,
    ) : Mode2LaunchCommand

    /** 王牌路径：原生微信内侧滑选抖音 -> 一步无损迁入原生微信并追加目标应用直达图 3 双窗。 */
    data class SplitNativePair(
        val nativeTask: CapturedNativeTask,
        val addedPackage: String,
        val addedActivity: String,
        val addedUserId: Int = 0,
        val addedLabel: String,
    ) : Mode2LaunchCommand

    /** 一键恢复后台挂起的多窗会话。 */
    data object RestoreSession : Mode2LaunchCommand

    /** 展开全量 A-Z 应用索引（若当时携带了原生前台应用，选完后同样一步双窗）。 */
    data class OpenAllAppsIndex(
        val pairWithNativeTask: CapturedNativeTask? = null,
    ) : Mode2LaunchCommand

    /** 打开模式选择与控制中心。 */
    data object OpenControlHub : Mode2LaunchCommand

    /** 打开 Shizuku / 无线调试重连引导页（断连降级胶囊直达）。 */
    data object OpenShizukuGuide : Mode2LaunchCommand

    /** 一键启动指定已保存的模式二多窗组合预设。 */
    data class LaunchComboPreset(
        val presetId: String,
    ) : Mode2LaunchCommand
}

/**
 * 进程内高熵一次性令牌通道 + 后台会话摘要仓库：
 * 连接桌面外悬浮抽屉（[CornerQuickTriggerService]）与舞台宿主（[MainActivity]）。
 */
internal object Mode2LaunchBridge {
    const val EXTRA_MODE2_NONCE = "onestep_mode2_nonce"
    private val TOKEN_TTL_NS = TimeUnit.SECONDS.toNanos(15L)
    private val lock = Any()
    private val secureRandom = SecureRandom()

    private data class PendingEntry(
        val nonce: String,
        val command: Mode2LaunchCommand,
        val expiresAtNs: Long,
    )

    private var pending: PendingEntry? = null

    private val _suspendedSessionLabels = MutableStateFlow<List<String>>(emptyList())
    val suspendedSessionLabels: StateFlow<List<String>> = _suspendedSessionLabels.asStateFlow()

    fun updateSuspendedSessionLabels(labels: List<String>) {
        _suspendedSessionLabels.value = labels
    }

    fun issue(command: Mode2LaunchCommand): String? {
        if (!isCommandValid(command)) return null
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        synchronized(lock) {
            pending = PendingEntry(
                nonce = nonce,
                command = command,
                expiresAtNs = System.nanoTime() + TOKEN_TTL_NS,
            )
        }
        return nonce
    }

    fun consume(nonce: String?): Mode2LaunchCommand? {
        if (nonce.isNullOrBlank()) return null
        synchronized(lock) {
            val cur = pending ?: return null
            pending = null
            if (System.nanoTime() > cur.expiresAtNs) return null
            if (cur.nonce != nonce) return null
            return cur.command
        }
    }

    fun clear() {
        synchronized(lock) { pending = null }
    }

    private fun isCommandValid(cmd: Mode2LaunchCommand): Boolean = when (cmd) {
        is Mode2LaunchCommand.OpenSingle ->
            ShellCommandSecurity.isValidPackageName(cmd.packageName) &&
                ShellCommandSecurity.isValidActivityName(cmd.activityName)
        is Mode2LaunchCommand.SplitNativePair ->
            ShellCommandSecurity.isValidPackageName(cmd.nativeTask.packageName) &&
                ShellCommandSecurity.isValidActivityName(cmd.nativeTask.activityName) &&
                ShellCommandSecurity.isValidPackageName(cmd.addedPackage) &&
                ShellCommandSecurity.isValidActivityName(cmd.addedActivity)
        is Mode2LaunchCommand.OpenAllAppsIndex -> {
            val native = cmd.pairWithNativeTask
            native == null || (
                ShellCommandSecurity.isValidPackageName(native.packageName) &&
                    ShellCommandSecurity.isValidActivityName(native.activityName)
                )
        }
        Mode2LaunchCommand.RestoreSession,
        Mode2LaunchCommand.OpenControlHub,
        Mode2LaunchCommand.OpenShizukuGuide,
        -> true
        is Mode2LaunchCommand.LaunchComboPreset -> cmd.presetId.isNotBlank() && cmd.presetId.length <= 128
    }
}
