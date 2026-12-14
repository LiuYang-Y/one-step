package com.qingke.desk.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceModelsTest {

    @Test
    fun parseSecondaryUserIdsExtractsEnabledCloneUsers() {
        val output = """
            Users:
                UserInfo{0:机主:4c13} running
                UserInfo{10:工作资料:1030} running
                UserInfo{999:MultiApp:40000400} running
                UserInfo{998:DisabledClone:40000400,DISABLED}
        """.trimIndent()
        assertEquals(listOf(10, 999), parseSecondaryUserIds(output))
    }

    @Test
    fun parseThirdPartyPackagesParsesCleanPackageNames() {
        val output = """
            package:com.tencent.mm
            package:com.ss.android.ugc.aweme
            
        """.trimIndent()
        assertEquals(
            listOf("com.tencent.mm", "com.ss.android.ugc.aweme"),
            parseThirdPartyPackages(output),
        )
    }

    @Test
    fun parseResolvedActivityExpandsLeadingDot() {
        val output = """
            priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true
            com.tencent.mm/.ui.LauncherUI
        """.trimIndent()
        assertEquals("com.tencent.mm.ui.LauncherUI", parseResolvedActivity(output, "com.tencent.mm"))
    }

    @Test
    fun formatCloneAppLabelHandlesSingleAndMultipleUsers() {
        assertEquals("微信 (双开)", formatCloneAppLabel("微信", 999, multipleCloneUsers = false))
        assertEquals("微信 (双开·u999)", formatCloneAppLabel("微信", 999, multipleCloneUsers = true))
        assertEquals("微信分身", formatCloneAppLabel("微信分身", 999, multipleCloneUsers = false))
    }

    @Test
    fun installedLauncherAppKeysDistinguishPrimaryAndClone() {
        val primary = InstalledLauncherApp("com.tencent.mm", "com.tencent.mm.ui.LauncherUI", "微信", 92, userId = 0)
        val clone = InstalledLauncherApp("com.tencent.mm", "com.tencent.mm.ui.LauncherUI", "微信 (双开)", 92, userId = 999)
        assertFalse(primary.isClone)
        assertTrue(clone.isClone)
        assertEquals("com.tencent.mm", primary.appKey)
        assertEquals("com.tencent.mm@999", clone.appKey)
        assertEquals(999, clone.toHostTarget().userId)
    }

    @Test
    fun parseThirdPartyPackagesRejectsMalformedAndInjectionEntries() {
        val output = """
            package:com.tencent.mm
            package:com.bad;rm -rf /
            package:not_dotted
            package:com.example.good_app
            unrelated:com.ignored.app
        """.trimIndent()
        assertEquals(
            listOf("com.tencent.mm", "com.example.good_app"),
            parseThirdPartyPackages(output),
        )
    }

    @Test
    fun computePinyinIndexHandlesAsciiEmptyAndSymbols() {
        val empty = computePinyinIndex("   ")
        assertEquals('#', empty.first)
        assertEquals("", empty.second)
        assertEquals("", empty.third)

        val ascii = computePinyinIndex("One Step")
        assertEquals('O', ascii.first)
        assertEquals("onestep", ascii.second)
        assertEquals("os", ascii.third)

        val numeric = computePinyinIndex("12306")
        assertEquals('#', numeric.first)
    }
}
