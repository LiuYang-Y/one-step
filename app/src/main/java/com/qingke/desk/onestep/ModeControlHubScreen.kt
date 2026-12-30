package com.qingke.desk.onestep

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingke.desk.core.data.CornerTriggerPosition
import com.qingke.desk.core.data.OneStepWorkspaceMode
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.shell.Mode2ComboPreset

/**
 * One Step 模式选择与控制中心：
 * - 首次启动或处于「模式二」时，打开桌面图标直达本页；
 * - 清晰切换「模式一 · 经典工作台」与「模式二 · 渐进平铺多窗」，并一站式完成通道/悬浮窗授权、侧边浮条参数与返回桌面待命。
 */
@Composable
internal fun ModeControlHubScreen(
    selectedMode: OneStepWorkspaceMode,
    shizukuStatus: ShizukuStatus,
    hasOverlayPermission: Boolean,
    cornerTriggerPosition: CornerTriggerPosition,
    mode1SkipHub: Boolean,
    mode2MaxPanes: Int,
    mode2AutoReplaceOldest: Boolean,
    mode2DesktopInterceptEnabled: Boolean,
    mode2DesktopWhitelistCount: Int,
    hiddenAppCount: Int,
    savedMode2Presets: List<Mode2ComboPreset>,
    suspendedSessionLabels: List<String>,
    onSelectMode: (OneStepWorkspaceMode) -> Unit,
    onOpenShizukuGuide: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onCornerTriggerPositionChange: (CornerTriggerPosition) -> Unit,
    onMode1SkipHubChange: (Boolean) -> Unit,
    onMode2MaxPanesChange: (Int) -> Unit,
    onMode2AutoReplaceOldestChange: (Boolean) -> Unit,
    onMode2DesktopInterceptEnabledChange: (Boolean) -> Unit,
    onOpenDesktopWhitelistPicker: () -> Unit,
    onLaunchMode2Preset: (Mode2ComboPreset) -> Unit,
    onOpenPinnedAppsPicker: () -> Unit,
    onOpenHiddenAppsPicker: () -> Unit,
    onOpenFullSettings: () -> Unit,
    onResumeSuspendedSession: () -> Unit,
    onConfirmEnterSelectedMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val scrollState = rememberScrollState()
    val shizukuReady = shizukuStatus == ShizukuStatus.READY

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF090F1D))
            .statusBarsPadding()
            .displayCutoutPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // ---- 顶部标题与设置入口 ----
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "One Step",
                            color = scheme.onSurface,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "选择你的多任务使用模式",
                            color = scheme.onSurfaceVariant,
                            fontSize = 12.5.sp,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = scheme.surfaceContainerHigh,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button, onClick = onOpenFullSettings),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "完整设置",
                                tint = scheme.onSurface,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "完整设置",
                                color = scheme.onSurface,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }

                // ---- 运行通道与悬浮窗状态条 ----
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatusChipButton(
                        title = "托管通道",
                        statusText = if (shizukuReady) "已就绪" else "需授权",
                        ready = shizukuReady,
                        onClick = onOpenShizukuGuide,
                        modifier = Modifier.weight(1f),
                    )
                    StatusChipButton(
                        title = "侧边悬浮条",
                        statusText = if (hasOverlayPermission) "已授权" else "去开启",
                        ready = hasOverlayPermission,
                        onClick = onRequestOverlayPermission,
                        modifier = Modifier.weight(1f),
                    )
                }

                // ---- 恢复后台挂起的模式二会话 ----
                if (suspendedSessionLabels.isNotEmpty()) {
                    val summary = suspendedSessionLabels.take(4).joinToString(" · ")
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = scheme.primaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, scheme.primary.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                            .clickable(role = Role.Button, onClick = onResumeSuspendedSession),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(scheme.primary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        tint = scheme.onPrimary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "恢复上次 ${suspendedSessionLabels.size} 窗多任务",
                                        color = scheme.onPrimaryContainer,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = summary,
                                        color = scheme.onPrimaryContainer.copy(alpha = 0.78f),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                tint = scheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                // ---- 模式选择双卡 ----
                ModeOptionCard(
                    title = "模式一 · 经典工作台",
                    subtitle = "常驻左侧/顶部收纳主区、顶屏播放与主窗口，适合固定多任务台面",
                    badge = "经典",
                    isSelected = selectedMode == OneStepWorkspaceMode.CLASSIC_WORKBENCH,
                    isModeTwoIllustration = false,
                    onClick = { onSelectMode(OneStepWorkspaceMode.CLASSIC_WORKBENCH) },
                )

                ModeOptionCard(
                    title = "模式二 · 渐进平铺多窗",
                    subtitle = "回桌面贴边待命；上下滑小白条触发全局索引一步双窗，继续侧滑自动生长多窗，长按图标拖动互换或套用 Win11 布局",
                    badge = "推荐",
                    isSelected = selectedMode == OneStepWorkspaceMode.PROGRESSIVE_TILING,
                    isModeTwoIllustration = true,
                    onClick = { onSelectMode(OneStepWorkspaceMode.PROGRESSIVE_TILING) },
                )

                // ---- 模式二已保存多窗组合快捷启动条 ----
                if (selectedMode == OneStepWorkspaceMode.PROGRESSIVE_TILING && savedMode2Presets.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.Default.Bookmarks, null, tint = scheme.primary, modifier = Modifier.size(14.dp))
                            Text(
                                text = "一键启动已保存多窗组合",
                                color = scheme.onSurfaceVariant,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            savedMode2Presets.forEach { preset ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = scheme.surfaceContainerHigh,
                                    modifier = Modifier
                                        .border(0.8.dp, scheme.primary.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(role = Role.Button) { onLaunchMode2Preset(preset) },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(Icons.Default.PlayArrow, null, tint = scheme.primary, modifier = Modifier.size(14.dp))
                                        Text(
                                            text = "${preset.name} (${preset.appKeys.size}窗)",
                                            color = scheme.onSurface,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // ---- 所选模式快捷配置 ----
                if (selectedMode == OneStepWorkspaceMode.PROGRESSIVE_TILING) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = scheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.8.dp, scheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(16.dp)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Layers,
                                    contentDescription = null,
                                    tint = scheme.primary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "模式二快捷配置",
                                    color = scheme.onSurface,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }

                            // 侧边浮条位置
                            HubSegmentRow(
                                label = "侧边呼出条位置",
                                options = listOf(
                                    CornerTriggerPosition.TOP_LEFT to "左侧",
                                    CornerTriggerPosition.TOP_RIGHT to "右侧",
                                    CornerTriggerPosition.BOTH to "双侧",
                                ),
                                selected = cornerTriggerPosition,
                                onSelect = onCornerTriggerPositionChange,
                            )

                            // 同屏窗口上限（与模式一一致：4 / 8 / 无限制）
                            HubSegmentRow(
                                label = "同屏窗口数量上限",
                                options = listOf(4 to "最多 4 窗", 8 to "最多 8 窗", 0 to "不限制"),
                                selected = mode2MaxPanes,
                                onSelect = onMode2MaxPanesChange,
                            )

                            // 满窗溢出策略
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "满窗时自动替换最久未操作窗口",
                                        color = scheme.onSurface,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "关闭后满窗会提示你点选要替换的窗格",
                                        color = scheme.onSurfaceVariant,
                                        fontSize = 10.5.sp,
                                    )
                                }
                                Switch(
                                    checked = mode2AutoReplaceOldest,
                                    onCheckedChange = onMode2AutoReplaceOldestChange,
                                    colors = SwitchDefaults.colors(checkedThumbColor = scheme.onPrimary),
                                )
                            }

                            // 侧滑抽屉置顶应用
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(scheme.surfaceContainerHigh)
                                    .clickable(role = Role.Button, onClick = onOpenPinnedAppsPicker)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "自定义优先排序应用",
                                        color = scheme.onSurface,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "在全局 A–Z 侧滑索引同字母组内优先排在前列",
                                        color = scheme.onSurfaceVariant,
                                        fontSize = 10.5.sp,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = null,
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }

                            // 隐私应用隐藏（模式一与模式二共用）
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF8B5CF6).copy(alpha = 0.14f))
                                    .border(0.7.dp, Color(0xFFA78BFA).copy(alpha = 0.36f), RoundedCornerShape(10.dp))
                                    .clickable(role = Role.Button, onClick = onOpenHiddenAppsPicker)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.VisibilityOff,
                                        contentDescription = null,
                                        tint = Color(0xFFC4B5FD),
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "隐私应用隐藏（已隐藏 $hiddenAppCount 项）",
                                            color = scheme.onSurface,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Text(
                                            text = "隐藏指定应用及其分身，不在模式一/二列表、搜索与侧滑索引中显示",
                                            color = scheme.onSurfaceVariant,
                                            fontSize = 10.5.sp,
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = null,
                                    tint = Color(0xFFC4B5FD),
                                    modifier = Modifier.size(16.dp),
                                )
                            }

                            // 实验性：桌面点击白名单图标自动接管
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "桌面点击图标自动接管（实验性）",
                                        color = scheme.onSurface,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "在桌面点击白名单图标时自动进入模式二，强制跳过支付/银行/相机直出名单",
                                        color = scheme.onSurfaceVariant,
                                        fontSize = 10.5.sp,
                                    )
                                }
                                Switch(
                                    checked = mode2DesktopInterceptEnabled,
                                    onCheckedChange = onMode2DesktopInterceptEnabledChange,
                                    colors = SwitchDefaults.colors(checkedThumbColor = scheme.onPrimary),
                                )
                            }

                            if (mode2DesktopInterceptEnabled) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(scheme.surfaceContainerHigh)
                                        .clickable(role = Role.Button, onClick = onOpenDesktopWhitelistPicker)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "管理桌面接管白名单（已选 $mode2DesktopWhitelistCount 项）",
                                            color = scheme.onSurface,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Text(
                                            text = if (mode2DesktopWhitelistCount == 0) {
                                                "请至少勾选 1 个应用才会生效"
                                            } else {
                                                "仅对勾选应用生效，弹射回原生后 4 秒内不重复拦截"
                                            },
                                            color = scheme.onSurfaceVariant,
                                            fontSize = 10.5.sp,
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = null,
                                        tint = scheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(scheme.surfaceContainerLow)
                                .clickable(role = Role.Checkbox) { onMode1SkipHubChange(!mode1SkipHub) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = mode1SkipHub,
                                onCheckedChange = onMode1SkipHubChange,
                                colors = CheckboxDefaults.colors(checkedColor = scheme.primary),
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(
                                    text = "下次点击桌面图标直接进入工作台",
                                    color = scheme.onSurface,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = "随时可在工作台设置中切回模式二或打开本控制中心",
                                    color = scheme.onSurfaceVariant,
                                    fontSize = 10.5.sp,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF8B5CF6).copy(alpha = 0.14f))
                                .border(0.7.dp, Color(0xFFA78BFA).copy(alpha = 0.36f), RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button, onClick = onOpenHiddenAppsPicker)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VisibilityOff,
                                    contentDescription = null,
                                    tint = Color(0xFFC4B5FD),
                                    modifier = Modifier.size(16.dp),
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "隐私应用隐藏（已隐藏 $hiddenAppCount 项）",
                                        color = scheme.onSurface,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "模式一与模式二共用隐藏名单，支持主应用与分身独立隐藏",
                                        color = scheme.onSurfaceVariant,
                                        fontSize = 10.5.sp,
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                tint = Color(0xFFC4B5FD),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // ---- 底部主动作区（拇指可达区） ----
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF090F1D))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val primaryCtaLabel = when {
                    selectedMode == OneStepWorkspaceMode.CLASSIC_WORKBENCH -> "进入模式一工作台"
                    !hasOverlayPermission -> "授予悬浮窗权限并启用模式二"
                    else -> "启用模式二并回到桌面"
                }
                Button(
                    onClick = {
                        if (selectedMode == OneStepWorkspaceMode.PROGRESSIVE_TILING && !hasOverlayPermission) {
                            onRequestOverlayPermission()
                        } else {
                            onConfirmEnterSelectedMode()
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.primary,
                        contentColor = scheme.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text(
                        text = primaryCtaLabel,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (selectedMode == OneStepWorkspaceMode.PROGRESSIVE_TILING) {
                    Text(
                        text = "提示：回到桌面或在微信等任意原生应用内，从侧边浅蓝浮条向内滑动即可一步分屏",
                        color = scheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusChipButton(
    title: String,
    statusText: String,
    ready: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val tint = if (ready) Color(0xFF4ADE80) else Color(0xFFFBBF24)
    val bg = if (ready) Color(0xFF10241D) else Color(0xFF281F0E)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(0.8.dp, tint.copy(alpha = 0.42f), RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (ready) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                color = scheme.onSurfaceVariant,
                fontSize = 10.5.sp,
            )
            Text(
                text = statusText,
                color = tint,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun ModeOptionCard(
    title: String,
    subtitle: String,
    badge: String,
    isSelected: Boolean,
    isModeTwoIllustration: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val cardShape = RoundedCornerShape(18.dp)
    val borderColor = if (isSelected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.45f)
    val bgColor = if (isSelected) scheme.primaryContainer.copy(alpha = 0.24f) else scheme.surfaceContainerLow

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(bgColor)
            .border(if (isSelected) 1.6.dp else 0.8.dp, borderColor, cardShape)
            .semantics {
                role = Role.RadioButton
                selected = isSelected
                contentDescription = "$title，$subtitle"
            }
            .clickable(onClick = onClick)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModeWireframePreview(
            isModeTwo = isModeTwoIllustration,
            accent = if (isSelected) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.65f),
            modifier = Modifier.size(width = 58.dp, height = 92.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    color = scheme.onSurface,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = badge,
                    color = if (isSelected) scheme.onPrimary else scheme.primary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isSelected) scheme.primary else scheme.primaryContainer.copy(alpha = 0.55f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
                Spacer(modifier = Modifier.weight(1f))
                if (isSelected) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(scheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "已选中",
                            tint = scheme.onPrimary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
            Text(
                text = subtitle,
                color = scheme.onSurfaceVariant,
                fontSize = 11.5.sp,
                lineHeight = 16.5.sp,
            )
        }
    }
}

@Composable
private fun ModeWireframePreview(
    isModeTwo: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val stroke = 1.4.dp.toPx()
        val r = 8.dp.toPx()
        val pad = 4.dp.toPx()
        val gap = 3.dp.toPx()

        drawRoundRect(
            color = Color(0xFF0E1729),
            cornerRadius = CornerRadius(r, r),
        )
        drawRoundRect(
            color = accent.copy(alpha = 0.72f),
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = stroke),
        )

        val innerW = size.width - pad * 2
        val innerH = size.height - pad * 2
        if (!isModeTwo) {
            // 模式一示意图：左侧 3 收纳格 + 右侧主大窗
            val railW = innerW * 0.28f
            val cellH = (innerH - gap * 2) / 3f
            for (i in 0 until 3) {
                drawRoundRect(
                    color = accent.copy(alpha = 0.25f),
                    topLeft = Offset(pad, pad + i * (cellH + gap)),
                    size = Size(railW, cellH),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                )
            }
            drawRoundRect(
                color = accent.copy(alpha = 0.45f),
                topLeft = Offset(pad + railW + gap, pad),
                size = Size(innerW - railW - gap, innerH),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
        } else {
            // 模式二示意图：上 1 横窗 + 下 2 竖窗（图 4）+ 右侧侧滑浮条
            val topH = innerH * 0.40f
            val botTop = pad + topH + gap
            val botH = innerH - topH - gap
            val halfW = (innerW - gap) / 2f
            drawRoundRect(
                color = accent.copy(alpha = 0.48f),
                topLeft = Offset(pad, pad),
                size = Size(innerW, topH),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
            drawRoundRect(
                color = accent.copy(alpha = 0.32f),
                topLeft = Offset(pad, botTop),
                size = Size(halfW, botH),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
            drawRoundRect(
                color = accent.copy(alpha = 0.32f),
                topLeft = Offset(pad + halfW + gap, botTop),
                size = Size(halfW, botH),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
            // 右侧浅蓝侧滑浮条示意
            drawRoundRect(
                color = Color(0xFF93C5FD),
                topLeft = Offset(size.width - 3.dp.toPx(), size.height * 0.32f),
                size = Size(2.2.dp.toPx(), size.height * 0.26f),
                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
            )
        }
    }
}

@Composable
private fun <T> HubSegmentRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            color = scheme.onSurfaceVariant,
            fontSize = 11.5.sp,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (value, text) ->
                val active = value == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) scheme.primary else scheme.surfaceContainerHigh)
                        .clickable(role = Role.RadioButton) { onSelect(value) }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = text,
                        color = if (active) scheme.onPrimary else scheme.onSurface,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}
