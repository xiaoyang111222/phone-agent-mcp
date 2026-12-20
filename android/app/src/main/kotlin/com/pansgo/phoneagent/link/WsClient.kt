// SPDX-License-Identifier: Apache-2.0
package com.pansgo.phoneagent.link

import com.pansgo.phoneagent.AgentState
import com.pansgo.phoneagent.CmdException
import com.pansgo.phoneagent.CommandHandler
import com.pansgo.phoneagent.Store
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import kotlin.random.Random

/**
 * Outbound WSS link to the owner relay. Headers carry the device token and
 * device id; commands arrive as {id, method, params} and are answered with
 * {id, ok, result|error}. Reconnects with exponential backoff + jitter.
 */
class WsClient(
    private val store: Store,
    private val handler: CommandHandler,
    private val scope: CoroutineScope,
    private val onStatus: () -> Unit,
) {
    private val http = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var stopped = false
    private var loopJob: Job? = null
    // Commands run serially, matching the relay's per-device serialization.
    private val cmdDispatcher = Dispatchers.Default.limitedParallelism(1)

    fun start() {
        if (loopJob?.isActive == true) return
        stopped = false
        loopJob = scope.launch { connectLoop() }
    }

    fun stop() {
        stopped = true
        socket?.close(1000, "owner stopped")
        socket = null
        loopJob?.cancel()
        AgentState.connected = false
        onStatus()
    }

    fun restart() {
        stop()
        start()
    }

    private suspend fun connectLoop() {
        var backoffMs = 1_000L
        while (!stopped && scope.isActive) {
            val token = store.loadToken()
            if (token.isNullOrBlank()) {
                AgentState.lastError = "未填设备 Token"
                onStatus()
                delay(5_000)
                continue
            }
            val closed = kotlinx.coroutines.CompletableDeferred<Int>()
            val request = Request.Builder()
                .url(store.relayUrl)
                .header("Authorization", "Bearer $token")
                .header("x-device-id", store.deviceId)
                .build()
            socket = http.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    AgentState.connected = true
                    AgentState.lastError = ""
                    AgentState.audit("connected ${store.deviceId}")
                    onStatus()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    scope.launch(cmdDispatcher) { handleMessage(webSocket, text) }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!closed.isCompleted) closed.complete(code)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    AgentState.lastError = t.message ?: t.javaClass.simpleName
                    if (!closed.isCompleted) closed.complete(-1)
                }
            })
            val code = closed.await()
            AgentState.connected = false
            AgentState.audit("disconnected code=$code")
            onStatus()
            if (stopped) break
            // 4000 = replaced by a newer connection for this device_id: back off hard.
            val wait = if (code == 4000) 60_000L else backoffMs + Random.nextLong(0, 1000)
            delay(wait)
            backoffMs = minOf(backoffMs * 2, 60_000L)
            if (AgentState.connected) backoffMs = 1_000L
        }
    }

    private suspend fun handleMessage(webSocket: WebSocket, text: String) {
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        val id = msg.optString("id", "")
        val method = msg.optString("method", "")
        val params = msg.optJSONObject("params") ?: JSONObject()
        val reply = try {
            JSONObject().put("id", id).put("ok", true)
                .put("result", handler.handle(method, params))
        } catch (e: CmdException) {
            JSONObject().put("id", id).put("ok", false)
                .put("error", JSONObject().put("code", e.code).put("message", e.message ?: e.code))
        } catch (e: Exception) {
            JSONObject().put("id", id).put("ok", false)
                .put("error", JSONObject().put("code", "timeout")
                    .put("message", e.message ?: e.javaClass.simpleName))
        }
        webSocket.send(reply.toString())
    }
}
