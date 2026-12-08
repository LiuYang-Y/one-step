package com.qingke.desk.hosting.adb

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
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
        val errorMessage: String? = null,
        val connectHost: String? = null,
        val pairingHost: String? = null,
    ) : AutoSetupState
    data object Pairing : AutoSetupState
    data object StartingService : AutoSetupState
    data object WaitingExternalAuth : AutoSetupState
    data class Success(val modeLabel: String) : AutoSetupState
    data class Failed(val message: String) : AutoSetupState
}

internal data class ParsedPairingInput(
    val code: String,
    val port: Int?,
    val host: String? = null,
)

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
    private val rootPrefs by lazy {
        appContext.getSharedPreferences("onestep_root_prefs", Context.MODE_PRIVATE)
    }

    fun isRootAutoStartEnabled(): Boolean = rootPrefs.getBoolean("root_auto_start", false)

    fun setRootAutoStartEnabled(enabled: Boolean) {
        rootPrefs.edit().putBoolean("root_auto_start", enabled).apply()
    }

    fun startRootSetup(silentIfFailed: Boolean = false) {
        if (EmbeddedShellBridge.isAlive()) {
            _state.value = AutoSetupState.Success(ShizukuGate.describeIdentity())
            return
        }
        activeJob?.cancel()
        activeJob = scope.launch {
            if (!silentIfFailed) {
                _state.value = AutoSetupState.StartingService
            }
            val token = EmbeddedShellBridge.prepareLaunchToken()
            val pkg = appContext.packageName
            val authority = "$pkg.embedded_shell"
            val appInfo = appContext.applicationInfo
            val apkPaths = buildList {
                appInfo.sourceDir?.let(::add)
                appInfo.splitSourceDirs?.forEach(::add)
            }
            val mainClass = EmbeddedShellMain::class.java.name
            val userId = Process.myUserHandle().hashCode()
            val logPath = "/data/local/tmp/onestep_root_shell.log"
            val launchCmd = buildLaunchEmbeddedShellCommand(
                apkPaths = apkPaths,
                nativeLibDir = appInfo.nativeLibraryDir,
                mainClass = mainClass,
                pkg = pkg,
                authority = authority,
                token = token,
                userId = userId,
                logPath = logPath,
            )
            val script = buildRootSuInputScript(launchCmd)
            val suResult = runCatching {
                val proc = ProcessBuilder("su")
                    .redirectErrorStream(true)
                    .start()
                proc.outputStream.use { out ->
                    out.write(script.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
                val finished = proc.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                }
                val output = runCatching {
                    proc.inputStream.bufferedReader().readText().trim()
                }.getOrDefault("")
                val code = if (finished) runCatching { proc.exitValue() }.getOrDefault(-1) else -1
                code to output
            }.getOrElse { t ->
                -1 to (t.message ?: t.javaClass.simpleName)
            }

            val deadline = System.currentTimeMillis() + 8_000L
            while (System.currentTimeMillis() < deadline) {
                if (EmbeddedShellBridge.isAlive()) {
                    setRootAutoStartEnabled(true)
                    discovery.stop()
                    cancelPairingNotification()
                    _state.value = AutoSetupState.Success("内置 Root 授权（UID 0）")
                    if (!silentIfFailed) {
                        bringAppToForeground()
                    }
                    return@launch
                }
                delay(180L)
            }
            setRootAutoStartEnabled(false)
            if (!silentIfFailed) {
                val detail = suResult.second.takeIf { it.isNotBlank() }?.take(120) ?: "exit=${suResult.first}"
                _state.value = AutoSetupState.Failed("未获取到 Root 权限，请在 Magisk / KernelSU / APatch 中允许 One Step 授权（$detail）")
            }
        }
    }

    private val _state = MutableStateFlow<AutoSetupState>(AutoSetupState.Idle)
    val state: StateFlow<AutoSetupState> = _state.asStateFlow()

    private val _a11yEnabled = MutableStateFlow(false)
    val a11yEnabled: StateFlow<Boolean> = _a11yEnabled.asStateFlow()

    val ports: StateFlow<WirelessDebugPorts> = discovery.ports

    private var activeJob: Job? = null

    private val replyCallback: (String) -> Unit = { rawInput ->
        submitPairingCode(rawInput, manualPort = null, manualHost = null, fromNotification = true)
    }

    private val a11yPairingCallback: (String, Int?, String?) -> Unit = { code, port, host ->
        submitPairingCode(code, manualPort = port, manualHost = host, fromNotification = false)
    }

    init {
        AdbPairingReplyReceiver.activeCallback = replyCallback
        AdbPairingAccessibilityService.onPairingDetected = a11yPairingCallback
        scope.launch {
            refreshA11yStatus()
            discovery.ports.collect { latest ->
                when (val cur = _state.value) {
                    is AutoSetupState.NeedWirelessDebug -> {
                        if (latest.pairingPort != null || latest.connectPort != null) {
                            showPairingNotification()
                            AdbPairingAccessibilityService.resetDebounce()
                            AdbPairingAccessibilityService.isCaptureArmed = true
                            _state.value = AutoSetupState.NeedPairing(
                                pairingPort = latest.pairingPort,
                                connectPort = latest.connectPort,
                                hint = DEFAULT_PAIRING_HINT,
                                connectHost = latest.connectHost,
                                pairingHost = latest.pairingHost,
                            )
                        }
                    }

                    is AutoSetupState.NeedPairing -> {
                        val updatedPort = latest.pairingPort ?: cur.pairingPort
                        val updatedConnectPort = latest.connectPort ?: cur.connectPort
                        val updatedPairingHost = latest.pairingHost ?: cur.pairingHost
                        val updatedConnectHost = latest.connectHost ?: cur.connectHost
                        if (updatedPort != cur.pairingPort ||
                            updatedConnectPort != cur.connectPort ||
                            updatedPairingHost != cur.pairingHost ||
                            updatedConnectHost != cur.connectHost
                        ) {
                            _state.value = cur.copy(
                                pairingPort = updatedPort,
                                connectPort = updatedConnectPort,
                                pairingHost = updatedPairingHost,
                                connectHost = updatedConnectHost,
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    fun refreshA11yStatus() {
        _a11yEnabled.value = AdbPairingAccessibilityService.isEnabled(appContext)
    }

    fun startDiscovery() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            discovery.start()
        }
    }

    fun onResumeCheck() {
        refreshA11yStatus()
        val currentStatus = ShizukuGate.status(appContext)
        if (currentStatus == ShizukuStatus.READY) {
            AdbPairingAccessibilityService.disarmAll()
            cancelPairingNotification()
            _state.value = AutoSetupState.Success(ShizukuGate.describeIdentity())
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            discovery.start()
        }
    }

    fun enterManualPairing() {
        val discovered = discovery.ports.value
        showPairingNotification()
        AdbPairingAccessibilityService.resetDebounce()
        AdbPairingAccessibilityService.isCaptureArmed = true
        _state.value = AutoSetupState.NeedPairing(
            pairingPort = discovered.pairingPort,
            connectPort = discovered.connectPort,
            hint = DEFAULT_PAIRING_HINT,
            connectHost = discovered.connectHost,
            pairingHost = discovered.pairingHost,
        )
    }

    fun refreshPairingNotification() {
        if (_state.value is AutoSetupState.NeedPairing) {
            showPairingNotification()
        }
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

            val connectDeadline = System.currentTimeMillis() + DISCOVER_CONNECT_WAIT_MS
            while (discovery.ports.value.connectPort == null && System.currentTimeMillis() < connectDeadline) {
                delay(150L)
            }

            val initialPorts = discovery.ports.value
            val connectResult = if (initialPorts.connectPort != null && initialPorts.connectPort > 0) {
                manager.connectLocalDetailed(initialPorts.connectHost, initialPorts.connectPort)
            } else {
                manager.connectTlsLocal(appContext, FALLBACK_TLS_CONNECT_TIMEOUT_MS)
            }

            if (connectResult.success) {
                launchEmbeddedShellService(manager)
                return@launch
            }

            // 等待 mDNS 发现无线调试端口，区分「未开无线调试」与「尚未配对」
            val portWaitDeadline = System.currentTimeMillis() + 1_200L
            while (discovery.ports.value.connectPort == null &&
                discovery.ports.value.pairingPort == null &&
                System.currentTimeMillis() < portWaitDeadline
            ) {
                delay(150L)
            }

            val discovered = discovery.ports.value
            if (discovered.connectPort == null && discovered.pairingPort == null) {
                _state.value = AutoSetupState.NeedWirelessDebug(
                    "未检测到本机无线调试服务。请先连接 Wi-Fi，并在「设置 → 开发者选项 → 无线调试」打开开关；若已开启但网络屏蔽了扫描，可点下方手动输入配对。",
                )
            } else {
                showPairingNotification()
                AdbPairingAccessibilityService.resetDebounce()
                AdbPairingAccessibilityService.isCaptureArmed = true
                _state.value = AutoSetupState.NeedPairing(
                    pairingPort = discovered.pairingPort,
                    connectPort = discovered.connectPort,
                    hint = DEFAULT_PAIRING_HINT,
                    connectHost = discovered.connectHost,
                    pairingHost = discovered.pairingHost,
                )
            }
        }
    }

    fun submitPairingCode(
        code: String,
        manualPort: Int? = null,
        manualHost: String? = null,
        fromNotification: Boolean = false,
    ) {
        val discoveredSnapshot = discovery.ports.value
        val parsed = parsePairingInput(
            raw = code,
            fallbackPort = manualPort ?: discoveredSnapshot.pairingPort,
            fallbackHost = manualHost ?: discoveredSnapshot.pairingHost,
        )
        if (parsed == null) {
            val msg = "请输入正确的 6 位数字配对码（通知栏也可输入「端口 配对码」）"
            if (fromNotification) {
                showPairingNotification(statusTitle = "配对码格式有误", statusBody = msg, withReplyAction = true)
            }
            _state.value = AutoSetupState.NeedPairing(
                pairingPort = manualPort ?: discoveredSnapshot.pairingPort,
                connectPort = discoveredSnapshot.connectPort,
                hint = DEFAULT_PAIRING_HINT,
                errorMessage = msg,
                connectHost = discoveredSnapshot.connectHost,
                pairingHost = discoveredSnapshot.pairingHost,
            )
            return
        }

        AdbPairingAccessibilityService.isCaptureArmed = false
        activeJob?.cancel()
        activeJob = scope.launch {
            discovery.start()
            _state.value = AutoSetupState.Pairing
            if (fromNotification) {
                showPairingNotification(
                    statusTitle = "正在配对无线调试…",
                    statusBody = "正在与本机验证配对码 ${parsed.code}",
                    withReplyAction = false,
                )
            }

            var port = parsed.port ?: discovery.ports.value.pairingPort
            if (port == null || port <= 0) {
                val waitDeadline = System.currentTimeMillis() + PAIRING_PORT_WAIT_MS
                while ((port == null || port <= 0) && System.currentTimeMillis() < waitDeadline) {
                    delay(150L)
                    port = discovery.ports.value.pairingPort
                }
            }

            if (port == null || port <= 0) {
                val msg = "尚未自动发现配对端口，请保持「使用配对码配对设备」弹窗打开，或在下方填写端口（通知栏可输入：端口 配对码）。"
                if (fromNotification) {
                    showPairingNotification(statusTitle = "未发现配对端口", statusBody = msg, withReplyAction = true)
                }
                val curPorts = discovery.ports.value
                AdbPairingAccessibilityService.resetDebounce()
                AdbPairingAccessibilityService.isCaptureArmed = true
                _state.value = AutoSetupState.NeedPairing(
                    pairingPort = null,
                    connectPort = curPorts.connectPort,
                    hint = DEFAULT_PAIRING_HINT,
                    errorMessage = msg,
                    connectHost = curPorts.connectHost,
                    pairingHost = curPorts.pairingHost,
                )
                return@launch
            }

            val manager = runCatching { LocalAdbConnectionManager.getInstance(appContext) }
                .getOrElse { t ->
                    val msg = "初始化 ADB 失败：${t.message ?: t.javaClass.simpleName}"
                    if (fromNotification) {
                        showPairingNotification(statusTitle = "配对失败", statusBody = msg, withReplyAction = true)
                    }
                    _state.value = AutoSetupState.Failed(msg)
                    return@launch
                }

            val host = parsed.host ?: discovery.ports.value.pairingHost ?: "127.0.0.1"
            val pairResult = manager.pairLocalDetailed(host, port, parsed.code)

            if (!pairResult.success) {
                val detail = pairResult.error?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                val msg = "无线调试配对失败$detail，请确认配对码未过期且端口正确后重试。"
                if (fromNotification) {
                    showPairingNotification(statusTitle = "配对失败，请重试", statusBody = msg, withReplyAction = true)
                }
                val curPorts = discovery.ports.value
                AdbPairingAccessibilityService.resetDebounce()
                AdbPairingAccessibilityService.isCaptureArmed = true
                _state.value = AutoSetupState.NeedPairing(
                    pairingPort = port,
                    connectPort = curPorts.connectPort,
                    hint = DEFAULT_PAIRING_HINT,
                    errorMessage = msg,
                    connectHost = curPorts.connectHost,
                    pairingHost = curPorts.pairingHost,
                )
                return@launch
            }

            if (fromNotification) {
                showPairingNotification(
                    statusTitle = "配对成功",
                    statusBody = "正在连接本机 ADB 并启动托管服务…",
                    withReplyAction = false,
                )
            }
            _state.value = AutoSetupState.Connecting

            val connectResult = connectAfterPairing(manager)
            if (!connectResult.success) {
                val detail = connectResult.error?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                val msg = "配对已成功，但连接本机 ADB 失败$detail。请确认无线调试保持开启后点击重试。"
                if (fromNotification) {
                    showPairingNotification(statusTitle = "连接失败", statusBody = msg, withReplyAction = false)
                }
                _state.value = AutoSetupState.Failed(msg)
                return@launch
            }

            cancelPairingNotification()
            launchEmbeddedShellService(manager)
        }
    }

    private suspend fun connectAfterPairing(manager: LocalAdbConnectionManager): AdbOpResult {
        delay(350L)
        var lastResult = AdbOpResult(success = false, error = "未发现连接端口")
        for (attempt in 0 until POST_PAIR_CONNECT_ATTEMPTS) {
            if (attempt > 0) {
                discovery.restart()
                val deadline = System.currentTimeMillis() + 1_500L
                while (discovery.ports.value.connectPort == null && System.currentTimeMillis() < deadline) {
                    delay(150L)
                }
            }
            val portsNow = discovery.ports.value
            val connectPort = portsNow.connectPort
            if (connectPort != null && connectPort > 0) {
                lastResult = manager.connectLocalDetailed(portsNow.connectHost, connectPort)
                if (lastResult.success) return lastResult
            }
        }
        return manager.connectTlsLocal(appContext, FALLBACK_TLS_CONNECT_TIMEOUT_MS).let { tlsRes ->
            if (tlsRes.success) tlsRes else lastResult
        }
    }

    private suspend fun launchEmbeddedShellService(manager: LocalAdbConnectionManager) {
        _state.value = AutoSetupState.StartingService
        val token = EmbeddedShellBridge.prepareLaunchToken()
        val pkg = appContext.packageName
        val authority = "$pkg.embedded_shell"
        val appInfo = appContext.applicationInfo
        val apkPaths = buildList {
            appInfo.sourceDir?.let(::add)
            appInfo.splitSourceDirs?.forEach(::add)
        }
        val mainClass = EmbeddedShellMain::class.java.name
        val userId = Process.myUserHandle().hashCode()
        val logPath = "/data/local/tmp/onestep_shell.log"

        val cmd = buildLaunchEmbeddedShellCommand(
            apkPaths = apkPaths,
            nativeLibDir = appInfo.nativeLibraryDir,
            mainClass = mainClass,
            pkg = pkg,
            authority = authority,
            token = token,
            userId = userId,
            logPath = logPath,
        )
        runCatching {
            manager.execShellCommand(cmd)
        }.onFailure { t ->
            HostLog.w("execShellCommand(launch) threw: ${t.message}")
        }

        val deadline = System.currentTimeMillis() + SHELL_READY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (EmbeddedShellBridge.isAlive()) {
                manager.disconnectQuietly()
                discovery.stop()
                cancelPairingNotification()
                _state.value = AutoSetupState.Success("内置无线调试（免 Shizuku）")
                bringAppToForeground()
                return
            }
            delay(200L)
        }

        val logTail = runCatching {
            manager.execShellCommand("tail -n 12 $logPath 2>/dev/null").trim()
        }.getOrDefault("")
        manager.disconnectQuietly()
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

    private fun showPairingNotification(
        statusTitle: String = "One Step 无线调试配对",
        statusBody: String = "查看 6 位配对码后，点此直接输入完成自动配置（或输入：端口 配对码）",
        withReplyAction: Boolean = true,
    ) {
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

        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(statusTitle)
            .setContentText(statusBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(statusBody))
            .setAutoCancel(!withReplyAction)
            .setOnlyAlertOnce(true)

        if (withReplyAction) {
            val remoteInput = RemoteInput.Builder(AdbPairingReplyReceiver.KEY_PAIRING_CODE)
                .setLabel("输入 6 位配对码（或 端口 配对码）")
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
            builder.addAction(action)
        }

        nm.notify(NOTIFICATION_ID, builder.build())
    }

    private fun cancelPairingNotification() {
        runCatching {
            appContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    fun reset() {
        activeJob?.cancel()
        AdbPairingAccessibilityService.disarmAll()
        cancelPairingNotification()
        _state.value = AutoSetupState.Idle
    }

    fun close() {
        activeJob?.cancel()
        AdbPairingAccessibilityService.disarmAll()
        if (AdbPairingAccessibilityService.onPairingDetected === a11yPairingCallback) {
            AdbPairingAccessibilityService.onPairingDetected = null
        }
        discovery.stop()
        cancelPairingNotification()
        if (AdbPairingReplyReceiver.activeCallback === replyCallback) {
            AdbPairingReplyReceiver.activeCallback = null
        }
        scope.cancel()
    }

    companion object {
        private const val DISCOVER_CONNECT_WAIT_MS = 1_500L
        private const val FALLBACK_TLS_CONNECT_TIMEOUT_MS = 2_500L
        private const val PAIRING_PORT_WAIT_MS = 3_000L
        private const val POST_PAIR_CONNECT_ATTEMPTS = 4
        private const val SHELL_READY_TIMEOUT_MS = 10_000L
        private const val CHANNEL_ID = "onestep_adb_pairing"
        private const val NOTIFICATION_ID = 8802
        private const val DEFAULT_PAIRING_HINT =
            "请在「无线调试 → 使用配对码配对设备」查看 6 位配对码并填入下方（或直接在通知栏回复，切回本应用会导致系统配对弹窗关闭）。"
    }
}

private val IP_PORT_PAIR_INPUT_REGEX =
    Regex("""^\s*(?:((?:\d{1,3}\.){3}\d{1,3})\s*[:：]\s*)?(\d{4,5})\s*[,，\s:/：]+\s*(\d{3}[\s-]?\d{3})\s*$""")

internal fun parsePairingInput(
    raw: String,
    fallbackPort: Int? = null,
    fallbackHost: String? = null,
): ParsedPairingInput? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null

    IP_PORT_PAIR_INPUT_REGEX.matchEntire(trimmed)?.let { m ->
        val host = m.groupValues[1].takeIf { it.isNotBlank() } ?: fallbackHost
        val port = m.groupValues[2].toIntOrNull()?.takeIf { it in 1024..65535 } ?: return null
        val code = m.groupValues[3].filter(Char::isDigit)
        if (code.length != 6) return null
        return ParsedPairingInput(code = code, port = port, host = host)
    }

    val digitsOnly = trimmed.filter(Char::isDigit)
    if (digitsOnly.length == 6 && trimmed.all { it.isDigit() || it.isWhitespace() || it == '-' }) {
        return ParsedPairingInput(code = digitsOnly, port = fallbackPort, host = fallbackHost)
    }
    return null
}

internal fun buildLaunchEmbeddedShellCommand(
    apkPaths: List<String>,
    nativeLibDir: String?,
    mainClass: String,
    pkg: String,
    authority: String,
    token: String,
    userId: Int,
    logPath: String,
): String {
    val classpath = apkPaths.filter { it.isNotBlank() }.distinct().joinToString(":")
    val libProp = nativeLibDir?.takeIf { it.isNotBlank() }?.let { "-Djava.library.path='$it' " }.orEmpty()
    val pidPath = if (logPath.endsWith(".log")) "${logPath.removeSuffix(".log")}.pid" else "$logPath.pid"
    val appProc = "app_process ${libProp}/system/bin $mainClass '$pkg' '$authority' '$token' '$userId' >'$logPath' 2>&1 </dev/null"
    return "if [ -f '$pidPath' ]; then kill \$(cat '$pidPath') >/dev/null 2>&1 || true; rm -f '$pidPath'; fi; " +
        "rm -f '$logPath'; " +
        "export CLASSPATH='$classpath'; " +
        "if command -v setsid >/dev/null 2>&1; then (setsid $appProc & echo \$! >'$pidPath'); " +
        "else (nohup $appProc & echo \$! >'$pidPath'); fi; " +
        "sleep 1"
}

internal fun buildRootSuInputScript(launchCommand: String): String = "$launchCommand\nexit\n"
