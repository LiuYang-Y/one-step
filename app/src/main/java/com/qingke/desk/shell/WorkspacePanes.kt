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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingke.desk.core.ui.DeskLiquidGlassBox
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.SlotAspect
import com.qingke.desk.hosting.VdHostController
import com.qingke.desk.hosting.ui.OneStepSlotView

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

@Composable
internal fun OneStepTopSubTaskStrip(
    height: Dp,
    gap: Dp,
    slots: List<WorkspaceSlotItem?>,
    slotAspect: SlotAspect,
    infiniteWindows: Boolean,
    mainHasLiveApp: Boolean,
    vdController: VdHostController,
    onOpenShizukuGuide: () -> Unit,
    onStashFromMain: (Int?) -> Unit,
    transitionBounds: WorkspaceSlotBounds? = null,
    scrollState: ScrollState = rememberScrollState(),
    highlightedDropIndex: Int? = null,
) {
    transitionBounds?.topStripInfinite = infiniteWindows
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
            with(density) {
                transitionBounds?.topStripCellWidthPx = cellWidth.toPx()
                transitionBounds?.topStripGapPx = gap.toPx()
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
                        else -> Color.White.copy(alpha = 0.42f)
                    },
                    fontSize = 9.sp,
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

@Composable
internal fun WorkspaceSplitDivider(
    isVerticalDivider: Boolean,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDoubleTapReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableStateOf(false) }
    val handleModifier = if (isVerticalDivider) {
        Modifier
            .width(3.dp)
            .height(if (dragging) 46.dp else 34.dp)
    } else {
        Modifier
            .width(if (dragging) 46.dp else 34.dp)
            .height(3.dp)
    }
    Box(
        modifier = modifier
            .then(
                if (isVerticalDivider) Modifier.width(10.dp).fillMaxHeight()
                else Modifier.fillMaxWidth().height(10.dp),
            )
            .background(Color(0xFF050912).copy(alpha = if (dragging) 0.72f else 0.42f))
            .pointerInput(isVerticalDivider) {
                detectTapGestures(
                    onDoubleTap = { onDoubleTapReset() },
                )
            }
            .pointerInput(isVerticalDivider) {
                detectDragGestures(
                    onDragStart = {
                        dragging = true
                        onDragStart()
                    },
                    onDragEnd = {
                        dragging = false
                        onDragEnd()
                    },
                    onDragCancel = {
                        dragging = false
                        onDragEnd()
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        onDragDelta(if (isVerticalDivider) dragAmount.x else dragAmount.y)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = handleModifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (dragging) Color(0xFF60A5FA) else Color.White.copy(alpha = 0.42f)),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OneStepMainStage(
    mainSlot: WorkspaceSlotItem?,
    slotAspect: SlotAspect,
    isPortraitLayout: Boolean,
    showingLauncher: Boolean,
    hasOverlay: Boolean = false,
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
    onOpenSettings: () -> Unit,
    onOpenTransfer: () -> Unit = {},
    transferItemCount: Int = 0,
    onCloseMain: () -> Unit,
    hideBuiltInAlphabetRail: Boolean = false,
    transitionBounds: WorkspaceSlotBounds? = null,
    modifier: Modifier = Modifier,
) {
    val mainZoneModifier = modifier.onGloballyPositioned {
        transitionBounds?.update(MainZone, it.boundsInRoot())
    }
    if (!showingLauncher && mainSlot != null) {
        Box(
            modifier = mainZoneModifier
                .clipToBounds()
                .background(Color.Black),
        )
    } else {
        var searchExpanded by remember { mutableStateOf(false) }
        var showAllApps by remember { mutableStateOf(false) }
        var selectedLetter by remember { mutableStateOf<Char?>(null) }
        var orbTransition by remember { mutableStateOf<GraceOrbTransition?>(null) }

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

        BackHandler(enabled = !hasOverlay && (selectedLetter != null || searchExpanded || showAllApps)) {
            when {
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
        LaunchedEffect(Unit) {
            while (true) {
                val now = java.time.LocalDateTime.now()
                clockText = timeFmt.format(now)
                dateText = dateFmt.format(now)
                val delayMs = ((60 - now.second) * 1000L - now.nano / 1_000_000L).coerceAtLeast(250L)
                kotlinx.coroutines.delay(delayMs)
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
                .drawBehind {
                    val alpha = when {
                        searchExpanded -> 0.36f * searchDimState.value * (searchTransition?.searchBackground ?: 1f)
                        drawerOpen -> 0.32f * homeListMotion.drawer.value.x
                        else -> 0.36f * searchDimState.value
                    }
                    if (alpha > 0.001f) {
                        drawRect(Color.Black.copy(alpha = alpha))
                    }
                }
                .padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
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
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                            style = TextStyle(
                                color = Color.White.copy(alpha = 0.84f),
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
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .onGloballyPositioned { coords ->
                                searchTransition?.searchBounds = coords.boundsInRoot()
                            }
                            .graphicsLayer {
                                alpha = searchTransition?.searchBarAlpha ?: 1f
                            }
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xFF0F172A).copy(alpha = 0.84f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(14.dp),
                        )
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                            cursorBrush = SolidColor(Color.White),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(searchFocusRequester),
                            decorationBox = { inner ->
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "搜索应用名或拼音首字母（如 wx）…",
                                        color = Color.White.copy(alpha = 0.5f),
                                        fontSize = 11.5.sp,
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
                                tint = Color.White.copy(alpha = 0.75f),
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { onSearchQueryChange("") },
                            )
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
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { selectedLetter = null }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                } else if (showAllApps && searchQuery.isBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "全部应用 (${apps.size})",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "· 返回收藏",
                            color = Color(0xFF93C5FD),
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { showAllApps = false }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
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
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = searchTransition?.searchResultsAlpha ?: 1f
                                },
                            contentPadding = PaddingValues(top = 4.dp, bottom = 72.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(apps, key = { "search-${it.uniqueUiKey}" }) { app ->
                                NiagaraAppRow(
                                    app = app,
                                    isRunning = app.appKey in activePackages,
                                    onClick = { onAppClick(app) },
                                    onLongClick = onAppLongClick,
                                    modifier = Modifier.animateItem(),
                                )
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
                                contentPadding = PaddingValues(top = 4.dp, bottom = 72.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                item(key = "niagara-spacer") {
                                    Spacer(modifier = Modifier.height(if (isPortraitLayout) 28.dp else 6.dp))
                                }
                                items(favoriteApps, key = { "fav-${it.uniqueUiKey}" }) { app ->
                                    NiagaraAppRow(
                                        app = app,
                                        isRunning = app.appKey in activePackages,
                                        onClick = { onAppClick(app) },
                                        onLongClick = onAppLongClick,
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                                if (apps.size > favoriteApps.size) {
                                    item(key = "niagara-all-entry") {
                                        Row(
                                            modifier = Modifier
                                                .padding(top = 8.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable { showAllApps = true }
                                                .padding(horizontal = 6.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = "▸ 全部应用（共 ${apps.size} 个）",
                                                color = Color.White.copy(alpha = 0.72f),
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
                                contentPadding = PaddingValues(top = 4.dp, bottom = 72.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(drawerApps, key = { "drawer-${it.uniqueUiKey}" }) { app ->
                                    NiagaraAppRow(
                                        app = app,
                                        isRunning = app.appKey in activePackages,
                                        onClick = { onAppClick(app) },
                                        onLongClick = onAppLongClick,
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
                    .padding(end = 46.dp, bottom = 12.dp),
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
    val pressScaleState = animateFloatAsState(
        targetValue = if (isPressed) 0.965f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
        label = "rowPressScale",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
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
                    contentDescription = app.label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Apps,
                    contentDescription = app.label,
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

@Composable
internal fun OneStepPortraitSidePane(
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
    onClosePortrait: () -> Unit,
    transitionBounds: WorkspaceSlotBounds? = null,
    modifier: Modifier = Modifier,
) {
    val sideZoneModifier = modifier.onGloballyPositioned {
        transitionBounds?.update(SideZone, it.boundsInRoot())
    }
    if (slot != null) {
        Box(modifier = sideZoneModifier.background(Color(0xFF0A0F1A)))
    } else {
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
                    items(suggestedApps, key = { "side-${it.uniqueUiKey}" }) { app ->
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
    transitionBounds: WorkspaceSlotBounds? = null,
    scrollState: ScrollState = rememberScrollState(),
    highlightedDropIndex: Int? = null,
    modifier: Modifier = Modifier,
) {
    transitionBounds?.topStripVertical = true
    transitionBounds?.topStripInfinite = infiniteWindows
    if (!infiniteWindows) {
        val visibleCount = maxOf(
            PORTRAIT_VISIBLE_SUB_SLOTS,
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
            val divisor = if (slots.count { it != null } >= PORTRAIT_VISIBLE_SUB_SLOTS || slots.size > PORTRAIT_VISIBLE_SUB_SLOTS) {
                3.22f
            } else {
                PORTRAIT_VISIBLE_SUB_SLOTS.toFloat()
            }
            val cellHeight = ((maxHeight - gap * (PORTRAIT_VISIBLE_SUB_SLOTS - 1)) / divisor)
                .coerceAtLeast(80.dp)
            with(density) {
                transitionBounds?.topStripCellHeightPx = cellHeight.toPx()
                transitionBounds?.topStripGapPx = gap.toPx()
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
    transitionBounds: WorkspaceSlotBounds? = null,
    modifier: Modifier = Modifier,
) {
    if (collapsed) {
        Box(
            modifier = modifier
                .height(totalHeight)
                .clipToBounds()
                .background(Color(0xFF0C1424))
                .clickable(onClick = onToggleCollapsed),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val slotIconBmp = slot?.let { rememberAppIcon(it.app.packageName, it.app.activityName, it.app.userId) }
                if (slotIconBmp != null) {
                    Image(
                        bitmap = slotIconBmp,
                        contentDescription = slot.app.label,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "展开横屏播放区",
                        tint = Color(0xFF60A5FA),
                        modifier = Modifier.size(16.dp),
                    )
                }
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = "展开横屏播放区",
                    tint = Color(0xFF93C5FD),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        return
    }

    val mediaZoneModifier = modifier
        .height(totalHeight)
        .clipToBounds()
        .onGloballyPositioned { transitionBounds?.update(SideZone, it.boundsInRoot()) }

    if (slot != null) {
        Box(modifier = mediaZoneModifier.background(Color(0xFF0A0F1A)))
    } else {
        DeskLiquidGlassBox(
            modifier = mediaZoneModifier,
            shape = RectangleShape,
            cornerRadius = 0.dp,
            showBorder = false,
            tintColor = Color(0xFF0C1424),
            tintAlpha = 0.78f,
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
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color(0xFF60A5FA),
                        modifier = Modifier.size(15.dp),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (mainHasApp) {
                            HeaderIconBtn(
                                icon = Icons.Default.VerticalAlignTop,
                                contentDesc = "移入主应用",
                                active = true,
                                onClick = onMoveMainToMedia,
                            )
                        }
                        HeaderIconBtn(
                            icon = Icons.Default.KeyboardArrowUp,
                            contentDesc = "折叠播放区",
                            onClick = onToggleCollapsed,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(suggestedApps, key = { "media-${it.uniqueUiKey}" }) { app ->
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
            }
        }
    }
}
