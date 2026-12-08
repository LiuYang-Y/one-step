package com.qingke.desk.shell

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.qingke.desk.core.ui.DeskLiquidGlassBox
import com.qingke.desk.hosting.HostState
import com.qingke.desk.hosting.ShizukuGate
import com.qingke.desk.hosting.ShizukuStatus
import com.qingke.desk.hosting.VdHostController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.roundToInt

enum class TransferItemKind {
    IMAGE,
    FILE,
    TEXT,
}

enum class TransferShelfTab {
    RECENT_IMAGES,
    RECENT_FILES,
    CLIPBOARD,
    SHARED,
}

data class TransferShelfItem(
    val id: String,
    val kind: TransferItemKind,
    val title: String,
    val mimeType: String,
    val localFilePath: String? = null,
    val sourceUriString: String? = null,
    val textContent: String? = null,
    val sizeBytes: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
)

internal sealed interface TransferDropTarget {
    val targetApp: InstalledLauncherApp
    val targetSlotId: String?

    data class QuickApp(val app: InstalledLauncherApp) : TransferDropTarget {
        override val targetApp: InstalledLauncherApp get() = app
        override val targetSlotId: String? get() = null
    }

    data class MainSlot(val slot: WorkspaceSlotItem) : TransferDropTarget {
        override val targetApp: InstalledLauncherApp get() = slot.app
        override val targetSlotId: String get() = slot.slotId
    }

    data class SideSlot(val slot: WorkspaceSlotItem) : TransferDropTarget {
        override val targetApp: InstalledLauncherApp get() = slot.app
        override val targetSlotId: String get() = slot.slotId
    }

    data class TopSlot(val index: Int, val slot: WorkspaceSlotItem) : TransferDropTarget {
        override val targetApp: InstalledLauncherApp get() = slot.app
        override val targetSlotId: String get() = slot.slotId
    }
}

internal fun inferTransferKind(mimeType: String?, fileName: String?): TransferItemKind {
    val mime = mimeType.orEmpty().lowercase()
    if (mime.startsWith("image/")) return TransferItemKind.IMAGE
    val name = fileName.orEmpty().lowercase()
    val imageExt = listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif")
    if (imageExt.any { name.endsWith(it) }) return TransferItemKind.IMAGE
    return TransferItemKind.FILE
}

internal fun shellSingleQuote(value: String): String =
    "'" + value.replace("'", "'\\''") + "'"

internal fun buildShareToDisplayCommand(
    displayId: Int,
    userId: Int,
    targetPackage: String,
    mimeType: String,
    contentUri: String?,
    textContent: String?,
): String {
    val userFlag = if (userId != 0) " --user $userId" else ""
    val safeMime = shellSingleQuote(mimeType.ifBlank { "*/*" })
    val safePkg = shellSingleQuote(targetPackage)
    val extraPart = when {
        !contentUri.isNullOrBlank() -> " --eu android.intent.extra.STREAM ${shellSingleQuote(contentUri)}"
        !textContent.isNullOrBlank() -> " --es android.intent.extra.TEXT ${shellSingleQuote(textContent)}"
        else -> ""
    }
    return "/system/bin/am start$userFlag --display $displayId -a android.intent.action.SEND -t $safeMime$extraPart -p $safePkg -f 0x10000001"
}

internal fun appendClipboardHistory(
    existing: List<TransferShelfItem>,
    incoming: TransferShelfItem,
    maxSize: Int = 20,
): List<TransferShelfItem> {
    val dedupKey = if (incoming.kind == TransferItemKind.TEXT) {
        "T:${incoming.textContent}"
    } else {
        "F:${incoming.title}:${incoming.sizeBytes}"
    }
    val filtered = existing.filterNot {
        val k = if (it.kind == TransferItemKind.TEXT) "T:${it.textContent}" else "F:${it.title}:${it.sizeBytes}"
        k == dedupKey
    }
    return (listOf(incoming) + filtered).take(maxSize.coerceAtLeast(1))
}

