package com.qingke.desk.hosting.adb

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.qingke.desk.hosting.HostLog
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 无障碍辅助服务：
 * 1. 当 [isCaptureArmed] 为 true（且未超过自动失效窗口）时，仅在系统「设置」窗口内识别
 *    「使用配对码配对设备」弹窗中的 6 位配对码与端口（按单窗口独立匹配，严禁跨窗口拼合文本）；
 * 2. 当处于 [autoNavUntilMs] 有效期内时，仅在系统「设置」窗口内自动查找并进入「无线调试」、
 *    开启开关并点击「使用配对码配对设备」。完成后自动关闭扫描。
 */
class AdbPairingAccessibilityService : AccessibilityService() {

    @Volatile
    private var cachedSettingsPackages: Set<String>? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        val captureActive = isCaptureActiveAt(now)
        val navActive = now <= autoNavUntilMs
        if (!captureActive && !navActive) {
            if (isCaptureArmed) {
                isCaptureArmed = false
                captureArmedUntilMs = 0L
            }
            return
        }

        val allowedPackages = resolveSettingsPackages()
        val trackedNodes: MutableSet<AccessibilityNodeInfo> = Collections.newSetFromMap(IdentityHashMap())
        val roots = ArrayList<AccessibilityNodeInfo>(4)

