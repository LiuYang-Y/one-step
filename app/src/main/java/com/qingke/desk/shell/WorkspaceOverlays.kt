package com.qingke.desk.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingke.desk.core.data.CornerTriggerPosition
import com.qingke.desk.core.data.SidebarSide
import com.qingke.desk.core.data.WorkspaceKeyboardMode
import com.qingke.desk.core.ui.DeskLiquidGlassBox
import com.qingke.desk.hosting.ShizukuGate
import com.qingke.desk.hosting.ShizukuStatus
import kotlinx.coroutines.delay

@Immutable
internal data class WorkspaceOptionsUiState(
    val infiniteWindows: Boolean,
    val maxLiveSlots: Int = 0,
    val swapInPlace: Boolean,
    val autoPromoteLandscape: Boolean = true,
    val topCastDlnaEnabled: Boolean = true,
    val topCastIgnoreAudioFocus: Boolean = true,
    val topCastDeviceName: String = "",
    val topCastStatusSummary: String = "",
    val edgeIndexEnabled: Boolean,
    val edgeIndexSide: SidebarSide,
    val cornerTriggerEnabled: Boolean = false,
    val cornerTriggerPosition: CornerTriggerPosition = CornerTriggerPosition.TOP_RIGHT,
    val cornerTriggerCaptureApp: Boolean = true,
    val cornerTriggerPauseLandscape: Boolean = true,
    val wallpaperBackground: Boolean = true,
    val gestureBarAvoidance: Boolean = true,
    val autoHideThreeButtonNav: Boolean = true,
    val keepStatusBar: Boolean = false,
    val keyboardMode: WorkspaceKeyboardMode = WorkspaceKeyboardMode.ADJUST_PAN,
    val forceHighRefreshRate: Boolean = false,
    val autoFreezeTopSlots: Boolean = true,
    val nativeDirectAppCount: Int = 0,
    val hiddenAppCount: Int = 0,
    val shizukuStatus: ShizukuStatus,
    val diagnosticLogEnabled: Boolean = false,
    val diagnosticSnapshotCount: Int = 0,
    val diagnosticBusy: Boolean = false,
    val appVersionName: String = "",
    val updateState: AppUpdateUiState = AppUpdateUiState.Idle,
    val qqGroupNumber: String = OFFICIAL_QQ_GROUP_NUMBER,
)

@Stable
internal class WorkspaceOptionsCallbacks(
    val onInfiniteWindowsChange: (Boolean) -> Unit,
    val onMaxLiveSlotsChange: (Int) -> Unit = {},
    val onSwapInPlaceChange: (Boolean) -> Unit,
    val onAutoPromoteLandscapeChange: (Boolean) -> Unit = {},
    val onTopCastDlnaEnabledChange: (Boolean) -> Unit = {},
    val onTopCastIgnoreAudioFocusChange: (Boolean) -> Unit = {},
    val onEdgeIndexEnabledChange: (Boolean) -> Unit,
    val onEdgeIndexSideChange: (SidebarSide) -> Unit,
    val onCornerTriggerEnabledChange: (Boolean) -> Unit = {},
    val onCornerTriggerPositionChange: (CornerTriggerPosition) -> Unit = {},
    val onCornerTriggerCaptureAppChange: (Boolean) -> Unit = {},
    val onCornerTriggerPauseLandscapeChange: (Boolean) -> Unit = {},
    val onWallpaperBackgroundChange: (Boolean) -> Unit = {},
    val onGestureBarAvoidanceChange: (Boolean) -> Unit = {},
    val onAutoHideThreeButtonNavChange: (Boolean) -> Unit = {},
    val onKeepStatusBarChange: (Boolean) -> Unit = {},
    val onKeyboardModeChange: (WorkspaceKeyboardMode) -> Unit = {},
    val onForceHighRefreshRateChange: (Boolean) -> Unit = {},
    val onAutoFreezeTopSlotsChange: (Boolean) -> Unit = {},
    val onRequestShizuku: () -> Unit,
    val onFlipLayout: () -> Unit,
    val onCustomizePinnedApps: () -> Unit,
    val onCustomizeNativeDirectApps: () -> Unit = {},
    val onCustomizeHiddenApps: () -> Unit = {},
    val onClearAllSlots: () -> Unit,
    val onDiagnosticLogEnabledChange: (Boolean) -> Unit = {},
    val onExportAndShareLogs: () -> Unit = {},
    val onSaveLogsToDevice: () -> Unit = {},
    val onCopyDiagnosticSummary: () -> Unit = {},
    val onClearDiagnosticLogs: () -> Unit = {},
    val onCheckAppUpdate: () -> Unit = {},
    val onOpenReleaseUrl: (String) -> Unit = {},
    val onJoinQqGroup: () -> Unit = {},
    val onCopyQqGroupNumber: () -> Unit = {},
    val onOpenModeHub: (() -> Unit)? = null,
    val onDismiss: () -> Unit,
)

