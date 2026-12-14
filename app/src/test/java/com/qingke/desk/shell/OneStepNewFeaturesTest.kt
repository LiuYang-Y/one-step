package com.qingke.desk.shell

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.qingke.desk.core.data.ShellSettings
import com.qingke.desk.core.data.adjustLandscapeSideRatio
import com.qingke.desk.core.data.adjustPortraitMainRatio
import com.qingke.desk.core.data.isDefaultNativeDirectPackage
import com.qingke.desk.core.data.isOpaqueBackgroundRecommendedDevice
import com.qingke.desk.core.data.safeCoerceIn
import com.qingke.desk.hosting.ui.SlotRenderMode
import com.qingke.desk.onestep.PendingCaptureBridge
import com.qingke.desk.onestep.isCornerDiagonalSwipeTriggered
import com.qingke.desk.onestep.isEdgeSideSwipeTriggered
import com.qingke.desk.onestep.isGestureNavigationMode
import com.qingke.desk.onestep.parseForegroundComponentFromDumpsys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class OneStepNewFeaturesTest {

    @Test
    fun inferTransferKindDetectsImagesAndFiles() {
        assertEquals(TransferItemKind.IMAGE, inferTransferKind("image/jpeg", "photo.bin"))
        assertEquals(TransferItemKind.IMAGE, inferTransferKind("application/octet-stream", "avatar.PNG"))
        assertEquals(TransferItemKind.FILE, inferTransferKind("application/pdf", "report.pdf"))
    }

    @Test
    fun shellSingleQuoteEscapesApostrophesSafely() {
        assertEquals("'hello world'", shellSingleQuote("hello world"))
        assertEquals("'it'\\''s ok'", shellSingleQuote("it's ok"))
    }

    @Test
    fun buildShareToDisplayCommandIncludesUserDisplayUriAndPackage() {
        val cmd = buildShareToDisplayCommand(
            displayId = 12,
            userId = 999,
            targetPackage = "com.tencent.mm",
            mimeType = "image/png",
            contentUri = "content://com.qingke.onestep.fileprovider/onestep_transfer/a.png",
            textContent = null,
        )
        assertTrue(cmd.contains("--user 999"))
        assertTrue(cmd.contains("--display 12"))
        assertTrue(cmd.contains("--eu android.intent.extra.STREAM"))
        assertTrue(cmd.contains("-p 'com.tencent.mm'"))
    }

    @Test
    fun resolveTransferDropTargetHitsMatchingWindow() {
        val main = WorkspaceSlotItem("s1", InstalledLauncherApp("com.tencent.mm", "A", "微信", 90))
        val side = WorkspaceSlotItem("s2", InstalledLauncherApp("com.tencent.mobileqq", "B", "QQ", 80))
        val hit = resolveTransferDropTarget(
            dropPoint = Offset(500f, 500f),
            mainSlot = main,
            mainRect = Rect(200f, 200f, 800f, 800f),
            sideSlot = side,
            sideRect = Rect(0f, 0f, 180f, 800f),
            topSlots = emptyList(),
            topRects = emptyMap(),
        )
        assertTrue(hit is TransferDropTarget.MainSlot)
        assertEquals("s1", hit?.targetSlotId)

        val quickApp = InstalledLauncherApp("com.tencent.mm", "A", "微信", 90)
        val quickHit = resolveTransferDropTarget(
            dropPoint = Offset(100f, 50f),
            mainSlot = main,
            mainRect = Rect(200f, 200f, 800f, 800f),
            sideSlot = side,
            sideRect = Rect(0f, 0f, 180f, 800f),
            topSlots = emptyList(),
            topRects = emptyMap(),
            quickApps = listOf(quickApp),
            quickAppRects = mapOf(quickApp.uniqueUiKey to Rect(50f, 20f, 150f, 100f)),
        )
        assertTrue(quickHit is TransferDropTarget.QuickApp)
        assertEquals("com.tencent.mm", quickHit?.targetApp?.packageName)
        assertNull(
            resolveTransferDropTarget(
                dropPoint = Offset(950f, 950f),
                mainSlot = main,
                mainRect = Rect(200f, 200f, 800f, 800f),
                sideSlot = side,
                sideRect = Rect(0f, 0f, 180f, 800f),
                topSlots = emptyList(),
                topRects = emptyMap(),
            ),
        )
    }

    @Test
    fun appendClipboardHistoryDeduplicatesAndCapsSize() {
        val a = TransferShelfItem("1", TransferItemKind.TEXT, "hello", "text/plain", textContent = "hello")
        val b = TransferShelfItem("2", TransferItemKind.TEXT, "world", "text/plain", textContent = "world")
        val aDup = TransferShelfItem("3", TransferItemKind.TEXT, "hello", "text/plain", textContent = "hello")
        val list1 = appendClipboardHistory(listOf(b, a), aDup, maxSize = 2)
        assertEquals(listOf("3", "2"), list1.map { it.id })
    }

    @Test
    fun isRecentDocumentCandidateFiltersTempAndAllowsDocuments() {
        assertTrue(isRecentDocumentCandidate("report.pdf", "application/pdf"))
        assertFalse(isRecentDocumentCandidate(".trashed-123.pdf", "application/pdf"))
        assertFalse(isRecentDocumentCandidate("photo.jpg", "image/jpeg"))
    }

    @Test
    fun cornerDiagonalSwipeTriggeredValidatesDirectionAngleAndDistance() {
        assertTrue(isCornerDiagonalSwipeTriggered(isRightCorner = true, dx = -90f, dy = 90f, minDistancePx = 100f))
        assertTrue(isCornerDiagonalSwipeTriggered(isRightCorner = false, dx = 90f, dy = 90f, minDistancePx = 100f))
        assertFalse(isCornerDiagonalSwipeTriggered(isRightCorner = true, dx = -10f, dy = 140f, minDistancePx = 100f))
        assertFalse(isCornerDiagonalSwipeTriggered(isRightCorner = true, dx = -140f, dy = 10f, minDistancePx = 100f))
        assertFalse(isCornerDiagonalSwipeTriggered(isRightCorner = true, dx = -40f, dy = 40f, minDistancePx = 100f))
    }

    @Test
    fun edgeSideSwipeTriggeredAllowsHorizontalAndSlightDiagonalInwardSwipes() {
        assertTrue(isEdgeSideSwipeTriggered(isRightEdge = true, dx = -90f, dy = 8f, minDistancePx = 80f))
        assertTrue(isEdgeSideSwipeTriggered(isRightEdge = false, dx = 90f, dy = 60f, minDistancePx = 80f))
        assertFalse(isEdgeSideSwipeTriggered(isRightEdge = true, dx = -20f, dy = 140f, minDistancePx = 80f))
        assertFalse(isEdgeSideSwipeTriggered(isRightEdge = true, dx = 100f, dy = 0f, minDistancePx = 80f))
        assertFalse(isEdgeSideSwipeTriggered(isRightEdge = true, dx = -50f, dy = 0f, minDistancePx = 80f))
    }

    @Test
    fun parseForegroundComponentFromDumpsysExtractsDisplay0ResumedActivity() {
        val dump = """
            Display #0 (activities from top to bottom):
              mResumedActivity: ActivityRecord{abc u0 com.tencent.mm/.ui.LauncherUI t12}
            Display #18 (activities from top to bottom):
              mResumedActivity: ActivityRecord{def u0 tv.danmaku.bili/.MainActivityV2 t15}
        """.trimIndent()
        assertEquals("com.tencent.mm" to "com.tencent.mm.ui.LauncherUI", parseForegroundComponentFromDumpsys(dump))
    }

    @Test
    fun opaqueBackgroundRecommendedDeviceDetectsHonorAndHuaweiOnly() {
        assertTrue(com.qingke.desk.core.data.isOpaqueBackgroundRecommendedDevice("HONOR", "HONOR"))
        assertTrue(com.qingke.desk.core.data.isOpaqueBackgroundRecommendedDevice("HUAWEI", "honor"))
        assertFalse(com.qingke.desk.core.data.isOpaqueBackgroundRecommendedDevice("OnePlus", "OnePlus"))
        assertFalse(isOpaqueBackgroundRecommendedDevice("Xiaomi", "Redmi"))
        assertFalse(isOpaqueBackgroundRecommendedDevice(null, null))
    }

    @Test
    fun parseForegroundComponentFromDumpsysStopsAtDisplay2WithoutLeakingIntoDisplay0() {
        val dump = """
            Display #0 (activities from top to bottom):
              (no resumed activity)
            Display #2 (activities from top to bottom):
              mResumedActivity: ActivityRecord{xyz u0 tv.danmaku.bili/.MainActivityV2 t22}
        """.trimIndent()
        assertNull(parseForegroundComponentFromDumpsys(dump))
    }

    @Test
    fun pendingCaptureBridgeIssuesOneTimeNonceAndRejectsInvalidComponents() {
        PendingCaptureBridge.clear()
        assertNull(PendingCaptureBridge.issue("com.bad;id", ".Main"))
        assertNull(PendingCaptureBridge.issue("com.tencent.mm", "../Evil"))

        val nonce = PendingCaptureBridge.issue("com.tencent.mm", "com.tencent.mm.ui.LauncherUI")
        assertNotNull(nonce)
        assertNull(PendingCaptureBridge.consume("wrong-nonce"))
        // 首次误用 wrong-nonce 后已清空，重新签发验证正常消费且一次性失效
        val nonce2 = PendingCaptureBridge.issue("com.tencent.mm", "com.tencent.mm.ui.LauncherUI")
        assertNotNull(nonce2)
        assertEquals(
            "com.tencent.mm" to "com.tencent.mm.ui.LauncherUI",
            PendingCaptureBridge.consume(nonce2),
        )
        assertNull(PendingCaptureBridge.consume(nonce2))
    }

    @Test
    fun isSafeExternalShareUriPartsRejectsFileSchemeSelfAuthorityAndTraversal() {
        assertTrue(
            isSafeExternalShareUriParts(
                scheme = "content",
                authority = "com.thirdparty.provider",
                pathSegments = listOf("shared", "photo.png"),
                selfPackageName = "com.qingke.onestep",
            ),
        )
        assertFalse(
            isSafeExternalShareUriParts(
                scheme = "file",
                authority = "",
                pathSegments = listOf("data", "local", "secret"),
                selfPackageName = "com.qingke.onestep",
            ),
        )
        assertFalse(
            isSafeExternalShareUriParts(
                scheme = "content",
                authority = "com.qingke.onestep.fileprovider",
                pathSegments = listOf("onestep_transfer", "a.png"),
                selfPackageName = "com.qingke.onestep",
            ),
        )
        assertFalse(
            isSafeExternalShareUriParts(
                scheme = "content",
                authority = "com.thirdparty.provider",
                pathSegments = listOf("..", "private", "db"),
                selfPackageName = "com.qingke.onestep",
            ),
        )
        assertFalse(
            isSafeExternalShareUriParts(
                scheme = "content",
                authority = "",
                pathSegments = listOf("doc"),
                selfPackageName = "com.qingke.onestep",
            ),
        )
    }

    @Test
    fun appendClipboardHistoryEvictsOldestWhenExceedingMaxSize() {
        val a = TransferShelfItem("1", TransferItemKind.TEXT, "a", "text/plain", textContent = "a")
        val b = TransferShelfItem("2", TransferItemKind.TEXT, "b", "text/plain", textContent = "b")
        val c = TransferShelfItem("3", TransferItemKind.TEXT, "c", "text/plain", textContent = "c")
        val capped = appendClipboardHistory(listOf(b, a), c, maxSize = 2)
        assertEquals(listOf("3", "2"), capped.map { it.id })
    }

    @Test
    fun shellSettingsSafeCoerceAndTurkishLocaleSafety() {
        assertEquals(0.27f, Float.NaN.safeCoerceIn(0.22f, 0.55f, 0.27f), 1e-5f)
        assertEquals(0.27f, Float.POSITIVE_INFINITY.safeCoerceIn(0.22f, 0.55f, 0.27f), 1e-5f)
        assertEquals(0.27f, Float.NEGATIVE_INFINITY.safeCoerceIn(0.22f, 0.55f, 0.27f), 1e-5f)
        assertEquals(
            ShellSettings.DEFAULT_LANDSCAPE_SIDE_RATIO + 0.05f,
            adjustLandscapeSideRatio(Float.NaN, 50f, 1000f, mainOnRight = true),
            1e-5f,
        )
        assertEquals(
            ShellSettings.DEFAULT_LANDSCAPE_SIDE_RATIO,
            adjustLandscapeSideRatio(Float.NaN, Float.NaN, 1000f, mainOnRight = true),
            1e-5f,
        )
        assertEquals(
            0.57f,
            adjustPortraitMainRatio(0.57f, Float.NaN, 1000f, mainOnRight = false),
            1e-5f,
        )

        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertTrue(isOpaqueBackgroundRecommendedDevice("HUAWEI", null))
            assertTrue(isOpaqueBackgroundRecommendedDevice(null, "HONOR"))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun defaultNativeDirectPackagesCoverPaymentBankAndCameraOnly() {
        assertTrue(isDefaultNativeDirectPackage("com.eg.android.AlipayGphone"))
        assertTrue(isDefaultNativeDirectPackage("com.unionpay"))
        assertTrue(isDefaultNativeDirectPackage("cmb.pb"))
        assertTrue(isDefaultNativeDirectPackage("com.oplus.camera"))
        assertTrue(isDefaultNativeDirectPackage("com.custom.mobilebank"))
        assertFalse(isDefaultNativeDirectPackage("com.tencent.mm"))
        assertFalse(isDefaultNativeDirectPackage("tv.danmaku.bili"))
        assertFalse(isDefaultNativeDirectPackage(""))
    }

    @Test
    fun resolveBackTargetSlotIdPrefersLastTouchedActiveSlot() {
        // 同时开启主窗和 9:16 侧窗，最后触摸侧窗时返回键应优先路由给侧窗
        assertEquals(
            "side-1",
            resolveBackTargetSlotId(
                lastTouchedSlotId = "side-1",
                mainSlotId = "main-1",
                showingLauncherInMain = false,
                sideSlotId = "side-1",
                sideVisible = true,
            ),
        )
        // 侧窗收起不可见时回退到主窗
        assertEquals(
            "main-1",
            resolveBackTargetSlotId(
                lastTouchedSlotId = "side-1",
                mainSlotId = "main-1",
                showingLauncherInMain = false,
                sideSlotId = "side-1",
                sideVisible = false,
            ),
        )
        // 主窗处于桌面态且侧窗打开时路由给侧窗
        assertEquals(
            "side-1",
            resolveBackTargetSlotId(
                lastTouchedSlotId = null,
                mainSlotId = "main-1",
                showingLauncherInMain = true,
                sideSlotId = "side-1",
                sideVisible = true,
            ),
        )
        // 主页空态且无侧窗时返回 null 交由宿主接管
        assertNull(
            resolveBackTargetSlotId(
                lastTouchedSlotId = "main-1",
                mainSlotId = null,
                showingLauncherInMain = true,
                sideSlotId = null,
                sideVisible = false,
            ),
        )
    }

    @Test
    fun shouldFreezeIdleTopSlotRespectsThresholdPinAndForeground() {
        // 未满 10 秒不冻结
        assertFalse(
            shouldFreezeIdleTopSlot(
                autoFreezeEnabled = true,
                isPinnedLive = false,
                isAlreadyFrozen = false,
                isHostForeground = true,
                nowUptimeMs = 19_999L,
                lastActiveUptimeMs = 10_000L,
            ),
        )
        // 满 10 秒自动冻结
        assertTrue(
            shouldFreezeIdleTopSlot(
                autoFreezeEnabled = true,
                isPinnedLive = false,
                isAlreadyFrozen = false,
                isHostForeground = true,
                nowUptimeMs = 20_000L,
                lastActiveUptimeMs = 10_000L,
            ),
        )
        // 用户单窗锁定「保持实时刷新」豁免
        assertFalse(
            shouldFreezeIdleTopSlot(
                autoFreezeEnabled = true,
                isPinnedLive = true,
                isAlreadyFrozen = false,
                isHostForeground = true,
                nowUptimeMs = 50_000L,
                lastActiveUptimeMs = 10_000L,
            ),
        )
        // 总开关关闭 / 已冻结 / 退后台 / 未初始化时间戳均不触发
        assertFalse(shouldFreezeIdleTopSlot(false, false, false, true, 50_000L, 10_000L))
        assertFalse(shouldFreezeIdleTopSlot(true, false, true, true, 50_000L, 10_000L))
        assertFalse(shouldFreezeIdleTopSlot(true, false, false, false, 50_000L, 10_000L))
        assertFalse(shouldFreezeIdleTopSlot(true, false, false, true, 50_000L, 0L))
    }

    @Test
    fun resolveSlotRenderModeHandlesEngineSwitchTopRoleAndFlightBridge() {
        // 兼容模式（关闭 SurfaceView）一律回退 TextureView
        assertEquals(
            SlotRenderMode.TEXTURE_VIEW,
            resolveSlotRenderMode(useSurfaceViewEngine = false, isTopSlot = false, isAnimatingOrDragging = false, wasTextureView = false),
        )
        // 顶部副窗固定 TextureView
        assertEquals(
            SlotRenderMode.TEXTURE_VIEW,
            resolveSlotRenderMode(useSurfaceViewEngine = true, isTopSlot = true, isAnimatingOrDragging = false, wasTextureView = false),
        )
        // 半透明淡入淡出或隐藏回桌面期间保持 TextureView 防 punchHole 打穿壁纸
        assertEquals(
            SlotRenderMode.TEXTURE_VIEW,
            resolveSlotRenderMode(
                useSurfaceViewEngine = true,
                isTopSlot = false,
                isVisibleAndOpaque = false,
                isAnimatingOrDragging = false,
                isSettledInStage = true,
                wasTextureView = false,
            ),
        )
        // 顶部副窗飞入主舞台期间或落地尚未进入稳态窗口期（280ms 内）保持原 TextureView 零重建
        assertEquals(
            SlotRenderMode.TEXTURE_VIEW,
            resolveSlotRenderMode(
                useSurfaceViewEngine = true,
                isTopSlot = false,
                isVisibleAndOpaque = true,
                isAnimatingOrDragging = true,
                isSettledInStage = false,
                wasTextureView = true,
            ),
        )
        assertEquals(
            SlotRenderMode.TEXTURE_VIEW,
            resolveSlotRenderMode(
                useSurfaceViewEngine = true,
                isTopSlot = false,
                isVisibleAndOpaque = true,
                isAnimatingOrDragging = false,
                isSettledInStage = false,
                wasTextureView = true,
            ),
        )
        // 主舞台 / 9:16 侧窗完全不透明且稳态落定后升格为 HWC SurfaceView
        assertEquals(
            SlotRenderMode.SURFACE_VIEW,
            resolveSlotRenderMode(
                useSurfaceViewEngine = true,
                isTopSlot = false,
                isVisibleAndOpaque = true,
                isAnimatingOrDragging = false,
                isSettledInStage = true,
                wasTextureView = true,
            ),
        )
        // 已是 SurfaceView 的主舞台进入全屏等动画时，维持 SurfaceView 并由顶层 PixelCopy 末帧覆盖防撕裂
        assertEquals(
            SlotRenderMode.SURFACE_VIEW,
            resolveSlotRenderMode(
                useSurfaceViewEngine = true,
                isTopSlot = false,
                isVisibleAndOpaque = true,
                isAnimatingOrDragging = true,
                isSettledInStage = false,
                wasTextureView = false,
            ),
        )
    }

    @Test
    fun isGestureNavigationModeDistinguishesGestureBarAndThreeButtons() {
        assertTrue(isGestureNavigationMode(navigationModeSetting = 2, navBarBottomDp = 20f))
        assertFalse(isGestureNavigationMode(navigationModeSetting = 0, navBarBottomDp = 48f))
        assertFalse(isGestureNavigationMode(navigationModeSetting = 1, navBarBottomDp = 48f))
        // 系统值不可读时的高度兜底：<=30dp 为手势小白条，>=36dp 为三大金刚键
        assertTrue(isGestureNavigationMode(navigationModeSetting = -1, navBarBottomDp = 22f))
        assertFalse(isGestureNavigationMode(navigationModeSetting = -1, navBarBottomDp = 48f))
    }

    @Test
    fun parseForegroundComponentSupportsResumedActivityAndFocusedAppFormats() {
        val colorOsDump = """
            Display #0 (activities from top to bottom):
              ResumedActivity: ActivityRecord{7a9 u0 com.sdu.didi.gsui/.main.DriverMainActivity t88}
            Display #5 (activities from top to bottom):
              ResumedActivity: ActivityRecord{8b1 u0 com.tencent.mm/.ui.LauncherUI t90}
        """.trimIndent()
        assertEquals(
            "com.sdu.didi.gsui" to "com.sdu.didi.gsui.main.DriverMainActivity",
            parseForegroundComponentFromDumpsys(colorOsDump),
        )
    }

    @Test
    fun resolveBottomNavBackdropPlanHandlesPortraitLandscapeFullscreenAndGame() {
        // 无避让高度时不渲染底板
        assertEquals(
            BottomNavBackdropPlan(),
            resolveBottomNavBackdropPlan(
                bottomNavAvoidDp = 0f,
                isPortraitLayout = true,
                mainHasLiveApp = true,
                mainFullscreen = false,
                mainIsGame = false,
                portraitMainOnRight = true,
                showLandscapeSide = false,
                sideHasLiveApp = false,
                landscapeMainOnRight = false,
            ),
        )
        // 竖屏主窗有运行应用时仅在主窗底部融合深色底板
        assertEquals(
            BottomNavBackdropPlan(showMainBackdrop = true, mainAlignEnd = true),
            resolveBottomNavBackdropPlan(
                bottomNavAvoidDp = 24f,
                isPortraitLayout = true,
                mainHasLiveApp = true,
                mainFullscreen = false,
                mainIsGame = false,
                portraitMainOnRight = true,
                showLandscapeSide = false,
                sideHasLiveApp = false,
                landscapeMainOnRight = false,
            ),
        )
        // 回到桌面主页时隐藏底板
        assertEquals(
            BottomNavBackdropPlan(),
            resolveBottomNavBackdropPlan(
                bottomNavAvoidDp = 24f,
                isPortraitLayout = true,
                mainHasLiveApp = false,
                mainFullscreen = false,
                mainIsGame = false,
                portraitMainOnRight = true,
                showLandscapeSide = false,
                sideHasLiveApp = false,
                landscapeMainOnRight = false,
            ),
        )
        // 非游戏全屏铺满全宽底板；游戏全屏不铺底板
        assertEquals(
            BottomNavBackdropPlan(showFullWidthBackdrop = true),
            resolveBottomNavBackdropPlan(
                bottomNavAvoidDp = 24f,
                isPortraitLayout = true,
                mainHasLiveApp = true,
                mainFullscreen = true,
                mainIsGame = false,
                portraitMainOnRight = true,
                showLandscapeSide = false,
                sideHasLiveApp = false,
                landscapeMainOnRight = false,
            ),
        )
        assertEquals(
            BottomNavBackdropPlan(),
            resolveBottomNavBackdropPlan(
                bottomNavAvoidDp = 24f,
                isPortraitLayout = false,
                mainHasLiveApp = true,
                mainFullscreen = true,
                mainIsGame = true,
                portraitMainOnRight = false,
                showLandscapeSide = false,
                sideHasLiveApp = false,
                landscapeMainOnRight = false,
            ),
        )
    }

    @Test
    fun computeBottomEdgeMedianColorExtractsTrueAppBarColorIgnoringOutliers() {
        // 模拟浅色微信底栏 #F7F7F7，夹杂 2 个绿色图标/文字像素，中位数仍应精准还原 #F7F7F7
        val w = 16
        val h = 16
        val lightBg = 0xFFF7F7F7.toInt()
        val greenIcon = 0xFF07C160.toInt()
        val pixels = IntArray(w * h) { lightBg }
        pixels[(h - 1) * w + 4] = greenIcon
        pixels[(h - 1) * w + 10] = 0xFF111111.toInt()
        assertEquals(lightBg, computeBottomEdgeMedianColor(pixels, w, h))

        // 模拟深色微信底栏 #1E1E1E
        val darkBg = 0xFF1E1E1E.toInt()
        val darkPixels = IntArray(w * h) { darkBg }
        darkPixels[(h - 1) * w + 7] = 0xFFFFFFFF.toInt()
        assertEquals(darkBg, computeBottomEdgeMedianColor(darkPixels, w, h))

        // 全透明或空缓冲返回 null
        val transparent = IntArray(w * h) { 0x00000000 }
        assertNull(computeBottomEdgeMedianColor(transparent, w, h))
        assertNull(computeBottomEdgeMedianColor(IntArray(0), 0, 0))
    }

    @Test
    fun isCompactPhoneLandscapeLayoutDistinguishesPhoneAndTabletLandscape() {
        // 直板手机横屏（如 OnePlus Ace 5 Pro 926x421dp）-> true
        assertTrue(isCompactPhoneLandscapeLayout(totalWidthDp = 926f, totalHeightDp = 421f))
        // 折叠屏外屏横屏 -> true
        assertTrue(isCompactPhoneLandscapeLayout(totalWidthDp = 840f, totalHeightDp = 380f))
        // 平板或折叠屏展开大屏横屏 -> false
        assertFalse(isCompactPhoneLandscapeLayout(totalWidthDp = 1024f, totalHeightDp = 640f))
        assertFalse(isCompactPhoneLandscapeLayout(totalWidthDp = 800f, totalHeightDp = 600f))
        // 竖屏手机 -> false
        assertFalse(isCompactPhoneLandscapeLayout(totalWidthDp = 421f, totalHeightDp = 926f))
    }

    @Test
    fun minRefreshRateBackupAndRestoreCommandsValidateSafely() {
        assertEquals("1", com.qingke.desk.core.data.sanitizeMinRefreshRateBackup("1\n", 120f))
        assertEquals(
            ShellSettings.SENTINEL_DELETE_REFRESH_RATE,
            com.qingke.desk.core.data.sanitizeMinRefreshRateBackup("null\n", 120f),
        )
        // 已是锁定态的 120 不应覆盖原值备份
        assertNull(com.qingke.desk.core.data.sanitizeMinRefreshRateBackup("120.0", 120f))
        // 拒绝非法注入字符串
        assertNull(com.qingke.desk.core.data.sanitizeMinRefreshRateBackup("1; rm -rf /", 120f))

        assertEquals(
            "/system/bin/settings put system min_refresh_rate 1",
            com.qingke.desk.core.data.buildMinRefreshRateRestoreCommand("1"),
        )
        assertEquals(
            "/system/bin/settings delete system min_refresh_rate",
            com.qingke.desk.core.data.buildMinRefreshRateRestoreCommand(ShellSettings.SENTINEL_DELETE_REFRESH_RATE),
        )
        assertNull(com.qingke.desk.core.data.buildMinRefreshRateRestoreCommand("1; id"))
    }
}