        try {
            runCatching {
                windows?.forEach { window ->
                    val wRoot = window.root ?: return@forEach
                    trackedNodes.add(wRoot)
                    if (isAllowedSettingsNode(wRoot, allowedPackages)) {
                        roots.add(wRoot)
                    }
                }
            }
            rootInActiveWindow?.let { activeRoot ->
                trackedNodes.add(activeRoot)
                if (isAllowedSettingsNode(activeRoot, allowedPackages) && roots.none { it === activeRoot }) {
                    roots.add(activeRoot)
                }
            }
            event?.source?.let { src ->
                trackedNodes.add(src)
                if (isAllowedSettingsNode(src, allowedPackages) && roots.none { it === src }) {
                    roots.add(src)
                }
            }
            if (roots.isEmpty()) return

            // 严禁跨窗口合并文本：逐个系统设置窗口独立提取并匹配配对码
            var primaryWindowTexts: List<String>? = null
            var primaryRoot: AccessibilityNodeInfo? = null
            for (root in roots) {
                val windowTexts = ArrayList<String>(48)
                collectTexts(root, windowTexts, intArrayOf(0), trackedNodes)
                if (primaryRoot == null && windowTexts.isNotEmpty()) {
                    primaryRoot = root
                    primaryWindowTexts = windowTexts
                }
                val extracted = PairingCodeExtractor.extract(windowTexts)
                if (extracted != null) {
                    val key = "${extracted.code}:${extracted.port}"
                    if (key != lastDeliveredKey) {
                        lastDeliveredKey = key
                        disarmAll()
                        HostLog.i("A11y detected wireless pairing code (port=${extracted.port}, host=${extracted.host})")
                        onPairingDetected?.invoke(extracted.code, extracted.port, extracted.host)
                    }
                    return
                }
            }

            if (!navActive) return
            if (now - lastNavActionMs < NAV_THROTTLE_MS) return

            val navRoot = primaryRoot ?: return
            val navTexts = primaryWindowTexts ?: return
            val intent = PairingNavAction.decide(navTexts)
            val acted = when (intent) {
                PairingNavIntent.CLICK_PAIR_WITH_CODE ->
                    clickByKeywords(navRoot, PairingNavAction.pairButtonKeywords(), trackedNodes)
                PairingNavIntent.CLICK_ALLOW_DIALOG ->
                    clickByExactKeywords(navRoot, PairingNavAction.allowButtonKeywords(), trackedNodes)
                PairingNavIntent.TOGGLE_WIRELESS_SWITCH ->
                    clickUncheckedSwitch(navRoot, trackedNodes)
                PairingNavIntent.CLICK_WIRELESS_DEBUG_ITEM ->
                    clickByKeywords(navRoot, PairingNavAction.wirelessDebugTitles(), trackedNodes)
                PairingNavIntent.SCROLL_FORWARD -> {
                    if (scrollCount < MAX_SCROLL_COUNT && scrollFirstContainer(navRoot, trackedNodes)) {
                        scrollCount++
                        true
                    } else {
                        false
                    }
                }
                PairingNavIntent.NONE -> false
            }

            if (acted) {
                lastNavActionMs = now
            }
        } finally {
            recycleTrackedNodesCompat(trackedNodes)
        }
    }

    override fun onInterrupt() {
        disarmAll()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disarmAll()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disarmAll()
        super.onDestroy()
    }

    private fun resolveSettingsPackages(): Set<String> {
        cachedSettingsPackages?.let { return it }
        val resolved = LinkedHashSet<String>()
        val pm = packageManager
        val actions = arrayOf(
            Settings.ACTION_SETTINGS,
            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            Settings.ACTION_WIRELESS_SETTINGS,
        )
        for (action in actions) {
            runCatching {
                val queryIntent = Intent(action)
                val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(queryIntent, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(queryIntent, 0)
                }
                for (ri in infos) {
                    ri.activityInfo?.packageName?.takeIf { it.isNotBlank() && it != packageName }?.let(resolved::add)
                }
            }
        }
        if (resolved.isEmpty()) {
            resolved.add("com.android.settings")
        }
        val immutable = resolved.toSet()
        cachedSettingsPackages = immutable
        return immutable
    }

    private fun isAllowedSettingsNode(node: AccessibilityNodeInfo, allowedPackages: Set<String>): Boolean {
        val pkg = node.packageName?.toString() ?: return false
        if (pkg == packageName) return false
        return pkg in allowedPackages
    }

    private fun collectTexts(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        visited: IntArray,
        tracked: MutableSet<AccessibilityNodeInfo>,
    ) {
        if (node == null || visited[0] >= MAX_NODES) return
        visited[0]++

        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }

        val count = node.childCount
        for (i in 0 until count) {
            if (visited[0] >= MAX_NODES) break
            val child = node.getChild(i) ?: continue
            tracked.add(child)
            collectTexts(child, out, visited, tracked)
        }
    }

    private fun clickByKeywords(
        root: AccessibilityNodeInfo,
        keywords: List<String>,
        tracked: MutableSet<AccessibilityNodeInfo>,
    ): Boolean {
        val node = findNode(root, intArrayOf(0), tracked) { n ->
            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            keywords.any { kw ->
                text.contains(kw, ignoreCase = true) || desc.contains(kw, ignoreCase = true)
            }
        } ?: return false
        return clickClickableAncestor(node, tracked)
    }

    private fun clickByExactKeywords(
        root: AccessibilityNodeInfo,
        keywords: List<String>,
        tracked: MutableSet<AccessibilityNodeInfo>,
    ): Boolean {
        val node = findNode(root, intArrayOf(0), tracked) { n ->
            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            keywords.any { kw ->
                text.equals(kw, ignoreCase = true) || desc.equals(kw, ignoreCase = true)
            }
        } ?: return false
        return clickClickableAncestor(node, tracked)
    }

    private fun clickUncheckedSwitch(
        root: AccessibilityNodeInfo,
        tracked: MutableSet<AccessibilityNodeInfo>,
    ): Boolean {
        val switchNode = findNode(root, intArrayOf(0), tracked) { n ->
            val cls = n.className?.toString().orEmpty()
            val isSwitch = cls.contains("Switch", ignoreCase = true) ||
                cls.contains("Toggle", ignoreCase = true) ||
                cls.contains("CheckBox", ignoreCase = true)
            isSwitch && n.isCheckable && !isNodeCheckedCompat(n)
        } ?: return false
        if (switchNode.isClickable && switchNode.isEnabled &&
            switchNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        ) {
            return true
        }
        return clickClickableAncestor(switchNode, tracked)
    }

    private fun isNodeCheckedCompat(node: AccessibilityNodeInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            node.checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
        } else {
            @Suppress("DEPRECATION")
            node.isChecked
        }
    }

    private fun scrollFirstContainer(
        root: AccessibilityNodeInfo,
        tracked: MutableSet<AccessibilityNodeInfo>,
    ): Boolean {
        val scrollable = findNode(root, intArrayOf(0), tracked) { it.isScrollable } ?: return false
        return scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    private fun findNode(
        node: AccessibilityNodeInfo?,
        visited: IntArray,
        tracked: MutableSet<AccessibilityNodeInfo>,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (node == null || visited[0] >= MAX_NODES) return null
        visited[0]++
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            if (visited[0] >= MAX_NODES) break
            val child = node.getChild(i) ?: continue
            tracked.add(child)
            findNode(child, visited, tracked, predicate)?.let { return it }
        }
        return null
    }

    private fun clickClickableAncestor(
        node: AccessibilityNodeInfo,
        tracked: MutableSet<AccessibilityNodeInfo>,
    ): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable && cur.isEnabled) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            val parent = cur.parent
            if (parent != null) {
                tracked.add(parent)
            }
            cur = parent
            depth++
        }
        return false
    }

    private fun recycleTrackedNodesCompat(nodes: Set<AccessibilityNodeInfo>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        for (n in nodes) {
            @Suppress("DEPRECATION")
            runCatching { n.recycle() }
        }
    }

    companion object {
        private const val MAX_NODES = 500
        private const val NAV_THROTTLE_MS = 450L
        private const val MAX_SCROLL_COUNT = 20
        private const val CAPTURE_ARMED_TIMEOUT_MS = 120_000L

        @Volatile
        private var captureArmedUntilMs: Long = 0L

        @Volatile
        var isCaptureArmed: Boolean = false
            set(value) {
                field = value
                captureArmedUntilMs = if (value) {
                    System.currentTimeMillis() + CAPTURE_ARMED_TIMEOUT_MS
                } else {
                    0L
                }
            }

        private fun isCaptureActiveAt(nowMs: Long): Boolean {
            if (!isCaptureArmed) return false
            val until = captureArmedUntilMs
            return until == 0L || nowMs <= until
        }

        @Volatile
        var onPairingDetected: ((code: String, port: Int?, host: String?) -> Unit)? = null

        @Volatile
        private var autoNavUntilMs: Long = 0L

        @Volatile
        private var lastNavActionMs: Long = 0L

        @Volatile
        private var scrollCount: Int = 0

        @Volatile
        private var lastDeliveredKey: String? = null

        fun resetDebounce() {
            lastDeliveredKey = null
        }

        fun armAutoNavigation(durationMs: Long = 25_000L) {
            resetDebounce()
            isCaptureArmed = true
            scrollCount = 0
            lastNavActionMs = 0L
            autoNavUntilMs = System.currentTimeMillis() + durationMs
        }

        fun disarmAll() {
            isCaptureArmed = false
            captureArmedUntilMs = 0L
            autoNavUntilMs = 0L
            scrollCount = 0
        }

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, AdbPairingAccessibilityService::class.java).flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }

        fun openSettingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
