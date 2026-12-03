package com.qingke.desk.hosting.adb

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.qingke.desk.hosting.EmbeddedShellBridge
import com.qingke.desk.hosting.EmbeddedShellMain
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.hosting.ShizukuGate
import com.qingke.desk.hosting.ShizukuStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface AutoSetupState {
    data object Idle : AutoSetupState
    data object Checking : AutoSetupState
    data object Connecting : AutoSetupState
    data class NeedWirelessDebug(val detail: String) : AutoSetupState
    data class NeedPairing(
        val pairingPort: Int?,
        val connectPort: Int?,
        val hint: String,
    ) : AutoSetupState
    data object Pairing : AutoSetupState
    data object StartingService : AutoSetupState
    data object WaitingExternalAuth : AutoSetupState
    data class Success(val modeLabel: String) : AutoSetupState
    data class Failed(val message: String) : AutoSetupState
}

/**
 * 内置无线调试自动化配置编排器（仅在用户点击「一键自动配置」或进入引导页时触发）。
 *
 * 优先复用已就绪的外部 Shizuku；否则在 Android 11+ 设备上通过 `libadb-android`
 * 完成无线调试配对/连接，并以 UID 2000（shell）自启 [com.qingke.desk.hosting.HostShellService]，
 * 实现完全免装 Shizuku 应用。
 */
