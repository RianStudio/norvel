package app.rianstudio.norvel.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

internal class ForegroundControls(private val automation: UiAutomation) {
    init {
        val service = automation.serviceInfo
        service.flags = service.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = service
    }

    private fun focusedRoot(): AccessibilityNodeInfo? {
        // Compose may reuse a row after its task changes. Read its current semantics.
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
        return automation.rootInActiveWindow ?: automation.windows.firstOrNull { it.isFocused }?.root
    }

    fun find(node: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (Build.VERSION.SDK_INT < 34) node.refresh()
        if (!node.isVisibleToUser) return null
        if (node.text?.toString() == text || node.contentDescription?.toString() == text) return node
        for (index in 0 until node.childCount) find(node.getChild(index), text)?.let { return it }
        return null
    }
    fun visible(text: String, timeoutMs: Long = 25_000): AccessibilityNodeInfo {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        do {
            find(focusedRoot(), text)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < until)
        error("Missing control: $text")
    }
    fun scrollTo(text: String, forward: Boolean): AccessibilityNodeInfo {
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        fun scrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isScrollable && !node.isEditable) return node
            for (i in 0 until node.childCount) scrollable(node.getChild(i))?.let { return it }
            return null
        }
        // A page can become scrollable after the encrypted query finishes.
        val until = SystemClock.elapsedRealtime() + 25_000
        do {
            val root = focusedRoot()
            find(root, text)?.let { return it }
            scrollable(root)?.performAction(action)
            SystemClock.sleep(220)
        } while (SystemClock.elapsedRealtime() < until)
        error("Could not scroll to control: $text")
    }

    fun click(text: String) {
        val until = SystemClock.elapsedRealtime() + 25_000
        do {
            var node = find(focusedRoot(), text)
            while (node != null && !node.isClickable) node = node.parent
            if (node?.isEnabled == true && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < until)
        error("Control did not accept a click: $text")
    }
}
