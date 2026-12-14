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
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SanitizedTouchEvent) return false
        return action == other.action &&
            pointerIds.contentEquals(other.pointerIds) &&
            xs.contentEquals(other.xs) &&
            ys.contentEquals(other.ys) &&
            downTimeMs == other.downTimeMs &&
            eventTimeMs == other.eventTimeMs
    }

    override fun hashCode(): Int {
        var result = action
        result = 31 * result + pointerIds.contentHashCode()
        result = 31 * result + xs.contentHashCode()
        result = 31 * result + ys.contentHashCode()
        result = 31 * result + downTimeMs.hashCode()
        result = 31 * result + eventTimeMs.hashCode()
        return result
    }
}

internal data class SanitizeTrace(
    val events: List<SanitizedTouchEvent>,
    val note: String? = null,
)

internal class TouchStreamSanitizer {

    private class PointerPos(var x: Float, var y: Float)

    private class DisplayTouchState {
        val activePointers = LinkedHashMap<Int, PointerPos>()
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
    ): List<SanitizedTouchEvent> = sanitizeWithTrace(
        displayId = displayId,
        action = action,
        pointerCount = pointerCount,
        pointerIds = pointerIds,
        xs = xs,
        ys = ys,
        downTimeMs = downTimeMs,
        eventTimeMs = eventTimeMs,
    ).events

    fun sanitizeWithTrace(
        displayId: Int,
        action: Int,
        pointerCount: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        downTimeMs: Long,
        eventTimeMs: Long,
    ): SanitizeTrace {
        val count = minOf(pointerCount, pointerIds.size, xs.size, ys.size, MAX_POINTERS)
        if (count <= 0) {
            return SanitizeTrace(emptyList(), "invalid_count($pointerCount)")
        }

        val state = states.getOrPut(displayId) { DisplayTouchState() }
        val masked = action and ACTION_MASK
        val actionIndex = (action and ACTION_POINTER_INDEX_MASK) ushr ACTION_POINTER_INDEX_SHIFT
        val safeDown = if (downTimeMs > 0L) downTimeMs else eventTimeMs.coerceAtLeast(1L)
        val safeEvent = eventTimeMs.coerceAtLeast(safeDown)
        val timeNote = if (eventTimeMs < safeDown) "clamped_time($eventTimeMs->$safeDown)" else null

        val trace = when (masked) {
            ACTION_DOWN -> handleDown(state, pointerIds[0], xs[0], ys[0], safeDown, safeEvent)
            ACTION_POINTER_DOWN -> handlePointerDown(state, actionIndex, count, pointerIds, xs, ys, safeDown, safeEvent)
            ACTION_MOVE -> handleMove(state, count, pointerIds, xs, ys, safeEvent)
            ACTION_POINTER_UP -> handlePointerUp(state, actionIndex, count, pointerIds, xs, ys, safeEvent)
            ACTION_UP -> handleUp(state, count, pointerIds, xs, ys, safeEvent)
            ACTION_CANCEL -> handleCancel(state, safeEvent)
            else -> SanitizeTrace(emptyList(), "unknown_action($masked)")
        }
        val combinedNote = when {
            timeNote != null && trace.note != null -> "$timeNote;${trace.note}"
            timeNote != null -> timeNote
            else -> trace.note
        }
        return if (combinedNote == trace.note) trace else trace.copy(note = combinedNote)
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
    ): SanitizeTrace {
        val out = ArrayList<SanitizedTouchEvent>(2)
        var note: String? = null
        if (state.activePointers.isNotEmpty()) {
            note = "auto_cancel_dangling(ids=${state.activePointers.keys.joinToString(",")})"
            val cancelTime = maxOf(eventTimeMs, state.lastEventTimeMs)
            out.add(snapshotEvent(ACTION_CANCEL, state.activePointers, state.downTimeMs, cancelTime))
            state.activePointers.clear()
        }
        state.downTimeMs = downTimeMs
        state.lastEventTimeMs = maxOf(eventTimeMs, downTimeMs)
        state.activePointers[pointerId] = PointerPos(x, y)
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
        return SanitizeTrace(out, note)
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
    ): SanitizeTrace {
        if (actionIndex !in 0 until count) {
            return SanitizeTrace(emptyList(), "bad_ptr_down_idx($actionIndex/$count)")
        }
        val newId = pointerIds[actionIndex]
        if (state.activePointers.isEmpty()) {
            val promoted = handleDown(state, newId, xs[actionIndex], ys[actionIndex], downTimeMs, eventTimeMs)
            return promoted.copy(note = "ptr_down_promoted_to_down")
        }
        if (newId in state.activePointers) {
            return SanitizeTrace(emptyList(), "dup_ptr_down_dropped(id=$newId)")
        }

        updateActiveCoords(state, count, pointerIds, xs, ys)
        state.activePointers[newId] = PointerPos(xs[actionIndex], ys[actionIndex])
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)

