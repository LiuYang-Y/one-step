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
    fun tapLikeGestureDetectionSkipsScrollsAndLongHolds() {
        assertTrue(isTapLikeGestureForOrientationProbe(100f, 200f, 112f, 215f, 120L))
        assertFalse(isTapLikeGestureForOrientationProbe(100f, 200f, 180f, 200f, 120L))
        assertFalse(isTapLikeGestureForOrientationProbe(100f, 200f, 105f, 205f, 750L))
    }
}
