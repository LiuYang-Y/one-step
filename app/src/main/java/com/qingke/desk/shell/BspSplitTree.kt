package com.qingke.desk.shell

import androidx.compose.runtime.Immutable
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

internal const val SPLIT_DIVIDER_THICKNESS_DP = 10f

/**
 * BSP（Binary Space Partitioning）二叉空间分割树引擎：
 * 统一表达 1 / 2 / 3 / 4（及以上）窗的所有平铺拓扑，天然保证无重叠、无空洞、
 * 关窗自动回缩、任意窗边缘停靠分裂、以及每条内部接缝自动生成可拖拽分割线。
 */
internal enum class BspSplitAxis {
    /** 上下切分：first 在上，second 在下（分割线为水平线）。 */
    VERTICAL,

    /** 左右切分：first 在左，second 在右（分割线为垂直线）。 */
    HORIZONTAL,
}

internal enum class BspDockEdge {
    CENTER,
    TOP,
    BOTTOM,
    LEFT,
    RIGHT,
}

@Immutable
internal sealed interface BspNode {
    @Immutable
    data class Leaf(val slotId: String) : BspNode

    @Immutable
    data class Branch(
        val branchId: String,
        val axis: BspSplitAxis,
        val ratio: Float,
        val first: BspNode,
        val second: BspNode,
    ) : BspNode
}

@Immutable
internal data class BspPaneBoxDp(
    val slotId: String,
    val leftDp: Float,
    val topDp: Float,
    val widthDp: Float,
    val heightDp: Float,
) {
    val rightDp: Float get() = leftDp + widthDp
    val bottomDp: Float get() = topDp + heightDp
    val isLandscapeBox: Boolean get() = widthDp > heightDp * 1.08f
}

@Immutable
internal data class BspDividerSpec(
    val branchId: String,
    /** true 表示水平分割线（上下拖动）；false 表示垂直分割线（左右拖动）。 */
    val isHorizontalLine: Boolean,
    val leftDp: Float,
    val topDp: Float,
    val lengthDp: Float,
    /** 所属父容器沿拖动方向的有效可用跨度（已扣除分割线厚度）。 */
    val parentUsableSpanDp: Float,
    val currentRatio: Float,
    val minRatio: Float,
    val maxRatio: Float,
    val softSnaps: List<Float>,
    /** 该分割线所属父子树的精确包围矩形（用于局部过渡覆盖，避免遮挡无关窗口）。 */
    val parentLeftDp: Float = 0f,
    val parentTopDp: Float = 0f,
    val parentWidthDp: Float = 0f,
    val parentHeightDp: Float = 0f,
) {
    fun clamp(value: Float): Float {
        if (!value.isFinite()) return ((minRatio + maxRatio) * 0.5f)
        val lo = minOf(minRatio, maxRatio)
        val hi = maxOf(minRatio, maxRatio)
        return value.coerceIn(lo, hi)
    }

    fun applySoftSnap(raw: Float, threshold: Float = 0.016f): Pair<Float, Boolean> {
        val clamped = clamp(raw)
        for (snap in softSnaps) {
            if (abs(clamped - snap) <= threshold) {
                return clamp(snap) to true
            }
        }
        return clamped to false
    }

    /**
     * 计算单次拖动增量后的无漂移比例状态：
     * - [unclampedRatio] 忠实累计真实手指位置，不因触达 min/max 边界被截断，保证过拖回拉后指尖与分割线始终 1:1 贴合；
     * - 仅在最终视觉与布局输出 [finalRatio] 上应用合法区间 [clamp] 与温和软磁吸 [applySoftSnap]。
     */
    fun computeDragStep(
        prevUnclampedRatio: Float,
        deltaDp: Float,
        snapThreshold: Float = 0.014f,
    ): BspDividerDragStep {
        val span = parentUsableSpanDp.coerceAtLeast(60f)
        val nextUnclamped = prevUnclampedRatio + deltaDp / span
        val clamped = clamp(nextUnclamped)
        val (snapped, isSnapped) = applySoftSnap(clamped, threshold = snapThreshold)
        val finalRatio = if (isSnapped) snapped else clamped
        val hitBoundary = nextUnclamped <= minRatio + 0.002f || nextUnclamped >= maxRatio - 0.002f
        return BspDividerDragStep(
            unclampedRatio = nextUnclamped,
            finalRatio = finalRatio,
            isSnapped = isSnapped,
            hitBoundary = hitBoundary,
        )
    }

    /**
     * 判断本分割线的几何中心是否落入给定遮罩矩形内部（留 1dp 边际避免误藏外缘相邻分割线）。
     */
    fun isCoveredByRect(left: Float, top: Float, width: Float, height: Float): Boolean {
        if (width <= 1f || height <= 1f) return false
        val cx = if (isHorizontalLine) leftDp + lengthDp * 0.5f else leftDp
        val cy = if (isHorizontalLine) topDp else topDp + lengthDp * 0.5f
        val eps = 1f
        return cx > left + eps &&
            cx < left + width - eps &&
            cy > top + eps &&
            cy < top + height - eps
    }
}

@Immutable
internal data class BspDividerDragStep(
    val unclampedRatio: Float,
    val finalRatio: Float,
    val isSnapped: Boolean,
    val hitBoundary: Boolean,
)

@Immutable
internal data class BspLayoutResult(
    val boxes: List<BspPaneBoxDp>,
    val dividers: List<BspDividerSpec>,
)

internal sealed interface BspInsertResult {
    data class Applied(val root: BspNode) : BspInsertResult
    data object AlreadyPresent : BspInsertResult
    data object Full : BspInsertResult
}

internal sealed interface BspDockResult {
    data class Applied(val root: BspNode) : BspDockResult
    data object NoOp : BspDockResult
    data object RejectedTooSmall : BspDockResult
}

@Immutable
internal data class NormalizedZoneRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

@Immutable
internal data class Win11SnapTemplate(
    val id: String,
    val label: String,
    val paneCount: Int,
    /** 归一化 [0..1]×[0..1] 区块，用于顶部 Win11 Snap 缩略图绘制与悬停命中。 */
    val previewZones: List<NormalizedZoneRect>,
    /** 按有序 slotIds（长度 == paneCount）构造对应 BSP 树。 */
    val buildTree: (orderedSlotIds: List<String>) -> BspNode,
)

private val bspBranchCounter = AtomicInteger(1)

internal fun nextBspBranchId(): String = "bsp-${bspBranchCounter.getAndIncrement()}"

internal fun BspNode?.collectLeafIds(): List<String> {
    if (this == null) return emptyList()
    val out = ArrayList<String>(4)
    fun walk(node: BspNode) {
        when (node) {
            is BspNode.Leaf -> out.add(node.slotId)
            is BspNode.Branch -> {
                walk(node.first)
                walk(node.second)
            }
        }
    }
    walk(this)
    return out
}

internal fun BspNode?.leafCount(): Int = when (this) {
    null -> 0
    is BspNode.Leaf -> 1
    is BspNode.Branch -> first.leafCount() + second.leafCount()
}

internal fun BspNode?.containsLeaf(slotId: String): Boolean = when (this) {
    null -> false
    is BspNode.Leaf -> this.slotId == slotId
    is BspNode.Branch -> first.containsLeaf(slotId) || second.containsLeaf(slotId)
}

/**
 * 返回指定分割线 [branchId] 两侧子树包含的全部叶子 slotId（即本次拖拽真正会改变尺寸的窗口集合）。
 * 集合之外的窗口尺寸不变，拖动期间可全程保持 100% 实时播放而不被遮挡。
 */
internal fun bspAffectedLeafIdsForBranch(root: BspNode?, branchId: String): Set<String> {
    if (root == null) return emptySet()
    fun findBranch(node: BspNode): BspNode.Branch? = when (node) {
        is BspNode.Leaf -> null
        is BspNode.Branch -> {
            if (node.branchId == branchId) node
            else findBranch(node.first) ?: findBranch(node.second)
        }
    }
    return findBranch(root)?.collectLeafIds()?.toSet().orEmpty()
}

