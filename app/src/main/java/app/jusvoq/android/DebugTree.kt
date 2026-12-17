package app.jusvoq.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Debug emulator builds only: Jusvoq's own windows as uiautomator-style XML for tools/a11y_audit.py.
 * Unlike uiautomator dump this keeps the accessibility service bound, so a call keeps running,
 * and it records the traversal links a screen reader follows. Other apps are never included.
 */
internal object DebugTree {
    private class Item(val node: AccessibilityNodeInfo, val children: List<Item>)

    fun dump(service: AccessibilityService): String {
        val own = service.packageName
        val roots = service.windows.mapNotNull { it.root }.filter { it.packageName == own }
            .ifEmpty { listOfNotNull(service.rootInActiveWindow?.takeIf { it.packageName == own }) }
        val order = mutableListOf<AccessibilityNodeInfo>()
        fun collect(n: AccessibilityNodeInfo, depth: Int): Item {
            order += n
            val children = if (depth > 60) emptyList()
                else (0 until n.childCount).mapNotNull { n.getChild(it) }.map { collect(it, depth + 1) }
            return Item(n, children)
        }
        val trees = roots.map { collect(it, 0) }
        val out = StringBuilder("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy>")
        fun emit(item: Item) {
            val n = item.node
            val r = Rect().also(n::getBoundsInScreen)
            out.append("<node id=\"").append(order.indexOf(n)).append('"')
            attr(out, "text", n.text)
            attr(out, "content-desc", n.contentDescription)
            attr(out, "hint", n.hintText)
            attr(out, "state-description", n.stateDescription)
            attr(out, "class", n.className)
            attr(out, "package", n.packageName)
            attr(out, "bounds", "[${r.left},${r.top}][${r.right},${r.bottom}]")
            attr(out, "clickable", n.isClickable.toString())
            attr(out, "long-clickable", n.isLongClickable.toString())
            attr(out, "checkable", n.isCheckable.toString())
            attr(out, "checked", n.isChecked.toString())
            attr(out, "enabled", n.isEnabled.toString())
            attr(out, "focusable", n.isFocusable.toString())
            attr(out, "scrollable", n.isScrollable.toString())
            attr(out, "selected", n.isSelected.toString())
            attr(out, "heading", n.isHeading.toString())
            attr(out, "important", n.isImportantForAccessibility.toString())
            attr(out, "screen-reader-focusable", n.isScreenReaderFocusable.toString())
            n.traversalBefore?.let { attr(out, "before", order.indexOf(it).toString()) }
            n.traversalAfter?.let { attr(out, "after", order.indexOf(it).toString()) }
            out.append('>')
            item.children.forEach(::emit)
            out.append("</node>")
        }
        trees.forEach(::emit)
        out.append("</hierarchy>")
        return Base64.encodeToString(out.toString().toByteArray(), Base64.NO_WRAP)
    }

    private fun attr(out: StringBuilder, name: String, value: CharSequence?) {
        out.append(' ').append(name).append("=\"")
        value?.forEach { c ->
            when (c) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\n' -> out.append("&#10;")
                else -> if (c >= ' ') out.append(c)
            }
        }
        out.append('"')
    }
}
