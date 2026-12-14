package com.qingke.desk.onestep

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.DragEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toDrawable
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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
import androidx.lifecycle.lifecycleScope
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.core.ui.rememberReduceMotionEnabled
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.hosting.ShellCommandSecurity
import com.qingke.desk.hosting.ShizukuGate
import com.qingke.desk.hosting.ShizukuStatusMonitor
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.adb.AdbPairingAccessibilityService
import com.qingke.desk.hosting.adb.AutoSetupState
import com.qingke.desk.hosting.adb.ShizukuAutoSetup
import com.qingke.desk.hosting.ui.ShizukuGuideScreen
import com.qingke.desk.shell.AppCenterPage
import com.qingke.desk.shell.AppIconCache
import com.qingke.desk.shell.OneStepTransferRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * One Step 独立入口：
 * - 自动适配「横屏平板多窗工作区」与「竖屏手机单/双窗工作区」；
 * - 旋转屏幕不销毁 Activity，已打开的多路虚拟屏应用持续在线不断流。
 */
class MainActivity : ComponentActivity() {

    private var lastAppliedDisplayModeId: Int = -1

    @Volatile
    private var hasWinFocus: Boolean = false
    private var requestedHostFocusable: Boolean = true
    private var hostWindowFocusable: Boolean = true

    @Volatile
    private var onVolumeSnapshotTrigger: (() -> Unit)? = null

    @Volatile
    private var onCheckHostedHomeHijack: (() -> Unit)? = null

    private val volDownTimestamps = LongArray(3)
    private var volDownCount = 0
    private var consumeNextVolDownUp = false

    private val _incomingCaptureApp = MutableStateFlow<Pair<String, String>?>(null)
    private val incomingCaptureApp: StateFlow<Pair<String, String>?> = _incomingCaptureApp.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HostLog.init(applicationContext)
        OneStepTransferRepository.pruneStaleCacheAsync(applicationContext)
        applyWindowWallpaperMode(ShellSettings.oneStepWallpaperBackground(this))
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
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
        installVolumeSnapshotWindowCallback()
        handleIncomingIntent(intent)
        installNativeDragDropReceiver()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                OneStepStandaloneRoot(
                    hasWindowFocusProvider = { hasWinFocus },
                    registerVolumeSnapshotTrigger = { cb -> onVolumeSnapshotTrigger = cb },
                    incomingCaptureApp = incomingCaptureApp,
                    onConsumeCaptureApp = { _incomingCaptureApp.value = null },
                    onWallpaperBackgroundChanged = { enabled -> applyWindowWallpaperMode(enabled) },
                    onSystemBarsConfigChanged = { applyImmersiveSystemBars() },
                    onHostWindowFocusableChanged = { focusable -> applyHostWindowFocusable(focusable) },
                    registerHomeHijackCheckHandler = { cb -> onCheckHostedHomeHijack = cb },
                )
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            AppIconCache.trimMemory(halfOnly = false)
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            AppIconCache.trimMemory(halfOnly = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val nonce = runCatching {
            intent.getStringExtra(CornerQuickTriggerService.EXTRA_CAPTURE_NONCE)
        }.onFailure {
            HostLog.w("MainActivity failed reading capture nonce: ${it.javaClass.simpleName}")
        }.getOrNull()
        val captured = PendingCaptureBridge.consume(nonce) ?: return
        val (capPkg, capAct) = captured
        if (capPkg != packageName &&
            ShellCommandSecurity.isValidPackageName(capPkg) &&
            ShellCommandSecurity.isValidActivityName(capAct) &&
            isLaunchableExternalPackage(capPkg)
        ) {
            _incomingCaptureApp.value = capPkg to capAct
        } else {
            HostLog.w("MainActivity rejected capture component: $capPkg/$capAct")
        }
    }

    private fun isLaunchableExternalPackage(targetPkg: String): Boolean {
        if (targetPkg == "android" || targetPkg == "com.android.shell" || targetPkg == "com.android.systemui") {
            return false
        }
        return runCatching {
            packageManager.getLaunchIntentForPackage(targetPkg) != null
        }.getOrDefault(false)
    }

