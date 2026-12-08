package com.qingke.desk.hosting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RotatingLogWriterTest {

    @Test
    fun rotatesBetweenTwoFilesAndPreservesOrder() {
        val dir = Files.createTempDirectory("rotating-log-test").toFile()
        try {
            val active = File(dir, "hosting.log")
            val prev = File(dir, "hosting.prev.log")
            val writer = RotatingLogWriter(active, prev, maxBytes = 40L)

            writer.appendLine("line-1-1234567890\n")
            writer.appendLine("line-2-1234567890\n")
            assertEquals(listOf(active), writer.orderedExistingFiles())

            // 超过 40 字节触发轮转
            writer.appendLine("line-3-1234567890\n")
            val filesAfterFirstRotate = writer.orderedExistingFiles()
            assertEquals(listOf(prev, active), filesAfterFirstRotate)
            assertTrue(prev.readText().contains("line-1"))
            assertTrue(active.readText().contains("line-3"))

            // 再次轮转，仍只保留 2 份
            writer.appendLine("line-4-1234567890\n")
            writer.appendLine("line-5-1234567890\n")
            val filesAfterSecondRotate = writer.orderedExistingFiles()
            assertEquals(listOf(prev, active), filesAfterSecondRotate)
            assertTrue(active.readText().contains("line-5"))

            writer.clear()
            assertFalse(active.exists())
            assertFalse(prev.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
