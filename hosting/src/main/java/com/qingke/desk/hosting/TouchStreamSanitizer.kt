package com.qingke.desk.hosting

/**
 * 纯 Kotlin 触控事件流状态机（无 Android Framework 依赖，便于 JVM 单元测试）。
 *
 * 负责维护每个虚拟屏当前按下的真实 `pointerId` 集合，确保注入 `InputDispatcher` 的
 * `DOWN / POINTER_DOWN / MOVE / POINTER_UP / UP / CANCEL` 序列严格满足 `InputVerifier` 契约：
 * - `MOVE` / `UP` / `POINTER_UP` 携带的指针 ID 与数量必须与当前已按下指针完全一致；
 * - 若上一手势异常中断导致存在悬空指针，新的 `ACTION_DOWN` 到来前自动补发 `ACTION_CANCEL` 复位。
 */
internal data class SanitizedTouchEvent(
    val action: Int,
    val pointerIds: IntArray,
    val xs: FloatArray,
    val ys: FloatArray,
    val downTimeMs: Long,
    val eventTimeMs: Long,
)

internal class TouchStreamSanitizer {

    private class DisplayTouchState {
        val activePointers = LinkedHashMap<Int, Pair<Float, Float>>()
        var downTimeMs: Long = 0L
        var lastEventTimeMs: Long = 0L
    }

    private val states = HashMap<Int, DisplayTouchState>()

    fun sanitize(
        displayId: Int,
        action: Int,
        pointerCount: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        downTimeMs: Long,
        eventTimeMs: Long,
    ): List<SanitizedTouchEvent> {
        val count = minOf(pointerCount, pointerIds.size, xs.size, ys.size, MAX_POINTERS)
        if (count <= 0) return emptyList()

        val state = states.getOrPut(displayId) { DisplayTouchState() }
        val masked = action and ACTION_MASK
        val actionIndex = (action and ACTION_POINTER_INDEX_MASK) ushr ACTION_POINTER_INDEX_SHIFT
        val safeDown = if (downTimeMs > 0L) downTimeMs else eventTimeMs.coerceAtLeast(1L)
        val safeEvent = eventTimeMs.coerceAtLeast(safeDown)

        return when (masked) {
            ACTION_DOWN -> handleDown(state, pointerIds[0], xs[0], ys[0], safeDown, safeEvent)
            ACTION_POINTER_DOWN -> handlePointerDown(state, actionIndex, count, pointerIds, xs, ys, safeDown, safeEvent)
            ACTION_MOVE -> handleMove(state, count, pointerIds, xs, ys, safeEvent)
            ACTION_POINTER_UP -> handlePointerUp(state, actionIndex, count, pointerIds, xs, ys, safeEvent)
            ACTION_UP -> handleUp(state, count, pointerIds, xs, ys, safeEvent)
            ACTION_CANCEL -> handleCancel(state, safeEvent)
            else -> emptyList()
        }
    }

    fun clearDisplay(displayId: Int) {
        states.remove(displayId)
    }

    fun clearAll() {
        states.clear()
    }

    private fun handleDown(
        state: DisplayTouchState,
        pointerId: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long,
    ): List<SanitizedTouchEvent> {
        val out = ArrayList<SanitizedTouchEvent>(2)
        if (state.activePointers.isNotEmpty()) {
            val cancelTime = maxOf(eventTimeMs, state.lastEventTimeMs)
            out.add(snapshotEvent(ACTION_CANCEL, state.activePointers, state.downTimeMs, cancelTime))
            state.activePointers.clear()
        }
        state.downTimeMs = downTimeMs
        state.lastEventTimeMs = maxOf(eventTimeMs, downTimeMs)
        state.activePointers[pointerId] = x to y
        out.add(
            SanitizedTouchEvent(
                action = ACTION_DOWN,
                pointerIds = intArrayOf(pointerId),
                xs = floatArrayOf(x),
                ys = floatArrayOf(y),
                downTimeMs = state.downTimeMs,
                eventTimeMs = state.lastEventTimeMs,
            ),
        )
        return out
    }

