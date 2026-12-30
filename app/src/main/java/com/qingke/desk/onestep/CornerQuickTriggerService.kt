package com.qingke.desk.onestep

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.qingke.desk.core.data.CornerTriggerPosition
import com.qingke.desk.core.data.OneStepWorkspaceMode
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.hosting.IHostShell
import com.qingke.desk.hosting.R as HostingR
import com.qingke.desk.hosting.ShellCommandSecurity
import com.qingke.desk.hosting.ShellPort
import com.qingke.desk.hosting.ShizukuGate
import com.qingke.desk.hosting.ShizukuStatus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.hypot

internal fun isCornerDiagonalSwipeTriggered(
    isRightCorner: Boolean,
    dx: Float,
    dy: Float,
    minDistancePx: Float,
): Boolean {
    if (minDistancePx <= 1f) return false
    val inwardX = if (isRightCorner) -dx else dx
    if (inwardX <= minDistancePx * 0.35f || dy <= minDistancePx * 0.35f) return false
    if (hypot(inwardX, dy) < minDistancePx) return false
    val slope = dy / inwardX
    return slope in 0.32f..3.1f
}

internal fun isEdgeSideSwipeTriggered(
    isRightEdge: Boolean,
    dx: Float,
    dy: Float,
    minDistancePx: Float,
): Boolean {
    if (minDistancePx <= 1f) return false
    val inwardX = if (isRightEdge) -dx else dx
    if (inwardX < minDistancePx) return false
    return abs(dy) <= inwardX * 1.45f
}

private val NEXT_NON_ZERO_DISPLAY_REGEX = Regex("""(?m)^\s*Display #(?!0\b)\d+""")
private val FOREGROUND_ACTIVITY_REGEX =
    Regex("""(?:topResumedActivity|mResumedActivity|ResumedActivity|mFocusedApp)\s*[:=].*?([a-zA-Z0-9._]+)/([a-zA-Z0-9._$]+)""")

internal fun parseForegroundComponentFromDumpsys(dumpsysOut: String): Pair<String, String>? {
    if (dumpsysOut.isBlank()) return null
    val afterDisplay0 = dumpsysOut.substringAfter("Display #0", dumpsysOut)
    val nextDisplayMatch = NEXT_NON_ZERO_DISPLAY_REGEX.find(afterDisplay0)
    val display0Section = if (nextDisplayMatch != null) {
        afterDisplay0.substring(0, nextDisplayMatch.range.first)
    } else {
        afterDisplay0
    }
    val match = FOREGROUND_ACTIVITY_REGEX.findAll(display0Section).firstOrNull() ?: return null
    val pkg = match.groupValues[1].trim()
    val rawAct = match.groupValues[2].trim()
    if (pkg.isEmpty() || rawAct.isEmpty()) return null
    val fullAct = if (rawAct.startsWith(".")) "$pkg$rawAct" else rawAct
    return pkg to fullAct
}

/**
 * 进程内安全通道：由 [CornerQuickTriggerService] 颁发一次性高熵 nonce，
 * [MainActivity] 凭 nonce 换取待捕获的前台应用信息，杜绝外部导出 Intent 伪造注入。
 */
internal object PendingCaptureBridge {
    private val TOKEN_TTL_NS = TimeUnit.SECONDS.toNanos(15L)
    private val lock = Any()
    private val secureRandom = SecureRandom()

    private data class Entry(
        val nonce: String,
        val packageName: String,
        val activityName: String,
        val expiresAtNs: Long,
    )

    private var pending: Entry? = null

    fun issue(packageName: String, activityName: String): String? {
        if (!ShellCommandSecurity.isValidPackageName(packageName) ||
            !ShellCommandSecurity.isValidActivityName(activityName)
        ) {
            return null
        }
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        synchronized(lock) {
            pending = Entry(
                nonce = nonce,
                packageName = packageName,
                activityName = activityName,
                expiresAtNs = System.nanoTime() + TOKEN_TTL_NS,
            )
        }
        return nonce
    }

    fun consume(nonce: String?): Pair<String, String>? {
        if (nonce.isNullOrBlank()) return null
        synchronized(lock) {
            val cur = pending ?: return null
            pending = null
            if (System.nanoTime() > cur.expiresAtNs) return null
            if (cur.nonce != nonce) return null
            return cur.packageName to cur.activityName
        }
    }

    fun clear() {
        synchronized(lock) { pending = null }
    }
}

