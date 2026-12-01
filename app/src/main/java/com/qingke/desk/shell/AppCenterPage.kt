package com.qingke.desk.shell

import android.app.ActivityOptions
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.core.data.SidebarSide
import com.qingke.desk.core.ui.DeskDimens
import com.qingke.desk.core.ui.DeskLiquidGlassBox
import com.qingke.desk.core.ui.DeskMotion
import com.qingke.desk.hosting.HostTarget
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.SlotViewportSpec
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.ui.MiStepSlotView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

internal const val HOME_APPS_CARD_TAG = "home-apps-card"

private const val FIXED_TOP_SLOT_COUNT = 4
private const val MAX_CLIPBOARD_ITEMS = 24
private const val KEYCODE_BACK = 4

private val slotIdGenerator = AtomicInteger(1)

data class InstalledLauncherApp(
    val packageName: String,
    val activityName: String,
    val label: String,
    val icon: Bitmap?,
    val categoryScore: Int,
    val iconBitmap: ImageBitmap? = icon?.asImageBitmap(),
) {
    fun toHostTarget(): HostTarget = HostTarget(
        packageName = packageName,
        activityName = activityName,
        label = label,
    )

    fun serialize(): String = "$packageName|$activityName|$label"
}

private data class WorkspaceSlotItem(
    val slotId: String,
    val app: InstalledLauncherApp,
)

/**
 * 首页第三屏：**Mi Step 一步 · 前台多任务工作区**（推倒重做版）。
 *
 * 对标 [JIUSIS/MiStep](https://github.com/JIUSIS/MiStep) 平板横屏工作区架构，基于本项目的
 * 多路并发虚拟屏引擎（[VdHostController] + [MiStepSlotView]）与 CarPlay 极简圆角图标抽屉打造：
 *
 * 1. **顶部 Mi Step 工具栏（34dp）**：
 *    - 左侧：展开/收起快捷应用与控制抽屉（⊞）、前后切换快捷应用（< / >）、手电筒开关、Shizuku 截屏；
 *    - 中央：`Mi Step` 标识（点按随时在主区域呼出 CarPlay 应用启动器）；
 *    - 右侧：主副左右翻转（⇄）、24 条内存剪贴板历史、工作区设置（无限小窗 / 主副交换逻辑 / 固定应用）、外发自由窗/全屏。
 * 2. **顶部真实副任务横栏（4 格固定 / 开启「无限小窗」后横向无限收纳）**：
 *    - 空格显示「＋」，点击即可将当前主区域正在运行的应用收纳进该副窗格；
 *    - 已有副窗实时显示真实应用画面：单击与主区域 **0ms 无缝互换**（不重启应用），**向上滑出**将其退回后台并释放虚拟屏。
 * 3. **下方主副双视窗（主区域 ~70% + 独立竖屏副窗 ~30%，支持左右互换）**：
 *    - **主区域**：未打开应用（或点击收纳后）展示参考图二样式的 **CarPlay 5 列圆角矩形纯净应用网格**；
 *      点击已在副窗运行的应用自动换回主区域，点击新应用直接在主区域启动并支持完整单指点击与滑动。
 *    - **独立竖屏副窗**：专为微信、抖音、小红书、设置等竖屏应用定制的 9:16 独立可交互虚拟屏，支持窗内直接滑动点击与一键主副互换。
 */
