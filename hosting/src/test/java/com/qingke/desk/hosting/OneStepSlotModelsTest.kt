package com.qingke.desk.hosting

import android.view.MotionEvent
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

    @Test
    fun computeSlotTextureProjectionAndTouchMappingHandleBottomAnchorPan() {
        // 容器宽 800、原高 1600，被物理屏键盘压矮至 900；Buffer 为 1000x2000（同比例 1:2，验证非 1:1 分辨率亦精确对齐）
        val proj = computeSlotTextureProjection(
            viewWidth = 800f,
            viewHeight = 900f,
            bufferWidth = 1000,
            bufferHeight = 2000,
            centerCrop = false,
            bottomAnchorWhenHeightShrunk = true,
        )
        assertTrue(proj.bottomAnchored)
        assertEquals(1f, proj.scaleX, 0.0001f)
        assertEquals(1600f / 900f, proj.scaleY, 0.001f)
        assertEquals(-700f, proj.translateY, 0.5f)

        // 点击容器最底边（y = 900，即键盘上方打字栏底边）应映射到 Buffer 最底边（1999）
        val (bxBottom, byBottom) = mapViewPointToVirtualDisplay(
            vx = 400f,
            vy = 900f,
            viewWidth = 800f,
            viewHeight = 900f,
            bufferWidth = 1000,
            bufferHeight = 2000,
            bottomAnchorWhenHeightShrunk = true,
        )
        assertEquals(500f, bxBottom, 0.5f)
        assertEquals(1999f, byBottom, 1f)

        // 点击容器最顶边（y = 0）应映射到被裁出 700px 后的第一行像素（700 / 1600 * 2000 = 875）
        val (bxTop, byTop) = mapViewPointToVirtualDisplay(
            vx = 400f,
            vy = 0f,
            viewWidth = 800f,
            viewHeight = 900f,
            bufferWidth = 1000,
            bufferHeight = 2000,
            bottomAnchorWhenHeightShrunk = true,
        )
        assertEquals(500f, bxTop, 0.5f)
        assertEquals(875f, byTop, 0.5f)
    }

    @Test
    fun computeImeResizedViewportSpecPreservesWidthDpiAndPreventsPortraitFlip() {
        val portraitBase = SlotViewportSpec(logicalWidth = 810, logicalHeight = 1800, densityDpi = 420)
        // 正常竖屏弹键盘（剩余 810x1200）：精确缩放高度且保持宽度和 DPI 不变
        val resizedPortrait = computeImeResizedViewportSpec(
            baseSpec = portraitBase,
            shrunkViewWidthPx = 810,
            shrunkViewHeightPx = 1200,
        )
        assertEquals(810, resizedPortrait.logicalWidth)
        assertEquals(1200, resizedPortrait.logicalHeight)
        assertEquals(420, resizedPortrait.densityDpi)
        assertFalse(shouldRebindSurfaceOnResize(portraitBase.logicalWidth, portraitBase.logicalHeight, resizedPortrait.logicalWidth, resizedPortrait.logicalHeight))

        // 顶屏展开 + 大键盘（剩余 810x740 略低于宽度）：强制钳制在 logicalWidth + 4，避免竖屏应用被误翻转为横屏
        val clampedPortrait = computeImeResizedViewportSpec(
            baseSpec = portraitBase,
            shrunkViewWidthPx = 810,
            shrunkViewHeightPx = 740,
        )
        assertEquals(810, clampedPortrait.logicalWidth)
        assertTrue(clampedPortrait.logicalHeight > clampedPortrait.logicalWidth)
        assertEquals(814, clampedPortrait.logicalHeight)
        assertEquals(420, clampedPortrait.densityDpi)
        assertFalse(shouldRebindSurfaceOnResize(portraitBase.logicalWidth, portraitBase.logicalHeight, clampedPortrait.logicalWidth, clampedPortrait.logicalHeight))

        // 横屏主窗弹键盘（原本就是 w > h）：允许缩减到 540px 且不触发方向翻转
        val landscapeBase = SlotViewportSpec(logicalWidth = 1800, logicalHeight = 1080, densityDpi = 280)
        val resizedLandscape = computeImeResizedViewportSpec(
            baseSpec = landscapeBase,
            shrunkViewWidthPx = 1800,
            shrunkViewHeightPx = 540,
        )
        assertEquals(1800, resizedLandscape.logicalWidth)
        assertEquals(540, resizedLandscape.logicalHeight)
        assertEquals(280, resizedLandscape.densityDpi)
    }

    @Test
    fun resolveTouchFocusSyncActionSplitsFallbackAndLocalImePolicies() {
        // 方案 1/2（FALLBACK_DISPLAY = 1）键盘未弹出（hostImeVisible=false）：
        // ACTION_DOWN 不抢焦，放行 Display #0 MainActivity 完成 WINDOW_FOCUS_GAIN 锚定，杜绝冷启动 RemoteInsetsControlTarget(503) 截杀首次键盘；
        // 短按 ACTION_UP 注入前同步切回虚拟屏焦点（即便 elapsedSinceLastFocusMs 很短也必须聚焦）。
        assertEquals(
            TouchFocusSyncAction.NONE,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                actionMasked = MotionEvent.ACTION_DOWN,
                displayChanged = false,
                elapsedSinceLastFocusMs = 500L,
                elapsedSinceLastVerifyMs = 800L,
                hasCachedTaskId = true,
                hostImeVisible = false,
            ),
        )
        assertEquals(
            TouchFocusSyncAction.FAST_ONLY,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                actionMasked = MotionEvent.ACTION_UP,
                displayChanged = false,
                elapsedSinceLastFocusMs = 10L,
                elapsedSinceLastVerifyMs = 800L,
                hasCachedTaskId = true,
                gestureDurationMs = 60L,
                hostImeVisible = false,
            ),
        )
        assertEquals(
            TouchFocusSyncAction.FAST_AND_VERIFY,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                actionMasked = MotionEvent.ACTION_UP,
                displayChanged = false,
                elapsedSinceLastFocusMs = 500L,
                elapsedSinceLastVerifyMs = 3_500L,
                hasCachedTaskId = true,
                gestureDurationMs = 80L,
                hostImeVisible = false,
            ),
        )
        // 方案 1/2 键盘已弹出（hostImeVisible=true）：ACTION_DOWN 必须立即归还焦点，防止点击发送/滚列表误收起键盘
        assertEquals(
            TouchFocusSyncAction.FAST_ONLY,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                actionMasked = MotionEvent.ACTION_DOWN,
                displayChanged = false,
                elapsedSinceLastFocusMs = 500L,
                elapsedSinceLastVerifyMs = 800L,
                hasCachedTaskId = true,
                hostImeVisible = true,
            ),
        )
        assertEquals(
            TouchFocusSyncAction.FAST_AND_VERIFY,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                actionMasked = MotionEvent.ACTION_DOWN,
                displayChanged = false,
                elapsedSinceLastFocusMs = 500L,
                elapsedSinceLastVerifyMs = 3_500L,
                hasCachedTaskId = true,
                hostImeVisible = true,
            ),
        )
        // 键盘弹出态短按点击抬手（60ms）注入前补一次 O(1) 确认，抵消 Display #0 抢焦
        assertEquals(
            TouchFocusSyncAction.FAST_ONLY,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                actionMasked = MotionEvent.ACTION_UP,
                displayChanged = false,
                elapsedSinceLastFocusMs = 60L,
                elapsedSinceLastVerifyMs = 60L,
                hasCachedTaskId = true,
                gestureDurationMs = 60L,
                hostImeVisible = true,
            ),
        )
        // 长拖动抬手与 MOVE 不做多余聚焦
        assertEquals(
            TouchFocusSyncAction.NONE,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                actionMasked = MotionEvent.ACTION_UP,
                displayChanged = false,
                elapsedSinceLastFocusMs = 1_200L,
                elapsedSinceLastVerifyMs = 1_200L,
                hasCachedTaskId = true,
                gestureDurationMs = 1_200L,
                hostImeVisible = false,
            ),
        )
        assertEquals(
            TouchFocusSyncAction.NONE,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                actionMasked = MotionEvent.ACTION_MOVE,
                displayChanged = true,
                elapsedSinceLastFocusMs = 100L,
                elapsedSinceLastVerifyMs = 100L,
                hasCachedTaskId = true,
                hostImeVisible = true,
            ),
        )

        // 方案 3（LOCAL_IME = 0）：同屏连打键位零重复聚焦，仅切屏或清缓存后的首次 DOWN 才同步
        assertEquals(
            TouchFocusSyncAction.NONE,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_LOCAL,
                actionMasked = MotionEvent.ACTION_DOWN,
                displayChanged = false,
                elapsedSinceLastFocusMs = 10_000L,
                elapsedSinceLastVerifyMs = 10_000L,
                hasCachedTaskId = true,
            ),
        )
        assertEquals(
            TouchFocusSyncAction.FAST_ONLY,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_LOCAL,
                actionMasked = MotionEvent.ACTION_DOWN,
                displayChanged = true,
                elapsedSinceLastFocusMs = 100L,
                elapsedSinceLastVerifyMs = 500L,
                hasCachedTaskId = true,
            ),
        )
        assertEquals(
            TouchFocusSyncAction.NONE,
            resolveTouchFocusSyncAction(
                imePolicy = HOST_IME_POLICY_LOCAL,
                actionMasked = MotionEvent.ACTION_UP,
                displayChanged = true,
                elapsedSinceLastFocusMs = 100L,
                elapsedSinceLastVerifyMs = 500L,
                hasCachedTaskId = true,
                gestureDurationMs = 50L,
            ),
        )
    }

    @Test
    fun shouldTriggerFastOrientationProbeOnTapSkipsTypingAndImeVisible() {
        // 物理屏键盘弹出时暂停探测，不抢 WMS 全局锁
        assertFalse(
            shouldTriggerFastOrientationProbeOnTap(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                tapY = 400f,
                viewportHeight = 2000,
                elapsedSincePrevTapMs = 5_000L,
                isImeVisibleOnHost = true,
            ),
        )
        // 方案 3 下半屏键盘热区跳过探测
        assertFalse(
            shouldTriggerFastOrientationProbeOnTap(
                imePolicy = HOST_IME_POLICY_LOCAL,
                tapY = 1400f,
                viewportHeight = 2000,
                elapsedSincePrevTapMs = 5_000L,
            ),
        )
        // 方案 3 快速连击跳过探测
        assertFalse(
            shouldTriggerFastOrientationProbeOnTap(
                imePolicy = HOST_IME_POLICY_LOCAL,
                tapY = 500f,
                viewportHeight = 2000,
                elapsedSincePrevTapMs = 350L,
            ),
        )
        // 上半屏正常单击（如播放器全屏按钮）正常触发
        assertTrue(
            shouldTriggerFastOrientationProbeOnTap(
                imePolicy = HOST_IME_POLICY_LOCAL,
                tapY = 500f,
                viewportHeight = 2000,
                elapsedSincePrevTapMs = 2_000L,
            ),
        )
        assertTrue(
            shouldTriggerFastOrientationProbeOnTap(
                imePolicy = HOST_IME_POLICY_FALLBACK_DISPLAY,
                tapY = 1400f,
                viewportHeight = 2000,
                elapsedSincePrevTapMs = 200L,
                isImeVisibleOnHost = false,
            ),
        )
    }

    @Test
    fun buildVirtualDisplayFlagTiersPreservesOwnFocusAndExcludesPresentationForAllPolicies() {
        val fallbackTiers = buildVirtualDisplayFlagTiers(HOST_IME_POLICY_FALLBACK_DISPLAY)
        val localTiers = buildVirtualDisplayFlagTiers(HOST_IME_POLICY_LOCAL)
        assertTrue(fallbackTiers.size >= 2)
        assertTrue(localTiers.size >= 2)

        // 全键盘策略 Tier 0 / Tier 1 均必须携带 OWN_FOCUS（防 Android 15 方案 1/2 触发 PHASE_SERVER_ABORT_SHOW_IME_POST_LAYOUT）
        for (tiers in listOf(fallbackTiers, localTiers)) {
            assertTrue((tiers[0] and VD_FLAG_OWN_FOCUS) != 0)
            assertTrue((tiers[1] and VD_FLAG_OWN_FOCUS) != 0)
            for (flags in tiers) {
                assertEquals(0, flags and VD_FLAG_PRESENTATION)
                assertTrue((flags and VD_FLAG_TRUSTED) != 0)
            }
        }
    }

    @Test
    fun parseLocalImeContentTopFromWindowDumpHandlesVisibleHiddenAndMultiDisplay() {
        val visibleFullShellDump = """
            WINDOW MANAGER WINDOWS (dumpsys window windows)
              Window #0 Window{f6d7cf6 u0 InputMethod}:
                mDisplayId=530 mSession=Session{7b359e3 7196:u0a10494}
                mGivenContentInsets=[0,1012][0,0] mGivenVisibleInsets=[0,1012][0,0]
                touchable region=SkRegion((0,1012,948,1824))
                Frames: parent=[0,0][948,1824] display=[0,0][948,1824] frame=[0,0][948,1824] last=[0,0][948,1824]
                isVisibleRequested() =true
                WindowStateAnimator{234feca InputMethod}:
                  mDrawState=HAS_DRAWN       mLastHidden=false
                isOnScreen=true
                isVisible=true
        """.trimIndent()
        assertEquals(1012, parseLocalImeContentTopFromWindowDump(visibleFullShellDump, 530, 1824))
        // 边界防护：displayId=53 不得误匹配 mDisplayId=530
        assertEquals(null, parseLocalImeContentTopFromWindowDump(visibleFullShellDump, 53, 1824))

        val hiddenDump = visibleFullShellDump
            .replace("isVisible=true", "isVisible=false")
            .replace("mDrawState=HAS_DRAWN", "mDrawState=NO_SURFACE")
        assertEquals(null, parseLocalImeContentTopFromWindowDump(hiddenDump, 530, 1824))

        val bottomDockedDump = """
              Window #0 Window{abc1234 u0 InputMethod}:
                mDisplayId=530
                mGivenContentInsets=[0,0][0,0] mGivenVisibleInsets=[0,0][0,0]
                Frames: parent=[0,0][948,1824] display=[0,0][948,1824] frame=[0,1040][948,1824]
                isVisibleRequested() =true
                mDrawState=HAS_DRAWN
                isOnScreen=true
                isVisible=true
        """.trimIndent()
        assertEquals(1040, parseLocalImeContentTopFromWindowDump(bottomDockedDump, 530, 1824))

        val touchableFallbackDump = """
              Window #0 Window{def5678 u0 InputMethod}:
                mDisplayId=530
                mGivenContentInsets=[0,0][0,0] mGivenVisibleInsets=[0,0][0,0]
                touchable region=SkRegion((0,1060,948,1824))
                Frames: parent=[0,0][948,1824] display=[0,0][948,1824] frame=[0,0][948,1824]
                isVisibleRequested() =true
                mDrawState=HAS_DRAWN
                isOnScreen=true
                isVisible=true
        """.trimIndent()
        assertEquals(1060, parseLocalImeContentTopFromWindowDump(touchableFallbackDump, 530, 1824))
    }

    @Test
    fun computeLocalImeResizedTaskBottomPxPreservesPortraitOrientation() {
        // 顶屏折叠全高（948x2500），键盘顶边 1640 -> 精准贴合 1640
        assertEquals(1640, computeLocalImeResizedTaskBottomPx(948, 2500, 1640))
        // 顶屏展开（948x1824），键盘顶边 1020 (> 948 + 4) -> 精准贴合 1020
        assertEquals(1020, computeLocalImeResizedTaskBottomPx(948, 1824, 1020))
        // 顶屏展开且大键盘顶边 910 (< 948) -> 钳制到 952，防止竖屏微信被误翻成横屏重建
        assertEquals(952, computeLocalImeResizedTaskBottomPx(948, 1824, 910))
        // 横屏虚拟屏（1800x1080），键盘顶边 560 -> 允许压缩到 560
        assertEquals(560, computeLocalImeResizedTaskBottomPx(1800, 1080, 560))
        // 键盘高度不足 32px -> 跳过无意义缩放
        assertEquals(null, computeLocalImeResizedTaskBottomPx(948, 1824, 1805))
    }

    @Test
    fun shouldSkipImeDisplayResizeProtectsGamesAndQqFamilyFromImeAutoHide() {
        // QQ/TIM 在收到高度变化的 onConfigurationChanged 后会主动 hide(ime())，方案 2 下始终跳过 resizeVirtualDisplay
        assertTrue(shouldSkipImeDisplayResize("com.tencent.mobileqq", isGame = false))
        assertTrue(shouldSkipImeDisplayResize("COM.TENCENT.TIM", isGame = false))
        assertTrue(shouldSkipImeDisplayResize("com.tencent.minihd.qq", isGame = false))
        // 游戏始终跳过
        assertTrue(shouldSkipImeDisplayResize("com.tencent.mm", isGame = true))
        assertFalse(shouldSkipImeDisplayResize("com.tencent.mm", isGame = false))
        assertFalse(shouldSkipImeDisplayResize("com.ss.android.ugc.aweme", isGame = false))
        assertFalse(shouldSkipImeDisplayResize(null, isGame = false))
    }

    @Test
    fun shouldEmitHostShellDropAnomalyDetectsShellKillAndMultiDisplayBurstWithCooldown() {
        // 远端 host-shell 意外断连且存在活跃虚拟屏 -> 触发告警
        assertTrue(
            shouldEmitHostShellDropAnomaly(
                nowUptimeMs = 50_000L,
                lastAlertUptimeMs = 0L,
                recentUnexpectedDropCount = 0,
                shellUnexpectedlyDisconnected = true,
                activeLiveDisplayCount = 1,
            ),
        )
        // 无活跃虚拟屏时断连不误报
        assertFalse(
            shouldEmitHostShellDropAnomaly(
                nowUptimeMs = 50_000L,
                lastAlertUptimeMs = 0L,
                recentUnexpectedDropCount = 0,
                shellUnexpectedlyDisconnected = true,
                activeLiveDisplayCount = 0,
            ),
        )
        // 1500ms 内 >= 2 个虚拟屏集体意外消失 -> 触发告警
        assertTrue(
            shouldEmitHostShellDropAnomaly(
                nowUptimeMs = 60_000L,
                lastAlertUptimeMs = 0L,
                recentUnexpectedDropCount = 2,
                shellUnexpectedlyDisconnected = false,
                activeLiveDisplayCount = 2,
            ),
        )
        // 单屏偶发消失（无 shell 断连）不误报
        assertFalse(
            shouldEmitHostShellDropAnomaly(
                nowUptimeMs = 60_000L,
                lastAlertUptimeMs = 0L,
                recentUnexpectedDropCount = 1,
                shellUnexpectedlyDisconnected = false,
                activeLiveDisplayCount = 1,
            ),
        )
        // 30 秒冷却期内不重复刷屏
        assertFalse(
            shouldEmitHostShellDropAnomaly(
                nowUptimeMs = 70_000L,
                lastAlertUptimeMs = 50_000L,
                recentUnexpectedDropCount = 4,
                shellUnexpectedlyDisconnected = true,
                activeLiveDisplayCount = 4,
            ),
        )
        // 超过 30 秒冷却期后可再次触发
        assertTrue(
            shouldEmitHostShellDropAnomaly(
                nowUptimeMs = 85_000L,
                lastAlertUptimeMs = 50_000L,
                recentUnexpectedDropCount = 3,
                shellUnexpectedlyDisconnected = false,
                activeLiveDisplayCount = 3,
            ),
        )
    }

    @Test
    fun shouldUseNativePortraitMediaViewportMatchesDouyinAndKuaishouOnly() {
        assertTrue(shouldUseNativePortraitMediaViewport("com.ss.android.ugc.aweme"))
        assertTrue(shouldUseNativePortraitMediaViewport("COM.SS.ANDROID.UGC.AWEME.LITE"))
        assertTrue(shouldUseNativePortraitMediaViewport("com.ss.android.ugc.live"))
        assertTrue(shouldUseNativePortraitMediaViewport("com.zhiliaoapp.musically"))
        assertTrue(shouldUseNativePortraitMediaViewport("com.smile.gifmaker"))
        assertTrue(shouldUseNativePortraitMediaViewport("com.kuaishou.nebula"))
        assertFalse(shouldUseNativePortraitMediaViewport("com.tencent.mm"))
        assertFalse(shouldUseNativePortraitMediaViewport("com.tencent.mobileqq"))
        assertFalse(shouldUseNativePortraitMediaViewport("tv.danmaku.bili"))
        assertFalse(shouldUseNativePortraitMediaViewport("com.xingin.xhs"))
        assertFalse(shouldUseNativePortraitMediaViewport(null))

        assertTrue(shouldUseHostAlignedPortraitViewport("com.ss.android.ugc.aweme"))
        assertTrue(shouldUseHostAlignedPortraitViewport("com.tencent.mobileqq"))
        assertTrue(shouldUseHostAlignedPortraitViewport("COM.TENCENT.TIM"))
        assertFalse(shouldUseHostAlignedPortraitViewport("com.tencent.mm"))
    }

    @Test
    fun computeNativePortraitMediaViewportSpecAlignsHostWidthAndFillsContainerWithoutLetterbox() {
        // OnePlus 1.5K（1264x2780 @ 560dpi）顶屏收起（948x2500 容器）：
        // 宽度精确对齐物理主屏 1264（消除 LivePlayerView 读 Display #0 宽度导致的左右裁剪），
        // 高度按容器比例等比满铺（3334px），确保画面 100% 占满主屏零上下黑边
        val collapsed = computeNativePortraitMediaViewportSpec(
            hostWidthPx = 1264,
            hostHeightPx = 2780,
            hostDensityDpi = 560,
            viewWidthPx = 948,
            viewHeightPx = 2500,
        )
        assertEquals(1264, collapsed.logicalWidth)
        assertEquals(3334, collapsed.logicalHeight)
        assertEquals(560, collapsed.densityDpi)
        assertEquals(948f / 2500f, collapsed.aspectRatio, 0.002f)

        // 顶屏展开（948x1824 较矮容器）：保持 1264 宽，按容器比例缩高至 2432 实现 0 黑边满铺
        val expanded = computeNativePortraitMediaViewportSpec(
            hostWidthPx = 1264,
            hostHeightPx = 2780,
            hostDensityDpi = 560,
            viewWidthPx = 948,
            viewHeightPx = 1824,
        )
        assertEquals(1264, expanded.logicalWidth)
        assertEquals(2432, expanded.logicalHeight)
        assertEquals(560, expanded.densityDpi)

        // 2K 屏（1440x3200 @ 560dpi）容器 1080x2880 -> 1440x3840，在 4096 纹理上限内 1:1 保持物理宽与 DPI
        val qhd = computeNativePortraitMediaViewportSpec(
            hostWidthPx = 1440,
            hostHeightPx = 3200,
            hostDensityDpi = 560,
            viewWidthPx = 1080,
            viewHeightPx = 2880,
        )
        assertEquals(1440, qhd.logicalWidth)
        assertEquals(3840, qhd.logicalHeight)
        assertEquals(560, qhd.densityDpi)

        // 4K 极端屏（1644x3840）按 4096 安全上限等比封顶
        val uhd = computeNativePortraitMediaViewportSpec(
            hostWidthPx = 1644,
            hostHeightPx = 3840,
            hostDensityDpi = 640,
            viewWidthPx = 1200,
            viewHeightPx = 3200,
        )
        assertEquals(4096, uhd.logicalHeight)
        assertTrue(uhd.logicalWidth in 1534..1538)

        // 横屏平板自动回退常规自适应规格
        val tablet = computeNativePortraitMediaViewportSpec(
            hostWidthPx = 2880,
            hostHeightPx = 1800,
            hostDensityDpi = 315,
            viewWidthPx = 800,
            viewHeightPx = 1700,
        )
        assertEquals(800, tablet.logicalWidth)
        assertEquals(1700, tablet.logicalHeight)

        // 原生比例媒体槽位切全屏时允许 3200 长边上限，宽度严格保持 1264 不回退
        val nativeFs = computeFullscreenMatchedViewportSpec(
            fullWidthPx = 1264,
            fullHeightPx = 2724,
            hostDensityDpi = 560,
            lockedDensityDpi = 560,
            maxLongSidePx = 3200,
        )
        assertEquals(1264, nativeFs.logicalWidth)
        assertEquals(2724, nativeFs.logicalHeight)
        assertEquals(560, nativeFs.densityDpi)
    }
}
