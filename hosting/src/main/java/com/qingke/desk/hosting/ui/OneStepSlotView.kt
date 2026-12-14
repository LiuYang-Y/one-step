package com.qingke.desk.hosting.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import androidx.annotation.MainThread
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private val nextSurfaceToken = AtomicLong(1L)

/**
 * 虚拟屏渲染承载引擎：
 * - [SURFACE_VIEW]：直接走 HWC 硬件叠加，减少离屏合成拷贝与帧延迟，适合主舞台与 9:16 侧窗；
 * - [TEXTURE_VIEW]：完全融入 Compose 视图树，支持复杂圆角/裁切与无限缩略窗横滑，作为兼容回退与顶部副窗引擎。
 */
enum class SlotRenderMode {
    TEXTURE_VIEW,
    SURFACE_VIEW,
}

object OneStepSlotSnapshotRegistry {
    private val views = ConcurrentHashMap<String, WeakReference<TextureView>>()
    private val surfaceViews = ConcurrentHashMap<String, WeakReference<SurfaceView>>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun register(slotId: String, view: TextureView) {
        views[slotId] = WeakReference(view)
    }

    fun unregister(slotId: String, view: TextureView) {
        val current = views[slotId]?.get()
        if (current == null || current === view) {
            views.remove(slotId)
        }
    }

    fun registerSurface(slotId: String, view: SurfaceView) {
        surfaceViews[slotId] = WeakReference(view)
    }

    fun unregisterSurface(slotId: String, view: SurfaceView) {
        val current = surfaceViews[slotId]?.get()
        if (current == null || current === view) {
            surfaceViews.remove(slotId)
        }
    }

    @MainThread
    fun captureBitmap(slotId: String, maxLongEdgePx: Int = 0): Bitmap? {
        val view = views[slotId]?.get() ?: return null
        if (!view.isAvailable || view.width <= 1 || view.height <= 1) return null
        return runCatching {
            val vw = view.width
            val vh = view.height
            if (maxLongEdgePx > 0 && maxOf(vw, vh) > maxLongEdgePx) {
                val scale = maxLongEdgePx.toFloat() / maxOf(vw, vh).toFloat()
                val tw = (vw * scale).roundToInt().coerceAtLeast(1)
                val th = (vh * scale).roundToInt().coerceAtLeast(1)
                view.getBitmap(tw, th)
            } else {
                view.bitmap
            }
        }.getOrNull()
    }

    /**
     * 极低开销采样指定槽位最底边像素（16×16 GPU 缩放拷贝，仅 1KB），
     * 返回用于底部小白条融合的底边 RGBA 像素数组与宽高；若当前槽位由 SurfaceView 承载则返回 null。
     */
    @MainThread
    fun sampleTinyBitmapPixels(slotId: String, size: Int = 16): Triple<IntArray, Int, Int>? {
        val view = views[slotId]?.get() ?: return null
        if (!view.isAvailable || view.width <= 1 || view.height <= 1) return null
        val dim = size.coerceIn(4, 32)
        val bmp = runCatching { view.getBitmap(dim, dim) }.getOrNull() ?: return null
        return try {
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            Triple(pixels, w, h)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { bmp.recycle() }
        }
    }

