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
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.UserHandle
import android.os.UserManager
import android.util.LruCache
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.createBitmap
import com.qingke.desk.hosting.HostLog
import com.qingke.desk.hosting.HostTarget
import com.qingke.desk.hosting.ShellCommandSecurity
import com.qingke.desk.hosting.SlotOrientationRequest
import com.qingke.desk.hosting.VdHostController
import java.lang.reflect.Method
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal const val HOME_APPS_CARD_TAG = "home-apps-card"
internal const val FIXED_TOP_SLOT_COUNT = 4
internal const val PORTRAIT_VISIBLE_SUB_SLOTS = 3

@Immutable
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

@Immutable
internal data class WorkspaceSlotItem(
    val slotId: String,
    val app: InstalledLauncherApp,
)

/**
 * 按需异步图标缓存（按估算 KB 限额的 LruCache + 并发去重），避免冷启动全量解码与滚动期重复解码。
 */
internal object AppIconCache {
    private const val MAX_CACHE_KB = 8 * 1024 // ~8MB 上限（约 170 枚 108x108 ARGB_8888 图标）
    private const val CLONE_BADGE_BG_COLOR = 0xFFF59E0B.toInt()

    private val cache = object : LruCache<String, ImageBitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            val bytes = value.width.toLong() * value.height.toLong() * 4L
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()

    fun get(packageName: String, activityName: String, userId: Int = 0): ImageBitmap? =
        cache.get("$packageName/$activityName@$userId")

    fun invalidatePackage(packageName: String) {
        val prefix = "$packageName/"
        val keys = cache.snapshot().keys.filter { it.startsWith(prefix) }
        keys.forEach { cache.remove(it) }
    }

    fun trimMemory(halfOnly: Boolean = false) {
        if (halfOnly) {
            cache.trimToSize(MAX_CACHE_KB / 2)
        } else {
            cache.evictAll()
        }
    }

    suspend fun load(
        context: Context,
        packageName: String,
        activityName: String,
        userId: Int = 0,
    ): ImageBitmap? {
        val key = "$packageName/$activityName@$userId"
        cache.get(key)?.let { return it }

        val created = CompletableDeferred<ImageBitmap?>()
        val existing = inFlight.putIfAbsent(key, created)
        if (existing != null) {
            return existing.await()
        }

        return try {
            val loaded = withContext(Dispatchers.IO) {
                cache.get(key)?.let { return@withContext it }
                val pm = context.packageManager
                runCatching {
                    val sizePx = 108
                    var drawable: android.graphics.drawable.Drawable? = null
                    var needsCloneBadge = false
                    if (userId != 0) {
                        val userHandle = findUserHandle(context, userId)
                        if (userHandle != null) {
                            val la = context.getSystemService(LauncherApps::class.java)
                            val activityList = la?.getActivityList(packageName, userHandle)
                            val activityInfo = activityList?.firstOrNull {
                                it.componentName.className == activityName
                            } ?: activityList?.firstOrNull()
                            drawable = activityInfo?.getBadgedIcon(0)
                        }
                    }
                    if (drawable == null) {
                        drawable = pm.getActivityIcon(ComponentName(packageName, activityName))
                        needsCloneBadge = userId != 0
                    }
                    val resolvedDrawable = drawable
                    val bitmap = createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                    val canvas = AndroidCanvas(bitmap)
                    resolvedDrawable.setBounds(0, 0, sizePx, sizePx)
                    resolvedDrawable.draw(canvas)
                    if (needsCloneBadge) {
                        drawCloneBadge(canvas, sizePx)
                    }
                    bitmap.asImageBitmap()
                }.getOrNull()
            }
            if (loaded != null) {
                cache.put(key, loaded)
            }
            created.complete(loaded)
            loaded
        } catch (ce: CancellationException) {
            created.cancel(ce)
            throw ce
        } catch (t: Throwable) {
            created.complete(null)
            null
        } finally {
            inFlight.remove(key, created)
        }
    }

