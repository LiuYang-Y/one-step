package com.qingke.desk.hosting

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchStreamSanitizerTest {

    @Test
    fun preservesRemainingPointerIdWhenFirstFingerLiftsBeforeSecond() {
        val sanitizer = TouchStreamSanitizer()
        val displayId = 901

        // 1. 第一指 (id=0) 按下
        val down = sanitizer.sanitize(
            displayId = displayId,
            action = TouchStreamSanitizer.ACTION_DOWN,
            pointerCount = 1,
            pointerIds = intArrayOf(0),
            xs = floatArrayOf(100f),
            ys = floatArrayOf(200f),
            downTimeMs = 1000L,
            eventTimeMs = 1000L,
        )
        assertEquals(1, down.size)
        assertEquals(TouchStreamSanitizer.ACTION_DOWN, down[0].action)
        assertArrayEquals(intArrayOf(0), down[0].pointerIds)

        // 2. 第二指 (id=1) 按下
        val ptrDown = sanitizer.sanitize(
            displayId = displayId,
            action = (1 shl TouchStreamSanitizer.ACTION_POINTER_INDEX_SHIFT) or TouchStreamSanitizer.ACTION_POINTER_DOWN,
            pointerCount = 2,
            pointerIds = intArrayOf(0, 1),
            xs = floatArrayOf(100f, 300f),
            ys = floatArrayOf(200f, 400f),
            downTimeMs = 1000L,
            eventTimeMs = 1010L,
        )
        assertEquals(1, ptrDown.size)
        assertEquals((1 shl 8) or TouchStreamSanitizer.ACTION_POINTER_DOWN, ptrDown[0].action)
        assertArrayEquals(intArrayOf(0, 1), ptrDown[0].pointerIds)

        // 3. 第一指 (id=0) 先抬起 -> POINTER_UP(index=0)
        val ptrUp = sanitizer.sanitize(
            displayId = displayId,
            action = (0 shl TouchStreamSanitizer.ACTION_POINTER_INDEX_SHIFT) or TouchStreamSanitizer.ACTION_POINTER_UP,
            pointerCount = 2,
            pointerIds = intArrayOf(0, 1),
            xs = floatArrayOf(110f, 310f),
            ys = floatArrayOf(210f, 410f),
            downTimeMs = 1000L,
            eventTimeMs = 1020L,
        )
        assertEquals(1, ptrUp.size)
        assertEquals((0 shl 8) or TouchStreamSanitizer.ACTION_POINTER_UP, ptrUp[0].action)
        assertArrayEquals(intArrayOf(0, 1), ptrUp[0].pointerIds)

        // 4. 仅剩第二指 (id=1) 移动 -> 必须保持 pointerId=1
        val move = sanitizer.sanitize(
            displayId = displayId,
            action = TouchStreamSanitizer.ACTION_MOVE,
            pointerCount = 1,
            pointerIds = intArrayOf(1),
            xs = floatArrayOf(320f),
            ys = floatArrayOf(420f),
            downTimeMs = 1000L,
            eventTimeMs = 1030L,
        )
        assertEquals(1, move.size)
        assertEquals(TouchStreamSanitizer.ACTION_MOVE, move[0].action)
        assertArrayEquals(intArrayOf(1), move[0].pointerIds)

        // 5. 第二指 (id=1) 抬起 -> 必须保持 pointerId=1
        val up = sanitizer.sanitize(
            displayId = displayId,
            action = TouchStreamSanitizer.ACTION_UP,
            pointerCount = 1,
            pointerIds = intArrayOf(1),
            xs = floatArrayOf(325f),
            ys = floatArrayOf(425f),
            downTimeMs = 1000L,
            eventTimeMs = 1040L,
        )
        assertEquals(1, up.size)
        assertEquals(TouchStreamSanitizer.ACTION_UP, up[0].action)
        assertArrayEquals(intArrayOf(1), up[0].pointerIds)

        // 6. 下一轮单指点击可直接干净 DOWN，无需补发 CANCEL
        val nextDown = sanitizer.sanitize(
            displayId = displayId,
            action = TouchStreamSanitizer.ACTION_DOWN,
            pointerCount = 1,
            pointerIds = intArrayOf(0),
            xs = floatArrayOf(50f),
            ys = floatArrayOf(60f),
            downTimeMs = 2000L,
            eventTimeMs = 2000L,
        )
        assertEquals(1, nextDown.size)
        assertEquals(TouchStreamSanitizer.ACTION_DOWN, nextDown[0].action)
    }

    @Test
    fun autoRecoversFromDanglingPointerBeforeNewDown() {
        val sanitizer = TouchStreamSanitizer()
        val displayId = 898

        sanitizer.sanitize(displayId, TouchStreamSanitizer.ACTION_DOWN, 1, intArrayOf(0), floatArrayOf(10f), floatArrayOf(20f), 100L, 100L)
        sanitizer.sanitize(
            displayId,
            (1 shl 8) or TouchStreamSanitizer.ACTION_POINTER_DOWN,
            2,
            intArrayOf(0, 1),
            floatArrayOf(10f, 30f),
            floatArrayOf(20f, 40f),
            100L,
            110L,
        )
        // 第一指抬起后，第二指 (id=1) 未收到 UP 就异常中断
        sanitizer.sanitize(
            displayId,
            (0 shl 8) or TouchStreamSanitizer.ACTION_POINTER_UP,
            2,
            intArrayOf(0, 1),
            floatArrayOf(10f, 30f),
            floatArrayOf(20f, 40f),
            100L,
            120L,
        )

        val recovery = sanitizer.sanitize(
            displayId,
            TouchStreamSanitizer.ACTION_DOWN,
            1,
            intArrayOf(0),
            floatArrayOf(50f),
            floatArrayOf(60f),
            500L,
            500L,
        )
        assertEquals(2, recovery.size)
        assertEquals(TouchStreamSanitizer.ACTION_CANCEL, recovery[0].action)
        assertArrayEquals(intArrayOf(1), recovery[0].pointerIds)
        assertEquals(TouchStreamSanitizer.ACTION_DOWN, recovery[1].action)
        assertArrayEquals(intArrayOf(0), recovery[1].pointerIds)
    }

    @Test
    fun handlesThreeFingersLiftedInArbitraryOrder() {
        val sanitizer = TouchStreamSanitizer()
        val displayId = 900

        sanitizer.sanitize(displayId, TouchStreamSanitizer.ACTION_DOWN, 1, intArrayOf(0), floatArrayOf(1f), floatArrayOf(1f), 10L, 10L)
        sanitizer.sanitize(displayId, (1 shl 8) or TouchStreamSanitizer.ACTION_POINTER_DOWN, 2, intArrayOf(0, 1), floatArrayOf(1f, 2f), floatArrayOf(1f, 2f), 10L, 20L)
        sanitizer.sanitize(displayId, (2 shl 8) or TouchStreamSanitizer.ACTION_POINTER_DOWN, 3, intArrayOf(0, 1, 2), floatArrayOf(1f, 2f, 3f), floatArrayOf(1f, 2f, 3f), 10L, 30L)

        // 先抬起中间指 id=1
        val up1 = sanitizer.sanitize(displayId, (1 shl 8) or TouchStreamSanitizer.ACTION_POINTER_UP, 3, intArrayOf(0, 1, 2), floatArrayOf(1f, 2f, 3f), floatArrayOf(1f, 2f, 3f), 10L, 40L)
        assertEquals((1 shl 8) or TouchStreamSanitizer.ACTION_POINTER_UP, up1[0].action)
        assertArrayEquals(intArrayOf(0, 1, 2), up1[0].pointerIds)

        // 再抬起 id=0
        val up0 = sanitizer.sanitize(displayId, (0 shl 8) or TouchStreamSanitizer.ACTION_POINTER_UP, 2, intArrayOf(0, 2), floatArrayOf(1f, 3f), floatArrayOf(1f, 3f), 10L, 50L)
        assertEquals((0 shl 8) or TouchStreamSanitizer.ACTION_POINTER_UP, up0[0].action)
        assertArrayEquals(intArrayOf(0, 2), up0[0].pointerIds)

        // 最后抬起 id=2
        val up2 = sanitizer.sanitize(displayId, TouchStreamSanitizer.ACTION_UP, 1, intArrayOf(2), floatArrayOf(3f), floatArrayOf(3f), 10L, 60L)
        assertEquals(TouchStreamSanitizer.ACTION_UP, up2[0].action)
        assertArrayEquals(intArrayOf(2), up2[0].pointerIds)
    }

    @Test
    fun sanitizeWithTraceReportsAnomalies() {
        val sanitizer = TouchStreamSanitizer()
        val displayId = 905

        // 孤立 UP
        val orphanUp = sanitizer.sanitizeWithTrace(displayId, TouchStreamSanitizer.ACTION_UP, 1, intArrayOf(0), floatArrayOf(1f), floatArrayOf(1f), 10L, 10L)
        assertEquals(0, orphanUp.events.size)
        assertEquals("orphan_up_dropped", orphanUp.note)

        // 正常 DOWN -> 悬空后新 DOWN 应记录 auto_cancel_dangling
        sanitizer.sanitizeWithTrace(displayId, TouchStreamSanitizer.ACTION_DOWN, 1, intArrayOf(0), floatArrayOf(1f), floatArrayOf(1f), 20L, 20L)
        val recovery = sanitizer.sanitizeWithTrace(displayId, TouchStreamSanitizer.ACTION_DOWN, 1, intArrayOf(0), floatArrayOf(2f), floatArrayOf(2f), 30L, 30L)
        assertEquals(2, recovery.events.size)
        assertEquals("auto_cancel_dangling(ids=0)", recovery.note)

        // 时间戳倒流应记录 clamped_time
        val clamped = sanitizer.sanitizeWithTrace(displayId, TouchStreamSanitizer.ACTION_UP, 1, intArrayOf(0), floatArrayOf(2f), floatArrayOf(2f), 30L, 25L)
        assertEquals(1, clamped.events.size)
        assertEquals("clamped_time(25->30)", clamped.note)
    }

    @Test
    fun inPlaceMoveUpdatesPreserveMultiPointerCoordinatesWithoutCrossTalk() {
        val sanitizer = TouchStreamSanitizer()
        val displayId = 906

        sanitizer.sanitize(displayId, TouchStreamSanitizer.ACTION_DOWN, 1, intArrayOf(0), floatArrayOf(10f), floatArrayOf(20f), 100L, 100L)
        sanitizer.sanitize(
            displayId,
            (1 shl TouchStreamSanitizer.ACTION_POINTER_INDEX_SHIFT) or TouchStreamSanitizer.ACTION_POINTER_DOWN,
            2,
            intArrayOf(0, 1),
            floatArrayOf(10f, 100f),
            floatArrayOf(20f, 200f),
            100L,
            110L,
        )

        val move1 = sanitizer.sanitize(
            displayId,
            TouchStreamSanitizer.ACTION_MOVE,
            2,
            intArrayOf(0, 1),
            floatArrayOf(15f, 110f),
            floatArrayOf(25f, 210f),
            100L,
            120L,
        )
        assertEquals(1, move1.size)
        assertArrayEquals(floatArrayOf(15f, 110f), move1[0].xs, 0.001f)
        assertArrayEquals(floatArrayOf(25f, 210f), move1[0].ys, 0.001f)

        val move2 = sanitizer.sanitize(
            displayId,
            TouchStreamSanitizer.ACTION_MOVE,
            2,
            intArrayOf(0, 1),
            floatArrayOf(22f, 125f),
            floatArrayOf(32f, 225f),
            100L,
            130L,
        )
        assertEquals(1, move2.size)
        assertArrayEquals(floatArrayOf(22f, 125f), move2[0].xs, 0.001f)
        assertArrayEquals(floatArrayOf(32f, 225f), move2[0].ys, 0.001f)
    }

    @Test
    fun handlesEmptyArraysOverTenPointersAndMultiDisplayIsolation() {
        val sanitizer = TouchStreamSanitizer()
        assertTrue(
            sanitizer.sanitize(
                displayId = 10,
                action = TouchStreamSanitizer.ACTION_DOWN,
                pointerCount = 0,
                pointerIds = IntArray(0),
                xs = FloatArray(0),
                ys = FloatArray(0),
                downTimeMs = 100L,
                eventTimeMs = 100L,
            ).isEmpty(),
        )

        // 超过 10 指输入截断至安全上限 10 而不越界
        val ids = IntArray(12) { it }
        val xs = FloatArray(12) { it * 10f }
        val ys = FloatArray(12) { it * 20f }
        val clamped = sanitizer.sanitize(
            displayId = 11,
            action = TouchStreamSanitizer.ACTION_DOWN,
            pointerCount = 12,
            pointerIds = ids,
            xs = xs,
            ys = ys,
            downTimeMs = 200L,
            eventTimeMs = 200L,
        )
        assertEquals(1, clamped.size)
        assertTrue(clamped[0].pointerIds.size in 1..10)

        // 不同 displayId 彼此独立，不产生跨屏污染
        sanitizer.sanitize(21, TouchStreamSanitizer.ACTION_DOWN, 1, intArrayOf(0), floatArrayOf(1f), floatArrayOf(1f), 300L, 300L)
        val otherDisplayDown = sanitizer.sanitize(22, TouchStreamSanitizer.ACTION_DOWN, 1, intArrayOf(0), floatArrayOf(9f), floatArrayOf(9f), 310L, 310L)
        assertEquals(1, otherDisplayDown.size)
        assertEquals(TouchStreamSanitizer.ACTION_DOWN, otherDisplayDown[0].action)
    }

    @Test
    fun sanitizedTouchEventEqualityComparesArrayContents() {
        val a = SanitizedTouchEvent(
            action = TouchStreamSanitizer.ACTION_MOVE,
            pointerIds = intArrayOf(0, 1),
            xs = floatArrayOf(10f, 20f),
            ys = floatArrayOf(30f, 40f),
            downTimeMs = 100L,
            eventTimeMs = 110L,
        )
        val b = SanitizedTouchEvent(
            action = TouchStreamSanitizer.ACTION_MOVE,
            pointerIds = intArrayOf(0, 1),
            xs = floatArrayOf(10f, 20f),
            ys = floatArrayOf(30f, 40f),
            downTimeMs = 100L,
            eventTimeMs = 110L,
        )
        val c = SanitizedTouchEvent(
            action = TouchStreamSanitizer.ACTION_MOVE,
            pointerIds = intArrayOf(0, 1),
            xs = floatArrayOf(99f, 20f),
            ys = floatArrayOf(30f, 40f),
            downTimeMs = 100L,
            eventTimeMs = 110L,
        )
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }
}
