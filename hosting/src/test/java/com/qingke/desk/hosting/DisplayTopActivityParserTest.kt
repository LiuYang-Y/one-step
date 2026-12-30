package com.qingke.desk.hosting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayTopActivityParserTest {

    @Test
    fun keepsTopTaskSizeWhenBackgroundTaskExistsOnSameDisplay() {
        val dumpsys = """
            Display #12 (activities from top to bottom):
              * Task{abc123 #42 type=standard A=10123:com.tencent.mm sz=2 visible=true}
                topResumedActivity=ActivityRecord{111 u0 com.tencent.mm/.plugin.sns.ui.SnsTimeLineUI t42}
              * Task{def456 #40 type=standard A=10123:com.tencent.mm sz=1 visible=false}
            Display #0 (activities from top to bottom):
              * Task{999 #1 type=home A=1000:com.qingke.onestep sz=1 visible=true}
                topResumedActivity=ActivityRecord{222 u0 com.qingke.onestep/com.qingke.desk.onestep.MainActivity t1}
        """.trimIndent()

        val state12 = parseDisplayTopActivityState(dumpsys, 12)
        assertEquals("com.tencent.mm/.plugin.sns.ui.SnsTimeLineUI", state12.topActivity)
        assertEquals(2, state12.taskSize)
        assertTrue(state12.hasVisibleTask)

        val state0 = parseDisplayTopActivityState(dumpsys, 0)
        assertEquals("com.qingke.onestep/com.qingke.desk.onestep.MainActivity", state0.topActivity)
        assertEquals(1, state0.taskSize)
        assertTrue(state0.hasVisibleTask)
    }

    @Test
    fun returnsEmptyStateWhenDisplayHasNoResumedActivity() {
        val dumpsys = """
            Display #5 (activities from top to bottom):
              * Task{aaa #9 type=standard sz=0 visible=false}
        """.trimIndent()

        val state = parseDisplayTopActivityState(dumpsys, 5)
        assertNull(state.topActivity)
        assertEquals(0, state.taskSize)
        assertFalse(state.hasVisibleTask)
    }

    @Test
    fun supportsSecondaryUsersAndMultiDigitDisplayIds() {
        val dumpsys = """
            Display #10 (activities from top to bottom):
              * Task{t10 #10 type=standard sz=1 visible=true}
                topResumedActivity=ActivityRecord{aaa u10 com.work.app/.HomeActivity t10}
            Display #102 (activities from top to bottom):
              * Task{t102 #102 type=standard sz=3 visible=true}
                mResumedActivity: ActivityRecord{bbb u999 com.tencent.mm/.ui.LauncherUI t102}
        """.trimIndent()

        val state10 = parseDisplayTopActivityState(dumpsys, 10)
        assertEquals("com.work.app/.HomeActivity", state10.topActivity)
        assertEquals(1, state10.taskSize)
        assertTrue(state10.hasVisibleTask)

        val state102 = parseDisplayTopActivityState(dumpsys, 102)
        assertEquals("com.tencent.mm/.ui.LauncherUI", state102.topActivity)
        assertEquals(3, state102.taskSize)
        assertTrue(state102.hasVisibleTask)
    }

    @Test
    fun parsesColorOsResumedActivityAndFocusedAppFormats() {
        val dumpsys = """
            Display #21 (activities from top to bottom):
              * Task{d21 #210 type=standard sz=1 visible=true}
                ResumedActivity: ActivityRecord{ccc u0 com.ss.android.ugc.aweme/.splash.SplashActivity t210}
            Display #22 (activities from top to bottom):
              * Task{d22 #220 type=standard sz=1 visible=true}
              mFocusedApp=ActivityRecord{ddd u0 com.phoenix.read/.MainActivity t220}
        """.trimIndent()

        val state21 = parseDisplayTopActivityState(dumpsys, 21)
        assertEquals("com.ss.android.ugc.aweme/.splash.SplashActivity", state21.topActivity)
        assertEquals(1, state21.taskSize)
        assertTrue(state21.hasVisibleTask)

        val state22 = parseDisplayTopActivityState(dumpsys, 22)
        assertEquals("com.phoenix.read/.MainActivity", state22.topActivity)
        assertEquals(1, state22.taskSize)
        assertTrue(state22.hasVisibleTask)
    }

    @Test
    fun evaluateConsecutiveRootBackDecisionExitsOnSecondBackWithinWindow() {
        val root = "com.ss.android.ugc.aweme/.splash.SplashActivity"
        // 首次在首页按返回：不退出，计数置 1
        assertEquals(
            false to 1,
            evaluateConsecutiveRootBackDecision(
                taskSize = 1,
                lastBackTopActivity = null,
                currentTopActivity = root,
                elapsedSinceLastBackMs = 0L,
                previousRootBackCount = 0,
            ),
        )
        // 3.5 秒内第二次仍在首页按返回：立即触发退出
        assertEquals(
            true to 0,
            evaluateConsecutiveRootBackDecision(
                taskSize = 1,
                lastBackTopActivity = root,
                currentTopActivity = root,
                elapsedSinceLastBackMs = 900L,
                previousRootBackCount = 1,
            ),
        )
        // 超过 3.5 秒窗口：重新计数，不误退
        assertEquals(
            false to 1,
            evaluateConsecutiveRootBackDecision(
                taskSize = 1,
                lastBackTopActivity = root,
                currentTopActivity = root,
                elapsedSinceLastBackMs = 4000L,
                previousRootBackCount = 1,
            ),
        )
        // 从二级页面退回首页：页面变化，不误退，计数置 1
        assertEquals(
            false to 1,
            evaluateConsecutiveRootBackDecision(
                taskSize = 1,
                lastBackTopActivity = "com.ss.android.ugc.aweme/.detail.DetailActivity",
                currentTopActivity = root,
                elapsedSinceLastBackMs = 500L,
                previousRootBackCount = 1,
            ),
        )
    }

    @Test
    fun extraWindowingModeFlagForPackageAppliesMultiWindowToWeChatOnAndroid11Plus() {
        assertEquals(" --windowingMode 6", extraWindowingModeFlagForPackage("com.tencent.mm", 35, manufacturer = "OnePlus", brand = "OnePlus"))
        assertEquals(" --windowingMode 6", extraWindowingModeFlagForPackage("com.tencent.mm", 30, manufacturer = "Xiaomi", brand = "Redmi"))
        assertEquals("", extraWindowingModeFlagForPackage("com.tencent.mm", 29, manufacturer = "OnePlus", brand = "OnePlus"))
        assertEquals("", extraWindowingModeFlagForPackage("com.ss.android.ugc.aweme", 35, manufacturer = "OnePlus", brand = "OnePlus"))
        assertTrue(needsFullscreenResetOnEject("com.tencent.mm", 35, manufacturer = "OnePlus", brand = "OnePlus"))
    }

    @Test
    fun extraWindowingModeFlagForPackageUsesFullscreenForWeChatOnSamsungToPreventPostBackJitter() {
        assertEquals(" --windowingMode 1", extraWindowingModeFlagForPackage("com.tencent.mm", 36, manufacturer = "samsung", brand = "samsung"))
        assertEquals(" --windowingMode 1", extraWindowingModeFlagForPackage("com.tencent.mm", 35, manufacturer = "Samsung", brand = "Galaxy"))
        assertEquals(" --windowingMode 1", extraWindowingModeFlagForPackage("com.tencent.mm", 36, manufacturer = "unknown", brand = "SAMSUNG"))
        assertEquals("", extraWindowingModeFlagForPackage("com.tencent.mm", 29, manufacturer = "samsung", brand = "samsung"))
        assertEquals("", extraWindowingModeFlagForPackage("com.ss.android.ugc.aweme", 36, manufacturer = "samsung", brand = "samsung"))
        assertFalse(needsFullscreenResetOnEject("com.tencent.mm", 36, manufacturer = "samsung", brand = "samsung"))
    }
}
