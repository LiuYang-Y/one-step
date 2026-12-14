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
private val WINDOW_DISPLAY_HEADER_REGEX = Regex("""Display:\s*mDisplayId\s*=\s*(\d+)""")
private val HIST_RECORD_REGEX = Regex("""\*\s*Hist\s+#\d+""")
private val STATE_FIELD_REGEX = Regex("""(?:^|\s)(?:mState|state)\s*=\s*([A-Z_]+)""")
private val FINISHING_TRUE_REGEX = Regex("""(?:^|\s)(?:mFinishing|finishing)\s*=\s*true\b""")
private val REQUESTED_ORIENTATION_REGEX = Regex("""(?:^|\s)requestedOrientation\s*=\s*([^\s,;\])\}]+)""")
private val OVERRIDE_ORIENTATION_REGEX = Regex("""(?:^|\s)overrideOrientation\s*=\s*([^\s,;\])\}]+)""")
private val M_ORIENTATION_REGEX = Regex("""(?:^|\s)mOrientation\s*=\s*([^\s,;\])\}]+)""")
private val SCREEN_ORIENTATION_REGEX = Regex("""(?:^|\s)screenOrientation\s*=\s*([^\s,;\])\}]+)""")
private val WINDOW_APP_ORIENTATION_REGEX = Regex("""(?:^|\s)mCurrentAppOrientation\s*=\s*([^\s,;\])\}]+)""")
private val WINDOW_LAST_ORIENTATION_REGEX = Regex("""(?:^|\s)mLastOrientation\s*=\s*([^\s,;\])\}]+)""")

/**
 * 将 `dumpsys activity activities` / `dumpsys window displays` 中的方向原始值归类为横屏、竖屏或未指定。
 */
fun classifyRequestedOrientation(rawValue: String): SlotOrientationRequest {
    val clean = rawValue.trim().trimEnd(',', ';', ')', '}', ']').uppercase(java.util.Locale.ROOT)
    if (clean.isEmpty()) return SlotOrientationRequest.UNSPECIFIED
    return when (clean) {
        "SCREEN_ORIENTATION_LANDSCAPE",
        "SCREEN_ORIENTATION_SENSOR_LANDSCAPE",
        "SCREEN_ORIENTATION_REVERSE_LANDSCAPE",
        "SCREEN_ORIENTATION_USER_LANDSCAPE",
        "LANDSCAPE",
        "SENSOR_LANDSCAPE",
        "SENSORLANDSCAPE",
        "REVERSE_LANDSCAPE",
        "REVERSELANDSCAPE",
        "USER_LANDSCAPE",
        "USERLANDSCAPE",
        "0", "6", "8", "11",
        -> SlotOrientationRequest.LANDSCAPE

        "SCREEN_ORIENTATION_PORTRAIT",
        "SCREEN_ORIENTATION_SENSOR_PORTRAIT",
        "SCREEN_ORIENTATION_REVERSE_PORTRAIT",
        "SCREEN_ORIENTATION_USER_PORTRAIT",
        "PORTRAIT",
        "SENSOR_PORTRAIT",
        "SENSORPORTRAIT",
        "REVERSE_PORTRAIT",
        "REVERSEPORTRAIT",
        "USER_PORTRAIT",
        "USERPORTRAIT",
        "1", "7", "9", "12",
        -> SlotOrientationRequest.PORTRAIT

        else -> SlotOrientationRequest.UNSPECIFIED
    }
}

/**
 * 解析 `dumpsys activity activities`（含精简 grep 输出）中每个 `Display #<id>` 顶层前台 Activity 的方向请求。
 *
 * 兼容 Android 11–17 差异：
 * - 支持 `* Hist #0:`（Android 11/12 单空格）与 `* Hist  #0:`（Android 13+ 双空格）；
 * - 支持 `mState=RESUMED` / `state=RESUMED` 与 `mFinishing=true` / `finishing=true`；
 * - 支持 `requestedOrientation=`、`overrideOrientation=`、`mOrientation=`、`screenOrientation=`，
 *   且按 `Hist #` 记录整体聚合，不受方向行与状态行先后顺序影响（Android 11/12 方向行常位于 `mState=` 之前）；
 * - 仅在存在 `RESUMED` 记录时采信；若 Display 出现状态行但全为 `STOPPED`/`PAUSED`（锁屏/后台），不回退以免误降顶。
 */
