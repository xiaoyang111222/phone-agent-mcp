// SPDX-License-Identifier: Apache-2.0
package com.pansgo.phoneagent

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import com.pansgo.phoneagent.a11y.AgentAccessibilityService
import com.pansgo.phoneagent.a11y.PhoneActions
import com.pansgo.phoneagent.a11y.ScreenReader
import java.time.Instant
import org.json.JSONObject

class CmdException(val code: String, message: String) : Exception(message)

/**
 * Executes relay commands {id, method, params} and returns the result object.
 * Gates (phoneplan-review 4.3): armed window for act tools, local blacklist,
 * lock screen, accessibility off. Observe tools stay available unarmed.
 */
class CommandHandler(private val context: Context, private val store: Store) {

    private var reader: ScreenReader? = null
    private var actions: PhoneActions? = null
    private var boundService: AgentAccessibilityService? = null

    private fun service(): AgentAccessibilityService? {
        val svc = AgentAccessibilityService.current
        if (svc !== boundService) {
            boundService = svc
            reader = svc?.let { ScreenReader(it) }
            actions = svc?.let { PhoneActions(it) }
        }
        return svc
    }

    suspend fun handle(method: String, params: JSONObject): JSONObject {
        AgentState.audit("cmd $method")
        return try {
            when (method) {
                "device_status" -> deviceStatus()
                "phone_screen" -> phoneScreen(params)
                "phone_tap", "phone_type", "phone_swipe", "phone_key", "phone_open" -> act(method, params)
                "phone_run" -> throw CmdException("not_implemented", "phone_run deferred to M5")
                else -> throw CmdException("unknown_method", method)
            }
        } catch (e: CmdException) {
            AgentState.audit("$method -> ${e.code}")
            throw e
        }
    }

    private fun locked(): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun deviceStatus(): JSONObject {
        val battery = runCatching {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level >= 0) level * 100 / scale else -1
        }.getOrDefault(-1)
        return JSONObject()
            .put("armed", AgentState.isArmed())
            .put("armed_until", if (AgentState.armedUntilMs > 0)
                Instant.ofEpochMilli(AgentState.armedUntilMs).toString() else JSONObject.NULL)
            .put("locked", locked())
            .put("a11y_on", service() != null)
            .put("battery", battery)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
    }

    private fun requireScreenAccess(): Pair<ScreenReader, PhoneActions> {
        if (locked()) throw CmdException("device_locked", "device is locked")
        service() ?: throw CmdException("a11y_off", "accessibility service is off")
        val r = reader!!; val a = actions!!
        val pkg = r.activePackage()
        if (pkg != null && pkg in store.blacklist()) {
            throw CmdException("app_blocked", "app is blacklisted: $pkg")
        }
        return r to a
    }

    private suspend fun phoneScreen(params: JSONObject): JSONObject {
        val (r, a) = requireScreenAccess()
        val result = JSONObject().put("screen", r.readScreen())
        if (params.optBoolean("image", false)) {
            a.screenshotBase64()?.let { result.put("image_base64", it) }
        }
        return result
    }

    private suspend fun act(method: String, params: JSONObject): JSONObject {
        if (!AgentState.isArmed()) {
            throw CmdException("not_armed", "remote control not armed; owner must allow it in the app")
        }
        val (r, a) = requireScreenAccess()
        val result = when (method) {
            "phone_tap" -> {
                val nodeId = params.optString("node_id", "")
                val node = if (nodeId.isNotEmpty()) r.lastNodes[nodeId] else null
                val (x, y) = if (node != null) {
                    val box = android.graphics.Rect().also(node::getBoundsInScreen)
                    box.centerX().toFloat() to box.centerY().toFloat()
                } else if (params.has("x") && params.has("y")) {
                    params.getDouble("x").toFloat() to params.getDouble("y").toFloat()
                } else throw CmdException("unknown_method", "phone_tap needs x/y or node_id")
                val how = a.tap(x, y, node)
                    ?: throw CmdException("timeout", "tap gesture was cancelled")
                JSONObject().put("tapped", nodeId.ifEmpty { org.json.JSONArray(listOf(x.toInt(), y.toInt())) })
                    .put("via", how)
            }
            "phone_type" -> {
                val text = params.optString("text", "")
                val field = a.focusedField()
                    ?: throw CmdException("a11y_off", "no focused editable field")
                if (ScreenReader.isSensitive(field)) {
                    throw CmdException("forbidden", "refusing to type into a sensitive field")
                }
                val (how, committed) = a.typeText(field, text)
                    ?: throw CmdException("timeout", "text entry failed on all paths")
                JSONObject().put("committed", committed).put("via", how)
            }
            "phone_swipe" -> {
                val ok = a.swipe(
                    params.getDouble("x1").toFloat(), params.getDouble("y1").toFloat(),
                    params.getDouble("x2").toFloat(), params.getDouble("y2").toFloat(),
                    params.optLong("duration_ms", 300),
                )
                if (!ok) throw CmdException("timeout", "swipe gesture was cancelled")
                JSONObject().put("swiped", true)
            }
            "phone_key" -> {
                val key = params.optString("key", "")
                if (key !in setOf("back", "home", "enter", "backspace")) {
                    throw CmdException("forbidden", "key not allowed in v1: $key")
                }
                val how = a.key(key) ?: throw CmdException("timeout", "key press failed: $key")
                JSONObject().put("key", key).put("via", how)
            }
            "phone_open" -> {
                val app = params.optString("app", "")
                if (app in store.blacklist()) {
                    throw CmdException("app_blocked", "app is blacklisted: $app")
                }
                val pkg = a.openApp(app)
                    ?: throw CmdException("unknown_method", "app not found: $app")
                if (pkg in store.blacklist()) {
                    throw CmdException("app_blocked", "app is blacklisted: $pkg")
                }
                JSONObject().put("opened", pkg)
            }
            else -> throw CmdException("unknown_method", method)
        }
        a.awaitSettle()
        // Re-check blacklist after the action: the foreground app may have changed.
        val pkgAfter = r.activePackage()
        if (pkgAfter != null && pkgAfter in store.blacklist()) {
            result.put("screen", JSONObject()
                .put("app", pkgAfter).put("tree_sparse", true).put("nodes", org.json.JSONArray()))
        } else {
            result.put("screen", r.readScreen())
        }
        return result
    }
}