    private fun installNativeDragDropReceiver() {
        window.decorView.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DROP -> {
                    val clipData = event.clipData
                    if (clipData == null || clipData.itemCount <= 0) {
                        false
                    } else {
                        val dropPerm = runCatching { requestDragAndDropPermissions(event) }
                            .onFailure { HostLog.w("requestDragAndDropPermissions failed: ${it.javaClass.simpleName}") }
                            .getOrNull()
                        lifecycleScope.launch {
                            val count = try {
                                OneStepTransferRepository.importFromClipDataAsync(applicationContext, clipData)
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                                HostLog.w("importFromClipDataAsync failed: ${t.javaClass.simpleName}")
                                0
                            } finally {
                                runCatching { dropPerm?.release() }
                                    .onFailure { HostLog.w("dropPerm.release failed: ${it.javaClass.simpleName}") }
                            }
                            if (count > 0) {
                                OneStepTransferRepository.notifyExternalShareReceived(count)
                                Toast.makeText(applicationContext, "已收入 $count 项到一步中转匣", Toast.LENGTH_SHORT).show()
                            }
                        }
                        true
                    }
                }
                else -> true
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { setTranslucent(false) }
        }
        CornerQuickTriggerService.setHostForeground(true)
        CornerQuickTriggerService.sync(this)
        applyImmersiveSystemBars()
        requestMaxRefreshRate()
    }

    override fun onPause() {
        CornerQuickTriggerService.setHostForeground(false)
        if (!requestedHostFocusable) {
            onCheckHostedHomeHijack?.invoke()
        }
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

    private fun installVolumeSnapshotWindowCallback() {
        val delegate = window.callback ?: return
        if (delegate is VolumeSnapshotWindowCallback) return
        window.callback = VolumeSnapshotWindowCallback(delegate, ::handleVolumeSnapshotKeyEvent)
    }

    private fun handleVolumeSnapshotKeyEvent(event: KeyEvent): Boolean {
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
        return false
    }

    private class VolumeSnapshotWindowCallback(
        private val delegate: Window.Callback,
        private val onKeyEvent: (KeyEvent) -> Boolean,
    ) : Window.Callback by delegate {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (onKeyEvent(event)) return true
            return delegate.dispatchKeyEvent(event)
        }
    }

    private fun fmtTouchPx(v: Float): String {
        val tenths = (v * 10f).roundToInt()
        val neg = if (tenths < 0) "-" else ""
        val absTenths = kotlin.math.abs(tenths)
        return "$neg${absTenths / 10}.${absTenths % 10}"
    }

    private fun requestMaxRefreshRate() {
        runCatching {
            @Suppress("DEPRECATION")
            val currentDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                windowManager.defaultDisplay
            } ?: return
            val activeMode = currentDisplay.mode
            val sameResModes = if (activeMode != null) {
                currentDisplay.supportedModes.filter {
                    it.physicalWidth == activeMode.physicalWidth && it.physicalHeight == activeMode.physicalHeight
                }
            } else {
                emptyList()
            }
            val bestMode = (sameResModes.ifEmpty { currentDisplay.supportedModes.toList() })
                .maxByOrNull { it.refreshRate } ?: return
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

    private fun applyHostWindowFocusable(focusable: Boolean) {
        requestedHostFocusable = focusable
        // 无论是三大金刚键还是全面屏边缘侧滑返回（如 ColorOS ColorSideGesture），系统均向 Display #0 注入 KEYCODE_BACK；
        // Display #0 上的宿主窗口必须始终保持可获焦（禁止添加 FLAG_NOT_FOCUSABLE），否则返回键无法送达 BackHandler
        // 且会在 5 秒后触发 NoFocusedWindow ANR。虚拟屏内的屏内软键盘焦点由触摸注入后 setFocusedTask 保障。
        if (!hostWindowFocusable) {
            hostWindowFocusable = true
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    private fun applyWindowWallpaperMode(useWallpaper: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { setTranslucent(false) }
        }
        if (useWallpaper) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(AndroidColor.TRANSPARENT.toDrawable())
            window.setFormat(PixelFormat.TRANSLUCENT)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(0xFF090F1D.toInt().toDrawable())
            window.setFormat(PixelFormat.OPAQUE)
        }
    }

    private fun readSystemNavigationMode(): Int = runCatching {
        Settings.Secure.getInt(contentResolver, "navigation_mode", -1)
    }.getOrDefault(-1)

    private fun applyImmersiveSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val rootInsets = ViewCompat.getRootWindowInsets(window.decorView)
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val navBottomDp = (rootInsets?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0) / density
        val isGestureNav = isGestureNavigationMode(readSystemNavigationMode(), navBottomDp)
        val keepStatusBar = ShellSettings.oneStepKeepStatusBar(this)
        val autoHideThreeButton = ShellSettings.oneStepAutoHideThreeButtonNav(this)

        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        if (keepStatusBar) {
            controller.show(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        }

        if (!isGestureNav && autoHideThreeButton) {
            // 三大金刚键（经典导航栏）：自动沉浸收起，上滑边缘临时呼出，防止遮挡 App 底部功能键
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.navigationBars())
        } else {
            // 全面屏手势小白条模式：保持 BEHAVIOR_DEFAULT 与透明导航栏可见（由工作区底部避让小白条高度），
            // 避免触发 ColorOS / MagicOS 隐藏导航栏后的“再滑一次返回”防误触二次确认。
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.show(WindowInsetsCompat.Type.navigationBars())
        }
        applyHostWindowFocusable(requestedHostFocusable)
    }
}

