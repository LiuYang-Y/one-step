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
}
