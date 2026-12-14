package com.qingke.desk.onestep

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.qingke.desk.core.data.CornerTriggerPosition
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
import java.util.concurrent.TimeUnit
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "onestep-corner-trigger").apply { isDaemon = true }
    }
    private val shellPortLock = Any()

    @Volatile
    private var persistentShellPort: ShellPort? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = WeakReference(this)
        if (!promoteToForeground()) {
            stopSelf()
            return
        }
        warmUpShellAsync()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_TRIGGER) {
            ShellSettings.setOneStepCornerTriggerEnabled(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!ShellSettings.oneStepCornerTriggerEnabled(this) || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        rebuildHotspots()
        updateHotspotVisibility()
        warmUpShellAsync()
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
        mainHandler.removeCallbacksAndMessages(null)
        removeHotspots()
        bgExecutor.shutdownNow()
        synchronized(shellPortLock) {
            persistentShellPort?.close()
            persistentShellPort = null
        }
        super.onDestroy()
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
                    description = "在屏幕侧边提供浮条向内滑动快速进入 One Step"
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
            .setContentText("从屏幕边缘浮条向内滑动呼出，长按浮条可上下调位置")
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
            onDraggingY = { newY -> updateHotspotY(isRightCorner, newY, persist = false) },
            onCommitY = { newY -> updateHotspotY(isRightCorner, newY, persist = true) },
            onTriggered = { launchOneStepFromCorner() },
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
                runCatching {
                    runBlocking {
                        withTimeoutOrNull(3500L) {
                            port.execBounded("echo ok", 256).isSuccess
                        }
                    }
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

    private fun launchOneStepFromCorner() {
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

    private class CornerHotspotView(
        context: Context,
        private val isRightCorner: Boolean,
        private val onDraggingY: (Int) -> Unit,
        private val onCommitY: (Int) -> Unit,
        private val onTriggered: () -> Unit,
    ) : View(context) {
        private enum class DragMode { IDLE, PENDING, SWIPING, REPOSITIONING }

        private var mode = DragMode.IDLE
        private var downRawX = 0f
        private var downRawY = 0f
        private var downWindowY = 0
        private var readyToTrigger = false
        private var activeProgress = 0f
        private val density = resources.displayMetrics.density
        private val minDistancePx = 32f * density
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
            strokeWidth = 0.8f * density
            color = Color.argb(95, 15, 23, 42)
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
                        mode = DragMode.SWIPING
                    }
                    when (mode) {
                        DragMode.REPOSITIONING -> {
                            onDraggingY((downWindowY + dy).toInt())
                            invalidate()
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
                    if (mode == DragMode.REPOSITIONING) {
                        onCommitY((layoutParams as? WindowManager.LayoutParams)?.y ?: downWindowY)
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

            val barWidth: Float
            val barHeight: Float
            val edgeMargin: Float
            when (mode) {
                DragMode.REPOSITIONING -> {
                    barWidth = 5f * density
                    barHeight = 72f * density
                    edgeMargin = 3f * density
                    fillPaint.color = Color.argb(235, 251, 191, 36)
                }
                DragMode.SWIPING -> {
                    val p = activeProgress.coerceIn(0f, 1f)
                    barWidth = (4f + 4f * p) * density
                    barHeight = if (readyToTrigger) 64f * density else (48f + 12f * p) * density
                    edgeMargin = (2f + 7f * p) * density
                    fillPaint.color = if (readyToTrigger) {
                        Color.argb(245, 59, 130, 246)
                    } else {
                        Color.argb(200, 96, 165, 250)
                    }
                }
                else -> {
                    barWidth = 3.5f * density
                    barHeight = 46f * density
                    edgeMargin = 2f * density
                    fillPaint.color = Color.argb(130, 226, 232, 240)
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
                svc.mainHandler.post { svc.updateHotspotVisibility() }
            }
        }

        fun sync(context: Context) {
            val appCtx = context.applicationContext
            val enabled = ShellSettings.oneStepCornerTriggerEnabled(appCtx)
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