    private fun handlePointerDown(
        state: DisplayTouchState,
        actionIndex: Int,
        count: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        downTimeMs: Long,
        eventTimeMs: Long,
    ): List<SanitizedTouchEvent> {
        if (actionIndex !in 0 until count) return emptyList()
        val newId = pointerIds[actionIndex]
        if (state.activePointers.isEmpty()) {
            return handleDown(state, newId, xs[actionIndex], ys[actionIndex], downTimeMs, eventTimeMs)
        }
        if (newId in state.activePointers) return emptyList()

        updateActiveCoords(state, count, pointerIds, xs, ys)
        state.activePointers[newId] = xs[actionIndex] to ys[actionIndex]
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)

        val emitIndex = state.activePointers.keys.indexOf(newId)
        val composedAction = (emitIndex shl ACTION_POINTER_INDEX_SHIFT) or ACTION_POINTER_DOWN
        return listOf(snapshotEvent(composedAction, state.activePointers, state.downTimeMs, state.lastEventTimeMs))
    }

    private fun handleMove(
        state: DisplayTouchState,
        count: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        eventTimeMs: Long,
    ): List<SanitizedTouchEvent> {
        if (state.activePointers.isEmpty()) return emptyList()
        updateActiveCoords(state, count, pointerIds, xs, ys)
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)
        return listOf(snapshotEvent(ACTION_MOVE, state.activePointers, state.downTimeMs, state.lastEventTimeMs))
    }

    private fun handlePointerUp(
        state: DisplayTouchState,
        actionIndex: Int,
        count: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        eventTimeMs: Long,
    ): List<SanitizedTouchEvent> {
        if (actionIndex !in 0 until count) return emptyList()
        val upId = pointerIds[actionIndex]
        if (upId !in state.activePointers) return emptyList()

        updateActiveCoords(state, count, pointerIds, xs, ys)
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)

        if (state.activePointers.size == 1) {
            val event = snapshotEvent(ACTION_UP, state.activePointers, state.downTimeMs, state.lastEventTimeMs)
            state.activePointers.clear()
            return listOf(event)
        }

        val emitIndex = state.activePointers.keys.indexOf(upId)
        val composedAction = (emitIndex shl ACTION_POINTER_INDEX_SHIFT) or ACTION_POINTER_UP
        val event = snapshotEvent(composedAction, state.activePointers, state.downTimeMs, state.lastEventTimeMs)
        state.activePointers.remove(upId)
        return listOf(event)
    }

    private fun handleUp(
        state: DisplayTouchState,
        count: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        eventTimeMs: Long,
    ): List<SanitizedTouchEvent> {
        if (state.activePointers.isEmpty()) return emptyList()
        updateActiveCoords(state, count, pointerIds, xs, ys)
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)

        val actionToEmit = if (state.activePointers.size == 1) ACTION_UP else ACTION_CANCEL
        val event = snapshotEvent(actionToEmit, state.activePointers, state.downTimeMs, state.lastEventTimeMs)
        state.activePointers.clear()
        return listOf(event)
    }

    private fun handleCancel(
        state: DisplayTouchState,
        eventTimeMs: Long,
    ): List<SanitizedTouchEvent> {
        if (state.activePointers.isEmpty()) return emptyList()
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)
        val event = snapshotEvent(ACTION_CANCEL, state.activePointers, state.downTimeMs, state.lastEventTimeMs)
        state.activePointers.clear()
        return listOf(event)
    }

    private fun updateActiveCoords(
        state: DisplayTouchState,
        count: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
    ) {
        for (i in 0 until count) {
            val id = pointerIds[i]
            if (id in state.activePointers) {
                state.activePointers[id] = xs[i] to ys[i]
            }
        }
    }

    private fun snapshotEvent(
        action: Int,
        active: LinkedHashMap<Int, Pair<Float, Float>>,
        downTimeMs: Long,
        eventTimeMs: Long,
    ): SanitizedTouchEvent {
        val n = active.size
        val ids = IntArray(n)
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        var idx = 0
        for ((id, pos) in active) {
            ids[idx] = id
            xs[idx] = pos.first
            ys[idx] = pos.second
            idx++
        }
        return SanitizedTouchEvent(
            action = action,
            pointerIds = ids,
            xs = xs,
            ys = ys,
            downTimeMs = downTimeMs,
            eventTimeMs = eventTimeMs,
        )
    }

    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
        const val ACTION_POINTER_DOWN = 5
        const val ACTION_POINTER_UP = 6
        const val ACTION_MASK = 0xff
        const val ACTION_POINTER_INDEX_MASK = 0xff00
        const val ACTION_POINTER_INDEX_SHIFT = 8
        const val MAX_POINTERS = 10
    }
}