    /**
     * 统一异步截帧接口：
     * - 若当前槽位由 [TextureView] 承载，直接同步抓帧回调；
     * - 若当前槽位由 [SurfaceView] 承载，通过 [PixelCopy] 异步抓末帧（带超时兜底），用于 Grace 动画无缝过渡。
     */
    @MainThread
    fun captureBitmapAsync(
        slotId: String,
        maxLongEdgePx: Int = 0,
        timeoutMs: Long = 80L,
        onResult: (Bitmap?) -> Unit,
    ) {
        val texBmp = captureBitmap(slotId, maxLongEdgePx)
        if (texBmp != null) {
            onResult(texBmp)
            return
        }
        val sv = surfaceViews[slotId]?.get()
        val surface = sv?.holder?.surface
        if (sv == null || surface == null || !surface.isValid || sv.width <= 1 || sv.height <= 1) {
            onResult(null)
            return
        }
        val vw = sv.width
        val vh = sv.height
        val tw: Int
        val th: Int
        if (maxLongEdgePx > 0 && maxOf(vw, vh) > maxLongEdgePx) {
            val scale = maxLongEdgePx.toFloat() / maxOf(vw, vh).toFloat()
            tw = (vw * scale).roundToInt().coerceAtLeast(1)
            th = (vh * scale).roundToInt().coerceAtLeast(1)
        } else {
            tw = vw
            th = vh
        }
        val bitmap = runCatching {
            Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (bitmap == null) {
            onResult(null)
            return
        }
        val completed = AtomicBoolean(false)
        val timeoutRunnable = Runnable {
            if (completed.compareAndSet(false, true)) {
                runCatching { bitmap.recycle() }
                onResult(null)
            }
        }
        mainHandler.postDelayed(timeoutRunnable, timeoutMs.coerceAtLeast(20L))
        try {
            PixelCopy.request(
                sv,
                bitmap,
                { copyResult ->
                    mainHandler.removeCallbacks(timeoutRunnable)
                    if (completed.compareAndSet(false, true)) {
                        if (copyResult == PixelCopy.SUCCESS) {
                            onResult(bitmap)
                        } else {
                            runCatching { bitmap.recycle() }
                            onResult(null)
                        }
                    } else {
                        runCatching { bitmap.recycle() }
                    }
                },
                mainHandler,
            )
        } catch (_: Throwable) {
            mainHandler.removeCallbacks(timeoutRunnable)
            if (completed.compareAndSet(false, true)) {
                runCatching { bitmap.recycle() }
                onResult(null)
            }
        }
    }
}

private class SlotTextureView(context: Context) : TextureView(context) {
    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

private class SlotSurfaceView(context: Context) : SurfaceView(context) {
    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/**
 * 复用在 [SlotTextureView] 与 [SlotSurfaceView] 上的统一触控与手势分发器。
 */
private class SlotTouchHandler(
    context: Context,
    private val controller: VdHostController,
    private val slotId: String,
    private val interactiveProvider: () -> Boolean,
    private val touchEnabledProvider: () -> Boolean,
    private val viewportProvider: () -> SlotViewportSpec,
    private val onTapCardProvider: () -> (() -> Unit)?,
    private val onSwipeOutProvider: () -> (() -> Unit)?,
    private val onHorizontalScrollDeltaProvider: () -> ((Float) -> Unit)?,
    private val onHorizontalScrollEndProvider: () -> ((Float) -> Unit)?,
    private val onVerticalScrollDeltaProvider: () -> ((Float) -> Unit)?,
    private val onVerticalScrollEndProvider: () -> ((Float) -> Unit)?,
    private val swipeDismissHorizontallyProvider: () -> Boolean,
    private val onLongPressDragStartProvider: () -> (() -> Unit)?,
    private val onLongPressDragMoveProvider: () -> ((Float, Float) -> Unit)?,
    private val onLongPressDragEndProvider: () -> ((Float, Float, Boolean) -> Unit)?,
    private val onSlotTouchedProvider: () -> (() -> Unit)?,
) : View.OnTouchListener {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val maxFlingVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var horizontalDragging = false
    private var longPressDragging = false
    private var prevMoveRawX = 0f
    private var prevMoveRawY = 0f
    private var verticalDragging = false
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var tracking = false
    private var gestureInteractive = false
    private var gestureMoveCount = 0
    private var gestureMaxDriftPx = 0f
    private var longPressRunnable: Runnable? = null
    private var velocityTracker: VelocityTracker? = null

    private val touchIds = IntArray(10)
    private val touchXs = FloatArray(10)
    private val touchYs = FloatArray(10)
    private val mappedPoint = FloatArray(2)

    private fun addRawMovement(vt: VelocityTracker, ev: MotionEvent) {
        val offsetX = ev.rawX - ev.x
        val offsetY = ev.rawY - ev.y
        ev.offsetLocation(offsetX, offsetY)
        vt.addMovement(ev)
        ev.offsetLocation(-offsetX, -offsetY)
    }

    private fun mapToVirtualDisplay(view: View, vx: Float, vy: Float) {
        val vp = viewportProvider()
        val vw = view.width.coerceAtLeast(1).toFloat()
        val vh = view.height.coerceAtLeast(1).toFloat()
        mapViewPointToVirtualDisplayInto(
            out = mappedPoint,
            vx = vx,
            vy = vy,
            viewWidth = vw,
            viewHeight = vh,
            bufferWidth = vp.logicalWidth,
            bufferHeight = vp.logicalHeight,
        )
    }

    private fun dispatchMultiTouch(view: View, event: MotionEvent) {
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
                x = mappedPoint[0],
                y = mappedPoint[1],
                downTimeMs = event.downTime,
                eventTimeMs = event.eventTime,
            )
            return
        }
        for (i in 0 until count) {
            touchIds[i] = event.getPointerId(i)
            mapToVirtualDisplay(view, event.getX(i), event.getY(i))
            touchXs[i] = mappedPoint[0]
            touchYs[i] = mappedPoint[1]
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

    fun cancelActiveGesture(hostView: View?) {
        longPressRunnable?.let { hostView?.removeCallbacks(it) }
        longPressRunnable = null
        velocityTracker?.recycle()
        velocityTracker = null
        if (tracking && gestureInteractive) {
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
        }
        if (longPressDragging) {
            longPressDragging = false
            onLongPressDragEndProvider()?.invoke(0f, 0f, true)
        }
        tracking = false
        gestureInteractive = false
        horizontalDragging = false
        verticalDragging = false
    }

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        if (!touchEnabledProvider() && !tracking) {
            if (HostLog.isFileLoggingEnabled && event.actionMasked == MotionEvent.ACTION_DOWN) {
                HostLog.event(
                    "SLOT_TOUCH",
                    "slot=$slotId BLOCKED(touchEnabled=false) interactive=${interactiveProvider()} raw=(${fmtPx(event.x)},${fmtPx(event.y)})",
                )
            }
            return false
        }
        val ptrIdx = event.actionIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
        return when (event.actionMasked) {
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
                gestureInteractive = interactiveProvider()
                gestureMoveCount = 0
                gestureMaxDriftPx = 0f
                if (!gestureInteractive) {
                    val vt = velocityTracker ?: VelocityTracker.obtain().also { velocityTracker = it }
                    vt.clear()
                    addRawMovement(vt, event)
                }
                longPressRunnable?.let { view.removeCallbacks(it) }
                longPressRunnable = null
                if (gestureInteractive) {
                    onSlotTouchedProvider()?.invoke()
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    dispatchMultiTouch(view, event)
                } else if (onLongPressDragStartProvider() != null) {
                    val lpRunnable = Runnable {
                        if (tracking && !moved && !horizontalDragging && !gestureInteractive) {
                            longPressDragging = true
                            dragStartRawX = lastRawX
                            dragStartRawY = lastRawY
                            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                            onLongPressDragStartProvider()?.invoke()
                        }
                    }
                    longPressRunnable = lpRunnable
                    view.postDelayed(lpRunnable, 280L)
                }
                if (HostLog.isFileLoggingEnabled) {
                    mapToVirtualDisplay(view, downX, downY)
                    val vp = viewportProvider()
                    HostLog.event(
                        "SLOT_TOUCH",
                        "slot=$slotId DOWN interactive=$gestureInteractive raw=(${fmtPx(downX)},${fmtPx(downY)}) mapped=(${fmtPx(mappedPoint[0])},${fmtPx(mappedPoint[1])}) view=${view.width}x${view.height} vp=${vp.logicalWidth}x${vp.logicalHeight} downMs=${event.downTime} evtMs=${event.eventTime}",
                    )
                }
                true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (gestureInteractive && tracking) {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    dispatchMultiTouch(view, event)
                }
                if (HostLog.isFileLoggingEnabled) {
                    val px = event.getX(ptrIdx)
                    val py = event.getY(ptrIdx)
                    mapToVirtualDisplay(view, px, py)
                    HostLog.event(
                        "SLOT_TOUCH",
                        "slot=$slotId PTR_DOWN idx=$ptrIdx id=${event.getPointerId(ptrIdx)} ptrs=${event.pointerCount} mapped=(${fmtPx(mappedPoint[0])},${fmtPx(mappedPoint[1])})",
                    )
                }
                true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return true
                lastX = event.getX(ptrIdx)
                lastY = event.getY(ptrIdx)
                lastRawX = event.rawX
                lastRawY = event.rawY
                gestureMoveCount++
                val drift = hypot((lastX - downX).toDouble(), (lastY - downY).toDouble()).toFloat()
                if (drift > gestureMaxDriftPx) gestureMaxDriftPx = drift
                if (gestureInteractive) {
                    dispatchMultiTouch(view, event)
                } else if (longPressDragging) {
                    onLongPressDragMoveProvider()?.invoke(lastRawX - dragStartRawX, lastRawY - dragStartRawY)
                } else {
                    velocityTracker?.let { addRawMovement(it, event) }
                    val dx = lastRawX - downRawX
                    val dy = lastRawY - downRawY
                    val rawDrift = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    val stepRawX = lastRawX - prevMoveRawX
                    val stepRawY = lastRawY - prevMoveRawY
                    prevMoveRawX = lastRawX
                    prevMoveRawY = lastRawY
                    if (horizontalDragging) {
                        onHorizontalScrollDeltaProvider()?.invoke(stepRawX)
                    } else if (verticalDragging) {
                        onVerticalScrollDeltaProvider()?.invoke(stepRawY)
                    } else if (rawDrift > touchSlop) {
                        moved = true
                        longPressRunnable?.let { view.removeCallbacks(it) }
                        longPressRunnable = null
                        val hScroll = onHorizontalScrollDeltaProvider()
                        val vScroll = onVerticalScrollDeltaProvider()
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
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (swipeDismissHorizontallyProvider() && abs(dx) > abs(dy) * 1.25f) {
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                }
                true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (gestureInteractive && tracking) {
                    dispatchMultiTouch(view, event)
                }
                if (HostLog.isFileLoggingEnabled) {
                    val px = event.getX(ptrIdx)
                    val py = event.getY(ptrIdx)
                    mapToVirtualDisplay(view, px, py)
                    HostLog.event(
                        "SLOT_TOUCH",
                        "slot=$slotId PTR_UP idx=$ptrIdx id=${event.getPointerId(ptrIdx)} ptrs=${event.pointerCount} mapped=(${fmtPx(mappedPoint[0])},${fmtPx(mappedPoint[1])})",
                    )
                }
                true
            }

            MotionEvent.ACTION_UP -> {
                longPressRunnable?.let { view.removeCallbacks(it) }
                longPressRunnable = null
                if (!tracking) return true
                val wasInteractive = gestureInteractive
                tracking = false
                gestureInteractive = false
                lastX = event.getX(ptrIdx)
                lastY = event.getY(ptrIdx)
                lastRawX = event.rawX
                lastRawY = event.rawY
                if (wasInteractive) {
                    dispatchMultiTouch(view, event)
                    onSlotTouchedProvider()?.invoke()
                } else if (longPressDragging) {
                    longPressDragging = false
                    onLongPressDragEndProvider()?.invoke(lastRawX - dragStartRawX, lastRawY - dragStartRawY, false)
                } else if (horizontalDragging) {
                    val velX = velocityTracker?.let { vt ->
                        addRawMovement(vt, event)
                        vt.computeCurrentVelocity(1000, maxFlingVelocity)
                        vt.xVelocity
                    } ?: 0f
                    onHorizontalScrollEndProvider()?.invoke(velX)
                } else if (verticalDragging) {
                    val velY = velocityTracker?.let { vt ->
                        addRawMovement(vt, event)
                        vt.computeCurrentVelocity(1000, maxFlingVelocity)
                        vt.yVelocity
                    } ?: 0f
                    onVerticalScrollEndProvider()?.invoke(velY)
                } else {
                    val dx = lastRawX - downRawX
                    val dy = lastRawY - downRawY
                    if (!moved) {
                        view.performClick()
                        onTapCardProvider()?.invoke()
                    } else if (swipeDismissHorizontallyProvider()) {
                        if (abs(dx) > touchSlop * 2.4f && abs(dx) > abs(dy) * 1.2f) {
                            onSwipeOutProvider()?.invoke()
                        }
                    } else if (dy < -touchSlop * 2.4f && abs(dy) > abs(dx) * 1.2f) {
                        onSwipeOutProvider()?.invoke()
                    }
                }
                horizontalDragging = false
                verticalDragging = false
                velocityTracker?.clear()
                if (HostLog.isFileLoggingEnabled) {
                    mapToVirtualDisplay(view, lastX, lastY)
                    HostLog.event(
                        "SLOT_TOUCH",
                        "slot=$slotId UP interactive=$wasInteractive raw=(${fmtPx(lastX)},${fmtPx(lastY)}) mapped=(${fmtPx(mappedPoint[0])},${fmtPx(mappedPoint[1])}) dt=${event.eventTime - event.downTime}ms moves=$gestureMoveCount drift=${fmtPx(gestureMaxDriftPx)}px",
                    )
                }
                true
            }

            MotionEvent.ACTION_CANCEL -> {
                longPressRunnable?.let { view.removeCallbacks(it) }
                longPressRunnable = null
                val wasInteractive = gestureInteractive
                if (tracking && wasInteractive) {
                    dispatchMultiTouch(view, event)
                }
                if (longPressDragging) {
                    longPressDragging = false
                    onLongPressDragEndProvider()?.invoke(0f, 0f, true)
                }
                tracking = false
                gestureInteractive = false
                horizontalDragging = false
                verticalDragging = false
                if (HostLog.isFileLoggingEnabled) {
                    HostLog.event(
                        "SLOT_TOUCH",
                        "slot=$slotId CANCEL interactive=$wasInteractive dt=${event.eventTime - event.downTime}ms moves=$gestureMoveCount drift=${fmtPx(gestureMaxDriftPx)}px",
                    )
                }
                true
            }

            else -> true
        }
    }
}

/**
 * OneStep 虚拟屏单槽位画面组件，支持双渲染引擎无缝切换：
 * - [SlotRenderMode.SURFACE_VIEW]：主舞台 / 9:16 侧窗直接走 HWC 硬件叠加，配合 `Surface.setFrameRate` 锁最高刷新率；
 * - [SlotRenderMode.TEXTURE_VIEW]：顶部副任务栏与兼容模式使用，完美融入圆角/裁切与无限小窗横滑；
 * - 递增 `surfaceToken` 隔离新旧 Surface 生命周期，主副互换与渲染引擎热切换绝不断流。
 */
@Composable
fun OneStepSlotView(
    controller: VdHostController,
    slotId: String,
    aspect: SlotAspect,
    interactive: Boolean,
    modifier: Modifier = Modifier,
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
    onSlotTouched: (() -> Unit)? = null,
    deferViewportResize: Boolean = false,
    clipBoundsInView: Rect? = null,
    clipBoundsProvider: (() -> Rect?)? = null,
    onOpenShizukuGuide: (() -> Unit)? = null,
    compactStatus: Boolean = false,
    renderMode: SlotRenderMode = SlotRenderMode.TEXTURE_VIEW,
    hideSurfaceDuringTransition: Boolean = false,
    onFirstFrameRendered: (() -> Unit)? = null,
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
    val currentOnSlotTouched by rememberUpdatedState(onSlotTouched)
    val currentDeferViewportResize by rememberUpdatedState(deferViewportResize)
    val currentOnFirstFrameRendered by rememberUpdatedState(onFirstFrameRendered)
    val currentHostState by rememberUpdatedState(snapshot?.state)

    DisposableEffect(controller) {
        controller.bind()
        onDispose { }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .background(Color(0xFF070B12)),
        contentAlignment = Alignment.Center,
    ) {
        key(slotId, renderMode) {
            val token = remember(slotId, renderMode) { nextSurfaceToken.getAndIncrement() }
            val touchHandlerFactory: (Context) -> SlotTouchHandler = { ctx ->
                SlotTouchHandler(
                    context = ctx,
                    controller = controller,
                    slotId = slotId,
                    interactiveProvider = { currentInteractive },
                    touchEnabledProvider = { currentTouchEnabled },
                    viewportProvider = { currentViewport },
                    onTapCardProvider = { currentOnTapCard },
                    onSwipeOutProvider = { currentOnSwipeOut },
                    onHorizontalScrollDeltaProvider = { currentOnHorizontalScrollDelta },
                    onHorizontalScrollEndProvider = { currentOnHorizontalScrollEnd },
                    onVerticalScrollDeltaProvider = { currentOnVerticalScrollDelta },
                    onVerticalScrollEndProvider = { currentOnVerticalScrollEnd },
                    swipeDismissHorizontallyProvider = { currentSwipeDismissHorizontally },
                    onLongPressDragStartProvider = { currentOnLongPressDragStart },
                    onLongPressDragMoveProvider = { currentOnLongPressDragMove },
                    onLongPressDragEndProvider = { currentOnLongPressDragEnd },
                    onSlotTouchedProvider = { currentOnSlotTouched },
                )
            }

            if (renderMode == SlotRenderMode.SURFACE_VIEW) {
                val surfaceViewRef = remember(slotId, token) { arrayOfNulls<SurfaceView>(1) }
                val lastFixedSize = remember(slotId, token) { IntArray(2) }
                val touchHandlerRef = remember(slotId, token) { arrayOfNulls<SlotTouchHandler>(1) }
                val holderCallbackRef = remember(slotId, token) { arrayOfNulls<SurfaceHolder.Callback>(1) }
                var surfaceFirstFrameReady by remember(slotId, token) { mutableStateOf(false) }
                var probeGeneration by remember(slotId, token) { mutableIntStateOf(0) }
                val aspectRatio = (viewport.logicalWidth.toFloat() / viewport.logicalHeight.coerceAtLeast(1).toFloat())
                    .coerceIn(0.25f, 4f)

                LaunchedEffect(slotId, token, clipBoundsProvider) {
                    val provider = clipBoundsProvider ?: return@LaunchedEffect
                    snapshotFlow { provider() }
                        .distinctUntilChanged()
                        .collect { rect ->
                            val sv = surfaceViewRef[0] ?: return@collect
                            if (sv.clipBounds != rect) {
                                sv.clipBounds = rect?.let(::Rect)
                            }
                        }
                }

                // 通过轻量 32x32 PixelCopy 确认 SurfaceView 硬件 BufferQueue 已真正收到首帧（非 ERROR_SOURCE_NO_DATA），
                // 首帧就绪前保持顶层不透明幕布与过渡截图，彻底杜绝 punchHole 挖穿窗口闪出系统壁纸或黑洞。
                LaunchedEffect(slotId, token, probeGeneration, hideSurfaceDuringTransition) {
                    if (probeGeneration <= 0 || hideSurfaceDuringTransition || surfaceFirstFrameReady) {
                        return@LaunchedEffect
                    }
                    val probeBitmap = runCatching {
                        Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    }.getOrNull() ?: run {
                        delay(80L)
                        surfaceFirstFrameReady = true
                        currentOnFirstFrameRendered?.invoke()
                        return@LaunchedEffect
                    }
                    try {
                        var runningNoDataCount = 0
                        for (attempt in 1..60) {
                            delay(
                                when {
                                    attempt == 1 -> 20L
                                    attempt <= 15 -> 26L
                                    else -> 75L
                                },
                            )
                            val sv = surfaceViewRef[0] ?: break
                            val surf = sv.holder.surface
                            if (surf == null || !surf.isValid || sv.width <= 1 || sv.height <= 1) continue
                            val copyRes = suspendCancellableCoroutine<Int> { cont ->
                                val handler = sv.handler ?: Handler(Looper.getMainLooper())
                                try {
                                    PixelCopy.request(
                                        sv,
                                        probeBitmap,
                                        { res -> if (cont.isActive) cont.resume(res) },
                                        handler,
                                    )
                                } catch (_: Throwable) {
                                    if (cont.isActive) cont.resume(PixelCopy.ERROR_UNKNOWN)
                                }
                            }
                            if (copyRes == PixelCopy.SUCCESS) {
                                surfaceFirstFrameReady = true
                                currentOnFirstFrameRendered?.invoke()
                                break
                            }
                            if (copyRes == PixelCopy.ERROR_SOURCE_NO_DATA) {
                                if (currentHostState is HostState.Running) {
                                    runningNoDataCount++
                                    if (runningNoDataCount == 3 || runningNoDataCount == 7) {
                                        controller.nudgeSlotSurfaceFrame(slotId, token)
                                    } else if (runningNoDataCount >= 16) {
                                        surfaceFirstFrameReady = true
                                        currentOnFirstFrameRendered?.invoke()
                                        break
                                    }
                                }
                            } else {
                                // 如遇 FLAG_SECURE 禁止像素读取，稍等 1~2 帧后直接放行显示
                                delay(24L)
                                surfaceFirstFrameReady = true
                                currentOnFirstFrameRendered?.invoke()
                                break
                            }
                        }
                    } finally {
                        runCatching { probeBitmap.recycle() }
                    }
                }

                AndroidView(
                    modifier = Modifier
                        .aspectRatio(aspectRatio)
                        .clipToBounds(),
                    factory = { ctx ->
                        val touchHandler = touchHandlerFactory(ctx)
                        touchHandlerRef[0] = touchHandler
                        SlotSurfaceView(ctx).apply {
                            surfaceViewRef[0] = this
                            OneStepSlotSnapshotRegistry.registerSurface(slotId, this)
                            setZOrderOnTop(false)
                            setZOrderMediaOverlay(false)
                            isFocusable = false
                            isFocusableInTouchMode = false
                            outlineProvider = ViewOutlineProvider.BOUNDS
                            clipToOutline = true
                            val vp = currentViewport
                            lastFixedSize[0] = vp.logicalWidth
                            lastFixedSize[1] = vp.logicalHeight
                            holder.setFixedSize(vp.logicalWidth, vp.logicalHeight)
                            visibility = if (hideSurfaceDuringTransition) View.INVISIBLE else View.VISIBLE

                            val cb = object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    val s = holder.surface
                                    if (s == null || !s.isValid) return
                                    surfaceFirstFrameReady = false
                                    val latestVp = currentViewport
                                    if (lastFixedSize[0] != latestVp.logicalWidth || lastFixedSize[1] != latestVp.logicalHeight) {
                                        lastFixedSize[0] = latestVp.logicalWidth
                                        lastFixedSize[1] = latestVp.logicalHeight
                                        holder.setFixedSize(latestVp.logicalWidth, latestVp.logicalHeight)
                                    }
                                    controller.attachSlotSurface(slotId, token, s)
                                    probeGeneration++
                                }

                                override fun surfaceChanged(
                                    holder: SurfaceHolder,
                                    format: Int,
                                    width: Int,
                                    height: Int,
                                ) = Unit

                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    surfaceFirstFrameReady = false
                                    probeGeneration++
                                    touchHandler.cancelActiveGesture(this@apply)
                                    controller.detachSlotSurface(slotId, token)
                                }
                            }
                            holderCallbackRef[0] = cb
                            holder.addCallback(cb)
                            setOnTouchListener(touchHandler)
                        }
                    },
                    update = { view ->
                        if (clipBoundsProvider == null && view.clipBounds != clipBoundsInView) {
                            view.clipBounds = clipBoundsInView?.let { Rect(it) }
                        }
                        val targetVisibility = if (hideSurfaceDuringTransition) View.INVISIBLE else View.VISIBLE
                        if (view.visibility != targetVisibility) {
                            view.visibility = targetVisibility
                        }
                        val bw = viewport.logicalWidth
                        val bh = viewport.logicalHeight
                        if (lastFixedSize[0] != bw || lastFixedSize[1] != bh) {
                            lastFixedSize[0] = bw
                            lastFixedSize[1] = bh
                            view.holder.setFixedSize(bw, bh)
                        }
                    },
                    onRelease = { view ->
                        OneStepSlotSnapshotRegistry.unregisterSurface(slotId, view)
                        holderCallbackRef[0]?.let { view.holder.removeCallback(it) }
                        holderCallbackRef[0] = null
                        touchHandlerRef[0]?.cancelActiveGesture(view)
                        touchHandlerRef[0] = null
                        view.setOnTouchListener(null)
                        surfaceViewRef[0] = null
                        controller.detachSlotSurface(slotId, token)
                    },
                )

                if (!surfaceFirstFrameReady) {
                    // SurfaceView 首帧上屏前会执行 punchHole 打穿窗口透明洞，在其上层覆盖不透明深色幕布防壁纸闪烁
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF070B12)),
                    )
                }
            } else {
                val surfaceHolder = remember(slotId, token) { arrayOfNulls<Surface>(1) }
                val textureViewRef = remember(slotId, token) { arrayOfNulls<TextureView>(1) }
                val lastTransformState = remember(slotId, token) { IntArray(5) }
                val needsResyncOnNextFrame = remember(slotId, token) { booleanArrayOf(false) }
                val firstTextureFrameDelivered = remember(slotId, token) { booleanArrayOf(false) }
                val pendingResizeRef = remember(slotId, token) { arrayOfNulls<Runnable>(1) }
                val pendingNudgeRef = remember(slotId, token) { arrayOfNulls<Runnable>(1) }
                val touchHandlerRef = remember(slotId, token) { arrayOfNulls<SlotTouchHandler>(1) }
                val transformMatrix = remember(slotId, token) { Matrix() }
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
                                reusableMatrix = transformMatrix,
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
                            Lifecycle.Event.ON_RESUME -> {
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
                                        reusableMatrix = transformMatrix,
                                    )
                                    tv.invalidate()
                                }
                                pendingResync = resync
                                tv.post(resync)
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
                        val touchHandler = touchHandlerFactory(ctx)
                        touchHandlerRef[0] = touchHandler
                        SlotTextureView(ctx).apply {
                            textureViewRef[0] = this
                            OneStepSlotSnapshotRegistry.register(slotId, this)
                            // 设为非不透明以确保外层深色底板始终绘制，避免空虚拟屏或首帧未就绪时在 FLAG_SHOW_WALLPAPER 窗口上打穿透明洞露出系统壁纸
                            isOpaque = false
                            isFocusable = false
                            isFocusableInTouchMode = false
                            outlineProvider = ViewOutlineProvider.BOUNDS
                            clipToOutline = true

                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                                    val vp = currentViewport
                                    val cropFlag = if (!currentInteractive) 1 else 0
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
                                        reusableMatrix = transformMatrix,
                                        overrideViewWidth = width,
                                        overrideViewHeight = height,
                                    )
                                    val s = Surface(st)
                                    surfaceHolder[0]?.release()
                                    surfaceHolder[0] = s
                                    firstTextureFrameDelivered[0] = false
                                    controller.attachSlotSurface(slotId, token, s)
                                    pendingNudgeRef[0]?.let { removeCallbacks(it) }
                                    val nudge = Runnable {
                                        if (!firstTextureFrameDelivered[0]) {
                                            controller.nudgeSlotSurfaceFrame(slotId, token)
                                        }
                                    }
                                    pendingNudgeRef[0] = nudge
                                    postDelayed(nudge, 95L)
                                }

                                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                                    val vp = currentViewport
                                    val cropFlag = if (!currentInteractive) 1 else 0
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
                                        reusableMatrix = transformMatrix,
                                        overrideViewWidth = width,
                                        overrideViewHeight = height,
                                    )
                                }

                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                    pendingResizeRef[0]?.let { removeCallbacks(it) }
                                    pendingResizeRef[0] = null
                                    pendingNudgeRef[0]?.let { removeCallbacks(it) }
                                    pendingNudgeRef[0] = null
                                    touchHandler.cancelActiveGesture(this@apply)
                                    controller.detachSlotSurface(slotId, token)
                                    surfaceHolder[0]?.release()
                                    surfaceHolder[0] = null
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                                    if (!firstTextureFrameDelivered[0]) {
                                        firstTextureFrameDelivered[0] = true
                                        pendingNudgeRef[0]?.let { removeCallbacks(it) }
                                        pendingNudgeRef[0] = null
                                        currentOnFirstFrameRendered?.invoke()
                                    }
                                    if (needsResyncOnNextFrame[0]) {
                                        needsResyncOnNextFrame[0] = false
                                        val vp = currentViewport
                                        val cropFlag = if (!currentInteractive) 1 else 0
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
                                            reusableMatrix = transformMatrix,
                                        )
                                    }
                                }
                            }

                            setOnTouchListener(touchHandler)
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
                        val cropFlag = if (!interactive) 1 else 0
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
                                reusableMatrix = transformMatrix,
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
                                        reusableMatrix = transformMatrix,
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
                        pendingNudgeRef[0]?.let { view.removeCallbacks(it) }
                        pendingNudgeRef[0] = null
                        touchHandlerRef[0]?.cancelActiveGesture(view)
                        touchHandlerRef[0] = null
                        view.setOnTouchListener(null)
                        view.surfaceTextureListener = null
                        textureViewRef[0] = null
                        controller.detachSlotSurface(slotId, token)
                        surfaceHolder[0]?.release()
                        surfaceHolder[0] = null
                    },
                )
            }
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
                val isTargetMissing = st.reason is BlockReason.TargetMissing
                SlotStatusMask(
                    title = when (st.reason) {
                        BlockReason.ShizukuNotInstalled -> "未安装 Shizuku"
                        BlockReason.ShizukuNotRunning -> "Shizuku 未运行"
                        BlockReason.ShizukuNotAuthorized -> "需授予 Shizuku 权限"
                        is BlockReason.TargetMissing -> "应用未安装"
                    },
                    actionLabel = when {
                        isTargetMissing -> "刷新"
                        compactStatus -> "去授权"
                        else -> "配置 / 授权 Shizuku"
                    },
                    compact = compactStatus,
                    onAction = {
                        when (st.reason) {
                            BlockReason.ShizukuNotAuthorized -> controller.requestShizukuPermission()
                            is BlockReason.TargetMissing -> controller.refresh()
                            else -> onOpenShizukuGuide?.invoke()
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
                            .semantics {
                                role = Role.Button
                                contentDescription = "${snapshot.target.label} 已挂起，点按唤醒"
                            }
                            .clickable(role = Role.Button) {
                                currentOnTapCard?.invoke() ?: controller.wakeSlot(slotId)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "${snapshot.target.label}\n已智能挂起 · 点按唤醒",
                            color = Color.White.copy(alpha = 0.88f),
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
                    .heightIn(min = if (compact) 28.dp else 36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF3B82F6))
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 4.dp else 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = actionLabel,
                    color = Color.White,
                    fontSize = if (compact) 10.sp else 12.sp,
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
)

internal fun computeSlotTextureProjection(
    viewWidth: Float,
    viewHeight: Float,
    bufferWidth: Int,
    bufferHeight: Int,
    centerCrop: Boolean,
): SlotTextureProjection {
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
    )
}

private fun applyTextureTransform(
    view: TextureView,
    bufferWidth: Int,
    bufferHeight: Int,
    centerCrop: Boolean,
    reusableMatrix: Matrix = Matrix(),
    overrideViewWidth: Int = 0,
    overrideViewHeight: Int = 0,
) {
    val vw = (if (overrideViewWidth > 0) overrideViewWidth else view.width).toFloat()
    val vh = (if (overrideViewHeight > 0) overrideViewHeight else view.height).toFloat()
    if (vw <= 1f || vh <= 1f || bufferWidth <= 0 || bufferHeight <= 0) return

    val viewAspect = vw / vh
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
    reusableMatrix.reset()
    reusableMatrix.setScale(scaleX, scaleY, vw * 0.5f, vh * 0.5f)
    view.setTransform(reusableMatrix)
    view.invalidate()
}

internal fun mapViewPointToVirtualDisplayInto(
    out: FloatArray,
    vx: Float,
    vy: Float,
    viewWidth: Float,
    viewHeight: Float,
    bufferWidth: Int,
    bufferHeight: Int,
) {
    val vw = viewWidth.coerceAtLeast(1f)
    val vh = viewHeight.coerceAtLeast(1f)
    val bw = bufferWidth.coerceAtLeast(1)
    val bh = bufferHeight.coerceAtLeast(1)
    val left: Float
    val top: Float
    val contentW: Float
    val contentH: Float
    if (vw <= 1f || vh <= 1f) {
        left = 0f
        top = 0f
        contentW = vw
        contentH = vh
    } else {
        val viewAspect = vw / vh
        val bufAspect = bw.toFloat() / bh.toFloat()
        if (viewAspect > bufAspect) {
            contentW = vw * (bufAspect / viewAspect)
            contentH = vh
            left = (vw - contentW) * 0.5f
            top = 0f
        } else {
            contentW = vw
            contentH = vh * (viewAspect / bufAspect)
            left = 0f
            top = (vh - contentH) * 0.5f
        }
    }
    val cw = contentW.coerceAtLeast(1f)
    val ch = contentH.coerceAtLeast(1f)
    out[0] = (((vx - left) / cw) * bw).coerceIn(0f, (bw - 1).toFloat())
    out[1] = (((vy - top) / ch) * bh).coerceIn(0f, (bh - 1).toFloat())
}

internal fun mapViewPointToVirtualDisplay(
    vx: Float,
    vy: Float,
    viewWidth: Float,
    viewHeight: Float,
    bufferWidth: Int,
    bufferHeight: Int,
): Pair<Float, Float> {
    val out = FloatArray(2)
    mapViewPointToVirtualDisplayInto(
        out = out,
        vx = vx,
        vy = vy,
        viewWidth = viewWidth,
        viewHeight = viewHeight,
        bufferWidth = bufferWidth,
        bufferHeight = bufferHeight,
    )
    return out[0] to out[1]
}