/**
 * 渐进式加窗（0 → 1 → 2 → 3 → 4）：
 * - 0 → 1：全屏单窗（图 2）
 * - 1 → 2：竖屏上下分屏（图 3，视听/横屏偏好自动置顶 42%，否则新应用置顶 48%）；横屏左右 50/50
 * - 2 → 3：竖屏将下格水平一分为二成「上 1 下 2」（图 4，上区收敛至 38%）；横屏将右格拆成「左 1 右 2」
 * - 3 → 4：竖屏上格为横屏/视听应用时拆为「两横两竖」，否则拆为「田字 2×2」；横屏拆左格为「田字 2×2」
 */
internal fun bspProgressiveInsert(
    root: BspNode?,
    newSlotId: String,
    newPrefersLandscape: Boolean,
    existingPrefersLandscape: (String) -> Boolean,
    isPortraitHost: Boolean,
    maxPanes: Int = 0,
): BspInsertResult {
    if (root.containsLeaf(newSlotId)) return BspInsertResult.AlreadyPresent
    val currentCount = root.leafCount()
    if (maxPanes > 0 && currentCount >= maxPanes) return BspInsertResult.Full

    if (root == null) {
        return BspInsertResult.Applied(BspNode.Leaf(newSlotId))
    }

    if (root is BspNode.Leaf) {
        val oldId = root.slotId
        val oldLandscape = existingPrefersLandscape(oldId)
        val node = if (isPortraitHost) {
            when {
                newPrefersLandscape && !oldLandscape -> BspNode.Branch(
                    branchId = nextBspBranchId(),
                    axis = BspSplitAxis.VERTICAL,
                    ratio = 0.42f,
                    first = BspNode.Leaf(newSlotId),
                    second = BspNode.Leaf(oldId),
                )
                oldLandscape && !newPrefersLandscape -> BspNode.Branch(
                    branchId = nextBspBranchId(),
                    axis = BspSplitAxis.VERTICAL,
                    ratio = 0.42f,
                    first = BspNode.Leaf(oldId),
                    second = BspNode.Leaf(newSlotId),
                )
                else -> BspNode.Branch(
                    branchId = nextBspBranchId(),
                    axis = BspSplitAxis.VERTICAL,
                    ratio = 0.48f,
                    first = BspNode.Leaf(newSlotId),
                    second = BspNode.Leaf(oldId),
                )
            }
        } else {
            BspNode.Branch(
                branchId = nextBspBranchId(),
                axis = BspSplitAxis.HORIZONTAL,
                ratio = 0.50f,
                first = BspNode.Leaf(oldId),
                second = BspNode.Leaf(newSlotId),
            )
        }
        return BspInsertResult.Applied(node)
    }

    if (currentCount == 2 && root is BspNode.Branch) {
        if (isPortraitHost) {
            if (root.axis == BspSplitAxis.VERTICAL && root.second is BspNode.Leaf) {
                val updated = root.copy(
                    ratio = root.ratio.coerceIn(0.32f, 0.44f),
                    second = BspNode.Branch(
                        branchId = nextBspBranchId(),
                        axis = BspSplitAxis.HORIZONTAL,
                        ratio = 0.50f,
                        first = root.second,
                        second = BspNode.Leaf(newSlotId),
                    ),
                )
                return BspInsertResult.Applied(updated)
            }
            if (root.axis == BspSplitAxis.HORIZONTAL && root.second is BspNode.Leaf) {
                val updated = root.copy(
                    second = BspNode.Branch(
                        branchId = nextBspBranchId(),
                        axis = BspSplitAxis.VERTICAL,
                        ratio = 0.50f,
                        first = root.second,
                        second = BspNode.Leaf(newSlotId),
                    ),
                )
                return BspInsertResult.Applied(updated)
            }
        } else {
            if (root.second is BspNode.Leaf) {
                val splitAxis = if (root.axis == BspSplitAxis.HORIZONTAL) BspSplitAxis.VERTICAL else BspSplitAxis.HORIZONTAL
                val updated = root.copy(
                    second = BspNode.Branch(
                        branchId = nextBspBranchId(),
                        axis = splitAxis,
                        ratio = 0.50f,
                        first = root.second,
                        second = BspNode.Leaf(newSlotId),
                    ),
                )
                return BspInsertResult.Applied(updated)
            }
        }
    }

    if (currentCount == 3 && root is BspNode.Branch) {
        if (isPortraitHost && root.axis == BspSplitAxis.VERTICAL && root.first is BspNode.Leaf) {
            val topLeaf = root.first
            val topIsLandscape = existingPrefersLandscape(topLeaf.slotId)
            val updated = if (topIsLandscape || newPrefersLandscape) {
                // 上 2 横 + 下 2 竖（保护横屏视频画面比例）
                root.copy(
                    ratio = 0.48f,
                    first = BspNode.Branch(
                        branchId = nextBspBranchId(),
                        axis = BspSplitAxis.VERTICAL,
                        ratio = 0.52f,
                        first = topLeaf,
                        second = BspNode.Leaf(newSlotId),
                    ),
                )
            } else {
                // 纯竖屏 4 应用：田字 2×2
                root.copy(
                    ratio = 0.50f,
                    first = BspNode.Branch(
                        branchId = nextBspBranchId(),
                        axis = BspSplitAxis.HORIZONTAL,
                        ratio = 0.50f,
                        first = topLeaf,
                        second = BspNode.Leaf(newSlotId),
                    ),
                )
            }
            return BspInsertResult.Applied(updated)
        }
        if (root.first is BspNode.Leaf) {
            val splitAxis = if (root.axis == BspSplitAxis.HORIZONTAL) BspSplitAxis.VERTICAL else BspSplitAxis.HORIZONTAL
            return BspInsertResult.Applied(
                root.copy(
                    first = BspNode.Branch(
                        branchId = nextBspBranchId(),
                        axis = splitAxis,
                        ratio = 0.50f,
                        first = root.first,
                        second = BspNode.Leaf(newSlotId),
                    ),
                ),
            )
        }
        if (root.second is BspNode.Leaf) {
            val splitAxis = if (root.axis == BspSplitAxis.HORIZONTAL) BspSplitAxis.VERTICAL else BspSplitAxis.HORIZONTAL
            return BspInsertResult.Applied(
                root.copy(
                    second = BspNode.Branch(
                        branchId = nextBspBranchId(),
                        axis = splitAxis,
                        ratio = 0.50f,
                        first = root.second,
                        second = BspNode.Leaf(newSlotId),
                    ),
                ),
            )
        }
    }

    // 兜底（如平板 4→5→6 窗）：找最浅叶子切分（交替方向避免极窄/极扁）
    return BspInsertResult.Applied(
        insertIntoShallowestLeaf(
            node = root,
            newSlotId = newSlotId,
            defaultAxis = if (isPortraitHost) BspSplitAxis.VERTICAL else BspSplitAxis.HORIZONTAL,
        ),
    )
}

private fun insertIntoShallowestLeaf(
    node: BspNode,
    newSlotId: String,
    defaultAxis: BspSplitAxis,
): BspNode {
    val targetId = findShallowestLeafId(node)
    return splitTargetLeaf(node, targetId, newSlotId, parentAxis = null, fallbackAxis = defaultAxis)
}

private fun findShallowestLeafId(root: BspNode): String {
    val queue = ArrayDeque<BspNode>()
    queue.add(root)
    while (queue.isNotEmpty()) {
        when (val cur = queue.removeFirst()) {
            is BspNode.Leaf -> return cur.slotId
            is BspNode.Branch -> {
                queue.add(cur.first)
                queue.add(cur.second)
            }
        }
    }
    return root.collectLeafIds().last()
}

