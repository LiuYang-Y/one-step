package com.qingke.desk.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

internal const val GITHUB_REPO_OWNER = "LiuYang-Y"
internal const val GITHUB_REPO_NAME = "one-step"
internal const val GITHUB_REPO_HOME_URL = "https://github.com/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME"
internal const val GITHUB_RELEASES_WEB_URL = "$GITHUB_REPO_HOME_URL/releases"
internal const val GITHUB_LATEST_RELEASE_API_URL =
    "https://api.github.com/repos/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME/releases/latest"
internal const val GITHUB_RELEASES_LIST_API_URL =
    "https://api.github.com/repos/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME/releases?per_page=1"

internal const val OFFICIAL_QQ_GROUP_NUMBER = "1139672822"

@Immutable
internal data class GitHubReleaseInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val publishedDate: String,
    val apkDownloadUrl: String?,
    val apkFileName: String?,
    val apkSizeBytes: Long,
    val isPreRelease: Boolean,
)

@Immutable
internal sealed interface AppUpdateUiState {
    data object Idle : AppUpdateUiState
    data object Checking : AppUpdateUiState
    data class UpToDate(
        val latestVersion: String,
        val htmlUrl: String,
    ) : AppUpdateUiState

    data class UpdateAvailable(
        val release: GitHubReleaseInfo,
    ) : AppUpdateUiState

    data class Error(
        val message: String,
    ) : AppUpdateUiState
}

internal data class ParsedSemanticVersion(
    val numbers: List<Int>,
    val preRelease: String,
)

/**
 * 解析常见语义化版本字符串（如 `v1.0.3`、`1.0.10`、`v1.2.0-beta.1`、`1.0.3+build4`）。
 */
internal fun parseSemanticVersion(raw: String): ParsedSemanticVersion? {
    val cleaned = raw.trim()
        .removePrefix("v")
        .removePrefix("V")
        .substringBefore('+')
        .trim()
    if (cleaned.isEmpty()) return null

    val dashIdx = cleaned.indexOf('-')
    val corePart = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
    val preRelease = if (dashIdx >= 0) cleaned.substring(dashIdx + 1).trim() else ""
    val segments = corePart.split('.').mapNotNull { seg ->
        val digits = seg.takeWhile { it.isDigit() }
        digits.toIntOrNull()
    }
    if (segments.isEmpty()) return null
    return ParsedSemanticVersion(numbers = segments, preRelease = preRelease)
}

/**
 * 比较两个版本号：返回值 `> 0` 表示 [remoteVersion] 高于 [currentVersion]，`0` 表示相同，`< 0` 表示更旧。
 * 主版本号相同时，正式版（无 pre-release 后缀）高于测试版（如 `1.0.4 > 1.0.4-beta.1`）。
 */
internal fun compareSemanticVersions(remoteVersion: String, currentVersion: String): Int {
    val remote = parseSemanticVersion(remoteVersion)
    val current = parseSemanticVersion(currentVersion)
    if (remote == null && current == null) return 0
    if (remote == null) return -1
    if (current == null) return 1

    val maxLen = maxOf(remote.numbers.size, current.numbers.size)
    for (i in 0 until maxLen) {
        val r = remote.numbers.getOrElse(i) { 0 }
        val c = current.numbers.getOrElse(i) { 0 }
        if (r != c) return r.compareTo(c)
    }

    val remoteStable = remote.preRelease.isEmpty()
    val currentStable = current.preRelease.isEmpty()
    return when {
        remoteStable && !currentStable -> 1
        !remoteStable && currentStable -> -1
        else -> remote.preRelease.compareTo(current.preRelease, ignoreCase = true)
    }
}

/**
 * 轻量自包含 RFC-8259 JSON 解析器：无 `org.json` Android stub 依赖，
 * 确保在纯 JVM 单元测试与 R8 混淆 Release 包中行为完全一致。
 */
private class MiniJsonParser(private val src: String) {
    private var pos = 0

    fun parseRoot(): Any? {
        skipWhitespace()
        val value = parseValue()
        skipWhitespace()
        return value
    }

    private fun skipWhitespace() {
        while (pos < src.length && src[pos].isWhitespace()) pos++
    }

