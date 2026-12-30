package com.qingke.desk.onestep

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.DragEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.qingke.desk.core.data.CornerTriggerPosition
import com.qingke.desk.core.data.OneStepWorkspaceMode
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.core.ui.rememberReduceMotionEnabled
import com.qingke.desk.hosting.EmbeddedShellBridge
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
import com.qingke.desk.shell.InstalledLauncherApp
import com.qingke.desk.shell.Mode2ComboPreset
import com.qingke.desk.shell.Mode2TilingSessionState
import com.qingke.desk.shell.Mode2TilingWorkspaceScreen
import com.qingke.desk.shell.OneStepPinAppsDialog
import com.qingke.desk.shell.OneStepTransferRepository
import com.qingke.desk.shell.loadInstalledApps
import com.qingke.desk.shell.sortAppsWithPinnedFirst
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
    private var hostAllowImeTarget: Boolean = true
    private var lastAppliedBarsKey: Int = Int.MIN_VALUE

    @Volatile
    private var onVolumeSnapshotTrigger: (() -> Unit)? = null

    @Volatile
    private var onCheckHostedHomeHijack: (() -> Unit)? = null

    @Volatile
    private var onHostWindowFocusGained: (() -> Unit)? = null

    private val volDownTimestamps = LongArray(3)
    private var volDownCount = 0
    private var consumeNextVolDownUp = false

    private val _incomingCaptureApp = MutableStateFlow<Pair<String, String>?>(null)
    private val incomingCaptureApp: StateFlow<Pair<String, String>?> = _incomingCaptureApp.asStateFlow()

    private val _incomingMode2Command = MutableStateFlow<Mode2LaunchCommand?>(null)
    private val incomingMode2Command: StateFlow<Mode2LaunchCommand?> = _incomingMode2Command.asStateFlow()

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
        applyImmersiveSystemBars(force = true)
        requestMaxRefreshRate()
        installVolumeSnapshotWindowCallback()
        handleIncomingIntent(intent)
        installNativeDragDropReceiver()

        setContent {
            val modernColorScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                dynamicDarkColorScheme(this)
            } else {
                darkColorScheme(
                    primary = Color(0xFF7CC4FA),
                    onPrimary = Color(0xFF003252),
                    primaryContainer = Color(0xFF0A4A78),
                    onPrimaryContainer = Color(0xFFCDE5FF),
                    secondary = Color(0xFFB7C9DC),
                    onSecondary = Color(0xFF213243),
                    secondaryContainer = Color(0xFF38495A),
                    onSecondaryContainer = Color(0xFFD3E5F8),
                    tertiary = Color(0xFFD5BEE5),
                    onTertiary = Color(0xFF3A2948),
                    tertiaryContainer = Color(0xFF514060),
                    onTertiaryContainer = Color(0xFFF1DAFF),
                    surface = Color(0xFF0B111C),
                    onSurface = Color(0xFFE3E8F1),
                    surfaceVariant = Color(0xFF1A2334),
                    onSurfaceVariant = Color(0xFFB8C4D6),
                    surfaceContainerLow = Color(0xFF101827),
                    surfaceContainer = Color(0xFF141D2E),
                    surfaceContainerHigh = Color(0xFF1B2538),
                    surfaceContainerHighest = Color(0xFF243047),
                    outlineVariant = Color(0xFF3B485F),
                )
            }
            MaterialTheme(colorScheme = modernColorScheme) {
                OneStepStandaloneRoot(
                    hasWindowFocusProvider = { hasWinFocus },
                    registerVolumeSnapshotTrigger = { cb -> onVolumeSnapshotTrigger = cb },
                    incomingCaptureApp = incomingCaptureApp,
                    onConsumeCaptureApp = { _incomingCaptureApp.value = null },
                    incomingMode2Command = incomingMode2Command,
                    onConsumeMode2Command = { _incomingMode2Command.value = null },
                    onWallpaperBackgroundChanged = { enabled -> applyWindowWallpaperMode(enabled) },
                    onSystemBarsConfigChanged = { applyImmersiveSystemBars() },
                    onHostWindowFocusableChanged = { focusable -> applyHostWindowFocusable(focusable) },
                    onHostAllowImeTargetChanged = { allowIme -> applyHostImeTargetPolicy(allowIme) },
                    onRestartApp = { restartApplicationForSettings() },
                    onExitToDesktop = { moveTaskToBack(true) },
                    onOpenOverlayPermission = { openOverlayPermissionSettings() },
                    registerHomeHijackCheckHandler = { cb -> onCheckHostedHomeHijack = cb },
                    registerHostWindowFocusGainedHandler = { cb -> onHostWindowFocusGained = cb },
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
        window.decorView.post { applyImmersiveSystemBars(force = true) }
    }

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }
            .onFailure { Toast.makeText(this, "无法打开悬浮窗设置，请前往系统设置手动开启", Toast.LENGTH_SHORT).show() }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val mode2Nonce = runCatching {
            intent.getStringExtra(Mode2LaunchBridge.EXTRA_MODE2_NONCE)
        }.onFailure {
            HostLog.w("MainActivity failed reading mode2 nonce: ${it.javaClass.simpleName}")
        }.getOrNull()
        val mode2Cmd = Mode2LaunchBridge.consume(mode2Nonce)
        if (mode2Cmd != null) {
            if (mode2Cmd is Mode2LaunchCommand.SplitNativePair ||
                mode2Cmd is Mode2LaunchCommand.RestoreSession ||
                mode2Cmd is Mode2LaunchCommand.LaunchComboPreset
            ) {
                hideHostSoftKeyboardNow()
            }
            _incomingMode2Command.value = mode2Cmd
            return
        }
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

    private fun hideHostSoftKeyboardNow() {
        runCatching {
            val imm = getSystemService(InputMethodManager::class.java)
            imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
            WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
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
        applyImmersiveSystemBars(force = true)
        window.decorView.post { applyImmersiveSystemBars(force = true) }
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
            val rootInsets = ViewCompat.getRootWindowInsets(window.decorView)
            val imeVisible = rootInsets?.isVisible(WindowInsetsCompat.Type.ime()) == true
            val keepStatusBar = ShellSettings.oneStepKeepStatusBar(this)
            val statusBarVisible = rootInsets?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
            // 方案 3（屏内键盘）下宿主不作为 IME Target，避免全量刷新导航栏扰动虚拟屏内键盘；
            // 但当用户关闭了常驻状态栏且系统栏意外弹出时，仍需精准隐藏状态栏避免一直常驻遮顶。
            if (!imeVisible && hostAllowImeTarget) {
                applyImmersiveSystemBars(force = false)
            } else if (!keepStatusBar && statusBarVisible) {
                WindowCompat.getInsetsController(window, window.decorView)
                    .hide(WindowInsetsCompat.Type.statusBars())
            }
            if (!keepStatusBar) {
                window.decorView.postDelayed({
                    if (hasWinFocus && !isFinishing && !isDestroyed && !ShellSettings.oneStepKeepStatusBar(this)) {
                        WindowCompat.getInsetsController(window, window.decorView)
                            .hide(WindowInsetsCompat.Type.statusBars())
                    }
                }, 160L)
            }
            requestMaxRefreshRate()
            onHostWindowFocusGained?.invoke()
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

    private fun restartApplicationForSettings() {
        if (isFinishing || isDestroyed) return
        if (EmbeddedShellBridge.isAlive()) {
            // 内置无线调试/Root 通道的 IHostShell Binder 保存在主进程内存，
            // 仅重建全新 MainActivity 任务栈与 Window（不杀主进程），既彻底重置 Window/IME 状态又保持免重新配对。
            val restartIntent = Intent.makeRestartActivityTask(
                ComponentName(this, MainActivity::class.java),
            )
            startActivity(restartIntent)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            return
        }
        // 外部 Shizuku 模式：通过独立 `:restart` 透明跳板冷重启整个主进程，确保 WMS/IMMS 零脏状态
        startActivity(AppRestartActivity.createIntent(this, Process.myPid()))
        finishAffinity()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun applyHostWindowFocusable(focusable: Boolean) {
        requestedHostFocusable = focusable
        // 无论是三大金刚键还是全面屏边缘侧滑返回（如 ColorOS ColorSideGesture），系统均向 Display #0 注入 KEYCODE_BACK；
        // Display #0 上的宿主窗口必须始终保持可获焦（禁止添加 FLAG_NOT_FOCUSABLE），否则返回键无法送达 BackHandler
        // 且会在 5 秒后触发 NoFocusedWindow ANR。
        if (!hostWindowFocusable) {
            hostWindowFocusable = true
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    /**
     * 控制宿主窗口是否作为 Display #0 的 IME Target：
     * - 方案 3（屏内键盘 LOCAL_IME）且活跃在虚拟屏时：添加 `FLAG_ALT_FOCUSABLE_IM`（不加 `FLAG_NOT_FOCUSABLE`），
     *   既保证 Display #0 仍可接收侧滑/三键返回零 ANR，又令 `canBeImeTarget() == false`，
     *   避免点击虚拟屏内键盘键位时 Display #0 抢占 IMMS 输入焦点导致屏内键盘反复关闭并重新打开；
     * - 方案 1/2（物理屏键盘 FALLBACK_DISPLAY）或宿主搜索栏/设置页需要打字时：清除 `FLAG_ALT_FOCUSABLE_IM`，
     *   保证物理屏软键盘正常叠于宿主窗口上方并下发 `WindowInsets.ime`。
     */
    private fun applyHostImeTargetPolicy(allowImeTarget: Boolean) {
        if (hostAllowImeTarget == allowImeTarget) return
        hostAllowImeTarget = allowImeTarget
        window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        if (allowImeTarget) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        }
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

    private fun applyImmersiveSystemBars(force: Boolean = true) {
        val rootInsets = ViewCompat.getRootWindowInsets(window.decorView)
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val navBottomDp = (rootInsets?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0) / density
        val isGestureNav = isGestureNavigationMode(readSystemNavigationMode(), navBottomDp)
        val keepStatusBar = ShellSettings.oneStepKeepStatusBar(this)
        val autoHideThreeButton = ShellSettings.oneStepAutoHideThreeButtonNav(this)
        val wantHideNav = !isGestureNav && autoHideThreeButton
        val statusBarCurrentlyVisible = rootInsets?.isVisible(WindowInsetsCompat.Type.statusBars())
        val navBarCurrentlyVisible = rootInsets?.isVisible(WindowInsetsCompat.Type.navigationBars())
        val desiredKey = (if (keepStatusBar) 1 else 0) or (if (wantHideNav) 2 else 0) or (if (isGestureNav) 4 else 0)
        if (!force &&
            lastAppliedBarsKey == desiredKey &&
            statusBarCurrentlyVisible != null &&
            statusBarCurrentlyVisible == keepStatusBar &&
            navBarCurrentlyVisible != null &&
            navBarCurrentlyVisible == !wantHideNav
        ) {
            applyHostWindowFocusable(requestedHostFocusable)
            return
        }
        lastAppliedBarsKey = desiredKey
        val controller = WindowCompat.getInsetsController(window, window.decorView)

        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        if (wantHideNav) {
            // 三大金刚键（经典导航栏）：自动沉浸收起，上滑边缘临时呼出，防止遮挡 App 底部功能键
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.navigationBars())
        } else {
            // 全面屏手势小白条模式：保持 BEHAVIOR_DEFAULT 与透明导航栏可见（由工作区底部避让小白条高度），
            // 避免触发 ColorOS / MagicOS 隐藏导航栏后的“再滑一次返回”防误触二次确认。
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.show(WindowInsetsCompat.Type.navigationBars())
        }

        if (keepStatusBar) {
            controller.show(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.statusBars())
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
private val EmptyMode2CommandFlow: StateFlow<Mode2LaunchCommand?> = MutableStateFlow(null)

private enum class OneStepRootRoute {
    CONTROL_HUB,
    MODE1_CLASSIC,
    MODE2_TILING,
}

@Composable
private fun OneStepStandaloneRoot(
    hasWindowFocusProvider: () -> Boolean = { true },
    registerVolumeSnapshotTrigger: ((() -> Unit)?) -> Unit = {},
    incomingCaptureApp: StateFlow<Pair<String, String>?> = EmptyCaptureAppFlow,
    onConsumeCaptureApp: () -> Unit = {},
    incomingMode2Command: StateFlow<Mode2LaunchCommand?> = EmptyMode2CommandFlow,
    onConsumeMode2Command: () -> Unit = {},
    onWallpaperBackgroundChanged: (Boolean) -> Unit = {},
    onSystemBarsConfigChanged: () -> Unit = {},
    onHostWindowFocusableChanged: (Boolean) -> Unit = {},
    onHostAllowImeTargetChanged: (Boolean) -> Unit = {},
    onRestartApp: () -> Unit = {},
    onExitToDesktop: () -> Unit = {},
    onOpenOverlayPermission: () -> Unit = {},
    registerHomeHijackCheckHandler: ((() -> Unit)?) -> Unit = {},
    registerHostWindowFocusGainedHandler: ((() -> Unit)?) -> Unit = {},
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
        registerHostWindowFocusGainedHandler { vdController.clearFocusCache() }
        onDispose {
            registerHomeHijackCheckHandler(null)
            registerHostWindowFocusGainedHandler(null)
            vdController.stopHosting()
            vdController.destroy()
        }
    }
    var showShizukuGuide by remember { mutableStateOf(false) }
    var appCenterNeedsFocus by remember { mutableStateOf(true) }
    var appCenterAllowImeTarget by remember { mutableStateOf(true) }

    // ---- 双模式路由状态（模式一经典工作台 vs 模式二渐进平铺多窗） ----
    var selectedWorkspaceMode by remember { mutableStateOf(ShellSettings.oneStepWorkspaceMode(appContext)) }
    var mode1SkipHub by remember { mutableStateOf(ShellSettings.oneStepMode1SkipHub(appContext)) }
    var mode2MaxPanes by remember { mutableStateOf(ShellSettings.oneStepMode2MaxPanes(appContext)) }
    var mode2AutoReplaceOldest by remember { mutableStateOf(ShellSettings.oneStepMode2AutoReplaceOldest(appContext)) }
    var mode2DesktopInterceptEnabled by remember { mutableStateOf(ShellSettings.oneStepMode2DesktopInterceptEnabled(appContext)) }
    var mode2DesktopWhitelist by remember { mutableStateOf(ShellSettings.oneStepMode2DesktopInterceptWhitelist(appContext)) }
    var hiddenAppKeys by remember { mutableStateOf(ShellSettings.oneStepHiddenApps(appContext)) }
    var pinnedAppKeysForMode2 by remember { mutableStateOf(ShellSettings.oneStepPinnedApps(appContext)) }
    var savedMode2Presets by remember {
        mutableStateOf(
            ShellSettings.oneStepMode2ComboPresets(appContext).mapNotNull { Mode2ComboPreset.deserialize(it) },
        )
    }
    var cornerTriggerPos by remember { mutableStateOf(ShellSettings.oneStepCornerTriggerPosition(appContext)) }
    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(appContext)) }
    var openSettingsFromHub by remember { mutableStateOf(false) }
    var showHubPinnedAppsPicker by remember { mutableStateOf(false) }
    var showHubHiddenAppsPicker by remember { mutableStateOf(false) }
    var showHubDesktopWhitelistPicker by remember { mutableStateOf(false) }
    var localHubLaunchCmd by remember { mutableStateOf<Mode2LaunchCommand?>(null) }

    val mode2Session = remember { Mode2TilingSessionState() }
    val pendingMode2Cmd by incomingMode2Command.collectAsStateWithLifecycle()
    val pendingCaptureLegacy by incomingCaptureApp.collectAsStateWithLifecycle()
    val suspendedSessionLabels by Mode2LaunchBridge.suspendedSessionLabels.collectAsStateWithLifecycle()

    var activeRoute by remember {
        val initialCmd = incomingMode2Command.value
        val init = when {
            initialCmd is Mode2LaunchCommand.OpenControlHub -> OneStepRootRoute.CONTROL_HUB
            initialCmd != null -> OneStepRootRoute.MODE2_TILING
            ShellSettings.oneStepHasPickedMode(appContext) &&
                selectedWorkspaceMode == OneStepWorkspaceMode.CLASSIC_WORKBENCH &&
                mode1SkipHub -> OneStepRootRoute.MODE1_CLASSIC
            else -> OneStepRootRoute.CONTROL_HUB
        }
        mutableStateOf(init)
    }

    var sharedAppsForMode2 by remember { mutableStateOf<List<InstalledLauncherApp>>(emptyList()) }
    var mode2AppsRefreshNonce by remember { mutableIntStateOf(0) }

    DisposableEffect(appContext) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val pkg = intent?.data?.schemeSpecificPart
                if (!pkg.isNullOrBlank()) {
                    AppIconCache.invalidatePackage(pkg)
                }
                EdgeSwipeAppDrawerOverlay.invalidateCache()
                mode2AppsRefreshNonce++
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    LaunchedEffect(activeRoute, shizukuStatus, mode2AppsRefreshNonce) {
        if (activeRoute != OneStepRootRoute.MODE1_CLASSIC) {
            val shellExec: (suspend (String) -> String?)? = if (shizukuStatus == com.qingke.desk.hosting.ShizukuStatus.READY) {
                { cmd ->
                    val res = vdController.execShellBounded(cmd)
                    if (res.isSuccess) res.stdout else null
                }
            } else {
                null
            }
            sharedAppsForMode2 = loadInstalledApps(context, shellExec = shellExec)
            ShellSettings.initDefaultNativeDirectAppsIfNeeded(
                appContext,
                sharedAppsForMode2.map { it.packageName },
            )
        }
    }

    val orderedAppsForMode2 = remember(sharedAppsForMode2, pinnedAppKeysForMode2) {
        sortAppsWithPinnedFirst(sharedAppsForMode2, pinnedAppKeysForMode2)
    }

    LaunchedEffect(pendingMode2Cmd) {
        val cmd = pendingMode2Cmd ?: return@LaunchedEffect
        when (cmd) {
            Mode2LaunchCommand.OpenControlHub -> {
                onConsumeMode2Command()
                activeRoute = OneStepRootRoute.CONTROL_HUB
            }
            Mode2LaunchCommand.OpenShizukuGuide -> {
                onConsumeMode2Command()
                showShizukuGuide = true
            }
            else -> {
                selectedWorkspaceMode = ShellSettings.setOneStepWorkspaceMode(appContext, OneStepWorkspaceMode.PROGRESSIVE_TILING)
                activeRoute = OneStepRootRoute.MODE2_TILING
            }
        }
    }

    LaunchedEffect(activeRoute) {
        hiddenAppKeys = ShellSettings.oneStepHiddenApps(appContext)
        pinnedAppKeysForMode2 = ShellSettings.oneStepPinnedApps(appContext)
        if (activeRoute == OneStepRootRoute.CONTROL_HUB) {
            savedMode2Presets = ShellSettings.oneStepMode2ComboPresets(appContext)
                .mapNotNull { Mode2ComboPreset.deserialize(it) }
            mode2DesktopInterceptEnabled = ShellSettings.oneStepMode2DesktopInterceptEnabled(appContext)
            mode2DesktopWhitelist = ShellSettings.oneStepMode2DesktopInterceptWhitelist(appContext)
        }
    }

    LaunchedEffect(pendingCaptureLegacy) {
        if (pendingCaptureLegacy != null && activeRoute == OneStepRootRoute.CONTROL_HUB) {
            activeRoute = OneStepRootRoute.MODE1_CLASSIC
        }
    }

    LaunchedEffect(showShizukuGuide, appCenterNeedsFocus, activeRoute) {
        onHostWindowFocusableChanged(showShizukuGuide || activeRoute == OneStepRootRoute.CONTROL_HUB || appCenterNeedsFocus)
    }
    LaunchedEffect(showShizukuGuide, appCenterAllowImeTarget, activeRoute) {
        onHostAllowImeTargetChanged(showShizukuGuide || activeRoute == OneStepRootRoute.CONTROL_HUB || appCenterAllowImeTarget)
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
                hasOverlayPermission = Settings.canDrawOverlays(appContext)
                cornerTriggerPos = ShellSettings.oneStepCornerTriggerPosition(appContext)
                hiddenAppKeys = ShellSettings.oneStepHiddenApps(appContext)
                pinnedAppKeysForMode2 = ShellSettings.oneStepPinnedApps(appContext)
                mode2AppsRefreshNonce++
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

    var initialAppsReady by remember { mutableStateOf(activeRoute != OneStepRootRoute.MODE1_CLASSIC) }
    LaunchedEffect(activeRoute) {
        if (activeRoute != OneStepRootRoute.MODE1_CLASSIC) {
            initialAppsReady = true
        }
        onSystemBarsConfigChanged()
    }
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
            } else when (activeRoute) {
                OneStepRootRoute.CONTROL_HUB -> {
                    ModeControlHubScreen(
                        selectedMode = selectedWorkspaceMode,
                        shizukuStatus = shizukuStatus,
                        hasOverlayPermission = hasOverlayPermission,
                        cornerTriggerPosition = cornerTriggerPos,
                        mode1SkipHub = mode1SkipHub,
                        mode2MaxPanes = mode2MaxPanes,
                        mode2AutoReplaceOldest = mode2AutoReplaceOldest,
                        mode2DesktopInterceptEnabled = mode2DesktopInterceptEnabled,
                        mode2DesktopWhitelistCount = mode2DesktopWhitelist.size,
                        hiddenAppCount = hiddenAppKeys.size,
                        savedMode2Presets = savedMode2Presets,
                        suspendedSessionLabels = suspendedSessionLabels,
                        onSelectMode = { mode ->
                            selectedWorkspaceMode = ShellSettings.setOneStepWorkspaceMode(appContext, mode)
                            CornerQuickTriggerService.sync(appContext)
                            CornerQuickTriggerService.syncDesktopIntercept(appContext)
                        },
                        onOpenShizukuGuide = { showShizukuGuide = true },
                        onRequestOverlayPermission = onOpenOverlayPermission,
                        onCornerTriggerPositionChange = { pos ->
                            cornerTriggerPos = ShellSettings.setOneStepCornerTriggerPosition(appContext, pos)
                            CornerQuickTriggerService.sync(appContext)
                        },
                        onMode1SkipHubChange = { skip ->
                            mode1SkipHub = ShellSettings.setOneStepMode1SkipHub(appContext, skip)
                        },
                        onMode2MaxPanesChange = { max ->
                            mode2MaxPanes = ShellSettings.setOneStepMode2MaxPanes(appContext, max)
                        },
                        onMode2AutoReplaceOldestChange = { auto ->
                            mode2AutoReplaceOldest = ShellSettings.setOneStepMode2AutoReplaceOldest(appContext, auto)
                        },
                        onMode2DesktopInterceptEnabledChange = { enabled ->
                            mode2DesktopInterceptEnabled = ShellSettings.setOneStepMode2DesktopInterceptEnabled(appContext, enabled)
                            CornerQuickTriggerService.syncDesktopIntercept(appContext)
                            if (enabled && mode2DesktopWhitelist.isEmpty()) {
                                showHubDesktopWhitelistPicker = true
                            }
                        },
                        onOpenDesktopWhitelistPicker = { showHubDesktopWhitelistPicker = true },
                        onLaunchMode2Preset = { preset ->
                            selectedWorkspaceMode = ShellSettings.setOneStepWorkspaceMode(appContext, OneStepWorkspaceMode.PROGRESSIVE_TILING)
                            localHubLaunchCmd = Mode2LaunchCommand.LaunchComboPreset(preset.id)
                            activeRoute = OneStepRootRoute.MODE2_TILING
                        },
                        onOpenPinnedAppsPicker = { showHubPinnedAppsPicker = true },
                        onOpenHiddenAppsPicker = { showHubHiddenAppsPicker = true },
                        onOpenFullSettings = {
                            openSettingsFromHub = true
                            activeRoute = OneStepRootRoute.MODE1_CLASSIC
                        },
                        onResumeSuspendedSession = {
                            selectedWorkspaceMode = ShellSettings.setOneStepWorkspaceMode(appContext, OneStepWorkspaceMode.PROGRESSIVE_TILING)
                            activeRoute = OneStepRootRoute.MODE2_TILING
                        },
                        onConfirmEnterSelectedMode = {
                            ShellSettings.setOneStepWorkspaceMode(appContext, selectedWorkspaceMode)
                            if (selectedWorkspaceMode == OneStepWorkspaceMode.PROGRESSIVE_TILING) {
                                CornerQuickTriggerService.sync(appContext)
                                CornerQuickTriggerService.syncDesktopIntercept(appContext)
                                showToast("模式二已开启，在侧边小白条上下滑动呼出全局索引")
                                onExitToDesktop()
                            } else {
                                mode2Session.closeAll(vdController)
                                CornerQuickTriggerService.sync(appContext)
                                CornerQuickTriggerService.syncDesktopIntercept(appContext)
                                openSettingsFromHub = false
                                activeRoute = OneStepRootRoute.MODE1_CLASSIC
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (showHubPinnedAppsPicker) {
                        OneStepPinAppsDialog(
                            allApps = sharedAppsForMode2,
                            initialPinned = pinnedAppKeysForMode2,
                            onSave = { selected ->
                                pinnedAppKeysForMode2 = ShellSettings.setOneStepPinnedApps(appContext, selected)
                                EdgeSwipeAppDrawerOverlay.invalidateCache()
                                showHubPinnedAppsPicker = false
                                showToast("已更新全局索引优先排序应用")
                            },
                            onDismiss = { showHubPinnedAppsPicker = false },
                        )
                    }
                    if (showHubHiddenAppsPicker) {
                        OneStepPinAppsDialog(
                            allApps = sharedAppsForMode2,
                            initialPinned = hiddenAppKeys,
                            titlePrefix = "隐私应用隐藏",
                            subtitle = "勾选的应用及其分身将被隐藏，不会出现在模式一与模式二的应用列表、搜索栏及侧滑索引中；可随时在此取消勾选恢复显示。",
                            headerIcon = Icons.Default.VisibilityOff,
                            accentColor = Color(0xFFA78BFA),
                            sortSelectedFirst = true,
                            onSave = { selected ->
                                hiddenAppKeys = ShellSettings.setOneStepHiddenApps(appContext, selected)
                                showHubHiddenAppsPicker = false
                                showToast(
                                    if (hiddenAppKeys.isEmpty()) "已取消全部隐私应用隐藏"
                                    else "已隐藏 ${hiddenAppKeys.size} 个隐私应用",
                                )
                            },
                            onDismiss = { showHubHiddenAppsPicker = false },
                        )
                    }
                    if (showHubDesktopWhitelistPicker) {
                        val nativeDirectSet = remember(sharedAppsForMode2.size) {
                            ShellSettings.oneStepNativeDirectApps(appContext).toSet()
                        }
                        val eligibleApps = remember(sharedAppsForMode2, nativeDirectSet) {
                            sharedAppsForMode2.filterNot {
                                it.packageName in nativeDirectSet || it.appKey in nativeDirectSet
                            }
                        }
                        OneStepPinAppsDialog(
                            allApps = eligibleApps,
                            initialPinned = mode2DesktopWhitelist,
                            titlePrefix = "桌面点击接管白名单",
                            subtitle = "已自动过滤支付/银行/相机直出名单；勾选的应用从桌面点开后将自动进入模式二",
                            usePackageNameKey = true,
                            onSave = { selected ->
                                mode2DesktopWhitelist = ShellSettings.setOneStepMode2DesktopInterceptWhitelist(appContext, selected)
                                CornerQuickTriggerService.syncDesktopIntercept(appContext)
                                showHubDesktopWhitelistPicker = false
                                showToast("已保存桌面接管白名单（${mode2DesktopWhitelist.size} 项）")
                            },
                            onDismiss = { showHubDesktopWhitelistPicker = false },
                        )
                    }
                }

                OneStepRootRoute.MODE2_TILING -> {
                    val hubCmdFlow = remember { MutableStateFlow<Mode2LaunchCommand?>(null) }
                    LaunchedEffect(localHubLaunchCmd) {
                        if (localHubLaunchCmd != null) {
                            hubCmdFlow.value = localHubLaunchCmd
                        }
                    }
                    val combinedCommandFlow = if (localHubLaunchCmd != null) hubCmdFlow else incomingMode2Command
                    Mode2TilingWorkspaceScreen(
                        session = mode2Session,
                        shizukuStatus = shizukuStatus,
                        vdController = vdController,
                        allApps = orderedAppsForMode2,
                        hiddenAppKeys = hiddenAppKeys,
                        incomingCommand = combinedCommandFlow,
                        onConsumeIncomingCommand = {
                            if (localHubLaunchCmd != null) {
                                localHubLaunchCmd = null
                                hubCmdFlow.value = null
                            } else {
                                onConsumeMode2Command()
                            }
                        },
                        onOpenShizukuGuide = { showShizukuGuide = true },
                        onOpenControlHub = { activeRoute = OneStepRootRoute.CONTROL_HUB },
                        onExitToDesktop = onExitToDesktop,
                        onHostAllowImeTargetChanged = { allowIme -> appCenterAllowImeTarget = allowIme },
                        onMessage = showToast,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                OneStepRootRoute.MODE1_CLASSIC -> {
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
                        onHostAllowImeTargetChanged = { allowIme -> appCenterAllowImeTarget = allowIme },
                        onRestartApp = onRestartApp,
                        initialOpenSettings = openSettingsFromHub,
                        onOpenModeHub = {
                            openSettingsFromHub = false
                            activeRoute = OneStepRootRoute.CONTROL_HUB
                        },
                        onSettingsDismissed = {
                            if (openSettingsFromHub && selectedWorkspaceMode == OneStepWorkspaceMode.PROGRESSIVE_TILING) {
                                openSettingsFromHub = false
                                activeRoute = OneStepRootRoute.CONTROL_HUB
                            } else {
                                openSettingsFromHub = false
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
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
