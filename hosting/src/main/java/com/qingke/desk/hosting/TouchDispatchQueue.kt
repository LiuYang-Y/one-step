package com.qingke.desk.hosting

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 待下发的单指或多指触控快照（由 [TouchDispatchQueue] 在单线程中顺序投递）。
 *
 * 所有坐标与指针数组均为独立副本，避免与 UI 线程复用数组发生并发覆盖。
 */
internal class QueuedTouchEvent(
    val displayId: Int,
    var action: Int,
    var pointerCount: Int,
    var pointerIds: IntArray,
    var xs: FloatArray,
    var ys: FloatArray,
    var downTimeMs: Long,
    var eventTimeMs: Long,
    var isSinglePointerFastPath: Boolean,
) {
    val maskedAction: Int get() = action and ACTION_MASK
    val isMove: Boolean get() = maskedAction == ACTION_MOVE

    companion object {
        const val ACTION_MASK = 0xFF
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
        const val ACTION_POINTER_DOWN = 5
        const val ACTION_POINTER_UP = 6
    }
}

/**
 * 宿主侧单线程非阻塞触控合并分发队列（纯 Kotlin 核心，便于 JVM 单元测试）。
 *
 * 设计契约：
 * - 所有触控事件在独立高优先级守护线程按 FIFO 严格串行投递至远端 oneway Binder，不阻塞 UI 线程；
 * - 当分发线程繁忙时，同一 `displayId` 连续到达的 `ACTION_MOVE` 在队列原地覆盖合并，仅保留最新一帧坐标，
 *   彻底消除 120Hz/240Hz 高刷屏滑动积压与拖影；
 * - `ACTION_DOWN` / `ACTION_UP` / `ACTION_POINTER_DOWN` / `ACTION_POINTER_UP` / `ACTION_CANCEL` 严格保序、
 *   绝不丢弃，且任何新关键事件入队都会封口前序待发 `MOVE`，确保「最后一次 MOVE 必在 UP 之前下发」。
 */