    private fun parseValue(): Any? {
        skipWhitespace()
        if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
        return when (src[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> consumeLiteral("true", true)
            'f' -> consumeLiteral("false", false)
            'n' -> consumeLiteral("null", null)
            else -> parseNumber()
        }
    }

    private fun parseObject(): Map<String, Any?> {
        pos++ // '{'
        val map = LinkedHashMap<String, Any?>()
        skipWhitespace()
        if (pos < src.length && src[pos] == '}') {
            pos++
            return map
        }
        while (pos < src.length) {
            skipWhitespace()
            if (src[pos] != '"') throw IllegalArgumentException("Expected string key at $pos")
            val key = parseString()
            skipWhitespace()
            if (pos >= src.length || src[pos] != ':') throw IllegalArgumentException("Expected ':' at $pos")
            pos++
            map[key] = parseValue()
            skipWhitespace()
            if (pos < src.length && src[pos] == ',') {
                pos++
            } else if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            } else {
                throw IllegalArgumentException("Expected ',' or '}' at $pos")
            }
        }
        throw IllegalArgumentException("Unterminated JSON object")
    }

    private fun parseArray(): List<Any?> {
        pos++ // '['
        val list = ArrayList<Any?>()
        skipWhitespace()
        if (pos < src.length && src[pos] == ']') {
            pos++
            return list
        }
        while (pos < src.length) {
            list.add(parseValue())
            skipWhitespace()
            if (pos < src.length && src[pos] == ',') {
                pos++
            } else if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            } else {
                throw IllegalArgumentException("Expected ',' or ']' at $pos")
            }
        }
        throw IllegalArgumentException("Unterminated JSON array")
    }

    private fun parseString(): String {
        pos++ // '"'
        val sb = StringBuilder()
        while (pos < src.length) {
            val ch = src[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) throw IllegalArgumentException("Invalid unicode escape")
                            val code = src.substring(pos, pos + 4).toInt(16)
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                }
                else -> sb.append(ch)
            }
        }
        throw IllegalArgumentException("Unterminated JSON string")
    }

    private fun consumeLiteral(lit: String, result: Any?): Any? {
        if (!src.startsWith(lit, pos)) throw IllegalArgumentException("Invalid literal at $pos")
        pos += lit.length
        return result
    }

    private fun parseNumber(): Number {
        val start = pos
        while (pos < src.length && src[pos] in "0123456789-+.eE") pos++
        val token = src.substring(start, pos)
        if (token.isEmpty()) throw IllegalArgumentException("Expected number at $start")
        return token.toLongOrNull() ?: token.toDouble()
    }
}

@Suppress("UNCHECKED_CAST")
private fun parseGitHubReleaseMap(obj: Map<String, Any?>): GitHubReleaseInfo? {
    val tag = (obj["tag_name"] as? String)?.trim().orEmpty()
    if (tag.isEmpty()) return null

    val title = (obj["name"] as? String)?.trim().orEmpty().ifEmpty { tag }
    val rawBody = (obj["body"] as? String)?.replace("\r\n", "\n")?.trim().orEmpty()
    val notes = rawBody
        .lines()
        .map { it.trimEnd() }
        .filterIndexed { idx, line -> line.isNotBlank() || idx > 0 }
        .joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .take(1_200)
    val htmlUrl = (obj["html_url"] as? String)?.trim().orEmpty().ifEmpty { GITHUB_RELEASES_WEB_URL }
    val publishedAt = (obj["published_at"] as? String)?.trim().orEmpty()
    val publishedDate = if (publishedAt.length >= 10) publishedAt.substring(0, 10) else ""
    val isPreRelease = (obj["prerelease"] as? Boolean) == true

    var bestApkUrl: String? = null
    var bestApkName: String? = null
    var bestApkSize = 0L
    var bestApkScore = Int.MIN_VALUE
    val assets = obj["assets"] as? List<Any?>
    if (assets != null) {
        for (rawAsset in assets) {
            val asset = rawAsset as? Map<String, Any?> ?: continue
            val name = (asset["name"] as? String)?.trim().orEmpty()
            val url = (asset["browser_download_url"] as? String)?.trim().orEmpty()
            if (!name.endsWith(".apk", ignoreCase = true) || url.isEmpty()) continue
            val lower = name.lowercase()
            val score = when {
                "release" in lower && "debug" !in lower -> 30
                "universal" in lower || "arm64" in lower -> 20
                "debug" in lower -> 5
                else -> 15
            }
            if (score > bestApkScore) {
                bestApkScore = score
                bestApkUrl = url
                bestApkName = name
                bestApkSize = (asset["size"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
            }
        }
    }

    return GitHubReleaseInfo(
        tagName = tag,
        title = title,
        notes = notes,
        htmlUrl = htmlUrl,
        publishedDate = publishedDate,
        apkDownloadUrl = bestApkUrl,
        apkFileName = bestApkName,
        apkSizeBytes = bestApkSize,
        isPreRelease = isPreRelease,
    )
}

@Suppress("UNCHECKED_CAST")
internal fun parseGitHubReleaseJson(rawJson: String): GitHubReleaseInfo? {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty()) return null
    return runCatching {
        when (val root = MiniJsonParser(trimmed).parseRoot()) {
            is Map<*, *> -> parseGitHubReleaseMap(root as Map<String, Any?>)
            is List<*> -> {
                val first = root.firstOrNull() as? Map<String, Any?> ?: return@runCatching null
                parseGitHubReleaseMap(first)
            }
            else -> null
        }
    }.getOrNull()
}

internal fun formatApkFileSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(java.util.Locale.US, "%.1f MB", mb)
    } else {
        val kb = (bytes / 1024.0).coerceAtLeast(1.0)
        String.format(java.util.Locale.US, "%.0f KB", kb)
    }
}

