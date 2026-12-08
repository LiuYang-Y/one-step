package com.qingke.desk.shell

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.UserHandle
import android.os.UserManager
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.createBitmap
import com.qingke.desk.hosting.HostTarget
import com.qingke.desk.hosting.SlotOrientationRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val HOME_APPS_CARD_TAG = "home-apps-card"
internal const val FIXED_TOP_SLOT_COUNT = 4
internal const val PORTRAIT_VISIBLE_SUB_SLOTS = 3
internal const val KEYCODE_BACK = 4

data class InstalledLauncherApp(
    val packageName: String,
    val activityName: String,
    val label: String,
    val categoryScore: Int,
    val indexChar: Char = '#',
    val pinyinFull: String = "",
    val pinyinInitials: String = "",
    val userId: Int = 0,
) {
    val isClone: Boolean get() = userId != 0

    val appKey: String get() = if (userId == 0) packageName else "$packageName@$userId"

    val uniqueUiKey: String get() = "$packageName/$activityName@$userId"

    fun toHostTarget(): HostTarget = HostTarget(
        packageName = packageName,
        activityName = activityName,
        label = label,
        userId = userId,
    )

    fun serialize(): String = if (userId == 0) {
        "$packageName|$activityName|$label"
    } else {
        "$packageName|$activityName|$label|$userId"
    }
}

internal data class WorkspaceSlotItem(
    val slotId: String,
    val app: InstalledLauncherApp,
)

/**
 * 按需异步图标缓存（LruCache），避免冷启动时一次性把所有已安装应用图标解码进内存。
 */
internal object AppIconCache {
    private val cache = object : LruCache<String, ImageBitmap>(120) {}

    fun get(packageName: String, activityName: String, userId: Int = 0): ImageBitmap? =
        cache.get("$packageName/$activityName@$userId")

    fun invalidatePackage(packageName: String) {
        val prefix = "$packageName/"
        val keys = cache.snapshot().keys.filter { it.startsWith(prefix) }
        keys.forEach { cache.remove(it) }
    }

    suspend fun load(
        context: Context,
        packageName: String,
        activityName: String,
        userId: Int = 0,
    ): ImageBitmap? {
        val key = "$packageName/$activityName@$userId"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            cache.get(key)?.let { return@withContext it }
            val pm = context.packageManager
            val bmp = runCatching {
                val sizePx = 108
                val bitmap = createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val canvas = AndroidCanvas(bitmap)
                var drawn = false
                if (userId != 0) {
                    val userHandle = findUserHandle(context, userId)
                    if (userHandle != null) {
                        val la = context.getSystemService(LauncherApps::class.java)
                        val activityInfo = la?.getActivityList(packageName, userHandle)?.firstOrNull {
                            it.componentName.className == activityName
                        } ?: la?.getActivityList(packageName, userHandle)?.firstOrNull()
                        val badged = activityInfo?.getBadgedIcon(0)
                        if (badged != null) {
                            badged.setBounds(0, 0, sizePx, sizePx)
                            badged.draw(canvas)
                            drawn = true
                        }
                    }
                }
                if (!drawn) {
                    val drawable = pm.getActivityIcon(ComponentName(packageName, activityName))
                    drawable.setBounds(0, 0, sizePx, sizePx)
                    drawable.draw(canvas)
                    if (userId != 0) {
                        drawCloneBadge(canvas, sizePx)
                    }
                }
                bitmap.asImageBitmap()
            }.getOrNull()
            if (bmp != null) {
                cache.put(key, bmp)
            }
            bmp
        }
    }

    private fun drawCloneBadge(canvas: AndroidCanvas, sizePx: Int) {
        val r = sizePx * 0.19f
        val cx = sizePx - r - sizePx * 0.04f
        val cy = sizePx - r - sizePx * 0.04f
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#F59E0B")
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = sizePx * 0.032f
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = r * 1.15f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        canvas.drawCircle(cx, cy, r, bgPaint)
        canvas.drawCircle(cx, cy, r, strokePaint)
        val fm = textPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText("2", cx, textY, textPaint)
    }
}

