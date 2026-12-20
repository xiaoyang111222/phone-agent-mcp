// SPDX-License-Identifier: Apache-2.0
// Adapted from MuseDive GestureDriver / TextEntry / GlobalKeys / AppLauncher /
// Screenshotter (Apache-2.0), trimmed to the v1 tool set. Coordinates are
// screen pixels, matching ScreenReader bounds.
package com.pansgo.phoneagent.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.util.Base64
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

class PhoneActions(private val service: AgentAccessibilityService) {

    private companion object { const val TAP_MS = 50L }

    // ---- gestures (GestureDriver) ----

    suspend fun tap(x: Float, y: Float, node: AccessibilityNodeInfo?): String? {
        if (node != null) {
            clickableAncestor(node, x.toInt(), y.toInt(), AccessibilityNodeInfo.ACTION_CLICK)?.let {
                if (it.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "click_action"
            }
        }
        val gesture = GestureDescription.Builder()
            .addStroke(stroke(x, y, x, y, TAP_MS)).build()
        return if (dispatch(gesture)) "gesture" else null
    }

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(stroke(x1, y1, x2, y2, durationMs.coerceIn(50, 2000))).build()
        return dispatch(gesture)
    }

    private fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, duration: Long) =
        GestureDescription.StrokeDescription(
            Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, 0, duration.coerceAtLeast(1)
        )

    private fun clickableAncestor(node: AccessibilityNodeInfo, x: Int, y: Int, action: Int): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth++ < 12) {
            if (current.actionList.any { it.id == action }) {
                val box = Rect().also(current::getBoundsInScreen)
                return if (box.contains(x, y)) current else null
            }
            current = current.parent
        }
        return null
    }

    private suspend fun dispatch(gesture: GestureDescription): Boolean = suspendCancellableCoroutine { cont ->
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }
        if (!service.dispatchGesture(gesture, callback, null) && cont.isActive) cont.resume(false)
    }

    // ---- text entry (TextEntry): set_text -> paste -> IME commit, then read back ----

    fun focusedField(): AccessibilityNodeInfo? {
        val node = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        return if (node.isEditable) node else null
    }

    /** Returns (method, committedText) or null. Refuses sensitive fields upstream. */
    suspend fun typeText(node: AccessibilityNodeInfo, text: String): Pair<String, String>? {
        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val target = existing + text
        // 1) ACTION_SET_TEXT with full value
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, target)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            select(node, target.length, target.length)
            return "set_text" to readBack(node, target)
        }
        // 2) clipboard paste (clip marked sensitive on Android 13+)
        if (paste(node, text)) return "paste" to readBack(node, target)
        // 3) accessibility IME commit (Android 13+)
        if (imeCommit(text)) return "ime_commit" to readBack(node, target)
        return null
    }

    private fun readBack(node: AccessibilityNodeInfo, fallback: String): String {
        node.refresh()
        val now = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        return now.ifEmpty { fallback }
    }

    private suspend fun paste(node: AccessibilityNodeInfo, text: String): Boolean {
        val clip = ClipData.newPlainText("PhoneAgent", text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        val clipboard = service.getSystemService(ClipboardManager::class.java)
        val set = withContext(Dispatchers.Main) {
            runCatching { clipboard.setPrimaryClip(clip) }.isSuccess
        }
        if (!set) return false
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun imeCommit(text: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val connection = service.inputMethod?.currentInputConnection ?: return false
        connection.commitText(text, 1, null)
        return true
    }

    fun select(node: AccessibilityNodeInfo, start: Int, end: Int): Boolean {
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }

    // ---- keys (GlobalKeys, narrowed to back/home/enter/backspace) ----

    fun key(name: String): String? = when (name) {
        "back" -> if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) "global_action" else null
        "home" -> if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) "global_action" else null
        "enter" -> enter()
        "backspace" -> backspace()
        else -> null
    }

    private fun enter(): String? {
        val node = focusedField()
        if (node != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            node.refresh()
            val imeEnter = AccessibilityAction.ACTION_IME_ENTER
            if (node.actionList.any { it.id == imeEnter.id } && node.performAction(imeEnter.id)) {
                return "ime_enter_action"
            }
        }
        return if (sendKey(KeyEvent.KEYCODE_ENTER)) "ime_key" else null
    }

    private fun backspace(): String? {
        if (sendKey(KeyEvent.KEYCODE_DEL)) return "ime_key"
        val node = focusedField() ?: return null
        if (node.isPassword) return null
        val text = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        if (text.isEmpty()) return "set_text"
        val caret = node.textSelectionStart.takeIf { it in 1..text.length } ?: text.length
        val next = text.removeRange(caret - 1, caret)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next)
        }
        return if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            select(node, caret - 1, caret - 1); "set_text"
        } else null
    }

    private fun sendKey(keyCode: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val connection = service.inputMethod?.currentInputConnection ?: return false
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return true
    }

    // ---- launch (AppLauncher): by package name or launcher label ----

    fun openApp(app: String): String? {
        val pm = service.packageManager
        val pkg = when {
            pm.getLaunchIntentForPackage(app) != null -> app
            else -> {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0)
                    .firstOrNull { it.loadLabel(pm).toString().equals(app, ignoreCase = true) }
                    ?.activityInfo?.packageName
            }
        } ?: return null
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return if (runCatching { service.startActivity(intent) }.isSuccess) pkg else null
    }

    // ---- screenshot (Screenshotter): JPEG base64, longest side capped ----

    private val shotExecutor = Executors.newSingleThreadExecutor()

    suspend fun screenshotBase64(maxSide: Int = 1080, quality: Int = 70): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        var bitmap = takeShot()
        if (bitmap == null) { delay(400); bitmap = takeShot() }
        val shot = bitmap ?: return null
        val scale = minOf(1.0, maxSide.toDouble() / maxOf(shot.width, shot.height))
        val scaled = if (scale < 1.0) {
            Bitmap.createScaledBitmap(shot, (shot.width * scale).toInt(), (shot.height * scale).toInt(), true)
        } else shot
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private suspend fun takeShot(): Bitmap? = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY, shotExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                    val software = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                    hardware?.recycle()
                    buffer.close()
                    if (cont.isActive) cont.resume(software)
                }
                override fun onFailure(errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        )
    }

    /** Wait until accessibility events go quiet (settle), capped. */
    suspend fun awaitSettle(quietMs: Long = 400, maxMs: Long = 2500) {
        val start = android.os.SystemClock.uptimeMillis()
        while (android.os.SystemClock.uptimeMillis() - start < maxMs) {
            if (android.os.SystemClock.uptimeMillis() - service.lastEventMs >= quietMs) return
            delay(80)
        }
    }
}