internal fun isRecentDocumentCandidate(displayName: String?, mimeType: String?): Boolean {
    val name = displayName.orEmpty().trim()
    if (name.isEmpty() || name.startsWith(".") || name.startsWith(".trashed")) return false
    val mime = mimeType.orEmpty().lowercase()
    if (mime.startsWith("image/")) return false
    return true
}

internal fun resolveTransferDropTarget(
    dropPoint: Offset,
    mainSlot: WorkspaceSlotItem?,
    mainRect: Rect?,
    sideSlot: WorkspaceSlotItem?,
    sideRect: Rect?,
    topSlots: List<WorkspaceSlotItem?>,
    topRects: Map<Int, Rect>,
    quickApps: List<InstalledLauncherApp> = emptyList(),
    quickAppRects: Map<String, Rect> = emptyMap(),
): TransferDropTarget? {
    for (app in quickApps) {
        val rect = quickAppRects[app.uniqueUiKey] ?: continue
        if (rect.contains(dropPoint)) {
            return TransferDropTarget.QuickApp(app)
        }
    }
    if (mainSlot != null && mainRect != null && mainRect.contains(dropPoint)) {
        return TransferDropTarget.MainSlot(mainSlot)
    }
    if (sideSlot != null && sideRect != null && sideRect.contains(dropPoint)) {
        return TransferDropTarget.SideSlot(sideSlot)
    }
    for (idx in topSlots.indices) {
        val slot = topSlots[idx] ?: continue
        val rect = topRects[idx] ?: continue
        if (rect.contains(dropPoint)) {
            return TransferDropTarget.TopSlot(idx, slot)
        }
    }
    return null
}

object OneStepTransferRepository {
    private const val MAX_ITEMS = 20
    private val _items = MutableStateFlow<List<TransferShelfItem>>(emptyList())
    val items: StateFlow<List<TransferShelfItem>> = _items.asStateFlow()

    private val _clipboardItems = MutableStateFlow<List<TransferShelfItem>>(emptyList())
    val clipboardItems: StateFlow<List<TransferShelfItem>> = _clipboardItems.asStateFlow()

    private val _externalShareEvent = MutableStateFlow(0)
    val externalShareEvent: StateFlow<Int> = _externalShareEvent.asStateFlow()

    private val thumbCache = object : LruCache<String, ImageBitmap>(64) {}

    fun notifyExternalShareReceived(count: Int) {
        if (count > 0) {
            _externalShareEvent.value += 1
        }
    }

    fun hasMediaReadPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun importFromIntent(context: Context, intent: Intent?): Int {
        if (intent == null) return 0
        val action = intent.action ?: return 0
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return 0
        val added = mutableListOf<TransferShelfItem>()
        val mime = intent.type.orEmpty().ifBlank { "*/*" }

        if (action == Intent.ACTION_SEND) {
            val stream = readParcelableUri(intent, Intent.EXTRA_STREAM)
            if (stream != null) {
                copyUriToShelfItem(context, stream, mime)?.let(added::add)
            } else {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
                if (!text.isNullOrEmpty()) {
                    added.add(createTextItem(text))
                }
            }
        } else {
            val streams = readParcelableUriList(intent, Intent.EXTRA_STREAM)
            for (uri in streams) {
                copyUriToShelfItem(context, uri, mime)?.let(added::add)
            }
            if (streams.isEmpty()) {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
                if (!text.isNullOrEmpty()) {
                    added.add(createTextItem(text))
                }
            }
        }
        if (added.isEmpty()) return 0
        prependItems(context, added)
        return added.size
    }

    fun importFromClipData(context: Context, clipData: ClipData?): Int {
        if (clipData == null || clipData.itemCount <= 0) return 0
        val added = mutableListOf<TransferShelfItem>()
        val mime = clipData.description?.let { desc ->
            if (desc.mimeTypeCount > 0) desc.getMimeType(0) else "*/*"
        } ?: "*/*"
        for (i in 0 until clipData.itemCount) {
            val item = clipData.getItemAt(i)
            val uri = item.uri
            if (uri != null) {
                copyUriToShelfItem(context, uri, mime)?.let(added::add)
            } else {
                val text = item.coerceToText(context)?.toString()?.trim()
                if (!text.isNullOrEmpty()) {
                    added.add(createTextItem(text))
                }
            }
        }
        if (added.isEmpty()) return 0
        prependItems(context, added)
        return added.size
    }

