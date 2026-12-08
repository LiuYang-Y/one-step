package com.qingke.desk.hosting

/**
 * 虚拟屏顶层 Activity 当前请求的方向类别。
 */
enum class SlotOrientationRequest {
    UNSPECIFIED,
    PORTRAIT,
    LANDSCAPE,
}

private val DISPLAY_HEADER_REGEX = Regex("""Display\s+#(\d+)""")
private val HIST_RECORD_REGEX = Regex("""\*\s*Hist\s+#\d+""")
private val REQUESTED_ORIENTATION_REGEX = Regex("""requestedOrientation\s*=\s*([^\s)]+)""")

/**
 * 将 `dumpsys activity activities` 中的 `requestedOrientation` 原始值归类为横屏、竖屏或未指定。
 */
fun classifyRequestedOrientation(rawValue: String): SlotOrientationRequest {
    val clean = rawValue.trim()
    if (clean.isEmpty()) return SlotOrientationRequest.UNSPECIFIED
    return when (clean) {
        "SCREEN_ORIENTATION_LANDSCAPE",
        "SCREEN_ORIENTATION_SENSOR_LANDSCAPE",
        "SCREEN_ORIENTATION_REVERSE_LANDSCAPE",
        "SCREEN_ORIENTATION_USER_LANDSCAPE",
        "0", "6", "8", "11",
        -> SlotOrientationRequest.LANDSCAPE

        "SCREEN_ORIENTATION_PORTRAIT",
        "SCREEN_ORIENTATION_SENSOR_PORTRAIT",
        "SCREEN_ORIENTATION_REVERSE_PORTRAIT",
        "SCREEN_ORIENTATION_USER_PORTRAIT",
        "1", "7", "9", "12",
        -> SlotOrientationRequest.PORTRAIT

        else -> SlotOrientationRequest.UNSPECIFIED
    }
}

/**
 * 解析 `dumpsys activity activities`（含精简 grep 输出）中每个 `Display #<id>` 顶层前台 Activity 的方向请求。
 *
 * 优先采用同一 Display 下首个 `state=RESUMED`（且非 `finishing=true`）记录的 `requestedOrientation`；
 * 若精简输出中缺失 `state=` 行，则回退为该 Display 下首次出现的 `requestedOrientation`。
 */
fun parseDisplayTopOrientationRequests(dumpsysOutput: String): Map<Int, SlotOrientationRequest> {
    if (dumpsysOutput.isBlank()) return emptyMap()
    val resumedResults = HashMap<Int, SlotOrientationRequest>()
    val fallbackResults = HashMap<Int, SlotOrientationRequest>()

    var currentDisplayId = -1
    var currentRecordResumed = false

    dumpsysOutput.lineSequence().forEach { line ->
        val displayMatch = DISPLAY_HEADER_REGEX.find(line)
        if (displayMatch != null) {
            currentDisplayId = displayMatch.groupValues[1].toIntOrNull() ?: -1
            currentRecordResumed = false
            return@forEach
        }
        if (currentDisplayId < 0) return@forEach

        if (HIST_RECORD_REGEX.containsMatchIn(line)) {
            currentRecordResumed = false
            return@forEach
        }

        if (line.contains("state=RESUMED") && !line.contains("finishing=true")) {
            currentRecordResumed = true
        }

        val orientMatch = REQUESTED_ORIENTATION_REGEX.find(line)
        if (orientMatch != null) {
            val classified = classifyRequestedOrientation(orientMatch.groupValues[1])
            if (currentRecordResumed) {
                if (!resumedResults.containsKey(currentDisplayId)) {
                    resumedResults[currentDisplayId] = classified
                }
            } else if (!fallbackResults.containsKey(currentDisplayId)) {
                fallbackResults[currentDisplayId] = classified
            }
        }
    }

    if (fallbackResults.isEmpty()) return resumedResults
    val merged = HashMap<Int, SlotOrientationRequest>(fallbackResults.size + resumedResults.size)
    merged.putAll(fallbackResults)
    merged.putAll(resumedResults)
    return merged
}
