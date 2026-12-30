package com.qingke.desk.shell

import android.content.pm.ActivityInfo
import com.qingke.desk.hosting.SlotOrientationRequest
import com.qingke.desk.hosting.computeSplitPaneViewportSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StageSplitEngineTest {

    @Test
    fun computeMultiStageBoxesDpCoversAllModesWithoutOverlapOrGaps() {
        val w = 412f
        val h = 860f
        val gap = 10f

        // 上下双窗
        val v2 = computeMultiStageBoxesDp(
            mode = MultiStageMode.SPLIT_VERTICAL_2,
            stageWidthDp = w,
            stageHeightDp = h,
            ratios = StageSplitRatios(topSectionRatio = 0.25f),
            dividerThicknessDp = gap,
        )
        assertEquals(2, v2.size)
        assertEquals(StagePaneRole.TOP_1, v2[0].role)
        assertEquals(StagePaneRole.BOTTOM_1, v2[1].role)
        assertEquals(w, v2[0].widthDp, 0.01f)
        assertEquals(w, v2[1].widthDp, 0.01f)
        assertEquals(h, v2[0].heightDp + gap + v2[1].heightDp, 0.1f)
        assertEquals(v2[0].topDp + v2[0].heightDp + gap, v2[1].topDp, 0.01f)

        // 两横两竖 T 型四窗
        val quad = computeMultiStageBoxesDp(
            mode = MultiStageMode.SPLIT_2H_2V,
            stageWidthDp = w,
            stageHeightDp = h,
            ratios = StageSplitRatios(topSectionRatio = 0.46f, topInnerRatio = 0.55f, bottomLeftRatio = 0.62f),
            dividerThicknessDp = gap,
        )
        assertEquals(4, quad.size)
        val top1 = quad.first { it.role == StagePaneRole.TOP_1 }
        val top2 = quad.first { it.role == StagePaneRole.TOP_2 }
        val botL = quad.first { it.role == StagePaneRole.BOTTOM_LEFT }
        val botR = quad.first { it.role == StagePaneRole.BOTTOM_RIGHT }

        // 上两横全宽，上下无重叠
        assertEquals(w, top1.widthDp, 0.01f)
        assertEquals(w, top2.widthDp, 0.01f)
        assertEquals(top1.topDp + top1.heightDp + gap, top2.topDp, 0.01f)
        assertEquals(top2.topDp + top2.heightDp + gap, botL.topDp, 0.1f)
        assertEquals(botL.topDp, botR.topDp, 0.01f)
        assertEquals(botL.heightDp, botR.heightDp, 0.01f)
        // 下两竖左右并排，总宽之和 + 分割线 == 总宽
        assertEquals(w, botL.widthDp + gap + botR.widthDp, 0.1f)
        assertEquals(botL.leftDp + botL.widthDp + gap, botR.leftDp, 0.01f)
        assertTrue(botL.widthDp > botR.widthDp)
    }

    @Test
    fun computeDividerDragRangeDynamicallyAdaptsToAppLimits() {
        val defaultLimits = mapOf(
            StagePaneRole.TOP_1 to computeAppWindowLimitSpec(
                manifestMinWidthDp = 0f,
                manifestMinHeightDp = 0f,
                manifestMinAspect = null,
                manifestMaxAspect = null,
                manifestOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                runtimeOrientation = SlotOrientationRequest.LANDSCAPE,
                isGame = false,
                isDensitySensitive = false,
                role = StagePaneRole.TOP_1,
            ),
            StagePaneRole.BOTTOM_LEFT to computeAppWindowLimitSpec(
                manifestMinWidthDp = 0f,
                manifestMinHeightDp = 0f,
                manifestMinAspect = null,
                manifestMaxAspect = null,
                manifestOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                runtimeOrientation = SlotOrientationRequest.PORTRAIT,
                isGame = false,
                isDensitySensitive = false,
                role = StagePaneRole.BOTTOM_LEFT,
            ),
            StagePaneRole.BOTTOM_RIGHT to computeAppWindowLimitSpec(
                manifestMinWidthDp = 360f,
                manifestMinHeightDp = 420f,
                manifestMinAspect = null,
                manifestMaxAspect = null,
                manifestOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                runtimeOrientation = SlotOrientationRequest.PORTRAIT,
                isGame = false,
                isDensitySensitive = true,
                role = StagePaneRole.BOTTOM_RIGHT,
            ),
        )

        val lrRange = computeDividerDragRange(
            dividerId = SplitDividerId.BOTTOM_INNER,
            mode = MultiStageMode.SPLIT_1H_2V,
            stageWidthDp = 412f,
            stageHeightDp = 860f,
            currentRatios = StageSplitRatios.defaultFor(MultiStageMode.SPLIT_1H_2V),
            paneLimits = defaultLimits,
        )
        // 允许在限度内大范围自由拖动，而不是锁死固定比例
        assertTrue(lrRange.maxRatio - lrRange.minRatio >= 0.25f)
        // 右侧应用有更高的 Manifest/密度敏感最小宽度，因此右侧保底更宽 -> maxRatio 应低于纯对称上限
        assertTrue(lrRange.maxRatio < 0.72f)
        assertEquals(lrRange.minRatio, lrRange.clamp(0.01f), 0.0001f)
        assertEquals(lrRange.maxRatio, lrRange.clamp(0.99f), 0.0001f)
        // 自由中间值保持原样不被强行吸附
        val (freeVal, snapped) = applySoftSnapIfClose(0.413f, lrRange)
        assertFalse(snapped)
        assertEquals(0.413f, freeVal, 0.0001f)
        // 仅在极近邻 50% 时轻吸附
        val (nearMid, snappedMid) = applySoftSnapIfClose(0.506f, lrRange)
        assertTrue(snappedMid)
        assertEquals(0.50f, nearMid, 0.0001f)
    }

    @Test
    fun comboPresetRoundTripSerializationPreservesModeAppsAndRatios() {
        val original = WorkspaceComboPreset(
            id = "combo-42",
            name = "两横两竖 · 追剧双聊",
            mode = MultiStageMode.SPLIT_2H_2V,
            appKeys = listOf("tv.danmaku.bili", "com.tencent.qqmusic", "com.tencent.mm", "com.tencent.mobileqq"),
            ratios = StageSplitRatios(topSectionRatio = 0.44f, topInnerRatio = 0.56f, bottomLeftRatio = 0.64f),
        )
        val raw = original.serialize()
        val parsed = WorkspaceComboPreset.deserialize(raw)
        assertNotNull(parsed)
        assertEquals(original.id, parsed!!.id)
        assertEquals(original.name, parsed.name)
        assertEquals(original.mode, parsed.mode)
        assertEquals(original.appKeys, parsed.appKeys)
        assertEquals(original.ratios.topSectionRatio, parsed.ratios.topSectionRatio, 0.001f)
        assertEquals(original.ratios.topInnerRatio, parsed.ratios.topInnerRatio, 0.001f)
        assertEquals(original.ratios.bottomLeftRatio, parsed.ratios.bottomLeftRatio, 0.001f)

        assertNull(WorkspaceComboPreset.deserialize("bad|only|single|a"))
    }

    @Test
    fun buildSuggestedComboPresetsCreatesUpToThreeTemplatesFromInstalledApps() {
        val apps = listOf(
            InstalledLauncherApp("tv.danmaku.bili", ".Main", "哔哩哔哩", 94),
            InstalledLauncherApp("com.tencent.qqmusic", ".Main", "QQ音乐", 98),
            InstalledLauncherApp("com.tencent.mm", ".Main", "微信", 92),
            InstalledLauncherApp("com.tencent.mobileqq", ".Main", "QQ", 85),
        )
        val presets = buildSuggestedComboPresets(apps)
        assertEquals(3, presets.size)
        assertTrue(presets.any { it.mode == MultiStageMode.SPLIT_VERTICAL_2 })
        assertTrue(presets.any { it.mode == MultiStageMode.SPLIT_1H_2V })
        val quad = presets.first { it.mode == MultiStageMode.SPLIT_2H_2V }
        assertEquals(4, quad.appKeys.size)
        assertEquals("tv.danmaku.bili", quad.appKeys[0])
        assertEquals("com.tencent.qqmusic", quad.appKeys[1])
        assertEquals("com.tencent.mm", quad.appKeys[2])
        assertEquals("com.tencent.mobileqq", quad.appKeys[3])
    }

    @Test
    fun resolveMultiStageBackTargetSlotIdPrefersLastTouchedInStage() {
        val active = listOf("slot-a", "slot-b", "slot-c", "slot-d")
        assertEquals("slot-c", resolveMultiStageBackTargetSlotId("slot-c", active))
        assertEquals("slot-a", resolveMultiStageBackTargetSlotId("slot-gone", active))
        assertEquals("fallback-1", resolveMultiStageBackTargetSlotId("slot-gone", emptyList(), "fallback-1"))
    }

    @Test
    fun computeSplitPaneViewportSpecProtectsQqDensityAndLocksExistingDpi() {
        // QQ 在半屏窄竖格中必须对齐宿主物理 DPI（如 560），避免 checkChangeOfSysDensity 自杀
        val qqSpec = computeSplitPaneViewportSpec(
            packageName = "com.tencent.mobileqq",
            paneWidthPx = 620,
            paneHeightPx = 1350,
            hostWidthPx = 1264,
            hostHeightPx = 2780,
            hostDensityDpi = 560,
            lockedDensityDpi = 560,
            preferLandscape = false,
        )
        assertEquals(560, qqSpec.densityDpi)
        assertTrue(qqSpec.logicalHeight > qqSpec.logicalWidth)

        // 普通应用在已锁定 DPI 调比例时维持 lockedDensityDpi 不变，并保证最小宽度 >= 360dp
        val wxSpec = computeSplitPaneViewportSpec(
            packageName = "com.tencent.mm",
            paneWidthPx = 540,
            paneHeightPx = 1300,
            hostWidthPx = 1264,
            hostHeightPx = 2780,
            hostDensityDpi = 560,
            lockedDensityDpi = 320,
            preferLandscape = false,
        )
        assertEquals(320, wxSpec.densityDpi)
        assertTrue(wxSpec.logicalWidth >= 720) // 360dp @ 320dpi = 720px
        assertTrue(wxSpec.logicalHeight > wxSpec.logicalWidth)
    }
}
