package com.qingke.desk.onestep

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.hosting.ShellCommandSecurity
import com.qingke.desk.shell.computePinyinIndex
import com.qingke.desk.shell.createBadgedCloneDrawable
import com.qingke.desk.shell.extractUserIdFromHandle
import com.qingke.desk.shell.formatCloneAppLabel
import com.qingke.desk.shell.parseResolvedActivity
import com.qingke.desk.shell.parseSecondaryUserIds
import com.qingke.desk.shell.parseThirdPartyPackages
import kotlin.math.exp

internal data class QuickDrawerAppItem(
    val packageName: String,
    val activityName: String,
    val label: String,
    val icon: Drawable?,
    val indexChar: Char = '#',
    val userId: Int = 0,
) {
    val appKey: String get() = if (userId == 0) packageName else "$packageName@$userId"
    val uniqueUiKey: String get() = "$packageName/$activityName@$userId"
}

/**
 * 桌面外 / 原生应用内「全局 A–Z 高斯波浪侧滑索引」悬浮层：
 * - 在小白条处上下滑动 0ms 同步呼出，手指无需抬起即可继续沿边波浪搓选字母 → 往内滑过图标 → 松手直开（一步双窗）；
 * - 若松手停在多应用字母组上未选具体图标，自动切换为可点击固定态（PINNED），方便直接轻点图标或切换顶部配对状态；
 * - 图标命中采用组包围盒就近吸附算法（与舞台内 `GlobalEdgeAppIndexOverlay` 一致），绝不滑进缝隙选空。
 */
