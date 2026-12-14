package com.qingke.desk.hosting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayOrientationParserTest {

    @Test
    fun classifyRequestedOrientationHandlesConstantsAndIntegers() {
        assertEquals(SlotOrientationRequest.LANDSCAPE, classifyRequestedOrientation("SCREEN_ORIENTATION_LANDSCAPE"))
        assertEquals(SlotOrientationRequest.LANDSCAPE, classifyRequestedOrientation("SCREEN_ORIENTATION_SENSOR_LANDSCAPE"))
        assertEquals(SlotOrientationRequest.LANDSCAPE, classifyRequestedOrientation("SCREEN_ORIENTATION_USER_LANDSCAPE"))
        assertEquals(SlotOrientationRequest.LANDSCAPE, classifyRequestedOrientation("SCREEN_ORIENTATION_REVERSE_LANDSCAPE"))
        assertEquals(SlotOrientationRequest.LANDSCAPE, classifyRequestedOrientation("6"))

        assertEquals(SlotOrientationRequest.PORTRAIT, classifyRequestedOrientation("SCREEN_ORIENTATION_PORTRAIT"))
        assertEquals(SlotOrientationRequest.PORTRAIT, classifyRequestedOrientation("SCREEN_ORIENTATION_SENSOR_PORTRAIT"))
        assertEquals(SlotOrientationRequest.PORTRAIT, classifyRequestedOrientation("1"))

        assertEquals(SlotOrientationRequest.UNSPECIFIED, classifyRequestedOrientation("SCREEN_ORIENTATION_UNSPECIFIED"))
        assertEquals(SlotOrientationRequest.UNSPECIFIED, classifyRequestedOrientation("SCREEN_ORIENTATION_FULL_USER"))
        assertEquals(SlotOrientationRequest.UNSPECIFIED, classifyRequestedOrientation(""))
    }

    @Test
    fun parseDisplayTopOrientationRequestsPrefersResumedActivityPerDisplay() {
        val sample = """
            Display #0 (activities from top to bottom):
                * Hist  #0: ActivityRecord{176 u0 com.qingke.onestep/com.qingke.desk.onestep.MainActivity t1}
                  state=RESUMED finishing=false
                  requestedOrientation=SCREEN_ORIENTATION_FULL_USER
            Display #19 (activities from top to bottom):
                * Hist  #1: ActivityRecord{200 u0 tv.danmaku.bili/.PlayerActivity t2}
                  state=RESUMED finishing=false
                  requestedOrientation=SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                * Hist  #0: ActivityRecord{199 u0 tv.danmaku.bili/.MainActivityV2 t2}
                  state=STOPPED finishing=false
                  requestedOrientation=SCREEN_ORIENTATION_PORTRAIT
            Display #21 (activities from top to bottom):
                * Hist  #0: ActivityRecord{212 u0 com.coolapk.market/.MainActivity t3}
                  state=RESUMED finishing=false
                  requestedOrientation=SCREEN_ORIENTATION_PORTRAIT
        """.trimIndent()

        val parsed = parseDisplayTopOrientationRequests(sample)
        assertEquals(SlotOrientationRequest.UNSPECIFIED, parsed[0])
        assertEquals(SlotOrientationRequest.LANDSCAPE, parsed[19])
        assertEquals(SlotOrientationRequest.PORTRAIT, parsed[21])
    }

    @Test
    fun parseDisplayTopOrientationRequestsIgnoresStoppedOnlyDisplaysDuringBackgroundOrLock() {
        val sample = """
            Display #19 (activities from top to bottom):
                * Hist  #1: ActivityRecord{200 u0 tv.danmaku.bili/.PlayerActivity t2}
                  state=STOPPED finishing=false
                  requestedOrientation=SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                * Hist  #0: ActivityRecord{199 u0 tv.danmaku.bili/.MainActivityV2 t2}
                  state=STOPPED finishing=false
                  requestedOrientation=SCREEN_ORIENTATION_PORTRAIT
            Display #20 (activities from top to bottom):
                * Hist  #0: ActivityRecord{300 u0 com.ss.android.ugc.aweme/.MainActivity t3}
                  requestedOrientation=SCREEN_ORIENTATION_LANDSCAPE
        """.trimIndent()

        val parsed = parseDisplayTopOrientationRequests(sample)
        assertFalse(parsed.containsKey(19))
        assertEquals(SlotOrientationRequest.LANDSCAPE, parsed[20])
    }

    @Test
    fun parseDisplayTopOrientationRequestsSupportsAndroid11And12OrderAndFields() {
        val sample = """
            Display #0 (activities from top to bottom):
                * Hist #0: ActivityRecord{176 u0 com.qingke.onestep/com.qingke.desk.onestep.MainActivity t1}
                  mOrientation=-1
                  mState=RESUMED mStopped=false mFinishing=false
            Display #12 (activities from top to bottom):
                mOrientation=-2
                * Hist #1: ActivityRecord{200 u0 tv.danmaku.bili/.PlayerActivity t2}
                  mOrientation=6
                  mState=RESUMED mStopped=false mFinishing=false
                * Hist #0: ActivityRecord{199 u0 tv.danmaku.bili/.MainActivityV2 t2}
                  mOrientation=1
                  mState=STOPPED mStopped=true mFinishing=false
            Display #14 (activities from top to bottom):
                * Hist #0: ActivityRecord{300 u0 com.ss.android.ugc.aweme.lite/.MainActivity t3}
                  overrideOrientation=sensorLandscape,
                  mState=RESUMED mFinishing=false
            Display #15 (activities from top to bottom):
                * Hist #1: ActivityRecord{401 u0 com.lanerc.app/.OldPlayer t4}
                  requestedOrientation=SCREEN_ORIENTATION_LANDSCAPE
                  mState=RESUMED mFinishing=true
                * Hist #0: ActivityRecord{400 u0 com.lanerc.app/.MainActivity t4}
                  requestedOrientation=SCREEN_ORIENTATION_PORTRAIT
                  mState=RESUMED mFinishing=false
        """.trimIndent()

        val parsed = parseDisplayTopOrientationRequests(sample)
        assertEquals(SlotOrientationRequest.UNSPECIFIED, parsed[0])
        assertEquals(SlotOrientationRequest.LANDSCAPE, parsed[12])
        assertEquals(SlotOrientationRequest.LANDSCAPE, parsed[14])
        assertEquals(SlotOrientationRequest.PORTRAIT, parsed[15])
    }

    @Test
    fun parseWindowDisplaysOrientationsProvidesAndroid11Fallback() {
        val sample = """
            Display: mDisplayId=0 (organized)
              mCurrentAppOrientation=SCREEN_ORIENTATION_FULL_USER
              mLastOrientation=13
            Display: mDisplayId=12 (organized)
              mCurrentAppOrientation=SCREEN_ORIENTATION_SENSOR_LANDSCAPE
              mLastOrientation=6
            Display: mDisplayId=14 (organized)
              mCurrentAppOrientation=SCREEN_ORIENTATION_UNSPECIFIED
              mLastOrientation=0
        """.trimIndent()

        val parsed = parseWindowDisplaysOrientations(sample)
        assertEquals(SlotOrientationRequest.UNSPECIFIED, parsed[0])
        assertEquals(SlotOrientationRequest.LANDSCAPE, parsed[12])
        assertEquals(SlotOrientationRequest.LANDSCAPE, parsed[14])
    }

    @Test
    fun tapLikeGestureDetectionSkipsScrollsAndLongHolds() {
        assertTrue(isTapLikeGestureForOrientationProbe(100f, 200f, 112f, 215f, 120L))
        assertFalse(isTapLikeGestureForOrientationProbe(100f, 200f, 180f, 200f, 120L))
        assertFalse(isTapLikeGestureForOrientationProbe(100f, 200f, 105f, 205f, 750L))
    }

    @Test
    fun parseRecentHostedHomeHijackIdentifiesExactAppAndIgnoresUserHome() {
        val sample = """
            --------- beginning of system
                     1796879084.852  4064  8994 I ActivityTaskManager: START u0 {act=android.intent.action.MAIN cat=[android.intent.category.HOME] flg=0x10000000 xflg=0x4 cmp=com.android.launcher/.Launcher mCallingUid=10036} with LAUNCH_SINGLE_TASK from uid 10036 (com.phoenix.read) (sr=96896156) result code=2
                     1796879089.446  4064  8994 I ActivityTaskManager: START u0 {act=android.intent.action.MAIN cat=[android.intent.category.HOME] flg=0x10000000 cmp=com.android.launcher/.Launcher} from uid 10329
                     1796879090.100  4064  8994 I ActivityTaskManager: START u0 {act=android.intent.action.MAIN cat=[android.intent.category.HOME] flg=0x10000000 cmp=com.android.launcher/.Launcher} from uid 1000 (android)
        """.trimIndent()

        val hostedPkgs = mapOf(
            "com.phoenix.read" to 121,
            "com.ss.android.ugc.aweme" to 117,
        )
        val hostedUids = mapOf(
            10036 to 121,
            10329 to 117,
        )

        // Android 13~17 带包名格式（红果短剧）
        val hongguo = parseRecentHostedHomeHijack(
            logcatOutput = sample,
            hostedPackages = hostedPkgs,
            hostedUids = emptyMap(),
            nowEpochMs = 1796879085_000L,
            lastHandledEpochMs = 0L,
        )
        assertEquals(121, hongguo?.displayId)
        assertEquals("com.phoenix.read", hongguo?.packageName)
        assertEquals(1796879084_852L, hongguo?.eventEpochMs)

        // Android 10~12 仅 UID 格式（抖音），同时忽略最新的 system uid=1000 行
        val douyin = parseRecentHostedHomeHijack(
            logcatOutput = sample,
            hostedPackages = hostedPkgs,
            hostedUids = hostedUids,
            nowEpochMs = 1796879090_200L,
            lastHandledEpochMs = 1796879084_852L,
        )
        assertEquals(117, douyin?.displayId)
        assertEquals(10329, douyin?.uid)
        assertEquals(1796879089_446L, douyin?.eventEpochMs)

        // 已消费过的时间戳绝不重复命中（防止退出应用后紧接着手动上滑回桌面被误拦）
        val alreadyHandled = parseRecentHostedHomeHijack(
            logcatOutput = sample,
            hostedPackages = hostedPkgs,
            hostedUids = hostedUids,
            nowEpochMs = 1796879090_200L,
            lastHandledEpochMs = 1796879089_446L,
        )
        assertEquals(null, alreadyHandled)

        // 超过时间窗口的陈旧日志忽略
        val stale = parseRecentHostedHomeHijack(
            logcatOutput = sample,
            hostedPackages = hostedPkgs,
            hostedUids = hostedUids,
            nowEpochMs = 1796879095_000L,
            lastHandledEpochMs = 0L,
        )
        assertEquals(null, stale)
    }

    @Test
    fun isBackTriggeredHostedHomeHijackMatchesShortWindowSystemHomeOnly() {
        val activeDisplays = setOf(260, 261)
        val hostedPkgs = setOf("com.ss.android.ugc.aweme", "com.tencent.mm")
        // 650ms 内虚拟屏注入 BACK 后，Display 0 顶层切到系统桌面且宿主在第二位 -> 命中
        assertEquals(
            true,
            isBackTriggeredHostedHomeHijack(
                backDisplayId = 260,
                activeVirtualDisplayIds = activeDisplays,
                elapsedSinceBackUptimeMs = 180L,
                topTaskPackageName = "com.android.launcher",
                topTaskActivityType = ACTIVITY_TYPE_HOME_VALUE,
                deskIndexInDisplay0 = 1,
                hostAppPackage = "com.qingke.onestep",
                hostedPackages = hostedPkgs,
            ),
        )
        // 超出 650ms 窗口 -> 不命中（用户主动回桌面）
        assertEquals(
            false,
            isBackTriggeredHostedHomeHijack(
                backDisplayId = 260,
                activeVirtualDisplayIds = activeDisplays,
                elapsedSinceBackUptimeMs = 800L,
                topTaskPackageName = "com.android.launcher",
                topTaskActivityType = ACTIVITY_TYPE_HOME_VALUE,
                deskIndexInDisplay0 = 1,
                hostAppPackage = "com.qingke.onestep",
                hostedPackages = hostedPkgs,
            ),
        )
        // 顶层不是系统桌面而是普通第三方应用 -> 不命中
        assertEquals(
            false,
            isBackTriggeredHostedHomeHijack(
                backDisplayId = 260,
                activeVirtualDisplayIds = activeDisplays,
                elapsedSinceBackUptimeMs = 120L,
                topTaskPackageName = "com.eg.android.AlipayGphone",
                topTaskActivityType = 1,
                deskIndexInDisplay0 = 1,
                hostAppPackage = "com.qingke.onestep",
                hostedPackages = hostedPkgs,
            ),
        )
    }
}