class CornerQuickTriggerService : Service() {

    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private var rightHotspotView: CornerHotspotView? = null
    private var rightHotspotParams: WindowManager.LayoutParams? = null
    private var leftHotspotView: CornerHotspotView? = null
    private var leftHotspotParams: WindowManager.LayoutParams? = null
    private val drawerOverlay by lazy { EdgeSwipeAppDrawerOverlay(this, wm) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "onestep-corner-trigger").apply { isDaemon = true }
    }
    private val appLoadExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "onestep-corner-apps").apply { isDaemon = true }
    }
    private val shellPortLock = Any()

    @Volatile
    private var persistentShellPort: ShellPort? = null

    @Volatile
    private var cachedShizukuReady: Boolean = true

    private var shizukuBinderSubscription: AutoCloseable? = null
    private var packageChangeReceiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = WeakReference(this)
        if (!promoteToForeground()) {
            stopSelf()
            return
        }
        registerPackageChangeReceiver()
        shizukuBinderSubscription = ShizukuGate.registerBinderLifecycleListener {
            refreshShizukuVisualStatus()
            if (cachedShizukuReady) {
                syncDesktopInterceptConfigAsync()
                warmUpMode2AppsAsync(forceRefresh = true)
            }
        }
        ShellPort.globalDesktopInterceptListener = { pkg, act, userId, _ ->
            handleDesktopWhitelistLaunched(pkg, act, userId)
        }
        refreshShizukuVisualStatus()
        warmUpShellAsync()
        syncDesktopInterceptConfigAsync()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_TRIGGER) {
            ShellSettings.setOneStepCornerTriggerEnabled(this, false)
            if (ShellSettings.oneStepWorkspaceMode(this) == OneStepWorkspaceMode.PROGRESSIVE_TILING) {
                ShellSettings.setOneStepWorkspaceMode(this, OneStepWorkspaceMode.CLASSIC_WORKBENCH)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val mode2Active = ShellSettings.oneStepWorkspaceMode(this) == OneStepWorkspaceMode.PROGRESSIVE_TILING
        if ((!mode2Active && !ShellSettings.oneStepCornerTriggerEnabled(this)) || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        refreshShizukuVisualStatus()
        rebuildHotspots()
        updateHotspotVisibility()
        warmUpShellAsync()
        syncDesktopInterceptConfigAsync()
        warmUpMode2AppsAsync(forceRefresh = false)
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebuildHotspots()
        updateHotspotVisibility()
    }

    override fun onDestroy() {
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        unregisterPackageChangeReceiver()
        runCatching { shizukuBinderSubscription?.close() }
        shizukuBinderSubscription = null
        ShellPort.globalDesktopInterceptListener = null
        ShellPort.syncDesktopInterceptPackages(emptySet())
        mainHandler.removeCallbacksAndMessages(null)
        drawerOverlay.dismiss()
        removeHotspots()
        bgExecutor.shutdownNow()
        appLoadExecutor.shutdownNow()
        synchronized(shellPortLock) {
            persistentShellPort?.close()
            persistentShellPort = null
        }
        super.onDestroy()
    }

    private fun registerPackageChangeReceiver() {
        if (packageChangeReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val pkg = intent?.data?.schemeSpecificPart
                if (!pkg.isNullOrBlank()) {
                    com.qingke.desk.shell.AppIconCache.invalidatePackage(pkg)
                }
                EdgeSwipeAppDrawerOverlay.invalidateCache()
                warmUpMode2AppsAsync(forceRefresh = true)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        runCatching {
            ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            packageChangeReceiver = receiver
        }.onFailure {
            HostLog.w("CornerQuickTriggerService registerPackageChangeReceiver failed: ${it.javaClass.simpleName}")
        }
    }

    private fun unregisterPackageChangeReceiver() {
        val receiver = packageChangeReceiver ?: return
        packageChangeReceiver = null
        runCatching { unregisterReceiver(receiver) }
    }

    private fun buildBlockingShellExec(shell: IHostShell?): ((String) -> String?)? {
        if (shell == null) return null
        return { cmd ->
            val res = runCatching { shell.execBounded(cmd, 120_000) }.getOrNull()
            if (res != null && res.firstOrNull()?.toIntOrNull() == 0) {
                res.getOrNull(1)
            } else {
                null
            }
        }
    }

    private fun warmUpMode2AppsAsync(forceRefresh: Boolean) {
        EdgeSwipeAppDrawerOverlay.warmUpAsync(
            context = this,
            executor = appLoadExecutor,
            shellProvider = { buildBlockingShellExec(resolveShellForCornerTrigger()) },
            forceRefresh = forceRefresh,
        )
    }

    private fun refreshShizukuVisualStatus() {
        val ready = ShizukuGate.status(applicationContext) == ShizukuStatus.READY
        cachedShizukuReady = ready
        mainHandler.post {
            rightHotspotView?.invalidate()
            leftHotspotView?.invalidate()
        }
    }

    private fun syncDesktopInterceptConfigAsync() {
        runCatching {
            bgExecutor.execute {
                val mode2Active = ShellSettings.oneStepWorkspaceMode(applicationContext) == OneStepWorkspaceMode.PROGRESSIVE_TILING
                val enabled = mode2Active && ShellSettings.oneStepMode2DesktopInterceptEnabled(applicationContext)
                if (!enabled) {
                    ShellPort.syncDesktopInterceptPackages(emptySet())
                    return@execute
                }
                val nativeDirect = ShellSettings.oneStepNativeDirectApps(applicationContext).toSet()
                val whitelist = ShellSettings.oneStepMode2DesktopInterceptWhitelist(applicationContext)
                    .map { it.trim().substringBefore('@') }
                    .filter { it.isNotEmpty() && it !in nativeDirect && it != packageName }
                    .toSet()
                if (whitelist.isEmpty()) {
                    ShellPort.syncDesktopInterceptPackages(emptySet())
                    return@execute
                }
                // 确保 Shell 进程已连接并注册了 ITaskStackListener
                resolveShellForCornerTrigger()
                ShellPort.syncDesktopInterceptPackages(whitelist)
            }
        }
    }

    private fun handleDesktopWhitelistLaunched(pkg: String, rawAct: String, userId: Int) {
        if (isHostForeground) return
        if (ShellSettings.oneStepWorkspaceMode(applicationContext) != OneStepWorkspaceMode.PROGRESSIVE_TILING) return
        if (!ShellSettings.oneStepMode2DesktopInterceptEnabled(applicationContext)) return
        val nativeDirect = ShellSettings.oneStepNativeDirectApps(applicationContext).toSet()
        val appKey = if (userId == 0) pkg else "$pkg@$userId"
        if (pkg in nativeDirect || appKey in nativeDirect) return
        val whitelist = ShellSettings.oneStepMode2DesktopInterceptWhitelist(applicationContext).toSet()
        if (pkg !in whitelist && appKey !in whitelist) return

        val resolvedAct = rawAct.ifBlank {
            packageManager.getLaunchIntentForPackage(pkg)?.component?.className.orEmpty()
        }
        if (resolvedAct.isBlank()) return
        val label = resolveAppDisplayLabel(pkg, userId)
        HostLog.i("CornerQuickTriggerService desktop whitelist intercepted $pkg@u$userId -> Mode 2")
        dispatchMode2CommandToMain(
            Mode2LaunchCommand.OpenSingle(
                packageName = pkg,
                activityName = resolvedAct,
                userId = userId,
                label = label,
                adoptFromDefaultDisplay = true,
            ),
        )
    }

    private fun promoteToForeground(): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "一步侧边快捷呼出",
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    description = "在屏幕侧边小白条上下滑动呼出全局索引，长按可上下调位置"
                    setShowBadge(false)
                },
            )
        }
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_WORKSPACE,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, CornerQuickTriggerService::class.java).apply {
            action = ACTION_STOP_TRIGGER
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQ_STOP_TRIGGER,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("One Step 侧边呼出已开启")
            .setContentText("在屏幕侧边小白条上下滑动呼出全局索引，长按可上下调位置")
            .setSmallIcon(HostingR.drawable.ic_stat_onestep)
            .setContentIntent(contentPendingIntent)
            .addAction(0, "关闭侧边呼出", stopPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        return runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            true
        }.onFailure {
            HostLog.w("CornerQuickTriggerService startForeground failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    private fun rebuildHotspots() {
        removeHotspots()
        if (!Settings.canDrawOverlays(this)) return
        val pos = ShellSettings.oneStepCornerTriggerPosition(this)
        if (pos == CornerTriggerPosition.TOP_RIGHT || pos == CornerTriggerPosition.BOTH) {
            rightHotspotView = attachHotspot(isRightCorner = true)
        }
        if (pos == CornerTriggerPosition.TOP_LEFT || pos == CornerTriggerPosition.BOTH) {
            leftHotspotView = attachHotspot(isRightCorner = false)
        }
        updateHotspotVisibility()
    }

    private fun currentScreenHeightPx(minHeightPx: Int): Int {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds.height()
        } else {
            resources.displayMetrics.heightPixels
        }
        return raw.coerceAtLeast(minHeightPx)
    }

    private fun statusBarHeightPx(): Int {
        val density = resources.displayMetrics.density
        val minFallback = (32f * density).toInt()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val topInset = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout(),
            ).top
            return topInset.coerceAtLeast(minFallback)
        }
        return minFallback
    }

    private fun navBarHeightPx(): Int {
        val density = resources.displayMetrics.density
        val minFallback = (24f * density).toInt()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bottomInset = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.navigationBars(),
            ).bottom
            return bottomInset.coerceAtLeast(minFallback)
        }
        return (48f * density).toInt().coerceAtLeast(minFallback)
    }

    private fun computeHotspotYRange(heightPx: Int): IntRange {
        val density = resources.displayMetrics.density
        val screenH = currentScreenHeightPx(heightPx + 200)
        val minY = statusBarHeightPx() + (24f * density).toInt()
        val maxY = (screenH - navBarHeightPx() - heightPx - (24f * density).toInt()).coerceAtLeast(minY)
        return minY..maxY
    }

    private fun resolveInitialHotspotY(heightPx: Int): Int {
        val screenH = currentScreenHeightPx(heightPx + 200)
        val yRange = computeHotspotYRange(heightPx)
        val ratio = ShellSettings.oneStepCornerTriggerYRatio(this)
        return (screenH * ratio - heightPx / 2f).toInt().coerceIn(yRange.first, yRange.last)
    }

    private fun updateHotspotY(isRightCorner: Boolean, rawY: Int, persist: Boolean) {
        val targetView = if (isRightCorner) rightHotspotView else leftHotspotView
        val targetParams = if (isRightCorner) rightHotspotParams else leftHotspotParams
        val heightPx = targetParams?.height ?: return
        val yRange = computeHotspotYRange(heightPx)
        val clampedY = rawY.coerceIn(yRange.first, yRange.last)
        if (targetView != null && targetParams.y != clampedY) {
            targetParams.y = clampedY
            runCatching { wm.updateViewLayout(targetView, targetParams) }
                .onFailure { HostLog.w("CornerQuickTriggerService updateViewLayout(target) failed: ${it.javaClass.simpleName}") }
        }
        val otherView = if (isRightCorner) leftHotspotView else rightHotspotView
        val otherParams = if (isRightCorner) leftHotspotParams else rightHotspotParams
        if (otherView != null && otherParams != null && otherParams.y != clampedY) {
            otherParams.y = clampedY
            runCatching { wm.updateViewLayout(otherView, otherParams) }
                .onFailure { HostLog.w("CornerQuickTriggerService updateViewLayout(other) failed: ${it.javaClass.simpleName}") }
        }
        if (persist) {
            val screenH = currentScreenHeightPx(heightPx + 200)
            val ratio = (clampedY + heightPx / 2f) / screenH.toFloat()
            ShellSettings.setOneStepCornerTriggerYRatio(this, ratio)
        }
    }

    private fun attachHotspot(isRightCorner: Boolean): CornerHotspotView? {
        val density = resources.displayMetrics.density
        val widthPx = (22f * density).toInt().coerceAtLeast(36)
        val heightPx = (96f * density).toInt().coerceAtLeast(120)
        val params = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or if (isRightCorner) Gravity.END else Gravity.START
            x = 0
            y = resolveInitialHotspotY(heightPx)
        }
        val view = CornerHotspotView(
            context = this,
            isRightCorner = isRightCorner,
            isMode2Provider = {
                ShellSettings.oneStepWorkspaceMode(this) == OneStepWorkspaceMode.PROGRESSIVE_TILING
            },
            isShizukuReadyProvider = { cachedShizukuReady },
            onDraggingY = { newY -> updateHotspotY(isRightCorner, newY, persist = false) },
            onCommitY = { newY -> updateHotspotY(isRightCorner, newY, persist = true) },
            onTriggered = { launchOneStepFromCorner(isRightCorner = isRightCorner) },
            onVerticalScrubStart = { rawX, rawY ->
                startMode2GlobalIndexScrub(isRightCorner = isRightCorner, rawX = rawX, rawY = rawY)
            },
            onVerticalScrubMove = { rawX, rawY ->
                drawerOverlay.onExternalScrubMove(rawX, rawY)
            },
            onVerticalScrubEnd = { cancelled ->
                drawerOverlay.onExternalScrubEnd(cancelled)
            },
        )
        return runCatching {
            wm.addView(view, params)
            if (isRightCorner) rightHotspotParams = params else leftHotspotParams = params
            view
        }.onFailure {
            HostLog.w("CornerQuickTriggerService addView failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    private fun removeHotspots() {
        rightHotspotView?.let {
            runCatching { wm.removeViewImmediate(it) }
                .onFailure { err -> HostLog.w("CornerQuickTriggerService removeView(right) failed: ${err.javaClass.simpleName}") }
        }
        rightHotspotView = null
        rightHotspotParams = null
        leftHotspotView?.let {
            runCatching { wm.removeViewImmediate(it) }
                .onFailure { err -> HostLog.w("CornerQuickTriggerService removeView(left) failed: ${err.javaClass.simpleName}") }
        }
        leftHotspotView = null
        leftHotspotParams = null
    }

    private fun updateHotspotVisibility() {
        val pauseLandscape = ShellSettings.oneStepCornerTriggerPauseLandscape(this)
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val shouldHide = isHostForeground || (pauseLandscape && isLandscape)
        val vis = if (shouldHide) View.GONE else View.VISIBLE
        if (shouldHide) {
            drawerOverlay.dismiss()
        }
        rightHotspotView?.visibility = vis
        leftHotspotView?.visibility = vis
    }

    private fun getOrCreatePersistentPort(): ShellPort = synchronized(shellPortLock) {
        persistentShellPort ?: ShellPort(applicationContext).also { persistentShellPort = it }
    }

    private fun warmUpShellAsync() {
        if (ShellPort.getActiveShell() != null) return
        runCatching {
            bgExecutor.execute {
                if (ShellPort.getActiveShell() != null) return@execute
                if (ShizukuGate.status(applicationContext) != ShizukuStatus.READY) return@execute
                val port = getOrCreatePersistentPort()
                val ok = runCatching {
                    runBlocking {
                        withTimeoutOrNull(3500L) {
                            port.execBounded("echo ok", 256).isSuccess
                        }
                    }
                }.getOrNull() == true
                if (ok && EdgeSwipeAppDrawerOverlay.needsRefresh(hasShellNow = true)) {
                    warmUpMode2AppsAsync(forceRefresh = true)
                }
            }
        }
    }

    private fun resolveShellForCornerTrigger(): IHostShell? {
        ShellPort.getActiveShell()?.let { return it }
        if (ShizukuGate.status(applicationContext) != ShizukuStatus.READY) {
            return null
        }
        val port = getOrCreatePersistentPort()
        val probeOk = runCatching {
            runBlocking {
                withTimeoutOrNull(3500L) {
                    port.execBounded("echo ok", 1024).isSuccess
                }
            }
        }.getOrNull() == true
        return if (probeOk) ShellPort.getActiveShell() else ShellPort.getActiveShell()
    }

    private fun launchOneStepFromCorner(isRightCorner: Boolean = true) {
        if (ShellSettings.oneStepWorkspaceMode(this) == OneStepWorkspaceMode.PROGRESSIVE_TILING) {
            openMode2DrawerOverlay(isRightCorner = isRightCorner)
            return
        }
        val captureEnabled = ShellSettings.oneStepCornerTriggerCaptureApp(this)
        bgExecutor.execute {
            val shell = resolveShellForCornerTrigger()
            var capturePkg: String? = null
            var captureAct: String? = null
            if (captureEnabled && shell != null) {
                val res = runCatching {
                    shell.execBounded(
                        "dumpsys activity activities | grep -E 'Display #|topResumedActivity|mResumedActivity|ResumedActivity:|mFocusedApp'",
                        120_000,
                    )
                }.getOrNull()
                val stdout = res?.getOrNull(1).orEmpty()
                val parsed = parseForegroundComponentFromDumpsys(stdout)
                if (parsed != null &&
                    parsed.first != packageName &&
                    parsed.first != "com.android.systemui" &&
                    !parsed.first.contains("launcher", ignoreCase = true)
                ) {
                    capturePkg = parsed.first
                    captureAct = parsed.second
                } else if (HostLog.isFileLoggingEnabled) {
                    HostLog.d("CornerQuickTriggerService foreground parse empty/filtered: parsed=$parsed")
                }
            }

            val captureNonce = if (!capturePkg.isNullOrBlank() && !captureAct.isNullOrBlank()) {
                PendingCaptureBridge.issue(capturePkg, captureAct)
            } else {
                null
            }

            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                )
                if (!captureNonce.isNullOrBlank()) {
                    putExtra(EXTRA_CAPTURE_NONCE, captureNonce)
                }
            }
            var launchedViaShell = false
            if (shell != null) {
                val extraArgs = if (!captureNonce.isNullOrBlank()) {
                    " --es $EXTRA_CAPTURE_NONCE ${ShellCommandSecurity.shellSingleQuote(captureNonce)}"
                } else {
                    ""
                }
                val componentArg = ShellCommandSecurity.shellSingleQuote("$packageName/${MainActivity::class.java.name}")
                // 0x30020000 = FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_SINGLE_TOP | FLAG_ACTIVITY_REORDER_TO_FRONT
                val res = runCatching {
                    shell.exec("/system/bin/am start -f 0x30020000$extraArgs -n $componentArg")
                }.getOrNull()
                launchedViaShell = res?.firstOrNull()?.toIntOrNull() == 0
            }
            if (!launchedViaShell) {
                runCatching { startActivity(intent) }
                    .onFailure { HostLog.w("CornerQuickTriggerService startActivity failed: ${it.message}") }
            }
        }
    }

    private fun startMode2GlobalIndexScrub(isRightCorner: Boolean, rawX: Float, rawY: Float): Boolean {
        if (isHostForeground || !Settings.canDrawOverlays(this)) return false
        val apps = EdgeSwipeAppDrawerOverlay.peekCachedAllAlphabetApps()
            ?: EdgeSwipeAppDrawerOverlay.loadAllAlphabetApps(this)
        if (apps.isEmpty()) return false

        val probeLatch = CountDownLatch(1)
        val probeResultRef = AtomicReference<Pair<CapturedNativeTask?, Boolean>>(null to false)
        val suspendedLabels = Mode2LaunchBridge.suspendedSessionLabels.value
        val shizukuReadyNow = ShizukuGate.status(applicationContext) == ShizukuStatus.READY
        cachedShizukuReady = shizukuReadyNow

        val shown = drawerOverlay.showForExternalScrub(
            isRightEdge = isRightCorner,
            initialRawX = rawX,
            initialRawY = rawY,
            allApps = apps,
            suspendedSessionLabels = suspendedLabels,
            shizukuReady = shizukuReadyNow,
            onPickApp = { pickedApp, wantPair ->
                if (!shizukuReadyNow) {
                    // 托管通道断开时优雅降级：直接以系统原生全屏打开目标应用，绝不报错或假死
                    ShellSettings.recordOneStepMode2RecentApp(this, pickedApp.appKey)
                    com.qingke.desk.shell.launchOnNativeDisplay(
                        this,
                        com.qingke.desk.hosting.HostTarget(
                            packageName = pickedApp.packageName,
                            activityName = pickedApp.activityName,
                            label = pickedApp.label,
                            userId = pickedApp.userId,
                        ),
                    )
                    mainHandler.post {
                        Toast.makeText(
                            applicationContext,
                            "托管通道未连接，已使用原生屏打开「${pickedApp.label}」",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    return@showForExternalScrub
                }
                bgExecutor.execute {
                    runCatching { probeLatch.await(160L, TimeUnit.MILLISECONDS) }
                    val (nativeTask, blocked) = probeResultRef.get()
                    val cmd = if (wantPair && nativeTask != null && !blocked && pickedApp.appKey != nativeTask.appKey) {
                        Mode2LaunchCommand.SplitNativePair(
                            nativeTask = nativeTask,
                            addedPackage = pickedApp.packageName,
                            addedActivity = pickedApp.activityName,
                            addedUserId = pickedApp.userId,
                            addedLabel = pickedApp.label,
                        )
                    } else {
                        Mode2LaunchCommand.OpenSingle(
                            packageName = pickedApp.packageName,
                            activityName = pickedApp.activityName,
                            userId = pickedApp.userId,
                            label = pickedApp.label,
                            adoptFromDefaultDisplay = false,
                        )
                    }
                    dispatchMode2CommandToMain(cmd)
                }
            },
            onCommand = { cmd -> dispatchMode2CommandToMain(cmd) },
        )
        if (!shown) return false
        if (!shizukuReadyNow) {
            probeLatch.countDown()
            if (EdgeSwipeAppDrawerOverlay.needsRefresh(hasShellNow = false)) {
                runCatching {
                    appLoadExecutor.execute {
                        val freshApps = EdgeSwipeAppDrawerOverlay.loadAllAlphabetApps(
                            context = this,
                            shellExec = null,
                            forceRefresh = true,
                        )
                        if (freshApps.isNotEmpty()) {
                            mainHandler.post {
                                if (drawerOverlay.isShowing) {
                                    drawerOverlay.updateApps(freshApps)
                                }
                            }
                        }
                    }
                }
            }
            return true
        }

        bgExecutor.execute {
            var resolvedShell: IHostShell? = null
            try {
                val shell = resolveShellForCornerTrigger()
                resolvedShell = shell
                val nativeTask = detectForegroundNativeTask(shell)
                val nativeDirectSet = ShellSettings.oneStepNativeDirectApps(this).toSet()
                val blocked = nativeTask != null &&
                    (nativeTask.packageName in nativeDirectSet || nativeTask.appKey in nativeDirectSet)
                probeResultRef.set(nativeTask to blocked)
                mainHandler.post {
                    if (drawerOverlay.isShowing) {
                        drawerOverlay.updateForegroundContext(nativeTask, blocked)
                    }
                }
            } finally {
                probeLatch.countDown()
            }
            val shellForApps = resolvedShell
            if (EdgeSwipeAppDrawerOverlay.needsRefresh(hasShellNow = shellForApps != null)) {
                runCatching {
                    appLoadExecutor.execute {
                        val freshApps = EdgeSwipeAppDrawerOverlay.loadAllAlphabetApps(
                            context = this,
                            shellExec = buildBlockingShellExec(shellForApps),
                            forceRefresh = true,
                        )
                        if (freshApps.isNotEmpty()) {
                            mainHandler.post {
                                if (drawerOverlay.isShowing) {
                                    drawerOverlay.updateApps(freshApps)
                                }
                            }
                        }
                    }
                }
            }
        }
        return true
    }

    private fun openMode2DrawerOverlay(isRightCorner: Boolean) {
        val screenW = resources.displayMetrics.widthPixels.toFloat()
        val screenH = resources.displayMetrics.heightPixels.toFloat()
        val yRatio = ShellSettings.oneStepCornerTriggerYRatio(this)
        startMode2GlobalIndexScrub(
            isRightCorner = isRightCorner,
            rawX = if (isRightCorner) screenW - 4f else 4f,
            rawY = screenH * yRatio,
        )
    }

    private fun detectForegroundNativeTask(shell: IHostShell?): CapturedNativeTask? {
        if (shell == null) return null
        val fastTop = runCatching { shell.getTopDefaultDisplayTask() }.getOrNull()
        if (fastTop != null && fastTop.size >= 5) {
            val pkg = fastTop[0].trim()
            val act = fastTop[1].trim()
            val userId = fastTop[2].toIntOrNull() ?: 0
            val isHome = fastTop[4].equals("true", ignoreCase = true)
            if (isHome || pkg.isEmpty() || pkg == packageName || pkg == "com.android.systemui" ||
                pkg.contains("launcher", ignoreCase = true)
            ) {
                return null
            }
            val resolvedAct = act.ifEmpty {
                packageManager.getLaunchIntentForPackage(pkg)?.component?.className.orEmpty()
            }
            if (resolvedAct.isEmpty()) return null
            val label = resolveAppDisplayLabel(pkg, userId)
            return CapturedNativeTask(
                packageName = pkg,
                activityName = resolvedAct,
                userId = userId,
                label = label,
            )
        }

        // 兜底：当反射 getTasks 不可用时回退至 dumpsys 解析
        val res = runCatching {
            shell.execBounded(
                "dumpsys activity activities | grep -E 'Display #|topResumedActivity|mResumedActivity|ResumedActivity:|mFocusedApp'",
                120_000,
            )
        }.getOrNull()
        val parsed = parseForegroundComponentFromDumpsys(res?.getOrNull(1).orEmpty()) ?: return null
        if (parsed.first == packageName ||
            parsed.first == "com.android.systemui" ||
            parsed.first.contains("launcher", ignoreCase = true)
        ) {
            return null
        }
        return CapturedNativeTask(
            packageName = parsed.first,
            activityName = parsed.second,
            userId = 0,
            label = resolveAppDisplayLabel(parsed.first, 0),
        )
    }

    private fun resolveAppDisplayLabel(packageName: String, userId: Int): String {
        val base = runCatching {
            val ai = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(packageName, 0)
            }
            packageManager.getApplicationLabel(ai).toString().trim()
        }.getOrNull().orEmpty().ifEmpty { packageName.substringAfterLast('.') }
        return if (userId != 0) "$base (双开)" else base
    }

    private fun dispatchMode2CommandToMain(command: Mode2LaunchCommand) {
        // 单应用启动且后台无挂起多窗会话时，直接原生全屏启动，零中转零虚拟屏壳
        if (command is Mode2LaunchCommand.OpenSingle &&
            !command.adoptFromDefaultDisplay &&
            Mode2LaunchBridge.suspendedSessionLabels.value.isEmpty()
        ) {
            ShellSettings.recordOneStepMode2RecentApp(
                this,
                if (command.userId == 0) command.packageName else "${command.packageName}@${command.userId}",
            )
            // 隐藏双开分身（如 ColorOS / 小米 userId=999）不在 UserManager.userProfiles 中，需通过 Shell 指定 --user 启动
            if (command.userId != 0 && com.qingke.desk.shell.findUserHandle(this, command.userId) == null) {
                bgExecutor.execute {
                    val shell = resolveShellForCornerTrigger()
                    val componentArg = ShellCommandSecurity.shellSingleQuote("${command.packageName}/${command.activityName}")
                    val startedByShell = if (shell != null) {
                        val res = runCatching {
                            shell.exec("/system/bin/am start --user ${command.userId} -n $componentArg")
                        }.getOrNull()
                        res?.firstOrNull()?.toIntOrNull() == 0
                    } else {
                        false
                    }
                    if (!startedByShell) {
                        com.qingke.desk.shell.launchOnNativeDisplay(
                            this,
                            com.qingke.desk.hosting.HostTarget(
                                packageName = command.packageName,
                                activityName = command.activityName,
                                label = command.label,
                                userId = command.userId,
                            ),
                        )
                    }
                }
                return
            }
            com.qingke.desk.shell.launchOnNativeDisplay(
                this,
                com.qingke.desk.hosting.HostTarget(
                    packageName = command.packageName,
                    activityName = command.activityName,
                    label = command.label,
                    userId = command.userId,
                ),
            )
            return
        }
        bgExecutor.execute {
            val nonce = Mode2LaunchBridge.issue(command) ?: return@execute
            val shell = resolveShellForCornerTrigger()
            // 原生应用一步切入双窗前，若主屏软键盘正弹起则主动安全收起，避免键盘卡在分屏转场中间
            if (command is Mode2LaunchCommand.SplitNativePair && shell != null) {
                runCatching { shell.hideDefaultDisplayIme() }
            }
            var launchedViaShell = false
            if (shell != null) {
                val extraArgs = " --es ${Mode2LaunchBridge.EXTRA_MODE2_NONCE} ${ShellCommandSecurity.shellSingleQuote(nonce)}"
                val componentArg = ShellCommandSecurity.shellSingleQuote("$packageName/${MainActivity::class.java.name}")
                val res = runCatching {
                    shell.exec("/system/bin/am start -f 0x30020000$extraArgs -n $componentArg")
                }.getOrNull()
                launchedViaShell = res?.firstOrNull()?.toIntOrNull() == 0
            }
            if (!launchedViaShell) {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                    )
                    putExtra(Mode2LaunchBridge.EXTRA_MODE2_NONCE, nonce)
                }
                runCatching { startActivity(intent) }
                    .onFailure { HostLog.w("CornerQuickTriggerService dispatchMode2Command failed: ${it.message}") }
            }
        }
    }

    private class CornerHotspotView(
        context: Context,
        private val isRightCorner: Boolean,
        private val isMode2Provider: () -> Boolean,
        private val isShizukuReadyProvider: () -> Boolean,
        private val onDraggingY: (Int) -> Unit,
        private val onCommitY: (Int) -> Unit,
        private val onTriggered: () -> Unit,
        private val onVerticalScrubStart: (rawX: Float, rawY: Float) -> Boolean,
        private val onVerticalScrubMove: (rawX: Float, rawY: Float) -> Unit,
        private val onVerticalScrubEnd: (cancelled: Boolean) -> Unit,
    ) : View(context) {
        private enum class DragMode { IDLE, PENDING, SWIPING, SCRUBBING_INDEX, REPOSITIONING, IGNORED }

        private var mode = DragMode.IDLE
        private var downRawX = 0f
        private var downRawY = 0f
        private var downWindowY = 0
        private var readyToTrigger = false
        private var activeProgress = 0f
        private val density = resources.displayMetrics.density
        private val minDistancePx = 32f * density
        private val minVerticalTriggerPx = 14f * density
        private val cancelDistancePx = 18f * density
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val capsuleRect = RectF()
        private val exclusionRect = Rect()
        private val exclusionRectList = listOf(exclusionRect)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.7f * density
            color = Color.argb(30, 15, 23, 42)
        }

        init {
            contentDescription = if (isRightCorner) "右侧一步快捷呼出条" else "左侧一步快捷呼出条"
        }

        private val longPressRunnable = Runnable {
            if (mode == DragMode.PENDING) {
                mode = DragMode.REPOSITIONING
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                invalidate()
            }
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(longPressRunnable)
            mode = DragMode.IDLE
            activeProgress = 0f
            readyToTrigger = false
            super.onDetachedFromWindow()
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateGestureExclusion(w, h)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            updateGestureExclusion(right - left, bottom - top)
        }

        private fun updateGestureExclusion(w: Int, h: Int) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && w > 0 && h > 0) {
                exclusionRect.set(0, 0, w, h)
                systemGestureExclusionRects = exclusionRectList
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downWindowY = (layoutParams as? WindowManager.LayoutParams)?.y ?: 0
                    mode = DragMode.PENDING
                    readyToTrigger = false
                    activeProgress = 0.1f
                    removeCallbacks(longPressRunnable)
                    postDelayed(longPressRunnable, 420L)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (mode == DragMode.PENDING && hypot(dx, dy) > touchSlop) {
                        removeCallbacks(longPressRunnable)
                        if (isMode2Provider()) {
                            // 模式二：在小白条处上下滑动直接 0ms 触发全局 A–Z 索引并单指连贯跟手
                            if (abs(dy) >= minVerticalTriggerPx && abs(dy) >= abs(dx) * 1.05f) {
                                val started = onVerticalScrubStart(event.rawX, event.rawY)
                                if (started) {
                                    mode = DragMode.SCRUBBING_INDEX
                                    val tick = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                                        HapticFeedbackConstants.TEXT_HANDLE_MOVE
                                    } else {
                                        HapticFeedbackConstants.KEYBOARD_TAP
                                    }
                                    performHapticFeedback(tick)
                                    invalidate()
                                } else {
                                    mode = DragMode.IGNORED
                                }
                            } else if (abs(dx) > minDistancePx && abs(dx) > abs(dy) * 1.35f) {
                                mode = DragMode.IGNORED
                            }
                        } else {
                            mode = DragMode.SWIPING
                        }
                    }
                    when (mode) {
                        DragMode.REPOSITIONING -> {
                            onDraggingY((downWindowY + dy).toInt())
                            invalidate()
                        }
                        DragMode.SCRUBBING_INDEX -> {
                            onVerticalScrubMove(event.rawX, event.rawY)
                        }
                        DragMode.SWIPING -> {
                            val inwardX = if (isRightCorner) -dx else dx
                            activeProgress = (inwardX.coerceAtLeast(0f) / minDistancePx).coerceIn(0f, 1.15f)
                            val nowReady = isEdgeSideSwipeTriggered(isRightCorner, dx, dy, minDistancePx)
                            if (!readyToTrigger && nowReady) {
                                readyToTrigger = true
                                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            } else if (readyToTrigger && inwardX < cancelDistancePx) {
                                readyToTrigger = false
                            }
                            invalidate()
                        }
                        else -> Unit
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPressRunnable)
                    when (mode) {
                        DragMode.REPOSITIONING -> onCommitY((downWindowY + (event.rawY - downRawY)).toInt())
                        DragMode.SCRUBBING_INDEX -> {
                            performClick()
                            onVerticalScrubEnd(false)
                        }
                        DragMode.SWIPING -> if (readyToTrigger) {
                            performClick()
                            onTriggered()
                        }
                        else -> Unit
                    }
                    mode = DragMode.IDLE
                    activeProgress = 0f
                    readyToTrigger = false
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPressRunnable)
                    when (mode) {
                        DragMode.REPOSITIONING -> {
                            onCommitY((layoutParams as? WindowManager.LayoutParams)?.y ?: downWindowY)
                        }
                        DragMode.SCRUBBING_INDEX -> onVerticalScrubEnd(true)
                        else -> Unit
                    }
                    mode = DragMode.IDLE
                    activeProgress = 0f
                    readyToTrigger = false
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            if (mode == DragMode.SCRUBBING_INDEX) return
            val barWidth: Float
            val barHeight: Float
            val edgeMargin: Float
            when (mode) {
                DragMode.REPOSITIONING -> {
                    barWidth = 4.5f * density
                    barHeight = 68f * density
                    edgeMargin = 3f * density
                    fillPaint.color = Color.argb(215, 251, 191, 36)
                }
                DragMode.SWIPING -> {
                    val p = activeProgress.coerceIn(0f, 1f)
                    barWidth = (3.5f + 3.5f * p) * density
                    barHeight = if (readyToTrigger) 60f * density else (44f + 10f * p) * density
                    edgeMargin = (2f + 6f * p) * density
                    fillPaint.color = if (readyToTrigger) {
                        Color.argb(225, 59, 130, 246)
                    } else {
                        Color.argb(170, 96, 165, 250)
                    }
                }
                else -> {
                    barWidth = 3f * density
                    barHeight = 44f * density
                    edgeMargin = 2f * density
                    val disconnectedWarn = isMode2Provider() && !isShizukuReadyProvider()
                    fillPaint.color = if (disconnectedWarn) {
                        Color.argb(145, 245, 158, 11)
                    } else {
                        Color.argb(56, 255, 255, 255)
                    }
                    strokePaint.color = if (disconnectedWarn) {
                        Color.argb(200, 251, 191, 36)
                    } else {
                        Color.argb(30, 15, 23, 42)
                    }
                }
            }

            val top = ((h - barHeight) / 2f).coerceAtLeast(2f * density)
            val bottom = (top + barHeight).coerceAtMost(h - 2f * density)
            val left = if (isRightCorner) (w - edgeMargin - barWidth).coerceAtLeast(0f) else edgeMargin
            val right = (left + barWidth).coerceAtMost(w)
            val radius = barWidth / 2f
            capsuleRect.set(left, top, right, bottom)
            canvas.drawRoundRect(capsuleRect, radius, radius, fillPaint)
            if (mode == DragMode.IDLE) {
                canvas.drawRoundRect(capsuleRect, radius, radius, strokePaint)
            }
        }
    }

    companion object {
        const val EXTRA_CAPTURE_NONCE = "onestep_capture_nonce"
        private const val ACTION_STOP_TRIGGER = "com.qingke.desk.onestep.ACTION_STOP_CORNER_TRIGGER"
        private const val CHANNEL_ID = "onestep_corner_trigger"
        private const val NOTIFICATION_ID = 9201
        private const val REQ_OPEN_WORKSPACE = 9201
        private const val REQ_STOP_TRIGGER = 9202

        @Volatile
        private var isHostForeground: Boolean = false

        @Volatile
        private var activeInstance: WeakReference<CornerQuickTriggerService>? = null

        fun setHostForeground(foreground: Boolean) {
            isHostForeground = foreground
            activeInstance?.get()?.let { svc ->
                svc.mainHandler.post {
                    svc.refreshShizukuVisualStatus()
                    svc.updateHotspotVisibility()
                }
            }
        }

        fun syncDesktopIntercept(context: Context) {
            val svc = activeInstance?.get()
            if (svc != null) {
                svc.syncDesktopInterceptConfigAsync()
            } else {
                val appCtx = context.applicationContext
                val mode2Active = ShellSettings.oneStepWorkspaceMode(appCtx) == OneStepWorkspaceMode.PROGRESSIVE_TILING
                val enabled = mode2Active && ShellSettings.oneStepMode2DesktopInterceptEnabled(appCtx)
                if (!enabled) {
                    ShellPort.syncDesktopInterceptPackages(emptySet())
                }
            }
        }

        fun syncHotspotYRatio(context: Context, ratio: Float) {
            ShellSettings.setOneStepCornerTriggerYRatio(context.applicationContext, ratio)
            activeInstance?.get()?.let { svc ->
                svc.mainHandler.post {
                    val h = svc.rightHotspotParams?.height ?: svc.leftHotspotParams?.height ?: return@post
                    val nextY = svc.resolveInitialHotspotY(h)
                    svc.updateHotspotY(isRightCorner = true, rawY = nextY, persist = false)
                }
            }
        }

        fun sync(context: Context) {
            val appCtx = context.applicationContext
            val mode2Active = ShellSettings.oneStepWorkspaceMode(appCtx) == OneStepWorkspaceMode.PROGRESSIVE_TILING
            val enabled = mode2Active || ShellSettings.oneStepCornerTriggerEnabled(appCtx)
            val hasOverlay = Settings.canDrawOverlays(appCtx)
            val intent = Intent(appCtx, CornerQuickTriggerService::class.java)
            if (enabled && hasOverlay) {
                runCatching { ContextCompat.startForegroundService(appCtx, intent) }
                    .onFailure { HostLog.w("CornerQuickTriggerService.sync start failed: ${it.javaClass.simpleName}: ${it.message}") }
            } else {
                runCatching { appCtx.stopService(intent) }
                    .onFailure { HostLog.w("CornerQuickTriggerService.sync stop failed: ${it.javaClass.simpleName}") }
            }
        }
    }
}