internal class EdgeSwipeAppDrawerOverlay(
    private val context: Context,
    private val windowManager: WindowManager,
) {
    private var rootView: View? = null
    private var rootWmParams: WindowManager.LayoutParams? = null
    private var activeSession: ScrubOverlaySession? = null

    val isShowing: Boolean get() = rootView != null

    fun dismiss() {
        activeSession = null
        rootWmParams = null
        val v = rootView ?: return
        rootView = null
        runCatching { windowManager.removeViewImmediate(v) }
            .onFailure { HostLog.w("EdgeSwipeAppDrawerOverlay removeView failed: ${it.javaClass.simpleName}") }
    }

    /**
     * 0ms 同步弹出全屏索引浮层并进入「外部单指跟手模式」（`FLAG_NOT_TOUCHABLE` 透传，避免抢断 `CornerHotspotView` 的手势流）。
     */
    fun showForExternalScrub(
        isRightEdge: Boolean,
        initialRawX: Float,
        initialRawY: Float,
        allApps: List<QuickDrawerAppItem>,
        suspendedSessionLabels: List<String>,
        shizukuReady: Boolean,
        onPickApp: (app: QuickDrawerAppItem, pairWithNative: Boolean) -> Unit,
        onCommand: (Mode2LaunchCommand) -> Unit,
    ): Boolean {
        dismiss()
        if (allApps.isEmpty()) return false

        val session = ScrubOverlaySession(
            isRightEdge = isRightEdge,
            allApps = allApps,
            suspendedSessionLabels = suspendedSessionLabels,
            shizukuReady = shizukuReady,
            onPickApp = onPickApp,
            onCommand = onCommand,
        )
        if (!session.attach(initialRawX, initialRawY)) {
            return false
        }
        activeSession = session
        return true
    }

    /** 后台异步拿到原生前台应用（如微信）后，实时更新顶部「携微信一步双窗」胶囊并过滤自身包名。 */
    fun updateForegroundContext(
        foregroundNativeTask: CapturedNativeTask?,
        blockedByNativeDirect: Boolean,
    ) {
        activeSession?.updateForegroundContext(foregroundNativeTask, blockedByNativeDirect)
    }

    /** 后台刷新完最新已安装应用及其分身后，若索引浮层仍在显示则无闪烁热更新。 */
    fun updateApps(freshApps: List<QuickDrawerAppItem>) {
        activeSession?.updateApps(freshApps)
    }

    /** 接收 `CornerHotspotView` 持续转发的同一根手指 `ACTION_MOVE` 全局屏幕坐标。 */
    fun onExternalScrubMove(rawX: Float, rawY: Float) {
        activeSession?.onExternalScrubMove(rawX, rawY)
    }

    /** 接收 `CornerHotspotView` 转发的 `ACTION_UP / CANCEL`：有悬停图标则松手直开，否则留在固定态供点选。 */
    fun onExternalScrubEnd(cancelled: Boolean) {
        activeSession?.onExternalScrubEnd(cancelled)
    }

    private inner class ScrubOverlaySession(
        private val isRightEdge: Boolean,
        private var allApps: List<QuickDrawerAppItem>,
        private val suspendedSessionLabels: List<String>,
        private val shizukuReady: Boolean,
        private val onPickApp: (app: QuickDrawerAppItem, pairWithNative: Boolean) -> Unit,
        private val onCommand: (Mode2LaunchCommand) -> Unit,
    ) {
        private val density = context.resources.displayMetrics.density
        private fun dp(v: Float): Int = (v * density + 0.5f).toInt()
        private fun dpF(v: Float): Float = v * density

        private val grouped = LinkedHashMap<Char, List<QuickDrawerAppItem>>()
        private var letters: List<Char> = emptyList()
        private var selectedLetter: Char = 'A'
        private var hoveredAppKey: String? = null
        private var inwardLocked: Boolean = false
        private var isPinned: Boolean = false
        private var pairWithNative: Boolean = true
        private var nativeTask: CapturedNativeTask? = null
        private var nativeBlocked: Boolean = false

        private val lockInwardPx = dpF(46f)
        private val unlockInwardPx = dpF(32f)
        private val screenW = context.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(360f)
        private val screenH = context.resources.displayMetrics.heightPixels.toFloat().coerceAtLeast(600f)
        private val railTopPx = dpF(88f)
        private val railBottomPx = dpF(28f)
        private val railHeightPx = (screenH - railTopPx - railBottomPx).coerceAtLeast(240f)

        private val iconViewRects = HashMap<String, RectF>()
        private val iconBoxes = HashMap<String, View>()

        private lateinit var root: FrameLayout
        private lateinit var topBar: LinearLayout
        private lateinit var floatingGroup: LinearLayout
        private lateinit var hoverLabelPill: TextView
        private lateinit var bigLetterText: TextView
        private lateinit var iconGrid: LinearLayout
        private lateinit var railView: GaussianAlphabetRailView

        private fun rebuildGroups(excludeAppKey: String?) {
            grouped.clear()
            val hiddenKeys = ShellSettings.oneStepHiddenApps(context).toSet()
            val pinnedRank = ShellSettings.oneStepPinnedApps(context)
                .withIndex()
                .associate { it.value to it.index }
            val byChar = allApps
                .asSequence()
                .filterNot { it.appKey in hiddenKeys }
                .filterNot { excludeAppKey != null && it.appKey == excludeAppKey }
                .groupBy { it.indexChar }
            val groupComparator = compareBy<QuickDrawerAppItem> {
                pinnedRank[it.appKey] ?: pinnedRank[it.packageName] ?: Int.MAX_VALUE
            }.thenBy { it.label }.thenBy { it.userId }
            for (c in 'A'..'Z') {
                byChar[c]?.takeIf { it.isNotEmpty() }?.let { grouped[c] = it.sortedWith(groupComparator) }
            }
            byChar['#']?.takeIf { it.isNotEmpty() }?.let { grouped['#'] = it.sortedWith(groupComparator) }
            letters = grouped.keys.toList()
        }

        fun attach(initialRawX: Float, initialRawY: Float): Boolean {
            rebuildGroups(excludeAppKey = null)
            if (letters.isEmpty()) return false
            selectedLetter = letterForRawY(initialRawY)

            root = object : FrameLayout(context) {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                        dismiss()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
            }.apply {
                setBackgroundColor(Color.argb(92, 6, 11, 22))
                isFocusableInTouchMode = true
                setOnClickListener { dismiss() }
            }

            topBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            root.addView(
                topBar,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                ).apply {
                    topMargin = dp(46f)
                },
            )
            rebuildTopBar()

            floatingGroup = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (isRightEdge) Gravity.END else Gravity.START
                clipChildren = false
                clipToPadding = false
            }
            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            hoverLabelPill = TextView(context).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(Color.argb(230, 15, 23, 42))
                    cornerRadius = dpF(999f)
                    setStroke(dp(1f), Color.argb(170, 96, 165, 250))
                }
                setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
                visibility = View.GONE
            }
            bigLetterText = TextView(context).apply {
                text = selectedLetter.toString()
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                setShadowLayer(dpF(6f), 0f, dpF(2f), Color.argb(180, 0, 0, 0))
            }
            if (isRightEdge) {
                headerRow.addView(
                    hoverLabelPill,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(10f)
                    },
                )
                headerRow.addView(bigLetterText)
            } else {
                headerRow.addView(bigLetterText)
                headerRow.addView(
                    hoverLabelPill,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(10f)
                    },
                )
            }

            iconGrid = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (isRightEdge) Gravity.END else Gravity.START
                clipChildren = false
                clipToPadding = false
            }
            floatingGroup.addView(
                headerRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10f)
                },
            )
            // 显式指定 WRAP_CONTENT，避免垂直 LinearLayout 默认生成 MATCH_PARENT 导致 iconGrid 被压扁到仅剩单个大字母宽度
            floatingGroup.addView(
                iconGrid,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            floatingGroup.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                refreshIconRects()
            }

            root.addView(
                floatingGroup,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or if (isRightEdge) Gravity.END else Gravity.START,
                ).apply {
                    if (isRightEdge) marginEnd = dp(58f) else marginStart = dp(58f)
                    topMargin = dp(100f)
                },
            )

            railView = GaussianAlphabetRailView(
                context = context,
                letters = letters,
                isRightEdge = isRightEdge,
                initialLetter = selectedLetter,
                onLetterChanged = { letter, rawY ->
                    if (letter != selectedLetter) {
                        rebuildIconGrid(letter)
                    }
                    moveFloatingGroupTo(rawY)
                },
                onScrubPointerInward = { rx, ry ->
                    val hit = findBestIconHit(rx, ry)
                    if (hit != hoveredAppKey && hit != null) {
                        triggerTickHaptic(root)
                    }
                    updateHoverHighlight(hit)
                },
                onScrubReleased = { wasLocked ->
                    handleRelease(wasLocked)
                },
            )
            root.addView(
                railView,
                FrameLayout.LayoutParams(
                    dp(46f),
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.TOP or if (isRightEdge) Gravity.END else Gravity.START,
                ).apply {
                    topMargin = railTopPx.toInt()
                    bottomMargin = railBottomPx.toInt()
                },
            )

            rebuildIconGrid(selectedLetter)

            // 初始处于外部单指跟手模式：FLAG_NOT_TOUCHABLE + FLAG_NOT_FOCUSABLE，确保 CornerHotspotView 的触摸流 100% 不中断
            val wmParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            val added = runCatching {
                windowManager.addView(root, wmParams)
                true
            }.onFailure {
                HostLog.w("EdgeSwipeAppDrawerOverlay addView failed: ${it.javaClass.simpleName}: ${it.message}")
            }.getOrDefault(false)

            if (!added) return false
            rootView = root
            rootWmParams = wmParams
            root.alpha = 0f
            root.animate().alpha(1f).setDuration(90L).start()
            onExternalScrubMove(initialRawX, initialRawY)
            return true
        }

        fun updateForegroundContext(task: CapturedNativeTask?, blocked: Boolean) {
            nativeTask = task
            nativeBlocked = blocked
            pairWithNative = task != null && !blocked
            if (task != null) {
                rebuildGroups(excludeAppKey = task.appKey)
                railView.updateLetters(letters, selectedLetter)
                if (selectedLetter !in letters && letters.isNotEmpty()) {
                    selectedLetter = letters.first()
                }
                rebuildIconGrid(selectedLetter)
            }
            rebuildTopBar()
        }

        fun updateApps(freshApps: List<QuickDrawerAppItem>) {
            val prevLetters = letters
            val prevCurrentKeys = grouped[selectedLetter]?.map { it.uniqueUiKey }.orEmpty()
            allApps = freshApps
            rebuildGroups(excludeAppKey = nativeTask?.appKey)
            if (letters.isEmpty()) {
                dismiss()
                return
            }
            val letterChanged = selectedLetter !in letters
            if (letterChanged) {
                selectedLetter = letters.first()
            }
            if (letters != prevLetters || letterChanged) {
                railView.updateLetters(letters, selectedLetter)
            }
            val nextCurrentKeys = grouped[selectedLetter]?.map { it.uniqueUiKey }.orEmpty()
            if (letterChanged || nextCurrentKeys != prevCurrentKeys) {
                rebuildIconGrid(selectedLetter)
            }
        }

        fun onExternalScrubMove(rawX: Float, rawY: Float) {
            if (isPinned || letters.isEmpty()) return
            val inwardPx = if (isRightEdge) (screenW - rawX).coerceAtLeast(0f) else rawX.coerceAtLeast(0f)
            if (!inwardLocked && inwardPx >= lockInwardPx) {
                inwardLocked = true
                railView.setExternalWaveState(active = false, localY = (rawY - railTopPx).coerceIn(0f, railHeightPx), letter = selectedLetter)
            } else if (inwardLocked && inwardPx <= unlockInwardPx) {
                inwardLocked = false
                updateHoverHighlight(null)
            }

            if (!inwardLocked) {
                val nextLetter = letterForRawY(rawY)
                if (nextLetter != selectedLetter) {
                    triggerTickHaptic(root)
                    rebuildIconGrid(nextLetter)
                }
                railView.setExternalWaveState(
                    active = true,
                    localY = (rawY - railTopPx).coerceIn(0f, railHeightPx),
                    letter = selectedLetter,
                )
                moveFloatingGroupTo(rawY)
            } else {
                val hit = findBestIconHit(rawX, rawY)
                if (hit != hoveredAppKey && hit != null) {
                    triggerTickHaptic(root)
                }
                updateHoverHighlight(hit)
            }
        }

        fun onExternalScrubEnd(cancelled: Boolean) {
            if (isPinned) return
            railView.setExternalWaveState(active = false, localY = 0f, letter = selectedLetter)
            if (cancelled) {
                dismiss()
                return
            }
            handleRelease(wasInwardLocked = inwardLocked)
        }

        private fun handleRelease(wasInwardLocked: Boolean) {
            val targetKey = hoveredAppKey
            val list = grouped[selectedLetter].orEmpty()
            val hitApp = targetKey?.let { k -> list.firstOrNull { it.appKey == k } }
            when {
                hitApp != null -> {
                    root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    dismiss()
                    onPickApp(hitApp, pairWithNative)
                }
                !wasInwardLocked && list.size == 1 -> {
                    root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    dismiss()
                    onPickApp(list.first(), pairWithNative)
                }
                !wasInwardLocked && list.size > 1 -> {
                    // 切为可交互固定态（PINNED），用户可直接点选图标或顶部胶囊，点空白/返回关闭
                    promoteToPinnedInteractive()
                }
                else -> {
                    dismiss()
                }
            }
        }

        private fun promoteToPinnedInteractive() {
            if (isPinned) return
            isPinned = true
            updateHoverHighlight(null)
            val params = rootWmParams ?: return
            params.flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            runCatching { windowManager.updateViewLayout(root, params) }
                .onFailure { HostLog.w("EdgeSwipeAppDrawerOverlay promoteToPinned failed: ${it.javaClass.simpleName}") }
        }

        private fun letterForRawY(rawY: Float): Char {
            if (letters.isEmpty()) return '#'
            val localY = (rawY - railTopPx).coerceIn(0f, railHeightPx)
            val idx = ((localY / railHeightPx) * letters.size).toInt().coerceIn(0, letters.lastIndex)
            return letters[idx]
        }

        private fun rebuildTopBar() {
            topBar.removeAllViews()
            if (!shizukuReady) {
                topBar.addView(
                    buildTopCapsule(
                        text = "⚠ 托管通道已断开 · 点此重连",
                        bgColor = Color.argb(215, 146, 64, 14),
                        strokeColor = Color.argb(210, 251, 191, 36),
                        textColor = Color.argb(255, 254, 243, 199),
                        onClick = {
                            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            dismiss()
                            onCommand(Mode2LaunchCommand.OpenShizukuGuide)
                        },
                    ),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(6f)
                    },
                )
            } else {
                val task = nativeTask
                if (task != null) {
                    if (nativeBlocked) {
                        topBar.addView(
                            buildTopCapsule(
                                text = "安全应用「${task.label}」保持原生",
                                bgColor = Color.argb(175, 113, 63, 18),
                                strokeColor = Color.argb(140, 250, 204, 21),
                                textColor = Color.argb(245, 254, 240, 138),
                                onClick = {},
                            ),
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                marginEnd = dp(6f)
                            },
                        )
                    } else {
                        val pairPill = TextView(context).apply {
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                            typeface = Typeface.DEFAULT_BOLD
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
                        }
                        fun syncPairPill() {
                            pairPill.text = if (pairWithNative) "✓ 携「${task.label}」一步双窗" else "○ 单开新应用"
                            pairPill.setTextColor(if (pairWithNative) Color.WHITE else Color.argb(210, 203, 213, 225))
                            pairPill.background = GradientDrawable().apply {
                                setColor(if (pairWithNative) Color.argb(210, 29, 78, 216) else Color.argb(170, 30, 41, 59))
                                cornerRadius = dpF(999f)
                                setStroke(
                                    dp(1f),
                                    if (pairWithNative) Color.argb(200, 147, 197, 253) else Color.argb(90, 148, 163, 184),
                                )
                            }
                        }
                        syncPairPill()
                        pairPill.setOnClickListener {
                            pairWithNative = !pairWithNative
                            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            syncPairPill()
                        }
                        topBar.addView(
                            pairPill,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                marginEnd = dp(6f)
                            },
                        )
                    }
                }
            }

            if (suspendedSessionLabels.isNotEmpty()) {
                topBar.addView(
                    buildTopCapsule(
                        text = "▶ 恢复 ${suspendedSessionLabels.size} 窗",
                        bgColor = Color.argb(205, 14, 116, 144),
                        strokeColor = Color.argb(165, 103, 232, 249),
                        textColor = Color.WHITE,
                        onClick = {
                            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            dismiss()
                            onCommand(Mode2LaunchCommand.RestoreSession)
                        },
                    ),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(6f)
                    },
                )
            }

            topBar.addView(
                buildTopCapsule(
                    text = "设置",
                    bgColor = Color.argb(180, 30, 41, 59),
                    strokeColor = Color.argb(100, 148, 163, 184),
                    textColor = Color.argb(235, 226, 232, 240),
                    onClick = {
                        it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        dismiss()
                        onCommand(Mode2LaunchCommand.OpenControlHub)
                    },
                ),
            )
        }

        private fun rebuildIconGrid(letter: Char) {
            selectedLetter = letter
            bigLetterText.text = letter.toString()
            iconGrid.removeAllViews()
            iconBoxes.clear()
            iconViewRects.clear()
            hoveredAppKey = null
            hoverLabelPill.visibility = View.GONE

            val maxRows = ((screenH - dpF(168f)) / dpF(76f)).toInt().coerceIn(4, 8)
            val list = grouped[letter].orEmpty().take(maxRows * 4)
            val rows = list.chunked(4)
            val iconSizePx = dp(48f)
            val gapPx = dp(12f)

            rows.forEachIndexed { rIdx, rowItems ->
                val rowView = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }
                rowItems.forEachIndexed { cIdx, app ->
                    val cell = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        clipChildren = false
                        clipToPadding = false
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            dismiss()
                            onPickApp(app, pairWithNative)
                        }
                    }
                    val iconHolder = FrameLayout(context).apply {
                        background = GradientDrawable().apply {
                            setColor(if (app.icon != null) Color.TRANSPARENT else Color.rgb(30, 41, 59))
                            cornerRadius = dpF(13f)
                        }
                        clipToOutline = true
                        elevation = dpF(6f)
                    }
                    val iv = ImageView(context).apply {
                        if (app.icon != null) setImageDrawable(app.icon)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }
                    iconHolder.addView(iv, FrameLayout.LayoutParams(iconSizePx, iconSizePx))

                    val tv = TextView(context).apply {
                        text = app.label
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        gravity = Gravity.CENTER
                        setShadowLayer(dpF(3f), 0f, dpF(1f), Color.argb(200, 0, 0, 0))
                    }
                    cell.addView(iconHolder, LinearLayout.LayoutParams(iconSizePx, iconSizePx))
                    cell.addView(
                        tv,
                        LinearLayout.LayoutParams(dp(60f), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(4f)
                        },
                    )
                    iconBoxes[app.appKey] = cell
                    rowView.addView(
                        cell,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            if (cIdx > 0) marginStart = gapPx
                        },
                    )
                }
                iconGrid.addView(
                    rowView,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (rIdx > 0) topMargin = gapPx
                    },
                )
            }
            floatingGroup.post { refreshIconRects() }
        }

        private fun moveFloatingGroupTo(fingerRawY: Float) {
            val groupH = floatingGroup.height.toFloat().coerceAtLeast(dpF(120f))
            val minTop = dpF(92f)
            val maxTop = (screenH - groupH - dpF(32f)).coerceAtLeast(minTop)
            val targetY = (fingerRawY - groupH * 0.44f).coerceIn(minTop, maxTop)
            floatingGroup.y = targetY
            refreshIconRects()
        }

        private fun refreshIconRects() {
            val loc = IntArray(2)
            for ((k, v) in iconBoxes) {
                v.getLocationOnScreen(loc)
                if (v.width > 0 && v.height > 0) {
                    iconViewRects[k] = RectF(
                        loc[0].toFloat(),
                        loc[1].toFloat(),
                        (loc[0] + v.width).toFloat(),
                        (loc[1] + v.height).toFloat(),
                    )
                }
            }
        }

        private fun findBestIconHit(rawX: Float, rawY: Float): String? {
            if (iconViewRects.isEmpty()) refreshIconRects()
            if (iconViewRects.isEmpty()) return null
            val inflatePx = dpF(8f)
            for ((k, r) in iconViewRects) {
                if (rawX >= r.left - inflatePx && rawX <= r.right + inflatePx &&
                    rawY >= r.top - inflatePx && rawY <= r.bottom + inflatePx
                ) {
                    return k
                }
            }
            var minL = Float.POSITIVE_INFINITY
            var minT = Float.POSITIVE_INFINITY
            var maxR = Float.NEGATIVE_INFINITY
            var maxB = Float.NEGATIVE_INFINITY
            for (r in iconViewRects.values) {
                if (r.left < minL) minL = r.left
                if (r.top < minT) minT = r.top
                if (r.right > maxR) maxR = r.right
                if (r.bottom > maxB) maxB = r.bottom
            }
            val snapMargin = dpF(22f)
            if (rawX < minL - snapMargin || rawX > maxR + snapMargin ||
                rawY < minT - snapMargin || rawY > maxB + snapMargin
            ) {
                return null
            }
            var bestKey: String? = null
            var bestDist = Float.POSITIVE_INFINITY
            for ((k, r) in iconViewRects) {
                val dx = rawX - r.centerX()
                val dy = rawY - r.centerY()
                val dist = dx * dx + dy * dy
                if (dist < bestDist) {
                    bestDist = dist
                    bestKey = k
                }
            }
            return bestKey
        }

        private fun updateHoverHighlight(nextKey: String?) {
            if (hoveredAppKey == nextKey) return
            hoveredAppKey = nextKey
            val currentList = grouped[selectedLetter].orEmpty()
            val hovered = currentList.firstOrNull { it.appKey == nextKey }
            if (hovered != null) {
                hoverLabelPill.text = hovered.label
                hoverLabelPill.visibility = View.VISIBLE
            } else {
                hoverLabelPill.visibility = View.GONE
            }
            for ((k, box) in iconBoxes) {
                val isHit = k == nextKey
                val scale = when {
                    isHit -> 1.24f
                    nextKey != null -> 0.96f
                    else -> 1f
                }
                // 滑动与悬停期间所有图标始终保持 100% 原始亮度，绝不压暗
                box.animate()
                    .scaleX(scale)
                    .scaleY(scale)
                    .translationY(if (isHit) -dpF(7f) else 0f)
                    .alpha(1f)
                    .setDuration(80L)
                    .start()
            }
        }

        private fun buildTopCapsule(
            text: String,
            bgColor: Int,
            strokeColor: Int,
            textColor: Int,
            onClick: (View) -> Unit,
        ): TextView = TextView(context).apply {
            this.text = text
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dpF(999f)
                setStroke(dp(1f), strokeColor)
            }
            setPadding(dp(11f), dp(7f), dp(11f), dp(7f))
            setOnClickListener(onClick)
        }
    }

    private class GaussianAlphabetRailView(
        context: Context,
        private var letters: List<Char>,
        private val isRightEdge: Boolean,
        initialLetter: Char,
        private val onLetterChanged: (Char, Float) -> Unit,
        private val onScrubPointerInward: (Float, Float) -> Unit,
        private val onScrubReleased: (wasInwardLocked: Boolean) -> Unit,
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private var selectedIdx = letters.indexOf(initialLetter).coerceAtLeast(0)
        private var waveActive = false
        private var fingerLocalY = 0f
        private var inwardLocked = false
        private val lockInwardPx = 44f * density
        private val unlockInwardPx = 30f * density
        private val maxWaveOffsetPx = 22f * density
        private val waveSigmaPx = 46f * density
        private val locOnScreen = IntArray(2)

        fun updateLetters(nextLetters: List<Char>, currentLetter: Char) {
            letters = nextLetters
            selectedIdx = letters.indexOf(currentLetter).coerceAtLeast(0)
            invalidate()
        }

        fun setExternalWaveState(active: Boolean, localY: Float, letter: Char) {
            waveActive = active
            fingerLocalY = localY
            val idx = letters.indexOf(letter)
            if (idx >= 0) selectedIdx = idx
            invalidate()
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val h = height.toFloat().coerceAtLeast(1f)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    waveActive = true
                    inwardLocked = false
                    updateLetterAt(event.y, event.rawY, h)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    getLocationOnScreen(locOnScreen)
                    val inwardPx = if (isRightEdge) {
                        ((locOnScreen[0] + width) - event.rawX).coerceAtLeast(0f)
                    } else {
                        (event.rawX - locOnScreen[0]).coerceAtLeast(0f)
                    }
                    if (!inwardLocked && inwardPx >= lockInwardPx) {
                        inwardLocked = true
                        waveActive = false
                    } else if (inwardLocked && inwardPx <= unlockInwardPx) {
                        inwardLocked = false
                        waveActive = true
                    }
                    if (!inwardLocked) {
                        updateLetterAt(event.y, event.rawY, h)
                    } else {
                        onScrubPointerInward(event.rawX, event.rawY)
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasLocked = inwardLocked
                    waveActive = false
                    inwardLocked = false
                    invalidate()
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        performClick()
                        onScrubReleased(wasLocked)
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun updateLetterAt(localY: Float, rawY: Float, railHeight: Float) {
            if (letters.isEmpty()) return
            fingerLocalY = localY.coerceIn(0f, railHeight)
            val idx = ((fingerLocalY / railHeight) * letters.size).toInt().coerceIn(0, letters.lastIndex)
            if (idx != selectedIdx) {
                selectedIdx = idx
                triggerTickHaptic(this)
            }
            onLetterChanged(letters[idx], rawY)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (letters.isEmpty()) return
            val w = width.toFloat()
            val h = height.toFloat()
            val stepY = h / letters.size.toFloat()
            val baseX = if (isRightEdge) w - 12f * density else 12f * density
            val dir = if (isRightEdge) -1f else 1f

            for (i in letters.indices) {
                val cy = (i + 0.5f) * stepY
                val wave = if (waveActive) {
                    val d = cy - fingerLocalY
                    exp(-((d * d) / (2f * waveSigmaPx * waveSigmaPx)))
                } else {
                    0f
                }
                val isSel = i == selectedIdx
                val x = baseX + dir * maxWaveOffsetPx * wave
                val textSp = (10.5f + 5.5f * wave + if (isSel && !waveActive) 2f else 0f)
                textPaint.textSize = textSp * density
                textPaint.color = when {
                    isSel -> Color.rgb(96, 165, 250)
                    wave > 0.35f -> Color.WHITE
                    else -> Color.argb(235, 248, 250, 252)
                }
                val fm = textPaint.fontMetrics
                val baseline = cy - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText(letters[i].toString(), x, baseline, textPaint)
            }
        }
    }

    companion object {
        @Volatile
        private var cachedAllApps: List<QuickDrawerAppItem>? = null
        @Volatile
        private var cachedAtMs: Long = 0L
        @Volatile
        private var cachedWithShell: Boolean = false
        @Volatile
        private var cacheDirty: Boolean = true
        private const val CACHE_TTL_MS = 8_000L

        private fun triggerTickHaptic(view: View) {
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                HapticFeedbackConstants.TEXT_HANDLE_MOVE
            } else {
                HapticFeedbackConstants.KEYBOARD_TAP
            }
            view.performHapticFeedback(code)
        }

        fun invalidateCache() {
            cacheDirty = true
        }

        fun needsRefresh(hasShellNow: Boolean): Boolean {
            val hit = cachedAllApps ?: return true
            if (hit.isEmpty() || cacheDirty) return true
            if (hasShellNow && !cachedWithShell) return true
            return SystemClock.uptimeMillis() - cachedAtMs >= CACHE_TTL_MS
        }

        fun peekCachedAllAlphabetApps(): List<QuickDrawerAppItem>? = cachedAllApps

        fun loadAllAlphabetApps(
            context: Context,
            shellExec: ((String) -> String?)? = null,
            forceRefresh: Boolean = false,
        ): List<QuickDrawerAppItem> {
            val now = SystemClock.uptimeMillis()
            val hit = cachedAllApps
            val shellUpgradeNeeded = shellExec != null && !cachedWithShell
            if (!forceRefresh && !cacheDirty && !shellUpgradeNeeded && hit != null && now - cachedAtMs < CACHE_TTL_MS) {
                return hit
            }
            val pm = context.packageManager
            val selfPkg = context.packageName
            val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(query, 0)
                }
            }.getOrDefault(emptyList())

            val pinnedRank = ShellSettings.oneStepPinnedApps(context)
                .withIndex()
                .associate { it.value to it.index }

            val collected = LinkedHashMap<String, QuickDrawerAppItem>()
            val primaryByPackage = HashMap<String, QuickDrawerAppItem>()

            // 阶段 A：主用户（userId = 0）全部启动器应用
            resolved
                .asSequence()
                .filter { it.activityInfo?.packageName != null && it.activityInfo.packageName != selfPkg }
                .distinctBy { "${it.activityInfo.packageName}/${it.activityInfo.name}" }
                .forEach { info ->
                    val pkg = info.activityInfo.packageName
                    val act = info.activityInfo.name
                    val label = runCatching { info.loadLabel(pm).toString().trim() }
                        .getOrDefault(pkg)
                        .ifEmpty { pkg }
                    val (idxChar, _, _) = computePinyinIndex(label)
                    val icon = runCatching { info.loadIcon(pm) }.getOrNull()
                    val item = QuickDrawerAppItem(
                        packageName = pkg,
                        activityName = act,
                        label = label,
                        icon = icon,
                        indexChar = idxChar,
                        userId = 0,
                    )
                    collected[item.uniqueUiKey] = item
                    primaryByPackage.putIfAbsent(pkg, item)
                }

            // 阶段 B：标准多用户 Profile（Work Profile / 公开分身用户）
            val probedProfileUserIds = mutableSetOf<Int>()
            val um = context.getSystemService(UserManager::class.java)
            val la = context.getSystemService(LauncherApps::class.java)
            val secondaryProfiles = um?.userProfiles?.filter { extractUserIdFromHandle(it) != 0 }.orEmpty()
            val secondaryProfileIds = secondaryProfiles.map { extractUserIdFromHandle(it) }.distinct()
            if (la != null && secondaryProfiles.isNotEmpty()) {
                val multiple = secondaryProfileIds.size > 1
                for (profile in secondaryProfiles) {
                    val uid = extractUserIdFromHandle(profile)
                    if (uid == 0) continue
                    probedProfileUserIds.add(uid)
                    val activities = runCatching { la.getActivityList(null, profile) }.getOrDefault(emptyList())
                    for (lai in activities) {
                        val pkg = lai.applicationInfo.packageName ?: continue
                        if (pkg == selfPkg) continue
                        val act = lai.componentName.className
                        val rawLabel = lai.label?.toString()?.trim().orEmpty().ifEmpty {
                            primaryByPackage[pkg]?.label ?: pkg
                        }
                        val cloneLabel = formatCloneAppLabel(rawLabel, uid, multipleCloneUsers = multiple)
                        val (idxChar, _, _) = computePinyinIndex(cloneLabel)
                        val icon = runCatching { lai.getBadgedIcon(0) }.getOrNull()
                            ?: createBadgedCloneDrawable(context, primaryByPackage[pkg]?.icon)
                        val item = QuickDrawerAppItem(
                            packageName = pkg,
                            activityName = act,
                            label = cloneLabel,
                            icon = icon,
                            indexChar = idxChar,
                            userId = uid,
                        )
                        collected.putIfAbsent(item.uniqueUiKey, item)
                    }
                }
            }

            // 阶段 C：通过 Shell 探测系统隐藏双开用户（如 ColorOS / 小米 userId=999）
            if (shellExec != null) {
                val usersOut = runCatching { shellExec("pm list users") }.getOrNull().orEmpty().ifBlank {
                    runCatching { shellExec("cmd user list") }.getOrNull().orEmpty()
                }
                val hiddenUserIds = parseSecondaryUserIds(usersOut).filter { it !in probedProfileUserIds }
                val multiple = (probedProfileUserIds.size + hiddenUserIds.size) > 1
                for (uid in hiddenUserIds) {
                    val pkgsOut = runCatching { shellExec("pm list packages -3 --user $uid") }.getOrNull().orEmpty()
                    val pkgs = parseThirdPartyPackages(pkgsOut).filter { it != selfPkg }
                    for (pkg in pkgs) {
                        val primary = primaryByPackage[pkg]
                        val act = primary?.activityName ?: run {
                            val qPkg = ShellCommandSecurity.shellSingleQuote(pkg)
                            val launcherOut = runCatching {
                                shellExec("cmd package resolve-activity --user $uid --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $qPkg")
                            }.getOrNull().orEmpty()
                            parseResolvedActivity(launcherOut, pkg) ?: run {
                                val fallbackOut = runCatching {
                                    shellExec("cmd package resolve-activity --user $uid --brief $qPkg")
                                }.getOrNull().orEmpty()
                                parseResolvedActivity(fallbackOut, pkg)
                            }
                        } ?: continue
                        val baseLabel = primary?.label ?: runCatching {
                            val ai = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
                            } else {
                                @Suppress("DEPRECATION")
                                pm.getApplicationInfo(pkg, 0)
                            }
                            pm.getApplicationLabel(ai).toString().trim()
                        }.getOrNull().orEmpty().ifEmpty { pkg }
                        val cloneLabel = formatCloneAppLabel(baseLabel, uid, multipleCloneUsers = multiple)
                        val (idxChar, _, _) = computePinyinIndex(cloneLabel)
                        val baseIcon = primary?.icon ?: runCatching {
                            pm.getActivityIcon(ComponentName(pkg, act))
                        }.getOrNull()
                        val cloneIcon = createBadgedCloneDrawable(context, baseIcon)
                        val item = QuickDrawerAppItem(
                            packageName = pkg,
                            activityName = act,
                            label = cloneLabel,
                            icon = cloneIcon,
                            indexChar = idxChar,
                            userId = uid,
                        )
                        collected.putIfAbsent(item.uniqueUiKey, item)
                    }
                }
            }

            val items = collected.values
                .sortedWith(
                    compareBy<QuickDrawerAppItem> { it.indexChar == '#' }
                        .thenBy { it.indexChar }
                        .thenBy { pinnedRank[it.appKey] ?: pinnedRank[it.packageName] ?: Int.MAX_VALUE }
                        .thenBy { it.label }
                        .thenBy { it.userId },
                )
                .toList()

            cachedAllApps = items
            cachedAtMs = now
            cachedWithShell = shellExec != null
            cacheDirty = false
            return items
        }

        fun warmUpAsync(
            context: Context,
            executor: java.util.concurrent.Executor,
            shellProvider: (() -> ((String) -> String?)?)? = null,
            forceRefresh: Boolean = false,
        ) {
            val appCtx = context.applicationContext
            runCatching {
                executor.execute {
                    val shellExec = runCatching { shellProvider?.invoke() }.getOrNull()
                    loadAllAlphabetApps(appCtx, shellExec = shellExec, forceRefresh = forceRefresh)
                }
            }
        }
    }
}