private fun splitTargetLeaf(
    node: BspNode,
    targetSlotId: String,
    newSlotId: String,
    parentAxis: BspSplitAxis?,
    fallbackAxis: BspSplitAxis,
): BspNode = when (node) {
    is BspNode.Leaf -> {
        if (node.slotId == targetSlotId) {
            val axis = when (parentAxis) {
                BspSplitAxis.HORIZONTAL -> BspSplitAxis.VERTICAL
                BspSplitAxis.VERTICAL -> BspSplitAxis.HORIZONTAL
                null -> fallbackAxis
            }
            BspNode.Branch(
                branchId = nextBspBranchId(),
                axis = axis,
                ratio = 0.50f,
                first = node,
                second = BspNode.Leaf(newSlotId),
            )
        } else {
            node
        }
    }
    is BspNode.Branch -> node.copy(
        first = splitTargetLeaf(node.first, targetSlotId, newSlotId, node.axis, fallbackAxis),
        second = splitTargetLeaf(node.second, targetSlotId, newSlotId, node.axis, fallbackAxis),
    )
}

/**
 * 关闭指定窗口：兄弟子树自动晋升替代父节点，实现 4 → 3 → 2 → 1 → null 零空洞回缩。
 */
internal fun bspRemoveLeaf(root: BspNode?, targetSlotId: String): BspNode? = when (root) {
    null -> null
    is BspNode.Leaf -> if (root.slotId == targetSlotId) null else root
    is BspNode.Branch -> {
        val nextFirst = bspRemoveLeaf(root.first, targetSlotId)
        val nextSecond = bspRemoveLeaf(root.second, targetSlotId)
        when {
            nextFirst == null -> nextSecond
            nextSecond == null -> nextFirst
            nextFirst === root.first && nextSecond === root.second -> root
            else -> root.copy(first = nextFirst, second = nextSecond)
        }
    }
}

/** 原地替换叶子应用，完全保留原布局拓扑与分割比例。 */
internal fun bspReplaceLeaf(root: BspNode?, targetSlotId: String, newSlotId: String): BspNode? = when (root) {
    null -> null
    is BspNode.Leaf -> if (root.slotId == targetSlotId) BspNode.Leaf(newSlotId) else root
    is BspNode.Branch -> {
        val f = bspReplaceLeaf(root.first, targetSlotId, newSlotId)
        val s = bspReplaceLeaf(root.second, targetSlotId, newSlotId)
        if (f != null && s != null) root.copy(first = f, second = s) else root
    }
}

/**
 * 横竖屏 / 折叠屏方向切换时，将整棵 BSP 树的切分轴向自动转置（VERTICAL ↔ HORIZONTAL），
 * 例如竖屏「上 1 下 2」自动映射为横屏「左 1 右 2」，保留原有槽位顺序与比例。
 */
internal fun bspTransposeAxes(root: BspNode?): BspNode? = when (root) {
    null -> null
    is BspNode.Leaf -> root
    is BspNode.Branch -> root.copy(
        axis = if (root.axis == BspSplitAxis.VERTICAL) BspSplitAxis.HORIZONTAL else BspSplitAxis.VERTICAL,
        first = bspTransposeAxes(root.first)!!,
        second = bspTransposeAxes(root.second)!!,
    )
}

/** 任意两窗互换位置，不破坏当前比例。 */
internal fun bspSwapLeaves(root: BspNode?, slotA: String, slotB: String): BspNode? {
    if (root == null || slotA == slotB) return root
    if (!root.containsLeaf(slotA) || !root.containsLeaf(slotB)) return root
    fun walk(node: BspNode): BspNode = when (node) {
        is BspNode.Leaf -> when (node.slotId) {
            slotA -> BspNode.Leaf(slotB)
            slotB -> BspNode.Leaf(slotA)
            else -> node
        }
        is BspNode.Branch -> node.copy(first = walk(node.first), second = walk(node.second))
    }
    return walk(root)
}

/** 更新某条分割线对应的比例。 */
internal fun bspUpdateBranchRatio(root: BspNode?, branchId: String, newRatio: Float): BspNode? {
    if (root == null || !newRatio.isFinite()) return root
    val safeRatio = newRatio.coerceIn(0.12f, 0.88f)
    fun walk(node: BspNode): BspNode = when (node) {
        is BspNode.Leaf -> node
        is BspNode.Branch -> {
            if (node.branchId == branchId) {
                node.copy(ratio = safeRatio)
            } else {
                node.copy(first = walk(node.first), second = walk(node.second))
            }
        }
    }
    return walk(root)
}

/**
 * 拖放重排核心（支持两类动作）：
 * - [BspDockEdge.CENTER]：直接与目标窗互换；
 * - [BspDockEdge.TOP]/[BspDockEdge.BOTTOM]/[BspDockEdge.LEFT]/[BspDockEdge.RIGHT]：
 *   从原位置摘除（原兄弟自动合并回缩），并在目标窗的指定边缘切分停靠；同时校验切分后全屏每个窗口仍满足可读底线。
 */
internal fun bspMoveAndDock(
    root: BspNode,
    draggedSlotId: String,
    targetSlotId: String,
    edge: BspDockEdge,
    stageWidthDp: Float,
    stageHeightDp: Float,
    dividerThicknessDp: Float = SPLIT_DIVIDER_THICKNESS_DP,
    minPaneWidthDp: Float = 104f,
    minPaneHeightDp: Float = 116f,
): BspDockResult {
    if (draggedSlotId == targetSlotId) return BspDockResult.NoOp
    if (!root.containsLeaf(draggedSlotId) || !root.containsLeaf(targetSlotId)) return BspDockResult.NoOp
    if (edge == BspDockEdge.CENTER) {
        val swapped = bspSwapLeaves(root, draggedSlotId, targetSlotId) ?: return BspDockResult.NoOp
        return BspDockResult.Applied(swapped)
    }

    val stripped = bspRemoveLeaf(root, draggedSlotId) ?: return BspDockResult.NoOp
    val candidate = insertAtTargetEdge(stripped, targetSlotId, draggedSlotId, edge)
    val layout = computeBspLayout(
        root = candidate,
        stageWidthDp = stageWidthDp,
        stageHeightDp = stageHeightDp,
        dividerThicknessDp = dividerThicknessDp,
    )
    val totalLeaves = root.leafCount().coerceAtLeast(1)
    val adaptiveMinW = if (totalLeaves > 4) 64f else minPaneWidthDp
    val adaptiveMinH = if (totalLeaves > 4) 72f else minPaneHeightDp
    val allReadable = layout.boxes.all { box ->
        box.widthDp >= adaptiveMinW - 1f && box.heightDp >= adaptiveMinH - 1f
    }
    return if (allReadable) {
        BspDockResult.Applied(candidate)
    } else {
        BspDockResult.RejectedTooSmall
    }
}

/**
 * 从侧滑抽屉直接拖拽一个新应用到现有窗口边缘进行定向切分。
 */
internal fun bspInsertAtEdge(
    root: BspNode,
    newSlotId: String,
    targetSlotId: String,
    edge: BspDockEdge,
    stageWidthDp: Float,
    stageHeightDp: Float,
    dividerThicknessDp: Float = SPLIT_DIVIDER_THICKNESS_DP,
    minPaneWidthDp: Float = 104f,
    minPaneHeightDp: Float = 116f,
): BspDockResult {
    if (root.containsLeaf(newSlotId)) {
        return bspMoveAndDock(
            root = root,
            draggedSlotId = newSlotId,
            targetSlotId = targetSlotId,
            edge = edge,
            stageWidthDp = stageWidthDp,
            stageHeightDp = stageHeightDp,
            dividerThicknessDp = dividerThicknessDp,
            minPaneWidthDp = minPaneWidthDp,
            minPaneHeightDp = minPaneHeightDp,
        )
    }
    if (!root.containsLeaf(targetSlotId)) return BspDockResult.NoOp
    if (edge == BspDockEdge.CENTER) {
        val replaced = bspReplaceLeaf(root, targetSlotId, newSlotId) ?: return BspDockResult.NoOp
        return BspDockResult.Applied(replaced)
    }
    val candidate = insertAtTargetEdge(root, targetSlotId, newSlotId, edge)
    val layout = computeBspLayout(
        root = candidate,
        stageWidthDp = stageWidthDp,
        stageHeightDp = stageHeightDp,
        dividerThicknessDp = dividerThicknessDp,
    )
    val totalLeaves = root.leafCount().coerceAtLeast(1)
    val adaptiveMinW = if (totalLeaves > 4) 64f else minPaneWidthDp
    val adaptiveMinH = if (totalLeaves > 4) 72f else minPaneHeightDp
    val allReadable = layout.boxes.all { box ->
        box.widthDp >= adaptiveMinW - 1f && box.heightDp >= adaptiveMinH - 1f
    }
    return if (allReadable) BspDockResult.Applied(candidate) else BspDockResult.RejectedTooSmall
}

