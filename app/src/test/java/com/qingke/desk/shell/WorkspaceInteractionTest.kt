package com.qingke.desk.shell

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.core.data.adjustLandscapeSideRatio
import com.qingke.desk.core.data.adjustPortraitMainRatio
import com.qingke.desk.hosting.SlotOrientationRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceInteractionTest {

    @Test
    fun resolveTopDragDropTarget_handlesTopMainSideAndSelf() {
        val topRects = mapOf(
            0 to Rect(0f, 0f, 100f, 80f),
            1 to Rect(102f, 0f, 202f, 80f),
            2 to Rect(204f, 0f, 304f, 80f),
        )
        val topStrip = Rect(0f, 0f, 400f, 80f)
        val mainRect = Rect(0f, 82f, 300f, 600f)
        val sideRect = Rect(302f, 0f, 450f, 600f)

        // 拖动在自身槽位内不触发
        assertNull(
            resolveTopDragDropTarget(0, 4, Offset(50f, 40f), topRects, topStrip, mainRect, sideRect),
        )
        // 拖到第 2 格
        assertEquals(
            TopDragDropTarget.TopSlot(2),
            resolveTopDragDropTarget(0, 4, Offset(250f, 40f), topRects, topStrip, mainRect, sideRect),
        )
        // 拖到主屏
        assertEquals(
            TopDragDropTarget.MainStage,
            resolveTopDragDropTarget(0, 4, Offset(150f, 300f), topRects, topStrip, mainRect, sideRect),
        )
        // 拖到侧窗
        assertEquals(
            TopDragDropTarget.SideStage,
            resolveTopDragDropTarget(0, 4, Offset(360f, 300f), topRects, topStrip, mainRect, sideRect),
        )
    }

    @Test
    fun adjustLandscapeSideRatio_respectsDirectionAndBounds() {
        // mainOnRight = false：侧窗在右，向左拖 (delta < 0) 应增大侧窗比例
        val expanded = adjustLandscapeSideRatio(0.27f, dragDeltaPx = -100f, containerWidthPx = 1000f, mainOnRight = false)
        assertTrue(expanded > 0.27f)
        // mainOnRight = true：侧窗在左，向右拖 (delta > 0) 应增大侧窗比例
        val expandedLeft = adjustLandscapeSideRatio(0.27f, dragDeltaPx = 100f, containerWidthPx = 1000f, mainOnRight = true)
        assertEquals(expanded, expandedLeft, 0.0001f)

        // 夹紧边界
        assertEquals(
            ShellSettings.MAX_LANDSCAPE_SIDE_RATIO,
            adjustLandscapeSideRatio(0.50f, dragDeltaPx = 500f, containerWidthPx = 1000f, mainOnRight = true),
            0.0001f,
        )
        assertEquals(
            ShellSettings.MIN_LANDSCAPE_SIDE_RATIO,
            adjustLandscapeSideRatio(0.25f, dragDeltaPx = -500f, containerWidthPx = 1000f, mainOnRight = true),
            0.0001f,
        )
    }

    @Test
    fun adjustPortraitMainRatio_respectsDirectionAndBounds() {
        // mainOnRight = false：主屏在上，向下拖 (delta > 0) 应增大主屏比例
        val expanded = adjustPortraitMainRatio(0.57f, dragDeltaPx = 100f, containerHeightPx = 1000f, mainOnRight = false)
        assertTrue(expanded > 0.57f)
        // mainOnRight = true：主屏在下，向上拖 (delta < 0) 应增大主屏比例
        val expandedBottom = adjustPortraitMainRatio(0.57f, dragDeltaPx = -100f, containerHeightPx = 1000f, mainOnRight = true)
        assertEquals(expanded, expandedBottom, 0.0001f)

        assertEquals(
            ShellSettings.MAX_PORTRAIT_MAIN_RATIO,
            adjustPortraitMainRatio(0.70f, dragDeltaPx = 500f, containerHeightPx = 1000f, mainOnRight = false),
            0.0001f,
        )
        assertEquals(
            ShellSettings.MIN_PORTRAIT_MAIN_RATIO,
            adjustPortraitMainRatio(0.35f, dragDeltaPx = -500f, containerHeightPx = 1000f, mainOnRight = false),
            0.0001f,
        )
    }

    @Test
    fun resolveActiveInputTargetTracksMainAndSideSlots() {
        val mainApp = InstalledLauncherApp(packageName = "com.tencent.mm", activityName = ".ui.LauncherUI", label = "微信", categoryScore = 1)
        val sideApp = InstalledLauncherApp(packageName = "com.tencent.mobileqq", activityName = ".activity.SplashActivity", label = "QQ", categoryScore = 1)
        val mainSlot = WorkspaceSlotItem("slot-main", mainApp)
        val sideSlot = WorkspaceSlotItem("slot-side", sideApp)

        assertEquals(mainSlot, resolveActiveInputTarget(mainSlot, mainSlot, showingLauncherInMain = false, sideSlot = sideSlot))
        assertNull(resolveActiveInputTarget(mainSlot, mainSlot, showingLauncherInMain = true, sideSlot = sideSlot))
        assertEquals(sideSlot, resolveActiveInputTarget(sideSlot, mainSlot, showingLauncherInMain = true, sideSlot = sideSlot))
        assertNull(resolveActiveInputTarget(sideSlot, mainSlot, showingLauncherInMain = false, sideSlot = null))
        assertNull(resolveActiveInputTarget(null, mainSlot, showingLauncherInMain = false, sideSlot = sideSlot))
    }

    @Test
    fun computePortraitCinemaMetricsKeepsExact16To9And25To75Split() {
        val expanded = computePortraitCinemaMetrics(
            effectiveWidthDp = 400f,
            bodyHeightDp = 880f,
            gapDp = 0f,
            mediaCollapsed = false,
            mediaBarHeightDp = 0f,
            collapsedBarHeightDp = 40f,
        )
        assertEquals(225f, expanded.topMediaVideoHeightDp, 0.1f)
        assertEquals(225f, expanded.topMediaTotalHeightDp, 0.1f)
        assertEquals(100f, expanded.sideRailWidthDp, 0.1f)
        assertEquals(300f, expanded.mainStageWidthDp, 0.1f)
        assertEquals(655f, expanded.bottomHeightDp, 0.1f)

        val collapsed = computePortraitCinemaMetrics(
            effectiveWidthDp = 400f,
            bodyHeightDp = 880f,
            gapDp = 0f,
            mediaCollapsed = true,
            mediaBarHeightDp = 0f,
            collapsedBarHeightDp = 40f,
        )
        assertEquals(0f, collapsed.topMediaVideoHeightDp, 0.01f)
        assertEquals(40f, collapsed.topMediaTotalHeightDp, 0.1f)
        assertEquals(840f, collapsed.bottomHeightDp, 0.1f)
    }

    @Test
    fun resolveTopDragDropTargetVerticalStripHitsSideMediaAndMain() {
        val stripRect = androidx.compose.ui.geometry.Rect(0f, 300f, 100f, 900f)
        val slotRects = mapOf(
            0 to androidx.compose.ui.geometry.Rect(0f, 300f, 100f, 500f),
            1 to androidx.compose.ui.geometry.Rect(0f, 500f, 100f, 700f),
            2 to androidx.compose.ui.geometry.Rect(0f, 700f, 100f, 900f),
        )
        val sideMediaRect = androidx.compose.ui.geometry.Rect(0f, 0f, 400f, 250f)
        val mainRect = androidx.compose.ui.geometry.Rect(102f, 300f, 400f, 900f)

        assertEquals(
            TopDragDropTarget.TopSlot(2),
            resolveTopDragDropTarget(
                fromIndex = 0,
                slotCount = 3,
                dragCenter = androidx.compose.ui.geometry.Offset(50f, 780f),
                topSlotRects = slotRects,
                topStripRect = stripRect,
                mainRect = mainRect,
                sideRect = sideMediaRect,
                verticalStrip = true,
            ),
        )
        assertEquals(
            TopDragDropTarget.SideStage,
            resolveTopDragDropTarget(
                fromIndex = 0,
                slotCount = 3,
                dragCenter = androidx.compose.ui.geometry.Offset(200f, 120f),
                topSlotRects = slotRects,
                topStripRect = stripRect,
                mainRect = mainRect,
                sideRect = sideMediaRect,
                verticalStrip = true,
            ),
        )
        assertEquals(
            TopDragDropTarget.MainStage,
            resolveTopDragDropTarget(
                fromIndex = 0,
                slotCount = 3,
                dragCenter = androidx.compose.ui.geometry.Offset(250f, 600f),
                topSlotRects = slotRects,
                topStripRect = stripRect,
                mainRect = mainRect,
                sideRect = sideMediaRect,
                verticalStrip = true,
            ),
        )
    }

    @Test
    fun evaluateAutoMediaOrientationActionPromotesAndDemotesWithCooldown() {
        // 1. 主屏从竖屏进入横屏 -> 触发升顶
        assertEquals(
            AutoMediaOrientationAction.PromoteMainToTopMedia("slot-1"),
            evaluateAutoMediaOrientationAction(
                enabled = true,
                isPortraitLayout = true,
                showingLauncherInMain = false,
                mainFullscreen = false,
                mainSlotId = "slot-1",
                mainOrientation = SlotOrientationRequest.LANDSCAPE,
                previousMainOrientation = SlotOrientationRequest.PORTRAIT,
                topMediaSlotId = null,
                topMediaOrientation = SlotOrientationRequest.UNSPECIFIED,
                autoPromotedMediaSlotId = null,
                nowMs = 5000L,
                promoteCooldownUntilMs = 0L,
                demoteCooldownUntilMs = 0L,
            ),
        )

        // 2. 持续处于横屏（非边沿变化）-> 不重复触发
        assertEquals(
            AutoMediaOrientationAction.None,
            evaluateAutoMediaOrientationAction(
                enabled = true,
                isPortraitLayout = true,
                showingLauncherInMain = false,
                mainFullscreen = false,
                mainSlotId = "slot-1",
                mainOrientation = SlotOrientationRequest.LANDSCAPE,
                previousMainOrientation = SlotOrientationRequest.LANDSCAPE,
                topMediaSlotId = null,
                topMediaOrientation = SlotOrientationRequest.UNSPECIFIED,
                autoPromotedMediaSlotId = null,
                nowMs = 5000L,
                promoteCooldownUntilMs = 0L,
                demoteCooldownUntilMs = 0L,
            ),
        )

        // 3. 升顶冷却期内即使方向短暂抖动 -> 不误降回
        assertEquals(
            AutoMediaOrientationAction.None,
            evaluateAutoMediaOrientationAction(
                enabled = true,
                isPortraitLayout = true,
                showingLauncherInMain = true,
                mainFullscreen = false,
                mainSlotId = null,
                mainOrientation = SlotOrientationRequest.UNSPECIFIED,
                previousMainOrientation = SlotOrientationRequest.UNSPECIFIED,
                topMediaSlotId = "slot-1",
                topMediaOrientation = SlotOrientationRequest.PORTRAIT,
                autoPromotedMediaSlotId = "slot-1",
                nowMs = 5500L,
                promoteCooldownUntilMs = 6000L,
                demoteCooldownUntilMs = 0L,
            ),
        )

        // 4. 冷却期过后退出横屏 -> 自动降回主屏并折叠
        assertEquals(
            AutoMediaOrientationAction.DemoteTopMediaToMainAndCollapse("slot-1"),
            evaluateAutoMediaOrientationAction(
                enabled = true,
                isPortraitLayout = true,
                showingLauncherInMain = true,
                mainFullscreen = false,
                mainSlotId = null,
                mainOrientation = SlotOrientationRequest.UNSPECIFIED,
                previousMainOrientation = SlotOrientationRequest.UNSPECIFIED,
                topMediaSlotId = "slot-1",
                topMediaOrientation = SlotOrientationRequest.PORTRAIT,
                autoPromotedMediaSlotId = "slot-1",
                nowMs = 6200L,
                promoteCooldownUntilMs = 6000L,
                demoteCooldownUntilMs = 0L,
            ),
        )

        // 5. 手动放入顶部的槽位（非自动升顶）-> 退出横屏不误降回
        assertEquals(
            AutoMediaOrientationAction.None,
            evaluateAutoMediaOrientationAction(
                enabled = true,
                isPortraitLayout = true,
                showingLauncherInMain = true,
                mainFullscreen = false,
                mainSlotId = null,
                mainOrientation = SlotOrientationRequest.UNSPECIFIED,
                previousMainOrientation = SlotOrientationRequest.UNSPECIFIED,
                topMediaSlotId = "slot-manual",
                topMediaOrientation = SlotOrientationRequest.PORTRAIT,
                autoPromotedMediaSlotId = null,
                nowMs = 6200L,
                promoteCooldownUntilMs = 0L,
                demoteCooldownUntilMs = 0L,
            ),
        )

        // 6. 关闭开关或横屏模式 -> 不触发
        assertEquals(
            AutoMediaOrientationAction.None,
            evaluateAutoMediaOrientationAction(
                enabled = false,
                isPortraitLayout = true,
                showingLauncherInMain = false,
                mainFullscreen = false,
                mainSlotId = "slot-1",
                mainOrientation = SlotOrientationRequest.LANDSCAPE,
                previousMainOrientation = SlotOrientationRequest.PORTRAIT,
                topMediaSlotId = null,
                topMediaOrientation = SlotOrientationRequest.UNSPECIFIED,
                autoPromotedMediaSlotId = null,
                nowMs = 5000L,
                promoteCooldownUntilMs = 0L,
                demoteCooldownUntilMs = 0L,
            ),
        )

        // 7. 过渡期（isTransitioning = true）-> 屏蔽重复触发
        assertEquals(
            AutoMediaOrientationAction.None,
            evaluateAutoMediaOrientationAction(
                enabled = true,
                isPortraitLayout = true,
                showingLauncherInMain = true,
                mainFullscreen = false,
                mainSlotId = null,
                mainOrientation = SlotOrientationRequest.UNSPECIFIED,
                previousMainOrientation = SlotOrientationRequest.UNSPECIFIED,
                topMediaSlotId = "slot-1",
                topMediaOrientation = SlotOrientationRequest.PORTRAIT,
                autoPromotedMediaSlotId = "slot-1",
                nowMs = 6200L,
                promoteCooldownUntilMs = 6000L,
                demoteCooldownUntilMs = 0L,
                isTransitioning = true,
            ),
        )

        // 8. 手动点返回主屏时，若仍在横屏则先发返回键退出全屏
        assertTrue(shouldSendBackBeforeDemote(SlotOrientationRequest.LANDSCAPE, initiatedByManualReturn = true))
        assertFalse(shouldSendBackBeforeDemote(SlotOrientationRequest.PORTRAIT, initiatedByManualReturn = true))
        assertFalse(shouldSendBackBeforeDemote(SlotOrientationRequest.LANDSCAPE, initiatedByManualReturn = false))
    }

    @Test
    fun compactSubSlotsShiftsLowerSlotsUpwardWithoutGaps() {
        val a = WorkspaceSlotItem("s1", InstalledLauncherApp("com.a", ".A", "A", categoryScore = 1))
        val b = WorkspaceSlotItem("s2", InstalledLauncherApp("com.b", ".B", "B", categoryScore = 1))
        val c = WorkspaceSlotItem("s3", InstalledLauncherApp("com.c", ".C", "C", categoryScore = 1))
        val d = WorkspaceSlotItem("s4", InstalledLauncherApp("com.d", ".D", "D", categoryScore = 1))
        val e = WorkspaceSlotItem("s5", InstalledLauncherApp("com.e", ".E", "E", categoryScore = 1))

        assertEquals(
            listOf(b, c, null, null),
            compactSubSlots(listOf(null, b, c, null), minSize = 4, infiniteWindows = false),
        )
        assertEquals(
            listOf(a, c, d, null),
            compactSubSlots(listOf(a, null, c, d), minSize = 4, infiniteWindows = false),
        )
        assertEquals(
            listOf(b, c, d, e),
            compactSubSlots(listOf(null, b, c, d, e), minSize = 4, infiniteWindows = true),
        )
    }
}
