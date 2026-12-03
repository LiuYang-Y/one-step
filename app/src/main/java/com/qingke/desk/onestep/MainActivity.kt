package com.qingke.desk.onestep

import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.qingke.desk.hosting.ShizukuGate
import com.qingke.desk.hosting.ShizukuStatusMonitor
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.adb.AdbPairingAccessibilityService
import com.qingke.desk.hosting.adb.AutoSetupState
import com.qingke.desk.hosting.adb.ShizukuAutoSetup
import com.qingke.desk.hosting.ui.ShizukuGuideScreen
import com.qingke.desk.shell.AppCenterPage

/**
 * One Step 独立入口：
 * - 自动适配「横屏平板多窗工作区」与「竖屏手机单/双窗工作区」；
 * - 旋转屏幕不销毁 Activity，已打开的多路虚拟屏应用持续在线不断流。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyImmersiveSystemBars()
        requestMaxRefreshRate()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                OneStepStandaloneRoot()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        requestMaxRefreshRate()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveSystemBars()
            requestMaxRefreshRate()
        }
    }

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
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
    }
}

@Composable
private fun OneStepStandaloneRoot() {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val lifecycleOwner = LocalLifecycleOwner.current

    val shizukuMonitor = remember(appContext) { ShizukuStatusMonitor(appContext) }
    val shizukuStatus by shizukuMonitor.state.collectAsState()
    val vdController = remember(appContext) { VdHostController(appContext) }
    val autoSetup = remember(appContext) { ShizukuAutoSetup(appContext) }
    val autoSetupState by autoSetup.state.collectAsState()
    val discoveredPorts by autoSetup.ports.collectAsState()
    val a11yAutoReadEnabled by autoSetup.a11yEnabled.collectAsState()

    DisposableEffect(shizukuMonitor) {
        shizukuMonitor.start()
        onDispose { shizukuMonitor.stop() }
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
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                shizukuMonitor.refresh()
                vdController.refresh()
                autoSetup.refreshA11yStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var showShizukuGuide by remember { mutableStateOf(false) }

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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF050A14).copy(alpha = 0.42f),
                        Color(0xFF091224).copy(alpha = 0.28f),
                        Color(0xFF050A14).copy(alpha = 0.48f),
                    ),
                ),
            ),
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
                onStartAutoSetup = { autoSetup.startAutoSetup() },
                onSubmitPairingCode = { code, port -> autoSetup.submitPairingCode(code, port) },
                onOpenDeveloperOptions = {
                    autoSetup.armAutoNavigationToPairing()
                    runCatching { context.startActivity(ShizukuGate.developerOptionsIntent(context)) }
                        .onFailure { showToast("无法打开系统设置，请手动前往开发者选项") }
                },
                onOpenAccessibilitySettings = {
                    runCatching { context.startActivity(AdbPairingAccessibilityService.openSettingsIntent()) }
                        .onFailure { showToast("无法打开无障碍设置，请手动前往") }
                },
                onResetAutoSetup = { autoSetup.reset() },
            )
        } else {
            AppCenterPage(
                shizukuStatus = shizukuStatus,
                vdController = vdController,
                onOpenShizukuGuide = { showShizukuGuide = true },
                onMessage = showToast,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
