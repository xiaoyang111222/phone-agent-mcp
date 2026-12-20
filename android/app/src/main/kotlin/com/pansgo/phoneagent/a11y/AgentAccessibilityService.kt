// SPDX-License-Identifier: Apache-2.0
// Adapted from MuseDive PilotAccessibilityService (Apache-2.0): only timestamps
// events for the settle wait; reading/acting happens on command.
package com.pansgo.phoneagent.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.pansgo.phoneagent.AgentState

class AgentAccessibilityService : AccessibilityService() {
    @Volatile var lastEventMs: Long = 0L
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = this
        lastEventMs = SystemClock.uptimeMillis()
        AgentState.audit("accessibility connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastEventMs = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (current === this) current = null
        AgentState.audit("accessibility unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        @Volatile var current: AgentAccessibilityService? = null
            private set
    }
}
