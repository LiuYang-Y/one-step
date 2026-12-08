package com.qingke.desk.shell

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.qingke.desk.core.data.CornerTriggerPosition
import com.qingke.desk.core.data.SidebarSide
import com.qingke.desk.core.ui.DeskLiquidGlassBox
import com.qingke.desk.hosting.ShizukuGate
import com.qingke.desk.hosting.ShizukuStatus

@Composable
internal fun OneStepWorkspaceOptionsSheet(
    infiniteWindows: Boolean,
    onInfiniteWindowsChange: (Boolean) -> Unit,
    swapInPlace: Boolean,
    onSwapInPlaceChange: (Boolean) -> Unit,
    autoPromoteLandscape: Boolean = true,
    onAutoPromoteLandscapeChange: (Boolean) -> Unit = {},
    edgeIndexEnabled: Boolean,
    onEdgeIndexEnabledChange: (Boolean) -> Unit,
    edgeIndexSide: SidebarSide,
    onEdgeIndexSideChange: (SidebarSide) -> Unit,
    cornerTriggerEnabled: Boolean = false,
    onCornerTriggerEnabledChange: (Boolean) -> Unit = {},
    cornerTriggerPosition: CornerTriggerPosition = CornerTriggerPosition.TOP_RIGHT,
    onCornerTriggerPositionChange: (CornerTriggerPosition) -> Unit = {},
    cornerTriggerCaptureApp: Boolean = true,
    onCornerTriggerCaptureAppChange: (Boolean) -> Unit = {},
    cornerTriggerPauseLandscape: Boolean = true,
    onCornerTriggerPauseLandscapeChange: (Boolean) -> Unit = {},
    shizukuStatus: ShizukuStatus,
    onRequestShizuku: () -> Unit,
    onFlipLayout: () -> Unit,
    onCustomizePinnedApps: () -> Unit,
    onClearAllSlots: () -> Unit,
    diagnosticLogEnabled: Boolean = false,
    onDiagnosticLogEnabledChange: (Boolean) -> Unit = {},
    diagnosticSnapshotCount: Int = 0,
    diagnosticBusy: Boolean = false,
    onExportAndShareLogs: () -> Unit = {},
    onSaveLogsToDevice: () -> Unit = {},
    onCopyDiagnosticSummary: () -> Unit = {},
    onClearDiagnosticLogs: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(16.dp)
        DeskLiquidGlassBox(
            modifier = Modifier
                .width(340.dp)
                .shadow(16.dp, shape)
                .border(1.dp, Color.White.copy(alpha = 0.22f), shape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            shape = shape,
            cornerRadius = 16.dp,
            tintColor = Color(0xFF0C1424),
            tintAlpha = 0.96f,
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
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
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("横屏播放自动升顶", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("主屏触发横屏播放自动升入顶部 16:9 框，退出横屏自动降回主屏并折叠", color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                    }
                    Switch(checked = autoPromoteLandscape, onCheckedChange = onAutoPromoteLandscapeChange)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("全局侧滑索引", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("边缘上下滑动或轻按呼出曲线索引，自动避让系统返回手势", color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                    }
                    Switch(checked = edgeIndexEnabled, onCheckedChange = onEdgeIndexEnabledChange)
                }

                if (edgeIndexEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("触发边缘", color = Color.White.copy(alpha = 0.85f), fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                SidebarSide.LEFT to "左侧",
                                SidebarSide.RIGHT to "右侧",
                            ).forEach { (sideOption, label) ->
                                val selected = edgeIndexSide == sideOption
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) Color(0xFF3B82F6) else Color.White.copy(alpha = 0.10f))
                                        .clickable { onEdgeIndexSideChange(sideOption) }
                                        .padding(horizontal = 12.dp, vertical = 5.dp),
                                ) {
                                    Text(
                                        text = label,
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("一步快捷触发（侧边滑出）", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("从屏幕边缘浮条向内侧滑呼出 One Step（已避让状态栏与系统返回，长按浮条可上下拖动调位）", color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                    }
                    Switch(checked = cornerTriggerEnabled, onCheckedChange = onCornerTriggerEnabledChange)
                }

                if (cornerTriggerEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("触发位置", color = Color.White.copy(alpha = 0.85f), fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                CornerTriggerPosition.TOP_RIGHT to "右侧边",
                                CornerTriggerPosition.TOP_LEFT to "左侧边",
                                CornerTriggerPosition.BOTH to "双侧边",
                            ).forEach { (posOption, label) ->
                                val selected = cornerTriggerPosition == posOption
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) Color(0xFF3B82F6) else Color.White.copy(alpha = 0.10f))
                                        .clickable { onCornerTriggerPositionChange(posOption) }
                                        .padding(horizontal = 9.dp, vertical = 5.dp),
                                ) {
                                    Text(
                                        text = label,
                                        color = Color.White,
                                        fontSize = 10.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("顺带接管当前应用", color = Color.White.copy(alpha = 0.9f), fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                            Text("侧滑进入时自动将当前前台应用拉入主窗", color = Color.White.copy(alpha = 0.58f), fontSize = 10.sp)
                        }
                        Switch(checked = cornerTriggerCaptureApp, onCheckedChange = onCornerTriggerCaptureAppChange)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("横屏时自动暂停热区", color = Color.White.copy(alpha = 0.9f), fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                            Text("看视频或玩横屏游戏时防误触", color = Color.White.copy(alpha = 0.58f), fontSize = 10.sp)
                        }
                        Switch(checked = cornerTriggerPauseLandscape, onCheckedChange = onCornerTriggerPauseLandscapeChange)
                    }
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
                            .clickable(onClick = onFlipLayout)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("翻转主副布局", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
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
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFEF4444).copy(alpha = 0.22f))
                        .clickable(onClick = onClearAllSlots)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("清空全部窗口", color = Color(0xFFFCA5A5), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }

                // ---- 问题诊断（Release 默认关闭，开启后落盘并可抓拍焦点现场） ----
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .border(0.8.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("问题诊断日志", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "开启后双文件轮转落盘触控与注入记录，并显示悬浮抓拍按钮；也可 1.2s 内连按 3 次音量下键无触屏抓拍焦点现场（已留存 $diagnosticSnapshotCount 份）",
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 10.sp,
                            )
                        }
                        Switch(checked = diagnosticLogEnabled, onCheckedChange = onDiagnosticLogEnabledChange)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF3B82F6).copy(alpha = if (diagnosticBusy) 0.35f else 0.85f))
                                .clickable(enabled = !diagnosticBusy, onClick = onExportAndShareLogs)
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (diagnosticBusy) "处理中…" else "导出并分享 .zip",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.10f))
                                .clickable(enabled = !diagnosticBusy, onClick = onSaveLogsToDevice)
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("另存到本地", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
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
                                .clickable(enabled = !diagnosticBusy, onClick = onCopyDiagnosticSummary)
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("复制诊断摘要", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFFEF4444).copy(alpha = 0.18f))
                                .clickable(enabled = !diagnosticBusy, onClick = onClearDiagnosticLogs)
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("清空记录", color = Color(0xFFFCA5A5), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (shizukuStatus == ShizukuStatus.READY) Color(0xFF10B981).copy(alpha = 0.16f)
                            else Color(0xFF3B82F6),
                        )
                        .clickable(onClick = onRequestShizuku)
                        .padding(vertical = 8.dp, horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (shizukuStatus == ShizukuStatus.READY) {
                            "当前权限：${ShizukuGate.describeIdentity()}（点此切换 Root / 无线调试）"
                        } else {
                            "当前托管权限未就绪 · 点击配置 Root / 无线调试 / Shizuku"
                        },
                        color = if (shizukuStatus == ShizukuStatus.READY) Color(0xFF6EE7B7) else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
internal fun OneStepPinAppsDialog(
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
        if (q.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.label.contains(q, ignoreCase = true) ||
                    it.pinyinFull.contains(q, ignoreCase = true) ||
                    it.pinyinInitials.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
        }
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
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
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
                            text = "自定义固定应用（已选 ${selected.size} 项）",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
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
                    items(shown, key = { "pin-${it.uniqueUiKey}" }) { app ->
                        val checked = app.appKey in selected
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
                                    if (checked) selected.remove(app.appKey)
                                    else selected.add(app.appKey)
                                }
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

@Composable
internal fun OneStepFloatingInputBar(
    targetLabel: String,
    targetPackage: String,
    targetActivity: String,
    text: String,
    onTextChange: (String) -> Unit,
    keepOpenOnSend: Boolean,
    onKeepOpenOnSendChange: (Boolean) -> Unit,
    onPasteOnly: () -> Unit,
    onSend: () -> Unit,
    onPasteExistingClipboard: () -> Unit,
    onDeleteChar: () -> Unit,
    onClearTargetInput: () -> Unit,
    onSendEnterOnly: () -> Unit,
    onDismiss: () -> Unit,
    focusTrigger: Int,
    modifier: Modifier = Modifier,
    targetUserId: Int = 0,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val coroutineScope = rememberCoroutineScope()
    val currentOnDeleteChar by rememberUpdatedState(onDeleteChar)
    var isBackspacePressed by remember { mutableStateOf(false) }

    LaunchedEffect(focusTrigger) {
        delay(70L)
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
            .shadow(16.dp, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .background(Color(0xF50F172A))
            .border(
                width = 0.8.dp,
                color = Color.White.copy(alpha = 0.16f),
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        // 第 1 行：目标应用标题 + 连发 + 收起
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                val iconBmp = rememberAppIcon(targetPackage, targetActivity, targetUserId)
                if (iconBmp != null) {
                    Image(
                        bitmap = iconBmp,
                        contentDescription = null,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                }
                Text(
                    text = "输入到 $targetLabel",
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (keepOpenOnSend) Color(0x3D60A5FA) else Color.White.copy(alpha = 0.08f),
                        )
                        .border(
                            0.7.dp,
                            if (keepOpenOnSend) Color(0xFF60A5FA).copy(alpha = 0.65f) else Color.White.copy(alpha = 0.12f),
                            RoundedCornerShape(999.dp),
                        )
                        .clickable { onKeepOpenOnSendChange(!keepOpenOnSend) }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "连发",
                        color = if (keepOpenOnSend) Color(0xFF93C5FD) else Color.White.copy(alpha = 0.72f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardHide,
                        contentDescription = "收起输入条",
                        tint = Color.White.copy(alpha = 0.82f),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        // 第 2 行：虚拟屏快捷控制（退格长按连删 / 清框 / 贴剪贴板 / 回车）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (isBackspacePressed) Color(0x4DEF4444) else Color(0x26EF4444),
                    )
                    .border(
                        0.7.dp,
                        Color(0xFFFCA5A5).copy(alpha = if (isBackspacePressed) 0.7f else 0.35f),
                        RoundedCornerShape(999.dp),
                    )
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            isBackspacePressed = true
                            currentOnDeleteChar()
                            val repeatJob = coroutineScope.launch {
                                delay(320L)
                                while (true) {
                                    currentOnDeleteChar()
                                    delay(65L)
                                }
                            }
                            waitForUpOrCancellation()
                            repeatJob.cancel()
                            isBackspacePressed = false
                        }
                    }
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Backspace,
                    contentDescription = "退格删除",
                    tint = Color(0xFFFCA5A5),
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "退格",
                    color = Color(0xFFFCA5A5),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(onClick = onClearTargetInput)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteSweep,
                    contentDescription = "清空目标输入框",
                    tint = Color.White.copy(alpha = 0.82f),
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "清框",
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 10.5.sp,
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(onClick = onPasteExistingClipboard)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = "贴剪贴板",
                    tint = Color.White.copy(alpha = 0.82f),
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "贴剪贴板",
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 10.5.sp,
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(onClick = onSendEnterOnly)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardReturn,
                    contentDescription = "发送回车",
                    tint = Color(0xFF93C5FD),
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "回车",
                    color = Color(0xFF93C5FD),
                    fontSize = 10.5.sp,
                )
            }
        }

        // 第 3 行：主输入框 + 填入 / 发送
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1E293B))
                    .border(0.8.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (text.isEmpty()) {
                        Text(
                            text = "输入文字（支持中文 / 表情）…",
                            color = Color.White.copy(alpha = 0.38f),
                            fontSize = 14.sp,
                        )
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = onTextChange,
                        textStyle = TextStyle(
                            color = Color.White,
                            fontSize = 14.sp,
                        ),
                        cursorBrush = SolidColor(Color(0xFF60A5FA)),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (text.isNotEmpty()) onSend()
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .onPreviewKeyEvent { keyEvent ->
                                if (text.isEmpty() &&
                                    keyEvent.type == KeyEventType.KeyDown &&
                                    keyEvent.key == Key.Backspace
                                ) {
                                    onDeleteChar()
                                    true
                                } else {
                                    false
                                }
                            },
                    )
                }
                if (text.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "清空",
                        tint = Color.White.copy(alpha = 0.55f),
                        modifier = Modifier
                            .size(16.dp)
                            .clickable { onTextChange("") },
                    )
                }
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (text.isNotEmpty()) Color(0xFF334155) else Color(0xFF1E293B),
                    )
                    .clickable(enabled = text.isNotEmpty(), onClick = onPasteOnly)
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "填入",
                    color = if (text.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.35f),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (text.isNotEmpty()) Color(0xFF2563EB) else Color(0xFF1E293B),
                    )
                    .clickable(enabled = text.isNotEmpty(), onClick = onSend)
                    .padding(horizontal = 13.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "发送",
                    color = if (text.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.35f),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
