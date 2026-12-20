// SPDX-License-Identifier: Apache-2.0
package com.pansgo.phoneagent

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Armed window + connection status + local audit trail. Default state is NOT armed. */
object AgentState {
    @Volatile var armedUntilMs: Long = 0L
    @Volatile var connected: Boolean = false
    @Volatile var lastError: String = ""

    fun arm(minutes: Int = 15) {
        armedUntilMs = System.currentTimeMillis() + minutes * 60_000L
        audit("armed ${minutes}min")
    }

    fun disarm() {
        armedUntilMs = 0L
        audit("disarmed")
    }

    fun isArmed(): Boolean = System.currentTimeMillis() < armedUntilMs

    fun armedRemainingSec(): Long =
        maxOf(0L, (armedUntilMs - System.currentTimeMillis()) / 1000)

    private val auditLog = ArrayDeque<String>()

    @Synchronized
    fun audit(entry: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        auditLog.addLast("$ts $entry")
        while (auditLog.size > 50) auditLog.removeFirst()
    }

    @Synchronized
    fun auditText(): String = auditLog.reversed().joinToString("\n")
}