@Composable
fun AppCenterPage(
    shizukuStatus: ShizukuStatus,
    vdController: VdHostController,
    sidebarSide: SidebarSide = SidebarSide.LEFT,
    onOpenShizukuGuide: () -> Unit,
    onOpenSplitCockpit: () -> Unit,
    onOpenControlCenter: () -> Unit,
    onMessage: ((String) -> Unit)?,
    driftX: Dp = 0.dp,
    driftY: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    // ---- 应用列表与固定排序 ----
    var rawApps by remember { mutableStateOf<List<InstalledLauncherApp>>(emptyList()) }
    var pinnedPackages by remember { mutableStateOf(ShellSettings.miStepPinnedApps(context)) }
    var searchQuery by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        rawApps = loadInstalledApps(context)
    }

    val orderedApps = remember(rawApps, pinnedPackages) {
        if (pinnedPackages.isEmpty()) {
            rawApps
        } else {
            val pinRank = pinnedPackages.withIndex().associate { it.value to it.index }
            rawApps.sortedWith(
                compareBy<InstalledLauncherApp> { pinRank[it.packageName] ?: Int.MAX_VALUE }
                    .thenByDescending { it.categoryScore }
                    .thenBy { it.label },
            )
        }
    }

    val filteredApps = remember(orderedApps, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) orderedApps
        else orderedApps.filter {
            it.label.contains(q, ignoreCase = true) ||
                it.packageName.contains(q, ignoreCase = true)
        }
    }

    // ---- MiStep 工作区持久选项 ----
    var mainOnRight by remember { mutableStateOf(ShellSettings.miStepMainOnRight(context)) }
    var infiniteWindows by remember { mutableStateOf(ShellSettings.miStepInfiniteWindows(context)) }
    var swapInPlace by remember { mutableStateOf(ShellSettings.miStepSwapInPlace(context)) }

    // ---- 核心多任务槽位状态 ----
    var mainSlot by remember { mutableStateOf<WorkspaceSlotItem?>(null) }
    var showingLauncherInMain by remember { mutableStateOf(true) }
    // 固定模式下保持 4 个可空槽位，无限小窗模式下可追加更多非空槽位
    val topSubSlots = remember {
        mutableStateListOf<WorkspaceSlotItem?>(null, null, null, null)
    }
    var sidePortraitSlot by remember { mutableStateOf<WorkspaceSlotItem?>(null) }
    var restoredSavedSlots by remember { mutableStateOf(false) }

    // ---- 顶层浮层开关 ----
    var toolsDrawerExpanded by remember { mutableStateOf(false) }
    var showClipboardPanel by remember { mutableStateOf(false) }
    var showWorkspaceSettings by remember { mutableStateOf(false) }
    var showPinPickerDialog by remember { mutableStateOf(false) }
    var portraitSplitOpen by remember { mutableStateOf(false) }
    var quickInputTarget by remember { mutableStateOf<WorkspaceSlotItem?>(null) }
    var quickInputText by remember { mutableStateOf("") }
    var quickRailCursor by remember { mutableIntStateOf(-1) }
    var isPortraitMode by remember { mutableStateOf(false) }

    // ---- 手电筒状态 ----
    var torchEnabled by remember { mutableStateOf(false) }

    // ---- 内存剪贴板历史（最多 24 条，不落盘，跳过敏感条目） ----
    val appContext = context.applicationContext
    val clipboardItems = remember { mutableStateListOf<String>() }
    DisposableEffect(appContext) {
        val cm = appContext.getSystemService(ClipboardManager::class.java)
        fun capturePrimaryClip() {
            if (cm?.hasPrimaryClip() != true) return
            val clip: ClipData = runCatching { cm.primaryClip }.getOrNull() ?: return
            val desc = clip.description
            if (desc != null) {
                val sensitiveKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ClipDescription.EXTRA_IS_SENSITIVE
                } else {
                    "android.content.extra.IS_SENSITIVE"
                }
                if (desc.extras?.getBoolean(sensitiveKey, false) == true) return
            }
            if (clip.itemCount <= 0) return
            val text = clip.getItemAt(0)?.coerceToText(appContext)?.toString()?.trim().orEmpty()
            if (text.isBlank()) return
            clipboardItems.remove(text)
            clipboardItems.add(0, text)
            while (clipboardItems.size > MAX_CLIPBOARD_ITEMS) {
                clipboardItems.removeAt(clipboardItems.lastIndex)
            }
        }
        capturePrimaryClip()
        val listener = ClipboardManager.OnPrimaryClipChangedListener { capturePrimaryClip() }
        runCatching { cm?.addPrimaryClipChangedListener(listener) }
        onDispose {
            runCatching { cm?.removePrimaryClipChangedListener(listener) }
        }
    }

    // 同步保存当前已收纳副窗与竖屏窗列表（MiStep 1.0.4：退出再进入保留已收纳副窗）
    fun persistWorkspaceSlots() {
        val serializedTop = topSubSlots.map { it?.app?.serialize().orEmpty() }
        ShellSettings.setMiStepSavedSubSlots(context, serializedTop)
        ShellSettings.setMiStepSavedSideSlot(context, sidePortraitSlot?.app?.serialize())
    }

    var viewportSpecsReady by remember { mutableStateOf(false) }

    // 首次加载完已安装应用、完成视窗比例同步且 Shizuku 就绪时，自动恢复上次收纳的副窗槽位
    LaunchedEffect(rawApps, shizukuStatus, viewportSpecsReady) {
        if (!viewportSpecsReady || restoredSavedSlots || rawApps.isEmpty() || shizukuStatus != ShizukuStatus.READY) {
            return@LaunchedEffect
        }
        restoredSavedSlots = true

        val byPkg = rawApps.associateBy { it.packageName }
        val savedSubs = ShellSettings.miStepSavedSubSlots(context)
        if (savedSubs.isNotEmpty()) {
            savedSubs.forEachIndexed { idx, raw ->
                val pkg = raw.substringBefore('|')
                val matched = byPkg[pkg]
                if (matched != null) {
                    val slotId = "mistep-slot-${slotIdGenerator.getAndIncrement()}"
                    val item = WorkspaceSlotItem(slotId, matched)
                    vdController.openOrUpdateSlot(slotId, matched.toHostTarget(), SlotAspect.LANDSCAPE)
                    if (idx < topSubSlots.size) {
                        topSubSlots[idx] = item
                    } else if (infiniteWindows) {
                        topSubSlots.add(item)
                    }
                }
            }
        }
        val savedSide = ShellSettings.miStepSavedSideSlot(context)
        if (!savedSide.isNullOrBlank()) {
            val pkg = savedSide.substringBefore('|')
            val matched = byPkg[pkg]
            if (matched != null) {
                val slotId = "mistep-slot-${slotIdGenerator.getAndIncrement()}"
                vdController.openOrUpdateSlot(slotId, matched.toHostTarget(), SlotAspect.PORTRAIT)
                sidePortraitSlot = WorkspaceSlotItem(slotId, matched)
            }
        }
    }

    // ---- 核心槽位调度逻辑（严格遵循 MiStep 交互规则） ----

    fun ensureFourBaseSlots() {
        while (topSubSlots.size < FIXED_TOP_SLOT_COUNT) {
            topSubSlots.add(null)
        }
        if (!infiniteWindows && topSubSlots.size > FIXED_TOP_SLOT_COUNT) {
            // 关闭无限小窗时，仅清理尾部空槽，已占用的真实任务保留不丢失
            for (i in topSubSlots.lastIndex downTo FIXED_TOP_SLOT_COUNT) {
                if (topSubSlots[i] == null) {
                    topSubSlots.removeAt(i)
                }
            }
        }
    }

    /** 将主区域当前应用收纳到指定顶部副任务格（空格「＋」）。 */
    fun stashMainToTopSlot(targetIndex: Int?) {
        val currentMain = mainSlot
        if (currentMain == null || showingLauncherInMain) {
            showingLauncherInMain = true
            onMessage?.invoke("请先在主区域点击打开一个应用，再点「＋」收纳进副窗")
            return
        }
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        vdController.setSlotAspect(currentMain.slotId, mainAspect)
        val idx = targetIndex ?: topSubSlots.indexOfFirst { it == null }
        if (idx in topSubSlots.indices && topSubSlots[idx] == null) {
            topSubSlots[idx] = currentMain
        } else if (infiniteWindows) {
            topSubSlots.add(currentMain)
        } else {
            onMessage?.invoke("副窗格已满，可在右上角设置中开启「无限小窗」")
            return
        }
        mainSlot = null
        showingLauncherInMain = true
        persistWorkspaceSlots()
    }

    /** 点按已有顶部副任务：与主区域无缝互换。 */
    fun swapTopSlotWithMain(index: Int) {
        if (index !in topSubSlots.indices) return
        val picked = topSubSlots[index] ?: return
        val previousMain = mainSlot
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE

        vdController.setSlotAspect(picked.slotId, mainAspect)
        vdController.touchSlot(picked.slotId)

        if (previousMain != null) {
            vdController.setSlotAspect(previousMain.slotId, mainAspect)
            topSubSlots[index] = previousMain
        } else {
            topSubSlots[index] = null
        }
        mainSlot = picked
        showingLauncherInMain = false

        if (swapInPlace) {
            mainOnRight = ShellSettings.setMiStepMainOnRight(context, !mainOnRight)
        }
        persistWorkspaceSlots()
    }

    /** 向上滑出顶部副任务：退回后台并释放该虚拟屏。 */
    fun dismissTopSlot(index: Int) {
        if (index !in topSubSlots.indices) return
        val removed = topSubSlots[index] ?: return
        vdController.closeSlot(removed.slotId)
        if (infiniteWindows && topSubSlots.size > FIXED_TOP_SLOT_COUNT) {
            topSubSlots.removeAt(index)
            ensureFourBaseSlots()
        } else {
            topSubSlots[index] = null
        }
        persistWorkspaceSlots()
        onMessage?.invoke("已将 ${removed.app.label} 移出副窗")
    }

    /** 副窗与主区域互换。 */
    fun swapSidePortraitWithMain() {
        val side = sidePortraitSlot ?: return
        val prevMain = mainSlot
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitMode) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT

        vdController.setSlotAspect(side.slotId, mainAspect)
        if (prevMain != null) {
            vdController.setSlotAspect(prevMain.slotId, sideAspect)
            sidePortraitSlot = prevMain
        } else {
            sidePortraitSlot = null
        }
        mainSlot = side
        showingLauncherInMain = false
        if (swapInPlace) {
            mainOnRight = ShellSettings.setMiStepMainOnRight(context, !mainOnRight)
        }
        persistWorkspaceSlots()
    }

    /** 在独立竖屏副窗中打开指定应用。 */
    fun launchInSidePortrait(app: InstalledLauncherApp) {
        if (shizukuStatus != ShizukuStatus.READY) {
            onMessage?.invoke("竖屏内嵌副窗需要 Shizuku 授权，正在打开授权引导")
            onOpenShizukuGuide()
            return
        }
        // 若已在顶部副窗中，直接迁入竖屏副窗
        val existingTopIdx = topSubSlots.indexOfFirst { it?.app?.packageName == app.packageName }
        if (existingTopIdx >= 0) {
            val moved = topSubSlots[existingTopIdx]!!
            topSubSlots[existingTopIdx] = sidePortraitSlot?.also {
                vdController.setSlotAspect(it.slotId, SlotAspect.LANDSCAPE)
            }
            vdController.setSlotAspect(moved.slotId, SlotAspect.PORTRAIT)
            sidePortraitSlot = moved
            persistWorkspaceSlots()
            return
        }

        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitMode) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT

        val existingSide = sidePortraitSlot
        if (existingSide != null) {
            vdController.openOrUpdateSlot(existingSide.slotId, app.toHostTarget(), sideAspect)
            sidePortraitSlot = existingSide.copy(app = app)
        } else {
            val newId = "mistep-slot-${slotIdGenerator.getAndIncrement()}"
            vdController.openOrUpdateSlot(newId, app.toHostTarget(), sideAspect)
            sidePortraitSlot = WorkspaceSlotItem(newId, app)
        }
        if (isPortraitMode) {
            portraitSplitOpen = true
        }
        persistWorkspaceSlots()
    }

    /**
     * 在主区域打开应用（遵循 MiStep 规则 02）：
     * - 若该应用已在顶部副窗或竖屏副窗中运行，直接把已有真实任务交换回主区域；
     * - 若当前主区域已有另一个未收纳的应用，自动把旧主应用推入首个空副窗格（不丢任务）；
     * - 若 Shizuku 未授权，平滑降级为系统原生 Freeform 小窗或引导授权。
     */
    fun openAppInMain(app: InstalledLauncherApp) {
        toolsDrawerExpanded = false

        if (mainSlot?.app?.packageName == app.packageName) {
            showingLauncherInMain = false
            return
        }

        val topIdx = topSubSlots.indexOfFirst { it?.app?.packageName == app.packageName }
        if (topIdx >= 0) {
            swapTopSlotWithMain(topIdx)
            return
        }

        if (sidePortraitSlot?.app?.packageName == app.packageName) {
            swapSidePortraitWithMain()
            return
        }

        if (shizukuStatus != ShizukuStatus.READY) {
            val ok = launchNativeFreeform(context, app.toHostTarget())
            if (!ok) {
                onMessage?.invoke("Shizuku 未授权，无法启用多窗内嵌，请先授权 Shizuku")
                onOpenShizukuGuide()
            } else {
                onMessage?.invoke("Shizuku 未就绪，已通过系统小窗拉起 ${app.label}")
            }
            return
        }

        val targetMainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        // 若主区域已有正在运行的其它应用，优先自动收进空副窗格（锤子一步体验）
        val prevMain = mainSlot
        if (prevMain != null) {
            val emptyIdx = topSubSlots.indexOfFirst { it == null }
            if (emptyIdx >= 0) {
                vdController.setSlotAspect(prevMain.slotId, targetMainAspect)
                topSubSlots[emptyIdx] = prevMain
            } else if (infiniteWindows) {
                vdController.setSlotAspect(prevMain.slotId, targetMainAspect)
                topSubSlots.add(prevMain)
            } else {
                // 无空位且未开启无限小窗时，直接复用原主槽位切换目标应用
                vdController.openOrUpdateSlot(prevMain.slotId, app.toHostTarget(), targetMainAspect)
                mainSlot = prevMain.copy(app = app)
                showingLauncherInMain = false
                return
            }
        }

        val newSlotId = "mistep-slot-${slotIdGenerator.getAndIncrement()}"
        vdController.openOrUpdateSlot(newSlotId, app.toHostTarget(), targetMainAspect)
        mainSlot = WorkspaceSlotItem(newSlotId, app)
        showingLauncherInMain = false
        persistWorkspaceSlots()
    }

    fun stepQuickApp(delta: Int) {
        if (orderedApps.isEmpty()) return
        val next = if (quickRailCursor < 0) {
            if (delta >= 0) 0 else orderedApps.lastIndex
        } else {
            (quickRailCursor + delta).mod(orderedApps.size)
        }
        quickRailCursor = next
        openAppInMain(orderedApps[next])
    }

    /** 将主区域当前应用迁入副窗（横屏为右侧竖屏窗，竖屏为上下分屏副窗；若副窗已有应用则互换回主区）。 */
    fun moveMainToPortraitSlot() {
        val currentMain = mainSlot ?: run {
            if (isPortraitMode) {
                portraitSplitOpen = !portraitSplitOpen
            }
            return
        }
        val prevSide = sidePortraitSlot
        val sideAspect = if (isPortraitMode) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
        val mainAspect = if (isPortraitMode) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        vdController.setSlotAspect(currentMain.slotId, sideAspect)
        sidePortraitSlot = currentMain
        if (isPortraitMode) {
            portraitSplitOpen = true
        }
        if (prevSide != null) {
            vdController.setSlotAspect(prevSide.slotId, mainAspect)
            mainSlot = prevSide
            showingLauncherInMain = false
        } else {
            mainSlot = null
            showingLauncherInMain = true
        }
        persistWorkspaceSlots()
    }

    val activeWindowCount = (if (mainSlot != null) 1 else 0) +
        topSubSlots.count { it != null } +
        (if (sidePortraitSlot != null) 1 else 0)

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val cutout = WindowInsets.displayCutout
    val cutoutLeft = with(density) { cutout.getLeft(density, layoutDirection).toDp() }
    val cutoutRight = with(density) { cutout.getRight(density, layoutDirection).toDp() }
    val cutoutTop = with(density) { cutout.getTop(density).toDp() }
    val cutoutBottom = with(density) { cutout.getBottom(density).toDp() }
    val headerStartPad = (cutoutLeft + 10.dp).coerceAtLeast(10.dp)
    val headerEndPad = (cutoutRight + 10.dp).coerceAtLeast(10.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF070C16).copy(alpha = 0.44f))
            .testTag(HOME_APPS_CARD_TAG),
    ) {
        val totalWidth = maxWidth
        val totalHeight = maxHeight
        val isPortraitLayout = totalHeight > totalWidth
        LaunchedEffect(isPortraitLayout) {
            isPortraitMode = isPortraitLayout
        }

        // 屏幕横竖屏旋转时，自动热切换已开槽位的虚拟屏逻辑朝向，无需重启托管中的应用
        LaunchedEffect(isPortraitLayout, mainSlot?.slotId, sidePortraitSlot?.slotId) {
            val mainAspect = if (isPortraitLayout) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
            val sideAspect = if (isPortraitLayout) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT
            mainSlot?.let { vdController.setSlotAspect(it.slotId, mainAspect) }
            topSubSlots.forEach { slot -> slot?.let { vdController.setSlotAspect(it.slotId, mainAspect) } }
            sidePortraitSlot?.let { vdController.setSlotAspect(it.slotId, sideAspect) }
        }

        val topSafePad = if (isPortraitLayout) cutoutTop else 0.dp
        val bottomSafePad = if (isPortraitLayout) cutoutBottom else 0.dp
        val headerHeight = if (isPortraitLayout) 38.dp else 34.dp
        val gap = 1.dp
        val effectiveHeight = (totalHeight - topSafePad - bottomSafePad).coerceAtLeast(240.dp)
        val bodyHeight = (effectiveHeight - headerHeight - gap).coerceAtLeast(150.dp)

        // 横屏平板 vs 竖屏手机两套精细比例计算
        val showPortraitSplit = isPortraitLayout && (portraitSplitOpen || sidePortraitSlot != null)
        val topRowHeight = if (isPortraitLayout) {
            (bodyHeight * 0.145f).coerceIn(84.dp, 128.dp)
        } else {
            (effectiveHeight * 0.22f).coerceIn(68.dp, 140.dp)
        }
        val sideViewportHeight = if (isPortraitLayout) {
            ((bodyHeight - topRowHeight - gap * 2) * 0.43f - 26.dp).coerceAtLeast(120.dp)
        } else {
            (bodyHeight - 26.dp).coerceAtLeast(124.dp)
        }
        val sidePaneWidth = (sideViewportHeight * (9f / 15.5f))
            .coerceIn(totalWidth * 0.24f, totalWidth * 0.29f)
        val mainColumnWidth = if (isPortraitLayout) {
            totalWidth
        } else {
            (totalWidth - sidePaneWidth - gap).coerceAtLeast(220.dp)
        }
        val mainStageHeight = if (isPortraitLayout) {
            val remaining = (bodyHeight - topRowHeight - gap).coerceAtLeast(160.dp)
            if (showPortraitSplit) (remaining * 0.56f).coerceAtLeast(140.dp) else remaining
        } else {
            (bodyHeight - topRowHeight - gap).coerceAtLeast(110.dp)
        }

        // 动态同步横/竖两套逻辑分辨率：
        // - 横屏平板：LANDSCAPE = 主区横屏，PORTRAIT = 侧边 9:16 竖屏窗
        // - 竖屏手机：PORTRAIT = 主区竖屏（零黑边满铺手机屏），LANDSCAPE = 上下双窗时的副窗比例
        val landscapeSpec = remember(isPortraitLayout, mainColumnWidth, mainStageHeight, totalWidth, sideViewportHeight) {
            if (isPortraitLayout) {
                val splitRatio = (totalWidth / sideViewportHeight).coerceIn(0.95f, 2.2f)
                val w = (((1080f * splitRatio).roundToInt() + 1) / 2 * 2).coerceIn(1080, 2380)
                SlotViewportSpec(logicalWidth = w, logicalHeight = 1080, densityDpi = 320)
            } else {
                val mainRatio = (mainColumnWidth / mainStageHeight).coerceIn(1.35f, 2.35f)
                val w = (((1080f * mainRatio).roundToInt() + 1) / 2 * 2).coerceIn(1460, 2540)
                SlotViewportSpec(logicalWidth = w, logicalHeight = 1080, densityDpi = 280)
            }
        }
        val portraitSpec = remember(isPortraitLayout, mainColumnWidth, mainStageHeight, sidePaneWidth, sideViewportHeight) {
            if (isPortraitLayout) {
                val phoneRatio = (mainColumnWidth / mainStageHeight).coerceIn(0.42f, 0.92f)
                val h = (((1080f / phoneRatio).roundToInt() + 1) / 2 * 2).coerceIn(1180, 2560)
                SlotViewportSpec(logicalWidth = 1080, logicalHeight = h, densityDpi = 420)
            } else {
                val sideRatio = (sidePaneWidth / sideViewportHeight).coerceIn(0.46f, 0.78f)
                val h = (((1080f / sideRatio).roundToInt() + 1) / 2 * 2).coerceIn(1440, 2340)
                SlotViewportSpec(logicalWidth = 1080, logicalHeight = h, densityDpi = 420)
            }
        }
        LaunchedEffect(landscapeSpec, portraitSpec) {
            vdController.updateViewportSpec(SlotAspect.LANDSCAPE, landscapeSpec)
            vdController.updateViewportSpec(SlotAspect.PORTRAIT, portraitSpec)
            viewportSpecsReady = true
        }

        val mainAspect = if (isPortraitLayout) SlotAspect.PORTRAIT else SlotAspect.LANDSCAPE
        val sideAspect = if (isPortraitLayout) SlotAspect.LANDSCAPE else SlotAspect.PORTRAIT

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topSafePad, bottom = bottomSafePad),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            // ================================================================ 1. 顶部无边框全宽工具栏
            MiStepHeaderBar(
                height = headerHeight,
                startPadding = headerStartPad,
                endPadding = headerEndPad,
                activeWindowCount = activeWindowCount,
                toolsExpanded = toolsDrawerExpanded,
                mainOnRight = mainOnRight,
                torchEnabled = torchEnabled,
                clipboardCount = clipboardItems.size,
                shizukuReady = shizukuStatus == ShizukuStatus.READY,
                onToggleTools = {
                    toolsDrawerExpanded = !toolsDrawerExpanded
                    showClipboardPanel = false
                    showWorkspaceSettings = false
                },
                onPrevApp = { stepQuickApp(-1) },
                onNextApp = { stepQuickApp(1) },
                onToggleTorch = {
                    val toggled = toggleSystemTorch(context, !torchEnabled)
                    if (toggled != null) {
                        torchEnabled = toggled
                    } else {
                        onMessage?.invoke("当前设备不支持闪光灯手电筒")
                    }
                },
                onScreenshot = {
                    if (shizukuStatus == ShizukuStatus.READY) {
                        val path = "/sdcard/Pictures/Screenshots/OneStep_${System.currentTimeMillis()}.png"
                        vdController.execShellAction("/system/bin/mkdir -p /sdcard/Pictures/Screenshots && /system/bin/screencap -p $path") { res ->
                            onMessage?.invoke(if (res.isSuccess) "已保存截图至 Pictures/Screenshots" else "截图失败")
                        }
                    } else {
                        onMessage?.invoke("截图功能需要 Shizuku 授权")
                    }
                },
                onClickTitle = {
                    showingLauncherInMain = if (mainSlot != null) !showingLauncherInMain else true
                },
                onFlipSide = {
                    if (isPortraitLayout && !showPortraitSplit) {
                        portraitSplitOpen = true
                    } else {
                        mainOnRight = ShellSettings.setMiStepMainOnRight(context, !mainOnRight)
                    }
                },
                onToggleClipboard = {
                    showClipboardPanel = !showClipboardPanel
                    toolsDrawerExpanded = false
                    showWorkspaceSettings = false
                },
                onOpenSettings = {
                    showWorkspaceSettings = !showWorkspaceSettings
                    toolsDrawerExpanded = false
                    showClipboardPanel = false
                },
                onPopOutMain = {
                    val current = mainSlot
                    if (current != null) {
                        val target = current.app.toHostTarget()
                        if (shizukuStatus == ShizukuStatus.READY) {
                            vdController.launchFreeformViaShell(target) { ok ->
                                if (!ok) launchFullscreenDirect(context, target, onMessage)
                            }
                        } else {
                            if (!launchNativeFreeform(context, target)) {
                                launchFullscreenDirect(context, target, onMessage)
                            }
                        }
                    } else if (isPortraitLayout) {
                        portraitSplitOpen = !portraitSplitOpen
                    } else {
                        onOpenSplitCockpit()
                    }
                },
            )

            // ================================================================ 2. 自适应主副工作区（横屏左右双栏 / 竖屏上下单双窗）
            @Composable
            fun RenderMainStage(stageModifier: Modifier) {
                MiStepMainStage(
                    modifier = stageModifier,
                    mainSlot = mainSlot,
                    slotAspect = mainAspect,
                    isPortraitLayout = isPortraitLayout,
                    showingLauncher = showingLauncherInMain || mainSlot == null,
                    apps = filteredApps,
                    pinnedPackages = pinnedPackages,
                    activePackages = buildSet {
                        mainSlot?.app?.packageName?.let(::add)
                        topSubSlots.forEach { it?.app?.packageName?.let(::add) }
                        sidePortraitSlot?.app?.packageName?.let(::add)
                    },
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    shizukuStatus = shizukuStatus,
                    vdController = vdController,
                    onOpenShizukuGuide = onOpenShizukuGuide,
                    onAppClick = { openAppInMain(it) },
                    onAppLongClick = { showPinPickerDialog = true },
                    onResumeMainApp = { showingLauncherInMain = false },
                    onShowLauncher = { showingLauncherInMain = true },
                    onStashMain = { stashMainToTopSlot(null) },
                    onMoveMainToPortrait = { moveMainToPortraitSlot() },
                    onOpenQuickInput = {
                        quickInputTarget = mainSlot
                        toolsDrawerExpanded = false
                        showClipboardPanel = false
                        showWorkspaceSettings = false
                    },
                    onCloseMain = {
                        mainSlot?.let {
                            if (quickInputTarget?.slotId == it.slotId) quickInputTarget = null
                            vdController.closeSlot(it.slotId)
                        }
                        mainSlot = null
                        showingLauncherInMain = true
                    },
                )
            }

            @Composable
            fun SideSecondaryPane(paneModifier: Modifier) {
                MiStepPortraitSidePane(
                    modifier = paneModifier,
                    slot = sidePortraitSlot,
                    slotAspect = sideAspect,
                    paneTitle = if (isPortraitLayout) "竖屏双窗副区" else "独立竖屏小窗",
                    suggestedApps = orderedApps.take(8),
                    mainHasApp = mainSlot != null,
                    vdController = vdController,
                    onOpenShizukuGuide = onOpenShizukuGuide,
                    onPickApp = { launchInSidePortrait(it) },
                    onMoveMainToPortrait = { moveMainToPortraitSlot() },
                    onSwapWithMain = { swapSidePortraitWithMain() },
                    onOpenQuickInput = {
                        quickInputTarget = sidePortraitSlot
                        toolsDrawerExpanded = false
                        showClipboardPanel = false
                        showWorkspaceSettings = false
                    },
                    onClosePortrait = {
                        sidePortraitSlot?.let {
                            if (quickInputTarget?.slotId == it.slotId) quickInputTarget = null
                            vdController.closeSlot(it.slotId)
                        }
                        sidePortraitSlot = null
                        portraitSplitOpen = false
                        persistWorkspaceSlots()
                    },
                )
            }

            if (isPortraitLayout) {
                // ---- 竖屏手机布局：顶部 4 格实时副窗 + 主窗（+ 可选上下双窗分屏）----
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    MiStepTopSubTaskStrip(
                        height = topRowHeight,
                        gap = gap,
                        slots = topSubSlots,
                        slotAspect = mainAspect,
                        infiniteWindows = infiniteWindows,
                        mainHasLiveApp = mainSlot != null && !showingLauncherInMain,
                        vdController = vdController,
                        onOpenShizukuGuide = onOpenShizukuGuide,
                        onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                        onSwapWithMain = { slotIdx -> swapTopSlotWithMain(slotIdx) },
                        onDismissSlot = { slotIdx -> dismissTopSlot(slotIdx) },
                    )

                    if (showPortraitSplit) {
                        if (mainOnRight) {
                            SideSecondaryPane(Modifier.weight(0.43f).fillMaxWidth())
                            RenderMainStage(Modifier.weight(0.57f).fillMaxWidth())
                        } else {
                            RenderMainStage(Modifier.weight(0.57f).fillMaxWidth())
                            SideSecondaryPane(Modifier.weight(0.43f).fillMaxWidth())
                        }
                    } else {
                        RenderMainStage(Modifier.weight(1f).fillMaxWidth())
                    }
                }
            } else {
                // ---- 横屏平板布局：主列（顶部 4 副窗 + 主舞台）+ 全高独立 9:16 竖屏侧窗 ----
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    @Composable
                    fun MainWorkspaceColumn(colModifier: Modifier) {
                        Column(
                            modifier = colModifier,
                            verticalArrangement = Arrangement.spacedBy(gap),
                        ) {
                            MiStepTopSubTaskStrip(
                                height = topRowHeight,
                                gap = gap,
                                slots = topSubSlots,
                                slotAspect = mainAspect,
                                infiniteWindows = infiniteWindows,
                                mainHasLiveApp = mainSlot != null && !showingLauncherInMain,
                                vdController = vdController,
                                onOpenShizukuGuide = onOpenShizukuGuide,
                                onStashFromMain = { slotIdx -> stashMainToTopSlot(slotIdx) },
                                onSwapWithMain = { slotIdx -> swapTopSlotWithMain(slotIdx) },
                                onDismissSlot = { slotIdx -> dismissTopSlot(slotIdx) },
                            )
                            RenderMainStage(Modifier.weight(1f).fillMaxWidth())
                        }
                    }

                    if (mainOnRight) {
                        SideSecondaryPane(Modifier.width(sidePaneWidth).fillMaxHeight())
                        MainWorkspaceColumn(Modifier.weight(1f).fillMaxHeight())
                    } else {
                        MainWorkspaceColumn(Modifier.weight(1f).fillMaxHeight())
                        SideSecondaryPane(Modifier.width(sidePaneWidth).fillMaxHeight())
                    }
                }
            }
        }

        // ================================================================ 浮层 A：快捷应用栏与系统快捷控制面板（对标 MiStepTopBar 控制抽屉）
        AnimatedVisibility(
            visible = toolsDrawerExpanded,
            enter = DeskMotion.expandFadeEnter(),
            exit = DeskMotion.collapseFadeExit(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = headerHeight + 4.dp),
        ) {
            MiStepQuickToolsDrawer(
                apps = orderedApps,
                pinnedPackages = pinnedPackages,
                onLaunchApp = { openAppInMain(it) },
                onLongPressCustomize = { showPinPickerDialog = true },
                onOpenSplitCockpit = {
                    toolsDrawerExpanded = false
                    onOpenSplitCockpit()
                },
                onDismiss = { toolsDrawerExpanded = false },
            )
        }

        // ================================================================ 浮层 A2：虚拟屏无遮挡快捷输入条（主屏大键盘直填小窗）
        AnimatedVisibility(
            visible = quickInputTarget != null,
            enter = DeskMotion.expandFadeEnter(),
            exit = DeskMotion.collapseFadeExit(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = headerHeight + 4.dp),
        ) {
            val target = quickInputTarget
            if (target != null) {
                MiStepQuickInputBar(
                    targetLabel = target.app.label,
                    text = quickInputText,
                    onTextChange = { quickInputText = it },
                    onCommit = { pressEnter ->
                        val payload = quickInputText
                        if (payload.isNotEmpty()) {
                            vdController.commitTextToSlot(target.slotId, payload, pressEnter = pressEnter)
                            quickInputText = ""
                            onMessage?.invoke(
                                if (pressEnter) "已发送至 ${target.app.label}" else "已填入 ${target.app.label}",
                            )
                        }
                    },
                    onDismiss = { quickInputTarget = null },
                )
            }
        }

        // ================================================================ 浮层 B：24 条内存剪贴板历史（对标 MiStepClipboard）
        AnimatedVisibility(
            visible = showClipboardPanel,
            enter = DeskMotion.expandFadeEnter(),
            exit = DeskMotion.collapseFadeExit(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = headerHeight + 4.dp),
        ) {
            MiStepClipboardSheet(
                items = clipboardItems,
                onCopyItem = { text ->
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("OneStep", text))
                    onMessage?.invoke("已复制到剪贴板")
                    showClipboardPanel = false
                },
                onDeleteItem = { clipboardItems.remove(it) },
                onClearAll = { clipboardItems.clear() },
                onDismiss = { showClipboardPanel = false },
            )
        }

        // ================================================================ 浮层 C：Mi Step 工作区选项面板
        AnimatedVisibility(
            visible = showWorkspaceSettings,
            enter = DeskMotion.expandFadeEnter(),
            exit = DeskMotion.collapseFadeExit(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = headerHeight + 4.dp),
        ) {
            MiStepWorkspaceOptionsSheet(
                infiniteWindows = infiniteWindows,
                onInfiniteWindowsChange = { enabled ->
                    infiniteWindows = ShellSettings.setMiStepInfiniteWindows(context, enabled)
                    ensureFourBaseSlots()
                },
                swapInPlace = swapInPlace,
                onSwapInPlaceChange = { inPlace ->
                    swapInPlace = ShellSettings.setMiStepSwapInPlace(context, inPlace)
                },
                shizukuStatus = shizukuStatus,
                onRequestShizuku = {
                    if (shizukuStatus == ShizukuStatus.NOT_AUTHORIZED) {
                        vdController.requestShizukuPermission()
                    } else {
                        onOpenShizukuGuide()
                    }
                },
                onCustomizePinnedApps = {
                    showWorkspaceSettings = false
                    showPinPickerDialog = true
                },
                onClearAllSlots = {
                    vdController.closeAllSlots()
                    mainSlot = null
                    sidePortraitSlot = null
                    topSubSlots.clear()
                    repeat(FIXED_TOP_SLOT_COUNT) { topSubSlots.add(null) }
                    showingLauncherInMain = true
                    persistWorkspaceSlots()
                    showWorkspaceSettings = false
                },
                onDismiss = { showWorkspaceSettings = false },
            )
        }

        // ================================================================ 浮层 D：长按自定义固定应用多选框（对标 QuickAppPicker）
        if (showPinPickerDialog) {
            MiStepPinAppsDialog(
                allApps = rawApps,
                initialPinned = pinnedPackages,
                onSave = { updated ->
                    pinnedPackages = ShellSettings.setMiStepPinnedApps(context, updated)
                    showPinPickerDialog = false
                    onMessage?.invoke("已固定 ${updated.size} 个常用应用")
                },
                onDismiss = { showPinPickerDialog = false },
            )
        }
    }
}