internal fun extractUserIdFromHandle(handle: UserHandle): Int {
    return runCatching {
        val m = UserHandle::class.java.getMethod("getIdentifier")
        (m.invoke(handle) as? Int) ?: 0
    }.getOrElse {
        handle.hashCode()
    }
}

private fun findUserHandle(context: Context, userId: Int): UserHandle? {
    val um = context.getSystemService(UserManager::class.java) ?: return null
    return um.userProfiles.firstOrNull { extractUserIdFromHandle(it) == userId }
}

@Composable
internal fun rememberAppIcon(
    packageName: String,
    activityName: String,
    userId: Int = 0,
): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    val icon by produceState<ImageBitmap?>(
        initialValue = AppIconCache.get(packageName, activityName, userId),
        packageName,
        activityName,
        userId,
    ) {
        val cached = AppIconCache.get(packageName, activityName, userId)
        value = cached ?: AppIconCache.load(context, packageName, activityName, userId)
    }
    return icon
}

internal fun launchNativeFreeform(context: Context, target: HostTarget): Boolean {
    return runCatching {
        val dm = context.resources.displayMetrics
        val w = (dm.widthPixels * 0.44f).toInt().coerceAtLeast(520)
        val h = (dm.heightPixels * 0.82f).toInt().coerceAtLeast(480)
        val left = (dm.widthPixels - w) / 2
        val top = (dm.heightPixels - h) / 2
        val launchRect = Rect(left, top, left + w, top + h)
        val options = ActivityOptions.makeBasic().apply {
            setLaunchBounds(launchRect)
            if (Build.VERSION.SDK_INT >= 28) {
                runCatching {
                    val m = ActivityOptions::class.java.getMethod(
                        "setLaunchWindowingMode",
                        Int::class.javaPrimitiveType,
                    )
                    m.invoke(this, 5)
                }
            }
        }
        val component = ComponentName(target.packageName, target.activityName)
        if (target.userId != 0) {
            val handle = findUserHandle(context, target.userId)
            val la = context.getSystemService(LauncherApps::class.java)
            if (handle != null && la != null) {
                la.startMainActivity(component, handle, launchRect, options.toBundle())
                return@runCatching true
            }
        }
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            this.component = component
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        }
        context.startActivity(intent, options.toBundle())
        true
    }.getOrDefault(false)
}

private val USER_INFO_REGEX = Regex("""UserInfo\{(\d+):([^}]*)\}""")

internal fun parseSecondaryUserIds(pmListUsersOutput: String): List<Int> {
    if (pmListUsersOutput.isBlank()) return emptyList()
    return USER_INFO_REGEX.findAll(pmListUsersOutput)
        .mapNotNull { m ->
            val id = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val meta = m.groupValues[2]
            if (id <= 0 || meta.contains("DISABLED", ignoreCase = true)) null else id
        }
        .distinct()
        .sorted()
        .toList()
}

internal fun parseThirdPartyPackages(pmListPackagesOutput: String): List<String> {
    if (pmListPackagesOutput.isBlank()) return emptyList()
    return pmListPackagesOutput.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("package:") }
        .map { it.removePrefix("package:").trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()
}

internal fun parseResolvedActivity(resolveOutput: String, fallbackPackage: String): String? {
    val lines = resolveOutput.lineSequence()
        .map { it.trim() }
        .filter { it.contains('/') }
        .toList()
    val raw = lines.lastOrNull() ?: return null
    val slashIdx = raw.indexOf('/')
    if (slashIdx <= 0 || slashIdx >= raw.lastIndex) return null
    val pkg = raw.substring(0, slashIdx).trim().ifEmpty { fallbackPackage }
    val act = raw.substring(slashIdx + 1).trim()
    if (act.isEmpty()) return null
    return if (act.startsWith(".")) "$pkg$act" else act
}

