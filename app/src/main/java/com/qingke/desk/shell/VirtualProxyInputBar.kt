package com.qingke.desk.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPasteGo
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingke.desk.hosting.VdHostController
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * 多窗虚拟代理输入框（Material 3 Expressive 悬浮胶囊设计）：
 * - 在宿主物理屏上提供原生输入体验，彻底避免 3/4 窗或左右双竖屏下软键盘挤压窄窗或被部分 App 强收；
 * - 支持顶部「自由拖拽条」任意移动位置，完美配合搜狗/百度/微信输入法/Gboard 自带的「悬浮键盘」模式，实现零遮挡多窗回复；
 * - 顶部目标窗格胶囊支持不断开键盘一键切换回传目标（如微信 ↔ QQ），提供「仅填入」与「发送」双操作。
 */
@Composable
internal fun VirtualProxyInputOverlay(
    targets: List<WorkspaceSlotItem>,
    selectedSlotId: String?,
    onSelectTarget: (String) -> Unit,
    showFloatKeyboardHint: Boolean,
    onDismissFloatKeyboardHint: () -> Unit,
    onSendText: (slotId: String, text: String, sendEnter: Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    var text by remember { mutableStateOf("") }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var forceShowHint by remember { mutableStateOf(false) }

    val activeTarget = remember(targets, selectedSlotId) {
        targets.firstOrNull { it.slotId == selectedSlotId } ?: targets.firstOrNull()
    }

    LaunchedEffect(Unit) {
        delay(70L)
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }

    fun dispatch(sendEnter: Boolean) {
        val target = activeTarget ?: return
        val content = text
        if (content.isEmpty()) return
        onSendText(target.slotId, content, sendEnter)
        text = ""
    }

    val cardShape = RoundedCornerShape(26.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = cardShape,
            color = scheme.surfaceContainerHigh.copy(alpha = 0.97f),
            tonalElevation = 10.dp,
            shadowElevation = 20.dp,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .offset { IntOffset(dragOffsetX.roundToInt(), dragOffsetY.roundToInt()) }
                .border(1.dp, scheme.outlineVariant.copy(alpha = 0.55f), cardShape),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 顶栏：可拖拽定位条 + 目标切换标题 + 悬浮键盘提示 + 复位/关闭
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                dragOffsetX = (dragOffsetX + dragAmount.x).coerceIn(-360f, 360f)
                                dragOffsetY = (dragOffsetY + dragAmount.y).coerceIn(-900f, 220f)
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.DragHandle,
                            contentDescription = "按住拖动虚拟输入框位置",
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Icon(
                            imageVector = Icons.Default.Keyboard,
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "虚拟输入框",
                            color = scheme.onSurface,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "· 可拖动",
                            color = scheme.onSurfaceVariant.copy(alpha = 0.78f),
                            fontSize = 10.5.sp,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (dragOffsetX != 0f || dragOffsetY != 0f) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(scheme.surfaceContainerHighest)
                                    .clickable(role = Role.Button) {
                                        dragOffsetX = 0f
                                        dragOffsetY = 0f
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.RestartAlt,
                                    contentDescription = "复位虚拟输入框",
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(
                                    if (forceShowHint || showFloatKeyboardHint) scheme.secondaryContainer
                                    else scheme.surfaceContainerHighest,
                                )
                                .clickable(role = Role.Button) { forceShowHint = !forceShowHint },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = "悬浮键盘配合说明",
                                tint = if (forceShowHint || showFloatKeyboardHint) {
                                    scheme.onSecondaryContainer
                                } else {
                                    scheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(15.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(scheme.surfaceContainerHighest)
                                .clickable(role = Role.Button) {
                                    keyboardController?.hide()
                                    onClose()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "关闭虚拟输入框",
                                tint = scheme.onSurface,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }

                // 悬浮键盘配合轻提示（不强迫、可关闭、可随时再点信息图标查看）
                AnimatedVisibility(
                    visible = showFloatKeyboardHint || forceShowHint,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(scheme.secondaryContainer.copy(alpha = 0.55f))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "小技巧：在当前手机输入法工具栏中开启「悬浮键盘」，可与本输入框一起自由拖动，完全不挤压多窗画面。",
                            color = scheme.onSecondaryContainer,
                            fontSize = 10.5.sp,
                            lineHeight = 14.5.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "知道了",
                            color = scheme.primary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(scheme.surface.copy(alpha = 0.7f))
                                .clickable(role = Role.Button) {
                                    forceShowHint = false
                                    onDismissFloatKeyboardHint()
                                }
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                // 目标窗格快选胶囊条（键盘不断开，微信 / QQ 极速切换）
                if (targets.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "发往",
                            color = scheme.onSurfaceVariant,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        targets.forEach { slot ->
                            val selected = slot.slotId == activeTarget?.slotId
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (selected) scheme.primaryContainer
                                        else scheme.surfaceContainerHighest,
                                    )
                                    .border(
                                        0.8.dp,
                                        if (selected) scheme.primary
                                        else scheme.outlineVariant.copy(alpha = 0.45f),
                                        RoundedCornerShape(999.dp),
                                    )
                                    .clickable(role = Role.RadioButton) { onSelectTarget(slot.slotId) }
                                    .padding(horizontal = 9.dp, vertical = 4.5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                val bmp = rememberAppIcon(slot.app.packageName, slot.app.activityName, slot.app.userId)
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(15.dp)
                                            .clip(RoundedCornerShape(4.dp)),
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Apps,
                                        contentDescription = null,
                                        tint = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                                Text(
                                    text = slot.app.label,
                                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // 输入主体：原生输入区 + 仅填入 + 发送
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 42.dp, max = 96.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.surfaceContainerHighest)
                            .border(0.8.dp, scheme.outlineVariant.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BasicTextField(
                            value = text,
                            onValueChange = { text = it },
                            textStyle = TextStyle(
                                color = scheme.onSurface,
                                fontSize = 14.sp,
                                lineHeight = 19.sp,
                            ),
                            cursorBrush = SolidColor(scheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { dispatch(sendEnter = true) }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester),
                            decorationBox = { inner ->
                                if (text.isEmpty()) {
                                    val targetName = activeTarget?.app?.label ?: "目标窗口"
                                    Text(
                                        text = "输入内容传回「$targetName」…",
                                        color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                inner()
                            },
                        )
                    }

                    val canSend = text.isNotEmpty() && activeTarget != null
                    // 仅填入（不按回车，适合继续 @人 或微调）
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(
                                if (canSend) scheme.secondaryContainer
                                else scheme.surfaceContainerHighest.copy(alpha = 0.6f),
                            )
                            .clickable(enabled = canSend, role = Role.Button) { dispatch(sendEnter = false) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentPasteGo,
                            contentDescription = "仅填入目标输入框",
                            tint = if (canSend) scheme.onSecondaryContainer else scheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(19.dp),
                        )
                    }

                    // 填入并发送（回车）
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(
                                if (canSend) scheme.primary
                                else scheme.surfaceContainerHighest.copy(alpha = 0.6f),
                            )
                            .clickable(enabled = canSend, role = Role.Button) { dispatch(sendEnter = true) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "填入并发送",
                            tint = if (canSend) scheme.onPrimary else scheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 将虚拟输入框内容安全回传至目标虚拟屏输入框：
 * 1. 先备份原系统剪贴板文本（避免污染用户剪贴板）；
 * 2. 写入新文本并通过 `VdHostController.pasteClipboardToSlot` 自动切焦目标虚拟屏并注入 `KEYCODE_PASTE`（及可选 `KEYCODE_ENTER`）；
 * 3. 延迟后若剪贴板仍为本次写入的内容，自动静默还原原剪贴板。
 */
internal suspend fun deliverProxyTextToSlot(
    context: Context,
    vdController: VdHostController,
    slotId: String,
    text: String,
    sendEnter: Boolean,
): Boolean {
    if (text.isEmpty()) return false
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
    val previousPlainText = runCatching {
        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    }.getOrNull()

    val wrote = runCatching {
        cm.setPrimaryClip(ClipData.newPlainText("One Step Proxy Input", text))
        true
    }.getOrDefault(false)
    if (!wrote) return false

    val ok = suspendCancellableCoroutine { cont ->
        vdController.pasteClipboardToSlot(
            slotId = slotId,
            sendEnter = sendEnter,
            initialDelayMs = 70L,
            enterDelayMs = 110L,
        ) { success ->
            if (cont.isActive) cont.resume(success)
        }
    }

    if (previousPlainText != null && previousPlainText != text) {
        delay(320L)
        runCatching {
            val currentText = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
            if (currentText == text) {
                cm.setPrimaryClip(ClipData.newPlainText("Restored", previousPlainText))
            }
        }
    }
    return ok
}
