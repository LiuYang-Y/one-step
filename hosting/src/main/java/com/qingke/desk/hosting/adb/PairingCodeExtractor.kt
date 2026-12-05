package com.qingke.desk.hosting.adb

/**
 * 从系统「使用配对码配对设备」弹窗的无障碍节点文本中提取 6 位配对码与端口。
 */
data class ExtractedPairing(
    val code: String,
    val port: Int?,
    val host: String? = null,
)

object PairingCodeExtractor {

    private val KEYWORDS = listOf(
        "配对码",
        "配对设备",
        "与设备配对",
        "无线调试",
        "wlan 配对码",
        "wi-fi pairing code",
        "pairing code",
        "pair device",
        "pair with device",
        "ip 地址",
        "ip address",
        "端口号",
    )

    private val IPV4_PORT_REGEX = Regex("""((?:\d{1,3}\.){3}\d{1,3}):(\d{4,5})""")
    private val IPV6_PORT_REGEX = Regex("""\[([0-9a-fA-F:]+(?:%[^]]+)?)\]:(\d{4,5})""")
    private val SIX_DIGITS_EXACT = Regex("""^\d{6}$""")
    private val SIX_DIGITS_BOUNDED = Regex("""(?<!\d)\d{6}(?!\d)""")
    private val COMPACT_SEPARATOR_REGEX = Regex("""[\s-]+""")

    fun extract(texts: List<String>): ExtractedPairing? {
        if (texts.isEmpty()) return null
        val joined = texts.joinToString("\n")
        val hasContextKeyword = KEYWORDS.any { joined.contains(it, ignoreCase = true) }
        if (!hasContextKeyword) return null

        var port: Int? = null
        var host: String? = null
        for (text in texts) {
            val v4 = IPV4_PORT_REGEX.find(text)
            if (v4 != null) {
                val candidate = v4.groupValues[2].toIntOrNull()
                if (candidate != null && candidate in 1024..65535) {
                    host = v4.groupValues[1]
                    port = candidate
                    break
                }
            }
            val v6 = IPV6_PORT_REGEX.find(text)
            if (v6 != null) {
                val candidate = v6.groupValues[2].toIntOrNull()
                if (candidate != null && candidate in 1024..65535) {
                    host = v6.groupValues[1].substringBefore('%')
                    port = candidate
                    break
                }
            }
        }

        // 优先匹配独立成块的 6 位数字（系统弹窗里的配对码通常单独在一个 TextView 中）
        for (text in texts) {
            val compact = text.replace(COMPACT_SEPARATOR_REGEX, "")
            if (SIX_DIGITS_EXACT.matches(compact)) {
                return ExtractedPairing(code = compact, port = port, host = host)
            }
        }

        // 兜底：在非 IP:Port 片段中查找独立 6 位数字
        for (text in texts) {
            if (IPV4_PORT_REGEX.containsMatchIn(text) || IPV6_PORT_REGEX.containsMatchIn(text)) continue
            val match = SIX_DIGITS_BOUNDED.find(text)
            if (match != null) {
                return ExtractedPairing(code = match.value, port = port, host = host)
            }
        }

        return null
    }
}