private fun insertAtTargetEdge(
    node: BspNode,
    targetSlotId: String,
    incomingSlotId: String,
    edge: BspDockEdge,
): BspNode = when (node) {
    is BspNode.Leaf -> {
        if (node.slotId != targetSlotId) {
            node
        } else {
            val incoming = BspNode.Leaf(incomingSlotId)
            when (edge) {
                BspDockEdge.TOP -> BspNode.Branch(nextBspBranchId(), BspSplitAxis.VERTICAL, 0.48f, incoming, node)
                BspDockEdge.BOTTOM -> BspNode.Branch(nextBspBranchId(), BspSplitAxis.VERTICAL, 0.52f, node, incoming)
                BspDockEdge.LEFT -> BspNode.Branch(nextBspBranchId(), BspSplitAxis.HORIZONTAL, 0.50f, incoming, node)
                BspDockEdge.RIGHT -> BspNode.Branch(nextBspBranchId(), BspSplitAxis.HORIZONTAL, 0.50f, node, incoming)
                BspDockEdge.CENTER -> node
            }
        }
    }
    is BspNode.Branch -> node.copy(
        first = insertAtTargetEdge(node.first, targetSlotId, incomingSlotId, edge),
        second = insertAtTargetEdge(node.second, targetSlotId, incomingSlotId, edge),
    )
}

/**
 * 命中目标窗口内的拖拽落点：中心 50% 为互换，四周 25% 为对应边缘贴靠切分。
 */
internal fun resolveDockEdgeInRect(
    pointX: Float,
    pointY: Float,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
): BspDockEdge {
    if (width <= 1f || height <= 1f) return BspDockEdge.CENTER
    val rx = ((pointX - left) / width).coerceIn(0f, 1f)
    val ry = ((pointY - top) / height).coerceIn(0f, 1f)
    if (rx in 0.25f..0.75f && ry in 0.25f..0.75f) return BspDockEdge.CENTER
    val dLeft = rx
    val dRight = 1f - rx
    val dTop = ry
    val dBottom = 1f - ry
    val minDist = minOf(dLeft, dRight, dTop, dBottom)
    return when (minDist) {
        dTop -> BspDockEdge.TOP
        dBottom -> BspDockEdge.BOTTOM
        dLeft -> BspDockEdge.LEFT
        else -> BspDockEdge.RIGHT
    }
}

/**
 * 递归解算 BSP 树各叶子的精确矩形与每条内部分割线的合法拖拽区间（结合应用最小宽高包络）。
 */
internal fun computeBspLayout(
    root: BspNode,
    stageWidthDp: Float,
    stageHeightDp: Float,
    dividerThicknessDp: Float = SPLIT_DIVIDER_THICKNESS_DP,
    limitsBySlot: Map<String, AppWindowLimitSpec> = emptyMap(),
): BspLayoutResult {
    val safeW = stageWidthDp.coerceAtLeast(120f)
    val safeH = stageHeightDp.coerceAtLeast(140f)
    val gap = dividerThicknessDp.coerceIn(0f, 20f)
    val totalLeaves = root.leafCount().coerceAtLeast(1)
    val minScale = when {
        totalLeaves <= 4 -> 1f
        totalLeaves <= 6 -> 0.72f
        else -> 0.52f
    }

    fun minWidthOf(node: BspNode): Float = when (node) {
        is BspNode.Leaf -> (limitsBySlot[node.slotId]?.minWidthDp ?: 112f) * minScale
        is BspNode.Branch -> when (node.axis) {
            BspSplitAxis.HORIZONTAL -> minWidthOf(node.first) + minWidthOf(node.second) + gap
            BspSplitAxis.VERTICAL -> maxOf(minWidthOf(node.first), minWidthOf(node.second))
        }
    }

    fun minHeightOf(node: BspNode): Float = when (node) {
        is BspNode.Leaf -> (limitsBySlot[node.slotId]?.minHeightDp ?: 124f) * minScale
        is BspNode.Branch -> when (node.axis) {
            BspSplitAxis.VERTICAL -> minHeightOf(node.first) + minHeightOf(node.second) + gap
            BspSplitAxis.HORIZONTAL -> maxOf(minHeightOf(node.first), minHeightOf(node.second))
        }
    }

    val boxes = ArrayList<BspPaneBoxDp>(4)
    val dividers = ArrayList<BspDividerSpec>(3)

    fun layout(node: BspNode, left: Float, top: Float, width: Float, height: Float) {
        when (node) {
            is BspNode.Leaf -> {
                boxes.add(
                    BspPaneBoxDp(
                        slotId = node.slotId,
                        leftDp = left,
                        topDp = top,
                        widthDp = width.coerceAtLeast(24f),
                        heightDp = height.coerceAtLeast(24f),
                    ),
                )
            }
            is BspNode.Branch -> {
                if (node.axis == BspSplitAxis.VERTICAL) {
                    val usableH = (height - gap).coerceAtLeast(48f)
                    val rawMin = (minHeightOf(node.first) / usableH).coerceIn(0.14f, 0.72f)
                    val rawMax = (1f - minHeightOf(node.second) / usableH).coerceIn(0.28f, 0.86f)
                    val (minR, maxR) = normalizeBspRatioBounds(rawMin, rawMax)
                    val effectiveRatio = node.ratio.coerceIn(minR, maxR)
                    val firstH = usableH * effectiveRatio
                    val secondH = (usableH - firstH).coerceAtLeast(24f)

                    val snaps = buildList {
                        val video16By9 = (width * 9f / 16f) / usableH
                        if (video16By9 in (minR + 0.03f)..(maxR - 0.03f)) add(video16By9)
                        if (0.50f in (minR + 0.03f)..(maxR - 0.03f)) add(0.50f)
                    }
                    dividers.add(
                        BspDividerSpec(
                            branchId = node.branchId,
                            isHorizontalLine = true,
                            leftDp = left,
                            topDp = top + firstH,
                            lengthDp = width,
                            parentUsableSpanDp = usableH,
                            currentRatio = effectiveRatio,
                            minRatio = minR,
                            maxRatio = maxR,
                            softSnaps = snaps,
                            parentLeftDp = left,
                            parentTopDp = top,
                            parentWidthDp = width,
                            parentHeightDp = height,
                        ),
                    )
                    layout(node.first, left, top, width, firstH)
                    layout(node.second, left, top + firstH + gap, width, secondH)
                } else {
                    val usableW = (width - gap).coerceAtLeast(48f)
                    val rawMin = (minWidthOf(node.first) / usableW).coerceIn(0.18f, 0.68f)
                    val rawMax = (1f - minWidthOf(node.second) / usableW).coerceIn(0.32f, 0.82f)
                    val (minR, maxR) = normalizeBspRatioBounds(rawMin, rawMax)
                    val effectiveRatio = node.ratio.coerceIn(minR, maxR)
                    val firstW = usableW * effectiveRatio
                    val secondW = (usableW - firstW).coerceAtLeast(24f)

                    val snaps = buildList {
                        if (0.50f in (minR + 0.03f)..(maxR - 0.03f)) add(0.50f)
                        if (0.65f in (minR + 0.03f)..(maxR - 0.03f)) add(0.65f)
                        if (0.35f in (minR + 0.03f)..(maxR - 0.03f)) add(0.35f)
                    }
                    dividers.add(
                        BspDividerSpec(
                            branchId = node.branchId,
                            isHorizontalLine = false,
                            leftDp = left + firstW,
                            topDp = top,
                            lengthDp = height,
                            parentUsableSpanDp = usableW,
                            currentRatio = effectiveRatio,
                            minRatio = minR,
                            maxRatio = maxR,
                            softSnaps = snaps,
                            parentLeftDp = left,
                            parentTopDp = top,
                            parentWidthDp = width,
                            parentHeightDp = height,
                        ),
                    )
                    layout(node.first, left, top, firstW, height)
                    layout(node.second, left + firstW + gap, top, secondW, height)
                }
            }
        }
    }

    layout(root, 0f, 0f, safeW, safeH)
    return BspLayoutResult(boxes = boxes, dividers = dividers)
}

