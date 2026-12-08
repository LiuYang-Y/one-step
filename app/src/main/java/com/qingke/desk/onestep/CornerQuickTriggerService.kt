package com.qingke.desk.onestep

import android.app.NotificationChannel
import android.app.NotificationManager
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
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.qingke.desk.core.data.CornerTriggerPosition
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.hosting.EmbeddedShellBridge
import com.qingke.desk.hosting.HostLog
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

internal fun parseForegroundComponentFromDumpsys(dumpsysOut: String): Pair<String, String>? {
    if (dumpsysOut.isBlank()) return null
    val display0Section = dumpsysOut.substringAfter("Display #0", dumpsysOut)
        .substringBefore("Display #1")
    val regex = Regex("""(?:topResumedActivity|mResumedActivity)\s*[:=].*?([a-zA-Z0-9._]+)/([a-zA-Z0-9._$]+)""")
    val match = regex.findAll(display0Section).firstOrNull() ?: return null
    val pkg = match.groupValues[1].trim()
    val rawAct = match.groupValues[2].trim()
    if (pkg.isEmpty() || rawAct.isEmpty()) return null
    val fullAct = if (rawAct.startsWith(".")) "$pkg$rawAct" else rawAct
    return pkg to fullAct
}

class CornerQuickTriggerService : Service() {

    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private var rightHotspotView: CornerHotspotView? = null
    private var rightHotspotParams: WindowManager.LayoutParams? = null
    private var leftHotspotView: CornerHotspotView? = null
    private var leftHotspotParams: WindowManager.LayoutParams? = null
    private val bgExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "onestep-corner-trigger").apply { isDaemon = true }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        promoteToForeground()
        rebuildHotspots()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!ShellSettings.oneStepCornerTriggerEnabled(this) || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        rebuildHotspots()
        updateHotspotVisibility()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebuildHotspots()
        updateHotspotVisibility()
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        removeHotspots()
        bgExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun promoteToForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "一步侧边快捷呼出",
                    NotificationManager.IMPORTANCE_MIN,
                ).apply { description = "在屏幕侧边提供浮条向内滑动快速进入 One Step" },
            )
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("One Step 侧边呼出已开启")
            .setContentText("从屏幕边缘浮条向内滑动呼出，长按浮条可上下调位置")
            .setSmallIcon(android.R.drawable.ic_menu_more)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        }.onFailure {
            HostLog.w("CornerQuickTriggerService startForeground failed: ${it.message}")
        }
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

    private fun statusBarHeightPx(): Int {
        val density = resources.displayMetrics.density
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val h = if (resId > 0) resources.getDimensionPixelSize(resId) else 0
        return h.coerceAtLeast((32f * density).toInt())
    }

    private fun navBarHeightPx(): Int {
        val density = resources.displayMetrics.density
        val resId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val h = if (resId > 0) resources.getDimensionPixelSize(resId) else 0
        return h.coerceAtLeast((24f * density).toInt())
    }

    private fun computeHotspotYRange(heightPx: Int): Pair<Int, Int> {
        val density = resources.displayMetrics.density
        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(heightPx + 200)
        val minY = statusBarHeightPx() + (24f * density).toInt()
        val maxY = (screenH - navBarHeightPx() - heightPx - (24f * density).toInt()).coerceAtLeast(minY)
        return minY to maxY
    }

    private fun resolveInitialHotspotY(heightPx: Int): Int {
        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(heightPx + 200)
        val (minY, maxY) = computeHotspotYRange(heightPx)
        val ratio = ShellSettings.oneStepCornerTriggerYRatio(this)
        return (screenH * ratio - heightPx / 2f).toInt().coerceIn(minY, maxY)
    }

    private fun updateHotspotY(isRightCorner: Boolean, rawY: Int, persist: Boolean) {
        val targetView = if (isRightCorner) rightHotspotView else leftHotspotView
        val targetParams = if (isRightCorner) rightHotspotParams else leftHotspotParams
        val heightPx = targetParams?.height ?: return
        val (minY, maxY) = computeHotspotYRange(heightPx)
        val clampedY = rawY.coerceIn(minY, maxY)
        if (targetView != null && targetParams.y != clampedY) {
            targetParams.y = clampedY
            runCatching { wm.updateViewLayout(targetView, targetParams) }
        }
        val otherView = if (isRightCorner) leftHotspotView else rightHotspotView
        val otherParams = if (isRightCorner) leftHotspotParams else rightHotspotParams
        if (otherView != null && otherParams != null && otherParams.y != clampedY) {
            otherParams.y = clampedY
            runCatching { wm.updateViewLayout(otherView, otherParams) }
        }
        if (persist) {
            val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(heightPx + 200)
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
        }.getOrNull()
    }

    private fun removeHotspots() {
        rightHotspotView?.let { runCatching { wm.removeViewImmediate(it) } }
        rightHotspotView = null
        rightHotspotParams = null
        leftHotspotView?.let { runCatching { wm.removeViewImmediate(it) } }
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

    private fun launchOneStepFromCorner() {
        val captureEnabled = ShellSettings.oneStepCornerTriggerCaptureApp(this)
        bgExecutor.execute {
            var capturePkg: String? = null
            var captureAct: String? = null
            if (captureEnabled) {
                val shell = EmbeddedShellBridge.getShell()
                if (shell != null) {
                    val res = runCatching {
                        shell.exec("dumpsys activity activities | grep -E 'Display #|topResumedActivity|mResumedActivity'")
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
                    }
                }
            }

            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                )
                if (!capturePkg.isNullOrBlank() && !captureAct.isNullOrBlank()) {
                    putExtra(EXTRA_CAPTURE_PACKAGE, capturePkg)
                    putExtra(EXTRA_CAPTURE_ACTIVITY, captureAct)
                }
            }
            val shell = EmbeddedShellBridge.getShell()
            var launchedViaShell = false
            if (shell != null) {
                val extraArgs = if (!capturePkg.isNullOrBlank() && !captureAct.isNullOrBlank()) {
                    " --es $EXTRA_CAPTURE_PACKAGE '$capturePkg' --es $EXTRA_CAPTURE_ACTIVITY '$captureAct'"
                } else {
                    ""
                }
                val res = runCatching {
                    shell.exec("/system/bin/am start -f 0x10020000$extraArgs -n $packageName/${MainActivity::class.java.name}")
                }.getOrNull()
                launchedViaShell = res?.firstOrNull()?.toIntOrNull() == 0
            }
            if (!launchedViaShell) {
                runCatching { startActivity(intent) }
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
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.8f * density
            color = Color.argb(95, 15, 23, 42)
        }

        private val longPressRunnable = Runnable {
            if (mode == DragMode.PENDING) {
                mode = DragMode.REPOSITIONING
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                invalidate()
            }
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
                systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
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
                        DragMode.SWIPING -> if (readyToTrigger) onTriggered()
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
        const val EXTRA_CAPTURE_PACKAGE = "onestep_capture_pkg"
        const val EXTRA_CAPTURE_ACTIVITY = "onestep_capture_act"
        private const val CHANNEL_ID = "onestep_corner_trigger"
        private const val NOTIFICATION_ID = 9201

        @Volatile
        private var isHostForeground: Boolean = false

        @Volatile
        private var activeInstance: CornerQuickTriggerService? = null

        fun setHostForeground(foreground: Boolean) {
            isHostForeground = foreground
            activeInstance?.let { svc ->
                svc.mainHandlerPost { svc.updateHotspotVisibility() }
            }
        }

        fun sync(context: Context) {
            val appCtx = context.applicationContext
            val enabled = ShellSettings.oneStepCornerTriggerEnabled(appCtx)
            val hasOverlay = Settings.canDrawOverlays(appCtx)
            val intent = Intent(appCtx, CornerQuickTriggerService::class.java)
            if (enabled && hasOverlay) {
                runCatching { ContextCompat.startForegroundService(appCtx, intent) }
            } else {
                runCatching { appCtx.stopService(intent) }
            }
        }

        private fun CornerQuickTriggerService.mainHandlerPost(block: () -> Unit) {
            android.os.Handler(mainLooper).post(block)
        }
    }
}
