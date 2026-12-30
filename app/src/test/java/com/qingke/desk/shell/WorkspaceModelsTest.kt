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

    @Test
    fun filterVisibleAppsHidesPrimaryAndCloneIndependently() {
        val wxPrimary = InstalledLauncherApp("com.tencent.mm", ".LauncherUI", "微信", 92, userId = 0)
        val wxClone = InstalledLauncherApp("com.tencent.mm", ".LauncherUI", "微信 (双开)", 92, userId = 999)
        val bili = InstalledLauncherApp("tv.danmaku.bili", ".Main", "哔哩哔哩", 94, userId = 0)
        val all = listOf(wxPrimary, wxClone, bili)

        // 空隐藏名单原样返回
        assertEquals(all, filterVisibleApps(all, emptySet()))

        // 仅隐藏分身，主应用不受影响
        assertEquals(
            listOf(wxPrimary, bili),
            filterVisibleApps(all, setOf("com.tencent.mm@999")),
        )

        // 仅隐藏主应用，分身不受影响
        assertEquals(
            listOf(wxClone, bili),
            filterVisibleApps(all, setOf("com.tencent.mm")),
        )

        // 同时隐藏主应用与分身
        assertEquals(
            listOf(bili),
            filterVisibleApps(all, setOf("com.tencent.mm", "com.tencent.mm@999")),
        )
    }

    @Test
    fun sortAppsWithPinnedFirstPrioritizesExactAppKeyAndClone() {
        val wxPrimary = InstalledLauncherApp("com.tencent.mm", ".LauncherUI", "微信", 92, userId = 0)
        val wxClone = InstalledLauncherApp("com.tencent.mm", ".LauncherUI", "微信 (双开)", 92, userId = 999)
        val bili = InstalledLauncherApp("tv.danmaku.bili", ".Main", "哔哩哔哩", 94, userId = 0)
        val all = listOf(bili, wxPrimary, wxClone)

        val sorted = sortAppsWithPinnedFirst(all, listOf("com.tencent.mm@999", "com.tencent.mm"))
        assertEquals(listOf("com.tencent.mm@999", "com.tencent.mm", "tv.danmaku.bili"), sorted.map { it.appKey })
    }

    @Test
    fun buildShellStartUserAppCommandValidatesCloneAndRejectsInjection() {
        val cloneTarget = com.qingke.desk.hosting.HostTarget(
            packageName = "com.tencent.mm",
            activityName = "com.tencent.mm.ui.LauncherUI",
            label = "微信 (双开)",
            userId = 999,
        )
        assertEquals(
            "/system/bin/am start --user 999 -n 'com.tencent.mm/com.tencent.mm.ui.LauncherUI'",
            buildShellStartUserAppCommand(cloneTarget),
        )

        val malicious = cloneTarget.copy(packageName = "com.tencent.mm;id")
        org.junit.Assert.assertNull(buildShellStartUserAppCommand(malicious))

        val negativeUser = cloneTarget.copy(userId = -1)
        org.junit.Assert.assertNull(buildShellStartUserAppCommand(negativeUser))
    }

    @Test
    fun computeNextColorSampleDelayMsBacksOffWhenStableAndResetsOnChange() {
        // 颜色变化立即回归快速采样
        assertEquals(350L, computeNextColorSampleDelayMs(colorChanged = true, unchangedStreak = 10, baseDelayMs = 350L, maxDelayMs = 1200L))
        // 连续稳定 1~2 次保持基础频率
        assertEquals(350L, computeNextColorSampleDelayMs(colorChanged = false, unchangedStreak = 2, baseDelayMs = 350L, maxDelayMs = 1200L))
        // 连续稳定 3~4 次退避至 2 倍
        assertEquals(700L, computeNextColorSampleDelayMs(colorChanged = false, unchangedStreak = 3, baseDelayMs = 350L, maxDelayMs = 1200L))
        // 连续稳定 >= 5 次降至最大节能间隔
        assertEquals(1200L, computeNextColorSampleDelayMs(colorChanged = false, unchangedStreak = 5, baseDelayMs = 350L, maxDelayMs = 1200L))
        assertEquals(1500L, computeNextColorSampleDelayMs(colorChanged = false, unchangedStreak = 12, baseDelayMs = 450L, maxDelayMs = 1500L))
    }
}
