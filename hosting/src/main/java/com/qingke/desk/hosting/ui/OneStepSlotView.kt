package com.qingke.desk.hosting.ui

import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qingke.desk.hosting.BlockReason
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.hosting.HostState
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.SlotViewportSpec
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.computeAdaptiveViewportSpec
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.hypot

private val nextSurfaceToken = AtomicLong(1L)

object OneStepSlotSnapshotRegistry {
    private val views = java.util.concurrent.ConcurrentHashMap<String, java.lang.ref.WeakReference<TextureView>>()

    fun register(slotId: String, view: TextureView) {
        views[slotId] = java.lang.ref.WeakReference(view)
    }

    fun unregister(slotId: String, view: TextureView) {
        val current = views[slotId]?.get()
        if (current == null || current === view) {
            views.remove(slotId)
        }
    }

    fun captureBitmap(slotId: String): android.graphics.Bitmap? {
        val view = views[slotId]?.get() ?: return null
        if (!view.isAvailable || view.width <= 1 || view.height <= 1) return null
        return runCatching { view.bitmap }.getOrNull()
    }
}

/**
 * OneStep 虚拟屏单槽位画面组件（基于硬件加速 [TextureView]）。
 *
 * 相比 SurfaceView：
 * - 完美融入 HorizontalPager 横滑与圆角裁切，不会出现 Surface 穿透顶层弹窗或黑洞残影；
 * - 通过 `SurfaceTexture.setDefaultBufferSize(logicalW, logicalH)` 保持固定逻辑分辨率，
 *   主区域与顶部 1/4 副任务格之间互换时由硬件等比缩放，应用零重排、零重启；
 * - 使用递增 `surfaceToken` 隔离新旧 TextureView 生命周期，主副互换绝不丢帧。
 */
