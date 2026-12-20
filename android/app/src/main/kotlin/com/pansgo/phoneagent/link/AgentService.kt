// SPDX-License-Identifier: Apache-2.0
package com.pansgo.phoneagent.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.pansgo.phoneagent.AgentState
import com.pansgo.phoneagent.CommandHandler
import com.pansgo.phoneagent.MainActivity
import com.pansgo.phoneagent.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Foreground service holding the outbound WSS link; notification shows armed state and a stop action. */
class AgentService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var client: WsClient

    override fun onCreate() {
        super.onCreate()
        val store = Store(this)
        client = WsClient(store, CommandHandler(this, store), scope) { updateNotification() }
        startForegroundWith(notification())
        client.start()
        // Refresh the armed countdown in the notification once a minute.
        scope.launch {
            while (true) { delay(60_000); updateNotification() }
        }
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { AgentState.disarm(); stopSelf() }
            ACTION_RECONNECT -> client.restart()
            ACTION_REFRESH -> updateNotification()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        client.stop()
        scope.cancel()
        running = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundWith(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notification())
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Phone Agent", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, AgentService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val status = when {
            AgentState.isArmed() -> "远程控制已允许，剩余约 ${AgentState.armedRemainingSec() / 60} 分钟"
            AgentState.connected -> "已连接中转，未武装（只能读状态）"
            else -> "未连接中转${if (AgentState.lastError.isNotEmpty()) "：${AgentState.lastError}" else ""}"
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Phone Agent")
            .setContentText(status)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL = "phone_agent"
        private const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.pansgo.phoneagent.STOP"
        const val ACTION_RECONNECT = "com.pansgo.phoneagent.RECONNECT"
        const val ACTION_REFRESH = "com.pansgo.phoneagent.REFRESH"

        @Volatile var running: Boolean = false
            private set

        fun start(context: Context, action: String? = null) {
            val intent = Intent(context, AgentService::class.java).setAction(action)
            context.startForegroundService(intent)
        }
    }
}
