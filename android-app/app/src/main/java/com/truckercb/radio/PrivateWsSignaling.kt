package com.truckercb.radio

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Direct WebSocket signaling + binary relay client for Mic Game's own Node server (`server/server.js`).
 * Falls back cleanly to MqttWsSignaling when unconfigured or unreachable.
 */
class PrivateWsSignaling(
    private val httpClient: OkHttpClient,
    private val listener: Listener
) {
    interface Listener {
        fun onConnected()
        fun onPrimaryUnavailable()
        fun onJoinedSnapshot(peers: JSONArray?, iceServers: JSONArray?)
        fun onControlMessage(payload: String)
        fun onAudioMessage(payload: ByteArray)
        fun onDisconnected(reason: String)
    }

    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var pingTask: ScheduledFuture<*>? = null
    private var connectTimeoutTask: ScheduledFuture<*>? = null

    @Volatile
    private var webSocket: WebSocket? = null
    @Volatile
    private var activeGen = 0
    @Volatile
    private var joined = false
    @Volatile
    private var closedByUser = false

    private var serverUrl: String = ""
    private var roomCode: String = ""
    private var peerId: String = ""
    private var nickname: String = ""

    fun connect(url: String, room: String, myPeerId: String, name: String) {
        closedByUser = false
        joined = false
        connectTimeoutTask?.cancel(false)
        stopPing()
        try {
            webSocket?.close(1000, "reconnect")
        } catch (_: Throwable) {
        }
        webSocket = null

        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("ws://") && !cleanUrl.startsWith("wss://")) {
            listener.onPrimaryUnavailable()
            return
        }

        val myGen = ++activeGen
        serverUrl = cleanUrl
        roomCode = room
        peerId = myPeerId
        nickname = name

        connectTimeoutTask = scheduler.schedule({
            if (!closedByUser && myGen == activeGen && !joined) {
                try {
                    webSocket?.cancel()
                } catch (_: Throwable) {
                }
                webSocket = null
                listener.onPrimaryUnavailable()
            }
        }, 3500, TimeUnit.MILLISECONDS)

        val req = Request.Builder().url(cleanUrl).build()
        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closedByUser || myGen != activeGen) {
                    webSocket.close(1000, "stale")
                    return
                }
                val joinObj = JSONObject().apply {
                    put("type", "join")
                    put("room", roomCode)
                    put("peerId", peerId)
                    put("name", nickname)
                }
                webSocket.send(joinObj.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (closedByUser || myGen != activeGen) return
                try {
                    val obj = JSONObject(text)
                    val type = obj.optString("type")
                    if (type == "joined") {
                        connectTimeoutTask?.cancel(false)
                        if (!joined) {
                            joined = true
                            startPing()
                            listener.onConnected()
                        }
                        listener.onJoinedSnapshot(
                            obj.optJSONArray("peers"),
                            obj.optJSONArray("iceServers")
                        )
                        return
                    }
                    if (type == "pong") return
                    listener.onControlMessage(text)
                } catch (_: Throwable) {
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!closedByUser && myGen == activeGen) {
                    listener.onAudioMessage(bytes.toByteArray())
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (myGen != activeGen) return
                connectTimeoutTask?.cancel(false)
                stopPing()
                if (!closedByUser) {
                    if (!joined) {
                        listener.onPrimaryUnavailable()
                    } else {
                        joined = false
                        listener.onDisconnected("انقطع الخادم الخاص - تحويل للاحتياطي...")
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (myGen != activeGen) return
                connectTimeoutTask?.cancel(false)
                stopPing()
                if (!closedByUser && joined) {
                    joined = false
                    listener.onDisconnected("انقطع الخادم الخاص - إعادة الربط...")
                }
            }
        })
    }

    fun publishControl(payload: String) {
        if (!joined) return
        webSocket?.send(payload)
    }

    fun publishAudio(payload: ByteArray) {
        if (!joined) return
        val ws = webSocket ?: return
        if (ws.queueSize() > 16_000L) return
        ws.send(payload.toByteString())
    }

    fun disconnect() {
        closedByUser = true
        joined = false
        activeGen++
        connectTimeoutTask?.cancel(false)
        stopPing()
        try {
            webSocket?.send(JSONObject().apply { put("type", "bye") }.toString())
            webSocket?.close(1000, "bye")
        } catch (_: Throwable) {
        }
        webSocket = null
    }

    fun release() {
        disconnect()
        scheduler.shutdownNow()
    }

    private fun startPing() {
        stopPing()
        pingTask = scheduler.scheduleAtFixedRate({
            try {
                webSocket?.send("{\"type\":\"ping\"}")
            } catch (_: Throwable) {
            }
        }, 15, 15, TimeUnit.SECONDS)
    }

    private fun stopPing() {
        pingTask?.cancel(false)
        pingTask = null
    }
}