    internal fun drawCloneBadge(canvas: AndroidCanvas, sizePx: Int) {
        val r = sizePx * 0.19f
        val cx = sizePx - r - sizePx * 0.04f
        val cy = sizePx - r - sizePx * 0.04f
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CLONE_BADGE_BG_COLOR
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

private val USER_HANDLE_STR_ID_REGEX = Regex("""UserHandle\{(\d+)\}""")
private val userHandleGetIdentifierMethod: Method? by lazy {
    runCatching { UserHandle::class.java.getMethod("getIdentifier") }.getOrNull()
}
private val setLaunchWindowingModeMethod: Method? by lazy {
    runCatching {
        ActivityOptions::class.java.getMethod(
            "setLaunchWindowingMode",
            Int::class.javaPrimitiveType,
        )
    }.getOrNull()
}

internal fun extractUserIdFromHandle(handle: UserHandle): Int {
    val viaReflect = userHandleGetIdentifierMethod?.let { method ->
        runCatching { method.invoke(handle) as? Int }.getOrNull()
    }
    if (viaReflect != null) return viaReflect
    USER_HANDLE_STR_ID_REGEX.find(handle.toString())?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
        return it
    }
    return 0
}

internal fun findUserHandle(context: Context, userId: Int): UserHandle? {
    val um = context.getSystemService(UserManager::class.java) ?: return null
    return um.userProfiles.firstOrNull { extractUserIdFromHandle(it) == userId }
}

/** 为隐藏分身应用（如 ColorOS / 小米 userId=999）合成带右下角橙色「2」角标的 Drawable。 */
internal fun createBadgedCloneDrawable(
    context: Context,
    baseDrawable: Drawable?,
    sizePx: Int = 108,
): Drawable? {
    if (baseDrawable == null) return null
    return runCatching {
        val bitmap = createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        baseDrawable.setBounds(0, 0, sizePx, sizePx)
        baseDrawable.draw(canvas)
        AppIconCache.drawCloneBadge(canvas, sizePx)
        BitmapDrawable(context.resources, bitmap)
    }.getOrDefault(baseDrawable)
}

/** 按隐私应用隐藏名单过滤（精确按 `appKey` 匹配，支持主应用与分身独立隐藏）。 */
internal fun filterVisibleApps(
    apps: List<InstalledLauncherApp>,
    hiddenAppKeys: Set<String>,
): List<InstalledLauncherApp> {
    if (hiddenAppKeys.isEmpty()) return apps
    return apps.filterNot { it.appKey in hiddenAppKeys }
}

/** 按置顶优先列表重排应用（兼容 `appKey` 与 `packageName`）。 */
internal fun sortAppsWithPinnedFirst(
    apps: List<InstalledLauncherApp>,
    pinnedKeys: List<String>,
): List<InstalledLauncherApp> {
    if (pinnedKeys.isEmpty()) return apps
    val pinRank = pinnedKeys.withIndex().associate { it.value to it.index }
    return apps.sortedWith(
        compareBy<InstalledLauncherApp> { pinRank[it.appKey] ?: pinRank[it.packageName] ?: Int.MAX_VALUE }
            .thenByDescending { it.categoryScore }
            .thenBy { it.label }
            .thenBy { it.userId },
    )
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

/**
 * 构造通过 Shell 在原生物理屏（Display #0）启动指定用户（含隐藏分身 userId=999）应用的安全命令。
 */
internal fun buildShellStartUserAppCommand(target: HostTarget): String? {
    if (target.userId < 0) return null
    if (!ShellCommandSecurity.isValidPackageName(target.packageName) ||
        !ShellCommandSecurity.isValidActivityName(target.activityName)
    ) {
        return null
    }
    val componentArg = ShellCommandSecurity.shellSingleQuote("${target.packageName}/${target.activityName}")
    return "/system/bin/am start --user ${target.userId} -n $componentArg"
}

/**
 * 支持隐藏分身（如 ColorOS / 小米 userId=999）的原生主屏启动：
 * - 普通主应用与公开多用户 Profile 直接同步走 [launchOnNativeDisplay]；
 * - 隐藏双开分身（`findUserHandle == null`）在托管 Shell 可用时通过 `am start --user <uid>` 精准拉起分身，
 *   避免误打开主账号应用。
 */
internal suspend fun launchOnNativeDisplayWithShellFallback(
    context: Context,
    target: HostTarget,
    vdController: VdHostController?,
): Boolean {
    if (target.userId != 0 && findUserHandle(context, target.userId) == null) {
        val cmd = buildShellStartUserAppCommand(target)
        if (cmd != null && vdController?.isShellReady() == true) {
            val res = runCatching { vdController.execShellBounded(cmd) }.getOrNull()
            if (res?.isSuccess == true) {
                return true
            }
        }
    }
    return launchOnNativeDisplay(context, target)
}

/**
 * 标准物理主屏（Display #0）原生全屏启动：
 * 用于 Shizuku 断连无感降级、原生屏直出名单（支付/银行/相机）以及弹射回原生屏兜底。
 */
internal fun launchOnNativeDisplay(context: Context, target: HostTarget): Boolean {
    return runCatching {
        val component = ComponentName(target.packageName, target.activityName)
        if (target.userId != 0) {
            val handle = findUserHandle(context, target.userId)
            val la = context.getSystemService(LauncherApps::class.java)
            if (handle != null && la != null) {
                la.startMainActivity(component, handle, null, null)
                return@runCatching true
            }
        }
        val explicit = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            this.component = component
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val startedExplicit = runCatching {
            context.startActivity(explicit)
            true
        }.getOrDefault(false)
        if (startedExplicit) return@runCatching true

        val fallback = context.packageManager.getLaunchIntentForPackage(target.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return@runCatching false
        context.startActivity(fallback)
        true
    }.getOrDefault(false)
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val method = setLaunchWindowingModeMethod
                if (method != null) {
                    runCatching { method.invoke(this, 5) }
                        .onFailure { t ->
                            HostLog.w("launchNativeFreeform setLaunchWindowingMode fallback: ${t.javaClass.simpleName}")
                        }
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
        .filter { com.qingke.desk.hosting.ShellCommandSecurity.isValidPackageName(it) }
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

        // 阶段 C：通过 Shell 探测系统隐藏的双开用户（如 ColorOS / 小米 userId=999），并发限流解析入口 Activity
        if (shellExec != null) {
            val usersOut = runCatching { shellExec("pm list users") }.getOrNull().orEmpty().ifBlank {
                runCatching { shellExec("cmd user list") }.getOrNull().orEmpty()
            }
            val hiddenUserIds = parseSecondaryUserIds(usersOut).filter { it !in probedProfileUserIds }
            val multiple = (probedProfileUserIds.size + hiddenUserIds.size) > 1
            val resolveLimiter = Semaphore(4)
            for (uid in hiddenUserIds) {
                val pkgsOut = runCatching { shellExec("pm list packages -3 --user $uid") }.getOrNull().orEmpty()
                val pkgs = parseThirdPartyPackages(pkgsOut).filter { it != selfPkg }
                val resolvedEntries = coroutineScope {
                    pkgs.map { pkg ->
                        async {
                            val primary = primaryByPackage[pkg]
                            val act = primary?.activityName ?: resolveLimiter.withPermit {
                                val qPkg = com.qingke.desk.hosting.ShellCommandSecurity.shellSingleQuote(pkg)
                                val launcherResolved = runCatching {
                                    shellExec("cmd package resolve-activity --user $uid --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $qPkg")
                                }.getOrNull().orEmpty()
                                parseResolvedActivity(launcherResolved, pkg) ?: run {
                                    val fallbackResolved = runCatching {
                                        shellExec("cmd package resolve-activity --user $uid --brief $qPkg")
                                    }.getOrNull().orEmpty()
                                    parseResolvedActivity(fallbackResolved, pkg)
                                }
                            } ?: return@async null
                            val baseLabel = primary?.label ?: runCatching {
                                val ai = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
                                } else {
                                    @Suppress("DEPRECATION")
                                    pm.getApplicationInfo(pkg, 0)
                                }
                                pm.getApplicationLabel(ai).toString().trim()
                            }.getOrNull().orEmpty().ifEmpty { pkg }
                            val cloneLabel = formatCloneAppLabel(baseLabel, uid, multipleCloneUsers = multiple)
                            Triple(pkg, act, cloneLabel)
                        }
                    }.awaitAll().filterNotNull()
                }
                for ((pkg, act, cloneLabel) in resolvedEntries) {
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

        withContext(Dispatchers.Default) {
            collected.values
                .sortedWith(
                    compareByDescending<InstalledLauncherApp> { it.categoryScore }
                        .thenBy { it.label }
                        .thenBy { it.userId },
                )
                .toList()
        }
    }

private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")

@RequiresApi(Build.VERSION_CODES.Q)
private object HanLatinTransliteratorHolder {
    val instance: android.icu.text.Transliterator? by lazy {
        runCatching {
            android.icu.text.Transliterator.getInstance("Han-Latin; NFD; [:Nonspacing Mark:] Remove; NFC")
        }.getOrNull()
    }
}

internal fun computePinyinIndex(label: String): Triple<Char, String, String> {
    val clean = label.trim()
    if (clean.isEmpty()) return Triple('#', "", "")
    val latin = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            HanLatinTransliteratorHolder.instance?.transliterate(clean)
        }.getOrNull()
    } else {
        null
    } ?: clean

    val fullBuilder = StringBuilder()
    val initialsBuilder = StringBuilder()
    for (token in latin.lowercase(Locale.ROOT).split(NON_ALNUM_REGEX)) {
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

@Immutable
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

/**
 * 精准返回键路由：优先命中用户最后触摸的活跃交互槽位（主窗或 9:16 侧窗），
 * 若最后触摸槽位已不可见/关闭，则依次回退至主窗（非桌面态）→ 侧窗 → null（交由宿主接管）。
 */
internal fun resolveBackTargetSlotId(
    lastTouchedSlotId: String?,
    mainSlotId: String?,
    showingLauncherInMain: Boolean,
    sideSlotId: String?,
    sideVisible: Boolean = true,
): String? {
    val activeMain = if (!showingLauncherInMain) mainSlotId else null
    val activeSide = if (sideVisible) sideSlotId else null
    if (lastTouchedSlotId != null) {
        if (lastTouchedSlotId == activeMain) return activeMain
        if (lastTouchedSlotId == activeSide) return activeSide
    }
    return activeMain ?: activeSide
}

/**
 * 多窗分屏模式下的返回键路由：优先命中最后触摸且仍在当前多窗舞台中活跃的槽位，
 * 否则回退至舞台中首个活跃分格或兜底槽位。
 */
internal fun resolveMultiStageBackTargetSlotId(
    lastTouchedSlotId: String?,
    activeStageSlotIds: List<String>,
    fallbackSlotId: String? = null,
): String? {
    if (lastTouchedSlotId != null && lastTouchedSlotId in activeStageSlotIds) {
        return lastTouchedSlotId
    }
    return activeStageSlotIds.firstOrNull() ?: fallbackSlotId
}

internal const val TOP_SLOT_IDLE_FREEZE_MS = 10_000L

/**
 * 判断顶部非活跃缩略副窗是否满足「闲置自动冻结」条件：
 * 持续无触摸交互超过阈值（默认 10 秒）且未被用户锁定「保持实时刷新」时返回 true。
 */
internal fun shouldFreezeIdleTopSlot(
    autoFreezeEnabled: Boolean,
    isPinnedLive: Boolean,
    isAlreadyFrozen: Boolean,
    isHostForeground: Boolean,
    nowUptimeMs: Long,
    lastActiveUptimeMs: Long,
    idleThresholdMs: Long = TOP_SLOT_IDLE_FREEZE_MS,
): Boolean {
    if (!autoFreezeEnabled || isPinnedLive || isAlreadyFrozen || !isHostForeground) return false
    if (lastActiveUptimeMs <= 0L || idleThresholdMs <= 0L) return false
    return (nowUptimeMs - lastActiveUptimeMs) >= idleThresholdMs
}

@Immutable
internal data class BottomNavBackdropPlan(
    val showFullWidthBackdrop: Boolean = false,
    val showMainBackdrop: Boolean = false,
    val mainAlignEnd: Boolean = false,
    val showSideBackdrop: Boolean = false,
    val sideAlignEnd: Boolean = false,
)

internal fun resolveBottomNavBackdropPlan(
    bottomNavAvoidDp: Float,
    isPortraitLayout: Boolean,
    mainHasLiveApp: Boolean,
    mainFullscreen: Boolean,
    mainIsGame: Boolean,
    portraitMainOnRight: Boolean,
    showLandscapeSide: Boolean,
    sideHasLiveApp: Boolean,
    landscapeMainOnRight: Boolean,
): BottomNavBackdropPlan {
    if (bottomNavAvoidDp <= 0f) return BottomNavBackdropPlan()
    if (mainHasLiveApp && mainFullscreen) {
        return if (mainIsGame) BottomNavBackdropPlan() else BottomNavBackdropPlan(showFullWidthBackdrop = true)
    }
    if (isPortraitLayout) {
        return if (mainHasLiveApp) {
            BottomNavBackdropPlan(showMainBackdrop = true, mainAlignEnd = portraitMainOnRight)
        } else {
            BottomNavBackdropPlan()
        }
    }
    val hasSide = showLandscapeSide && sideHasLiveApp
    if (mainHasLiveApp && hasSide) {
        return BottomNavBackdropPlan(showFullWidthBackdrop = true)
    }
    return BottomNavBackdropPlan(
        showMainBackdrop = mainHasLiveApp,
        mainAlignEnd = showLandscapeSide && landscapeMainOnRight,
        showSideBackdrop = hasSide,
        sideAlignEnd = !landscapeMainOnRight,
    )
}

/**
 * 从缩略采样的 RGBA 像素缓冲区中提取最底行（排除左右边缘圆角/抗锯齿列）的 R/G/B 中位数颜色，
 * 抗底部 Tab 图标、文字与红点干扰，精准还原应用底栏真实原底色。
 */
internal fun computeBottomEdgeMedianColor(
    pixels: IntArray,
    width: Int,
    height: Int,
): Int? {
    if (width <= 0 || height <= 0 || pixels.size < width * height) return null
    val rowOffset = (height - 1) * width
    val margin = (width / 8).coerceAtLeast(if (width >= 4) 1 else 0)
    val startX = margin.coerceAtMost(width - 1)
    val endX = (width - 1 - margin).coerceAtLeast(startX)
    val count = endX - startX + 1
    if (count <= 0) return null

    val rs = IntArray(count)
    val gs = IntArray(count)
    val bs = IntArray(count)
    var valid = 0
    for (x in startX..endX) {
        val px = pixels[rowOffset + x]
        val alpha = (px ushr 24) and 0xFF
        if (alpha < 128) continue
        rs[valid] = (px ushr 16) and 0xFF
        gs[valid] = (px ushr 8) and 0xFF
        bs[valid] = px and 0xFF
        valid++
    }
    if (valid == 0) return null
    rs.sort(0, valid)
    gs.sort(0, valid)
    bs.sort(0, valid)
    val mid = valid / 2
    return (0xFF shl 24) or (rs[mid] shl 16) or (gs[mid] shl 8) or bs[mid]
}

/**
 * 底部小白条底色自适应退避采样间隔计算：
 * - 底色刚发生变化或连续稳定不足 3 帧时维持快速响应 [baseDelayMs]；
 * - 连续稳定后逐级退避至 [maxDelayMs]，显著减少静止阅读/观影时的主线程 GPU 像素读回开销。
 */
internal fun computeNextColorSampleDelayMs(
    colorChanged: Boolean,
    unchangedStreak: Int,
    baseDelayMs: Long,
    maxDelayMs: Long,
): Long {
    val safeBase = baseDelayMs.coerceAtLeast(100L)
    val safeMax = maxDelayMs.coerceAtLeast(safeBase)
    if (colorChanged || unchangedStreak < 3) return safeBase
    if (unchangedStreak < 5) return (safeBase * 2L).coerceAtMost(safeMax)
    return safeMax
}

internal const val COMPACT_LANDSCAPE_HEIGHT_THRESHOLD_DP = 520f

/**
 * 判断当前横屏窗口是否为「直板手机/折叠屏外屏紧凑横屏」（短边高度 < 520dp）：
 * - true：手机横屏，纵向高度宝贵而横向充裕，采用「左侧副窗竖轨 + 中间满高主舞台 + 右侧独立竖屏副窗」三栏布局；
 * - false：平板或折叠屏展开大屏横屏，保持「顶部横排副窗栏 + 下方主舞台 + 侧边独立竖屏副窗」布局。
 */
internal fun isCompactPhoneLandscapeLayout(
    totalWidthDp: Float,
    totalHeightDp: Float,
): Boolean = totalWidthDp > totalHeightDp && totalHeightDp < COMPACT_LANDSCAPE_HEIGHT_THRESHOLD_DP
