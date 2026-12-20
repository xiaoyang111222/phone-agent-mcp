// SPDX-License-Identifier: Apache-2.0
package com.pansgo.phoneagent

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.pansgo.phoneagent.a11y.AgentAccessibilityService
import com.pansgo.phoneagent.link.AgentService

/** Settings + armed-window control. Plain views, no Compose, to keep the PoC small. */
class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var statusView: TextView
    private lateinit var auditView: TextView
    private lateinit var deviceIdField: EditText
    private lateinit var tokenField: EditText
    private lateinit var relayField: EditText
    private lateinit var blacklistField: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        fun label(text: String) = TextView(this).apply { this.text = text; textSize = 15f }
        fun field(hint: String, value: String, password: Boolean = false) = EditText(this).apply {
            this.hint = hint
            setText(value)
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        fun button(text: String, onClick: () -> Unit) = Button(this).apply {
            this.text = text
            setOnClickListener { onClick() }
        }

        root.addView(TextView(this).apply { text = "Phone Agent"; textSize = 22f })
        statusView = label("")
        root.addView(statusView)
        root.addView(label(
            "屏幕文本与截图会经你配置的中转服务器发送给远程智能体。" +
                "默认未武装：只有点「允许远程控制」后的 15 分钟内才能点按/输入。"
        ))

        root.addView(label("设备 ID"))
        deviceIdField = field("phone-1", store.deviceId)
        root.addView(deviceIdField)
        root.addView(label("设备 Token（存入 Keystore 加密区）"))
        tokenField = field(if (store.hasToken()) "已保存，留空不改" else "粘贴设备 Token", "", password = true)
        root.addView(tokenField)
        root.addView(label("中转地址"))
        relayField = field(Store.DEFAULT_RELAY, store.relayUrl)
        root.addView(relayField)
        root.addView(button("保存并连接") {
            store.deviceId = deviceIdField.text.toString()
            store.relayUrl = relayField.text.toString()
            if (tokenField.text.isNotBlank()) store.saveToken(tokenField.text.toString())
            tokenField.setText("")
            AgentService.start(this, AgentService.ACTION_RECONNECT)
            toast("已保存，正在连接")
            refresh()
        })

        root.addView(button("允许远程控制 15 分钟") {
            AgentState.arm(15)
            if (!AgentService.running) AgentService.start(this)
            AgentService.start(this, AgentService.ACTION_REFRESH)
            toast("已武装 15 分钟")
            refresh()
        })
        root.addView(button("立即停止远程控制") {
            AgentState.disarm()
            AgentService.start(this, AgentService.ACTION_REFRESH)
            refresh()
        })
        root.addView(button("打开无障碍设置") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })

        root.addView(label("应用黑名单（每行一个包名，命中拒绝读屏与操作）"))
        blacklistField = field("", store.blacklistText).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 8
        }
        root.addView(blacklistField)
        root.addView(button("保存黑名单") {
            store.blacklistText = blacklistField.text.toString()
            toast("黑名单已保存")
        })

        root.addView(label("最近操作记录"))
        auditView = label("")
        root.addView(auditView)

        setContentView(ScrollView(this).apply { addView(root) })
        if (store.hasToken() && !AgentService.running) AgentService.start(this)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val a11y = AgentAccessibilityService.current != null
        val armed = if (AgentState.isArmed()) "已武装，剩余 ${AgentState.armedRemainingSec()} 秒" else "未武装"
        val conn = if (AgentState.connected) "已连接中转" else "未连接${AgentState.lastError.let { if (it.isEmpty()) "" else "（$it）" }}"
        statusView.text = "状态：$conn；无障碍${if (a11y) "已开" else "未开"}；$armed；Token${if (store.hasToken()) "已保存" else "未填"}"
        auditView.text = AgentState.auditText()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