internal fun buildQqGroupCardUri(groupNumber: String = OFFICIAL_QQ_GROUP_NUMBER): String {
    val digits = groupNumber.filter { it.isDigit() }
    return "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$digits&card_type=group&source=qrcode"
}

internal object AppUpdateChecker {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 10_000

    suspend fun checkLatestRelease(currentVersionName: String): AppUpdateUiState = withContext(Dispatchers.IO) {
        val primary = fetchJson(GITHUB_LATEST_RELEASE_API_URL, currentVersionName)
        val payload = when {
            primary.code in 200..299 && !primary.body.isNullOrBlank() -> primary
            primary.code == 404 -> fetchJson(GITHUB_RELEASES_LIST_API_URL, currentVersionName)
            else -> primary
        }
        if (payload.code !in 200..299 || payload.body.isNullOrBlank()) {
            val message = when (payload.code) {
                403, 429 -> "GitHub 接口请求频繁，请稍后重试或直接在浏览器查看"
                404 -> "仓库暂未发布 Release 版本，可直接前往 GitHub 查看"
                else -> payload.errorMessage ?: "无法连接 GitHub（HTTP ${payload.code}），请检查网络后重试"
            }
            return@withContext AppUpdateUiState.Error(message)
        }

        val release = parseGitHubReleaseJson(payload.body)
            ?: return@withContext AppUpdateUiState.Error("未能解析 GitHub 版本信息，可直接前往页面查看")

        val cmp = compareSemanticVersions(release.tagName, currentVersionName)
        if (cmp > 0) {
            AppUpdateUiState.UpdateAvailable(release)
        } else {
            AppUpdateUiState.UpToDate(
                latestVersion = release.tagName,
                htmlUrl = release.htmlUrl,
            )
        }
    }

    private data class HttpFetchResult(
        val code: Int,
        val body: String? = null,
        val errorMessage: String? = null,
    )

    private fun fetchJson(urlString: String, currentVersionName: String): HttpFetchResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "OneStep-Android/$currentVersionName")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            }
            HttpFetchResult(code = code, body = body)
        } catch (t: Throwable) {
            val detail = when (t) {
                is java.net.SocketTimeoutException -> "连接 GitHub 超时，请检查网络或稍后重试"
                is java.net.UnknownHostException -> "无法解析 GitHub 域名，请检查网络连接"
                else -> "检查更新失败（${t.javaClass.simpleName}），请稍后重试"
            }
            HttpFetchResult(code = -1, errorMessage = detail)
        } finally {
            conn?.disconnect()
        }
    }
}

internal fun openExternalWebUrl(context: Context, url: String): Boolean {
    return runCatching {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

internal fun copyTextToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * 尝试直接拉起手机 QQ / TIM 的群资料卡界面（支持申请加群）；
 * 若本机未安装 QQ/TIM 或被系统拦截无法拉起，自动复制群号至剪贴板并返回 `false`。
 */
internal fun openOfficialQqGroup(
    context: Context,
    groupNumber: String = OFFICIAL_QQ_GROUP_NUMBER,
): Boolean {
    val uri = buildQqGroupCardUri(groupNumber).toUri()
    val candidates = listOf(
        Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.tencent.mobileqq")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        },
        Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.tencent.tim")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        },
        Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        },
    )
    for (intent in candidates) {
        val launched = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (launched) return true
    }
    copyTextToClipboard(context, "One Step QQ 交流群", groupNumber)
    return false
}