private fun normalizeBspRatioBounds(rawMin: Float, rawMax: Float): Pair<Float, Float> {
    if (rawMin <= rawMax - 0.04f) return rawMin to rawMax
    val mid = ((rawMin + rawMax) * 0.5f).coerceIn(0.25f, 0.75f)
    return (mid - 0.05f).coerceAtLeast(0.14f) to (mid + 0.05f).coerceAtMost(0.86f)
}

/**
 * Win11 Snap 顶部悬停拓扑库：按当前窗口总数 N 与横竖屏方向精选合法、高可读布局。
 */
internal fun win11SnapTemplatesFor(
    paneCount: Int,
    isPortraitHost: Boolean,
): List<Win11SnapTemplate> = when (paneCount) {
    2 -> listOf(
        Win11SnapTemplate(
            id = "snap-2-v-even",
            label = "上下均分",
            paneCount = 2,
            previewZones = listOf(
                NormalizedZoneRect(0f, 0f, 1f, 0.5f),
                NormalizedZoneRect(0f, 0.5f, 1f, 1f),
            ),
            buildTree = { ids ->
                BspNode.Branch(
                    nextBspBranchId(),
                    BspSplitAxis.VERTICAL,
                    0.50f,
                    BspNode.Leaf(ids[0]),
                    BspNode.Leaf(ids[1]),
                )
            },
        ),
        Win11SnapTemplate(
            id = "snap-2-v-cinema",
            label = "上横下竖",
            paneCount = 2,
            previewZones = listOf(
                NormalizedZoneRect(0f, 0f, 1f, 0.38f),
                NormalizedZoneRect(0f, 0.38f, 1f, 1f),
            ),
            buildTree = { ids ->
                BspNode.Branch(
                    nextBspBranchId(),
                    BspSplitAxis.VERTICAL,
                    0.38f,
                    BspNode.Leaf(ids[0]),
                    BspNode.Leaf(ids[1]),
                )
            },
        ),
        Win11SnapTemplate(
            id = "snap-2-h-even",
            label = "左右分屏",
            paneCount = 2,
            previewZones = listOf(
                NormalizedZoneRect(0f, 0f, 0.5f, 1f),
                NormalizedZoneRect(0.5f, 0f, 1f, 1f),
            ),
            buildTree = { ids ->
                BspNode.Branch(
                    nextBspBranchId(),
                    BspSplitAxis.HORIZONTAL,
                    0.50f,
                    BspNode.Leaf(ids[0]),
                    BspNode.Leaf(ids[1]),
                )
            },
        ),
    )

    3 -> buildList {
        add(
            Win11SnapTemplate(
                id = "snap-3-top1-bot2",
                label = "上 1 下 2",
                paneCount = 3,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 1f, 0.38f),
                    NormalizedZoneRect(0f, 0.38f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0.38f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.38f,
                        BspNode.Leaf(ids[0]),
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.50f,
                            BspNode.Leaf(ids[1]),
                            BspNode.Leaf(ids[2]),
                        ),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-3-top2-bot1",
                label = "上 2 下 1",
                paneCount = 3,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 0.5f, 0.62f),
                    NormalizedZoneRect(0.5f, 0f, 1f, 0.62f),
                    NormalizedZoneRect(0f, 0.62f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.62f,
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.50f,
                            BspNode.Leaf(ids[0]),
                            BspNode.Leaf(ids[1]),
                        ),
                        BspNode.Leaf(ids[2]),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-3-rows",
                label = "三横排",
                paneCount = 3,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 1f, 0.33f),
                    NormalizedZoneRect(0f, 0.33f, 1f, 0.66f),
                    NormalizedZoneRect(0f, 0.66f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.33f,
                        BspNode.Leaf(ids[0]),
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.50f,
                            BspNode.Leaf(ids[1]),
                            BspNode.Leaf(ids[2]),
                        ),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-3-left1-right2",
                label = "左 1 右 2",
                paneCount = 3,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0f, 1f, 0.5f),
                    NormalizedZoneRect(0.5f, 0.5f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.HORIZONTAL,
                        if (isPortraitHost) 0.48f else 0.55f,
                        BspNode.Leaf(ids[0]),
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.50f,
                            BspNode.Leaf(ids[1]),
                            BspNode.Leaf(ids[2]),
                        ),
                    )
                },
            ),
        )
    }

    4 -> buildList {
        add(
            Win11SnapTemplate(
                id = "snap-4-grid-2x2",
                label = "田字 2×2",
                paneCount = 4,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 0.5f, 0.5f),
                    NormalizedZoneRect(0.5f, 0f, 1f, 0.5f),
                    NormalizedZoneRect(0f, 0.5f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0.5f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.50f,
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.50f,
                            BspNode.Leaf(ids[0]),
                            BspNode.Leaf(ids[1]),
                        ),
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.50f,
                            BspNode.Leaf(ids[2]),
                            BspNode.Leaf(ids[3]),
                        ),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-4-2h-2v",
                label = "两横两竖",
                paneCount = 4,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 1f, 0.24f),
                    NormalizedZoneRect(0f, 0.24f, 1f, 0.48f),
                    NormalizedZoneRect(0f, 0.48f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0.48f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.48f,
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.50f,
                            BspNode.Leaf(ids[0]),
                            BspNode.Leaf(ids[1]),
                        ),
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.50f,
                            BspNode.Leaf(ids[2]),
                            BspNode.Leaf(ids[3]),
                        ),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-4-2v-2h",
                label = "上竖下横",
                paneCount = 4,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 0.5f, 0.52f),
                    NormalizedZoneRect(0.5f, 0f, 1f, 0.52f),
                    NormalizedZoneRect(0f, 0.52f, 1f, 0.76f),
                    NormalizedZoneRect(0f, 0.76f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.52f,
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.50f,
                            BspNode.Leaf(ids[0]),
                            BspNode.Leaf(ids[1]),
                        ),
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.50f,
                            BspNode.Leaf(ids[2]),
                            BspNode.Leaf(ids[3]),
                        ),
                    )
                },
            ),
        )
        if (!isPortraitHost) {
            add(
                Win11SnapTemplate(
                    id = "snap-4-left1-right3",
                    label = "左 1 右 3",
                    paneCount = 4,
                    previewZones = listOf(
                        NormalizedZoneRect(0f, 0f, 0.45f, 1f),
                        NormalizedZoneRect(0.45f, 0f, 1f, 0.33f),
                        NormalizedZoneRect(0.45f, 0.33f, 1f, 0.66f),
                        NormalizedZoneRect(0.45f, 0.66f, 1f, 1f),
                    ),
                    buildTree = { ids ->
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.45f,
                            BspNode.Leaf(ids[0]),
                            BspNode.Branch(
                                nextBspBranchId(),
                                BspSplitAxis.VERTICAL,
                                0.33f,
                                BspNode.Leaf(ids[1]),
                                BspNode.Branch(
                                    nextBspBranchId(),
                                    BspSplitAxis.VERTICAL,
                                    0.50f,
                                    BspNode.Leaf(ids[2]),
                                    BspNode.Leaf(ids[3]),
                                ),
                            ),
                        )
                    },
                ),
            )
        }
    }

    5 -> buildList {
        add(
            Win11SnapTemplate(
                id = "snap-5-top1-grid2x2",
                label = "上 1 下 4",
                paneCount = 5,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 1f, 0.34f),
                    NormalizedZoneRect(0f, 0.34f, 0.5f, 0.67f),
                    NormalizedZoneRect(0.5f, 0.34f, 1f, 0.67f),
                    NormalizedZoneRect(0f, 0.67f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0.67f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.34f,
                        BspNode.Leaf(ids[0]),
                        buildBsp2x2(ids[1], ids[2], ids[3], ids[4]),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-5-top2-mid1-bot2",
                label = "2 · 1 · 2",
                paneCount = 5,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 0.5f, 0.34f),
                    NormalizedZoneRect(0.5f, 0f, 1f, 0.34f),
                    NormalizedZoneRect(0f, 0.34f, 1f, 0.66f),
                    NormalizedZoneRect(0f, 0.66f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0.66f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.34f,
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.50f,
                            BspNode.Leaf(ids[0]),
                            BspNode.Leaf(ids[1]),
                        ),
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.48f,
                            BspNode.Leaf(ids[2]),
                            BspNode.Branch(
                                nextBspBranchId(),
                                BspSplitAxis.HORIZONTAL,
                                0.50f,
                                BspNode.Leaf(ids[3]),
                                BspNode.Leaf(ids[4]),
                            ),
                        ),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-5-grid2x2-bot1",
                label = "上 4 下 1",
                paneCount = 5,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 0.5f, 0.33f),
                    NormalizedZoneRect(0.5f, 0f, 1f, 0.33f),
                    NormalizedZoneRect(0f, 0.33f, 0.5f, 0.66f),
                    NormalizedZoneRect(0.5f, 0.33f, 1f, 0.66f),
                    NormalizedZoneRect(0f, 0.66f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.66f,
                        buildBsp2x2(ids[0], ids[1], ids[2], ids[3]),
                        BspNode.Leaf(ids[4]),
                    )
                },
            ),
        )
        if (!isPortraitHost) {
            add(
                Win11SnapTemplate(
                    id = "snap-5-left1-right2x2",
                    label = "左 1 右 4",
                    paneCount = 5,
                    previewZones = listOf(
                        NormalizedZoneRect(0f, 0f, 0.38f, 1f),
                        NormalizedZoneRect(0.38f, 0f, 0.69f, 0.5f),
                        NormalizedZoneRect(0.69f, 0f, 1f, 0.5f),
                        NormalizedZoneRect(0.38f, 0.5f, 0.69f, 1f),
                        NormalizedZoneRect(0.69f, 0.5f, 1f, 1f),
                    ),
                    buildTree = { ids ->
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.38f,
                            BspNode.Leaf(ids[0]),
                            buildBsp2x2(ids[1], ids[2], ids[3], ids[4]),
                        )
                    },
                ),
            )
        }
    }

    6 -> buildList {
        if (isPortraitHost) {
            add(
                Win11SnapTemplate(
                    id = "snap-6-grid-3x2",
                    label = "3×2 网格",
                    paneCount = 6,
                    previewZones = listOf(
                        NormalizedZoneRect(0f, 0f, 0.5f, 0.33f),
                        NormalizedZoneRect(0.5f, 0f, 1f, 0.33f),
                        NormalizedZoneRect(0f, 0.33f, 0.5f, 0.66f),
                        NormalizedZoneRect(0.5f, 0.33f, 1f, 0.66f),
                        NormalizedZoneRect(0f, 0.66f, 0.5f, 1f),
                        NormalizedZoneRect(0.5f, 0.66f, 1f, 1f),
                    ),
                    buildTree = { ids -> buildBspRowsOfTwo(ids.subList(0, 6)) },
                ),
            )
        } else {
            add(
                Win11SnapTemplate(
                    id = "snap-6-grid-2x3",
                    label = "2×3 网格",
                    paneCount = 6,
                    previewZones = listOf(
                        NormalizedZoneRect(0f, 0f, 0.33f, 0.5f),
                        NormalizedZoneRect(0.33f, 0f, 0.66f, 0.5f),
                        NormalizedZoneRect(0.66f, 0f, 1f, 0.5f),
                        NormalizedZoneRect(0f, 0.5f, 0.33f, 1f),
                        NormalizedZoneRect(0.33f, 0.5f, 0.66f, 1f),
                        NormalizedZoneRect(0.66f, 0.5f, 1f, 1f),
                    ),
                    buildTree = { ids ->
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.50f,
                            buildBspTripleRow(ids[0], ids[1], ids[2]),
                            buildBspTripleRow(ids[3], ids[4], ids[5]),
                        )
                    },
                ),
            )
        }
        add(
            Win11SnapTemplate(
                id = "snap-6-top2h-bot2x2",
                label = "双横下四",
                paneCount = 6,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 1f, 0.21f),
                    NormalizedZoneRect(0f, 0.21f, 1f, 0.42f),
                    NormalizedZoneRect(0f, 0.42f, 0.5f, 0.71f),
                    NormalizedZoneRect(0.5f, 0.42f, 1f, 0.71f),
                    NormalizedZoneRect(0f, 0.71f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0.71f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.42f,
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.50f,
                            BspNode.Leaf(ids[0]),
                            BspNode.Leaf(ids[1]),
                        ),
                        buildBsp2x2(ids[2], ids[3], ids[4], ids[5]),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-6-top1-bot2-3",
                label = "1 · 2 · 3",
                paneCount = 6,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 1f, 0.30f),
                    NormalizedZoneRect(0f, 0.30f, 0.5f, 0.65f),
                    NormalizedZoneRect(0.5f, 0.30f, 1f, 0.65f),
                    NormalizedZoneRect(0f, 0.65f, 0.33f, 1f),
                    NormalizedZoneRect(0.33f, 0.65f, 0.66f, 1f),
                    NormalizedZoneRect(0.66f, 0.65f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.30f,
                        BspNode.Leaf(ids[0]),
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.50f,
                            BspNode.Branch(
                                nextBspBranchId(),
                                BspSplitAxis.HORIZONTAL,
                                0.50f,
                                BspNode.Leaf(ids[1]),
                                BspNode.Leaf(ids[2]),
                            ),
                            buildBspTripleRow(ids[3], ids[4], ids[5]),
                        ),
                    )
                },
            ),
        )
    }

    7 -> buildList {
        add(
            Win11SnapTemplate(
                id = "snap-7-top1-grid3x2",
                label = "上 1 下 6",
                paneCount = 7,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 1f, 0.25f),
                    NormalizedZoneRect(0f, 0.25f, 0.5f, 0.50f),
                    NormalizedZoneRect(0.5f, 0.25f, 1f, 0.50f),
                    NormalizedZoneRect(0f, 0.50f, 0.5f, 0.75f),
                    NormalizedZoneRect(0.5f, 0.50f, 1f, 0.75f),
                    NormalizedZoneRect(0f, 0.75f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0.75f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.25f,
                        BspNode.Leaf(ids[0]),
                        buildBspRowsOfTwo(ids.subList(1, 7)),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-7-top3-bot4",
                label = "上 3 下 4",
                paneCount = 7,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 1f, 0.22f),
                    NormalizedZoneRect(0f, 0.22f, 0.5f, 0.48f),
                    NormalizedZoneRect(0.5f, 0.22f, 1f, 0.48f),
                    NormalizedZoneRect(0f, 0.48f, 0.5f, 0.74f),
                    NormalizedZoneRect(0.5f, 0.48f, 1f, 0.74f),
                    NormalizedZoneRect(0f, 0.74f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0.74f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.48f,
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.46f,
                            BspNode.Leaf(ids[0]),
                            BspNode.Branch(
                                nextBspBranchId(),
                                BspSplitAxis.HORIZONTAL,
                                0.50f,
                                BspNode.Leaf(ids[1]),
                                BspNode.Leaf(ids[2]),
                            ),
                        ),
                        buildBsp2x2(ids[3], ids[4], ids[5], ids[6]),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-7-grid3x2-bot1",
                label = "上 6 下 1",
                paneCount = 7,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 0.5f, 0.25f),
                    NormalizedZoneRect(0.5f, 0f, 1f, 0.25f),
                    NormalizedZoneRect(0f, 0.25f, 0.5f, 0.50f),
                    NormalizedZoneRect(0.5f, 0.25f, 1f, 0.50f),
                    NormalizedZoneRect(0f, 0.50f, 0.5f, 0.75f),
                    NormalizedZoneRect(0.5f, 0.50f, 1f, 0.75f),
                    NormalizedZoneRect(0f, 0.75f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.75f,
                        buildBspRowsOfTwo(ids.subList(0, 6)),
                        BspNode.Leaf(ids[6]),
                    )
                },
            ),
        )
    }

    8 -> buildList {
        if (isPortraitHost) {
            add(
                Win11SnapTemplate(
                    id = "snap-8-grid-4x2",
                    label = "4×2 网格",
                    paneCount = 8,
                    previewZones = listOf(
                        NormalizedZoneRect(0f, 0f, 0.5f, 0.25f),
                        NormalizedZoneRect(0.5f, 0f, 1f, 0.25f),
                        NormalizedZoneRect(0f, 0.25f, 0.5f, 0.50f),
                        NormalizedZoneRect(0.5f, 0.25f, 1f, 0.50f),
                        NormalizedZoneRect(0f, 0.50f, 0.5f, 0.75f),
                        NormalizedZoneRect(0.5f, 0.50f, 1f, 0.75f),
                        NormalizedZoneRect(0f, 0.75f, 0.5f, 1f),
                        NormalizedZoneRect(0.5f, 0.75f, 1f, 1f),
                    ),
                    buildTree = { ids ->
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.50f,
                            buildBsp2x2(ids[0], ids[1], ids[2], ids[3]),
                            buildBsp2x2(ids[4], ids[5], ids[6], ids[7]),
                        )
                    },
                ),
            )
        } else {
            add(
                Win11SnapTemplate(
                    id = "snap-8-grid-2x4",
                    label = "2×4 网格",
                    paneCount = 8,
                    previewZones = listOf(
                        NormalizedZoneRect(0f, 0f, 0.25f, 0.5f),
                        NormalizedZoneRect(0.25f, 0f, 0.50f, 0.5f),
                        NormalizedZoneRect(0.50f, 0f, 0.75f, 0.5f),
                        NormalizedZoneRect(0.75f, 0f, 1f, 0.5f),
                        NormalizedZoneRect(0f, 0.5f, 0.25f, 1f),
                        NormalizedZoneRect(0.25f, 0.5f, 0.50f, 1f),
                        NormalizedZoneRect(0.50f, 0.5f, 0.75f, 1f),
                        NormalizedZoneRect(0.75f, 0.5f, 1f, 1f),
                    ),
                    buildTree = { ids ->
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.HORIZONTAL,
                            0.50f,
                            buildBsp2x2(ids[0], ids[1], ids[4], ids[5]),
                            buildBsp2x2(ids[2], ids[3], ids[6], ids[7]),
                        )
                    },
                ),
            )
        }
        add(
            Win11SnapTemplate(
                id = "snap-8-top2h-grid3x2",
                label = "双横下六",
                paneCount = 8,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 1f, 0.17f),
                    NormalizedZoneRect(0f, 0.17f, 1f, 0.34f),
                    NormalizedZoneRect(0f, 0.34f, 0.5f, 0.56f),
                    NormalizedZoneRect(0.5f, 0.34f, 1f, 0.56f),
                    NormalizedZoneRect(0f, 0.56f, 0.5f, 0.78f),
                    NormalizedZoneRect(0.5f, 0.56f, 1f, 0.78f),
                    NormalizedZoneRect(0f, 0.78f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0.78f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.VERTICAL,
                        0.34f,
                        BspNode.Branch(
                            nextBspBranchId(),
                            BspSplitAxis.VERTICAL,
                            0.50f,
                            BspNode.Leaf(ids[0]),
                            BspNode.Leaf(ids[1]),
                        ),
                        buildBspRowsOfTwo(ids.subList(2, 8)),
                    )
                },
            ),
        )
        add(
            Win11SnapTemplate(
                id = "snap-8-left4-right4",
                label = "左 4 右 4",
                paneCount = 8,
                previewZones = listOf(
                    NormalizedZoneRect(0f, 0f, 0.5f, 0.25f),
                    NormalizedZoneRect(0f, 0.25f, 0.5f, 0.50f),
                    NormalizedZoneRect(0f, 0.50f, 0.5f, 0.75f),
                    NormalizedZoneRect(0f, 0.75f, 0.5f, 1f),
                    NormalizedZoneRect(0.5f, 0f, 1f, 0.25f),
                    NormalizedZoneRect(0.5f, 0.25f, 1f, 0.50f),
                    NormalizedZoneRect(0.5f, 0.50f, 1f, 0.75f),
                    NormalizedZoneRect(0.5f, 0.75f, 1f, 1f),
                ),
                buildTree = { ids ->
                    BspNode.Branch(
                        nextBspBranchId(),
                        BspSplitAxis.HORIZONTAL,
                        0.50f,
                        buildBspVerticalFour(ids[0], ids[1], ids[2], ids[3]),
                        buildBspVerticalFour(ids[4], ids[5], ids[6], ids[7]),
                    )
                },
            ),
        )
    }

    else -> emptyList()
}