// ---------------------------------------------------------------- 顶部标题工具栏

@Composable
private fun MiStepHeaderBar(
    height: Dp,
    startPadding: Dp = 8.dp,
    endPadding: Dp = 14.dp,
    activeWindowCount: Int,
    toolsExpanded: Boolean,
    mainOnRight: Boolean,
    torchEnabled: Boolean,
    clipboardCount: Int,
    shizukuReady: Boolean,
    onToggleTools: () -> Unit,
    onPrevApp: () -> Unit,
    onNextApp: () -> Unit,
    onToggleTorch: () -> Unit,
    onScreenshot: () -> Unit,
    onClickTitle: () -> Unit,
    onFlipSide: () -> Unit,
    onToggleClipboard: () -> Unit,
    onOpenSettings: () -> Unit,
    onPopOutMain: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .background(Color(0xFF0C1424).copy(alpha = 0.76f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = startPadding, end = endPadding),
        ) {
            // 左侧按钮组
            Row(
                modifier = Modifier.align(Alignment.CenterStart),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                HeaderIconBtn(
                    icon = Icons.Default.Apps,
                    contentDesc = "展开快捷栏与控制中心",
                    active = toolsExpanded,
                    onClick = onToggleTools,
                )
                HeaderIconBtn(
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDesc = "上一个快捷应用",
                    onClick = onPrevApp,
                )
                HeaderIconBtn(
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDesc = "下一个快捷应用",
                    onClick = onNextApp,
                )
                HeaderIconBtn(
                    icon = if (torchEnabled) Icons.Default.FlashlightOn else Icons.Default.FlashlightOff,
                    contentDesc = "手电筒",
                    active = torchEnabled,
                    activeTint = Color(0xFFFBBF24),
                    onClick = onToggleTorch,
                )
                HeaderIconBtn(
                    icon = Icons.Default.CameraAlt,
                    contentDesc = "屏幕截图",
                    onClick = onScreenshot,
                )
            }

            // 中央窗口计数切换触点（已按需求移除 Mi Step 字样）
            if (activeWindowCount > 0) {
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onClickTitle)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (shizukuReady) Color(0xFF34D399) else Color(0xFFF59E0B)),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF3B82F6).copy(alpha = 0.32f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "${activeWindowCount} 窗",
                            color = Color(0xFF93C5FD),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            // 右侧按钮组
            Row(
                modifier = Modifier.align(Alignment.CenterEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                HeaderIconBtn(
                    icon = Icons.Default.SwapHoriz,
                    contentDesc = "切换左右布局",
                    active = mainOnRight,
                    onClick = onFlipSide,
                )
                Box {
                    HeaderIconBtn(
                        icon = Icons.Default.ContentPaste,
                        contentDesc = "剪贴板历史",
                        onClick = onToggleClipboard,
                    )
                    if (clipboardCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF60A5FA)),
                        )
                    }
                }
                HeaderIconBtn(
                    icon = Icons.Default.Settings,
                    contentDesc = "工作区设置",
                    onClick = onOpenSettings,
                )
                HeaderIconBtn(
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDesc = "外发小窗或分屏",
                    onClick = onPopOutMain,
                )
            }
        }
    }
}

