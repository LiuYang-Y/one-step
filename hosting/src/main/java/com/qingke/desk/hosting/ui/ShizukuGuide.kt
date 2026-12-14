package com.qingke.desk.hosting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingke.desk.core.ui.DeskDimens
import com.qingke.desk.hosting.ShizukuGate
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.adb.AutoSetupState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shizuku 的状态展示与引导。
 *
 * 与托管页里那套 [BlockedNotice] 是**同一件事的两种出现场合**：
 * 那边是"要用的时候才发现不行"，这边是"还没用的时候就看得见行不行"。
 * 步骤文案两边保持一致，避免同一个问题给出两套说法。
 */

/** 状态点颜色。绿色只在"能用"时出现，其余一律警示色 —— 这是唯一需要用户看的信号。 */
@Composable
fun statusColor(status: ShizukuStatus): Color = when (status) {
    ShizukuStatus.READY -> Color(0xFF3DDC84)
    ShizukuStatus.NOT_INSTALLED -> MaterialTheme.colorScheme.outline
    ShizukuStatus.NOT_RUNNING, ShizukuStatus.NOT_AUTHORIZED -> MaterialTheme.colorScheme.error
}

/**
 * 状态的一句话说明。
 *
 * 公开给 :shell 用：设置面板里的「Shizuku」一行要显示同一句话，
 * 同一个状态在两处给出两种说法，用户会以为是两个不同的问题。
 */
@Composable
fun statusLabel(status: ShizukuStatus): String = when (status) {
    ShizukuStatus.READY -> "托管服务运行中"
    ShizukuStatus.NOT_RUNNING -> "Shizuku 未运行"
    ShizukuStatus.NOT_AUTHORIZED -> "Shizuku 未授权"
    ShizukuStatus.NOT_INSTALLED -> "未安装 Shizuku"
}

/**
 * 小圆点 + 一句话的紧凑状态指示。
 *
 * 2026-10-12：**不再挂在壳层的右上角悬浮区** —— 那个位置现在只留设置齿轮。
 * 角标压在卡片角上会跟天气卡、隐私卡、快捷卡叠字（真机截图
 * .verify/pager/v11-revoke-fullscreen.png），而它传递的信息（Shizuku 能不能用）
 * 不属于"每时每刻都要看见"的那一类：用到托管/投屏时才有意义。
 * 现在它只在设置面板里（见 [SettingsPane] 的 Shizuku 一行）与下面这个 debug 预览页出现。
 */
