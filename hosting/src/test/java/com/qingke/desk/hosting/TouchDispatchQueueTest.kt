package com.qingke.desk.hosting

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TouchDispatchQueueTest {

    @Test
    fun coalescesBackloggedMovesWhilePreservingOrderOfCriticalEvents() {
        val delivered = mutableListOf<Triple<Int, Float, Float>>()
        val queue = TouchDispatchQueue(autoStart = false) { ev ->
            delivered += Triple(ev.action, ev.xs[0], ev.ys[0])
        }

        queue.enqueueSingle(10, QueuedTouchEvent.ACTION_DOWN, 10f, 20f, 100L, 100L)
        queue.enqueueSingle(10, QueuedTouchEvent.ACTION_MOVE, 15f, 25f, 100L, 108L)
        queue.enqueueSingle(10, QueuedTouchEvent.ACTION_MOVE, 30f, 40f, 100L, 116L)
        queue.enqueueSingle(10, QueuedTouchEvent.ACTION_MOVE, 50f, 60f, 100L, 124L)
        queue.enqueueSingle(10, QueuedTouchEvent.ACTION_UP, 50f, 60f, 100L, 130L)
        // 下一轮手势
        queue.enqueueSingle(10, QueuedTouchEvent.ACTION_DOWN, 80f, 90f, 200L, 200L)
        queue.enqueueSingle(10, QueuedTouchEvent.ACTION_MOVE, 85f, 95f, 200L, 208L)
        queue.enqueueSingle(10, QueuedTouchEvent.ACTION_CANCEL, 85f, 95f, 200L, 212L)

        queue.drainAllForTest()

        assertEquals(2L, queue.coalescedMoveCount)
        assertEquals(
            listOf(
                Triple(QueuedTouchEvent.ACTION_DOWN, 10f, 20f),
                Triple(QueuedTouchEvent.ACTION_MOVE, 50f, 60f),
                Triple(QueuedTouchEvent.ACTION_UP, 50f, 60f),
                Triple(QueuedTouchEvent.ACTION_DOWN, 80f, 90f),
                Triple(QueuedTouchEvent.ACTION_MOVE, 85f, 95f),
                Triple(QueuedTouchEvent.ACTION_CANCEL, 85f, 95f),
            ),
            delivered,
        )
    }

    @Test
    fun isolatesReusedCallerArraysAndKeepsPointerEventsStrict() {
        val delivered = mutableListOf<Pair<Int, FloatArray>>()
        val queue = TouchDispatchQueue(autoStart = false) { ev ->
            delivered += ev.action to ev.xs.copyOf(ev.pointerCount)
        }

        val ids = intArrayOf(0, 1)
        val xs = floatArrayOf(10f, 100f)
        val ys = floatArrayOf(20f, 200f)

        val ptrDown = (1 shl 8) or QueuedTouchEvent.ACTION_POINTER_DOWN
        val ptrUp = (1 shl 8) or QueuedTouchEvent.ACTION_POINTER_UP

        queue.enqueueMulti(12, QueuedTouchEvent.ACTION_DOWN, 1, ids, xs, ys, 10L, 10L)
        queue.enqueueMulti(12, ptrDown, 2, ids, xs, ys, 10L, 15L)

        // 复用同一数组模拟 UI 线程连发多帧 MOVE
        xs[0] = 15f; xs[1] = 110f
        queue.enqueueMulti(12, QueuedTouchEvent.ACTION_MOVE, 2, ids, xs, ys, 10L, 20L)
        xs[0] = 25f; xs[1] = 130f
        queue.enqueueMulti(12, QueuedTouchEvent.ACTION_MOVE, 2, ids, xs, ys, 10L, 25L)

        // 再复用同一数组发 POINTER_UP，不应篡改队列里已快照的 MOVE
        xs[0] = 30f; xs[1] = 140f
        queue.enqueueMulti(12, ptrUp, 2, ids, xs, ys, 10L, 30L)
        // 入队后再次改写原数组，验证队列内部数据完全隔离
        xs[0] = 999f; xs[1] = 999f

        queue.drainAllForTest()

        assertEquals(4, delivered.size)
        assertEquals(QueuedTouchEvent.ACTION_DOWN, delivered[0].first)
        assertArrayEquals(floatArrayOf(10f), delivered[0].second, 1e-4f)
        assertEquals(ptrDown, delivered[1].first)
        assertArrayEquals(floatArrayOf(10f, 100f), delivered[1].second, 1e-4f)
        assertEquals(QueuedTouchEvent.ACTION_MOVE, delivered[2].first)
        assertArrayEquals(floatArrayOf(25f, 130f), delivered[2].second, 1e-4f)
        assertEquals(ptrUp, delivered[3].first)
        assertArrayEquals(floatArrayOf(30f, 140f), delivered[3].second, 1e-4f)
    }

    @Test
    fun asyncWorkerCoalescesMovesDuringSlowBinderAndNeverDropsUp() {
        val firstStarted = CountDownLatch(1)
        val allowContinue = CountDownLatch(1)
        val upReceived = CountDownLatch(1)
        val actions = mutableListOf<Pair<Int, Float>>()

        val queue = TouchDispatchQueue(threadName = "test-touch-worker") { ev ->
            synchronized(actions) {
                actions += ev.action to ev.xs[0]
            }
            if (ev.action == QueuedTouchEvent.ACTION_DOWN) {
                firstStarted.countDown()
                allowContinue.await(2, TimeUnit.SECONDS)
            } else if (ev.action == QueuedTouchEvent.ACTION_UP) {
                upReceived.countDown()
            }
        }
        try {
            queue.enqueueSingle(20, QueuedTouchEvent.ACTION_DOWN, 1f, 1f, 1L, 1L)
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

            // 消费者阻塞期间连发 50 帧 MOVE + 1 帧 UP，所有旧 MOVE 应被合并为最后 1 帧
            for (i in 1..50) {
                queue.enqueueSingle(20, QueuedTouchEvent.ACTION_MOVE, i.toFloat(), i.toFloat(), 1L, 1L + i)
            }
            queue.enqueueSingle(20, QueuedTouchEvent.ACTION_UP, 50f, 50f, 1L, 60L)
            allowContinue.countDown()

            assertTrue(upReceived.await(2, TimeUnit.SECONDS))
            assertEquals(
                listOf(
                    QueuedTouchEvent.ACTION_DOWN to 1f,
                    QueuedTouchEvent.ACTION_MOVE to 50f,
                    QueuedTouchEvent.ACTION_UP to 50f,
                ),
                actions,
            )
            assertEquals(49L, queue.coalescedMoveCount)
        } finally {
            queue.shutdown()
        }
    }
}
