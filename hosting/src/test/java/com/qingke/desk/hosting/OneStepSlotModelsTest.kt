package com.qingke.desk.hosting

import com.qingke.desk.hosting.ui.computeSlotTextureProjection
import com.qingke.desk.hosting.ui.mapViewPointToVirtualDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneStepSlotModelsTest {

    @Test
    fun preservesNativeResolutionWhenKeyboardShrinksHeight() {
        val portraitIme = computeAdaptiveViewportSpec(
            viewWidthPx = 1080,
            viewHeightPx = 680,
            hostDensityDpi = 420,
        )
        assertEquals(1080, portraitIme.logicalWidth)
        assertEquals(680, portraitIme.logicalHeight)

        val landscapeIme = computeAdaptiveViewportSpec(
            viewWidthPx = 1920,
            viewHeightPx = 440,
            hostDensityDpi = 280,
        )
        assertEquals(1920, landscapeIme.logicalWidth)
        assertEquals(440, landscapeIme.logicalHeight)
    }

    @Test
    fun scalesUpTinyViewportsProportionallyWithoutExceeding2560() {
        val tiny = computeAdaptiveViewportSpec(
            viewWidthPx = 1000,
            viewHeightPx = 200,
            hostDensityDpi = 400,
        )
        assertEquals(1800, tiny.logicalWidth)
        assertEquals(360, tiny.logicalHeight)
    }

    @Test
    fun computeMatchedLandscapeMediaSpecPreservesDpiAndSmallestWidth() {
        val portrait = SlotViewportSpec(logicalWidth = 946, logicalHeight = 2482, densityDpi = 420)
        val landscape = computeMatchedLandscapeMediaSpec(portrait, aspectRatio = 16f / 9f)
        assertEquals(420, landscape.densityDpi)
        assertEquals(946, landscape.logicalHeight)
        assertEquals(1682, landscape.logicalWidth)
        assertEquals(16f / 9f, landscape.aspectRatio, 0.01f)
        val portraitSwDp = minOf(portrait.logicalWidth, portrait.logicalHeight) * 160f / portrait.densityDpi
        val landscapeSwDp = minOf(landscape.logicalWidth, landscape.logicalHeight) * 160f / landscape.densityDpi
        assertEquals(portraitSwDp, landscapeSwDp, 0.01f)
    }

    @Test
    fun computeFullscreenMatchedViewportSpecMatchesNativeRatioAndDp() {
        val fs = computeFullscreenMatchedViewportSpec(
            fullWidthPx = 1264,
            fullHeightPx = 2780,
            hostDensityDpi = 476,
            lockedDensityDpi = 420,
        )
        assertEquals(420, fs.densityDpi)
        assertEquals(1116, fs.logicalWidth)
        assertEquals(2454, fs.logicalHeight)
        assertEquals(1264f / 2780f, fs.aspectRatio, 0.002f)
        val nativeDpW = 1264f * 160f / 476f
        val fsDpW = fs.logicalWidth * 160f / fs.densityDpi
        assertEquals(nativeDpW, fsDpW, 1.5f)
    }

    @Test
    fun shouldResizeViewportForFullscreenSkipsGamesAndNearNativeAspect() {
        val tabletFullscreen = SlotViewportSpec(logicalWidth = 2560, logicalHeight = 1600, densityDpi = 280)
        val tabletMainWithSide = SlotViewportSpec(logicalWidth = 2232, logicalHeight = 1402, densityDpi = 315)
        val tabletMainNoSide = SlotViewportSpec(logicalWidth = 2560, logicalHeight = 1246, densityDpi = 315)
        assertFalse(shouldResizeViewportForFullscreen(tabletMainNoSide, tabletFullscreen, isGame = true))
        assertFalse(shouldResizeViewportForFullscreen(tabletMainWithSide, tabletFullscreen, isGame = false))
        assertTrue(shouldResizeViewportForFullscreen(tabletMainNoSide, tabletFullscreen, isGame = false))

        val phonePortraitMain = SlotViewportSpec(logicalWidth = 946, logicalHeight = 2482, densityDpi = 420)
        val phonePortraitFullscreen = SlotViewportSpec(logicalWidth = 1116, logicalHeight = 2454, densityDpi = 420)
        assertTrue(shouldResizeViewportForFullscreen(phonePortraitMain, phonePortraitFullscreen, isGame = false))
    }

    @Test
    fun hasGameEngineNativeLibDetectsUnityUnrealCocosAndIgnoresNormalApps() {
        assertTrue(hasGameEngineNativeLib(listOf("libunity.so", "libmain.so")))
        assertTrue(hasGameEngineNativeLib(listOf("libil2cpp.so")))
        assertTrue(hasGameEngineNativeLib(listOf("libUE4.so")))
        assertTrue(hasGameEngineNativeLib(listOf("libcocos2dlua.so")))
        assertFalse(hasGameEngineNativeLib(listOf("libmmkv.so", "libflutter.so", "libv8.so")))
    }

    @Test
    fun tabletNativeGameSpecMatchesFullScreenAspectAndDp() {
        val tabletSpec = computeAdaptiveViewportSpec(
            viewWidthPx = 2880,
            viewHeightPx = 1800,
            hostDensityDpi = 315,
        )
        assertEquals(2560, tabletSpec.logicalWidth)
        assertEquals(1600, tabletSpec.logicalHeight)
        assertEquals(280, tabletSpec.densityDpi)
        assertEquals(2880f / 1800f, tabletSpec.aspectRatio, 0.001f)
        val nativeDpW = 2880f * 160f / 315f
        val specDpW = tabletSpec.logicalWidth * 160f / tabletSpec.densityDpi
        assertEquals(nativeDpW, specDpW, 1.5f)
    }

    @Test
    fun shouldRebindSurfaceOnResizeDetectsOrientationFlipOnly() {
        assertTrue(shouldRebindSurfaceOnResize(2232, 1402, 754, 1748))
        assertTrue(shouldRebindSurfaceOnResize(754, 1748, 2232, 1402))
        // 同方向伸缩（如顶部播放区展开/收起导致高度变化）不再解绑 Surface，避免 OFF->ON 竞态黑屏
        assertFalse(shouldRebindSurfaceOnResize(948, 2500, 948, 1824))
        assertFalse(shouldRebindSurfaceOnResize(2560, 1246, 2560, 1600))
        assertFalse(shouldRebindSurfaceOnResize(2232, 1402, 2240, 1410))
        assertFalse(shouldRebindSurfaceOnResize(0, 0, 2232, 1402))
    }

    @Test
    fun computeSlotTextureProjectionAndTouchMappingHandleFitCenter() {
        val proj = computeSlotTextureProjection(
            viewWidth = 1264f,
            viewHeight = 1400f,
            bufferWidth = 1116,
            bufferHeight = 2454,
            centerCrop = false,
        )
        assertEquals(1f, proj.scaleY, 0.0001f)
        assertTrue(proj.scaleX < 1f)

        val (cx, cy) = mapViewPointToVirtualDisplay(
            vx = 632f,
            vy = 700f,
            viewWidth = 1264f,
            viewHeight = 1400f,
            bufferWidth = 1116,
            bufferHeight = 2454,
        )
        assertEquals(558f, cx, 0.5f)
        assertEquals(1227f, cy, 0.5f)
    }
}