internal fun isGestureNavigationMode(
    navigationModeSetting: Int,
    navBarBottomDp: Float,
): Boolean = when (navigationModeSetting) {
    2 -> true
    0, 1 -> false
    else -> navBarBottomDp in 1f..30f
}

private val EmptyCaptureAppFlow: StateFlow<Pair<String, String>?> = MutableStateFlow(null)

@Composable
private fun OneStepStandaloneRoot(
    hasWindowFocusProvider: () -> Boolean = { true },
    registerVolumeSnapshotTrigger: ((() -> Unit)?) -> Unit = {},
    incomingCaptureApp: StateFlow<Pair<String, String>?> = EmptyCaptureAppFlow,
    onConsumeCaptureApp: () -> Unit = {},
    onWallpaperBackgroundChanged: (Boolean) -> Unit = {},
    onSystemBarsConfigChanged: () -> Unit = {},
    onHostWindowFocusableChanged: (Boolean) -> Unit = {},
    registerHomeHijackCheckHandler: ((() -> Unit)?) -> Unit = {},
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
        registerHomeHijackCheckHandler { vdController.checkHostedHomeHijack() }
        onDispose {
            registerHomeHijackCheckHandler(null)
            vdController.stopHosting()
            vdController.destroy()
        }
    }
    var showShizukuGuide by remember { mutableStateOf(false) }
    var appCenterNeedsFocus by remember { mutableStateOf(true) }
    LaunchedEffect(showShizukuGuide, appCenterNeedsFocus) {
        onHostWindowFocusableChanged(showShizukuGuide || appCenterNeedsFocus)
    }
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
    val reduceMotion = rememberReduceMotionEnabled()
    var curtainDismissed by remember { mutableStateOf(false) }
    val curtainAlpha = remember { Animatable(1f) }

    ReportDrawnWhen { initialAppsReady }

    LaunchedEffect(initialAppsReady, reduceMotion) {
        if (!curtainDismissed) {
            if (reduceMotion) {
                curtainAlpha.snapTo(0f)
                curtainDismissed = true
                return@LaunchedEffect
            }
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
                    incomingCaptureApp = incomingCaptureApp,
                    onConsumeCaptureApp = onConsumeCaptureApp,
                    onWallpaperBackgroundChanged = onWallpaperBackgroundChanged,
                    onSystemBarsConfigChanged = onSystemBarsConfigChanged,
                    onHostFocusNeedChanged = { needsFocus -> appCenterNeedsFocus = needsFocus },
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
            .clearAndSetSemantics { contentDescription = "正在进入 One Step 多窗工作区" }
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
                color = Color(0xFF93C5FD).copy(alpha = 0.80f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 2.sp,
            )
        }
    }
}