        val emitIndex = state.activePointers.keys.indexOf(newId)
        val composedAction = (emitIndex shl ACTION_POINTER_INDEX_SHIFT) or ACTION_POINTER_DOWN
        return SanitizeTrace(
            listOf(snapshotEvent(composedAction, state.activePointers, state.downTimeMs, state.lastEventTimeMs)),
        )
    }

    private fun handleMove(
        state: DisplayTouchState,
        count: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        eventTimeMs: Long,
    ): SanitizeTrace {
        if (state.activePointers.isEmpty()) {
            return SanitizeTrace(emptyList(), "orphan_move_dropped")
        }
        updateActiveCoords(state, count, pointerIds, xs, ys)
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)
        return SanitizeTrace(
            listOf(snapshotEvent(ACTION_MOVE, state.activePointers, state.downTimeMs, state.lastEventTimeMs)),
        )
    }

    private fun handlePointerUp(
        state: DisplayTouchState,
        actionIndex: Int,
        count: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        eventTimeMs: Long,
    ): SanitizeTrace {
        if (actionIndex !in 0 until count) {
            return SanitizeTrace(emptyList(), "bad_ptr_up_idx($actionIndex/$count)")
        }
        val upId = pointerIds[actionIndex]
        if (upId !in state.activePointers) {
            return SanitizeTrace(emptyList(), "unknown_ptr_up_dropped(id=$upId)")
        }

        updateActiveCoords(state, count, pointerIds, xs, ys)
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)

        if (state.activePointers.size == 1) {
            val event = snapshotEvent(ACTION_UP, state.activePointers, state.downTimeMs, state.lastEventTimeMs)
            state.activePointers.clear()
            return SanitizeTrace(listOf(event), "ptr_up_collapsed_to_up")
        }

        val emitIndex = state.activePointers.keys.indexOf(upId)
        val composedAction = (emitIndex shl ACTION_POINTER_INDEX_SHIFT) or ACTION_POINTER_UP
        val event = snapshotEvent(composedAction, state.activePointers, state.downTimeMs, state.lastEventTimeMs)
        state.activePointers.remove(upId)
        return SanitizeTrace(listOf(event))
    }

    private fun handleUp(
        state: DisplayTouchState,
        count: Int,
        pointerIds: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        eventTimeMs: Long,
    ): SanitizeTrace {
        if (state.activePointers.isEmpty()) {
            return SanitizeTrace(emptyList(), "orphan_up_dropped")
        }
        updateActiveCoords(state, count, pointerIds, xs, ys)
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)

        val activeSize = state.activePointers.size
        val actionToEmit = if (activeSize == 1) ACTION_UP else ACTION_CANCEL
        val note = if (activeSize > 1) "multi_up_to_cancel(active=$activeSize)" else null
        val event = snapshotEvent(actionToEmit, state.activePointers, state.downTimeMs, state.lastEventTimeMs)
        state.activePointers.clear()
        return SanitizeTrace(listOf(event), note)
    }

    private fun handleCancel(
        state: DisplayTouchState,
        eventTimeMs: Long,
    ): SanitizeTrace {
        if (state.activePointers.isEmpty()) {
            return SanitizeTrace(emptyList(), "orphan_cancel_dropped")
        }
        state.lastEventTimeMs = maxOf(eventTimeMs, state.lastEventTimeMs, state.downTimeMs)
        val event = snapshotEvent(ACTION_CANCEL, state.activePointers, state.downTimeMs, state.lastEventTimeMs)
        state.activePointers.clear()
        return SanitizeTrace(listOf(event))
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
            val pos = state.activePointers[id]
            if (pos != null) {
                pos.x = xs[i]
                pos.y = ys[i]
            }
        }
    }

    private fun snapshotEvent(
        action: Int,
        active: LinkedHashMap<Int, PointerPos>,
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
            xs[idx] = pos.x
            ys[idx] = pos.y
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
