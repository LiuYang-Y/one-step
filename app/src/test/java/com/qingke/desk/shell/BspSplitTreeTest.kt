package com.qingke.desk.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BspSplitTreeTest {

    @Test
    fun progressiveInsert_portrait_growsFrom0To4AndRespectsMediaTop() {
        val landscapeSlots = setOf("douyin")
        val isLand: (String) -> Boolean = { it in landscapeSlots }

        // 0 -> 1 (图 2: 单窗微信)
        val r1 = bspProgressiveInsert(null, "wechat", false, isLand, isPortraitHost = true)
        assertTrue(r1 is BspInsertResult.Applied)
        val t1 = (r1 as BspInsertResult.Applied).root
        assertEquals(listOf("wechat"), t1.collectLeafIds())

        // 1 -> 2 (图 3: 上抖音下微信)
        val r2 = bspProgressiveInsert(t1, "douyin", true, isLand, isPortraitHost = true)
        val t2 = (r2 as BspInsertResult.Applied).root as BspNode.Branch
        assertEquals(BspSplitAxis.VERTICAL, t2.axis)
        assertEquals(listOf("douyin", "wechat"), t2.collectLeafIds())
        assertTrue("video top ratio should be compact ~0.42", t2.ratio in 0.35f..0.46f)

        // 2 -> 3 (图 4: 上抖音 + 下左微信 + 下右 QQ)
        val r3 = bspProgressiveInsert(t2, "qq", false, isLand, isPortraitHost = true)
        val t3 = (r3 as BspInsertResult.Applied).root as BspNode.Branch
        assertEquals(BspSplitAxis.VERTICAL, t3.axis)
        assertEquals("douyin", (t3.first as BspNode.Leaf).slotId)
        val bot = t3.second as BspNode.Branch
        assertEquals(BspSplitAxis.HORIZONTAL, bot.axis)
        assertEquals(listOf("wechat", "qq"), bot.collectLeafIds())

        // 3 -> 4 (上窗抖音偏横屏 -> 两横两竖)
        val r4 = bspProgressiveInsert(t3, "bili", true, isLand, isPortraitHost = true)
        val t4 = (r4 as BspInsertResult.Applied).root as BspNode.Branch
        assertEquals(4, t4.leafCount())
        val topBranch = t4.first as BspNode.Branch
        assertEquals(BspSplitAxis.VERTICAL, topBranch.axis)
        assertEquals(listOf("douyin", "bili"), topBranch.collectLeafIds())

        // 4 -> 5 达到上限返回 Full
        val r5 = bspProgressiveInsert(t4, "xhs", false, isLand, isPortraitHost = true, maxPanes = 4)
        assertTrue(r5 is BspInsertResult.Full)

        // maxPanes = 0（不限制）可继续生长至 8 窗无重叠
        var unlimitedTree: BspNode = t4
        for (i in 5..8) {
            val res = bspProgressiveInsert(unlimitedTree, "extra-$i", false, isLand, isPortraitHost = true, maxPanes = 0)
            assertTrue("unlimited insert $i should succeed", res is BspInsertResult.Applied)
            unlimitedTree = (res as BspInsertResult.Applied).root
        }
        assertEquals(8, unlimitedTree.leafCount())
        val layout8 = computeBspLayout(unlimitedTree, 400f, 860f, dividerThicknessDp = 3.5f)
        assertEquals(8, layout8.boxes.size)
        assertNoOverlaps(layout8.boxes)
    }

    @Test
    fun progressiveInsert_fourPortraitApps_buildsGrid2x2() {
        val noLand: (String) -> Boolean = { false }
        val t1 = (bspProgressiveInsert(null, "a", false, noLand, true) as BspInsertResult.Applied).root
        val t2 = (bspProgressiveInsert(t1, "b", false, noLand, true) as BspInsertResult.Applied).root
        val t3 = (bspProgressiveInsert(t2, "c", false, noLand, true) as BspInsertResult.Applied).root
        val t4 = (bspProgressiveInsert(t3, "d", false, noLand, true) as BspInsertResult.Applied).root as BspNode.Branch

        val topBranch = t4.first as BspNode.Branch
        val botBranch = t4.second as BspNode.Branch
        assertEquals(BspSplitAxis.HORIZONTAL, topBranch.axis)
        assertEquals(BspSplitAxis.HORIZONTAL, botBranch.axis)
        assertEquals(4, t4.leafCount())
    }

    @Test
    fun removeLeaf_autoCollapsesFrom3To2To1ToNull() {
        val isLand: (String) -> Boolean = { it == "douyin" }
        val t1 = (bspProgressiveInsert(null, "wechat", false, isLand, true) as BspInsertResult.Applied).root
        val t2 = (bspProgressiveInsert(t1, "douyin", true, isLand, true) as BspInsertResult.Applied).root
        val t3 = (bspProgressiveInsert(t2, "qq", false, isLand, true) as BspInsertResult.Applied).root

        // 关掉 QQ -> 微信自动撑满下半屏（回图 3）
        val afterCloseQq = bspRemoveLeaf(t3, "qq") as? BspNode.Branch
        assertNotNull(afterCloseQq)
        assertEquals(listOf("douyin", "wechat"), afterCloseQq.collectLeafIds())
        assertTrue(afterCloseQq!!.second is BspNode.Leaf)

        // 关掉抖音 -> 微信全屏单窗（回图 2）
        val afterCloseDouyin = bspRemoveLeaf(afterCloseQq, "douyin") as? BspNode.Leaf
        assertNotNull(afterCloseDouyin)
        assertEquals("wechat", afterCloseDouyin!!.slotId)

        // 关掉微信 -> null（回桌面）
        assertNull(bspRemoveLeaf(afterCloseDouyin, "wechat"))
    }

    @Test
    fun moveAndDock_centerSwaps_andEdgeRestructuresWithoutOverlap() {
        val templates3 = win11SnapTemplatesFor(3, isPortraitHost = true)
        val tree3 = templates3.first().buildTree(listOf("douyin", "wechat", "qq"))

        // 中心互换
        val swapRes = bspMoveAndDock(tree3, "douyin", "wechat", BspDockEdge.CENTER, 400f, 840f)
        assertTrue(swapRes is BspDockResult.Applied)
        assertEquals(listOf("wechat", "douyin", "qq"), (swapRes as BspDockResult.Applied).root.collectLeafIds())

        // 拖抖音停靠到 QQ 左侧
        val dockRes = bspMoveAndDock(tree3, "douyin", "qq", BspDockEdge.LEFT, 400f, 840f)
        assertTrue(dockRes is BspDockResult.Applied)
        val layout = computeBspLayout((dockRes as BspDockResult.Applied).root, 400f, 840f)
        assertEquals(3, layout.boxes.size)
        assertEquals(2, layout.dividers.size)
        assertNoOverlaps(layout.boxes)
    }

    @Test
    fun moveAndDock_rejectsWhenResultPaneTooNarrow() {
        val templates3 = win11SnapTemplatesFor(3, isPortraitHost = true)
        val tree3 = templates3.first().buildTree(listOf("a", "b", "c"))
        // 极窄 260dp 屏幕下把 a 强行横向塞到已经 125dp 的 c 旁边会小于 104dp 底线
        val res = bspMoveAndDock(tree3, "a", "c", BspDockEdge.RIGHT, 260f, 800f, minPaneWidthDp = 104f)
        assertTrue(res is BspDockResult.RejectedTooSmall)
    }

    @Test
    fun win11SnapTemplates_placeDraggedIntoExactZoneAndPreserveOthers() {
        val templates = win11SnapTemplatesFor(3, isPortraitHost = true)
        val top2Bot1 = templates.first { it.id == "snap-3-top2-bot1" }
        val built = applyWin11SnapTemplate(
            template = top2Bot1,
            currentOrderedSlotIds = listOf("douyin", "wechat", "qq"),
            draggedSlotId = "douyin",
            targetZoneIndex = 2,
        )
        assertNotNull(built)
        assertEquals(listOf("wechat", "qq", "douyin"), built.collectLeafIds())

        val layout = computeBspLayout(built!!, 400f, 860f)
        assertEquals(3, layout.boxes.size)
        assertNoOverlaps(layout.boxes)
    }

    @Test
    fun resolveDockEdgeInRect_identifiesCenterAndAllFourEdges() {
        assertEquals(BspDockEdge.CENTER, resolveDockEdgeInRect(50f, 50f, 0f, 0f, 100f, 100f))
        assertEquals(BspDockEdge.TOP, resolveDockEdgeInRect(50f, 10f, 0f, 0f, 100f, 100f))
        assertEquals(BspDockEdge.BOTTOM, resolveDockEdgeInRect(50f, 92f, 0f, 0f, 100f, 100f))
        assertEquals(BspDockEdge.LEFT, resolveDockEdgeInRect(8f, 50f, 0f, 0f, 100f, 100f))
        assertEquals(BspDockEdge.RIGHT, resolveDockEdgeInRect(94f, 50f, 0f, 0f, 100f, 100f))
    }

    @Test
    fun win11SnapTemplates_support5To8PanesInPortraitAndLandscapeWithoutOverlap() {
        for (paneCount in 5..8) {
            val ids = (1..paneCount).map { "slot-$it" }
            for (isPortrait in listOf(true, false)) {
                val templates = win11SnapTemplatesFor(paneCount, isPortraitHost = isPortrait)
                assertTrue("Expected templates for $paneCount panes (portrait=$isPortrait)", templates.isNotEmpty())
                val stageW = if (isPortrait) 412f else 900f
                val stageH = if (isPortrait) 915f else 540f
                templates.forEach { tpl ->
                    assertEquals(paneCount, tpl.paneCount)
                    assertEquals(paneCount, tpl.previewZones.size)
                    val built = applyWin11SnapTemplate(tpl, ids, draggedSlotId = ids.first(), targetZoneIndex = paneCount - 1)
                    assertNotNull("Template ${tpl.id} failed to build", built)
                    assertEquals(paneCount, built!!.leafCount())
                    assertEquals(ids.first(), built.collectLeafIds().last())
                    val layout = computeBspLayout(built, stageW, stageH, dividerThicknessDp = 3.5f)
                    assertEquals(paneCount, layout.boxes.size)
                    assertNoOverlaps(layout.boxes)
                }
            }
        }
    }

    @Test
    fun bspTransposeAxes_mapsPortraitTop1Bot2ToLandscapeLeft1Right2AndIsInvolutive() {
        val portrait3 = win11SnapTemplatesFor(3, isPortraitHost = true)
            .first { it.id == "snap-3-top1-bot2" }
            .buildTree(listOf("douyin", "wechat", "qq"))

        val landscape3 = bspTransposeAxes(portrait3) as BspNode.Branch
        assertEquals(BspSplitAxis.HORIZONTAL, landscape3.axis)
        assertEquals("douyin", (landscape3.first as BspNode.Leaf).slotId)
        val rightBranch = landscape3.second as BspNode.Branch
        assertEquals(BspSplitAxis.VERTICAL, rightBranch.axis)
        assertEquals(listOf("wechat", "qq"), rightBranch.collectLeafIds())

        // 再次转置回到原竖屏方向
        val roundTrip = bspTransposeAxes(landscape3) as BspNode.Branch
        assertEquals(BspSplitAxis.VERTICAL, roundTrip.axis)
        assertEquals(BspSplitAxis.HORIZONTAL, (roundTrip.second as BspNode.Branch).axis)
        assertEquals(listOf("douyin", "wechat", "qq"), roundTrip.collectLeafIds())
    }

    @Test
    fun mode2ComboPreset_serializesAndDeserializesArbitraryBspTree() {
        val tree = win11SnapTemplatesFor(5, isPortraitHost = true)
            .first()
            .buildTree(listOf("s1", "s2", "s3", "s4", "s5"))
        val appKeyMap = mapOf(
            "s1" to "com.ss.android.ugc.aweme",
            "s2" to "com.tencent.mm",
            "s3" to "com.tencent.mm@999",
            "s4" to "com.tencent.mobileqq",
            "s5" to "tv.danmaku.bili",
        )
        val preset = Mode2ComboPreset.fromBsp("p-1", "摸鱼五窗", tree) { appKeyMap[it] }
        assertNotNull(preset)
        val raw = preset!!.serialize()
        val restored = Mode2ComboPreset.deserialize(raw)
        assertNotNull(restored)
        assertEquals("p-1", restored!!.id)
        assertEquals("摸鱼五窗", restored.name)
        assertEquals(appKeyMap.values.toList(), restored.appKeys)
        val restoredTree = deserializeBspTreeOfAppKeys(restored.serializedTree)
        assertNotNull(restoredTree)
        assertEquals(5, restoredTree!!.leafCount())
        assertEquals(appKeyMap.values.toList(), restoredTree.collectLeafIds())
    }

    @Test
    fun bspAffectedLeafIdsAndDividerParentBoundsIsolateSubtreeForLocalResize() {
        val tree = win11SnapTemplatesFor(3, isPortraitHost = true)
            .first { it.id == "snap-3-top1-bot2" }
            .buildTree(listOf("douyin", "wechat", "qq")) as BspNode.Branch
        val botBranch = tree.second as BspNode.Branch

        // 拖动底部左右分割线时，仅微信与 QQ 受影响，顶部抖音完全不受遮挡
        assertEquals(setOf("wechat", "qq"), bspAffectedLeafIdsForBranch(tree, botBranch.branchId))
        // 拖动顶部水平分割线时，全部 3 窗受影响
        assertEquals(setOf("douyin", "wechat", "qq"), bspAffectedLeafIdsForBranch(tree, tree.branchId))

        val layout = computeBspLayout(tree, stageWidthDp = 400f, stageHeightDp = 860f, dividerThicknessDp = 3.5f)
        val botDiv = layout.dividers.first { it.branchId == botBranch.branchId }
        val douyinBox = layout.boxes.first { it.slotId == "douyin" }
        // 底部竖直分割线的父矩形应严格位于抖音下方，绝不覆盖抖音区域
        assertEquals(0f, botDiv.parentLeftDp, 0.01f)
        assertEquals(400f, botDiv.parentWidthDp, 0.01f)
        assertTrue(botDiv.parentTopDp >= douyinBox.bottomDp)
        assertTrue(botDiv.parentHeightDp > 100f)
    }

    @Test
    fun blurArgbPixelsInPlace_preservesSolidColorAndSmoothsHighContrastText() {
        // 1. 纯色图像模糊后应保持完全一致且不透明
        val solidColor = 0xFF2A6F97.toInt()
        val solid = IntArray(24 * 24) { solidColor }
        blurArgbPixelsInPlace(solid, width = 24, height = 24, radius = 6, passes = 3)
        assertTrue(solid.all { it == solidColor })

        // 2. 高反差棋盘格（模拟清晰锐利文字）经 3 遍毛玻璃模糊后，明暗极差显著收敛为柔和均色
        val w = 32
        val h = 32
        val checkerboard = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if ((x + y) % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        }
        blurArgbPixelsInPlace(checkerboard, width = w, height = h, radius = 6, passes = 3)
        val centerPx = checkerboard[(h / 2) * w + (w / 2)]
        val centerR = (centerPx ushr 16) and 0xFF
        val centerG = (centerPx ushr 8) and 0xFF
        val centerB = centerPx and 0xFF
        assertTrue("Expected smoothed mid-gray R, got $centerR", centerR in 115..140)
        assertTrue("Expected smoothed mid-gray G, got $centerG", centerG in 115..140)
        assertTrue("Expected smoothed mid-gray B, got $centerB", centerB in 115..140)
        assertEquals(0xFF, (centerPx ushr 24) and 0xFF)

        // 3. 边界/非法输入安全降级不崩溃
        val tiny = IntArray(1) { solidColor }
        blurArgbPixelsInPlace(tiny, width = 1, height = 1, radius = 6, passes = 3)
        blurArgbPixelsInPlace(tiny, width = 4, height = 4, radius = 6, passes = 3)
        blurArgbPixelsInPlace(solid, width = 24, height = 24, radius = 0, passes = 3)
    }

    @Test
    fun dividerDragStep_preservesFingerTrackingAcrossOverdragAndDetectsChildMaskCoverage() {
        val tree = win11SnapTemplatesFor(3, isPortraitHost = true)
            .first { it.id == "snap-3-top1-bot2" }
            .buildTree(listOf("douyin", "wechat", "devcheck")) as BspNode.Branch
        val botBranch = tree.second as BspNode.Branch
        val layout = computeBspLayout(tree, stageWidthDp = 400f, stageHeightDp = 800f, dividerThicknessDp = 3.5f)
        val topDiv = layout.dividers.first { it.branchId == tree.branchId }
        val botDiv = layout.dividers.first { it.branchId == botBranch.branchId }

        // 1. 拖动顶部分割线超过最大边界再回拉：unclampedRatio 不被截断，回拉到边界内时与手指完全对齐
        val overDrag = topDiv.computeDragStep(prevUnclampedRatio = topDiv.maxRatio, deltaDp = 120f)
        assertTrue(overDrag.hitBoundary)
        assertEquals(topDiv.maxRatio, overDrag.finalRatio, 0.001f)
        assertTrue(overDrag.unclampedRatio > topDiv.maxRatio + 0.10f)

        val partialReturn = topDiv.computeDragStep(prevUnclampedRatio = overDrag.unclampedRatio, deltaDp = -60f)
        assertTrue(partialReturn.hitBoundary)
        assertEquals(topDiv.maxRatio, partialReturn.finalRatio, 0.001f)

        val exactReturn = topDiv.computeDragStep(prevUnclampedRatio = overDrag.unclampedRatio, deltaDp = -120f)
        assertEquals(topDiv.maxRatio, exactReturn.unclampedRatio, 0.002f)

        // 2. 拖动顶部分割线时，底部静止竖分割线位于全屏遮罩内部应被隐藏；拖动底部竖分割线时，顶部横分割线在遮罩外缘不应被误藏
        assertTrue(botDiv.isCoveredByRect(topDiv.parentLeftDp, topDiv.parentTopDp, topDiv.parentWidthDp, topDiv.parentHeightDp))
        assertFalse(topDiv.isCoveredByRect(botDiv.parentLeftDp, botDiv.parentTopDp, botDiv.parentWidthDp, botDiv.parentHeightDp))
    }

    private fun assertNoOverlaps(boxes: List<BspPaneBoxDp>) {
        for (i in boxes.indices) {
            assertTrue(boxes[i].widthDp > 0f && boxes[i].heightDp > 0f)
            for (j in i + 1 until boxes.size) {
                val a = boxes[i]
                val b = boxes[j]
                val overlapX = a.leftDp < b.rightDp - 0.5f && a.rightDp > b.leftDp + 0.5f
                val overlapY = a.topDp < b.bottomDp - 0.5f && a.bottomDp > b.topDp + 0.5f
                assertTrue("Panes ${a.slotId} and ${b.slotId} overlap", !(overlapX && overlapY))
            }
        }
    }
}