internal fun formatCloneAppLabel(
    baseLabel: String,
    userId: Int,
    multipleCloneUsers: Boolean = false,
): String {
    if (baseLabel.contains("双开") || baseLabel.contains("分身")) return baseLabel
    return if (multipleCloneUsers) {
        "$baseLabel (双开·u$userId)"
    } else {
        "$baseLabel (双开)"
    }
}

internal suspend fun loadInstalledApps(
    context: Context,
    shellExec: (suspend (String) -> String?)? = null,
): List<InstalledLauncherApp> =
    withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(query, 0)
            }
        }.getOrDefault(emptyList())

        val preferredOrder = mapOf(
            "com.autonavi.minimap" to 100,
            "com.tencent.qqmusic" to 98,
            "com.netease.cloudmusic" to 96,
            "tv.danmaku.bili" to 94,
            "com.ss.android.ugc.aweme" to 93,
            "com.tencent.mm" to 92,
            "com.xingin.xhs" to 91,
            "com.ximalaya.ting.android" to 90,
            "com.luna.music" to 89,
            "com.baidu.BaiduMap" to 88,
            "com.kugou.android" to 86,
            "com.android.settings" to 80,
        )

        val primaryApps = resolveInfos
            .asSequence()
            .filter { it.activityInfo?.packageName != null && it.activityInfo.packageName != selfPkg }
            .distinctBy { "${it.activityInfo.packageName}/${it.activityInfo.name}" }
            .map { info ->
                val pkg = info.activityInfo.packageName
                val act = info.activityInfo.name
                val label = runCatching { info.loadLabel(pm).toString().trim() }
                    .getOrDefault(pkg)
                    .ifEmpty { pkg }
                val (idxChar, pyFull, pyInitials) = computePinyinIndex(label)
                InstalledLauncherApp(
                    packageName = pkg,
                    activityName = act,
                    label = label,
                    categoryScore = preferredOrder[pkg] ?: 10,
                    indexChar = idxChar,
                    pinyinFull = pyFull,
                    pinyinInitials = pyInitials,
                    userId = 0,
                )
            }
            .toList()

        val primaryByPackage = primaryApps.associateBy { it.packageName }
        val collected = LinkedHashMap<String, InstalledLauncherApp>()
        for (app in primaryApps) {
            collected[app.uniqueUiKey] = app
        }

        // 阶段 B：标准多用户 Profile（Work Profile / 公开分身用户）
        val probedProfileUserIds = mutableSetOf<Int>()
        val um = context.getSystemService(UserManager::class.java)
        val la = context.getSystemService(LauncherApps::class.java)
        val secondaryProfiles = um?.userProfiles?.filter { extractUserIdFromHandle(it) != 0 }.orEmpty()
        val secondaryProfileIds = secondaryProfiles.map { extractUserIdFromHandle(it) }.distinct()
        if (la != null && secondaryProfiles.isNotEmpty()) {
            val multiple = secondaryProfileIds.size > 1
            for (profile in secondaryProfiles) {
                val uid = extractUserIdFromHandle(profile)
                if (uid == 0) continue
                probedProfileUserIds.add(uid)
                val activities = runCatching { la.getActivityList(null, profile) }.getOrDefault(emptyList())
                for (lai in activities) {
                    val pkg = lai.applicationInfo.packageName ?: continue
                    if (pkg == selfPkg) continue
                    val act = lai.componentName.className
                    val rawLabel = lai.label?.toString()?.trim().orEmpty().ifEmpty {
                        primaryByPackage[pkg]?.label ?: pkg
                    }
                    val cloneLabel = formatCloneAppLabel(rawLabel, uid, multipleCloneUsers = multiple)
                    val (idxChar, pyFull, pyInitials) = computePinyinIndex(cloneLabel)
                    val item = InstalledLauncherApp(
                        packageName = pkg,
                        activityName = act,
                        label = cloneLabel,
                        categoryScore = preferredOrder[pkg] ?: 10,
                        indexChar = idxChar,
                        pinyinFull = pyFull,
                        pinyinInitials = pyInitials,
                        userId = uid,
                    )
                    collected.putIfAbsent(item.uniqueUiKey, item)
                }
            }
        }

        // 阶段 C：通过 Shell 探测系统隐藏的双开用户（如 ColorOS / 小米 userId=999）
        if (shellExec != null) {
            val usersOut = runCatching { shellExec("pm list users") }.getOrNull().orEmpty()
            val hiddenUserIds = parseSecondaryUserIds(usersOut).filter { it !in probedProfileUserIds }
            val multiple = (probedProfileUserIds.size + hiddenUserIds.size) > 1
            for (uid in hiddenUserIds) {
                val pkgsOut = runCatching { shellExec("pm list packages -3 --user $uid") }.getOrNull().orEmpty()
                val pkgs = parseThirdPartyPackages(pkgsOut)
                for (pkg in pkgs) {
                    if (pkg == selfPkg) continue
                    val primary = primaryByPackage[pkg]
                    val act = primary?.activityName ?: run {
                        val resolvedOut = runCatching {
                            shellExec("cmd package resolve-activity --user $uid --brief $pkg")
                        }.getOrNull().orEmpty()
                        parseResolvedActivity(resolvedOut, pkg)
                    } ?: continue
                    val baseLabel = primary?.label ?: pkg
                    val cloneLabel = formatCloneAppLabel(baseLabel, uid, multipleCloneUsers = multiple)
                    val (idxChar, pyFull, pyInitials) = computePinyinIndex(cloneLabel)
                    val item = InstalledLauncherApp(
                        packageName = pkg,
                        activityName = act,
                        label = cloneLabel,
                        categoryScore = preferredOrder[pkg] ?: 10,
                        indexChar = idxChar,
                        pinyinFull = pyFull,
                        pinyinInitials = pyInitials,
                        userId = uid,
                    )
                    collected.putIfAbsent(item.uniqueUiKey, item)
                }
            }
        }

        collected.values
            .sortedWith(
                compareByDescending<InstalledLauncherApp> { it.categoryScore }
                    .thenBy { it.label }
                    .thenBy { it.userId },
            )
            .toList()
    }