private fun buildBsp2x2(a: String, b: String, c: String, d: String): BspNode =
    BspNode.Branch(
        nextBspBranchId(),
        BspSplitAxis.VERTICAL,
        0.50f,
        BspNode.Branch(nextBspBranchId(), BspSplitAxis.HORIZONTAL, 0.50f, BspNode.Leaf(a), BspNode.Leaf(b)),
        BspNode.Branch(nextBspBranchId(), BspSplitAxis.HORIZONTAL, 0.50f, BspNode.Leaf(c), BspNode.Leaf(d)),
    )

private fun buildBspTripleRow(a: String, b: String, c: String): BspNode =
    BspNode.Branch(
        nextBspBranchId(),
        BspSplitAxis.HORIZONTAL,
        0.333f,
        BspNode.Leaf(a),
        BspNode.Branch(nextBspBranchId(), BspSplitAxis.HORIZONTAL, 0.50f, BspNode.Leaf(b), BspNode.Leaf(c)),
    )

private fun buildBspRowsOfTwo(ids6: List<String>): BspNode =
    BspNode.Branch(
        nextBspBranchId(),
        BspSplitAxis.VERTICAL,
        0.333f,
        BspNode.Branch(nextBspBranchId(), BspSplitAxis.HORIZONTAL, 0.50f, BspNode.Leaf(ids6[0]), BspNode.Leaf(ids6[1])),
        BspNode.Branch(
            nextBspBranchId(),
            BspSplitAxis.VERTICAL,
            0.50f,
            BspNode.Branch(nextBspBranchId(), BspSplitAxis.HORIZONTAL, 0.50f, BspNode.Leaf(ids6[2]), BspNode.Leaf(ids6[3])),
            BspNode.Branch(nextBspBranchId(), BspSplitAxis.HORIZONTAL, 0.50f, BspNode.Leaf(ids6[4]), BspNode.Leaf(ids6[5])),
        ),
    )

