package com.qingke.desk.hosting.adb

/**
 * 从系统「使用配对码配对设备」弹窗的无障碍节点文本中提取 6 位配对码与端口。
 */
data class ExtractedPairing(
    val code: String,
    val port: Int?,
)

object PairingCodeExtractor {

    private val KEYWORDS = listOf(
        "配对码",
        "配对设备",
        "无线调试",
        "pairing code",
        "pair device",
        "ip 地址和端口",
        "ip address",
    )

    private val IP_PORT_REGEX = Regex("""(?:\d{1,3}\.){3}\d{1,3}:(\d{4,5})""")
    private val SIX_DIGITS_EXACT = Regex("""^\d{6}$""")
    private val SIX_DIGITS_BOUNDED = Regex("""(?<!\d)\d{6}(?!\d)""")

    fun extract(texts: List<String>): ExtractedPairing? {
        if (texts.isEmpty()) return null
        val joined = texts.joinToString("\n")
        val hasContextKeyword = KEYWORDS.any { joined.contains(it, ignoreCase = true) }
        if (!hasContextKeyword) return null

        var port: Int? = null
        for (text in texts) {
            val match = IP_PORT_REGEX.find(text) ?: continue
            val candidate = match.groupValues[1].toIntOrNull()
            if (candidate != null && candidate in 1024..65535) {
                port = candidate
                break
            }
        }

        // 优先匹配独立成块的 6 位数字（系统弹窗里的配对码通常单独在一个 TextView 中）
        for (text in texts) {
            val compact = text.replace(Regex("""\s+"""), "")
            if (SIX_DIGITS_EXACT.matches(compact)) {
                return ExtractedPairing(code = compact, port = port)
            }
        }

        // 兜底：在非 IP:Port 片段中查找独立 6 位数字
        for (text in texts) {
            if (IP_PORT_REGEX.containsMatchIn(text)) continue
            val match = SIX_DIGITS_BOUNDED.find(text)
            if (match != null) {
                return ExtractedPairing(code = match.value, port = port)
            }
        }

        return null
    }
}
