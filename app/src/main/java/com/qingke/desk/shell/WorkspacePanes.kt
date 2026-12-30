package com.qingke.desk.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.qingke.desk.cast.TopCastPlayerActions
import com.qingke.desk.cast.TopCastPlayerStage
import com.qingke.desk.cast.TopCastState
import com.qingke.desk.core.ui.DeskLiquidGlassBox
import com.qingke.desk.core.ui.rememberReduceMotionEnabled
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.VdHostController

@Composable
internal fun HeaderIconBtn(
    icon: ImageVector,
    contentDesc: String,
    active: Boolean = false,
    activeTint: Color = Color(0xFF60A5FA),
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (active) activeTint.copy(alpha = 0.22f)
                else Color.Transparent,
            )
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = if (active) activeTint else Color.White.copy(alpha = 0.88f),
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
internal fun OneStepTopSubTaskStrip(
    height: Dp,
    gap: Dp,
    slots: List<WorkspaceSlotItem?>,
    infiniteWindows: Boolean,
    mainHasLiveApp: Boolean,
    onStashFromMain: (Int?) -> Unit,
    transitionBounds: WorkspaceSlotBounds? = null,
    scrollState: ScrollState = rememberScrollState(),
    highlightedDropIndex: Int? = null,
) {
    SideEffect {
        transitionBounds?.topStripInfinite = infiniteWindows
    }
    if (!infiniteWindows) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(height),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            for (i in 0 until FIXED_TOP_SLOT_COUNT) {
                val item = slots.getOrNull(i)
                SubTaskCellPlaceholder(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onGloballyPositioned { transitionBounds?.update(topZone(i), it.boundsInRoot()) },
                    hasItem = item != null,
                    mainHasLiveApp = mainHasLiveApp,
                    highlighted = highlightedDropIndex == i,
                    onStashHere = { onStashFromMain(i) },
                )
            }
        }
    } else {
        val density = LocalDensity.current
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .onGloballyPositioned { transitionBounds?.update(TopStripZone, it.boundsInRoot()) },
        ) {
            val divisor = if (slots.count { it != null } >= FIXED_TOP_SLOT_COUNT || slots.size > FIXED_TOP_SLOT_COUNT) {
                4.28f
            } else {
                FIXED_TOP_SLOT_COUNT.toFloat()
            }
            val cellWidth = ((maxWidth - gap * FIXED_TOP_SLOT_COUNT) / divisor)
                .coerceAtLeast(72.dp)
            val cellWidthPx = with(density) { cellWidth.toPx() }
            val gapPx = with(density) { gap.toPx() }
            SideEffect {
                transitionBounds?.topStripCellWidthPx = cellWidthPx
                transitionBounds?.topStripGapPx = gapPx
            }
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(scrollState),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                slots.forEachIndexed { idx, item ->
                    SubTaskCellPlaceholder(
                        modifier = Modifier
                            .width(cellWidth)
                            .fillMaxHeight()
                            .onGloballyPositioned { transitionBounds?.update(topZone(idx), it.boundsInRoot()) },
                        hasItem = item != null,
                        mainHasLiveApp = mainHasLiveApp,
                        highlighted = highlightedDropIndex == idx,
                        onStashHere = { onStashFromMain(idx) },
                    )
                }
                if (slots.none { it == null }) {
                    SubTaskCellPlaceholder(
                        modifier = Modifier
                            .width(cellWidth)
                            .fillMaxHeight(),
                        hasItem = false,
                        mainHasLiveApp = mainHasLiveApp,
                        onStashHere = { onStashFromMain(null) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SubTaskCellPlaceholder(
    hasItem: Boolean,
    mainHasLiveApp: Boolean,
    onStashHere: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    if (!hasItem) {
        Box(
            modifier = modifier
                .background(
                    when {
                        highlighted -> Color(0xFF1D4ED8).copy(alpha = 0.42f)
                        mainHasLiveApp -> Color(0xFF10203B).copy(alpha = 0.42f)
                        else -> Color(0xFF0C1424).copy(alpha = 0.28f)
                    },
                )
                .then(
                    if (highlighted) Modifier.border(1.5.dp, Color(0xFF38BDF8), RectangleShape)
                    else Modifier,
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
                    tint = when {
                        highlighted -> Color(0xFFBAE6FD)
                        mainHasLiveApp -> Color(0xFF93C5FD)
                        else -> Color.White.copy(alpha = 0.55f)
                    },
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = when {
                        highlighted -> "移至此位"
                        mainHasLiveApp -> "收纳主区"
                        else -> "空副窗"
                    },
                    color = when {
                        highlighted -> Color(0xFFE0F2FE)
                        mainHasLiveApp -> Color(0xFFBFDBFE)
                        else -> Color.White.copy(alpha = 0.68f)
                    },
                    fontSize = 9.5.sp,
                )
            }
        }
    } else {
        Box(
            modifier = modifier
                .clipToBounds()
                .background(Color(0xFF080D18)),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OneStepMainStage(
    mainSlot: WorkspaceSlotItem?,
    isPortraitLayout: Boolean,
    showingLauncher: Boolean,
    hasOverlay: Boolean = false,
    apps: List<InstalledLauncherApp>,
    pinnedPackages: List<String>,
    nativeDirectPackages: Set<String> = emptySet(),
    hiddenAppCount: Int = 0,
    activePackages: Set<String>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    shizukuStatus: ShizukuStatus,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onAppClick: (InstalledLauncherApp) -> Unit,
    onOpenAppInSide: (InstalledLauncherApp) -> Unit = {},
    onTogglePinApp: (InstalledLauncherApp) -> Unit = {},
    onHidePrivacyApp: (InstalledLauncherApp) -> Unit = {},
    onToggleNativeDirectApp: (InstalledLauncherApp) -> Unit = {},
    onOpenPinAppsManager: () -> Unit = {},
    onOpenHiddenAppsManager: () -> Unit = {},
    onResumeMainApp: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenTransfer: () -> Unit = {},
    transferItemCount: Int = 0,
    hideBuiltInAlphabetRail: Boolean = false,
    transitionBounds: WorkspaceSlotBounds? = null,
    onExpandCollapsedTopMedia: (() -> Unit)? = null,
    onOpenLandscapeSide: (() -> Unit)? = null,
    bottomNavAvoidDp: Dp = 0.dp,
    launcherBottomPadding: Dp = 0.dp,
    onSearchExpandedChange: (Boolean) -> Unit = {},
) {
    if (!showingLauncher && mainSlot != null) {
        LaunchedEffect(Unit) {
            onSearchExpandedChange(false)
        }
        Box(modifier = modifier) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = bottomNavAvoidDp)
                    .onGloballyPositioned {
                        transitionBounds?.update(MainZone, it.boundsInRoot())
                    }
                    .clipToBounds()
                    .background(Color.Black),
            )
        }
    } else {
        val mainZoneModifier = modifier.onGloballyPositioned {
            transitionBounds?.update(MainZone, it.boundsInRoot())
        }
        var searchExpanded by remember { mutableStateOf(false) }
        var showAllApps by remember { mutableStateOf(false) }
        LaunchedEffect(searchExpanded) {
            onSearchExpandedChange(searchExpanded)
        }
        var selectedLetter by remember { mutableStateOf<Char?>(null) }
        var orbTransition by remember { mutableStateOf<GraceOrbTransition?>(null) }
        var contextMenuAppKey by remember { mutableStateOf<String?>(null) }

        fun launchAppAndCleanSearch(app: InstalledLauncherApp) {
            if (searchExpanded || searchQuery.isNotBlank()) {
                searchExpanded = false
                onSearchQueryChange("")
            }
            onAppClick(app)
        }

        val drawerOpen = showAllApps || (selectedLetter != null && selectedLetter != '★')
        val homeListMotion = remember { GraceHomeDrawerMotion(drawerOpen) }
        val searchTransition = orbTransition?.takeIf { it.action == GraceOrbAction.Search }
        val drawerTransition = orbTransition?.takeIf { it.action == GraceOrbAction.AppList }

        LaunchedEffect(orbTransition) {
            val active = orbTransition ?: return@LaunchedEffect
            active.animate()
            if (orbTransition === active) {
                orbTransition = null
            }
        }
        LaunchedEffect(drawerOpen) {
            if (drawerTransition != null) {
                homeListMotion.snapTo(drawerOpen)
            } else {
                homeListMotion.animateTo(drawerOpen)
            }
        }

        val showHomeList by remember(homeListMotion) {
            derivedStateOf { homeListMotion.home.value.x > 0.001f }
        }
        val showDrawerList by remember(homeListMotion) {
            derivedStateOf { homeListMotion.drawer.value.x > 0.001f }
        }
        val pageLiftDistance = with(LocalDensity.current) { 24.dp.toPx() }

        BackHandler(enabled = !hasOverlay && (contextMenuAppKey != null || selectedLetter != null || searchExpanded || showAllApps)) {
            when {
                contextMenuAppKey != null -> contextMenuAppKey = null
                searchExpanded -> {
                    searchExpanded = false
                    onSearchQueryChange("")
                }
                selectedLetter != null -> selectedLetter = null
                showAllApps -> showAllApps = false
            }
        }

        val pinnedSet = remember(pinnedPackages) { pinnedPackages.toSet() }
        val favoriteApps = remember(apps, pinnedPackages) {
            if (pinnedPackages.isNotEmpty()) {
                apps.filter { it.appKey in pinnedSet }
            } else {
                apps.take(8)
            }
        }
        val availableLetters = remember(apps) {
            val chars = apps.map { it.indexChar }.toSet()
            buildList {
                add('★')
                for (c in 'A'..'Z') {
                    if (c in chars) add(c)
                }
                if ('#' in chars) add('#')
            }
        }
        val drawerApps = remember(apps, selectedLetter) {
            when {
                selectedLetter != null && selectedLetter != '★' -> apps.filter { it.indexChar == selectedLetter }
                else -> apps.sortedBy { it.indexChar }
            }
        }

        val timeFmt = remember { java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.CHINA) }
        val dateFmt = remember { java.time.format.DateTimeFormatter.ofPattern("M月d日 EEEE", java.util.Locale.CHINA) }
        var clockText by remember { mutableStateOf(timeFmt.format(java.time.LocalDateTime.now())) }
        var dateText by remember { mutableStateOf(dateFmt.format(java.time.LocalDateTime.now())) }
        val clockLifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(clockLifecycleOwner) {
            clockLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val now = java.time.LocalDateTime.now()
                    clockText = timeFmt.format(now)
                    dateText = dateFmt.format(now)
                    val delayMs = ((60 - now.second) * 1000L - now.nano / 1_000_000L).coerceAtLeast(250L)
                    kotlinx.coroutines.delay(delayMs)
                }
            }
        }

        val searchDimState = animateFloatAsState(
            targetValue = if (searchExpanded) 1f else 0f,
            animationSpec = tween(180),
            label = "graceSearchDim",
        )

        Box(
            modifier = mainZoneModifier
                .fillMaxSize()
                .imePadding()
                .drawBehind {
                    // 透明壁纸模式加极轻渐变 scrim，保障亮壁纸下白字与图标可读性
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.22f),
                            0.45f to Color.Black.copy(alpha = 0.08f),
                            1f to Color.Black.copy(alpha = 0.20f),
                        ),
                    )
                    val alpha = when {
                        searchExpanded -> 0.36f * searchDimState.value * (searchTransition?.searchBackground ?: 1f)
                        drawerOpen -> 0.32f * homeListMotion.drawer.value.x
                        else -> 0.36f * searchDimState.value
                    }
                    if (alpha > 0.001f) {
                        drawRect(Color.Black.copy(alpha = alpha))
                    }
                }
                .padding(start = 18.dp, end = 6.dp, top = 10.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(end = if (hideBuiltInAlphabetRail) 12.dp else 30.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 顶部极简时钟 + 搜索 / 返回应用 / 设置
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = clockText,
                            maxLines = 1,
                            softWrap = false,
                            style = TextStyle(
                                color = Color.White,
                                fontSize = if (isPortraitLayout) 36.sp else 30.sp,
                                fontWeight = FontWeight.Light,
                                letterSpacing = 0.sp,
                                fontFeatureSettings = "tnum",
                                shadow = Shadow(
                                    color = Color.Black.copy(alpha = 0.45f),
                                    offset = Offset(0f, 2f),
                                    blurRadius = 6f,
                                ),
                            ),
                        )
                        Text(
                            text = dateText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = Color.White.copy(alpha = 0.86f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Normal,
                                shadow = Shadow(
                                    color = Color.Black.copy(alpha = 0.45f),
                                    offset = Offset(0f, 1f),
                                    blurRadius = 4f,
                                ),
                            ),
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (shizukuStatus != ShizukuStatus.READY) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFFF59E0B).copy(alpha = 0.28f))
                                    .border(0.8.dp, Color(0xFFFBBF24).copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                                    .clickable {
                                        if (shizukuStatus == ShizukuStatus.NOT_AUTHORIZED) {
                                            vdController.requestShizukuPermission()
                                        } else {
                                            onOpenShizukuGuide()
                                        }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = "⚡ 授权 Shizuku",
                                    color = Color(0xFFFDE68A),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }

                        if (onExpandCollapsedTopMedia != null) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFF10B981).copy(alpha = 0.28f))
                                    .border(0.8.dp, Color(0xFF34D399).copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                                    .clickable(role = Role.Button, onClick = onExpandCollapsedTopMedia)
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = "展开顶屏",
                                    tint = Color(0xFFA7F3D0),
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "顶屏",
                                    color = Color(0xFFECFDF5),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }

                        if (onOpenLandscapeSide != null) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFF10B981).copy(alpha = 0.28f))
                                    .border(0.8.dp, Color(0xFF34D399).copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                                    .clickable(role = Role.Button, onClick = onOpenLandscapeSide)
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Smartphone,
                                    contentDescription = "打开独立竖屏侧窗",
                                    tint = Color(0xFFA7F3D0),
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "侧窗",
                                    color = Color(0xFFECFDF5),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }

                        if (mainSlot != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFF3B82F6).copy(alpha = 0.85f))
                                    .clickable(onClick = onResumeMainApp)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = "返回 ${mainSlot.app.label}",
                                    color = Color.White,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }

                        HeaderIconBtn(
                            icon = Icons.Default.Search,
                            contentDesc = "搜索应用",
                            active = searchExpanded,
                            onClick = {
                                searchExpanded = !searchExpanded
                                if (!searchExpanded) onSearchQueryChange("")
                            },
                        )

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.08f))
                                .clickable(onClick = onOpenTransfer)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AttachFile,
                                    contentDescription = "一步中转匣",
                                    tint = if (transferItemCount > 0) Color(0xFF60A5FA) else Color.White.copy(alpha = 0.8f),
                                    modifier = Modifier.size(14.dp),
                                )
                                if (transferItemCount > 0) {
                                    Text(
                                        text = "$transferItemCount",
                                        color = Color(0xFF93C5FD),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }

                        HeaderIconBtn(
                            icon = Icons.Default.Settings,
                            contentDesc = "工作区设置",
                            onClick = onOpenSettings,
                        )
                    }
                }

                val searchFocusRequester = remember { FocusRequester() }
                LaunchedEffect(searchExpanded) {
                    if (searchExpanded) {
                        kotlinx.coroutines.delay(80L)
                        runCatching { searchFocusRequester.requestFocus() }
                    }
                }
                AnimatedVisibility(
                    visible = searchExpanded,
                    enter = fadeIn(tween(120)) + expandVertically(tween(150)),
                    exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
                    label = "workspaceSearchBar",
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp)
                            .onGloballyPositioned { coords ->
                                searchTransition?.searchBounds = coords.boundsInRoot()
                            }
                            .graphicsLayer {
                                alpha = searchTransition?.searchBarAlpha ?: 1f
                            }
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xFF0F172A).copy(alpha = 0.84f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(999.dp))
                            .padding(start = 12.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.78f),
                            modifier = Modifier.size(14.dp),
                        )
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                            cursorBrush = SolidColor(Color.White),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    val firstHit = apps.firstOrNull()
                                    if (firstHit != null) {
                                        launchAppAndCleanSearch(firstHit)
                                    }
                                },
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(searchFocusRequester),
                            decorationBox = { inner ->
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "搜索应用名或拼音首字母（如 wx）…",
                                        color = Color.White.copy(alpha = 0.68f),
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                    )
                                }
                                inner()
                            },
                        )
                        if (searchQuery.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button, onClick = { onSearchQueryChange("") }),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "清空搜索",
                                    tint = Color.White.copy(alpha = 0.84f),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }

                // 当前视图标题（字母筛选或全部应用时显示返回收藏按钮）
                if (selectedLetter != null && selectedLetter != '★' && searchQuery.isBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = selectedLetter.toString(),
                            color = Color(0xFF93C5FD),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "· 返回收藏",
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 11.5.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button) { selectedLetter = null }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                } else if (showAllApps && searchQuery.isBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "全部应用 (${apps.size})",
                            color = Color.White.copy(alpha = 0.88f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "· 返回收藏",
                            color = Color(0xFF93C5FD),
                            fontSize = 11.5.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button) { showAllApps = false }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                }

                // Grace 双向升降联动 + 水波纹遮罩 + 搜索结果层
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    if (searchQuery.isNotBlank()) {
                        if (apps.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 42.dp, start = 12.dp, end = 12.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xFF0F172A).copy(alpha = 0.72f))
                                    .border(0.8.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 16.dp, vertical = 18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.56f),
                                    modifier = Modifier.size(24.dp),
                                )
                                Text(
                                    text = "未找到与「${searchQuery.trim()}」匹配的应用",
                                    color = Color.White.copy(alpha = 0.90f),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (hiddenAppCount > 0) {
                                    Text(
                                        text = "当前已隐藏 $hiddenAppCount 个隐私应用，隐藏应用不会出现在搜索结果中",
                                        color = Color(0xFFDDD6FE).copy(alpha = 0.76f),
                                        fontSize = 11.sp,
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(Color(0xFF3B82F6).copy(alpha = 0.85f))
                                            .clickable(role = Role.Button) { onSearchQueryChange("") }
                                            .padding(horizontal = 14.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = "清空搜索",
                                            color = Color.White,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    if (hiddenAppCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(Color(0xFF8B5CF6).copy(alpha = 0.28f))
                                                .border(0.7.dp, Color(0xFFA78BFA).copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                                .clickable(role = Role.Button) {
                                                    searchExpanded = false
                                                    onSearchQueryChange("")
                                                    onOpenHiddenAppsManager()
                                                }
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Text(
                                                text = "管理隐私隐藏",
                                                color = Color(0xFFEDE9FE),
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        alpha = searchTransition?.searchResultsAlpha ?: 1f
                                    },
                                contentPadding = PaddingValues(top = 4.dp, bottom = 72.dp + launcherBottomPadding),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(
                                    items = apps,
                                    key = { "search-${it.uniqueUiKey}" },
                                    contentType = { "app-row" },
                                ) { app ->
                                    val menuKey = "search-${app.uniqueUiKey}"
                                    NiagaraAppRowWithMenu(
                                        app = app,
                                        isRunning = app.appKey in activePackages,
                                        isPortraitLayout = isPortraitLayout,
                                        isPinned = app.appKey in pinnedSet,
                                        isNativeDirect = app.packageName in nativeDirectPackages || app.appKey in nativeDirectPackages,
                                        menuExpanded = contextMenuAppKey == menuKey,
                                        onClick = { launchAppAndCleanSearch(app) },
                                        onLongClick = { contextMenuAppKey = menuKey },
                                        onDismissMenu = { if (contextMenuAppKey == menuKey) contextMenuAppKey = null },
                                        onOpenInSide = {
                                            contextMenuAppKey = null
                                            searchExpanded = false
                                            onSearchQueryChange("")
                                            onOpenAppInSide(app)
                                        },
                                        onTogglePin = {
                                            contextMenuAppKey = null
                                            onTogglePinApp(app)
                                        },
                                        onToggleNativeDirect = {
                                            contextMenuAppKey = null
                                            onToggleNativeDirectApp(app)
                                        },
                                        onHidePrivacy = {
                                            contextMenuAppKey = null
                                            onHidePrivacyApp(app)
                                        },
                                        onOpenPinManager = {
                                            contextMenuAppKey = null
                                            onOpenPinAppsManager()
                                        },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    } else {
                        if (showHomeList || drawerTransition != null) {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val h = homeListMotion.home.value
                                        alpha = h.x
                                        translationY = if (drawerTransition != null) 0f else h.y * pageLiftDistance
                                    }
                                    .graceRadialReveal(drawerTransition, reveal = false),
                                contentPadding = PaddingValues(top = 4.dp, bottom = 72.dp + launcherBottomPadding),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                item(key = "niagara-spacer", contentType = "spacer") {
                                    Spacer(modifier = Modifier.height(if (isPortraitLayout) 28.dp else 6.dp))
                                }
                                if (favoriteApps.isEmpty()) {
                                    item(key = "niagara-empty-fav", contentType = "empty-fav") {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 12.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(Color(0xFF0F172A).copy(alpha = 0.65f))
                                                .border(0.7.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                                                .padding(horizontal = 14.dp, vertical = 14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = if (apps.isEmpty() && hiddenAppCount > 0) {
                                                    "已隐藏全部应用（共 $hiddenAppCount 项）"
                                                } else if (hiddenAppCount > 0) {
                                                    "常用收藏均在隐私隐藏中（已隐藏 $hiddenAppCount 项）"
                                                } else {
                                                    "暂无常用收藏应用"
                                                },
                                                color = Color.White.copy(alpha = 0.88f),
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                if (hiddenAppCount > 0) {
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(999.dp))
                                                            .background(Color(0xFF8B5CF6).copy(alpha = 0.30f))
                                                            .border(0.7.dp, Color(0xFFA78BFA).copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                                            .clickable(role = Role.Button, onClick = onOpenHiddenAppsManager)
                                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                                    ) {
                                                        Text(
                                                            text = "管理隐私隐藏",
                                                            color = Color(0xFFEDE9FE),
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                        )
                                                    }
                                                }
                                                if (apps.isNotEmpty()) {
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(999.dp))
                                                            .background(Color.White.copy(alpha = 0.12f))
                                                            .clickable(role = Role.Button, onClick = onOpenPinAppsManager)
                                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                                    ) {
                                                        Text(
                                                            text = "管理固定应用",
                                                            color = Color.White.copy(alpha = 0.90f),
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Medium,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                items(
                                    items = favoriteApps,
                                    key = { "fav-${it.uniqueUiKey}" },
                                    contentType = { "app-row" },
                                ) { app ->
                                    val menuKey = "fav-${app.uniqueUiKey}"
                                    NiagaraAppRowWithMenu(
                                        app = app,
                                        isRunning = app.appKey in activePackages,
                                        isPortraitLayout = isPortraitLayout,
                                        isPinned = app.appKey in pinnedSet,
                                        isNativeDirect = app.packageName in nativeDirectPackages || app.appKey in nativeDirectPackages,
                                        menuExpanded = contextMenuAppKey == menuKey,
                                        onClick = { launchAppAndCleanSearch(app) },
                                        onLongClick = { contextMenuAppKey = menuKey },
                                        onDismissMenu = { if (contextMenuAppKey == menuKey) contextMenuAppKey = null },
                                        onOpenInSide = {
                                            contextMenuAppKey = null
                                            onOpenAppInSide(app)
                                        },
                                        onTogglePin = {
                                            contextMenuAppKey = null
                                            onTogglePinApp(app)
                                        },
                                        onToggleNativeDirect = {
                                            contextMenuAppKey = null
                                            onToggleNativeDirectApp(app)
                                        },
                                        onHidePrivacy = {
                                            contextMenuAppKey = null
                                            onHidePrivacyApp(app)
                                        },
                                        onOpenPinManager = {
                                            contextMenuAppKey = null
                                            onOpenPinAppsManager()
                                        },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                                if (apps.size > favoriteApps.size) {
                                    item(key = "niagara-all-entry", contentType = "all-entry") {
                                        Row(
                                            modifier = Modifier
                                                .padding(top = 8.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable(role = Role.Button) { showAllApps = true }
                                                .padding(horizontal = 6.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = "▸ 全部应用（共 ${apps.size} 个）",
                                                color = Color.White.copy(alpha = 0.80f),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (showDrawerList || drawerTransition != null) {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val d = homeListMotion.drawer.value
                                        alpha = d.x
                                        translationY = if (drawerTransition != null) 0f else d.y * pageLiftDistance
                                    }
                                    .graceRadialReveal(drawerTransition, reveal = true),
                                contentPadding = PaddingValues(top = 4.dp, bottom = 72.dp + launcherBottomPadding),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(
                                    items = drawerApps,
                                    key = { "drawer-${it.uniqueUiKey}" },
                                    contentType = { "app-row" },
                                ) { app ->
                                    val menuKey = "drawer-${app.uniqueUiKey}"
                                    NiagaraAppRowWithMenu(
                                        app = app,
                                        isRunning = app.appKey in activePackages,
                                        isPortraitLayout = isPortraitLayout,
                                        isPinned = app.appKey in pinnedSet,
                                        isNativeDirect = app.packageName in nativeDirectPackages || app.appKey in nativeDirectPackages,
                                        menuExpanded = contextMenuAppKey == menuKey,
                                        onClick = { launchAppAndCleanSearch(app) },
                                        onLongClick = { contextMenuAppKey = menuKey },
                                        onDismissMenu = { if (contextMenuAppKey == menuKey) contextMenuAppKey = null },
                                        onOpenInSide = {
                                            contextMenuAppKey = null
                                            onOpenAppInSide(app)
                                        },
                                        onTogglePin = {
                                            contextMenuAppKey = null
                                            onTogglePinApp(app)
                                        },
                                        onToggleNativeDirect = {
                                            contextMenuAppKey = null
                                            onToggleNativeDirectApp(app)
                                        },
                                        onHidePrivacy = {
                                            contextMenuAppKey = null
                                            onHidePrivacyApp(app)
                                        },
                                        onOpenPinManager = {
                                            contextMenuAppKey = null
                                            onOpenPinAppsManager()
                                        },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 右侧零重组物理高斯波浪 A–Z 字母滑轨
            if (!hideBuiltInAlphabetRail && availableLetters.isNotEmpty()) {
                GraceWaveAlphabetRail(
                    letters = availableLetters,
                    selectedLetter = selectedLetter ?: '★',
                    onSelectLetter = { letter ->
                        selectedLetter = if (letter == '★') null else letter
                        showAllApps = false
                    },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight(0.84f)
                        .width(34.dp),
                )
            }

            // 右下角 Grace 弹性橡皮筋悬浮球（轻点搜索 / 上滑水波纹展开全部应用 / 长按设置）
            GraceFloatingOrb(
                hidden = orbTransition != null || searchExpanded,
                onTap = { origin ->
                    searchExpanded = true
                    orbTransition = GraceOrbTransition(GraceOrbAction.Search, origin)
                },
                onSwipeUp = { origin ->
                    if (!drawerOpen) {
                        showAllApps = true
                        selectedLetter = null
                        orbTransition = GraceOrbTransition(GraceOrbAction.AppList, origin)
                    }
                },
                onLongPress = onOpenSettings,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 46.dp, bottom = 12.dp + launcherBottomPadding),
            )

            orbTransition?.let { transition ->
                GraceOrbTransitionOverlay(transition)
            }
        }
    }
}

private val NiagaraRowTextShadow = Shadow(
    color = Color.Black.copy(alpha = 0.50f),
    offset = Offset(0f, 1f),
    blurRadius = 3f,
)

@Composable
private fun NiagaraAppRowWithMenu(
    app: InstalledLauncherApp,
    isRunning: Boolean,
    isPortraitLayout: Boolean,
    isPinned: Boolean,
    isNativeDirect: Boolean,
    menuExpanded: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDismissMenu: () -> Unit,
    onOpenInSide: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleNativeDirect: () -> Unit,
    onHidePrivacy: () -> Unit,
    onOpenPinManager: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxWidth()) {
        NiagaraAppRow(
            app = app,
            isRunning = isRunning,
            onClick = onClick,
            onLongClick = onLongClick,
        )
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = onDismissMenu,
            containerColor = Color(0xFF162033),
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = if (isPortraitLayout) "在顶部播放区打开" else "在竖屏侧窗打开",
                        color = Color.White,
                        fontSize = 13.sp,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (isPortraitLayout) Icons.Default.PlayArrow else Icons.Default.Smartphone,
                        contentDescription = null,
                        tint = Color(0xFF6EE7B7),
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = onOpenInSide,
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text = if (isPinned) "取消固定收藏" else "固定到常用收藏",
                        color = Color.White,
                        fontSize = 13.sp,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.PushPin,
                        contentDescription = null,
                        tint = Color(0xFF60A5FA),
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = onTogglePin,
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text = if (isNativeDirect) "移出原生屏直出" else "设为原生屏直出",
                        color = Color.White,
                        fontSize = 13.sp,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = Color(0xFFFBBF24),
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = onToggleNativeDirect,
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text = "加入隐私隐藏",
                        color = Color(0xFFEDE9FE),
                        fontSize = 13.sp,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.VisibilityOff,
                        contentDescription = null,
                        tint = Color(0xFFC4B5FD),
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = onHidePrivacy,
            )
            HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.6.dp)
            DropdownMenuItem(
                text = {
                    Text(
                        text = "批量管理固定应用",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 12.5.sp,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(17.dp),
                    )
                },
                onClick = onOpenPinManager,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NiagaraAppRow(
    app: InstalledLauncherApp,
    isRunning: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val reduceMotion = rememberReduceMotionEnabled()
    val pressScaleState = animateFloatAsState(
        targetValue = if (isPressed && !reduceMotion) 0.965f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
        label = "rowPressScale",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                if (isRunning) {
                    stateDescription = "运行中"
                }
            }
            .graphicsLayer {
                val s = pressScaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .shadow(6.dp, RoundedCornerShape(11.dp))
                .clip(RoundedCornerShape(11.dp))
                .background(Color.White.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            val appIconBmp = rememberAppIcon(app.packageName, app.activityName, app.userId)
            if (appIconBmp != null) {
                Image(
                    bitmap = appIconBmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Apps,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Text(
            text = app.label,
            style = TextStyle(
                color = Color.White.copy(alpha = 0.96f),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                shadow = NiagaraRowTextShadow,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        if (isRunning) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF34D399)),
            )
        }
    }
}

@Composable
internal fun OneStepPortraitSidePane(
    slot: WorkspaceSlotItem?,
    paneTitle: String,
    suggestedApps: List<InstalledLauncherApp>,
    mainHasApp: Boolean,
    onPickApp: (InstalledLauncherApp) -> Unit,
    onMoveMainToPortrait: () -> Unit,
    onClosePortrait: () -> Unit,
    modifier: Modifier = Modifier,
    transitionBounds: WorkspaceSlotBounds? = null,
    bottomNavAvoidDp: Dp = 0.dp,
    topCastState: TopCastState? = null,
    topCastActions: TopCastPlayerActions? = null,
) {
    if (topCastState?.hasActiveMedia == true && topCastActions != null) {
        Box(modifier = modifier) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = bottomNavAvoidDp)
                    .onGloballyPositioned {
                        transitionBounds?.update(SideZone, it.boundsInRoot())
                    }
                    .clipToBounds()
                    .background(Color.Black),
            ) {
                TopCastPlayerStage(
                    state = topCastState,
                    actions = topCastActions,
                    onCollapse = null,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    } else if (slot != null) {
        Box(modifier = modifier) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = bottomNavAvoidDp)
                    .onGloballyPositioned {
                        transitionBounds?.update(SideZone, it.boundsInRoot())
                    }
                    .background(Color(0xFF0A0F1A)),
            )
        }
    } else {
        val sideZoneModifier = modifier.onGloballyPositioned {
            transitionBounds?.update(SideZone, it.boundsInRoot())
        }
        DeskLiquidGlassBox(
            modifier = sideZoneModifier,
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
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                )

                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(
                        items = suggestedApps,
                        key = { "side-${it.uniqueUiKey}" },
                        contentType = { "side-app" },
                    ) { app ->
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
                            val suggestedIconBmp = rememberAppIcon(app.packageName, app.activityName, app.userId)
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


@Composable
internal fun OneStepVerticalSubTaskRail(
    width: Dp,
    gap: Dp,
    slots: List<WorkspaceSlotItem?>,
    infiniteWindows: Boolean,
    mainHasLiveApp: Boolean,
    onStashFromMain: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    visibleSlotCount: Int = PORTRAIT_VISIBLE_SUB_SLOTS,
    transitionBounds: WorkspaceSlotBounds? = null,
    scrollState: ScrollState = rememberScrollState(),
    highlightedDropIndex: Int? = null,
) {
    val baseVisibleSlots = visibleSlotCount.coerceAtLeast(1)
    SideEffect {
        transitionBounds?.topStripVertical = true
        transitionBounds?.topStripInfinite = infiniteWindows
    }
    if (!infiniteWindows) {
        val visibleCount = maxOf(
            baseVisibleSlots,
            slots.indexOfLast { it != null } + 1,
        ).coerceAtMost(slots.size)
        Column(
            modifier = modifier.width(width),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            for (i in 0 until visibleCount) {
                val item = slots.getOrNull(i)
                SubTaskCellPlaceholder(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onGloballyPositioned { transitionBounds?.update(topZone(i), it.boundsInRoot()) },
                    hasItem = item != null,
                    mainHasLiveApp = mainHasLiveApp,
                    highlighted = highlightedDropIndex == i,
                    onStashHere = { onStashFromMain(i) },
                )
            }
        }
    } else {
        val density = LocalDensity.current
        BoxWithConstraints(
            modifier = modifier
                .width(width)
                .onGloballyPositioned { transitionBounds?.update(TopStripZone, it.boundsInRoot()) },
        ) {
            val divisor = if (slots.count { it != null } >= baseVisibleSlots || slots.size > baseVisibleSlots) {
                baseVisibleSlots + 0.22f
            } else {
                baseVisibleSlots.toFloat()
            }
            val cellHeight = ((maxHeight - gap * (baseVisibleSlots - 1)) / divisor)
                .coerceAtLeast(64.dp)
            val cellHeightPx = with(density) { cellHeight.toPx() }
            val gapPx = with(density) { gap.toPx() }
            SideEffect {
                transitionBounds?.topStripCellHeightPx = cellHeightPx
                transitionBounds?.topStripGapPx = gapPx
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                slots.forEachIndexed { idx, item ->
                    SubTaskCellPlaceholder(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(cellHeight)
                            .onGloballyPositioned { transitionBounds?.update(topZone(idx), it.boundsInRoot()) },
                        hasItem = item != null,
                        mainHasLiveApp = mainHasLiveApp,
                        highlighted = highlightedDropIndex == idx,
                        onStashHere = { onStashFromMain(idx) },
                    )
                }
                if (slots.none { it == null }) {
                    SubTaskCellPlaceholder(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(cellHeight),
                        hasItem = false,
                        mainHasLiveApp = mainHasLiveApp,
                        onStashHere = { onStashFromMain(null) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun OneStepTopMediaStage(
    slot: WorkspaceSlotItem?,
    collapsed: Boolean,
    totalHeight: Dp,
    barHeight: Dp,
    suggestedApps: List<InstalledLauncherApp>,
    mainHasApp: Boolean,
    onPickApp: (InstalledLauncherApp) -> Unit,
    onMoveMainToMedia: () -> Unit,
    onToggleCollapsed: () -> Unit,
    modifier: Modifier = Modifier,
    transitionBounds: WorkspaceSlotBounds? = null,
    topCastState: TopCastState? = null,
    topCastEnabled: Boolean = false,
    onToggleTopCastEnabled: () -> Unit = {},
    topCastActions: TopCastPlayerActions? = null,
) {
    val castActive = topCastState?.hasActiveMedia == true
    if (collapsed) {
        val density = LocalDensity.current
        val expandDragThresholdPx = with(density) { 10.dp.toPx() }
        val maxCancelHorizontalPx = with(density) { 42.dp.toPx() }
        val currentToggle by androidx.compose.runtime.rememberUpdatedState(onToggleCollapsed)
        val desc = when {
            castActive -> "展开投屏 ${topCastState.mediaTitle}"
            slot != null -> "展开 ${slot.app.label}"
            else -> "展开顶部播放区"
        }
        Box(
            modifier = modifier
                .height(totalHeight)
                .clipToBounds()
                .background(Color(0xFF0C1424))
                .semantics {
                    role = Role.Button
                    contentDescription = desc
                    onClick(label = desc) {
                        currentToggle()
                        true
                    }
                }
                .pointerInput(Unit) {
                    // 统一在单手势作用域内同时支持「轻点即开」与「下滑即开」，避免 detectVerticalDragGestures 与 clickable 抢事件吞点击
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        var triggered = false
                        var cancelled = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull() ?: break
                            if (!change.pressed) {
                                if (!triggered && !cancelled) {
                                    triggered = true
                                    currentToggle()
                                }
                                break
                            }
                            val dx = kotlin.math.abs(change.position.x - startPos.x)
                            val dy = change.position.y - startPos.y
                            if (!triggered && dy > expandDragThresholdPx && dy > dx * 0.6f) {
                                triggered = true
                                change.consume()
                                currentToggle()
                            } else if (dx > maxCancelHorizontalPx && dx > kotlin.math.abs(dy) * 1.6f) {
                                cancelled = true
                            }
                        }
                    }
                }
                .padding(horizontal = 12.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            val slotIconBmp = if (!castActive) {
                slot?.let { rememberAppIcon(it.app.packageName, it.app.activityName, it.app.userId) }
            } else {
                null
            }
            Row(
                modifier = Modifier
                    .heightIn(min = 20.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        when {
                            castActive -> Color(0xFF10B981).copy(alpha = 0.28f)
                            slot != null -> Color(0xFF3B82F6).copy(alpha = 0.28f)
                            else -> Color.White.copy(alpha = 0.08f)
                        },
                    )
                    .border(
                        0.7.dp,
                        when {
                            castActive -> Color(0xFF34D399).copy(alpha = 0.56f)
                            slot != null -> Color(0xFF60A5FA).copy(alpha = 0.50f)
                            else -> Color.White.copy(alpha = 0.16f)
                        },
                        RoundedCornerShape(999.dp),
                    )
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (castActive) {
                    Icon(
                        imageVector = Icons.Default.Tv,
                        contentDescription = null,
                        tint = Color(0xFF34D399),
                        modifier = Modifier.size(12.dp),
                    )
                } else if (slotIconBmp != null) {
                    Image(
                        bitmap = slotIconBmp,
                        contentDescription = slot?.app?.label,
                        modifier = Modifier
                            .size(13.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color(0xFF60A5FA),
                        modifier = Modifier.size(12.dp),
                    )
                }
                Text(
                    text = if (castActive) {
                        val title = topCastState.mediaTitle.ifBlank { "投屏中" }
                        if (topCastState.isPlaying) "投屏 · $title" else "已暂停 · $title"
                    } else {
                        "展开"
                    },
                    color = when {
                        castActive -> Color(0xFFD1FAE5)
                        slot != null -> Color(0xFFEFF6FF)
                        else -> Color.White.copy(alpha = 0.85f)
                    },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = "展开横屏播放区",
                    tint = if (castActive) Color(0xFF6EE7B7) else Color(0xFF93C5FD),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        return
    }

    val mediaZoneModifier = modifier
        .height(totalHeight)
        .clipToBounds()
        .onGloballyPositioned { transitionBounds?.update(SideZone, it.boundsInRoot()) }

    if (castActive && topCastActions != null) {
        Box(modifier = mediaZoneModifier.background(Color.Black)) {
            TopCastPlayerStage(
                state = topCastState,
                actions = topCastActions,
                onCollapse = onToggleCollapsed,
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else if (slot != null) {
        Box(modifier = mediaZoneModifier.background(Color(0xFF0A0F1A)))
    } else {
        DeskLiquidGlassBox(
            modifier = mediaZoneModifier,
            shape = RectangleShape,
            cornerRadius = 0.dp,
            showBorder = false,
            tintColor = Color(0xFF0C1424),
            tintAlpha = 0.82f,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(barHeight)
                        .background(Color(0xFF111A2E))
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color(0xFF60A5FA),
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "顶部播放区",
                            color = Color.White.copy(alpha = 0.88f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val castOnline = topCastEnabled && topCastState?.running == true && topCastState.localIp != null
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    when {
                                        castOnline -> Color(0xFF10B981).copy(alpha = 0.24f)
                                        topCastEnabled -> Color(0xFFF59E0B).copy(alpha = 0.22f)
                                        else -> Color.White.copy(alpha = 0.08f)
                                    },
                                )
                                .border(
                                    0.6.dp,
                                    when {
                                        castOnline -> Color(0xFF34D399).copy(alpha = 0.50f)
                                        topCastEnabled -> Color(0xFFFBBF24).copy(alpha = 0.45f)
                                        else -> Color.White.copy(alpha = 0.14f)
                                    },
                                    RoundedCornerShape(999.dp),
                                )
                                .clickable(role = Role.Button, onClick = onToggleTopCastEnabled)
                                .padding(horizontal = 7.dp, vertical = 2.5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tv,
                                contentDescription = "切换顶屏 TV 投屏接收",
                                tint = when {
                                    castOnline -> Color(0xFF6EE7B7)
                                    topCastEnabled -> Color(0xFFFCD34D)
                                    else -> Color.White.copy(alpha = 0.58f)
                                },
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = when {
                                    castOnline -> "TV投屏就绪"
                                    topCastEnabled -> "待连Wi-Fi"
                                    else -> "TV投屏关"
                                },
                                color = when {
                                    castOnline -> Color(0xFFA7F3D0)
                                    topCastEnabled -> Color(0xFFFDE68A)
                                    else -> Color.White.copy(alpha = 0.66f)
                                },
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        if (mainHasApp) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFF3B82F6).copy(alpha = 0.24f))
                                    .clickable(role = Role.Button, onClick = onMoveMainToMedia)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VerticalAlignTop,
                                    contentDescription = "移入主应用",
                                    tint = Color(0xFF93C5FD),
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "移入主应用",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (topCastEnabled) {
                        val hintText = when {
                            topCastState?.networkWarning != null -> topCastState.networkWarning
                            topCastState?.running == true ->
                                "主屏视频 App 点「TV 投屏」选「${topCastState.deviceName}」直投此区域"
                            else -> "正在启动顶屏 DLNA 投屏接收服务…"
                        }
                        Text(
                            text = hintText,
                            color = if (topCastState?.networkWarning != null) {
                                Color(0xFFFDE68A).copy(alpha = 0.9f)
                            } else {
                                Color(0xFF93C5FD).copy(alpha = 0.85f)
                            },
                            fontSize = 9.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(
                            items = suggestedApps,
                            key = { "media-${it.uniqueUiKey}" },
                            contentType = { "media-app" },
                        ) { app ->
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.White.copy(alpha = 0.07f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
                                    .clickable { onPickApp(app) }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val iconBmp = rememberAppIcon(app.packageName, app.activityName, app.userId)
                                if (iconBmp != null) {
                                    Image(
                                        bitmap = iconBmp,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(RoundedCornerShape(6.dp)),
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

                // 底部居中宽大收起栏：单手大拇指轻松够到，无需伸手按屏幕最右上角
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(32.dp)
                        .background(Color(0xFF111A2E))
                        .clickable(role = Role.Button, onClick = onToggleCollapsed),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xFF3B82F6).copy(alpha = 0.22f))
                            .border(0.6.dp, Color(0xFF60A5FA).copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 14.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = "收起顶部播放区",
                            tint = Color(0xFF93C5FD),
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "收起顶部播放区",
                            color = Color(0xFFBFDBFE),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}