private fun buildBspVerticalFour(a: String, b: String, c: String, d: String): BspNode =
    BspNode.Branch(
        nextBspBranchId(),
        BspSplitAxis.VERTICAL,
        0.50f,
        BspNode.Branch(nextBspBranchId(), BspSplitAxis.VERTICAL, 0.50f, BspNode.Leaf(a), BspNode.Leaf(b)),
        BspNode.Branch(nextBspBranchId(), BspSplitAxis.VERTICAL, 0.50f, BspNode.Leaf(c), BspNode.Leaf(d)),
    )

/**
 * 套用 Win11 Snap 模板：将用户拖动的 [draggedSlotId] 精准放入 [targetZoneIndex]，
 * 其余活跃窗口按原序顺次填入剩余区块。
 */
internal fun applyWin11SnapTemplate(
    template: Win11SnapTemplate,
    currentOrderedSlotIds: List<String>,
    draggedSlotId: String,
    targetZoneIndex: Int,
): BspNode? {
    if (currentOrderedSlotIds.size != template.paneCount) return null
    if (draggedSlotId !in currentOrderedSlotIds) return null
    val clampedIdx = targetZoneIndex.coerceIn(0, template.paneCount - 1)
    val others = currentOrderedSlotIds.filter { it != draggedSlotId }
    val arranged = ArrayList<String>(template.paneCount)
    var otherCursor = 0
    for (i in 0 until template.paneCount) {
        if (i == clampedIdx) {
            arranged.add(draggedSlotId)
        } else {
            arranged.add(others[otherCursor++])
        }
    }
    return template.buildTree(arranged)
}

