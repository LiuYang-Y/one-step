package com.qingke.desk.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun compareSemanticVersionsHandlesPrefixMultiDigitsAndPreRelease() {
        assertTrue(compareSemanticVersions("v1.0.4", "1.0.3") > 0)
        assertTrue(compareSemanticVersions("v1.0.10", "1.0.2") > 0)
        assertTrue(compareSemanticVersions("v1.1.0", "1.0.9") > 0)
        assertEquals(0, compareSemanticVersions("v1.0.3", "1.0.3"))
        assertEquals(0, compareSemanticVersions("V1.0.3", "1.0.3+build4"))
        assertTrue(compareSemanticVersions("v1.0.2", "1.0.3") < 0)
        // 同主版本下正式版高于预发布版
        assertTrue(compareSemanticVersions("v1.0.4", "1.0.4-beta.1") > 0)
        assertTrue(compareSemanticVersions("v1.0.4-beta.1", "1.0.4") < 0)
        assertTrue(compareSemanticVersions("v1.0.4-beta.2", "1.0.4-beta.1") > 0)
    }

    @Test
    fun parseGitHubReleaseJsonSelectsReleaseApkAndParsesNotes() {
        val sampleJson = """
            {
              "tag_name": "v1.0.4",
              "name": "One Step v1.0.4",
              "prerelease": false,
              "published_at": "2026-12-21T10:30:00Z",
              "html_url": "https://github.com/LiuYang-Y/one-step/releases/tag/v1.0.4",
              "body": "## 更新日志\r\n- 修复抖音画面裁剪\r\n- 增加软件更新检测\u0021",
              "assets": [
                {
                  "name": "app-debug.apk",
                  "size": 12345678,
                  "browser_download_url": "https://github.com/LiuYang-Y/one-step/releases/download/v1.0.4/app-debug.apk"
                },
                {
                  "name": "OneStep-v1.0.4-release.apk",
                  "size": 15728640,
                  "browser_download_url": "https://github.com/LiuYang-Y/one-step/releases/download/v1.0.4/OneStep-v1.0.4-release.apk"
                },
                {
                  "name": "checksums.txt",
                  "size": 256,
                  "browser_download_url": "https://github.com/LiuYang-Y/one-step/releases/download/v1.0.4/checksums.txt"
                }
              ]
            }
        """.trimIndent()

        val parsed = parseGitHubReleaseJson(sampleJson)
        assertNotNull(parsed)
        parsed!!
        assertEquals("v1.0.4", parsed.tagName)
        assertEquals("One Step v1.0.4", parsed.title)
        assertEquals("2026-12-21", parsed.publishedDate)
        assertEquals("https://github.com/LiuYang-Y/one-step/releases/tag/v1.0.4", parsed.htmlUrl)
        assertFalse(parsed.isPreRelease)
        assertTrue(parsed.notes.contains("修复抖音画面裁剪"))
        assertTrue(parsed.notes.contains("增加软件更新检测!"))
        assertEquals("OneStep-v1.0.4-release.apk", parsed.apkFileName)
        assertEquals(
            "https://github.com/LiuYang-Y/one-step/releases/download/v1.0.4/OneStep-v1.0.4-release.apk",
            parsed.apkDownloadUrl,
        )
        assertEquals(15728640L, parsed.apkSizeBytes)
        assertEquals("15.0 MB", formatApkFileSize(parsed.apkSizeBytes))
    }

    @Test
    fun parseGitHubReleaseJsonHandlesArrayFallbackAndInvalidInput() {
        val arrayJson = """
            [
              {
                "tag_name": "v1.0.5-beta.1",
                "prerelease": true,
                "html_url": "",
                "assets": []
              }
            ]
        """.trimIndent()

        val parsed = parseGitHubReleaseJson(arrayJson)
        assertNotNull(parsed)
        parsed!!
        assertEquals("v1.0.5-beta.1", parsed.tagName)
        assertEquals("v1.0.5-beta.1", parsed.title)
        assertTrue(parsed.isPreRelease)
        assertEquals(GITHUB_RELEASES_WEB_URL, parsed.htmlUrl)
        assertNull(parsed.apkDownloadUrl)

        assertNull(parseGitHubReleaseJson(""))
        assertNull(parseGitHubReleaseJson("not json"))
        assertNull(parseGitHubReleaseJson("[]"))
    }

    @Test
    fun buildQqGroupCardUriTargetsOfficialGroupNumber() {
        assertEquals(
            "https://github.com/LiuYang-Y/one-step",
            GITHUB_REPO_HOME_URL,
        )
        assertEquals(
            "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=1139672822&card_type=group&source=qrcode",
            buildQqGroupCardUri(OFFICIAL_QQ_GROUP_NUMBER),
        )
        assertEquals(
            "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=1139672822&card_type=group&source=qrcode",
            buildQqGroupCardUri(" 1139 672 822 "),
        )
    }
}