private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")

private val hanLatinTransliterator: Any? by lazy {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            android.icu.text.Transliterator.getInstance("Han-Latin; NFD; [:Nonspacing Mark:] Remove; NFC")
        }.getOrNull()
    } else {
        null
    }
}

internal fun computePinyinIndex(label: String): Triple<Char, String, String> {
    val clean = label.trim()
    if (clean.isEmpty()) return Triple('#', "", "")
    val latin = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            (hanLatinTransliterator as? android.icu.text.Transliterator)?.transliterate(clean)
        }.getOrNull()
    } else {
        null
    } ?: clean

    val fullBuilder = StringBuilder()
    val initialsBuilder = StringBuilder()
    for (token in latin.lowercase().split(NON_ALNUM_REGEX)) {
        if (token.isNotEmpty()) {
            fullBuilder.append(token)
            initialsBuilder.append(token[0])
        }
    }
    val pyFull = fullBuilder.toString()
    val pyInitials = initialsBuilder.toString()
    val firstAlpha = pyFull.firstOrNull { it in 'a'..'z' }?.uppercaseChar() ?: '#'
    return Triple(firstAlpha, pyFull, pyInitials)
}

internal fun resolveActiveInputTarget(
    currentTarget: WorkspaceSlotItem?,
    mainSlot: WorkspaceSlotItem?,
    showingLauncherInMain: Boolean,
    sideSlot: WorkspaceSlotItem?,
): WorkspaceSlotItem? {
    val target = currentTarget ?: return null
    if (!showingLauncherInMain && mainSlot?.slotId == target.slotId) {
        return mainSlot
    }
    if (sideSlot?.slotId == target.slotId) {
        return sideSlot
    }
    return null
}

internal data class PortraitCinemaMetrics(
    val topMediaBarHeightDp: Float,
    val topMediaVideoHeightDp: Float,
    val topMediaTotalHeightDp: Float,
    val bottomHeightDp: Float,
    val sideRailWidthDp: Float,
    val mainStageWidthDp: Float,
)