internal class TouchDispatchQueue(
    private val threadName: String = "onestep-touch-dispatch",
    private val autoStart: Boolean = true,
    private val onDispatch: (QueuedTouchEvent) -> Unit,
) {
    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val queue = ArrayDeque<QueuedTouchEvent>()
    private val pendingMoveByDisplay = HashMap<Int, QueuedTouchEvent>()
    private val closed = AtomicBoolean(false)
    private val coalescedMoves = AtomicLong(0L)
    private var workerThread: Thread? = null

    init {
        if (autoStart) {
            lock.withLock { ensureWorkerStartedLocked() }
        }
    }

    val coalescedMoveCount: Long get() = coalescedMoves.get()

    fun enqueueSingle(
        displayId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long,
    ): Boolean {
        if (closed.get()) return false
        val masked = action and QueuedTouchEvent.ACTION_MASK
        return lock.withLock {
            if (closed.get()) return@withLock false
            if (masked == QueuedTouchEvent.ACTION_MOVE) {
                val existing = pendingMoveByDisplay[displayId]
                if (existing != null) {
                    if (existing.pointerIds.size < 1) {
                        existing.pointerIds = IntArray(1)
                        existing.xs = FloatArray(1)
                        existing.ys = FloatArray(1)
                    }
                    existing.action = action
                    existing.pointerCount = 1
                    existing.pointerIds[0] = 0
                    existing.xs[0] = x
                    existing.ys[0] = y
                    existing.downTimeMs = downTimeMs
                    existing.eventTimeMs = eventTimeMs
                    existing.isSinglePointerFastPath = true
                    coalescedMoves.incrementAndGet()
                    notEmpty.signalAll()
                    return@withLock true
                }
                val node = QueuedTouchEvent(
                    displayId = displayId,
                    action = action,
                    pointerCount = 1,
                    pointerIds = intArrayOf(0),
                    xs = floatArrayOf(x),
                    ys = floatArrayOf(y),
                    downTimeMs = downTimeMs,
                    eventTimeMs = eventTimeMs,
                    isSinglePointerFastPath = true,
                )
                queue.addLast(node)
                pendingMoveByDisplay[displayId] = node
            } else {
                // 关键事件封口前序 MOVE，确保严格相对顺序（如最后一次 MOVE 必在 UP 之前发出）
                pendingMoveByDisplay.remove(displayId)
                queue.addLast(
                    QueuedTouchEvent(
                        displayId = displayId,
                        action = action,
                        pointerCount = 1,
                        pointerIds = intArrayOf(0),
                        xs = floatArrayOf(x),
                        ys = floatArrayOf(y),
                        downTimeMs = downTimeMs,
                        eventTimeMs = eventTimeMs,
                        isSinglePointerFastPath = true,
                    ),
                )
            }
            if (autoStart) ensureWorkerStartedLocked()
            notEmpty.signalAll()
            true
        }
    }

    fun enqueueMulti(
        displayId: Int,
        action: Int,
        pointerCount: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        downTimeMs: Long,
        eventTimeMs: Long,
    ): Boolean {
        if (closed.get() || pointerCount <= 0) return false
        val safeCount = minOf(pointerCount, pointerIds.size, xs.size, ys.size)
        if (safeCount <= 0) return false
        val masked = action and QueuedTouchEvent.ACTION_MASK
        return lock.withLock {
            if (closed.get()) return@withLock false
            if (masked == QueuedTouchEvent.ACTION_MOVE) {
                val existing = pendingMoveByDisplay[displayId]
                if (existing != null) {
                    if (existing.pointerIds.size < safeCount) {
                        existing.pointerIds = IntArray(safeCount)
                        existing.xs = FloatArray(safeCount)
                        existing.ys = FloatArray(safeCount)
                    }
                    System.arraycopy(pointerIds, 0, existing.pointerIds, 0, safeCount)
                    System.arraycopy(xs, 0, existing.xs, 0, safeCount)
                    System.arraycopy(ys, 0, existing.ys, 0, safeCount)
                    existing.action = action
                    existing.pointerCount = safeCount
                    existing.downTimeMs = downTimeMs
                    existing.eventTimeMs = eventTimeMs
                    existing.isSinglePointerFastPath = false
                    coalescedMoves.incrementAndGet()
                    notEmpty.signalAll()
                    return@withLock true
                }
                val node = QueuedTouchEvent(
                    displayId = displayId,
                    action = action,
                    pointerCount = safeCount,
                    pointerIds = pointerIds.copyOf(safeCount),
                    xs = xs.copyOf(safeCount),
                    ys = ys.copyOf(safeCount),
                    downTimeMs = downTimeMs,
                    eventTimeMs = eventTimeMs,
                    isSinglePointerFastPath = false,
                )
                queue.addLast(node)
                pendingMoveByDisplay[displayId] = node
            } else {
                pendingMoveByDisplay.remove(displayId)
                queue.addLast(
                    QueuedTouchEvent(
                        displayId = displayId,
                        action = action,
                        pointerCount = safeCount,
                        pointerIds = pointerIds.copyOf(safeCount),
                        xs = xs.copyOf(safeCount),
                        ys = ys.copyOf(safeCount),
                        downTimeMs = downTimeMs,
                        eventTimeMs = eventTimeMs,
                        isSinglePointerFastPath = false,
                    ),
                )
            }
            if (autoStart) ensureWorkerStartedLocked()
            notEmpty.signalAll()
            true
        }
    }

    /** 仅用于测试或手动驱动模式：立即排空当前队列并投递全部已合并事件。 */
    internal fun drainAllForTest() {
        while (true) {
            val next = pollNextLockedOrNull() ?: return
            onDispatch(next)
        }
    }

    fun clearDisplay(displayId: Int) {
        lock.withLock {
            pendingMoveByDisplay.remove(displayId)
            queue.removeAll { it.displayId == displayId }
        }
    }

    fun clear() {
        lock.withLock {
            pendingMoveByDisplay.clear()
            queue.clear()
        }
    }

    fun shutdown() {
        if (!closed.compareAndSet(false, true)) return
        val threadToInterrupt: Thread?
        lock.withLock {
            pendingMoveByDisplay.clear()
            queue.clear()
            threadToInterrupt = workerThread
            workerThread = null
            notEmpty.signalAll()
        }
        threadToInterrupt?.interrupt()
    }

    private fun pollNextLockedOrNull(): QueuedTouchEvent? = lock.withLock {
        if (queue.isEmpty()) return@withLock null
        val ev = queue.removeFirst()
        if (pendingMoveByDisplay[ev.displayId] === ev) {
            pendingMoveByDisplay.remove(ev.displayId)
        }
        ev
    }

    private fun ensureWorkerStartedLocked() {
        val current = workerThread
        if (current != null && current.isAlive) return
        val t = Thread(
            {
                runCatching {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
                }
                while (!closed.get()) {
                    val next = lock.withLock {
                        while (queue.isEmpty() && !closed.get()) {
                            try {
                                notEmpty.await()
                            } catch (_: InterruptedException) {
                                if (closed.get()) return@withLock null
                            }
                        }
                        if (closed.get() || queue.isEmpty()) {
                            null
                        } else {
                            val ev = queue.removeFirst()
                            if (pendingMoveByDisplay[ev.displayId] === ev) {
                                pendingMoveByDisplay.remove(ev.displayId)
                            }
                            ev
                        }
                    } ?: continue
                    runCatching { onDispatch(next) }
                }
            },
            threadName,
        ).apply {
            isDaemon = true
            start()
        }
        workerThread = t
    }
}
