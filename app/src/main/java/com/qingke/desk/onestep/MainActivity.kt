package com.qingke.desk.onestep

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.DragEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.hosting.ShizukuGate
import com.qingke.desk.hosting.ShizukuStatusMonitor
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.adb.AdbPairingAccessibilityService
import com.qingke.desk.hosting.adb.AutoSetupState
import com.qingke.desk.hosting.adb.ShizukuAutoSetup
import com.qingke.desk.hosting.ui.ShizukuGuideScreen
import com.qingke.desk.shell.AppCenterPage
import com.qingke.desk.shell.OneStepTransferRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One Step 独立入口：
 * - 自动适配「横屏平板多窗工作区」与「竖屏手机单/双窗工作区」；
 * - 旋转屏幕不销毁 Activity，已打开的多路虚拟屏应用持续在线不断流。
 */
class MainActivity : ComponentActivity() {

    private var lastAppliedDisplayModeId: Int = -1

    @Volatile
    private var hasWinFocus: Boolean = false

    @Volatile
    private var onVolumeSnapshotTrigger: (() -> Unit)? = null

    private val volDownTimestamps = LongArray(3)
    private var volDownCount = 0
    private var consumeNextVolDownUp = false

    private val _incomingTransferEvent = MutableStateFlow(0)
    private val _incomingCaptureApp = MutableStateFlow<Pair<String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HostLog.init(applicationContext)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyImmersiveSystemBars()
        requestMaxRefreshRate()
        handleIncomingIntent(intent)
        installNativeDragDropReceiver()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                OneStepStandaloneRoot(
                    hasWindowFocusProvider = { hasWinFocus },
                    registerVolumeSnapshotTrigger = { cb -> onVolumeSnapshotTrigger = cb },
                    incomingTransferEvent = _incomingTransferEvent.asStateFlow(),
                    incomingCaptureApp = _incomingCaptureApp.asStateFlow(),
                    onConsumeCaptureApp = { _incomingCaptureApp.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val capPkg = intent.getStringExtra(CornerQuickTriggerService.EXTRA_CAPTURE_PACKAGE)
        val capAct = intent.getStringExtra(CornerQuickTriggerService.EXTRA_CAPTURE_ACTIVITY)
        if (!capPkg.isNullOrBlank() && !capAct.isNullOrBlank()) {
            _incomingCaptureApp.value = capPkg to capAct
        }
    }

    private fun installNativeDragDropReceiver() {
        window.decorView.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DROP -> {
                    val dropPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        runCatching { requestDragAndDropPermissions(event) }.getOrNull()
                    } else {
                        null
                    }
                    val count = try {
                        OneStepTransferRepository.importFromClipData(applicationContext, event.clipData)
                    } finally {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            runCatching { dropPerm?.release() }
                        }
                    }
                    if (count > 0) {
                        OneStepTransferRepository.notifyExternalShareReceived(count)
                        Toast.makeText(applicationContext, "已收入 $count 项到一步中转匣", Toast.LENGTH_SHORT).show()
                        true
                    } else {
                        false
                    }
                }
                else -> true
            }
        }
    }

    override fun onResume() {
        super.onResume()
        CornerQuickTriggerService.setHostForeground(true)
        CornerQuickTriggerService.sync(this)
        requestMaxRefreshRate()
    }

    override fun onPause() {
        CornerQuickTriggerService.setHostForeground(false)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        hasWinFocus = hasFocus
        if (HostLog.isFileLoggingEnabled) {
            HostLog.event("ACT_FOCUS", "hasFocus=$hasFocus")
        }
        if (hasFocus) {
            val imeVisible = ViewCompat.getRootWindowInsets(window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            if (!imeVisible) {
                applyImmersiveSystemBars()
            }
            requestMaxRefreshRate()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!HostLog.isFileLoggingEnabled) {
            return super.dispatchTouchEvent(ev)
        }
        val masked = ev.actionMasked
        if (masked == MotionEvent.ACTION_DOWN ||
            masked == MotionEvent.ACTION_UP ||
            masked == MotionEvent.ACTION_CANCEL
        ) {
            val label = when (masked) {
                MotionEvent.ACTION_DOWN -> "DOWN"
                MotionEvent.ACTION_UP -> "UP"
                else -> "CANCEL"
            }
            HostLog.event(
                "ACT_TOUCH",
                "$label raw=(${fmtTouchPx(ev.rawX)},${fmtTouchPx(ev.rawY)}) win=(${fmtTouchPx(ev.x)},${fmtTouchPx(ev.y)}) ptrs=${ev.pointerCount} focus=$hasWinFocus downMs=${ev.downTime} evtMs=${ev.eventTime} dt=${ev.eventTime - ev.downTime}ms",
            )
            val handled = super.dispatchTouchEvent(ev)
            if (!handled && masked == MotionEvent.ACTION_DOWN) {
                HostLog.event("ACT_TOUCH", "DOWN_UNHANDLED")
            }
            return handled
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (HostLog.isFileLoggingEnabled && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val now = SystemClock.uptimeMillis()
                if (volDownCount == 0 || now - volDownTimestamps[0] > 1200L) {
                    volDownTimestamps[0] = now
                    volDownCount = 1
                } else if (volDownCount == 1) {
                    volDownTimestamps[1] = now
                    volDownCount = 2
                } else {
                    volDownCount = 0
                    consumeNextVolDownUp = true
                    onVolumeSnapshotTrigger?.invoke()
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_UP && consumeNextVolDownUp) {
                consumeNextVolDownUp = false
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun fmtTouchPx(v: Float): String = java.lang.String.format(java.util.Locale.ROOT, "%.1f", v)

    private fun requestMaxRefreshRate() {
        runCatching {
            @Suppress("DEPRECATION")
            val currentDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                windowManager.defaultDisplay
            } ?: return
            val activeMode = currentDisplay.mode ?: return
            val bestMode = currentDisplay.supportedModes
                .filter { it.physicalWidth == activeMode.physicalWidth && it.physicalHeight == activeMode.physicalHeight }
                .maxByOrNull { it.refreshRate } ?: return
            if (bestMode.modeId == lastAppliedDisplayModeId) return
            lastAppliedDisplayModeId = bestMode.modeId
            val attrs = window.attributes
            if (attrs.preferredDisplayModeId != bestMode.modeId || attrs.preferredRefreshRate != bestMode.refreshRate) {
                attrs.preferredDisplayModeId = bestMode.modeId
                attrs.preferredRefreshRate = bestMode.refreshRate
                window.attributes = attrs
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                runCatching { window.frameRateBoostOnTouchEnabled = true }
                runCatching { window.decorView.requestedFrameRate = bestMode.refreshRate }
            }
        }
    }

    private fun applyImmersiveSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        controller.hide(WindowInsetsCompat.Type.statusBars())
        controller.show(WindowInsetsCompat.Type.navigationBars())
    }
}

@Composable
private fun OneStepStandaloneRoot(
    hasWindowFocusProvider: () -> Boolean = { true },
    registerVolumeSnapshotTrigger: ((() -> Unit)?) -> Unit = {},
    incomingTransferEvent: StateFlow<Int> = MutableStateFlow(0),
    incomingCaptureApp: StateFlow<Pair<String, String>?> = MutableStateFlow(null),
    onConsumeCaptureApp: () -> Unit = {},
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val lifecycleOwner = LocalLifecycleOwner.current

    val shizukuMonitor = remember(appContext) { ShizukuStatusMonitor(appContext) }
    val shizukuStatus by shizukuMonitor.state.collectAsStateWithLifecycle()
    val vdController = remember(appContext) { VdHostController(appContext) }
    val autoSetup = remember(appContext) { ShizukuAutoSetup(appContext) }
    val autoSetupState by autoSetup.state.collectAsStateWithLifecycle()
    val discoveredPorts by autoSetup.ports.collectAsStateWithLifecycle()
    val a11yAutoReadEnabled by autoSetup.a11yEnabled.collectAsStateWithLifecycle()

    DisposableEffect(shizukuMonitor) {
        shizukuMonitor.start()
        onDispose { shizukuMonitor.stop() }
    }
    LaunchedEffect(Unit) {
        if (ShizukuGate.status(appContext) != com.qingke.desk.hosting.ShizukuStatus.READY &&
            autoSetup.isRootAutoStartEnabled()
        ) {
            autoSetup.startRootSetup(silentIfFailed = true)
        }
    }
    DisposableEffect(autoSetup) {
        onDispose { autoSetup.close() }
    }
    DisposableEffect(vdController) {
        onDispose {
            vdController.stopHosting()
            vdController.destroy()
        }
    }
    var showShizukuGuide by remember { mutableStateOf(false) }
    var notificationPermissionGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationPermissionGranted = granted
        if (granted) {
            autoSetup.refreshPairingNotification()
        }
    }

    val ensureNotificationPermission: () -> Unit = remember(notificationPermissionLauncher) {
        {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationPermissionGranted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                shizukuMonitor.refresh()
                vdController.refresh()
                autoSetup.onResumeCheck()
                notificationPermissionGranted =
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(showShizukuGuide) {
        if (showShizukuGuide) {
            autoSetup.startDiscovery()
            ensureNotificationPermission()
        }
    }

    val showToast: (String) -> Unit = remember(context) {
        { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
    }

    LaunchedEffect(autoSetupState) {
        if (autoSetupState is AutoSetupState.Success) {
            shizukuMonitor.refresh()
            vdController.refresh()
            showToast("托管服务已就绪")
        }
    }

    var initialAppsReady by remember { mutableStateOf(false) }
    var curtainDismissed by remember { mutableStateOf(false) }
    val curtainAlpha = remember { Animatable(1f) }

    LaunchedEffect(initialAppsReady) {
        if (!curtainDismissed) {
            if (initialAppsReady) {
                delay(40L)
            } else {
                delay(380L)
            }
            curtainAlpha.animateTo(0f, tween(260, easing = FastOutSlowInEasing))
            curtainDismissed = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF0A1428).copy(alpha = 0.34f),
                        Color(0xFF0E1B36).copy(alpha = 0.24f),
                        Color(0xFF071020).copy(alpha = 0.42f),
                    ),
                ),
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = 0.985f + 0.015f * (1f - curtainAlpha.value)
                    scaleX = s
                    scaleY = s
                },
        ) {
            if (showShizukuGuide) {
                ShizukuGuideScreen(
                    status = shizukuStatus,
                    onRefresh = {
                        shizukuMonitor.refresh()
                        vdController.refresh()
                    },
                    onRequestPermission = { ShizukuGate.requestPermission() },
                    onOpenShizuku = {
                        val intent = ShizukuGate.launchIntent(context)
                        if (intent != null) {
                            runCatching { context.startActivity(intent) }
                                .onFailure { showToast("没能打开 Shizuku，请手动打开它") }
                        } else {
                            showToast("设备上没有安装 Shizuku")
                        }
                    },
                    onExit = { showShizukuGuide = false },
                    autoSetupState = autoSetupState,
                    discoveredPairingPort = discoveredPorts.pairingPort,
                    a11yAutoReadEnabled = a11yAutoReadEnabled,
                    notificationPermissionGranted = notificationPermissionGranted,
                    onStartAutoSetup = {
                        ensureNotificationPermission()
                        autoSetup.startAutoSetup()
                    },
                    onSubmitPairingCode = { code, port -> autoSetup.submitPairingCode(code, port) },
                    onOpenDeveloperOptions = {
                        autoSetup.armAutoNavigationToPairing()
                        if (!ShizukuGate.openDeveloperOptions(context)) {
                            showToast("无法打开系统设置，请手动前往开发者选项")
                        }
                    },
                    onOpenAccessibilitySettings = {
                        runCatching { context.startActivity(AdbPairingAccessibilityService.openSettingsIntent()) }
                            .onFailure { showToast("无法打开无障碍设置，请手动前往") }
                    },
                    onRequestNotificationPermission = ensureNotificationPermission,
                    onEnterManualPairing = {
                        ensureNotificationPermission()
                        autoSetup.enterManualPairing()
                    },
                    onResetAutoSetup = { autoSetup.reset() },
                    onStartRootSetup = { autoSetup.startRootSetup(silentIfFailed = false) },
                )
            } else {
                AppCenterPage(
                    shizukuStatus = shizukuStatus,
                    vdController = vdController,
                    onOpenShizukuGuide = { showShizukuGuide = true },
                    onMessage = showToast,
                    onInitialAppsReady = { initialAppsReady = true },
                    hasWindowFocusProvider = hasWindowFocusProvider,
                    registerVolumeSnapshotTrigger = registerVolumeSnapshotTrigger,
                    incomingTransferEvent = incomingTransferEvent,
                    incomingCaptureApp = incomingCaptureApp,
                    onConsumeCaptureApp = onConsumeCaptureApp,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (!curtainDismissed) {
            LaunchRevealCurtain(
                alphaProvider = { curtainAlpha.value },
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(99f),
            )
        }
    }
}

@Composable
private fun LaunchRevealCurtain(
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .graphicsLayer {
                val a = alphaProvider()
                val s = 1f + 0.04f * (1f - a)
                alpha = a
                scaleX = s
                scaleY = s
            }
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF091326),
                        Color(0xFF0E1D38),
                        Color(0xFF08101E),
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "One Step",
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 22.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.5.sp,
            )
            Text(
                text = "多窗工作区",
                color = Color(0xFF93C5FD).copy(alpha = 0.68f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 2.sp,
            )
        }
    }
}