class ShizukuAutoSetup(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val discovery = WirelessAdbDiscovery(appContext)

    private val _state = MutableStateFlow<AutoSetupState>(AutoSetupState.Idle)
    val state: StateFlow<AutoSetupState> = _state.asStateFlow()

    private val _a11yEnabled = MutableStateFlow(AdbPairingAccessibilityService.isEnabled(appContext))
    val a11yEnabled: StateFlow<Boolean> = _a11yEnabled.asStateFlow()

    val ports: StateFlow<WirelessDebugPorts> = discovery.ports

    private var activeJob: Job? = null

    init {
        AdbPairingReplyReceiver.activeCallback = { code ->
            submitPairingCode(code, manualPort = null)
        }
        AdbPairingAccessibilityService.onPairingDetected = { code, port ->
            submitPairingCode(code, manualPort = port)
        }
    }

    fun refreshA11yStatus() {
        _a11yEnabled.value = AdbPairingAccessibilityService.isEnabled(appContext)
    }

    fun armAutoNavigationToPairing(): Boolean {
        refreshA11yStatus()
        if (!_a11yEnabled.value) return false
        AdbPairingAccessibilityService.armAutoNavigation()
        return true
    }

    fun startAutoSetup() {
        AdbPairingAccessibilityService.isCaptureArmed = false
        activeJob?.cancel()
        activeJob = scope.launch {
            _state.value = AutoSetupState.Checking

            val currentStatus = ShizukuGate.status(appContext)
            if (currentStatus == ShizukuStatus.READY) {
                _state.value = AutoSetupState.Success(ShizukuGate.describeIdentity())
                return@launch
            }
            if (currentStatus == ShizukuStatus.NOT_AUTHORIZED) {
                ShizukuGate.requestPermission()
                _state.value = AutoSetupState.WaitingExternalAuth
                return@launch
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                _state.value = AutoSetupState.Failed(
                    "内置免装配置需要 Android 11 及以上系统，请切换下方「手动 Shizuku 引导」。",
                )
                return@launch
            }

            discovery.start()
            _state.value = AutoSetupState.Connecting

            val manager = runCatching { LocalAdbConnectionManager.getInstance(appContext) }
                .getOrElse { t ->
                    HostLog.e("LocalAdbConnectionManager init failed", t)
                    _state.value = AutoSetupState.Failed("初始化本机 ADB 组件失败：${t.message ?: t.javaClass.simpleName}")
                    return@launch
                }

            val connected = runCatching {
                manager.autoConnectLocal(appContext, AUTO_CONNECT_TIMEOUT_MS)
            }.getOrElse { t ->
                HostLog.w("autoConnectLocal failed: ${t.javaClass.simpleName}: ${t.message}")
                false
            }

            if (connected) {
                launchEmbeddedShellService(manager)
                return@launch
            }

            // 等待 mDNS 发现无线调试端口，区分「未开无线调试」与「尚未配对」
            delay(1_200L)
            val discovered = discovery.ports.value
            if (discovered.connectPort == null && discovered.pairingPort == null) {
                _state.value = AutoSetupState.NeedWirelessDebug(
                    "未检测到本机无线调试服务。请先连接 Wi-Fi，并在「设置 → 开发者选项 → 无线调试」打开开关。",
                )
            } else {
                showPairingNotification()
                AdbPairingAccessibilityService.resetDebounce()
                AdbPairingAccessibilityService.isCaptureArmed = true
                _state.value = AutoSetupState.NeedPairing(
                    pairingPort = discovered.pairingPort,
                    connectPort = discovered.connectPort,
                    hint = "请在「无线调试 → 使用配对码配对设备」查看 6 位配对码并填入下方（也可直接在通知栏回复）。",
                )
            }
        }
    }

    fun submitPairingCode(code: String, manualPort: Int? = null) {
        val cleanCode = code.trim()
        if (cleanCode.length != 6 || !cleanCode.all { it.isDigit() }) {
            _state.value = AutoSetupState.Failed("请输入 6 位数字配对码")
            return
        }

        AdbPairingAccessibilityService.isCaptureArmed = false
        activeJob?.cancel()
        activeJob = scope.launch {
            discovery.start()
            _state.value = AutoSetupState.Pairing

            val port = manualPort ?: discovery.ports.value.pairingPort
            if (port == null || port <= 0) {
                _state.value = AutoSetupState.NeedPairing(
                    pairingPort = null,
                    connectPort = discovery.ports.value.connectPort,
                    hint = "尚未自动发现配对端口，请确认已打开「使用配对码配对设备」弹窗，或手动填写端口号。",
                )
                return@launch
            }

            val manager = runCatching { LocalAdbConnectionManager.getInstance(appContext) }
                .getOrElse { t ->
                    _state.value = AutoSetupState.Failed("初始化 ADB 失败：${t.message}")
                    return@launch
                }

            val host = discovery.ports.value.pairingHost ?: "127.0.0.1"
            val paired = runCatching {
                manager.pairLocal(host, port, cleanCode)
            }.getOrElse { t ->
                HostLog.w("pairLocal($host:$port) failed: ${t.javaClass.simpleName}: ${t.message}")
                false
            }

            if (!paired) {
                _state.value = AutoSetupState.Failed("无线调试配对失败，请确认配对码未过期且端口正确后重试。")
                return@launch
            }

            cancelPairingNotification()
            _state.value = AutoSetupState.Connecting

            val connectPort = discovery.ports.value.connectPort
            val connectHost = discovery.ports.value.connectHost ?: "127.0.0.1"
            val connected = runCatching {
                if (connectPort != null && connectPort > 0) {
                    manager.connectLocal(connectHost, connectPort)
                } else {
                    manager.autoConnectLocal(appContext, AUTO_CONNECT_TIMEOUT_MS)
                }
            }.getOrElse { t ->
                HostLog.w("connect after pair failed: ${t.message}")
                false
            }

            if (!connected) {
                _state.value = AutoSetupState.Failed("配对成功但连接本机 ADB 失败，请点击重试。")
                return@launch
            }

            launchEmbeddedShellService(manager)
        }
    }

    private suspend fun launchEmbeddedShellService(manager: LocalAdbConnectionManager) {
        _state.value = AutoSetupState.StartingService
        val token = EmbeddedShellBridge.prepareLaunchToken()
        val pkg = appContext.packageName
        val authority = "$pkg.embedded_shell"
        val apkPath = appContext.applicationInfo.sourceDir
        val mainClass = EmbeddedShellMain::class.java.name
        val logPath = "/data/local/tmp/onestep_shell.log"

        val cmd = "rm -f '$logPath'; " +
            "(CLASSPATH='$apkPath' setsid app_process /system/bin $mainClass '$pkg' '$authority' '$token' >'$logPath' 2>&1 </dev/null &) 2>/dev/null || " +
            "(CLASSPATH='$apkPath' nohup app_process /system/bin $mainClass '$pkg' '$authority' '$token' >'$logPath' 2>&1 </dev/null &); " +
            "sleep 1"
        runCatching {
            manager.execShellCommand(cmd)
        }.onFailure { t ->
            HostLog.w("execShellCommand(launch) threw: ${t.message}")
        }

        val deadline = System.currentTimeMillis() + SHELL_READY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (EmbeddedShellBridge.isAlive()) {
                _state.value = AutoSetupState.Success("内置无线调试（免 Shizuku）")
                bringAppToForeground()
                return
            }
            delay(200L)
        }

        val logTail = runCatching {
            manager.execShellCommand("tail -n 12 $logPath 2>/dev/null").trim()
        }.getOrDefault("")
        if (logTail.isNotBlank()) {
            HostLog.w("onestep_shell.log tail: $logTail")
        }
        val detail = if (logTail.isNotBlank()) "：$logTail" else ""
        _state.value = AutoSetupState.Failed("启动内置托管服务超时$detail")
    }

    private fun bringAppToForeground() {
        runCatching {
            val intent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                )
            } ?: return
            appContext.startActivity(intent)
        }
    }

    private fun showPairingNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "无线调试配对",
            NotificationManager.IMPORTANCE_HIGH,
        )
        nm.createNotificationChannel(channel)

        val remoteInput = RemoteInput.Builder(AdbPairingReplyReceiver.KEY_PAIRING_CODE)
            .setLabel("输入 6 位配对码")
            .build()

        val replyIntent = Intent(appContext, AdbPairingReplyReceiver::class.java).apply {
            action = AdbPairingReplyReceiver.ACTION_PAIRING_REPLY
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            appContext,
            1001,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val action = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "输入配对码",
            replyPendingIntent,
        ).addRemoteInput(remoteInput).build()

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("One Step 无线调试配对")
            .setContentText("查看 6 位配对码后，点此直接输入完成自动配置")
            .addAction(action)
            .setAutoCancel(true)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun cancelPairingNotification() {
        runCatching {
            appContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    fun reset() {
        activeJob?.cancel()
        AdbPairingAccessibilityService.isCaptureArmed = false
        cancelPairingNotification()
        _state.value = AutoSetupState.Idle
    }

    fun close() {
        activeJob?.cancel()
        AdbPairingAccessibilityService.isCaptureArmed = false
        AdbPairingAccessibilityService.onPairingDetected = null
        discovery.stop()
        cancelPairingNotification()
        if (AdbPairingReplyReceiver.activeCallback != null) {
            AdbPairingReplyReceiver.activeCallback = null
        }
        scope.cancel()
    }

    companion object {
        private const val AUTO_CONNECT_TIMEOUT_MS = 5_000L
        private const val SHELL_READY_TIMEOUT_MS = 8_000L
        private const val CHANNEL_ID = "onestep_adb_pairing"
        private const val NOTIFICATION_ID = 8802
    }
}
