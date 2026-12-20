// SPDX-License-Identifier: Apache-2.0
// Adapted from MuseDive ScreenTreeReader (Apache-2.0): topmost window first,
// covered nodes left out, password fields never read. Output shape follows the
// phone-relay protocol: screen:{app, tree_sparse, nodes:[{id,text,bounds,...}]}
// with bounds in screen pixels. Extra masking per phoneplan-review 4.3(4).
package com.pansgo.phoneagent.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject

class ScreenReader(private val service: AccessibilityService) {

    /** Node refs from the most recent read, keyed by the id handed to the caller. */
    val lastNodes = mutableMapOf<String, AccessibilityNodeInfo>()

    fun activePackage(): String? = service.rootInActiveWindow?.packageName?.toString()

    fun readScreen(): JSONObject {
        lastNodes.clear()
        val nodes = JSONArray()
        val covering = mutableListOf<Rect>()
        var seq = 0
        for (window in service.windows.sortedByDescending { it.layer }) {
            when (window.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> {
                    covering += Rect().also(window::getBoundsInScreen)
                    continue
                }
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> continue
            }
            val bounds = Rect().also(window::getBoundsInScreen)
            val root = window.root ?: continue
            val budget = intArrayOf(MAX_NODES)
            collect(root, bounds, covering.toList(), budget) { node, box, text, hint ->
                seq++
                val id = "n$seq"
                lastNodes[id] = node
                val item = JSONObject()
                    .put("id", id)
                    .put("text", text)
                    .put("bounds", JSONArray(listOf(box.left, box.top, box.right, box.bottom)))
                    .put("clickable", node.isClickable)
                if (hint.isNotEmpty()) item.put("hint", hint)
                if (node.isEditable) item.put("editable", true)
                if (node.isFocused) item.put("focused", true)
                if (node.isPassword) item.put("password", true)
                nodes.put(item)
            }
            covering += bounds
        }
        val app = activePackage() ?: ""
        return JSONObject()
            .put("app", app)
            .put("tree_sparse", nodes.length() < SPARSE_THRESHOLD)
            .put("nodes", nodes)
    }

    private fun collect(
        node: AccessibilityNodeInfo,
        window: Rect,
        above: List<Rect>,
        budget: IntArray,
        emit: (AccessibilityNodeInfo, Rect, String, String) -> Unit,
    ) {
        if (budget[0]-- <= 0) return
        if (node.isVisibleToUser) item(node, window, above)?.let { (box, text, hint) -> emit(node, box, text, hint) }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, window, above, budget, emit)
        }
    }

    private fun item(node: AccessibilityNodeInfo, window: Rect, above: List<Rect>): Triple<Rect, String, String>? {
        val sensitive = isSensitive(node)
        val showingHint = node.isShowingHintText
        val hintText = node.hintText?.toString().orEmpty()
        val text = when {
            node.isPassword || sensitive -> MASK
            showingHint -> ""
            else -> node.text?.toString().orEmpty()
        }.ifBlank {
            if (node.isEditable && hintText.isNotBlank()) "" else node.contentDescription?.toString().orEmpty()
        }
        val hint = if (node.isEditable) hintText else ""
        if (text.isBlank() && hint.isBlank() && !node.isEditable) return null
        val box = Rect().also(node::getBoundsInScreen)
        if (!box.intersect(window)) return null
        if (above.any { it.contains(box.centerX(), box.centerY()) }) return null
        return Triple(box, text, hint)
    }

    companion object {
        const val MASK = "•••"
        private const val MAX_NODES = 4_000
        private const val SPARSE_THRESHOLD = 3
        private val SENSITIVE_WORDS = listOf(
            "密码", "password", "pin", "验证码", "cvv", "卡号", "身份证", "otp", "verification code",
        )

        /** Review 4.3(4): mask beyond isPassword — hint/viewId/contentDescription keywords. */
        fun isSensitive(node: AccessibilityNodeInfo): Boolean {
            if (node.isPassword) return true
            val hay = listOfNotNull(
                node.hintText?.toString(),
                node.viewIdResourceName,
                node.contentDescription?.toString(),
            ).joinToString(" ").lowercase()
            return SENSITIVE_WORDS.any { hay.contains(it) }
        }
    }
}
