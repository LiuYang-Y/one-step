package com.qingke.desk.hosting.ui

import android.graphics.Matrix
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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

/**
 * MiStep 虚拟屏单槽位画面组件（基于硬件加速 [TextureView]）。
 *
 * 相比 SurfaceView：
 * - 完美融入 HorizontalPager 横滑与圆角裁切，不会出现 Surface 穿透顶层弹窗或黑洞残影；
 * - 通过 `SurfaceTexture.setDefaultBufferSize(logicalW, logicalH)` 保持固定逻辑分辨率，
 *   主区域与顶部 1/4 副任务格之间互换时由硬件等比缩放，应用零重排、零重启；
 * - 使用递增 `surfaceToken` 隔离新旧 TextureView 生命周期，主副互换绝不丢帧。
 */
@Composable
fun MiStepSlotView(
    controller: VdHostController,
    slotId: String,
    aspect: SlotAspect,
    interactive: Boolean,
    touchEnabled: Boolean = true,
    onTapCard: (() -> Unit)? = null,
    onSwipeOutDismiss: (() -> Unit)? = null,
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
            val lifecycleOwner = LocalLifecycleOwner.current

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
                        isOpaque = true
                        outlineProvider = ViewOutlineProvider.BOUNDS
                        clipToOutline = true

                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                                val hostDpi = resources.displayMetrics.densityDpi
                                val vp = if (currentInteractive && width > 1 && height > 1) {
                                    computeAdaptiveViewportSpec(width, height, hostDpi).also {
                                        controller.updateSlotViewport(slotId, it)
                                    }
                                } else {
                                    currentViewport
                                }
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
                                val hostDpi = resources.displayMetrics.densityDpi
                                val vp = if (currentInteractive && width > 1 && height > 1) {
                                    computeAdaptiveViewportSpec(width, height, hostDpi).also {
                                        controller.updateSlotViewport(slotId, it)
                                    }
                                } else {
                                    currentViewport
                                }
                                st.setDefaultBufferSize(vp.logicalWidth, vp.logicalHeight)
                                applyTextureTransform(
                                    view = this@apply,
                                    bufferWidth = vp.logicalWidth,
                                    bufferHeight = vp.logicalHeight,
                                    centerCrop = false,
                                )
                            }

                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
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
                                    st.setDefaultBufferSize(vp.logicalWidth, vp.logicalHeight)
                                    applyTextureTransform(
                                        view = this@apply,
                                        bufferWidth = vp.logicalWidth,
                                        bufferHeight = vp.logicalHeight,
                                        centerCrop = false,
                                    )
                                }
                            }
                        }

                        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
                        var downX = 0f
                        var downY = 0f
                        var lastX = 0f
                        var lastY = 0f
                        var moved = false
                        var tracking = false
                        val touchIds = IntArray(10)
                        val touchXs = FloatArray(10)
                        val touchYs = FloatArray(10)
                        val fitRect = RectF()
                        var outMappedX = 0f
                        var outMappedY = 0f

                        fun mapToVirtualDisplay(view: android.view.View, vx: Float, vy: Float) {
                            val vp = currentViewport
                            val vw = view.width.coerceAtLeast(1).toFloat()
                            val vh = view.height.coerceAtLeast(1).toFloat()
                            computeFitCenterBounds(
                                viewWidth = vw,
                                viewHeight = vh,
                                bufferWidth = vp.logicalWidth,
                                bufferHeight = vp.logicalHeight,
                                out = fitRect,
                            )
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
                            if (!currentTouchEnabled) return@setOnTouchListener false
                            val ptrIdx = event.actionIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = event.getX(ptrIdx)
                                    downY = event.getY(ptrIdx)
                                    lastX = downX
                                    lastY = downY
                                    moved = false
                                    tracking = true
                                    if (currentInteractive) {
                                        // 主区域与竖屏副窗直接交互时，禁止外层 HorizontalPager 抢走左右滑动手势，并立即流式下发多指触控
                                        view.parent?.requestDisallowInterceptTouchEvent(true)
                                        dispatchMultiTouch(view, event)
                                    }
                                    true
                                }

                                MotionEvent.ACTION_POINTER_DOWN -> {
                                    if (currentInteractive && tracking) {
                                        view.parent?.requestDisallowInterceptTouchEvent(true)
                                        dispatchMultiTouch(view, event)
                                    }
                                    true
                                }

                                MotionEvent.ACTION_MOVE -> {
                                    if (!tracking) return@setOnTouchListener true
                                    lastX = event.getX(ptrIdx)
                                    lastY = event.getY(ptrIdx)
                                    if (currentInteractive) {
                                        dispatchMultiTouch(view, event)
                                    } else {
                                        val dx = lastX - downX
                                        val dy = lastY - downY
                                        if (hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                                            moved = true
                                            if (abs(dy) > abs(dx) * 1.25f) {
                                                // 顶部副窗上下滑动（上滑退回后台）由本 View 接管，左右横滑放行给无限小窗 LazyRow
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
                                    true
                                }

                                MotionEvent.ACTION_UP -> {
                                    if (!tracking) return@setOnTouchListener true
                                    tracking = false
                                    lastX = event.getX(ptrIdx)
                                    lastY = event.getY(ptrIdx)
                                    if (currentInteractive) {
                                        dispatchMultiTouch(view, event)
                                    } else {
                                        val dx = lastX - downX
                                        val dy = lastY - downY
                                        // 副任务区手势（对齐 MiStep 1.0.4：点按交换主副，向上滑出退回后台）
                                        if (!moved) {
                                            currentOnTapCard?.invoke()
                                        } else if (dy < -touchSlop * 2.4f && abs(dy) > abs(dx) * 1.2f) {
                                            currentOnSwipeOut?.invoke()
                                        }
                                    }
                                    true
                                }

                                MotionEvent.ACTION_CANCEL -> {
                                    if (tracking && currentInteractive) {
                                        dispatchMultiTouch(view, event)
                                    }
                                    tracking = false
                                    true
                                }

                                else -> true
                            }
                        }
                    }
                },
                update = { view ->
                    val bw = viewport.logicalWidth
                    val bh = viewport.logicalHeight
                    val vw = view.width
                    val vh = view.height
                    val cropFlag = if (!interactive) 1 else 0
                    if (lastTransformState[0] != bw ||
                        lastTransformState[1] != bh ||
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
                        )
                    }
                },
                onRelease = { view ->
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
private fun applyTextureTransform(
    view: TextureView,
    bufferWidth: Int,
    bufferHeight: Int,
    centerCrop: Boolean,
) {
    val vw = view.width.toFloat()
    val vh = view.height.toFloat()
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
    val matrix = Matrix()
    matrix.setScale(scaleX, scaleY, vw * 0.5f, vh * 0.5f)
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
