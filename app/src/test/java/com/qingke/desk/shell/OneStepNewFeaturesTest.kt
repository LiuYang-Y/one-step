package com.qingke.desk.shell

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.qingke.desk.onestep.isCornerDiagonalSwipeTriggered
import com.qingke.desk.onestep.isEdgeSideSwipeTriggered
import com.qingke.desk.onestep.parseForegroundComponentFromDumpsys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneStepNewFeaturesTest {

    @Test
    fun inferTransferKindDetectsImagesAndFiles() {
        assertEquals(TransferItemKind.IMAGE, inferTransferKind("image/jpeg", "photo.bin"))
        assertEquals(TransferItemKind.IMAGE, inferTransferKind("application/octet-stream", "avatar.PNG"))
        assertEquals(TransferItemKind.FILE, inferTransferKind("application/pdf", "report.pdf"))
    }

    @Test
    fun shellSingleQuoteEscapesApostrophesSafely() {
        assertEquals("'hello world'", shellSingleQuote("hello world"))
        assertEquals("'it'\\''s ok'", shellSingleQuote("it's ok"))
    }

    @Test
    fun buildShareToDisplayCommandIncludesUserDisplayUriAndPackage() {
        val cmd = buildShareToDisplayCommand(
            displayId = 12,
            userId = 999,
            targetPackage = "com.tencent.mm",
            mimeType = "image/png",
            contentUri = "content://com.qingke.onestep.fileprovider/onestep_transfer/a.png",
            textContent = null,
        )
        assertTrue(cmd.contains("--user 999"))
        assertTrue(cmd.contains("--display 12"))
        assertTrue(cmd.contains("--eu android.intent.extra.STREAM"))
        assertTrue(cmd.contains("-p 'com.tencent.mm'"))
    }

    @Test
    fun resolveTransferDropTargetHitsMatchingWindow() {
        val main = WorkspaceSlotItem("s1", InstalledLauncherApp("com.tencent.mm", "A", "微信", 90))
        val side = WorkspaceSlotItem("s2", InstalledLauncherApp("com.tencent.mobileqq", "B", "QQ", 80))
        val hit = resolveTransferDropTarget(
            dropPoint = Offset(500f, 500f),
            mainSlot = main,
            mainRect = Rect(200f, 200f, 800f, 800f),
            sideSlot = side,
            sideRect = Rect(0f, 0f, 180f, 800f),
            topSlots = emptyList(),
            topRects = emptyMap(),
        )
        assertTrue(hit is TransferDropTarget.MainSlot)
        assertEquals("s1", hit?.targetSlotId)

        val quickApp = InstalledLauncherApp("com.tencent.mm", "A", "微信", 90)
        val quickHit = resolveTransferDropTarget(
            dropPoint = Offset(100f, 50f),
            mainSlot = main,
            mainRect = Rect(200f, 200f, 800f, 800f),
            sideSlot = side,
            sideRect = Rect(0f, 0f, 180f, 800f),
            topSlots = emptyList(),
            topRects = emptyMap(),
            quickApps = listOf(quickApp),
            quickAppRects = mapOf(quickApp.uniqueUiKey to Rect(50f, 20f, 150f, 100f)),
        )
        assertTrue(quickHit is TransferDropTarget.QuickApp)
        assertEquals("com.tencent.mm", quickHit?.targetApp?.packageName)
        assertNull(
            resolveTransferDropTarget(
                dropPoint = Offset(950f, 950f),
                mainSlot = main,
                mainRect = Rect(200f, 200f, 800f, 800f),
                sideSlot = side,
                sideRect = Rect(0f, 0f, 180f, 800f),
                topSlots = emptyList(),
                topRects = emptyMap(),
            ),
        )
    }

    @Test
    fun appendClipboardHistoryDeduplicatesAndCapsSize() {
        val a = TransferShelfItem("1", TransferItemKind.TEXT, "hello", "text/plain", textContent = "hello")
        val b = TransferShelfItem("2", TransferItemKind.TEXT, "world", "text/plain", textContent = "world")
        val aDup = TransferShelfItem("3", TransferItemKind.TEXT, "hello", "text/plain", textContent = "hello")
        val list1 = appendClipboardHistory(listOf(b, a), aDup, maxSize = 2)
        assertEquals(listOf("3", "2"), list1.map { it.id })
    }

    @Test
    fun isRecentDocumentCandidateFiltersTempAndAllowsDocuments() {
        assertTrue(isRecentDocumentCandidate("report.pdf", "application/pdf"))
        assertFalse(isRecentDocumentCandidate(".trashed-123.pdf", "application/pdf"))
        assertFalse(isRecentDocumentCandidate("photo.jpg", "image/jpeg"))
    }

    @Test
    fun cornerDiagonalSwipeTriggeredValidatesDirectionAngleAndDistance() {
        assertTrue(isCornerDiagonalSwipeTriggered(isRightCorner = true, dx = -90f, dy = 90f, minDistancePx = 100f))
        assertTrue(isCornerDiagonalSwipeTriggered(isRightCorner = false, dx = 90f, dy = 90f, minDistancePx = 100f))
        assertFalse(isCornerDiagonalSwipeTriggered(isRightCorner = true, dx = -10f, dy = 140f, minDistancePx = 100f))
        assertFalse(isCornerDiagonalSwipeTriggered(isRightCorner = true, dx = -140f, dy = 10f, minDistancePx = 100f))
        assertFalse(isCornerDiagonalSwipeTriggered(isRightCorner = true, dx = -40f, dy = 40f, minDistancePx = 100f))
    }

    @Test
    fun edgeSideSwipeTriggeredAllowsHorizontalAndSlightDiagonalInwardSwipes() {
        assertTrue(isEdgeSideSwipeTriggered(isRightEdge = true, dx = -90f, dy = 8f, minDistancePx = 80f))
        assertTrue(isEdgeSideSwipeTriggered(isRightEdge = false, dx = 90f, dy = 60f, minDistancePx = 80f))
        assertFalse(isEdgeSideSwipeTriggered(isRightEdge = true, dx = -20f, dy = 140f, minDistancePx = 80f))
        assertFalse(isEdgeSideSwipeTriggered(isRightEdge = true, dx = 100f, dy = 0f, minDistancePx = 80f))
        assertFalse(isEdgeSideSwipeTriggered(isRightEdge = true, dx = -50f, dy = 0f, minDistancePx = 80f))
    }

    @Test
    fun parseForegroundComponentFromDumpsysExtractsDisplay0ResumedActivity() {
        val dump = """
            Display #0 (activities from top to bottom):
              mResumedActivity: ActivityRecord{abc u0 com.tencent.mm/.ui.LauncherUI t12}
            Display #18 (activities from top to bottom):
              mResumedActivity: ActivityRecord{def u0 tv.danmaku.bili/.MainActivityV2 t15}
        """.trimIndent()
        assertEquals("com.tencent.mm" to "com.tencent.mm.ui.LauncherUI", parseForegroundComponentFromDumpsys(dump))
    }
}
