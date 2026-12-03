package com.qingke.desk.shell

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Rect
import android.os.Build
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.createBitmap
import com.qingke.desk.hosting.HostTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val HOME_APPS_CARD_TAG = "home-apps-card"
internal const val FIXED_TOP_SLOT_COUNT = 4
internal const val KEYCODE_BACK = 4

data class InstalledLauncherApp(
    val packageName: String,
    val activityName: String,
    val label: String,
    val categoryScore: Int,
    val indexChar: Char = '#',
    val pinyinFull: String = "",
    val pinyinInitials: String = "",
) {
    fun toHostTarget(): HostTarget = HostTarget(
        packageName = packageName,
        activityName = activityName,
        label = label,
    )

    fun serialize(): String = "$packageName|$activityName|$label"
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

    fun get(packageName: String, activityName: String): ImageBitmap? =
        cache.get("$packageName/$activityName")

    fun invalidatePackage(packageName: String) {
        val prefix = "$packageName/"
        val keys = cache.snapshot().keys.filter { it.startsWith(prefix) }
        keys.forEach { cache.remove(it) }
    }

    suspend fun load(
        context: Context,
        packageName: String,
        activityName: String,
    ): ImageBitmap? {
        val key = "$packageName/$activityName"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            cache.get(key)?.let { return@withContext it }
            val pm = context.packageManager
            val bmp = runCatching {
                val drawable = pm.getActivityIcon(ComponentName(packageName, activityName))
                val sizePx = 108
                val bitmap = createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val canvas = AndroidCanvas(bitmap)
                drawable.setBounds(0, 0, sizePx, sizePx)
                drawable.draw(canvas)
                bitmap.asImageBitmap()
            }.getOrNull()
            if (bmp != null) {
                cache.put(key, bmp)
            }
            bmp
        }
    }
}

@Composable
internal fun rememberAppIcon(packageName: String, activityName: String): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    val cached = AppIconCache.get(packageName, activityName)
    val icon by produceState<ImageBitmap?>(initialValue = cached, packageName, activityName) {
        if (value == null) {
            value = AppIconCache.load(context, packageName, activityName)
        }
    }
    return icon
}

internal fun launchNativeFreeform(context: Context, target: HostTarget): Boolean {
    return runCatching {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = ComponentName(target.packageName, target.activityName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        }
        val dm = context.resources.displayMetrics
        val w = (dm.widthPixels * 0.44f).toInt().coerceAtLeast(520)
        val h = (dm.heightPixels * 0.82f).toInt().coerceAtLeast(480)
        val left = (dm.widthPixels - w) / 2
        val top = (dm.heightPixels - h) / 2
        val options = ActivityOptions.makeBasic().apply {
            setLaunchBounds(Rect(left, top, left + w, top + h))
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
        context.startActivity(intent, options.toBundle())
        true
    }.getOrDefault(false)
}

internal fun launchFullscreenDirect(
    context: Context,
    target: HostTarget,
    onMessage: ((String) -> Unit)?,
) {
    val ok = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = ComponentName(target.packageName, target.activityName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
    if (!ok) {
        onMessage?.invoke("无法打开 ${target.label}")
    }
}

internal suspend fun loadInstalledApps(context: Context): List<InstalledLauncherApp> =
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

        resolveInfos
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
                )
            }
            .sortedWith(
                compareByDescending<InstalledLauncherApp> { it.categoryScore }
                    .thenBy { it.label },
            )
            .toList()
    }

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
    for (token in latin.lowercase().split(Regex("[^a-z0-9]+"))) {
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
