package com.qingke.desk.hosting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class DiagnosticCollectorTest {

    @Test
    fun extractsFocusBriefFromWindowAndInputDumps() {
        val winDisplays = """
            Display: mDisplayId=0 stacks=2
              mCurrentFocus=Window{abc u0 com.qingke.onestep/com.qingke.desk.onestep.MainActivity}
              mFocusedApp=ActivityRecord{def u0 com.qingke.onestep/.MainActivity t12}
        """.trimIndent()
        val input = """
            Input Dispatcher State:
              FocusedDisplay: displayId=42
              FocusedWindows:
                displayId=42, name='Window{xyz u0 com.coolapk.market/com.coolapk.market.view.main.MainActivity}'
        """.trimIndent()

        val brief = DiagnosticCollector.extractFocusBrief(winDisplays, input)
        assertTrue(brief.contains("mCurrentFocus="))
        assertTrue(brief.contains("FocusedDisplay: displayId=42"))
        assertTrue(brief.contains("FocusedWindows:"))
    }

    @Test
    fun writesEntriesToZipCorrectly() {
        val dir = Files.createTempDirectory("diag-zip-test").toFile()
        try {
            val zip = File(dir, "test.zip")
            DiagnosticCollector.writeEntriesToZip(
                zip,
                mapOf(
                    "summary.txt" to "hello summary".toByteArray(Charsets.UTF_8),
                    "snapshots/s1.txt" to "snap 1".toByteArray(Charsets.UTF_8),
                ),
            )
            ZipFile(zip).use { zf ->
                assertEquals("hello summary", zf.getInputStream(zf.getEntry("summary.txt")).bufferedReader().readText())
                assertEquals("snap 1", zf.getInputStream(zf.getEntry("snapshots/s1.txt")).bufferedReader().readText())
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
