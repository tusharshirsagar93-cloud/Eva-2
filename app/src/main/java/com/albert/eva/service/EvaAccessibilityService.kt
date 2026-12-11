package com.albert.eva.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.albert.eva.security.EvaSecurityGuard

class EvaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: EvaAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg in EvaSecurityGuard.BLOCKED_PACKAGES) {
            runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }
        }
    }

    override fun onInterrupt() {}

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun skipAd(): Boolean {
        val root = rootInActiveWindow ?: return false
        val labels = listOf("Skip Ad", "Skip Ads", "Skip", "Пропустить рекламу", "Пропустить")
        for (label in labels) {
            val nodes = root.findAccessibilityNodeInfosByText(label)
            for (node in nodes) {
                if (clickNodeOrParent(node)) return true
            }
        }
        return false
    }

    fun getCurrentPackageName(): String {
        return rootInActiveWindow?.packageName?.toString().orEmpty()
    }

    fun isCurrentScreenBlocked(): Boolean {
        val pkg = getCurrentPackageName()
        return pkg in EvaSecurityGuard.BLOCKED_PACKAGES
    }

    fun dumpScreenSummary(maxLines: Int = 45): String {
        val root = rootInActiveWindow ?: return "Screen content unavailable."
        if (root.packageName?.toString() in EvaSecurityGuard.BLOCKED_PACKAGES) {
            return "BLOCKED_SENSITIVE_APP"
        }
        val lines = mutableListOf<String>()
        lines.add("App: ${root.packageName ?: "unknown"}")
        traverseNode(root, lines, maxLines)
        return lines.joinToString("\n")
    }

    private fun traverseNode(node: AccessibilityNodeInfo?, out: MutableList<String>, maxLines: Int) {
        if (node == null || out.size >= maxLines) return
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val label = when {
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            else -> ""
        }
        if (label.isNotEmpty()) {
            val tags = buildList {
                if (node.isClickable) add("clickable")
                if (node.isEditable) add("editable")
                if (node.isScrollable) add("scrollable")
            }.joinToString(",")
            val tagStr = if (tags.isNotEmpty()) " [$tags]" else ""
            val entry = "- ${label.take(100)}$tagStr"
            if (!out.contains(entry)) out.add(entry)
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxLines) break
            traverseNode(node.getChild(i), out, maxLines)
        }
    }

    fun clickByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() in EvaSecurityGuard.BLOCKED_PACKAGES) return false

        val exactNodes = root.findAccessibilityNodeInfosByText(query)
        for (node in exactNodes) {
            if (clickNodeOrParent(node)) return true
        }
        return findAndClickFuzzy(root, query.lowercase())
    }

    private fun normText(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9\\u0900-\\u097F\\s]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun matchesQuery(candidate: String, queryNorm: String, queryTokens: List<String>): Boolean {
        if (candidate.isEmpty() || queryNorm.isEmpty()) return false
        if (candidate.contains(queryNorm)) return true
        if (queryTokens.isNotEmpty() && queryTokens.all { candidate.contains(it) }) return true
        return false
    }

    private fun findAndClickFuzzy(node: AccessibilityNodeInfo?, queryLower: String): Boolean {
        if (node == null) return false
        val queryNorm = normText(queryLower)
        val queryTokens = queryNorm.split(" ").filter { it.length >= 2 }
        val text = normText(node.text?.toString().orEmpty())
        val desc = normText(node.contentDescription?.toString().orEmpty())
        if ((matchesQuery(text, queryNorm, queryTokens) || matchesQuery(desc, queryNorm, queryTokens)) && clickNodeOrParent(node)) {
            return true
        }
        for (i in 0 until node.childCount) {
            if (findAndClickFuzzy(node.getChild(i), queryLower)) return true
        }
        return false
    }

    fun swipeHorizontal(left: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() in EvaSecurityGuard.BLOCKED_PACKAGES) return false
        val metrics = resources.displayMetrics
        val y = metrics.heightPixels * 0.5f
        val startX = if (left) metrics.widthPixels * 0.82f else metrics.widthPixels * 0.18f
        val endX = if (left) metrics.widthPixels * 0.18f else metrics.widthPixels * 0.82f
        val path = Path().apply {
            moveTo(startX, y)
            lineTo(endX, y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 280))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun typeIntoFocusedOrFirstInput(textToType: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() in EvaSecurityGuard.BLOCKED_PACKAGES) return false

        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType)
            }
            return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        return findFirstEditableAndType(root, textToType)
    }

    private fun findFirstEditableAndType(node: AccessibilityNodeInfo?, textToType: String): Boolean {
        if (node == null) return false
        if (node.isEditable) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType)
            }
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        for (i in 0 until node.childCount) {
            if (findFirstEditableAndType(node.getChild(i), textToType)) return true
        }
        return false
    }

    fun scrollScreen(down: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() in EvaSecurityGuard.BLOCKED_PACKAGES) return false

        if (performScrollOnTree(root, down)) return true

        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val startY = if (down) metrics.heightPixels * 0.75f else metrics.heightPixels * 0.30f
        val endY = if (down) metrics.heightPixels * 0.25f else metrics.heightPixels * 0.75f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 320))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun performScrollOnTree(node: AccessibilityNodeInfo?, down: Boolean): Boolean {
        if (node == null) return false
        if (node.isScrollable) {
            val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (node.performAction(action)) return true
        }
        for (i in 0 until node.childCount) {
            if (performScrollOnTree(node.getChild(i), down)) return true
        }
        return false
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var current = node
        while (current != null) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return false
    }
}