@Composable
fun ShizukuStatusChip(
    status: ShizukuStatus,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = statusLabel(status)
    Surface(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(DeskDimens.statusChipHeight / 2))
            .semantics {
                role = Role.Button
                contentDescription = "托管服务状态：$label"
            }
            .clickable(role = Role.Button, onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor(status)),
            )
            Text(
                text = label,
                fontSize = DeskDimens.statusChipText,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/**
 * 引导页。点状态栏上的指示进到这里。
 *
 * 原则与 [BlockedNotice] 相同：每一步都是**用户能照着做的动作**，
 * 并且明说哪些动作只能由用户本人完成（授权弹窗、Shizuku 里的「启动」）。
 */
@Composable
fun ShizukuGuideScreen(
    status: ShizukuStatus,
    onRefresh: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    autoSetupState: AutoSetupState = AutoSetupState.Idle,
    discoveredPairingPort: Int? = null,
    a11yAutoReadEnabled: Boolean = false,
    notificationPermissionGranted: Boolean = true,
    onStartAutoSetup: (() -> Unit)? = null,
    onSubmitPairingCode: ((code: String, port: Int?) -> Unit)? = null,
    onOpenDeveloperOptions: (() -> Unit)? = null,
    onOpenAccessibilitySettings: (() -> Unit)? = null,
    onRequestNotificationPermission: (() -> Unit)? = null,
    onEnterManualPairing: (() -> Unit)? = null,
    onResetAutoSetup: (() -> Unit)? = null,
    onStartRootSetup: (() -> Unit)? = null,
) {
    var preferManualGuide by remember(status) {
        mutableStateOf(status == ShizukuStatus.NOT_AUTHORIZED)
    }
    val rootAvailable by produceState(initialValue = false) {
        value = withContext(Dispatchers.IO) { ShizukuGate.isRootBinaryAvailable() }
    }
    val permanentlyDenied by produceState(initialValue = false, key1 = status) {
        value = if (status == ShizukuStatus.NOT_AUTHORIZED) {
            withContext(Dispatchers.IO) { ShizukuGate.isPermissionPermanentlyDenied() }
        } else {
            false
        }
    }
    val shizukuIdentity by produceState(initialValue = "检测中…", key1 = status) {
        value = if (status == ShizukuStatus.READY) {
            withContext(Dispatchers.IO) { ShizukuGate.describeIdentity() }
        } else {
            ""
        }
    }

    BackHandler(onBack = onExit)

    Box(
        modifier = modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding(),
    ) {
        if (status != ShizukuStatus.READY && !preferManualGuide && onStartAutoSetup != null) {
            EmbeddedAutoSetupCard(
                status = status,
                autoSetupState = autoSetupState,
                discoveredPairingPort = discoveredPairingPort,
                a11yAutoReadEnabled = a11yAutoReadEnabled,
                notificationPermissionGranted = notificationPermissionGranted,
                rootAvailable = rootAvailable,
                onStartAutoSetup = onStartAutoSetup,
                onSubmitPairingCode = onSubmitPairingCode ?: { _, _ -> },
                onOpenDeveloperOptions = onOpenDeveloperOptions ?: {},
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onRequestNotificationPermission = onRequestNotificationPermission,
                onEnterManualPairing = onEnterManualPairing,
                onResetAutoSetup = onResetAutoSetup ?: {},
                onStartRootSetup = onStartRootSetup,
                onSwitchToManual = { preferManualGuide = true },
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            )
        } else {
            when (status) {
            ShizukuStatus.NOT_INSTALLED -> HostingNotice(
                title = "Shizuku 还没装",
                steps = listOf(
                    "在设备上安装 Shizuku（官方渠道或 F-Droid 均可）。",
                    "打开 Shizuku，按它的引导完成一次「无线调试 + 配对码」配对。",
                    "回到本应用，点下面的「重新检测」。",
                ),
                note = "也可点右上角「内置配置」免装 Shizuku 直接用无线调试或 Root 启动。",
                primaryAction = if (onStartAutoSetup != null) "改用内置自动配置" else null,
                onPrimaryAction = if (onStartAutoSetup != null) ({ preferManualGuide = false }) else null,
                secondaryAction = "返回首页",
                onSecondaryAction = onExit,
            )

            // 文案长度是被屏幕逼出来的：横屏只有 361 dp，卡片内容区约 259 dp，
            // 超出的部分会被裁（note 那一条会被切掉一半，很难看）。
            // 所以每条步骤都压到 1~2 行，note 压到 2 行以内。
            ShizukuStatus.NOT_RUNNING -> HostingNotice(
                title = "Shizuku 未运行",
                steps = listOf(
                    "到 设置 → 开发者选项 → 无线调试，把开关打开。",
                    "打开 Shizuku 应用点「启动」—— 首次要按提示用配对码配对一次。",
                    "回到本应用点「重新检测」。",
                ),
                note = "重启手机后无线调试会关闭、Shizuku 也会停，需要再来一次。",
                primaryAction = "打开 Shizuku",
                onPrimaryAction = onOpenShizuku,
                secondaryAction = "重新检测",
                onSecondaryAction = onRefresh,
            )

            ShizukuStatus.NOT_AUTHORIZED -> {
                HostingNotice(
                    title = "Shizuku 已运行，本应用还没被授权",
                    steps = if (permanentlyDenied) {
                        listOf(
                            "你之前拒绝过本应用的 Shizuku 授权，系统可能不再弹出授权窗。",
                            "请点击下方「打开 Shizuku」→「已授权应用」→ 开启 One Step。",
                            "授权后回到本页点「重新检测」（也可改用内置无线调试）。",
                        )
                    } else {
                        listOf(
                            "点「请求授权」后会弹出 Shizuku 的授权窗口。",
                            "请在弹窗里自己点「允许」—— 这一步只能由你确认，本应用不会、也无法代替你点击。",
                            "授权后本页会自动继续。",
                        )
                    },
                    note = "重启手机后 Shizuku 会停，需要重新点一次「启动」（已授予的授权通常保留）。",
                    primaryAction = if (permanentlyDenied) "打开 Shizuku" else "请求授权",
                    onPrimaryAction = if (permanentlyDenied) onOpenShizuku else onRequestPermission,
                    secondaryAction = "重新检测",
                    onSecondaryAction = onRefresh,
                )
            }

            ShizukuStatus.READY -> HostingNotice(
                title = "托管服务运行中",
                steps = listOf(
                    "不需要任何操作 —— 应用托管与多窗工作区现在可以正常使用。",
                    "想确认服务还在，点「重新检测」再查一次。",
                ),
                note = "当前服务身份：$shizukuIdentity。",
                primaryAction = "重新检测",
                onPrimaryAction = onRefresh,
                secondaryAction = "返回首页",
                onSecondaryAction = onExit,
            )
        }
        }

        // 返回单独放右上角，不占 HostingNotice 的两个操作位；手动页额外提供切回「内置配置」的快捷退路。
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (status != ShizukuStatus.READY && preferManualGuide && onStartAutoSetup != null) {
                GuideTopChip(
                    label = "内置配置",
                    onClick = { preferManualGuide = false },
                )
            }
            GuideCloseChip(onClick = onExit)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmbeddedAutoSetupCard(
    status: ShizukuStatus,
    autoSetupState: AutoSetupState,
    discoveredPairingPort: Int?,
    a11yAutoReadEnabled: Boolean,
    notificationPermissionGranted: Boolean,
    rootAvailable: Boolean,
    onStartAutoSetup: () -> Unit,
    onSubmitPairingCode: (code: String, port: Int?) -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    onOpenAccessibilitySettings: (() -> Unit)?,
    onRequestNotificationPermission: (() -> Unit)?,
    onEnterManualPairing: (() -> Unit)?,
    onResetAutoSetup: () -> Unit,
    onStartRootSetup: (() -> Unit)?,
    onSwitchToManual: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pairingCode by rememberSaveable { mutableStateOf("") }
    var manualPortText by rememberSaveable { mutableStateOf("") }

    Surface(
        modifier = modifier
            .widthIn(max = 480.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF111C33).copy(alpha = 0.94f),
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "托管权限配置（Root / 无线调试 / Shizuku）",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = if (rootAvailable && onStartRootSetup != null) {
                    "当前状态：${statusLabel(status)}。检测到设备具备 Root 环境，推荐「Root 一键授权」（重启免配对），也可使用无线调试自动配置。"
                } else {
                    "当前状态：${statusLabel(status)}。推荐使用「一键无线调试配置」（免装 Shizuku），已 Root 设备亦可使用 Root 授权。"
                },
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.84f),
                lineHeight = 18.sp,
            )

            when (autoSetupState) {
                AutoSetupState.Idle -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (rootAvailable && onStartRootSetup != null) {
                                Button(onClick = onStartRootSetup) {
                                    Text("Root 一键授权")
                                }
                                OutlinedButton(onClick = onStartAutoSetup) {
                                    Text("无线调试配置", color = Color.White)
                                }
                            } else {
                                Button(onClick = onStartAutoSetup) {
                                    Text("无线调试一键配置")
                                }
                                if (onStartRootSetup != null) {
                                    OutlinedButton(onClick = onStartRootSetup) {
                                        Text("Root 一键授权", color = Color.White)
                                    }
                                }
                            }
                        }
                        TextButton(onClick = onOpenDeveloperOptions) {
                            Text("打开开发者选项", color = Color(0xFF93C5FD), fontSize = 13.sp)
                        }
                    }
                }

                AutoSetupState.Checking,
                AutoSetupState.Connecting,
                AutoSetupState.Pairing,
                AutoSetupState.StartingService,
                -> {
                    val label = when (autoSetupState) {
                        AutoSetupState.Checking -> "正在检测环境…"
                        AutoSetupState.Connecting -> "正在连接本机无线调试…"
                        AutoSetupState.Pairing -> "正在配对无线调试…"
                        AutoSetupState.StartingService -> "正在启动内置托管服务…"
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(text = label, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    }
                    OutlinedButton(onClick = onResetAutoSetup) {
                        Text("取消", color = Color.White)
                    }
                }

                AutoSetupState.WaitingExternalAuth -> {
                    Text(
                        text = "检测到外部 Shizuku 已运行，请在系统弹窗中点击「允许」。",
                        color = Color(0xFF93C5FD),
                        fontSize = 13.sp,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = onStartAutoSetup) {
                            Text("重新检测")
                        }
                        OutlinedButton(onClick = onResetAutoSetup) {
                            Text("返回", color = Color.White)
                        }
                    }
                }

                is AutoSetupState.NeedWirelessDebug -> {
                    Text(
                        text = autoSetupState.detail,
                        color = Color(0xFFFCA5A5),
                        fontSize = 13.sp,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (rootAvailable && onStartRootSetup != null) {
                            Button(onClick = onStartRootSetup) {
                                Text("Root 一键授权")
                            }
                        }
                        Button(onClick = onOpenDeveloperOptions) {
                            Text(if (a11yAutoReadEnabled) "自动打开无线调试并获取配对码" else "去开启无线调试")
                        }
                        OutlinedButton(onClick = onStartAutoSetup) {
                            Text("重试自动配置", color = Color.White)
                        }
                    }
                    if (onEnterManualPairing != null) {
                        TextButton(onClick = onEnterManualPairing) {
                            Text(
                                text = "已开无线调试？手动输入配对码",
                                color = Color(0xFF93C5FD),
                                fontSize = 13.sp,
                            )
                        }
                    }
                }

                is AutoSetupState.NeedPairing -> {
                    Text(
                        text = autoSetupState.hint,
                        color = Color(0xFFBFDBFE),
                        fontSize = 13.sp,
                    )
                    autoSetupState.errorMessage?.let { errMsg ->
                        Text(
                            text = errMsg,
                            color = Color(0xFFFCA5A5),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    if (!notificationPermissionGranted && onRequestNotificationPermission != null) {
                        OutlinedButton(onClick = onRequestNotificationPermission) {
                            Text("开启通知权限（支持在系统弹窗下拉直接输配对码）", color = Color(0xFFFDE68A))
                        }
                    }
                    if (a11yAutoReadEnabled) {
                        Text(
                            text = "已开启自动读取配对码：前往系统打开「使用配对码配对设备」弹窗即可自动识别配对。",
                            color = Color(0xFF3DDC84),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    } else if (onOpenAccessibilitySettings != null) {
                        OutlinedButton(onClick = onOpenAccessibilitySettings) {
                            Text("开启自动读取配对码（无障碍）", color = Color.White)
                        }
                    }
                    val activePort = autoSetupState.pairingPort ?: discoveredPairingPort
                    Text(
                        text = if (activePort != null) {
                            "已发现配对端口：$activePort（若弹窗端口不同可直接修改下方端口）"
                        } else {
                            "未发现配对端口（可先打开系统配对弹窗，或手动填写端口）"
                        },
                        color = Color.White.copy(alpha = 0.80f),
                        fontSize = 12.sp,
                    )
                    val submitPairing = {
                        if (pairingCode.length == 6) {
                            onSubmitPairingCode(pairingCode, manualPortText.toIntOrNull() ?: activePort)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CompactInputBox(
                            value = pairingCode,
                            onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pairingCode = it },
                            placeholder = "6 位配对码",
                            fieldDescription = "6 位无线调试配对码",
                            imeAction = ImeAction.Done,
                            onDone = submitPairing,
                            modifier = Modifier.weight(1f),
                        )
                        CompactInputBox(
                            value = manualPortText,
                            onValueChange = { if (it.length <= 5 && it.all(Char::isDigit)) manualPortText = it },
                            placeholder = if (activePort != null) "端口:$activePort" else "端口号",
                            fieldDescription = "无线调试配对端口号",
                            imeAction = ImeAction.Done,
                            onDone = submitPairing,
                            modifier = Modifier.weight(0.75f),
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = submitPairing,
                            enabled = pairingCode.length == 6,
                        ) {
                            Text("配对并启动")
                        }
                        OutlinedButton(onClick = onOpenDeveloperOptions) {
                            Text(if (a11yAutoReadEnabled) "自动打开无线调试并获取配对码" else "去查看配对码", color = Color.White)
                        }
                    }
                }

                is AutoSetupState.Failed -> {
                    Text(
                        text = autoSetupState.message,
                        color = Color(0xFFFCA5A5),
                        fontSize = 13.sp,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (rootAvailable && onStartRootSetup != null) {
                            Button(onClick = onStartRootSetup) {
                                Text("Root 一键授权")
                            }
                        }
                        Button(onClick = onStartAutoSetup) {
                            Text("重试自动配置")
                        }
                        if (onEnterManualPairing != null) {
                            OutlinedButton(onClick = onEnterManualPairing) {
                                Text("重新输入配对码", color = Color.White)
                            }
                        } else {
                            OutlinedButton(onClick = onResetAutoSetup) {
                                Text("重置", color = Color.White)
                            }
                        }
                    }
                }

                is AutoSetupState.Success -> {
                    Text(
                        text = "配置成功：${autoSetupState.modeLabel}",
                        color = Color(0xFF3DDC84),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))
            TextButton(onClick = onSwitchToManual) {
                Text(
                    text = "改用手动 Shizuku 引导",
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun CompactInputBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    fieldDescription: String,
    imeAction: ImeAction,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
            cursorBrush = SolidColor(Color(0xFF60A5FA)),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                autoCorrectEnabled = false,
                imeAction = imeAction,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = fieldDescription },
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = Color.White.copy(alpha = 0.62f),
                        fontSize = 13.sp,
                    )
                }
                inner()
            },
        )
    }
}