    suspend fun importUris(context: Context, uris: List<Uri>): Int = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext 0
        val added = uris.mapNotNull { uri ->
            val mime = context.contentResolver.getType(uri) ?: "*/*"
            copyUriToShelfItem(context, uri, mime)
        }
        if (added.isEmpty()) return@withContext 0
        prependItems(context, added)
        added.size
    }

    suspend fun importBitmapSnapshot(
        context: Context,
        bitmap: Bitmap,
        sourceLabel: String,
    ): TransferShelfItem? = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "onestep_transfer").apply { mkdirs() }
            val safeLabel = sourceLabel.replace(Regex("""[\\/:*?"<>|]"""), "_").take(16).ifEmpty { "窗口" }
            val file = File(dir, "snap_${safeLabel}_${System.currentTimeMillis() % 100000}.png")
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
            val item = TransferShelfItem(
                id = UUID.randomUUID().toString(),
                kind = TransferItemKind.IMAGE,
                title = "${safeLabel}截图",
                mimeType = "image/png",
                localFilePath = file.absolutePath,
                sizeBytes = file.length(),
            )
            prependItems(context, listOf(item))
            item
        }.getOrNull()
    }

    fun captureClipboardIfChanged(context: Context): TransferShelfItem? {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        val first = clip.getItemAt(0)
        val uri = first.uri
        if (uri != null) {
            val mime = context.contentResolver.getType(uri) ?: "*/*"
            val copied = copyUriToShelfItem(context, uri, mime)
            if (copied != null) {
                _clipboardItems.value = appendClipboardHistory(_clipboardItems.value, copied, MAX_ITEMS)
                return copied
            }
        }
        val text = first.coerceToText(context)?.toString()?.trim()
        if (!text.isNullOrEmpty()) {
            val item = createTextItem(text)
            _clipboardItems.value = appendClipboardHistory(_clipboardItems.value, item, MAX_ITEMS)
            return item
        }
        return null
    }

    suspend fun queryRecentImages(context: Context, limit: Int = 24): List<TransferShelfItem> =
        withContext(Dispatchers.IO) {
            if (!hasMediaReadPermission(context)) return@withContext emptyList()
            val result = mutableListOf<TransferShelfItem>()
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_MODIFIED,
            )
            val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} DESC, ${MediaStore.Images.Media.DATE_ADDED} DESC"
            runCatching {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    sortOrder,
                )?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val mimeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                    val modCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                    while (c.moveToNext() && result.size < limit) {
                        val id = c.getLong(idCol)
                        val name = c.getString(nameCol) ?: "图片_$id"
                        val mime = c.getString(mimeCol) ?: "image/*"
                        val size = c.getLong(sizeCol)
                        val modMs = c.getLong(modCol) * 1000L
                        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                        result.add(
                            TransferShelfItem(
                                id = "img-$id",
                                kind = TransferItemKind.IMAGE,
                                title = name,
                                mimeType = mime,
                                sourceUriString = uri.toString(),
                                sizeBytes = size,
                                createdAtMs = modMs,
                            ),
                        )
                    }
                }
            }
            result
        }

    suspend fun queryRecentFiles(context: Context, limit: Int = 24): List<TransferShelfItem> =
        withContext(Dispatchers.IO) {
            if (!hasMediaReadPermission(context)) return@withContext emptyList()
            val result = mutableListOf<TransferShelfItem>()
            val baseUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Files.getContentUri("external")
            }
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
            )
            val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            runCatching {
                context.contentResolver.query(baseUri, projection, null, null, sortOrder)?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val mimeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val modCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    while (c.moveToNext() && result.size < limit) {
                        val id = c.getLong(idCol)
                        val name = c.getString(nameCol)
                        val mime = c.getString(mimeCol) ?: "*/*"
                        if (!isRecentDocumentCandidate(name, mime)) continue
                        val size = c.getLong(sizeCol)
                        if (size <= 0L) continue
                        val modMs = c.getLong(modCol) * 1000L
                        val uri = ContentUris.withAppendedId(baseUri, id)
                        result.add(
                            TransferShelfItem(
                                id = "file-$id",
                                kind = TransferItemKind.FILE,
                                title = name ?: "文件_$id",
                                mimeType = mime,
                                sourceUriString = uri.toString(),
                                sizeBytes = size,
                                createdAtMs = modMs,
                            ),
                        )
                    }
                }
            }
            result
        }

    suspend fun materializeLocalFile(context: Context, item: TransferShelfItem): File? =
        withContext(Dispatchers.IO) {
            item.localFilePath?.let { path ->
                val f = File(path)
                if (f.exists()) return@withContext f
            }
            val srcUri = item.sourceUriString?.let(Uri::parse) ?: return@withContext null
            val copied = copyUriToShelfItem(context, srcUri, item.mimeType) ?: return@withContext null
            copied.localFilePath?.let(::File)?.takeIf { it.exists() }
        }

    fun remove(context: Context, id: String) {
        val current = _items.value
        val target = current.firstOrNull { it.id == id }
        target?.localFilePath?.let { path ->
            thumbCache.remove(path)
            runCatching { File(path).delete() }
        }
        _items.value = current.filterNot { it.id == id }
        _clipboardItems.value = _clipboardItems.value.filterNot { it.id == id }
    }

    fun clearAll(context: Context) {
        _items.value.forEach { item ->
            item.localFilePath?.let { path ->
                thumbCache.remove(path)
                runCatching { File(path).delete() }
            }
        }
        _items.value = emptyList()
        _clipboardItems.value = emptyList()
        runCatching {
            File(context.cacheDir, "onestep_transfer").listFiles()?.forEach { it.delete() }
        }
    }

    suspend fun loadThumbnailForItem(
        context: Context,
        item: TransferShelfItem,
        maxPx: Int = 144,
    ): ImageBitmap? {
        if (item.kind != TransferItemKind.IMAGE) return null
        val cacheKey = item.localFilePath ?: item.sourceUriString ?: return null
        thumbCache.get(cacheKey)?.let { return it }
        return withContext(Dispatchers.IO) {
            thumbCache.get(cacheKey)?.let { return@withContext it }
            runCatching {
                val bmp = if (!item.localFilePath.isNullOrBlank()) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(item.localFilePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > maxPx * 2 || bounds.outHeight / sample > maxPx * 2) {
                        sample *= 2
                    }
                    BitmapFactory.decodeFile(
                        item.localFilePath,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )
                } else {
                    val uri = Uri.parse(item.sourceUriString)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, bounds)
                    }
                    var sample = 1
                    while (bounds.outWidth / sample > maxPx * 2 || bounds.outHeight / sample > maxPx * 2) {
                        sample *= 2
                    }
                    context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                    }
                }
                bmp?.asImageBitmap()?.also { img ->
                    thumbCache.put(cacheKey, img)
                }
            }.getOrNull()
        }
    }

    private fun createTextItem(text: String): TransferShelfItem {
        val title = text.lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { "文本片段" }.take(36)
        return TransferShelfItem(
            id = UUID.randomUUID().toString(),
            kind = TransferItemKind.TEXT,
            title = title,
            mimeType = "text/plain",
            textContent = text,
            sizeBytes = text.toByteArray().size.toLong(),
        )
    }

    private fun prependItems(context: Context, newItems: List<TransferShelfItem>) {
        val merged = (newItems + _items.value).distinctBy {
            if (it.kind == TransferItemKind.TEXT) "T:${it.textContent}" else "F:${it.title}:${it.sizeBytes}"
        }
        val kept = merged.take(MAX_ITEMS)
        val dropped = merged.drop(MAX_ITEMS)
        dropped.forEach { item ->
            item.localFilePath?.let { path ->
                thumbCache.remove(path)
                runCatching { File(path).delete() }
            }
        }
        _items.value = kept
    }

    private fun copyUriToShelfItem(context: Context, uri: Uri, fallbackMime: String): TransferShelfItem? {
        return runCatching {
            val cr = context.contentResolver
            val resolvedMime = cr.getType(uri)?.takeIf { it.isNotBlank() } ?: fallbackMime
            val displayName = queryDisplayName(context, uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "文件_${System.currentTimeMillis() % 10000}"
            val safeName = displayName.replace(Regex("""[\\/:*?"<>|]"""), "_")
            val dir = File(context.cacheDir, "onestep_transfer").apply { mkdirs() }
            val outFile = File(dir, "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}_$safeName")
            cr.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            val kind = inferTransferKind(resolvedMime, safeName)
            TransferShelfItem(
                id = UUID.randomUUID().toString(),
                kind = kind,
                title = displayName,
                mimeType = resolvedMime,
                localFilePath = outFile.absolutePath,
                sizeBytes = outFile.length(),
            )
        }.getOrNull()
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun readParcelableUri(intent: Intent, key: String): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, Uri::class.java)
        } else {
            intent.getParcelableExtra(key)
        }
    }

    @Suppress("DEPRECATION")
    private fun readParcelableUriList(intent: Intent, key: String): List<Uri> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(key).orEmpty()
        }
    }
}

