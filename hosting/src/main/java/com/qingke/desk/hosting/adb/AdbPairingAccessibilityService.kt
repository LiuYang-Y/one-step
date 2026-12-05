package com.qingke.desk.hosting.adb

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.qingke.desk.hosting.HostLog

/**
 * 无障碍辅助服务：
 * 1. 当 [isCaptureArmed] 为 true 时，识别系统「使用配对码配对设备」弹窗中的 6 位配对码与端口；
 * 2. 当处于 [autoNavUntilMs] 有效期内时，自动在系统「开发者选项」中滚动查找并进入「无线调试」、
 *    开启开关并点击「使用配对码配对设备」。完成后自动关闭扫描。
 */
class AdbPairingAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        val navActive = now <= autoNavUntilMs
        if (!isCaptureArmed && !navActive) return

        val selfPkg = packageName
        val roots = LinkedHashSet<AccessibilityNodeInfo>()
        runCatching {
            windows?.forEach { window ->
                val wRoot = window.root ?: return@forEach
                if (wRoot.packageName?.toString() != selfPkg) {
                    roots.add(wRoot)
                }
            }
        }
        rootInActiveWindow?.takeIf { it.packageName?.toString() != selfPkg }?.let { roots.add(it) }
        event?.source?.takeIf { it.packageName?.toString() != selfPkg }?.let { roots.add(it) }
        if (roots.isEmpty()) return

        val texts = ArrayList<String>(48)
        for (root in roots) {
            collectTexts(root, texts, intArrayOf(0))
        }

        val extracted = PairingCodeExtractor.extract(texts)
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

        if (!navActive) return
        if (now - lastNavActionMs < NAV_THROTTLE_MS) return

        val root = rootInActiveWindow?.takeIf { it.packageName?.toString() != selfPkg }
            ?: roots.firstOrNull()
            ?: return
        val intent = PairingNavAction.decide(texts)
        val acted = when (intent) {
            PairingNavIntent.CLICK_PAIR_WITH_CODE ->
                clickByKeywords(root, PairingNavAction.pairButtonKeywords())
            PairingNavIntent.CLICK_ALLOW_DIALOG ->
                clickByExactKeywords(root, PairingNavAction.allowButtonKeywords())
            PairingNavIntent.TOGGLE_WIRELESS_SWITCH ->
                clickUncheckedSwitch(root)
            PairingNavIntent.CLICK_WIRELESS_DEBUG_ITEM ->
                clickByKeywords(root, PairingNavAction.wirelessDebugTitles())
            PairingNavIntent.SCROLL_FORWARD -> {
                if (scrollCount < MAX_SCROLL_COUNT && scrollFirstContainer(root)) {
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
    }

    override fun onInterrupt() = Unit

    private fun collectTexts(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        visited: IntArray,
    ) {
        if (node == null || visited[0] >= MAX_NODES) return
        visited[0]++

        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }

        val count = node.childCount
        for (i in 0 until count) {
            if (visited[0] >= MAX_NODES) break
            collectTexts(node.getChild(i), out, visited)
        }
    }

    private fun clickByKeywords(root: AccessibilityNodeInfo, keywords: List<String>): Boolean {
        val node = findNode(root, intArrayOf(0)) { n ->
            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            keywords.any { kw ->
                text.contains(kw, ignoreCase = true) || desc.contains(kw, ignoreCase = true)
            }
        } ?: return false
        return clickClickableAncestor(node)
    }

    private fun clickByExactKeywords(root: AccessibilityNodeInfo, keywords: List<String>): Boolean {
        val node = findNode(root, intArrayOf(0)) { n ->
            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            keywords.any { kw ->
                text.equals(kw, ignoreCase = true) || desc.equals(kw, ignoreCase = true)
            }
        } ?: return false
        return clickClickableAncestor(node)
    }

    private fun clickUncheckedSwitch(root: AccessibilityNodeInfo): Boolean {
        val switchNode = findNode(root, intArrayOf(0)) { n ->
            val cls = n.className?.toString().orEmpty()
            val isSwitch = cls.contains("Switch", ignoreCase = true) ||
                cls.contains("Toggle", ignoreCase = true) ||
                cls.contains("CheckBox", ignoreCase = true)
            isSwitch && n.isCheckable && !n.isChecked
        } ?: findNode(root, intArrayOf(0)) { n ->
            n.isCheckable && !n.isChecked
        } ?: return false
        if (switchNode.isClickable && switchNode.isEnabled &&
            switchNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        ) {
            return true
        }
        return clickClickableAncestor(switchNode)
    }

    private fun scrollFirstContainer(root: AccessibilityNodeInfo): Boolean {
        val scrollable = findNode(root, intArrayOf(0)) { it.isScrollable } ?: return false
        return scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    private fun findNode(
        node: AccessibilityNodeInfo?,
        visited: IntArray,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (node == null || visited[0] >= MAX_NODES) return null
        visited[0]++
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            if (visited[0] >= MAX_NODES) break
            findNode(node.getChild(i), visited, predicate)?.let { return it }
        }
        return null
    }

    private fun clickClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable && cur.isEnabled) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    companion object {
        private const val MAX_NODES = 500
        private const val NAV_THROTTLE_MS = 450L
        private const val MAX_SCROLL_COUNT = 20

        @Volatile
        var isCaptureArmed: Boolean = false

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