@Composable
private fun GuideTopChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .widthIn(min = 68.dp)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics { role = Role.Button }
            .clickable(role = Role.Button, onClick = onClick),
        color = Color(0xFF1D4ED8).copy(alpha = 0.72f),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = label, fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun GuideCloseChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .widthIn(min = 68.dp)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics { role = Role.Button }
            .clickable(role = Role.Button, onClick = onClick),
        color = Color.Black.copy(alpha = 0.55f),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "返回", fontSize = 14.sp, color = Color.White)
        }
    }
}

/**
 * 重启手机后的一次性提示。
 *
 * 做成盖在首页上的一层，而不是吐司：吐司一闪而过，用户很可能没看清
 * 「要重新去 Shizuku 里点启动」这条最关键的动线。
 * 但只弹一次 —— 关掉之后本次开机不再出现。
 */
@Composable
fun ShizukuBootPromptCard(
    status: ShizukuStatus,
    onOpenGuide: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .safeDrawingPadding(),
    ) {
        HostingNotice(
            title = when (status) {
                ShizukuStatus.NOT_INSTALLED -> "需要 Shizuku 才能用地图和投屏"
                ShizukuStatus.NOT_AUTHORIZED -> "Shizuku 需要一次授权"
                else -> "Shizuku 未运行"
            },
            steps = listOf(
                "手机重启后 Shizuku 不会自己起来，这是它本身的机制，不是本应用的问题。",
                "到 设置 → 开发者选项 → 无线调试 打开开关，再打开 Shizuku 点「启动」。",
                "也可以先点「知道了」，其余卡片照常用。",
            ),
            note = "本次开机只提示这一次。",
            primaryAction = "查看引导",
            onPrimaryAction = onOpenGuide,
            secondaryAction = "知道了",
            onSecondaryAction = onDismiss,
        )
    }
}

@Preview(name = "Pairing Phone", widthDp = 390, heightDp = 844, showBackground = true)
@Preview(name = "Pairing Tablet Landscape", widthDp = 960, heightDp = 600, fontScale = 1.3f, showBackground = true)
@Composable
private fun ShizukuGuideAutoSetupPreview() {
    MaterialTheme(colorScheme = darkColorScheme()) {
        ShizukuGuideScreen(
            status = ShizukuStatus.NOT_RUNNING,
            onRefresh = {},
            onRequestPermission = {},
            onOpenShizuku = {},
            onExit = {},
            autoSetupState = AutoSetupState.NeedPairing(
                pairingPort = 37891,
                connectPort = 41235,
                hint = "请在系统「使用配对码配对设备」弹窗中查看 6 位配对码并填写下方输入框。",
            ),
            discoveredPairingPort = 37891,
            onStartAutoSetup = {},
            onSubmitPairingCode = { _, _ -> },
            onOpenDeveloperOptions = {},
            onOpenAccessibilitySettings = {},
            onResetAutoSetup = {},
            onStartRootSetup = {},
        )
    }
}