fun parseDisplayTopOrientationRequests(dumpsysOutput: String): Map<Int, SlotOrientationRequest> {
    if (dumpsysOutput.isBlank()) return emptyMap()
    val resumedResults = HashMap<Int, SlotOrientationRequest>()
    val fallbackResults = HashMap<Int, SlotOrientationRequest>()
    val displaysWithStateLine = HashSet<Int>()

    var currentDisplayId = -1
    var inHistRecord = false
    var recordHasState = false
    var recordResumed = false
    var recordFinishing = false
    var recordOrient: SlotOrientationRequest? = null
    var recordOrientPriority = 0

    fun resetRecord() {
        recordHasState = false
        recordResumed = false
        recordFinishing = false
        recordOrient = null
        recordOrientPriority = 0
    }

    fun flushRecord() {
        if (currentDisplayId < 0 || !inHistRecord) return
        if (recordHasState) {
            displaysWithStateLine.add(currentDisplayId)
        }
        val orient = recordOrient
        if (orient != null) {
            if (recordResumed && !recordFinishing) {
                if (!resumedResults.containsKey(currentDisplayId)) {
                    resumedResults[currentDisplayId] = orient
                }
            } else if (!fallbackResults.containsKey(currentDisplayId)) {
                fallbackResults[currentDisplayId] = orient
            }
        }
        resetRecord()
    }

    fun offerOrientation(raw: String, priority: Int) {
        val classified = classifyRequestedOrientation(raw)
        if (recordOrient == null ||
            priority > recordOrientPriority ||
            (priority == recordOrientPriority && recordOrient == SlotOrientationRequest.UNSPECIFIED && classified != SlotOrientationRequest.UNSPECIFIED)
        ) {
            recordOrient = classified
            recordOrientPriority = priority
        }
    }

    dumpsysOutput.lineSequence().forEach { line ->
        val displayMatch = DISPLAY_HEADER_REGEX.find(line)
        if (displayMatch != null) {
            flushRecord()
            currentDisplayId = displayMatch.groupValues[1].toIntOrNull() ?: -1
            inHistRecord = false
            resetRecord()
            return@forEach
        }
        if (currentDisplayId < 0) return@forEach

        if (HIST_RECORD_REGEX.containsMatchIn(line)) {
            flushRecord()
            inHistRecord = true
            return@forEach
        }

        if (!inHistRecord) return@forEach

        STATE_FIELD_REGEX.find(line)?.let { m ->
            recordHasState = true
            if (m.groupValues[1] == "RESUMED") {
                recordResumed = true
            }
        }
        if (FINISHING_TRUE_REGEX.containsMatchIn(line)) {
            recordFinishing = true
        }

        REQUESTED_ORIENTATION_REGEX.find(line)?.let { offerOrientation(it.groupValues[1], 4) }
        OVERRIDE_ORIENTATION_REGEX.find(line)?.let { offerOrientation(it.groupValues[1], 3) }
        M_ORIENTATION_REGEX.find(line)?.let { offerOrientation(it.groupValues[1], 2) }
        SCREEN_ORIENTATION_REGEX.find(line)?.let { offerOrientation(it.groupValues[1], 1) }
    }
    flushRecord()

    if (fallbackResults.isEmpty()) return resumedResults
    val merged = HashMap<Int, SlotOrientationRequest>(fallbackResults.size + resumedResults.size)
    fallbackResults.forEach { (displayId, orient) ->
        if (!displaysWithStateLine.contains(displayId)) {
            merged[displayId] = orient
        }
    }
    merged.putAll(resumedResults)
    return merged
}

/**
 * 兜底解析 `dumpsys window displays` 中各 `Display: mDisplayId=<id>` 的应用请求方向
 * （`requestedOrientation=` / `overrideOrientation=` / `mCurrentAppOrientation=` / `mLastOrientation=`），
 * 用于部分 Android 11/12 固件在 `dumpsys activity activities` 省略方向字段时的补全。
 */
fun parseWindowDisplaysOrientations(dumpsysWindowDisplaysOutput: String): Map<Int, SlotOrientationRequest> {
    if (dumpsysWindowDisplaysOutput.isBlank()) return emptyMap()
    val results = HashMap<Int, SlotOrientationRequest>()
    val priorities = HashMap<Int, Int>()
    var currentDisplayId = -1

    fun offer(raw: String, priority: Int) {
        if (currentDisplayId < 0) return
        val classified = classifyRequestedOrientation(raw)
        val prev = results[currentDisplayId]
        val prevPrio = priorities[currentDisplayId] ?: 0
        if (prev == null ||
            (classified != SlotOrientationRequest.UNSPECIFIED && (prev == SlotOrientationRequest.UNSPECIFIED || priority > prevPrio)) ||
            (prev == SlotOrientationRequest.UNSPECIFIED && priority > prevPrio)
        ) {
            results[currentDisplayId] = classified
            priorities[currentDisplayId] = priority
        }
    }

    dumpsysWindowDisplaysOutput.lineSequence().forEach { line ->
        val header = WINDOW_DISPLAY_HEADER_REGEX.find(line)
        if (header != null) {
            currentDisplayId = header.groupValues[1].toIntOrNull() ?: -1
            return@forEach
        }
        if (currentDisplayId < 0) return@forEach

        REQUESTED_ORIENTATION_REGEX.find(line)?.let { offer(it.groupValues[1], 4) }
        OVERRIDE_ORIENTATION_REGEX.find(line)?.let { offer(it.groupValues[1], 3) }
        WINDOW_APP_ORIENTATION_REGEX.find(line)?.let { offer(it.groupValues[1], 2) }
        WINDOW_LAST_ORIENTATION_REGEX.find(line)?.let { offer(it.groupValues[1], 1) }
    }
    return results
}