internal fun computePortraitCinemaMetrics(
    effectiveWidthDp: Float,
    bodyHeightDp: Float,
    gapDp: Float,
    mediaCollapsed: Boolean,
    mediaBarHeightDp: Float = 0f,
    collapsedBarHeightDp: Float = 28f,
): PortraitCinemaMetrics {
    val safeW = effectiveWidthDp.coerceAtLeast(240f)
    val safeH = bodyHeightDp.coerceAtLeast(200f)
    val maxVideoH = (safeH * 0.42f).coerceAtLeast(120f)
    val topVideoH = if (mediaCollapsed) 0f else (safeW * 9f / 16f).coerceIn(110f, maxVideoH)
    val topTotalH = if (mediaCollapsed) collapsedBarHeightDp else (mediaBarHeightDp + topVideoH)
    val bottomH = (safeH - topTotalH - gapDp).coerceAtLeast(160f)
    val sideW = (safeW * 0.25f).coerceIn(76f, 132f)
    val mainW = (safeW - sideW - gapDp).coerceAtLeast(160f)
    return PortraitCinemaMetrics(
        topMediaBarHeightDp = mediaBarHeightDp,
        topMediaVideoHeightDp = topVideoH,
        topMediaTotalHeightDp = topTotalH,
        bottomHeightDp = bottomH,
        sideRailWidthDp = sideW,
        mainStageWidthDp = mainW,
    )
}

internal sealed interface AutoMediaOrientationAction {
    data object None : AutoMediaOrientationAction
    data class PromoteMainToTopMedia(val slotId: String) : AutoMediaOrientationAction
    data class DemoteTopMediaToMainAndCollapse(val slotId: String) : AutoMediaOrientationAction
}

internal fun shouldSendBackBeforeDemote(
    currentOrientation: SlotOrientationRequest,
    initiatedByManualReturn: Boolean,
): Boolean = initiatedByManualReturn && currentOrientation == SlotOrientationRequest.LANDSCAPE

internal fun evaluateAutoMediaOrientationAction(
    enabled: Boolean,
    isPortraitLayout: Boolean,
    showingLauncherInMain: Boolean,
    mainFullscreen: Boolean,
    mainSlotId: String?,
    mainOrientation: SlotOrientationRequest,
    previousMainOrientation: SlotOrientationRequest,
    topMediaSlotId: String?,
    topMediaOrientation: SlotOrientationRequest,
    autoPromotedMediaSlotId: String?,
    nowMs: Long,
    promoteCooldownUntilMs: Long,
    demoteCooldownUntilMs: Long,
    isTransitioning: Boolean = false,
): AutoMediaOrientationAction {
    if (!enabled || !isPortraitLayout || isTransitioning) return AutoMediaOrientationAction.None

    if (topMediaSlotId != null &&
        topMediaSlotId == autoPromotedMediaSlotId &&
        nowMs >= promoteCooldownUntilMs &&
        topMediaOrientation != SlotOrientationRequest.LANDSCAPE
    ) {
        return AutoMediaOrientationAction.DemoteTopMediaToMainAndCollapse(topMediaSlotId)
    }

    if (!showingLauncherInMain &&
        !mainFullscreen &&
        mainSlotId != null &&
        nowMs >= demoteCooldownUntilMs &&
        mainOrientation == SlotOrientationRequest.LANDSCAPE &&
        previousMainOrientation != SlotOrientationRequest.LANDSCAPE
    ) {
        return AutoMediaOrientationAction.PromoteMainToTopMedia(mainSlotId)
    }

    return AutoMediaOrientationAction.None
}

internal fun compactSubSlots(
    slots: List<WorkspaceSlotItem?>,
    minSize: Int = FIXED_TOP_SLOT_COUNT,
    infiniteWindows: Boolean,
): List<WorkspaceSlotItem?> {
    val nonNulls = slots.filterNotNull()
    val targetSize = if (infiniteWindows) maxOf(minSize, nonNulls.size) else minSize
    return List(targetSize) { idx -> nonNulls.getOrNull(idx) }
}