@Composable
fun OneStepSlotView(
    controller: VdHostController,
    slotId: String,
    aspect: SlotAspect,
    interactive: Boolean,
    touchEnabled: Boolean = true,
    onTapCard: (() -> Unit)? = null,
    onSwipeOutDismiss: (() -> Unit)? = null,
    onHorizontalScrollDelta: ((Float) -> Unit)? = null,
    onHorizontalScrollEnd: ((velocityX: Float) -> Unit)? = null,
    onVerticalScrollDelta: ((Float) -> Unit)? = null,
    onVerticalScrollEnd: ((velocityY: Float) -> Unit)? = null,
    swipeDismissHorizontally: Boolean = false,
    onLongPressDragStart: (() -> Unit)? = null,
    onLongPressDragMove: ((dx: Float, dy: Float) -> Unit)? = null,
    onLongPressDragEnd: ((dx: Float, dy: Float, cancelled: Boolean) -> Unit)? = null,
    deferViewportResize: Boolean = false,
    imeBottomAnchored: Boolean = false,
    clipBoundsInView: Rect? = null,
    clipBoundsProvider: (() -> Rect?)? = null,
    onOpenShizukuGuide: (() -> Unit)? = null,
    compactStatus: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val initialSnapshot = remember(controller, slotId) { controller.slotsState.value[slotId] }
    val snapshotState by remember(controller, slotId) {
        controller.slotsState.map { it[slotId] }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = initialSnapshot)
    val snapshot = snapshotState
    val viewport: SlotViewportSpec = snapshot?.viewport ?: aspect.defaultSpec()

    val currentInteractive by rememberUpdatedState(interactive)
    val currentTouchEnabled by rememberUpdatedState(touchEnabled)
    val currentViewport by rememberUpdatedState(viewport)
    val currentOnTapCard by rememberUpdatedState(onTapCard)
    val currentOnSwipeOut by rememberUpdatedState(onSwipeOutDismiss)
    val currentOnHorizontalScrollDelta by rememberUpdatedState(onHorizontalScrollDelta)
    val currentOnHorizontalScrollEnd by rememberUpdatedState(onHorizontalScrollEnd)
    val currentOnVerticalScrollDelta by rememberUpdatedState(onVerticalScrollDelta)
    val currentOnVerticalScrollEnd by rememberUpdatedState(onVerticalScrollEnd)
    val currentSwipeDismissHorizontally by rememberUpdatedState(swipeDismissHorizontally)
    val currentOnLongPressDragStart by rememberUpdatedState(onLongPressDragStart)
    val currentOnLongPressDragMove by rememberUpdatedState(onLongPressDragMove)
    val currentOnLongPressDragEnd by rememberUpdatedState(onLongPressDragEnd)
    val currentDeferViewportResize by rememberUpdatedState(deferViewportResize)
    val currentImeBottomAnchored by rememberUpdatedState(imeBottomAnchored)

    DisposableEffect(controller) {
        controller.bind()
        onDispose { }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .background(Color(0xFF070B12)),
    ) {
        key(slotId) {
            val token = remember(slotId) { nextSurfaceToken.getAndIncrement() }
            val surfaceHolder = remember(slotId, token) { arrayOfNulls<Surface>(1) }
            val textureViewRef = remember(slotId, token) { arrayOfNulls<TextureView>(1) }
            val lastTransformState = remember(slotId, token) { IntArray(5) }
            val needsResyncOnNextFrame = remember(slotId, token) { booleanArrayOf(false) }
            val pendingResizeRef = remember(slotId, token) { arrayOfNulls<Runnable>(1) }
            val longPressRunnableRef = remember(slotId, token) { arrayOfNulls<Runnable>(1) }
            val velocityTrackerRef = remember(slotId, token) { arrayOfNulls<android.view.VelocityTracker>(1) }
            val lifecycleOwner = LocalLifecycleOwner.current

            LaunchedEffect(slotId, token, clipBoundsProvider) {
                val provider = clipBoundsProvider ?: return@LaunchedEffect
                snapshotFlow { provider() }
                    .distinctUntilChanged()
                    .collect { rect ->
                        val tv = textureViewRef[0] ?: return@collect
                        if (tv.clipBounds != rect) {
                            tv.clipBounds = rect?.let(::Rect)
                        }
                    }
            }

            LaunchedEffect(deferViewportResize) {
                if (!deferViewportResize && currentInteractive) {
                    val tv = textureViewRef[0] ?: return@LaunchedEffect
                    val st = tv.surfaceTexture ?: return@LaunchedEffect
                    if (tv.width > 1 && tv.height > 1) {
                        val vp = currentViewport
                        st.setDefaultBufferSize(vp.logicalWidth, vp.logicalHeight)
                        applyTextureTransform(
                            view = tv,
                            bufferWidth = vp.logicalWidth,
                            bufferHeight = vp.logicalHeight,
                            centerCrop = false,
                        )
                    }
                }
            }

            DisposableEffect(lifecycleOwner, slotId, token) {
                var pendingResync: Runnable? = null
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_STOP -> {
                            needsResyncOnNextFrame[0] = true
                        }
                        Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> {
                            val tv = textureViewRef[0] ?: return@LifecycleEventObserver
                            pendingResync?.let { tv.removeCallbacks(it) }
                            val resync = Runnable {
                                val st = tv.surfaceTexture ?: return@Runnable
                                val vp = currentViewport
                                lastTransformState.fill(0)
                                st.setDefaultBufferSize(vp.logicalWidth, vp.logicalHeight)
                                applyTextureTransform(
                                    view = tv,
                                    bufferWidth = vp.logicalWidth,
                                    bufferHeight = vp.logicalHeight,
                                    centerCrop = false,
                                    bottomAnchorWhenHeightShrunk = currentImeBottomAnchored,
                                )
                            }
                            pendingResync = resync
                            tv.post(resync)
                            tv.postDelayed(resync, 120L)
                        }
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    pendingResync?.let { textureViewRef[0]?.removeCallbacks(it) }
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds(),
                factory = { ctx ->
                    TextureView(ctx).apply {
                        textureViewRef[0] = this
                        OneStepSlotSnapshotRegistry.register(slotId, this)
                        isOpaque = true
                        isFocusable = false
                        isFocusableInTouchMode = false
                        outlineProvider = ViewOutlineProvider.BOUNDS
                        clipToOutline = true

                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                                val vp = currentViewport
                                st.setDefaultBufferSize(vp.logicalWidth, vp.logicalHeight)
                                applyTextureTransform(
                                    view = this@apply,
                                    bufferWidth = vp.logicalWidth,
                                    bufferHeight = vp.logicalHeight,
                                    centerCrop = false,
                                )
                                val s = Surface(st)
                                val maxFps = runCatching {
                                    display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 120f
                                }.getOrDefault(120f).coerceAtLeast(60f)
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                                    runCatching {
                                        s.setFrameRate(
                                            maxFps,
                                            Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                                            Surface.CHANGE_FRAME_RATE_ALWAYS,
                                        )
                                    }
                                } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                                    runCatching {
                                        s.setFrameRate(maxFps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                    }
                                }
                                surfaceHolder[0]?.release()
                                surfaceHolder[0] = s
                                controller.attachSlotSurface(slotId, token, s)
                            }

                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                                val vp = currentViewport
                                val cropFlag = (if (!currentInteractive) 1 else 0) or (if (currentImeBottomAnchored) 2 else 0)
                                lastTransformState[0] = vp.logicalWidth
                                lastTransformState[1] = vp.logicalHeight
                                lastTransformState[2] = width
                                lastTransformState[3] = height
                                lastTransformState[4] = cropFlag
                                needsResyncOnNextFrame[0] = true
                                st.setDefaultBufferSize(vp.logicalWidth, vp.logicalHeight)
                                applyTextureTransform(
                                    view = this@apply,
                                    bufferWidth = vp.logicalWidth,
                                    bufferHeight = vp.logicalHeight,
                                    centerCrop = false,
                                    bottomAnchorWhenHeightShrunk = currentImeBottomAnchored,
                                    overrideViewWidth = width,
                                    overrideViewHeight = height,
                                )
                            }

                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                pendingResizeRef[0]?.let { removeCallbacks(it) }
                                pendingResizeRef[0] = null
                                longPressRunnableRef[0]?.let { removeCallbacks(it) }
                                longPressRunnableRef[0] = null
                                velocityTrackerRef[0]?.recycle()
                                velocityTrackerRef[0] = null
                                val now = SystemClock.uptimeMillis()
                                controller.injectSlotMultiTouch(
                                    slotId = slotId,
                                    action = MotionEvent.ACTION_CANCEL,
                                    pointerCount = 1,
                                    pointerIds = intArrayOf(0),
                                    xs = floatArrayOf(0f),
                                    ys = floatArrayOf(0f),
                                    downTimeMs = now,
                                    eventTimeMs = now,
                                )
                                controller.detachSlotSurface(slotId, token)
                                surfaceHolder[0]?.release()
                                surfaceHolder[0] = null
                                return true
                            }

                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                                if (needsResyncOnNextFrame[0]) {
                                    needsResyncOnNextFrame[0] = false
                                    val vp = currentViewport
                                    val cropFlag = (if (!currentInteractive) 1 else 0) or (if (currentImeBottomAnchored) 2 else 0)
                                    lastTransformState[0] = vp.logicalWidth
                                    lastTransformState[1] = vp.logicalHeight
                                    lastTransformState[2] = width
                                    lastTransformState[3] = height
                                    lastTransformState[4] = cropFlag
                                    st.setDefaultBufferSize(vp.logicalWidth, vp.logicalHeight)
                                    applyTextureTransform(
                                        view = this@apply,
                                        bufferWidth = vp.logicalWidth,
                                        bufferHeight = vp.logicalHeight,
                                        centerCrop = false,
                                        bottomAnchorWhenHeightShrunk = currentImeBottomAnchored,
                                    )
                                }
                            }
                        }

                        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
                        val maxFlingVelocity = ViewConfiguration.get(ctx).scaledMaximumFlingVelocity.toFloat()
                        var downX = 0f
                        var downY = 0f
                        var lastX = 0f
                        var lastY = 0f
                        var moved = false
                        var horizontalDragging = false
                        var longPressDragging = false
                        var prevMoveRawX = 0f
                        var prevMoveRawY = 0f
                        var verticalDragging = false
                        var downRawX = 0f
                        var downRawY = 0f
                        var lastRawX = 0f
                        var lastRawY = 0f
                        var dragStartRawX = 0f
                        var dragStartRawY = 0f
                        var tracking = false
                        var gestureMoveCount = 0
                        var gestureMaxDriftPx = 0f
                        val touchIds = IntArray(10)
                        val touchXs = FloatArray(10)
                        val touchYs = FloatArray(10)
                        val fitRect = RectF()
                        var lastFitViewW = -1f
                        var lastFitViewH = -1f
                        var lastFitBufW = -1
                        var lastFitBufH = -1
                        var outMappedX = 0f
                        var outMappedY = 0f

                        fun addRawMovement(vt: android.view.VelocityTracker, ev: MotionEvent) {
                            val offsetX = ev.rawX - ev.x
                            val offsetY = ev.rawY - ev.y
                            ev.offsetLocation(offsetX, offsetY)
                            vt.addMovement(ev)
                            ev.offsetLocation(-offsetX, -offsetY)
                        }

                        fun mapToVirtualDisplay(view: android.view.View, vx: Float, vy: Float) {
                            val vp = currentViewport
                            val vw = view.width.coerceAtLeast(1).toFloat()
                            val vh = view.height.coerceAtLeast(1).toFloat()
                            if (currentImeBottomAnchored &&
                                abs(vw - vp.logicalWidth) <= 16f &&
                                vh < vp.logicalHeight
                            ) {
                                outMappedX = ((vx / vw) * vp.logicalWidth)
                                    .coerceIn(0f, (vp.logicalWidth - 1).toFloat())
                                outMappedY = ((vp.logicalHeight - vh) + vy)
                                    .coerceIn(0f, (vp.logicalHeight - 1).toFloat())
                                return
                            }
                            if (vw != lastFitViewW ||
                                vh != lastFitViewH ||
                                vp.logicalWidth != lastFitBufW ||
                                vp.logicalHeight != lastFitBufH
                            ) {
                                lastFitViewW = vw
                                lastFitViewH = vh
                                lastFitBufW = vp.logicalWidth
                                lastFitBufH = vp.logicalHeight
                                computeFitCenterBounds(
                                    viewWidth = vw,
                                    viewHeight = vh,
                                    bufferWidth = vp.logicalWidth,
                                    bufferHeight = vp.logicalHeight,
                                    out = fitRect,
                                )
                            }
                            val cw = fitRect.width().coerceAtLeast(1f)
                            val ch = fitRect.height().coerceAtLeast(1f)
                            outMappedX = (((vx - fitRect.left) / cw) * vp.logicalWidth)
                                .coerceIn(0f, (vp.logicalWidth - 1).toFloat())
                            outMappedY = (((vy - fitRect.top) / ch) * vp.logicalHeight)
                                .coerceIn(0f, (vp.logicalHeight - 1).toFloat())
                        }

                        fun dispatchMultiTouch(view: android.view.View, event: MotionEvent) {
                            val masked = event.actionMasked
                            if ((masked == MotionEvent.ACTION_POINTER_DOWN || masked == MotionEvent.ACTION_POINTER_UP) &&
                                event.actionIndex >= 10
                            ) {
                                return
                            }
                            val count = event.pointerCount.coerceIn(1, 10)
                            if (count == 1 &&
                                event.getPointerId(0) == 0 &&
                                (masked == MotionEvent.ACTION_DOWN ||
                                    masked == MotionEvent.ACTION_MOVE ||
                                    masked == MotionEvent.ACTION_UP ||
                                    masked == MotionEvent.ACTION_CANCEL)
                            ) {
                                mapToVirtualDisplay(view, event.getX(0), event.getY(0))
                                controller.injectSlotTouch(
                                    slotId = slotId,
                                    action = masked,
                                    x = outMappedX,
                                    y = outMappedY,
                                    downTimeMs = event.downTime,
                                    eventTimeMs = event.eventTime,
                                )
                                return
                            }
                            for (i in 0 until count) {
                                touchIds[i] = event.getPointerId(i)
                                mapToVirtualDisplay(view, event.getX(i), event.getY(i))
                                touchXs[i] = outMappedX
                                touchYs[i] = outMappedY
                            }
                            controller.injectSlotMultiTouch(
                                slotId = slotId,
                                action = event.action,
                                pointerCount = count,
                                pointerIds = touchIds,
                                xs = touchXs,
                                ys = touchYs,
                                downTimeMs = event.downTime,
                                eventTimeMs = event.eventTime,
                            )
                        }

                        setOnTouchListener { view, event ->
                            if (!currentTouchEnabled && !tracking) {
                                if (HostLog.isFileLoggingEnabled && event.actionMasked == MotionEvent.ACTION_DOWN) {
                                    HostLog.event(
                                        "SLOT_TOUCH",
                                        "slot=$slotId BLOCKED(touchEnabled=false) interactive=$currentInteractive raw=(${fmtPx(event.x)},${fmtPx(event.y)})",
                                    )
                                }
                                return@setOnTouchListener false
                            }
                            val ptrIdx = event.actionIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = event.getX(ptrIdx)
                                    downY = event.getY(ptrIdx)
                                    lastX = downX
                                    lastY = downY
                                    downRawX = event.rawX
                                    downRawY = event.rawY
                                    lastRawX = downRawX
                                    lastRawY = downRawY
                                    prevMoveRawX = downRawX
                                    prevMoveRawY = downRawY
                                    moved = false
                                    horizontalDragging = false
                                    verticalDragging = false
                                    longPressDragging = false
                                    tracking = true
                                    gestureMoveCount = 0
                                    gestureMaxDriftPx = 0f
                                    if (!currentInteractive) {
                                        val vt = velocityTrackerRef[0] ?: android.view.VelocityTracker.obtain().also {
                                            velocityTrackerRef[0] = it
                                        }
                                        vt.clear()
                                        addRawMovement(vt, event)
                                    }
                                    longPressRunnableRef[0]?.let { view.removeCallbacks(it) }
                                    longPressRunnableRef[0] = null
                                    if (currentInteractive) {
                                        // 主区域与竖屏副窗直接交互时，禁止外层 HorizontalPager 抢走左右滑动手势，并立即流式下发多指触控
                                        view.parent?.requestDisallowInterceptTouchEvent(true)
                                        dispatchMultiTouch(view, event)
                                    } else if (currentOnLongPressDragStart != null) {
                                        val lpRunnable = Runnable {
                                            if (tracking && !moved && !horizontalDragging && !currentInteractive) {
                                                longPressDragging = true
                                                dragStartRawX = lastRawX
                                                dragStartRawY = lastRawY
                                                view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                                                view.parent?.requestDisallowInterceptTouchEvent(true)
                                                currentOnLongPressDragStart?.invoke()
                                            }
                                        }
                                        longPressRunnableRef[0] = lpRunnable
                                        view.postDelayed(lpRunnable, 280L)
                                    }
                                    if (HostLog.isFileLoggingEnabled) {
                                        mapToVirtualDisplay(view, downX, downY)
                                        val vp = currentViewport
                                        HostLog.event(
                                            "SLOT_TOUCH",
                                            "slot=$slotId DOWN interactive=$currentInteractive raw=(${fmtPx(downX)},${fmtPx(downY)}) mapped=(${fmtPx(outMappedX)},${fmtPx(outMappedY)}) view=${view.width}x${view.height} fit=[${fmtPx(fitRect.left)},${fmtPx(fitRect.top)},${fmtPx(fitRect.right)},${fmtPx(fitRect.bottom)}] vp=${vp.logicalWidth}x${vp.logicalHeight} downMs=${event.downTime} evtMs=${event.eventTime}",
                                        )
                                    }
                                    true
                                }

                                MotionEvent.ACTION_POINTER_DOWN -> {
                                    if (currentInteractive && tracking) {
                                        view.parent?.requestDisallowInterceptTouchEvent(true)
                                        dispatchMultiTouch(view, event)
                                    }
                                    if (HostLog.isFileLoggingEnabled) {
                                        val px = event.getX(ptrIdx)
                                        val py = event.getY(ptrIdx)
                                        mapToVirtualDisplay(view, px, py)
                                        HostLog.event(
                                            "SLOT_TOUCH",
                                            "slot=$slotId PTR_DOWN idx=$ptrIdx id=${event.getPointerId(ptrIdx)} ptrs=${event.pointerCount} mapped=(${fmtPx(outMappedX)},${fmtPx(outMappedY)})",
                                        )
                                    }
                                    true
                                }

                                MotionEvent.ACTION_MOVE -> {
                                    if (!tracking) return@setOnTouchListener true
                                    lastX = event.getX(ptrIdx)
                                    lastY = event.getY(ptrIdx)
                                    lastRawX = event.rawX
                                    lastRawY = event.rawY
                                    gestureMoveCount++
                                    val drift = hypot((lastX - downX).toDouble(), (lastY - downY).toDouble()).toFloat()
                                    if (drift > gestureMaxDriftPx) gestureMaxDriftPx = drift
                                    if (currentInteractive) {
                                        dispatchMultiTouch(view, event)
                                    } else if (longPressDragging) {
                                        currentOnLongPressDragMove?.invoke(lastRawX - dragStartRawX, lastRawY - dragStartRawY)
                                    } else {
                                        velocityTrackerRef[0]?.let { addRawMovement(it, event) }
                                        val dx = lastRawX - downRawX
                                        val dy = lastRawY - downRawY
                                        val rawDrift = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                                        val stepRawX = lastRawX - prevMoveRawX
                                        val stepRawY = lastRawY - prevMoveRawY
                                        prevMoveRawX = lastRawX
                                        prevMoveRawY = lastRawY
                                        if (horizontalDragging) {
                                            currentOnHorizontalScrollDelta?.invoke(stepRawX)
                                        } else if (verticalDragging) {
                                            currentOnVerticalScrollDelta?.invoke(stepRawY)
                                        } else if (rawDrift > touchSlop) {
                                            moved = true
                                            longPressRunnableRef[0]?.let { view.removeCallbacks(it) }
                                            longPressRunnableRef[0] = null
                                            val hScroll = currentOnHorizontalScrollDelta
                                            val vScroll = currentOnVerticalScrollDelta
                                            if (hScroll != null && abs(dx) > abs(dy) * 1.15f) {
                                                horizontalDragging = true
                                                view.parent?.requestDisallowInterceptTouchEvent(true)
                                                val initialDelta = dx - kotlin.math.sign(dx) * (touchSlop * 0.5f)
                                                hScroll.invoke(initialDelta)
                                            } else if (vScroll != null && abs(dy) > abs(dx) * 1.15f) {
                                                verticalDragging = true
                                                view.parent?.requestDisallowInterceptTouchEvent(true)
                                                val initialDelta = dy - kotlin.math.sign(dy) * (touchSlop * 0.5f)
                                                vScroll.invoke(initialDelta)
                                            } else if (abs(dy) > abs(dx) * 1.25f) {
                                                // 顶部副窗上下滑动（上滑退回后台）由本 View 接管，左右横滑放行给无限小窗
                                                view.parent?.requestDisallowInterceptTouchEvent(true)
                                            } else if (currentSwipeDismissHorizontally && abs(dx) > abs(dy) * 1.25f) {
                                                // 竖屏侧边副窗横向滑出关闭由本 View 接管
                                                view.parent?.requestDisallowInterceptTouchEvent(true)
                                            }
                                        }
                                    }
                                    true
                                }

                                MotionEvent.ACTION_POINTER_UP -> {
                                    if (currentInteractive && tracking) {
                                        dispatchMultiTouch(view, event)
                                    }
                                    if (HostLog.isFileLoggingEnabled) {
                                        val px = event.getX(ptrIdx)
                                        val py = event.getY(ptrIdx)
                                        mapToVirtualDisplay(view, px, py)
                                        HostLog.event(
                                            "SLOT_TOUCH",
                                            "slot=$slotId PTR_UP idx=$ptrIdx id=${event.getPointerId(ptrIdx)} ptrs=${event.pointerCount} mapped=(${fmtPx(outMappedX)},${fmtPx(outMappedY)})",
                                        )
                                    }
                                    true
                                }

                                MotionEvent.ACTION_UP -> {
                                    longPressRunnableRef[0]?.let { view.removeCallbacks(it) }
                                    longPressRunnableRef[0] = null
                                    if (!tracking) return@setOnTouchListener true
                                    tracking = false
                                    lastX = event.getX(ptrIdx)
                                    lastY = event.getY(ptrIdx)
                                    lastRawX = event.rawX
                                    lastRawY = event.rawY
                                    if (currentInteractive) {
                                        dispatchMultiTouch(view, event)
                                    } else if (longPressDragging) {
                                        longPressDragging = false
                                        currentOnLongPressDragEnd?.invoke(lastRawX - dragStartRawX, lastRawY - dragStartRawY, false)
                                    } else if (horizontalDragging) {
                                        val velX = velocityTrackerRef[0]?.let { vt ->
                                            addRawMovement(vt, event)
                                            vt.computeCurrentVelocity(1000, maxFlingVelocity)
                                            vt.xVelocity
                                        } ?: 0f
                                        currentOnHorizontalScrollEnd?.invoke(velX)
                                    } else if (verticalDragging) {
                                        val velY = velocityTrackerRef[0]?.let { vt ->
                                            addRawMovement(vt, event)
                                            vt.computeCurrentVelocity(1000, maxFlingVelocity)
                                            vt.yVelocity
                                        } ?: 0f
                                        currentOnVerticalScrollEnd?.invoke(velY)
                                    } else {
                                        val dx = lastRawX - downRawX
                                        val dy = lastRawY - downRawY
                                        // 副任务区手势（点按交换主副，横屏上滑或竖屏侧边横滑退回后台）
                                        if (!moved) {
                                            currentOnTapCard?.invoke()
                                        } else if (currentSwipeDismissHorizontally) {
                                            if (abs(dx) > touchSlop * 2.4f && abs(dx) > abs(dy) * 1.2f) {
                                                currentOnSwipeOut?.invoke()
                                            }
                                        } else if (dy < -touchSlop * 2.4f && abs(dy) > abs(dx) * 1.2f) {
                                            currentOnSwipeOut?.invoke()
                                        }
                                    }
                                    horizontalDragging = false
                                    verticalDragging = false
                                    velocityTrackerRef[0]?.clear()
                                    if (HostLog.isFileLoggingEnabled) {
                                        mapToVirtualDisplay(view, lastX, lastY)
                                        HostLog.event(
                                            "SLOT_TOUCH",
                                            "slot=$slotId UP interactive=$currentInteractive raw=(${fmtPx(lastX)},${fmtPx(lastY)}) mapped=(${fmtPx(outMappedX)},${fmtPx(outMappedY)}) dt=${event.eventTime - event.downTime}ms moves=$gestureMoveCount drift=${fmtPx(gestureMaxDriftPx)}px",
                                        )
                                    }
                                    true
                                }

                                MotionEvent.ACTION_CANCEL -> {
                                    longPressRunnableRef[0]?.let { view.removeCallbacks(it) }
                                    longPressRunnableRef[0] = null
                                    if (tracking && currentInteractive) {
                                        dispatchMultiTouch(view, event)
                                    }
                                    if (longPressDragging) {
                                        longPressDragging = false
                                        currentOnLongPressDragEnd?.invoke(0f, 0f, true)
                                    }
                                    tracking = false
                                    horizontalDragging = false
                                    verticalDragging = false
                                    if (HostLog.isFileLoggingEnabled) {
                                        HostLog.event(
                                            "SLOT_TOUCH",
                                            "slot=$slotId CANCEL interactive=$currentInteractive dt=${event.eventTime - event.downTime}ms moves=$gestureMoveCount drift=${fmtPx(gestureMaxDriftPx)}px",
                                        )
                                    }
                                    true
                                }

                                else -> true
                            }
                        }
                    }
                },
                update = { view ->
                    if (clipBoundsProvider == null && view.clipBounds != clipBoundsInView) {
                        view.clipBounds = clipBoundsInView?.let { Rect(it) }
                    }
                    val bw = viewport.logicalWidth
                    val bh = viewport.logicalHeight
                    val vw = view.width
                    val vh = view.height
                    val cropFlag = (if (!interactive) 1 else 0) or (if (imeBottomAnchored) 2 else 0)
                    val bufferSizeChanged = lastTransformState[0] != bw || lastTransformState[1] != bh
                    if (bufferSizeChanged ||
                        lastTransformState[2] != vw ||
                        lastTransformState[3] != vh ||
                        lastTransformState[4] != cropFlag
                    ) {
                        lastTransformState[0] = bw
                        lastTransformState[1] = bh
                        lastTransformState[2] = vw
                        lastTransformState[3] = vh
                        lastTransformState[4] = cropFlag
                        view.surfaceTexture?.setDefaultBufferSize(bw, bh)
                        applyTextureTransform(
                            view = view,
                            bufferWidth = bw,
                            bufferHeight = bh,
                            centerCrop = false,
                            bottomAnchorWhenHeightShrunk = imeBottomAnchored,
                        )
                        if (bufferSizeChanged) {
                            view.invalidate()
                            needsResyncOnNextFrame[0] = true
                            pendingResizeRef[0]?.let { view.removeCallbacks(it) }
                            val resync = Runnable {
                                val st = view.surfaceTexture ?: return@Runnable
                                val vp = currentViewport
                                st.setDefaultBufferSize(vp.logicalWidth, vp.logicalHeight)
                                applyTextureTransform(
                                    view = view,
                                    bufferWidth = vp.logicalWidth,
                                    bufferHeight = vp.logicalHeight,
                                    centerCrop = false,
                                    bottomAnchorWhenHeightShrunk = currentImeBottomAnchored,
                                )
                                view.invalidate()
                            }
                            pendingResizeRef[0] = resync
                            view.postDelayed(resync, 120L)
                        }
                    }
                },
                onRelease = { view ->
                    OneStepSlotSnapshotRegistry.unregister(slotId, view)
                    pendingResizeRef[0]?.let { view.removeCallbacks(it) }
                    pendingResizeRef[0] = null
                    longPressRunnableRef[0]?.let { view.removeCallbacks(it) }
                    longPressRunnableRef[0] = null
                    velocityTrackerRef[0]?.recycle()
                    velocityTrackerRef[0] = null
                    view.setOnTouchListener(null)
                    view.surfaceTextureListener = null
                    textureViewRef[0] = null
                    controller.detachSlotSurface(slotId, token)
                    surfaceHolder[0]?.release()
                    surfaceHolder[0] = null
                },
            )
        }

        // 状态覆盖提示（建屏中 / 休眠中 / 需要授权 / 失败）
        when (val st = snapshot?.state) {
            is HostState.Starting -> {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.68f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (compactStatus) "启动中…" else "正在启动 ${snapshot.target.label}…",
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = if (compactStatus) 10.sp else 11.sp,
                    )
                }
            }

            is HostState.Blocked -> {
                SlotStatusMask(
                    title = when (st.reason) {
                        BlockReason.ShizukuNotInstalled -> "未安装 Shizuku"
                        BlockReason.ShizukuNotRunning -> "Shizuku 未运行"
                        BlockReason.ShizukuNotAuthorized -> "需授予 Shizuku 权限"
                        is BlockReason.TargetMissing -> "应用未安装"
                    },
                    actionLabel = if (compactStatus) "去授权" else "配置 / 授权 Shizuku",
                    compact = compactStatus,
                    onAction = {
                        if (st.reason == BlockReason.ShizukuNotAuthorized) {
                            controller.requestShizukuPermission()
                        } else {
                            onOpenShizukuGuide?.invoke()
                        }
                    },
                )
            }

            is HostState.Failed -> {
                SlotStatusMask(
                    title = if (compactStatus) "启动失败" else st.reason,
                    actionLabel = "重试",
                    compact = compactStatus,
                    onAction = { controller.retryNow() },
                )
            }

            else -> {
                if (snapshot?.hibernated == true) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF0D1524).copy(alpha = 0.82f))
                            .clickable {
                                currentOnTapCard?.invoke() ?: controller.wakeSlot(slotId)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "${snapshot.target.label}\n已智能挂起 · 点按唤醒",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SlotStatusMask(
    title: String,
    actionLabel: String,
    compact: Boolean,
    onAction: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0F1C).copy(alpha = 0.86f))
            .padding(if (compact) 6.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = if (compact) 10.sp else 12.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = if (compact) 2 else 3,
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF3B82F6))
                    .clickable(onClick = onAction)
                    .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 3.dp else 6.dp),
            ) {
                Text(
                    text = actionLabel,
                    color = Color.White,
                    fontSize = if (compact) 9.sp else 11.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/**
 * 为 [TextureView] 应用等比缩放变换矩阵，避免默认拉伸造成画面人物/图标变形：
 * - [centerCrop] = `false`（主视窗 / 竖屏侧窗）：`fitCenter` 完整显示全部 UI，配合按真实容器比例创建的虚拟屏可实现零黑边满铺；
 * - [centerCrop] = `true`（顶部副任务缩略格）：`centerCrop` 无黑边铺满缩略小卡片。
 */
private fun fmtPx(v: Float): String = java.lang.String.format(java.util.Locale.ROOT, "%.1f", v)

internal data class SlotTextureProjection(
    val scaleX: Float,
    val scaleY: Float,
    val translateX: Float,
    val translateY: Float,
    val bottomAnchored: Boolean,
)

internal fun computeSlotTextureProjection(
    viewWidth: Float,
    viewHeight: Float,
    bufferWidth: Int,
    bufferHeight: Int,
    centerCrop: Boolean,
    bottomAnchorWhenHeightShrunk: Boolean,
): SlotTextureProjection {
    if (!centerCrop &&
        bottomAnchorWhenHeightShrunk &&
        abs(viewWidth - bufferWidth.toFloat()) <= 16f &&
        viewHeight < bufferHeight.toFloat()
    ) {
        return SlotTextureProjection(
            scaleX = 1f,
            scaleY = bufferHeight.toFloat() / viewHeight,
            translateX = 0f,
            translateY = viewHeight - bufferHeight.toFloat(),
            bottomAnchored = true,
        )
    }

    val viewAspect = viewWidth / viewHeight
    val bufAspect = bufferWidth.toFloat() / bufferHeight.toFloat()
    val scaleX: Float
    val scaleY: Float
    if (centerCrop) {
        if (viewAspect > bufAspect) {
            scaleX = 1f
            scaleY = viewAspect / bufAspect
        } else {
            scaleX = bufAspect / viewAspect
            scaleY = 1f
        }
    } else {
        if (viewAspect > bufAspect) {
            scaleX = bufAspect / viewAspect
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewAspect / bufAspect
        }
    }
    return SlotTextureProjection(
        scaleX = scaleX,
        scaleY = scaleY,
        translateX = 0f,
        translateY = 0f,
        bottomAnchored = false,
    )
}

private fun applyTextureTransform(
    view: TextureView,
    bufferWidth: Int,
    bufferHeight: Int,
    centerCrop: Boolean,
    bottomAnchorWhenHeightShrunk: Boolean = false,
    overrideViewWidth: Int = 0,
    overrideViewHeight: Int = 0,
) {
    val vw = (if (overrideViewWidth > 0) overrideViewWidth else view.width).toFloat()
    val vh = (if (overrideViewHeight > 0) overrideViewHeight else view.height).toFloat()
    if (vw <= 1f || vh <= 1f || bufferWidth <= 0 || bufferHeight <= 0) return

    val proj = computeSlotTextureProjection(
        viewWidth = vw,
        viewHeight = vh,
        bufferWidth = bufferWidth,
        bufferHeight = bufferHeight,
        centerCrop = centerCrop,
        bottomAnchorWhenHeightShrunk = bottomAnchorWhenHeightShrunk,
    )
    val matrix = Matrix()
    if (proj.bottomAnchored) {
        matrix.setScale(proj.scaleX, proj.scaleY, 0f, 0f)
        matrix.postTranslate(proj.translateX, proj.translateY)
    } else {
        matrix.setScale(proj.scaleX, proj.scaleY, vw * 0.5f, vh * 0.5f)
    }
    view.setTransform(matrix)
}

private fun computeFitCenterBounds(
    viewWidth: Float,
    viewHeight: Float,
    bufferWidth: Int,
    bufferHeight: Int,
    out: RectF,
) {
    if (viewWidth <= 1f || viewHeight <= 1f || bufferWidth <= 0 || bufferHeight <= 0) {
        out.set(0f, 0f, viewWidth.coerceAtLeast(1f), viewHeight.coerceAtLeast(1f))
        return
    }
    val viewAspect = viewWidth / viewHeight
    val bufAspect = bufferWidth.toFloat() / bufferHeight.toFloat()
    if (viewAspect > bufAspect) {
        val contentW = viewWidth * (bufAspect / viewAspect)
        val left = (viewWidth - contentW) * 0.5f
        out.set(left, 0f, left + contentW, viewHeight)
    } else {
        val contentH = viewHeight * (viewAspect / bufAspect)
        val top = (viewHeight - contentH) * 0.5f
        out.set(0f, top, viewWidth, top + contentH)
    }
}