private enum class SettingsCategory(val label: String) {
    ALL("全部"),
    DISPLAY("显示与系统栏"),
    MULTITASK("多窗与保活"),
    PERFORMANCE("性能与兼容"),
    GESTURE("侧滑与手势"),
    TOOLS("管理与诊断"),
    ABOUT("更新与社群"),
}

@Composable
internal fun OneStepWorkspaceOptionsSheet(
    state: WorkspaceOptionsUiState,
    callbacks: WorkspaceOptionsCallbacks,
    modifier: Modifier = Modifier,
) {
    var selectedCategory by rememberSaveable { mutableStateOf(SettingsCategory.ALL) }
    var confirmClearSlots by remember { mutableStateOf(false) }
    var confirmClearLogs by remember { mutableStateOf(false) }
    var diagnosticsExpanded by remember { mutableStateOf(state.diagnosticLogEnabled) }

    LaunchedEffect(confirmClearSlots) {
        if (confirmClearSlots) {
            delay(3_000L)
            confirmClearSlots = false
        }
    }
    LaunchedEffect(confirmClearLogs) {
        if (confirmClearLogs) {
            delay(3_000L)
            confirmClearLogs = false
        }
    }

    fun showSection(category: SettingsCategory): Boolean =
        selectedCategory == SettingsCategory.ALL || selectedCategory == category

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = callbacks.onDismiss,
            )
            .systemBarsPadding()
            .displayCutoutPadding()
            .imePadding()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        val shape = remember { RoundedCornerShape(20.dp) }
        DeskLiquidGlassBox(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .fillMaxHeight(0.90f)
                .shadow(20.dp, shape)
                .border(1.dp, Color.White.copy(alpha = 0.18f), shape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            shape = shape,
            cornerRadius = 20.dp,
            tintColor = Color(0xFF0A1222),
            tintAlpha = 0.97f,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // ---- 固定顶栏：标题 + 关闭 ----
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "工作区设置",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "自定义显示避让、多窗保活、渲染与手势",
                            color = Color.White.copy(alpha = 0.58f),
                            fontSize = 10.5.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable(role = Role.Button, onClick = callbacks.onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "关闭设置",
                            tint = Color.White.copy(alpha = 0.9f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // ---- 权限状态横幅 ----
                val shizukuReady = state.shizukuStatus == ShizukuStatus.READY
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (shizukuReady) Color(0xFF10B981).copy(alpha = 0.14f)
                            else Color(0xFF3B82F6).copy(alpha = 0.24f),
                        )
                        .border(
                            0.8.dp,
                            if (shizukuReady) Color(0xFF34D399).copy(alpha = 0.35f)
                            else Color(0xFF60A5FA).copy(alpha = 0.45f),
                            RoundedCornerShape(12.dp),
                        )
                        .clickable(role = Role.Button, onClick = callbacks.onRequestShizuku)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (shizukuReady) Color(0xFF34D399) else Color(0xFFFBBF24)),
                    )
                    Text(
                        text = if (shizukuReady) {
                            "托管已就绪 · ${ShizukuGate.describeIdentity()}"
                        } else {
                            "托管权限未就绪 · 点击配置 Shizuku / 无线调试"
                        },
                        color = if (shizukuReady) Color(0xFFA7F3D0) else Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (shizukuReady) "切换" else "去配置",
                        color = if (shizukuReady) Color(0xFF6EE7B7) else Color(0xFF93C5FD),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                callbacks.onOpenModeHub?.let { openHub ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, top = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1E3A8A).copy(alpha = 0.28f))
                            .border(0.8.dp, Color(0xFF60A5FA).copy(alpha = 0.42f), RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button, onClick = openHub)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = "切换工作区模式（模式一 / 模式二）",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "打开模式选择控制中心，可体验渐进式平铺多窗",
                                color = Color(0xFFBFDBFE).copy(alpha = 0.8f),
                                fontSize = 10.sp,
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = Color(0xFF93C5FD),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // ---- 分类快速筛选条 ----
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SettingsCategory.entries.forEach { cat ->
                        val active = selectedCategory == cat
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (active) Color(0xFF3B82F6)
                                    else Color.White.copy(alpha = 0.08f),
                                )
                                .border(
                                    0.6.dp,
                                    if (active) Color(0xFF60A5FA)
                                    else Color.White.copy(alpha = 0.12f),
                                    RoundedCornerShape(999.dp),
                                )
                                .clickable(role = Role.RadioButton) { selectedCategory = cat }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = cat.label,
                                color = if (active) Color.White else Color.White.copy(alpha = 0.78f),
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }

                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.6.dp)

                // ---- 分组卡片内容区 ----
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (showSection(SettingsCategory.DISPLAY)) {
                        SettingsGroupCard(
                            title = "显示与系统栏",
                            icon = Icons.Default.Tune,
                            accentColor = Color(0xFF38BDF8),
                        ) {
                            WorkspaceSwitchRow(
                                title = "状态栏常驻显示",
                                subtitle = "透明悬浮显示系统时间、电量与通知图标，不占用顶部画面空间",
                                checked = state.keepStatusBar,
                                onCheckedChange = callbacks.onKeepStatusBarChange,
                            )
                            SettingsItemDivider()
                            WorkspaceSwitchRow(
                                title = "底部小白条避让",
                                subtitle = "全面屏手势模式下自动延展应用原底色避让小白条，防遮挡底部按钮",
                                checked = state.gestureBarAvoidance,
                                onCheckedChange = callbacks.onGestureBarAvoidanceChange,
                            )
                            SettingsItemDivider()
                            WorkspaceSwitchRow(
                                title = "三大金刚键自动沉浸收起",
                                subtitle = "经典三键导航模式下自动隐藏导航栏（上滑边缘临时呼出），防遮挡底部按钮",
                                checked = state.autoHideThreeButtonNav,
                                onCheckedChange = callbacks.onAutoHideThreeButtonNavChange,
                            )
                            SettingsItemDivider()
                            WorkspaceSwitchRow(
                                title = "透明显示系统壁纸",
                                subtitle = "关闭则使用防闪屏深色实心底（荣耀 MagicOS 等机型推荐关闭）",
                                checked = state.wallpaperBackground,
                                onCheckedChange = callbacks.onWallpaperBackgroundChange,
                            )
                            SettingsItemDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SettingsActionChipButton(
                                    label = "翻转主副布局",
                                    onClick = callbacks.onFlipLayout,
                                    modifier = Modifier.weight(1f),
                                )
                                SettingsActionChipButton(
                                    label = "自定义固定应用",
                                    onClick = callbacks.onCustomizePinnedApps,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            SettingsItemDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF8B5CF6).copy(alpha = 0.14f))
                                    .border(0.7.dp, Color(0xFFA78BFA).copy(alpha = 0.36f), RoundedCornerShape(10.dp))
                                    .clickable(role = Role.Button, onClick = callbacks.onCustomizeHiddenApps)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VisibilityOff,
                                    contentDescription = null,
                                    tint = Color(0xFFC4B5FD),
                                    modifier = Modifier.size(16.dp),
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "隐私应用隐藏 · 已隐藏 ${state.hiddenAppCount} 项",
                                        color = Color(0xFFEDE9FE),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "隐藏的应用及其分身不会出现在模式一/二应用列表、搜索与侧滑索引中",
                                        color = Color(0xFFDDD6FE).copy(alpha = 0.74f),
                                        fontSize = 10.sp,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = Color(0xFFC4B5FD),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        SettingsGroupCard(
                            title = "主屏键盘与输入适配",
                            icon = Icons.Default.Keyboard,
                            accentColor = Color(0xFF60A5FA),
                        ) {
                            KeyboardModeSettingSection(
                                selectedMode = state.keyboardMode,
                                onSelectMode = callbacks.onKeyboardModeChange,
                            )
                        }
                    }

                    if (showSection(SettingsCategory.MULTITASK)) {
                        SettingsGroupCard(
                            title = "多窗与保活",
                            icon = Icons.Default.GridView,
                            accentColor = Color(0xFFA78BFA),
                        ) {
                            WorkspaceSwitchRow(
                                title = "无限小窗",
                                subtitle = "突破 4 格限制，支持滚动无限收纳副窗",
                                checked = state.infiniteWindows,
                                onCheckedChange = callbacks.onInfiniteWindowsChange,
                            )
                            SettingsItemDivider()
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "同时保活小窗上限",
                                    color = Color.White,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "设为「不限制」后超过 8 个小窗也不再被挂起（闲置副窗仅断流冻结省电，极端低内存自动保护）",
                                    color = Color.White.copy(alpha = 0.68f),
                                    fontSize = 10.5.sp,
                                    lineHeight = 14.sp,
                                )
                                SettingsSegmentedControl(
                                    options = listOf(
                                        8 to "8 个",
                                        12 to "12 个",
                                        16 to "16 个",
                                        0 to "不限制",
                                    ),
                                    selected = if (state.maxLiveSlots <= 0) 0 else state.maxLiveSlots,
                                    onSelect = callbacks.onMaxLiveSlotsChange,
                                )
                            }
                            SettingsItemDivider()
                            WorkspaceSwitchRow(
                                title = "原地交换主副边",
                                subtitle = "关闭则固定主区域位置，仅交换应用画面",
                                checked = state.swapInPlace,
                                onCheckedChange = callbacks.onSwapInPlaceChange,
                            )
                            SettingsItemDivider()
                            WorkspaceSwitchRow(
                                title = "横屏播放自动升顶",
                                subtitle = "主屏触发横屏播放自动升入顶部 16:9 框，退出横屏自动降回主屏并收起",
                                checked = state.autoPromoteLandscape,
                                onCheckedChange = callbacks.onAutoPromoteLandscapeChange,
                            )
                            SettingsItemDivider()
                            WorkspaceSwitchRow(
                                title = "顶屏接收 TV 投屏 (DLNA)",
                                subtitle = state.topCastStatusSummary.ifBlank {
                                    val devName = state.topCastDeviceName.ifBlank { "One Step 顶屏" }
                                    "连 Wi-Fi 时主屏视频 App 点「TV 投屏」选择「$devName」即可直接投放到顶屏硬解播放"
                                },
                                checked = state.topCastDlnaEnabled,
                                onCheckedChange = callbacks.onTopCastDlnaEnabledChange,
                            )
                            if (state.topCastDlnaEnabled) {
                                SettingsItemDivider()
                                WorkspaceSwitchRow(
                                    title = "投屏声音不被主屏打断",
                                    subtitle = "顶屏投屏播放时忽略音频焦点抢占，主屏刷动态或听语音时不自动暂停顶屏视频",
                                    checked = state.topCastIgnoreAudioFocus,
                                    onCheckedChange = callbacks.onTopCastIgnoreAudioFocusChange,
                                )
                            }
                        }
                    }

                    if (showSection(SettingsCategory.PERFORMANCE)) {
                        SettingsGroupCard(
                            title = "性能与兼容兜底",
                            icon = Icons.Default.Speed,
                            accentColor = Color(0xFF34D399),
                        ) {
                            WorkspaceSwitchRow(
                                title = "顶部闲置小窗自动冻结",
                                subtitle = "副窗无交互满 10 秒后切静态图断流省电，点击秒醒；支持单窗右上角锁定常亮",
                                checked = state.autoFreezeTopSlots,
                                onCheckedChange = callbacks.onAutoFreezeTopSlotsChange,
                            )
                            SettingsItemDivider()
                            WorkspaceSwitchRow(
                                title = "工作区内锁定高刷",
                                subtitle = "进入工作区时临时锁定最高刷新率（防 ColorOS 等 ROM 看视频/切微信降 60Hz），退后台自动还原省电",
                                checked = state.forceHighRefreshRate,
                                onCheckedChange = callbacks.onForceHighRefreshRateChange,
                            )
                            SettingsItemDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFF59E0B).copy(alpha = 0.14f))
                                    .border(0.7.dp, Color(0xFFFBBF24).copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                    .clickable(role = Role.Button, onClick = callbacks.onCustomizeNativeDirectApps)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = null,
                                    tint = Color(0xFFFBBF24),
                                    modifier = Modifier.size(16.dp),
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "原生屏直出名单 · 已选 ${state.nativeDirectAppCount} 项",
                                        color = Color(0xFFFDE68A),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "支付、银行、相机或防截屏跑车接单应用直接走物理主屏",
                                        color = Color(0xFFFDE68A).copy(alpha = 0.72f),
                                        fontSize = 10.sp,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = Color(0xFFFBBF24),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    if (showSection(SettingsCategory.GESTURE)) {
                        SettingsGroupCard(
                            title = "侧滑呼出与手势",
                            icon = Icons.Default.TouchApp,
                            accentColor = Color(0xFF60A5FA),
                        ) {
                            WorkspaceSwitchRow(
                                title = "一步快捷触发（侧边滑出）",
                                subtitle = "从屏幕边缘浮条向内侧滑呼出 One Step，长按浮条可上下拖动调位",
                                checked = state.cornerTriggerEnabled,
                                onCheckedChange = callbacks.onCornerTriggerEnabledChange,
                            )
                            AnimatedVisibility(visible = state.cornerTriggerEnabled) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 8.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color.White.copy(alpha = 0.04f))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    SettingsSegmentedControl(
                                        options = listOf(
                                            CornerTriggerPosition.TOP_RIGHT to "右侧边",
                                            CornerTriggerPosition.TOP_LEFT to "左侧边",
                                            CornerTriggerPosition.BOTH to "双侧边",
                                        ),
                                        selected = state.cornerTriggerPosition,
                                        onSelect = callbacks.onCornerTriggerPositionChange,
                                    )
                                    WorkspaceSwitchRow(
                                        title = "顺带接管当前应用",
                                        subtitle = "侧滑进入时自动将正在使用的前台应用拉入主窗口",
                                        checked = state.cornerTriggerCaptureApp,
                                        onCheckedChange = callbacks.onCornerTriggerCaptureAppChange,
                                    )
                                    WorkspaceSwitchRow(
                                        title = "横屏时自动暂停热区",
                                        subtitle = "看视频或玩横屏游戏时防误触",
                                        checked = state.cornerTriggerPauseLandscape,
                                        onCheckedChange = callbacks.onCornerTriggerPauseLandscapeChange,
                                    )
                                }
                            }
                            SettingsItemDivider()
                            WorkspaceSwitchRow(
                                title = "全局侧滑索引",
                                subtitle = "边缘上下滑动或轻按呼出曲线索引，自动避让系统返回手势",
                                checked = state.edgeIndexEnabled,
                                onCheckedChange = callbacks.onEdgeIndexEnabledChange,
                            )
                            AnimatedVisibility(visible = state.edgeIndexEnabled) {
                                Box(modifier = Modifier.padding(top = 6.dp)) {
                                    SettingsSegmentedControl(
                                        options = listOf(
                                            SidebarSide.LEFT to "左侧触发",
                                            SidebarSide.RIGHT to "右侧触发",
                                        ),
                                        selected = state.edgeIndexSide,
                                        onSelect = callbacks.onEdgeIndexSideChange,
                                    )
                                }
                            }
                        }
                    }

                    if (showSection(SettingsCategory.TOOLS)) {
                        SettingsGroupCard(
                            title = "工作区管理与诊断",
                            icon = Icons.Default.Build,
                            accentColor = Color(0xFFF87171),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (confirmClearSlots) Color(0xFFDC2626).copy(alpha = 0.88f)
                                        else Color(0xFFEF4444).copy(alpha = 0.18f),
                                    )
                                    .border(
                                        0.7.dp,
                                        if (confirmClearSlots) Color(0xFFFCA5A5) else Color(0xFFEF4444).copy(alpha = 0.35f),
                                        RoundedCornerShape(10.dp),
                                    )
                                    .clickable(role = Role.Button) {
                                        if (confirmClearSlots) {
                                            confirmClearSlots = false
                                            callbacks.onClearAllSlots()
                                        } else {
                                            confirmClearSlots = true
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteSweep,
                                    contentDescription = null,
                                    tint = if (confirmClearSlots) Color.White else Color(0xFFFCA5A5),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = if (confirmClearSlots) "  再次点击确认清空全部窗口" else "  清空全部运行窗口",
                                    color = if (confirmClearSlots) Color.White else Color(0xFFFCA5A5),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }

                            SettingsItemDivider()

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Button) { diagnosticsExpanded = !diagnosticsExpanded }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "问题诊断与日志抓拍",
                                        color = Color.White,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = if (state.diagnosticLogEnabled) {
                                            "记录中 · 已留存 ${state.diagnosticSnapshotCount} 份现场快照"
                                        } else {
                                            "遇到异常时展开开启，支持连按3次音量下键抓拍"
                                        },
                                        color = Color.White.copy(alpha = 0.65f),
                                        fontSize = 10.5.sp,
                                    )
                                }
                                Icon(
                                    imageVector = if (diagnosticsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                    contentDescription = if (diagnosticsExpanded) "收起诊断选项" else "展开诊断选项",
                                    tint = Color.White.copy(alpha = 0.72f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            AnimatedVisibility(visible = diagnosticsExpanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    WorkspaceSwitchRow(
                                        title = "启用诊断日志落盘",
                                        subtitle = "开启后双文件轮转落盘触控与注入记录，并显示悬浮抓拍按钮",
                                        checked = state.diagnosticLogEnabled,
                                        onCheckedChange = callbacks.onDiagnosticLogEnabledChange,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 38.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color(0xFF3B82F6).copy(alpha = if (state.diagnosticBusy) 0.35f else 0.85f))
                                                .clickable(enabled = !state.diagnosticBusy, role = Role.Button, onClick = callbacks.onExportAndShareLogs)
                                                .padding(vertical = 7.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = if (state.diagnosticBusy) "处理中…" else "导出并分享 .zip",
                                                color = Color.White,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                        SettingsActionChipButton(
                                            label = "另存到本地",
                                            enabled = !state.diagnosticBusy,
                                            onClick = callbacks.onSaveLogsToDevice,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        SettingsActionChipButton(
                                            label = "复制诊断摘要",
                                            enabled = !state.diagnosticBusy,
                                            onClick = callbacks.onCopyDiagnosticSummary,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 38.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(
                                                    if (confirmClearLogs) Color(0xFFDC2626).copy(alpha = 0.85f)
                                                    else Color(0xFFEF4444).copy(alpha = 0.20f),
                                                )
                                                .clickable(enabled = !state.diagnosticBusy, role = Role.Button) {
                                                    if (confirmClearLogs) {
                                                        confirmClearLogs = false
                                                        callbacks.onClearDiagnosticLogs()
                                                    } else {
                                                        confirmClearLogs = true
                                                    }
                                                }
                                                .padding(vertical = 7.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = if (confirmClearLogs) "确认清空记录" else "清空记录",
                                                color = if (confirmClearLogs) Color.White else Color(0xFFFCA5A5),
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (showSection(SettingsCategory.ABOUT)) {
                        SettingsGroupCard(
                            title = "软件更新与交流群",
                            icon = Icons.Default.SystemUpdateAlt,
                            accentColor = Color(0xFF38BDF8),
                        ) {
                            // ---- GitHub 最新版本检测 ----
                            val versionLabel = state.appVersionName.trim().let {
                                if (it.isEmpty()) "" else if (it.startsWith("v", ignoreCase = true)) it else "v$it"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "检测 GitHub 最新版本",
                                            color = Color.White,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (versionLabel.isNotEmpty()) {
                                            Text(
                                                text = versionLabel,
                                                color = Color(0xFF7DD3FC),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(Color(0xFF38BDF8).copy(alpha = 0.16f))
                                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                    val statusText = when (val u = state.updateState) {
                                        AppUpdateUiState.Idle -> "从 GitHub Releases 检查 One Step 正式更新"
                                        AppUpdateUiState.Checking -> "正在连接 GitHub 获取最新版本信息…"
                                        is AppUpdateUiState.UpToDate -> "当前已是最新版本（${u.latestVersion}）"
                                        is AppUpdateUiState.UpdateAvailable -> {
                                            val datePart = u.release.publishedDate.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
                                            val sizePart = formatApkFileSize(u.release.apkSizeBytes).takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
                                            "发现新版本 ${u.release.tagName}$datePart$sizePart"
                                        }
                                        is AppUpdateUiState.Error -> u.message
                                    }
                                    val statusColor = when (state.updateState) {
                                        is AppUpdateUiState.UpToDate -> Color(0xFF6EE7B7)
                                        is AppUpdateUiState.UpdateAvailable -> Color(0xFF7DD3FC)
                                        is AppUpdateUiState.Error -> Color(0xFFFCA5A5)
                                        else -> Color.White.copy(alpha = 0.65f)
                                    }
                                    Text(
                                        text = statusText,
                                        color = statusColor,
                                        fontSize = 10.5.sp,
                                    )
                                }
                            }

                            when (val u = state.updateState) {
                                is AppUpdateUiState.UpdateAvailable -> {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xFF0EA5E9).copy(alpha = 0.12f))
                                            .border(0.7.dp, Color(0xFF38BDF8).copy(alpha = 0.34f), RoundedCornerShape(10.dp))
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (u.release.notes.isNotBlank()) {
                                            Text(
                                                text = u.release.notes,
                                                color = Color.White.copy(alpha = 0.86f),
                                                fontSize = 11.sp,
                                                lineHeight = 16.sp,
                                                maxLines = 7,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            val primaryUrl = u.release.apkDownloadUrl ?: u.release.htmlUrl
                                            val primaryLabel = if (u.release.apkDownloadUrl != null) "浏览器下载 APK" else "前往下载更新"
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 38.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(Color(0xFF0284C7))
                                                    .clickable(role = Role.Button) { callbacks.onOpenReleaseUrl(primaryUrl) }
                                                    .padding(vertical = 7.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = primaryLabel,
                                                    color = Color.White,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                            SettingsActionChipButton(
                                                label = "GitHub 项目主页",
                                                onClick = { callbacks.onOpenReleaseUrl(GITHUB_REPO_HOME_URL) },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                                else -> {
                                    val checking = state.updateState == AppUpdateUiState.Checking
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 38.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color(0xFF0284C7).copy(alpha = if (checking) 0.42f else 0.88f))
                                                .clickable(enabled = !checking, role = Role.Button, onClick = callbacks.onCheckAppUpdate)
                                                .padding(vertical = 7.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                if (checking) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(13.dp),
                                                        color = Color.White,
                                                        strokeWidth = 1.8.dp,
                                                    )
                                                }
                                                Text(
                                                    text = when (state.updateState) {
                                                        AppUpdateUiState.Checking -> "正在检测…"
                                                        is AppUpdateUiState.Error -> "重试检测"
                                                        is AppUpdateUiState.UpToDate -> "重新检测"
                                                        else -> "检查更新"
                                                    },
                                                    color = Color.White,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                        SettingsActionChipButton(
                                            label = "GitHub 项目主页",
                                            onClick = { callbacks.onOpenReleaseUrl(GITHUB_REPO_HOME_URL) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }

                            SettingsItemDivider()

                            // ---- QQ 交流群引导（1139672822） ----
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF3B82F6).copy(alpha = 0.14f))
                                    .border(0.7.dp, Color(0xFF60A5FA).copy(alpha = 0.36f), RoundedCornerShape(12.dp))
                                    .padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(role = Role.Button, onClick = callbacks.onJoinQqGroup),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(Color(0xFF3B82F6).copy(alpha = 0.24f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Groups,
                                            contentDescription = null,
                                            tint = Color(0xFF93C5FD),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = "加入 One Step 交流 QQ 群",
                                            color = Color.White,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = "群号 ${state.qqGroupNumber} · 反馈问题、交流多窗玩法与尝鲜测试",
                                            color = Color(0xFFBFDBFE).copy(alpha = 0.85f),
                                            fontSize = 10.5.sp,
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = Color(0xFF93C5FD),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 36.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(Color(0xFF2563EB))
                                            .clickable(role = Role.Button, onClick = callbacks.onJoinQqGroup)
                                            .padding(vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "打开 QQ 群界面",
                                            color = Color.White,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 36.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(Color.White.copy(alpha = 0.10f))
                                            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(9.dp))
                                            .clickable(role = Role.Button, onClick = callbacks.onCopyQqGroupNumber)
                                            .padding(vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ContentCopy,
                                                contentDescription = null,
                                                tint = Color.White.copy(alpha = 0.88f),
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Text(
                                                text = "复制群号",
                                                color = Color.White.copy(alpha = 0.94f),
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    icon: ImageVector,
    accentColor: Color,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.055f))
            .border(0.7.dp, Color.White.copy(alpha = 0.11f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(accentColor.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(15.dp),
                )
            }
            Text(
                text = title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        content()
    }
}

@Composable
private fun SettingsItemDivider() {
    HorizontalDivider(
        color = Color.White.copy(alpha = 0.07f),
        thickness = 0.5.dp,
    )
}

@Composable
private fun SettingsActionChipButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = if (enabled) 0.10f else 0.05f))
            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = if (enabled) 0.94f else 0.45f),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun <T> SettingsSegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.28f))
            .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (value, label) ->
            val active = selected == value
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) Color(0xFF3B82F6) else Color.Transparent)
                    .clickable(role = Role.RadioButton) { onSelect(value) }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (active) Color.White else Color.White.copy(alpha = 0.72f),
                    fontSize = 11.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun WorkspaceSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = Color.White.copy(alpha = 0.68f), fontSize = 10.5.sp, lineHeight = 14.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Color(0xFF3B82F6),
                uncheckedThumbColor = Color.White.copy(alpha = 0.8f),
                uncheckedTrackColor = Color.White.copy(alpha = 0.16f),
                uncheckedBorderColor = Color.White.copy(alpha = 0.24f),
            ),
        )
    }
}

@Composable
internal fun OneStepPinAppsDialog(
    allApps: List<InstalledLauncherApp>,
    initialPinned: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    titlePrefix: String = "自定义固定应用",
    subtitle: String? = null,
    usePackageNameKey: Boolean = false,
    headerIcon: ImageVector = Icons.Default.PushPin,
    accentColor: Color = Color(0xFF60A5FA),
    sortSelectedFirst: Boolean = false,
) {
    val selectedMap = remember(initialPinned) {
        mutableStateMapOf<String, Int>().apply {
            initialPinned.forEachIndexed { index, key -> put(key, index) }
        }
    }
    var nextOrderSeq by remember(initialPinned) { mutableIntStateOf(initialPinned.size) }
    var filter by rememberSaveable { mutableStateOf("") }
    val initialSelectedSet = remember(initialPinned) { initialPinned.toSet() }
    val shown = remember(allApps, filter, sortSelectedFirst, initialSelectedSet, usePackageNameKey) {
        val q = filter.trim()
        val filtered = if (q.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.label.contains(q, ignoreCase = true) ||
                    it.pinyinFull.contains(q, ignoreCase = true) ||
                    it.pinyinInitials.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
        }
        if (sortSelectedFirst && initialSelectedSet.isNotEmpty()) {
            filtered.sortedByDescending { app ->
                val k = if (usePackageNameKey) app.packageName else app.appKey
                k in initialSelectedSet
            }
        } else {
            filtered
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .systemBarsPadding()
            .displayCutoutPadding()
            .imePadding()
            .padding(horizontal = 14.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        val shape = remember { RoundedCornerShape(20.dp) }
        DeskLiquidGlassBox(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.86f)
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
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = headerIcon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "$titlePrefix（已选 ${selectedMap.size} 项）",
                            color = Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (sortSelectedFirst && selectedMap.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 38.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.White.copy(alpha = 0.08f))
                                    .clickable(role = Role.Button) { selectedMap.clear() }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("清空", color = Color.White.copy(alpha = 0.84f), fontSize = 11.5.sp)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.12f))
                                .clickable(role = Role.Button, onClick = onDismiss)
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("取消", color = Color.White, fontSize = 11.5.sp)
                        }
                        Box(
                            modifier = Modifier
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF3B82F6))
                                .clickable(role = Role.Button) {
                                    val ordered = selectedMap.entries.sortedBy { it.value }.map { it.key }
                                    onSave(ordered)
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("完成", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }

                BasicTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 12.5.sp),
                    cursorBrush = SolidColor(Color.White),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    decorationBox = { inner ->
                        if (filter.isEmpty()) {
                            Text("搜索应用名称…", color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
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
                    items(
                        items = shown,
                        key = { "pin-${it.uniqueUiKey}" },
                        contentType = { "pin-app" },
                    ) { app ->
                        val itemKey = if (usePackageNameKey) app.packageName else app.appKey
                        val checked = selectedMap.containsKey(itemKey)
                        val cardShape = remember { RoundedCornerShape(12.dp) }
                        Row(
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(cardShape)
                                .background(
                                    if (checked) accentColor.copy(alpha = 0.24f)
                                    else Color.White.copy(alpha = 0.06f),
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (checked) accentColor else Color.White.copy(alpha = 0.12f),
                                    shape = cardShape,
                                )
                                .toggleable(
                                    value = checked,
                                    role = Role.Checkbox,
                                    onValueChange = { nextChecked ->
                                        if (nextChecked) {
                                            selectedMap[itemKey] = nextOrderSeq++
                                        } else {
                                            selectedMap.remove(itemKey)
                                        }
                                    },
                                )
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val pinIconBmp = rememberAppIcon(app.packageName, app.activityName, app.userId)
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
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (checked) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = accentColor,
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

@Preview(name = "Options Phone", widthDp = 390, heightDp = 844, showBackground = true, backgroundColor = 0xFF090F1D)
@Preview(name = "Options Tablet Large Font", widthDp = 960, heightDp = 600, fontScale = 1.3f, showBackground = true, backgroundColor = 0xFF090F1D)
@Composable
private fun WorkspaceOptionsSheetPreview() {
    MaterialTheme(colorScheme = darkColorScheme()) {
        OneStepWorkspaceOptionsSheet(
            state = WorkspaceOptionsUiState(
                infiniteWindows = true,
                swapInPlace = false,
                edgeIndexEnabled = true,
                edgeIndexSide = SidebarSide.RIGHT,
                cornerTriggerEnabled = true,
                shizukuStatus = ShizukuStatus.READY,
                diagnosticLogEnabled = true,
                diagnosticSnapshotCount = 3,
            ),
            callbacks = WorkspaceOptionsCallbacks(
                onInfiniteWindowsChange = {},
                onSwapInPlaceChange = {},
                onEdgeIndexEnabledChange = {},
                onEdgeIndexSideChange = {},
                onRequestShizuku = {},
                onFlipLayout = {},
                onCustomizePinnedApps = {},
                onClearAllSlots = {},
                onDismiss = {},
            ),
        )
    }
}