internal suspend fun deliverTransferItemToSlot(
    context: Context,
    item: TransferShelfItem,
    targetApp: InstalledLauncherApp,
    targetSlotId: String?,
    vdController: VdHostController,
    pasteTextDirectly: Boolean = false,
): Pair<Boolean, String> {
    if (item.kind == TransferItemKind.TEXT && !item.textContent.isNullOrEmpty()) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("OneStepTransfer", item.textContent))
        if (pasteTextDirectly && targetSlotId != null) {
            var pasted = false
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                vdController.pasteClipboardToSlot(
                    slotId = targetSlotId,
                    sendEnter = false,
                    initialDelayMs = 60L,
                    enterDelayMs = 80L,
                ) { ok ->
                    pasted = ok
                    if (cont.isActive) cont.resume(Unit)
                }
            }
            return if (pasted) {
                true to "已粘贴到 ${targetApp.label}"
            } else {
                false to "已复制到剪贴板，请在 ${targetApp.label} 输入框长按粘贴"
            }
        }
    }

    val contentUri = if (item.kind != TransferItemKind.TEXT) {
        val file = OneStepTransferRepository.materializeLocalFile(context, item)
            ?: return false to "无法读取源文件，请检查权限或重新选择"
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        runCatching {
            context.grantUriPermission(targetApp.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        uri
    } else {
        null
    }

    val snapshot = targetSlotId?.let { vdController.slotsState.value[it] }
    val displayId = when (val st = snapshot?.state) {
        is HostState.Running -> st.displayId
        is HostState.Starting -> st.displayId
        else -> null
    }

    if (displayId != null && displayId > 0 && ShizukuGate.status(context) == ShizukuStatus.READY) {
        val cmd = buildShareToDisplayCommand(
            displayId = displayId,
            userId = targetApp.userId,
            targetPackage = targetApp.packageName,
            mimeType = item.mimeType,
            contentUri = contentUri?.toString(),
            textContent = item.textContent,
        )
        val res = vdController.execShellBounded(cmd)
        if (res.isSuccess) {
            return true to "已发送「${item.title}」给 ${targetApp.label}"
        }
    }

    val fallbackOk = runCatching {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            setPackage(targetApp.packageName)
            if (contentUri != null) {
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else if (!item.textContent.isNullOrEmpty()) {
                putExtra(Intent.EXTRA_TEXT, item.textContent)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(shareIntent)
        true
    }.getOrDefault(false)

    return if (fallbackOk) {
        true to "已调用 ${targetApp.label} 接收分享"
    } else {
        false to "投递失败，请确认 ${targetApp.label} 支持接收此类型分享"
    }
}

@Composable
internal fun OneStepQuickDropAppBar(
    quickApps: List<InstalledLauncherApp>,
    hoveredAppKey: String?,
    onAppBoundsChanged: (String, Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (quickApps.isEmpty()) return
    val shape = RoundedCornerShape(16.dp)
    DeskLiquidGlassBox(
        modifier = modifier
            .widthIn(max = 680.dp)
            .shadow(16.dp, shape)
            .border(1.dp, Color.White.copy(alpha = 0.24f), shape),
        shape = shape,
        cornerRadius = 16.dp,
        tintColor = Color(0xFF0C1424),
        tintAlpha = 0.92f,
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            quickApps.forEach { app ->
                val isHovered = hoveredAppKey == app.uniqueUiKey
                val iconBmp = rememberAppIcon(app.packageName, app.activityName, app.userId)
                Column(
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            onAppBoundsChanged(app.uniqueUiKey, coords.boundsInRoot())
                        }
                        .graphicsLayer {
                            val s = if (isHovered) 1.24f else 1f
                            scaleX = s
                            scaleY = s
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .border(
                                width = if (isHovered) 1.8.dp else 0.8.dp,
                                color = if (isHovered) Color(0xFF60A5FA) else Color.White.copy(alpha = 0.2f),
                                shape = RoundedCornerShape(10.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (iconBmp != null) {
                            Image(
                                bitmap = iconBmp,
                                contentDescription = app.label,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Text(
                                text = app.label.take(1),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Text(
                        text = app.label.take(4),
                        color = if (isHovered) Color(0xFF93C5FD) else Color.White.copy(alpha = 0.78f),
                        fontSize = 8.5.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun OneStepTransferOverlay(
    activeTab: TransferShelfTab,
    onSelectTab: (TransferShelfTab) -> Unit,
    recentImages: List<TransferShelfItem>,
    recentFiles: List<TransferShelfItem>,
    clipboardItems: List<TransferShelfItem>,
    sharedItems: List<TransferShelfItem>,
    hasMediaPermission: Boolean,
    canCaptureCurrentScreen: Boolean,
    activeTargets: List<WorkspaceSlotItem>,
    onRequestMediaPermission: () -> Unit,
    onCaptureCurrentScreen: () -> Unit,
    onPickImages: () -> Unit,
    onPickFiles: () -> Unit,
    onRefreshClipboard: () -> Unit,
    onRemoveItem: (String) -> Unit,
    onClearAll: () -> Unit,
    onClose: () -> Unit,
    onQuickDeliver: (TransferShelfItem, WorkspaceSlotItem, Boolean) -> Unit,
    onDragStart: (TransferShelfItem, Offset) -> Unit,
    onDragMove: (Offset) -> Unit,
    onDragEnd: (TransferShelfItem, Offset) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedItemId by remember { mutableStateOf<String?>(null) }
    val currentItems = when (activeTab) {
        TransferShelfTab.RECENT_IMAGES -> recentImages
        TransferShelfTab.RECENT_FILES -> recentFiles
        TransferShelfTab.CLIPBOARD -> clipboardItems
        TransferShelfTab.SHARED -> sharedItems
    }
    val selectedItem = remember(currentItems, selectedItemId) {
        currentItems.firstOrNull { it.id == selectedItemId }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        val shape = RoundedCornerShape(16.dp)
        DeskLiquidGlassBox(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 700.dp)
                .align(Alignment.BottomCenter)
                .shadow(18.dp, shape)
                .border(1.dp, Color.White.copy(alpha = 0.22f), shape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            shape = shape,
            cornerRadius = 16.dp,
            tintColor = Color(0xFF0C1424),
            tintAlpha = 0.94f,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ShelfTabChip(
                            label = "最近图片",
                            selected = activeTab == TransferShelfTab.RECENT_IMAGES,
                            onClick = { onSelectTab(TransferShelfTab.RECENT_IMAGES) },
                        )
                        ShelfTabChip(
                            label = "最近文件",
                            selected = activeTab == TransferShelfTab.RECENT_FILES,
                            onClick = { onSelectTab(TransferShelfTab.RECENT_FILES) },
                        )
                        ShelfTabChip(
                            label = if (clipboardItems.isNotEmpty()) "剪贴板 ${clipboardItems.size}" else "剪贴板",
                            selected = activeTab == TransferShelfTab.CLIPBOARD,
                            onClick = { onSelectTab(TransferShelfTab.CLIPBOARD) },
                        )
                        ShelfTabChip(
                            label = if (sharedItems.isNotEmpty()) "中转匣 ${sharedItems.size}" else "中转匣",
                            selected = activeTab == TransferShelfTab.SHARED,
                            onClick = { onSelectTab(TransferShelfTab.SHARED) },
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.10f))
                            .clickable(onClick = onClose),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "收起中转匣",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (canCaptureCurrentScreen) {
                        ShelfActionChip(icon = Icons.Default.CameraAlt, label = "抓屏", onClick = onCaptureCurrentScreen)
                    }
                    ShelfActionChip(icon = Icons.Default.Image, label = "+图", onClick = onPickImages)
                    ShelfActionChip(icon = Icons.Default.Description, label = "+文件", onClick = onPickFiles)
                    if (activeTab == TransferShelfTab.CLIPBOARD) {
                        ShelfActionChip(icon = Icons.Default.ContentPaste, label = "刷新", onClick = onRefreshClipboard)
                    }
                    if (sharedItems.isNotEmpty() || clipboardItems.isNotEmpty()) {
                        ShelfActionChip(
                            icon = Icons.Default.DeleteSweep,
                            label = "清空",
                            tint = Color(0xFFFCA5A5),
                            onClick = onClearAll,
                        )
                    }
                }

                if ((activeTab == TransferShelfTab.RECENT_IMAGES || activeTab == TransferShelfTab.RECENT_FILES) &&
                    !hasMediaPermission
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1E3A8A).copy(alpha = 0.36f))
                            .border(0.8.dp, Color(0xFF60A5FA).copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .clickable(onClick = onRequestMediaPermission)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.LockOpen,
                            contentDescription = null,
                            tint = Color(0xFF93C5FD),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "点此开启「最近图片/文件」读取，即可像原版一步一样直接拖出刚保存的截图与文件",
                            color = Color.White,
                            fontSize = 11.sp,
                        )
                    }
                } else if (currentItems.isEmpty()) {
                    Text(
                        text = when (activeTab) {
                            TransferShelfTab.RECENT_IMAGES -> "暂无最近图片，可点「+图」或「抓屏」"
                            TransferShelfTab.RECENT_FILES -> "暂无最近下载文件，可点「+文件」选取"
                            TransferShelfTab.CLIPBOARD -> "剪贴板历史为空，复制任意文字后会自动出现在这里"
                            TransferShelfTab.SHARED -> "从其他应用「分享 → One Step」或点「抓屏」后，长按卡片可拖到任意窗口或顶部图标"
                        },
                        color = Color.White.copy(alpha = 0.62f),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(104.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        items(currentItems, key = { it.id }) { item ->
                            TransferShelfCard(
                                item = item,
                                selected = selectedItem?.id == item.id,
                                showRemove = activeTab == TransferShelfTab.SHARED || activeTab == TransferShelfTab.CLIPBOARD,
                                onClick = {
                                    selectedItemId = if (selectedItemId == item.id) null else item.id
                                },
                                onRemove = { onRemoveItem(item.id) },
                                onDragStart = { pos -> onDragStart(item, pos) },
                                onDragMove = onDragMove,
                                onDragEnd = { pos -> onDragEnd(item, pos) },
                            )
                        }
                    }
                }

                if (selectedItem != null && activeTargets.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "发给：",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 10.5.sp,
                        )
                        activeTargets.forEach { slot ->
                            if (selectedItem.kind == TransferItemKind.TEXT) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF0EA5E9).copy(alpha = 0.28f))
                                        .clickable { onQuickDeliver(selectedItem, slot, true) }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentPaste,
                                        contentDescription = null,
                                        tint = Color(0xFF7DD3FC),
                                        modifier = Modifier.size(12.dp),
                                    )
                                    Text(
                                        text = "粘贴到 ${slot.app.label}",
                                        color = Color.White,
                                        fontSize = 10.5.sp,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF3B82F6).copy(alpha = 0.30f))
                                    .clickable { onQuickDeliver(selectedItem, slot, false) }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = null,
                                    tint = Color(0xFF93C5FD),
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = slot.app.label,
                                    color = Color.White,
                                    fontSize = 10.5.sp,
                                )
                            }
                        }
                    }
                } else if (currentItems.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "共 ${currentItems.size} 项",
                            color = Color.White.copy(alpha = 0.50f),
                            fontSize = 10.sp,
                        )
                        Text(
                            text = "左右滑动浏览 · 长按拖出发送 · 点选一键发送",
                            color = Color.White.copy(alpha = 0.56f),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfTabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF3B82F6) else Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun ShelfActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = Color(0xFF93C5FD),
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.10f))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(12.dp))
        Text(text = label, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun TransferShelfCard(
    item: TransferShelfItem,
    selected: Boolean,
    showRemove: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    onDragStart: (Offset) -> Unit,
    onDragMove: (Offset) -> Unit,
    onDragEnd: (Offset) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val haptic = LocalHapticFeedback.current
    var cardTopLeft by remember(item.id) { mutableStateOf(Offset.Zero) }
    var dragAccum by remember(item.id) { mutableStateOf(Offset.Zero) }
    var isDraggingSelf by remember(item.id) { mutableStateOf(false) }
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragMove by rememberUpdatedState(onDragMove)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)

    val thumb by produceState<ImageBitmap?>(initialValue = null, item.id, item.localFilePath, item.sourceUriString) {
        value = OneStepTransferRepository.loadThumbnailForItem(context, item)
    }

    Box(
        modifier = Modifier
            .width(96.dp)
            .height(94.dp)
            .onGloballyPositioned { coords ->
                cardTopLeft = coords.boundsInRoot().topLeft
            }
            .graphicsLayer {
                alpha = if (isDraggingSelf) 0.45f else 1f
                val s = if (isDraggingSelf) 0.94f else 1f
                scaleX = s
                scaleY = s
            }
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF1D4ED8).copy(alpha = 0.42f) else Color.White.copy(alpha = 0.08f))
            .border(
                width = if (selected) 1.4.dp else 0.8.dp,
                color = if (selected) Color(0xFF60A5FA) else Color.White.copy(alpha = 0.16f),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .pointerInput(item.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { startOffset ->
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        isDraggingSelf = true
                        dragAccum = cardTopLeft + startOffset
                        currentOnDragStart(dragAccum)
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragAccum += dragAmount
                        currentOnDragMove(dragAccum)
                    },
                    onDragEnd = {
                        isDraggingSelf = false
                        currentOnDragEnd(dragAccum)
                    },
                    onDragCancel = {
                        isDraggingSelf = false
                        currentOnDragEnd(Offset(-1f, -1f))
                    },
                )
            },
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.58f))
                    .padding(horizontal = 5.dp, vertical = 3.dp),
            ) {
                Text(
                    text = item.title,
                    color = Color.White,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(7.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Icon(
                    imageVector = if (item.kind == TransferItemKind.TEXT) Icons.Default.TextFields else Icons.Default.Description,
                    contentDescription = null,
                    tint = Color(0xFF93C5FD),
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = item.title,
                    color = Color.White,
                    fontSize = 10.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (showRemove) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(15.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.62f))
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "移除",
                    tint = Color.White,
                    modifier = Modifier.size(9.dp),
                )
            }
        }
    }
}

@Composable
internal fun TransferDragGhost(
    item: TransferShelfItem,
    position: Offset,
    targetLabel: String?,
) {
    Box(
        modifier = Modifier
            .offset { IntOffset((position.x - 56f).roundToInt(), (position.y - 44f).roundToInt()) }
            .shadow(14.dp, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xE61E3A8A))
            .border(1.2.dp, Color(0xFF93C5FD), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = if (targetLabel != null) "发给 $targetLabel" else item.title.take(14),
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}