internal data class HostedHomeHijackMatch(
    val displayId: Int,
    val packageName: String?,
    val uid: Int,
    val eventEpochMs: Long,
)

private val EPOCH_LINE_PREFIX_REGEX = Regex("""^\s*(\d+)\.(\d{3})\s+""")
private val START_FROM_UID_PKG_REGEX = Regex("""from\s+uid\s+(\d+)\s+\(([A-Za-z0-9._]+)\)""")
private val START_FROM_UID_ONLY_REGEX = Regex("""from\s+uid\s+(\d+)\b""")
private val START_CALLING_UID_REGEX = Regex("""mCallingUid=(\d+)\b""")

/**
 * 解析 `logcat -b system -d -v epoch -s ActivityTaskManager:I ActivityManager:I` 输出，
 * 精准识别是否在最近 [maxAgeMs] 内有托管在虚拟屏中的第三方应用主动发起
 * `ACTION_MAIN + CATEGORY_HOME`（例如抖音、红果短剧等在首页连按两次返回键时劫持系统桌面）。
 *
 * 与用户主动上滑回桌面（发起方为 `uid 1000` / `com.android.systemui` / `com.android.launcher`）
 * 具有 100% 确定性区分，且通过 [lastHandledEpochMs] 保证每条系统日志最多消费一次。
 */
internal fun parseRecentHostedHomeHijack(
    logcatOutput: String,
    hostedPackages: Map<String, Int>,
    hostedUids: Map<Int, Int>,
    nowEpochMs: Long,
    lastHandledEpochMs: Long,
    maxAgeMs: Long = 2500L,
): HostedHomeHijackMatch? {
    if (logcatOutput.isBlank() || (hostedPackages.isEmpty() && hostedUids.isEmpty())) return null
    val lines = logcatOutput.lineSequence().toList()
    for (i in lines.lastIndex downTo 0) {
        val line = lines[i]
        if (!line.contains("START u") || !line.contains("android.intent.category.HOME")) continue
        val tsMatch = EPOCH_LINE_PREFIX_REGEX.find(line) ?: continue
        val sec = tsMatch.groupValues[1].toLongOrNull() ?: continue
        val ms = tsMatch.groupValues[2].toLongOrNull() ?: continue
        val eventEpochMs = sec * 1000L + ms
        if (eventEpochMs <= lastHandledEpochMs) continue
        val ageMs = nowEpochMs - eventEpochMs
        if (ageMs < -1000L || ageMs > maxAgeMs) continue

        val uidPkgMatch = START_FROM_UID_PKG_REGEX.find(line)
        val uid = uidPkgMatch?.groupValues?.get(1)?.toIntOrNull()
            ?: START_FROM_UID_ONLY_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()
            ?: START_CALLING_UID_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()
            ?: -1
        val pkg = uidPkgMatch?.groupValues?.get(2)

        val pkgDisplayId = pkg?.let { hostedPackages[it] }
        val uidDisplayId = if (uid >= 10000) hostedUids[uid] else null
        val matchedDisplayId = when {
            pkgDisplayId != null && pkgDisplayId > 0 -> pkgDisplayId
            uidDisplayId != null && uidDisplayId > 0 -> uidDisplayId
            else -> -1
        }
        if (matchedDisplayId > 0) {
            return HostedHomeHijackMatch(
                displayId = matchedDisplayId,
                packageName = pkg,
                uid = uid,
                eventEpochMs = eventEpochMs,
            )
        }
    }
    return null
}

internal const val ACTIVITY_TYPE_HOME_VALUE = 2

internal fun isSystemHomeTask(
    packageName: String,
    activityType: Int,
    hostAppPackage: String,
    hostedPackages: Set<String>,
): Boolean {
    if (packageName == hostAppPackage || hostedPackages.contains(packageName)) return false
    if (activityType == ACTIVITY_TYPE_HOME_VALUE) return true
    val lower = packageName.lowercase()
    return lower.contains("launcher") || lower.endsWith(".home") || lower.contains(".home.")
}

internal fun isBackTriggeredHostedHomeHijack(
    backDisplayId: Int,
    activeVirtualDisplayIds: Set<Int>,
    elapsedSinceBackUptimeMs: Long,
    topTaskPackageName: String?,
    topTaskActivityType: Int,
    deskIndexInDisplay0: Int,
    hostAppPackage: String,
    hostedPackages: Set<String>,
    maxWindowMs: Long = 650L,
): Boolean {
    if (backDisplayId <= 0 || !activeVirtualDisplayIds.contains(backDisplayId)) return false
    if (elapsedSinceBackUptimeMs !in 0L..maxWindowMs) return false
    if (deskIndexInDisplay0 != 1) return false
    val topPkg = topTaskPackageName ?: return false
    return isSystemHomeTask(
        packageName = topPkg,
        activityType = topTaskActivityType,
        hostAppPackage = hostAppPackage,
        hostedPackages = hostedPackages,
    )
}