@Composable
private fun HeaderIconBtn(
    icon: ImageVector,
    contentDesc: String,
    active: Boolean = false,
    activeTint: Color = Color(0xFF60A5FA),
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(
                if (active) activeTint.copy(alpha = 0.22f)
                else Color.Transparent,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = if (active) activeTint else Color.White.copy(alpha = 0.85f),
            modifier = Modifier.size(15.dp),
        )
    }
}

// ---------------------------------------------------------------- 顶部 4 格真实副任务横栏

@Composable
private fun MiStepTopSubTaskStrip(
    height: Dp,
    gap: Dp,
    slots: List<WorkspaceSlotItem?>,
    slotAspect: SlotAspect,
    infiniteWindows: Boolean,
    mainHasLiveApp: Boolean,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onStashFromMain: (Int?) -> Unit,
    onSwapWithMain: (Int) -> Unit,
    onDismissSlot: (Int) -> Unit,
) {
    if (!infiniteWindows) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(height),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            for (i in 0 until FIXED_TOP_SLOT_COUNT) {
                val item = slots.getOrNull(i)
                SubTaskCellCard(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    item = item,
                    slotAspect = slotAspect,
                    mainHasLiveApp = mainHasLiveApp,
                    vdController = vdController,
                    onOpenShizukuGuide = onOpenShizukuGuide,
                    onStashHere = { onStashFromMain(i) },
                    onSwap = { onSwapWithMain(i) },
                    onDismiss = { onDismissSlot(i) },
                )
            }
        }
    } else {
        // 无限小窗开启时：按当前可用宽度均分前 4 格（与下方主区右沿严丝合缝对齐），超出 4 格后可横向滑动
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(height),
        ) {
            val cellWidth = ((maxWidth - gap * (FIXED_TOP_SLOT_COUNT - 1)) / FIXED_TOP_SLOT_COUNT)
                .coerceAtLeast(80.dp)
            LazyRow(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                itemsIndexed(
                    items = slots,
                    key = { idx, item -> item?.slotId ?: "empty-$idx" },
                ) { idx, item ->
                    SubTaskCellCard(
                        modifier = Modifier
                            .width(cellWidth)
                            .fillMaxHeight(),
                        item = item,
                        slotAspect = slotAspect,
                        mainHasLiveApp = mainHasLiveApp,
                        vdController = vdController,
                        onOpenShizukuGuide = onOpenShizukuGuide,
                        onStashHere = { onStashFromMain(idx) },
                        onSwap = { onSwapWithMain(idx) },
                        onDismiss = { onDismissSlot(idx) },
                    )
                }
                if (slots.none { it == null }) {
                    item(key = "infinite-plus-tail") {
                        SubTaskCellCard(
                            modifier = Modifier
                                .width(cellWidth)
                                .fillMaxHeight(),
                            item = null,
                            slotAspect = slotAspect,
                            mainHasLiveApp = mainHasLiveApp,
                            vdController = vdController,
                            onOpenShizukuGuide = onOpenShizukuGuide,
                            onStashHere = { onStashFromMain(null) },
                            onSwap = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubTaskCellCard(
    item: WorkspaceSlotItem?,
    slotAspect: SlotAspect,
    mainHasLiveApp: Boolean,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onStashHere: () -> Unit,
    onSwap: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (item == null) {
        Box(
            modifier = modifier
                .background(
                    if (mainHasLiveApp) Color(0xFF10203B).copy(alpha = 0.62f)
                    else Color(0xFF0C1424).copy(alpha = 0.58f),
                )
                .clickable(onClick = onStashHere),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "收纳当前主应用",
                    tint = if (mainHasLiveApp) Color(0xFF93C5FD) else Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (mainHasLiveApp) "收纳主区" else "空副窗",
                    color = if (mainHasLiveApp) Color(0xFFBFDBFE) else Color.White.copy(alpha = 0.42f),
                    fontSize = 9.sp,
                )
            }
        }
    } else {
        Box(
            modifier = modifier
                .background(Color(0xFF080D18)),
        ) {
            MiStepSlotView(
                controller = vdController,
                slotId = item.slotId,
                aspect = slotAspect,
                interactive = false,
                compactStatus = true,
                onTapCard = onSwap,
                onSwipeOutDismiss = onDismiss,
                onOpenShizukuGuide = onOpenShizukuGuide,
                modifier = Modifier.fillMaxSize(),
            )

            // 左上角迷你应用名签（不挡核心画面）
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val cardIconBmp = item.app.iconBitmap
                if (cardIconBmp != null) {
                    Image(
                        bitmap = cardIconBmp,
                        contentDescription = null,
                        modifier = Modifier
                            .size(11.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    )
                }
                Text(
                    text = item.app.label,
                    color = Color.White,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // 右上角快捷关闭点
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.52f))
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "移出副窗",
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(10.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------- 主区域（真实应用视窗 / CarPlay 纯净应用台）

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MiStepMainStage(
    mainSlot: WorkspaceSlotItem?,
    slotAspect: SlotAspect,
    isPortraitLayout: Boolean,
    showingLauncher: Boolean,
    apps: List<InstalledLauncherApp>,
    pinnedPackages: List<String>,
    activePackages: Set<String>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    shizukuStatus: ShizukuStatus,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onAppClick: (InstalledLauncherApp) -> Unit,
    onAppLongClick: () -> Unit,
    onResumeMainApp: () -> Unit,
    onShowLauncher: () -> Unit,
    onStashMain: () -> Unit,
    onMoveMainToPortrait: () -> Unit,
    onOpenQuickInput: () -> Unit,
    onCloseMain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!showingLauncher && mainSlot != null) {
        // 真实主区域活动应用画面（无边框直角满铺，横屏平板为横窗、竖屏手机为竖窗）
        Box(
            modifier = modifier
                .background(Color.Black),
        ) {
            MiStepSlotView(
                controller = vdController,
                slotId = mainSlot.slotId,
                aspect = slotAspect,
                interactive = true,
                onOpenShizukuGuide = onOpenShizukuGuide,
                modifier = Modifier.fillMaxSize(),
            )

            // 主区右上角超紧凑轻量悬浮胶囊（返回 / 快捷打字 / 收纳进副窗 / 分屏或竖屏窗 / 换应用 / 关闭）
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xFF0A101D).copy(alpha = 0.66f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                MiniStageAction(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    label = null,
                    contentDesc = "返回",
                    onClick = { vdController.injectSlotKey(mainSlot.slotId, KEYCODE_BACK) },
                )
                MiniStageAction(
                    icon = Icons.Default.Keyboard,
                    label = "输入",
                    tint = Color(0xFFFDE68A),
                    onClick = onOpenQuickInput,
                )
                MiniStageAction(
                    icon = Icons.Default.VerticalAlignTop,
                    label = "收纳",
                    tint = Color(0xFF93C5FD),
                    onClick = onStashMain,
                )
                MiniStageAction(
                    icon = Icons.Default.Smartphone,
                    label = if (isPortraitLayout) "双窗" else "竖屏",
                    tint = Color(0xFF6EE7B7),
                    onClick = onMoveMainToPortrait,
                )
                MiniStageAction(
                    icon = Icons.Default.Apps,
                    label = "应用",
                    onClick = onShowLauncher,
                )
                MiniStageAction(
                    icon = Icons.Default.Close,
                    label = null,
                    contentDesc = "关闭",
                    tint = Color(0xFFFCA5A5),
                    onClick = onCloseMain,
                )
            }
        }
    } else {
        // 主区域启动台：无边框全屏贴合 CarPlay 极简圆角大图标矩阵
        DeskLiquidGlassBox(
            modifier = modifier,
            shape = RectangleShape,
            cornerRadius = 0.dp,
            showBorder = false,
            tintColor = Color(0xFF0B1220),
            tintAlpha = 0.68f,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 极简顶部搜索与状态条
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .widthIn(min = 160.dp, max = 240.dp)
                            .height(30.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.10f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.size(13.dp),
                        )
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 11.sp),
                            cursorBrush = SolidColor(Color.White),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "搜索应用（长按图标可固定）",
                                        color = Color.White.copy(alpha = 0.45f),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                }
                                inner()
                            },
                        )
                        if (searchQuery.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "清空",
                                tint = Color.White.copy(alpha = 0.7f),
                                modifier = Modifier
                                    .size(12.dp)
                                    .clickable { onSearchQueryChange("") },
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (shizukuStatus != ShizukuStatus.READY) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFFF59E0B).copy(alpha = 0.24f))
                                    .border(0.8.dp, Color(0xFFFBBF24).copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                                    .clickable {
                                        if (shizukuStatus == ShizukuStatus.NOT_AUTHORIZED) {
                                            vdController.requestShizukuPermission()
                                        } else {
                                            onOpenShizukuGuide()
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = "⚡ 授权 Shizuku 开启真多窗同屏",
                                    color = Color(0xFFFDE68A),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }

                        if (mainSlot != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFF3B82F6).copy(alpha = 0.85f))
                                    .clickable(onClick = onResumeMainApp)
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = "返回 ${mainSlot.app.label}",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }

                // 图二同款：纯净无边框 CarPlay 圆角矩形大图标网格（横屏 5+ 列 / 竖屏手机 4 列自适应）
                val pinnedSet = remember(pinnedPackages) { pinnedPackages.toSet() }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = if (isPortraitLayout) 74.dp else 84.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(top = 2.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(apps, key = { "${it.packageName}/${it.activityName}" }) { app ->
                        CarPlayCleanIconItem(
                            app = app,
                            isPinned = app.packageName in pinnedSet,
                            isRunning = app.packageName in activePackages,
                            onClick = { onAppClick(app) },
                            onLongClick = onAppLongClick,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CarPlayCleanIconItem(
    app: InstalledLauncherApp,
    isPinned: Boolean,
    isRunning: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(vertical = 4.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .shadow(8.dp, RoundedCornerShape(14.dp))
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                val appIconBmp = app.iconBitmap
                if (appIconBmp != null) {
                    Image(
                        bitmap = appIconBmp,
                        contentDescription = app.label,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Apps,
                        contentDescription = app.label,
                        tint = Color.White,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }

            // 正在工作区运行中的绿点指示（对齐 CarPlay / macOS Dock 指示点）
            if (isRunning) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF34D399))
                        .border(1.5.dp, Color(0xFF0B1220), CircleShape),
                )
            } else if (isPinned) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF60A5FA)),
                )
            }
        }

        Text(
            text = app.label,
            color = Color.White.copy(alpha = 0.94f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun MiniStageAction(
    icon: ImageVector,
    label: String?,
    contentDesc: String? = label,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 5.dp, vertical = 2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = tint,
            modifier = Modifier.size(12.dp),
        )
        if (label != null) {
            Text(
                text = label,
                color = tint,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

// ---------------------------------------------------------------- 独立竖屏副窗（对标 MiStep 平板横屏右侧竖屏小窗）

@Composable
private fun MiStepPortraitSidePane(
    slot: WorkspaceSlotItem?,
    slotAspect: SlotAspect,
    paneTitle: String,
    suggestedApps: List<InstalledLauncherApp>,
    mainHasApp: Boolean,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onPickApp: (InstalledLauncherApp) -> Unit,
    onMoveMainToPortrait: () -> Unit,
    onSwapWithMain: () -> Unit,
    onOpenQuickInput: () -> Unit,
    onClosePortrait: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (slot != null) {
        Column(
            modifier = modifier
                .background(Color(0xFF0A0F1A)),
        ) {
            // 副窗紧凑标题控制栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .background(Color(0xFF111A2E))
                    .padding(start = 8.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    val sideIconBmp = slot.app.iconBitmap
                    if (sideIconBmp != null) {
                        Image(
                            bitmap = sideIconBmp,
                            contentDescription = null,
                            modifier = Modifier
                                .size(13.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    }
                    Text(
                        text = slot.app.label,
                        color = Color.White,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    HeaderIconBtn(
                        icon = Icons.Default.Keyboard,
                        contentDesc = "向副窗快捷打字",
                        onClick = onOpenQuickInput,
                    )
                    HeaderIconBtn(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDesc = "副窗返回",
                        onClick = { vdController.injectSlotKey(slot.slotId, KEYCODE_BACK) },
                    )
                    HeaderIconBtn(
                        icon = Icons.Default.SwapHoriz,
                        contentDesc = "与主区域交换",
                        onClick = onSwapWithMain,
                    )
                    HeaderIconBtn(
                        icon = Icons.Default.Close,
                        contentDesc = "关闭副窗",
                        onClick = onClosePortrait,
                    )
                }
            }

            MiStepSlotView(
                controller = vdController,
                slotId = slot.slotId,
                aspect = slotAspect,
                interactive = true,
                onOpenShizukuGuide = onOpenShizukuGuide,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }
    } else {
        DeskLiquidGlassBox(
            modifier = modifier,
            shape = RectangleShape,
            cornerRadius = 0.dp,
            showBorder = false,
            tintColor = Color(0xFF0C1424),
            tintAlpha = 0.70f,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = paneTitle,
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (mainHasApp) {
                        Box(
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF3B82F6).copy(alpha = 0.30f))
                                .clickable(onClick = onMoveMainToPortrait)
                                .padding(horizontal = 7.dp, vertical = 2.5.dp),
                        ) {
                            Text(
                                text = "移入副窗",
                                color = Color(0xFF93C5FD),
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    HeaderIconBtn(
                        icon = Icons.Default.Close,
                        contentDesc = "收起副窗",
                        onClick = onClosePortrait,
                    )
                }

                Text(
                    text = "点选应用以 9:16 竖屏在侧窗独立运行：",
                    color = Color.White.copy(alpha = 0.56f),
                    fontSize = 9.5.sp,
                    lineHeight = 13.sp,
                )

                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(suggestedApps, key = { "side-${it.packageName}" }) { app ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.07f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
                                .clickable { onPickApp(app) }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            val suggestedIconBmp = app.iconBitmap
                            if (suggestedIconBmp != null) {
                                Image(
                                    bitmap = suggestedIconBmp,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(RoundedCornerShape(5.dp)),
                                )
                            }
                            Text(
                                text = app.label,
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 9.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 虚拟屏无遮挡快捷输入条（主屏键盘打字直填小窗）

@Composable
private fun MiStepQuickInputBar(
    targetLabel: String,
    text: String,
    onTextChange: (String) -> Unit,
    onCommit: (pressEnter: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    DeskLiquidGlassBox(
        modifier = Modifier
            .widthIn(min = 340.dp, max = 560.dp)
            .padding(horizontal = 12.dp),
        cornerRadius = 14.dp,
        tintColor = Color(0xFF0A1224),
        tintAlpha = 0.90f,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF3B82F6).copy(alpha = 0.28f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Keyboard,
                    contentDescription = null,
                    tint = Color(0xFF93C5FD),
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = targetLabel,
                    color = Color(0xFFBFDBFE),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.10f))
                    .border(0.8.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 12.5.sp),
                    cursorBrush = SolidColor(Color(0xFF60A5FA)),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onCommit(true) }),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        if (text.isEmpty()) {
                            Text(
                                text = "先点小窗输入框，再在这里打字（不遮挡小窗）…",
                                color = Color.White.copy(alpha = 0.45f),
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    },
                )
            }

            Box(
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable { onCommit(false) }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "填入",
                    color = Color.White,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Row(
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF2563EB))
                    .clickable { onCommit(true) }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "填入并发送",
                    tint = Color.White,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = "发送",
                    color = Color.White,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "关闭快捷输入",
                tint = Color.White.copy(alpha = 0.72f),
                modifier = Modifier
                    .size(18.dp)
                    .clickable(onClick = onDismiss),
            )
        }
    }
}

// ---------------------------------------------------------------- 顶部展开快捷应用轨与系统控制抽屉

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MiStepQuickToolsDrawer(
    apps: List<InstalledLauncherApp>,
    pinnedPackages: List<String>,
    onLaunchApp: (InstalledLauncherApp) -> Unit,
    onLongPressCustomize: () -> Unit,
    onOpenSplitCockpit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val maxVol = remember(audioManager) {
        (audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
    }
    var volRatio by remember {
        val cur = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: (maxVol / 2)
        mutableFloatStateOf((cur.toFloat() / maxVol).coerceIn(0f, 1f))
    }
    var brightRatio by remember {
        val raw = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrDefault(140)
        mutableFloatStateOf((raw / 255f).coerceIn(0.05f, 1f))
    }

    val drawerShape = RoundedCornerShape(18.dp)
    DeskLiquidGlassBox(
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth(0.92f)
            .shadow(16.dp, drawerShape)
            .border(1.dp, Color.White.copy(alpha = 0.22f), drawerShape),
        shape = drawerShape,
        cornerRadius = 18.dp,
        tintColor = Color(0xFF0C1424),
        tintAlpha = 0.92f,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "常用应用栏（惯性横滑 · 长按图标自定义固定）",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(onClick = onLongPressCustomize)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("编辑固定", color = Color(0xFF93C5FD), fontSize = 10.sp)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("收起", color = Color.White, fontSize = 10.sp)
                    }
                }
            }

            // 惯性横滑快捷应用轨
            val pinnedSet = remember(pinnedPackages) { pinnedPackages.toSet() }
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.28f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(apps.take(24), key = { "rail-${it.packageName}" }) { app ->
                    Column(
                        modifier = Modifier
                            .width(52.dp)
                            .combinedClickable(
                                onClick = { onLaunchApp(app) },
                                onLongClick = onLongPressCustomize,
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box {
                            val railIconBmp = app.iconBitmap
                            if (railIconBmp != null) {
                                Image(
                                    bitmap = railIconBmp,
                                    contentDescription = app.label,
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                )
                            }
                            if (app.packageName in pinnedSet) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF60A5FA)),
                                )
                            }
                        }
                        Text(
                            text = app.label,
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // 音量 / 亮度 + 系统快捷动作条（对标 MiStepControlCenter）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("音量 ${(volRatio * 100).roundToInt()}%", color = Color.White, fontSize = 10.sp)
                    Slider(
                        value = volRatio,
                        onValueChange = {
                            volRatio = it
                            val target = (it * maxVol).roundToInt().coerceIn(0, maxVol)
                            runCatching { audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(22.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color(0xFF3B82F6),
                        ),
                    )
                }

                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val latestBrightRatio by rememberUpdatedState(brightRatio)
                    Text("亮度 ${(brightRatio * 100).roundToInt()}%", color = Color.White, fontSize = 10.sp)
                    Slider(
                        value = brightRatio,
                        onValueChange = {
                            brightRatio = it
                            (context as? android.app.Activity)?.window?.let { win ->
                                val attrs = win.attributes
                                attrs.screenBrightness = it.coerceIn(0.05f, 1f)
                                win.attributes = attrs
                            }
                        },
                        onValueChangeFinished = {
                            val ratio = latestBrightRatio
                            runCatching {
                                if (Settings.System.canWrite(context)) {
                                    Settings.System.putInt(
                                        context.contentResolver,
                                        Settings.System.SCREEN_BRIGHTNESS,
                                        (ratio * 255).roundToInt().coerceIn(10, 255),
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(22.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color(0xFFFBBF24),
                        ),
                    )
                }

                QuickSysChip("Wi-Fi") {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                QuickSysChip("蓝牙") {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                QuickSysChip("5:5 驾驶舱", onClick = onOpenSplitCockpit)
            }
        }
    }
}

@Composable
private fun QuickSysChip(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}

// ---------------------------------------------------------------- 剪贴板历史浮层（24 条）

@Composable
private fun MiStepClipboardSheet(
    items: List<String>,
    onCopyItem: (String) -> Unit,
    onDeleteItem: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    DeskLiquidGlassBox(
        modifier = Modifier
            .width(340.dp)
            .heightIn(max = 320.dp)
            .shadow(16.dp, shape)
            .border(1.dp, Color.White.copy(alpha = 0.20f), shape),
        shape = shape,
        cornerRadius = 16.dp,
        tintColor = Color(0xFF0C1424),
        tintAlpha = 0.94f,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "文本剪贴板 (${items.size}/$MAX_CLIPBOARD_ITEMS)",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (items.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "清空全部",
                            tint = Color(0xFFFCA5A5),
                            modifier = Modifier
                                .size(16.dp)
                                .clickable(onClick = onClearAll),
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "关闭",
                        tint = Color.White.copy(alpha = 0.75f),
                        modifier = Modifier
                            .size(16.dp)
                            .clickable(onClick = onDismiss),
                    )
                }
            }

            if (items.isEmpty()) {
                Text(
                    text = "暂无复制记录（仅保存在当前进程内存，不落盘）",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(vertical = 14.dp),
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    items(items, key = { it }) { text ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.08f))
                                .clickable { onCopyItem(text) }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = text,
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "删除单条",
                                tint = Color.White.copy(alpha = 0.5f),
                                modifier = Modifier
                                    .padding(start = 6.dp)
                                    .size(13.dp)
                                    .clickable { onDeleteItem(text) },
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 工作区选项浮层

@Composable
private fun MiStepWorkspaceOptionsSheet(
    infiniteWindows: Boolean,
    onInfiniteWindowsChange: (Boolean) -> Unit,
    swapInPlace: Boolean,
    onSwapInPlaceChange: (Boolean) -> Unit,
    shizukuStatus: ShizukuStatus,
    onRequestShizuku: () -> Unit,
    onCustomizePinnedApps: () -> Unit,
    onClearAllSlots: () -> Unit,
    onDismiss: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    DeskLiquidGlassBox(
        modifier = Modifier
            .width(340.dp)
            .shadow(16.dp, shape)
            .border(1.dp, Color.White.copy(alpha = 0.22f), shape),
        shape = shape,
        cornerRadius = 16.dp,
        tintColor = Color(0xFF0C1424),
        tintAlpha = 0.95f,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("工作区设置", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "关闭",
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier
                        .size(16.dp)
                        .clickable(onClick = onDismiss),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("无限小窗", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("突破顶部 4 格限制，支持横向滚动无限收纳副窗", color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                }
                Switch(checked = infiniteWindows, onCheckedChange = onInfiniteWindowsChange)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("原地交换主副边", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("关闭则固定主区域位置，仅交换应用画面", color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                }
                Switch(checked = swapInPlace, onCheckedChange = onSwapInPlaceChange)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .clickable(onClick = onCustomizePinnedApps)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("自定义固定应用", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFEF4444).copy(alpha = 0.22f))
                        .clickable(onClick = onClearAllSlots)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("清空全部窗口", color = Color(0xFFFCA5A5), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }

            if (shizukuStatus != ShizukuStatus.READY) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF3B82F6))
                        .clickable(onClick = onRequestShizuku)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "当前 Shizuku 未就绪 · 点击配置授权",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 自定义固定应用选择器（对标 QuickAppPicker）

@Composable
private fun MiStepPinAppsDialog(
    allApps: List<InstalledLauncherApp>,
    initialPinned: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val selected = remember(initialPinned) {
        mutableStateListOf<String>().apply { addAll(initialPinned) }
    }
    var filter by remember { mutableStateOf("") }
    val shown = remember(allApps, filter) {
        val q = filter.trim()
        if (q.isEmpty()) allApps
        else allApps.filter { it.label.contains(q, ignoreCase = true) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val shape = remember { RoundedCornerShape(20.dp) }
        DeskLiquidGlassBox(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.86f)
                .fillMaxHeight(0.84f)
                .shadow(20.dp, shape)
                .border(1.dp, Color.White.copy(alpha = 0.22f), shape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            shape = shape,
            cornerRadius = 20.dp,
            tintColor = Color(0xFF0C1424),
            tintAlpha = 0.96f,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = null,
                            tint = Color(0xFF60A5FA),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "自定义固定应用（已选 ${selected.size} 项，按点选顺序置顶）",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.10f))
                                .clickable(onClick = onDismiss)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("取消", color = Color.White, fontSize = 11.sp)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF3B82F6))
                                .clickable { onSave(selected.toList()) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("完成", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                BasicTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                    cursorBrush = SolidColor(Color.White),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    decorationBox = { inner ->
                        if (filter.isEmpty()) {
                            Text("搜索应用名称…", color = Color.White.copy(alpha = 0.45f), fontSize = 12.sp)
                        }
                        inner()
                    },
                )

                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 110.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shown, key = { "pin-${it.packageName}" }) { app ->
                        val checked = app.packageName in selected
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (checked) Color(0xFF3B82F6).copy(alpha = 0.28f)
                                    else Color.White.copy(alpha = 0.06f),
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (checked) Color(0xFF60A5FA) else Color.White.copy(alpha = 0.10f),
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .clickable {
                                    if (checked) selected.remove(app.packageName)
                                    else selected.add(app.packageName)
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val pinIconBmp = app.iconBitmap
                            if (pinIconBmp != null) {
                                Image(
                                    bitmap = pinIconBmp,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(RoundedCornerShape(6.dp)),
                                )
                            }
                            Text(
                                text = app.label,
                                color = Color.White,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (checked) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = Color(0xFF60A5FA),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 辅助系统调用与图标加载

private fun toggleSystemTorch(context: Context, enable: Boolean): Boolean? {
    return runCatching {
        val cm = context.getSystemService(CameraManager::class.java) ?: return null
        val cameraId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return null
        cm.setTorchMode(cameraId, enable)
        enable
    }.getOrNull()
}

private fun launchNativeFreeform(context: Context, target: HostTarget): Boolean {
    return runCatching {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = ComponentName(target.packageName, target.activityName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        }
        val dm = context.resources.displayMetrics
        val w = (dm.widthPixels * 0.44f).toInt().coerceAtLeast(520)
        val h = (dm.heightPixels * 0.82f).toInt().coerceAtLeast(480)
        val left = (dm.widthPixels - w) / 2
        val top = (dm.heightPixels - h) / 2
        val options = ActivityOptions.makeBasic().apply {
            setLaunchBounds(Rect(left, top, left + w, top + h))
            if (Build.VERSION.SDK_INT >= 28) {
                runCatching {
                    val m = ActivityOptions::class.java.getMethod(
                        "setLaunchWindowingMode",
                        Int::class.javaPrimitiveType,
                    )
                    m.invoke(this, 5)
                }
            }
        }
        context.startActivity(intent, options.toBundle())
        true
    }.getOrDefault(false)
}

private fun launchFullscreenDirect(
    context: Context,
    target: HostTarget,
    onMessage: ((String) -> Unit)?,
) {
    val ok = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = ComponentName(target.packageName, target.activityName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
    if (!ok) {
        onMessage?.invoke("无法打开 ${target.label}")
    }
}

private suspend fun loadInstalledApps(context: Context): List<InstalledLauncherApp> =
    withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(query, 0)
            }
        }.getOrDefault(emptyList())

        val preferredOrder = mapOf(
            "com.autonavi.minimap" to 100,
            "com.tencent.qqmusic" to 98,
            "com.netease.cloudmusic" to 96,
            "tv.danmaku.bili" to 94,
            "com.ss.android.ugc.aweme" to 93,
            "com.tencent.mm" to 92,
            "com.xingin.xhs" to 91,
            "com.ximalaya.ting.android" to 90,
            "com.luna.music" to 89,
            "com.baidu.BaiduMap" to 88,
            "com.kugou.android" to 86,
            "com.android.settings" to 80,
        )

        resolveInfos
            .asSequence()
            .filter { it.activityInfo?.packageName != null && it.activityInfo.packageName != selfPkg }
            .distinctBy { "${it.activityInfo.packageName}/${it.activityInfo.name}" }
            .map { info ->
                val pkg = info.activityInfo.packageName
                val act = info.activityInfo.name
                val label = runCatching { info.loadLabel(pm).toString().trim() }
                    .getOrDefault(pkg)
                    .ifEmpty { pkg }
                val bmp = runCatching {
                    val drawable = info.loadIcon(pm)
                    val sizePx = 108
                    val bitmap = createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                    val canvas = AndroidCanvas(bitmap)
                    drawable.setBounds(0, 0, sizePx, sizePx)
                    drawable.draw(canvas)
                    bitmap
                }.getOrNull()
                InstalledLauncherApp(
                    packageName = pkg,
                    activityName = act,
                    label = label,
                    icon = bmp,
                    categoryScore = preferredOrder[pkg] ?: 10,
                )
            }
            .sortedWith(
                compareByDescending<InstalledLauncherApp> { it.categoryScore }
                    .thenBy { it.label },
            )
            .toList()
    }
