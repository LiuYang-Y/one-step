package com.qingke.desk.hosting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun diagnosticRedactorStripsTokensUuidsPairingCodesAndIntentQueries() {
        val raw = """
            Display: mDisplayId=42 pkg=com.tencent.mm
            token=secretTok_9981 bearer:eyJhbGciOiJIUzI1NiJ9
            id=550e8400-e29b-41d4-a716-446655440000
            配对码：482910 pairing_code=123-456
            Intent { act=VIEW dat=https://example.com/pay?code=9999&user=alice }
            android.intent.extra.TEXT=private chat content
            clipboard=bank card 6222021234
        """.trimIndent()

        val sanitized = DiagnosticRedactor.redact(raw)
        assertTrue(sanitized.contains("mDisplayId=42"))
        assertTrue(sanitized.contains("com.tencent.mm"))
        assertFalse(sanitized.contains("secretTok_9981"))
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(sanitized.contains("550e8400-e29b-41d4-a716-446655440000"))
        assertFalse(sanitized.contains("482910"))
        assertFalse(sanitized.contains("123-456"))
        assertFalse(sanitized.contains("code=9999"))
        assertFalse(sanitized.contains("private chat content"))
        assertFalse(sanitized.contains("6222021234"))
        assertTrue(sanitized.contains("dat=https://example.com/pay?[REDACTED]"))
        assertTrue(sanitized.contains("[REDACTED_UUID]"))
        assertTrue(sanitized.contains("[REDACTED_CODE]"))
    }
}