/**
 * 模式二专属 BSP 组合预设：完整保存任意 2~8+ 窗嵌套布局与各分割线精确比例。
 */
@Immutable
internal data class Mode2ComboPreset(
    val id: String,
    val name: String,
    val appKeys: List<String>,
    val serializedTree: String,
) {
    fun serialize(): String {
        val safeId = id.replace("|", "_").replace("\n", "").replace("\r", "").trim()
        val safeName = name.replace("|", " ").replace("\n", " ").replace("\r", " ").trim().ifEmpty { "多窗组合" }
        val safeTree = serializedTree.replace("|", "").replace("\n", "").replace("\r", "").trim()
        return listOf(safeId, safeName, safeTree).joinToString("|")
    }

    companion object {
        fun fromBsp(
            id: String,
            name: String,
            root: BspNode,
            appKeyForSlot: (String) -> String?,
        ): Mode2ComboPreset? {
            val keys = ArrayList<String>()
            val encoded = serializeBspTreeWithAppKeys(root, appKeyForSlot, keys) ?: return null
            if (keys.size < 2) return null
            return Mode2ComboPreset(
                id = id,
                name = name.trim().ifEmpty { "${keys.size} 窗组合" },
                appKeys = keys,
                serializedTree = encoded,
            )
        }

        fun deserialize(raw: String): Mode2ComboPreset? {
            val parts = raw.split("|")
            if (parts.size < 3) return null
            val id = parts[0].trim().ifEmpty { return null }
            val name = parts[1].trim().ifEmpty { return null }
            val treeExpr = parts[2].trim().ifEmpty { return null }
            val parsed = deserializeBspTreeOfAppKeys(treeExpr) ?: return null
            val keys = parsed.collectLeafIds().filter { it.isNotBlank() }
            if (keys.size < 2) return null
            return Mode2ComboPreset(
                id = id,
                name = name,
                appKeys = keys,
                serializedTree = treeExpr,
            )
        }
    }
}

private fun serializeBspTreeWithAppKeys(
    node: BspNode,
    appKeyForSlot: (String) -> String?,
    outKeys: MutableList<String>,
): String? = when (node) {
    is BspNode.Leaf -> {
        val key = appKeyForSlot(node.slotId)?.trim().orEmpty()
        if (key.isEmpty() || key.any { it == '(' || it == ')' || it == ',' || it == '|' }) {
            null
        } else {
            outKeys.add(key)
            "L($key)"
        }
    }
    is BspNode.Branch -> {
        val a = serializeBspTreeWithAppKeys(node.first, appKeyForSlot, outKeys) ?: return null
        val b = serializeBspTreeWithAppKeys(node.second, appKeyForSlot, outKeys) ?: return null
        val axisChar = if (node.axis == BspSplitAxis.VERTICAL) "V" else "H"
        val r = "%.4f".format(Locale.ROOT, node.ratio.coerceIn(0.12f, 0.88f))
        "B($axisChar,$r,$a,$b)"
    }
}

/**
 * 解析由 [serializeBspTreeWithAppKeys] 生成的表达式，返回叶子节点直接承载 `appKey` 的 BSP 树。
 */
internal fun deserializeBspTreeOfAppKeys(expr: String): BspNode? {
    val s = expr.trim()
    if (s.isEmpty()) return null
    var pos = 0

    fun parseNode(): BspNode? {
        if (pos >= s.length) return null
        return when (s[pos]) {
            'L' -> {
                if (pos + 1 >= s.length || s[pos + 1] != '(') return null
                pos += 2
                val start = pos
                while (pos < s.length && s[pos] != ')') pos++
                if (pos >= s.length) return null
                val key = s.substring(start, pos).trim()
                pos++ // skip ')'
                if (key.isEmpty()) null else BspNode.Leaf(key)
            }
            'B' -> {
                if (pos + 1 >= s.length || s[pos + 1] != '(') return null
                pos += 2
                if (pos >= s.length) return null
                val axis = when (s[pos]) {
                    'V' -> BspSplitAxis.VERTICAL
                    'H' -> BspSplitAxis.HORIZONTAL
                    else -> return null
                }
                pos++
                if (pos >= s.length || s[pos] != ',') return null
                pos++
                val ratioStart = pos
                while (pos < s.length && s[pos] != ',') pos++
                if (pos >= s.length) return null
                val ratio = s.substring(ratioStart, pos).toFloatOrNull()?.takeIf { it.isFinite() }
                    ?.coerceIn(0.12f, 0.88f) ?: return null
                pos++ // skip ','
                val first = parseNode() ?: return null
                if (pos >= s.length || s[pos] != ',') return null
                pos++
                val second = parseNode() ?: return null
                if (pos >= s.length || s[pos] != ')') return null
                pos++ // skip ')'
                BspNode.Branch(
                    branchId = nextBspBranchId(),
                    axis = axis,
                    ratio = ratio,
                    first = first,
                    second = second,
                )
            }
            else -> null
        }
    }

    val parsed = parseNode() ?: return null
    return if (pos == s.length) parsed else null
}

/** 将模式一已保存的 [WorkspaceComboPreset] 转换为模式二可直接加载的 BSP 树（叶子为 appKey）。 */
internal fun workspaceComboPresetToBspAppKeyTree(preset: WorkspaceComboPreset): BspNode? {
    val keys = preset.appKeys.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (keys.size < 2) return null
    val r = preset.ratios
    return when (preset.mode) {
        MultiStageMode.SPLIT_VERTICAL_2 -> BspNode.Branch(
            nextBspBranchId(),
            BspSplitAxis.VERTICAL,
            r.topSectionRatio,
            BspNode.Leaf(keys[0]),
            BspNode.Leaf(keys[1]),
        )
        MultiStageMode.SPLIT_1H_2V -> if (keys.size >= 3) {
            BspNode.Branch(
                nextBspBranchId(),
                BspSplitAxis.VERTICAL,
                r.topSectionRatio,
                BspNode.Leaf(keys[0]),
                BspNode.Branch(
                    nextBspBranchId(),
                    BspSplitAxis.HORIZONTAL,
                    r.bottomLeftRatio,
                    BspNode.Leaf(keys[1]),
                    BspNode.Leaf(keys[2]),
                ),
            )
        } else {
            BspNode.Branch(nextBspBranchId(), BspSplitAxis.VERTICAL, 0.45f, BspNode.Leaf(keys[0]), BspNode.Leaf(keys[1]))
        }
        MultiStageMode.SPLIT_2H_2V -> if (keys.size >= 4) {
            BspNode.Branch(
                nextBspBranchId(),
                BspSplitAxis.VERTICAL,
                r.topSectionRatio,
                BspNode.Branch(
                    nextBspBranchId(),
                    BspSplitAxis.VERTICAL,
                    r.topInnerRatio,
                    BspNode.Leaf(keys[0]),
                    BspNode.Leaf(keys[1]),
                ),
                BspNode.Branch(
                    nextBspBranchId(),
                    BspSplitAxis.HORIZONTAL,
                    r.bottomLeftRatio,
                    BspNode.Leaf(keys[2]),
                    BspNode.Leaf(keys[3]),
                ),
            )
        } else {
            var root: BspNode? = null
            for (k in keys) {
                val res = bspProgressiveInsert(root, k, false, { false }, isPortraitHost = true, maxPanes = 0)
                if (res is BspInsertResult.Applied) root = res.root
            }
            root
        }
        MultiStageMode.SINGLE -> null
    }
}
