package com.truckercb.radio

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Minimal MQTT 3.1.1 over WebSocket transport pinned to the HiveMQ cluster
 * (WSS 8884 -> WS 8000 -> fast auto-retry) so every user in a room always reaches
 * the exact same signaling cluster for WebRTC handshake & fallback relay.
 */
class MqttWsSignaling(
    private val httpClient: OkHttpClient,
    private val brokers: List<String> = listOf(
        "wss://broker.hivemq.com:8884/mqtt",
        "ws://broker.hivemq.com:8000/mqtt"
    ),
    private val listener: Listener
) {
    interface Listener {
        fun onConnected()
        fun onControlMessage(payload: String)
        fun onAudioMessage(payload: ByteArray)
        fun onDisconnected(reason: String)
    }

    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var pingTask: ScheduledFuture<*>? = null
    private var reconnectTask: ScheduledFuture<*>? = null
    @Volatile
    private var webSocket: WebSocket? = null
    @Volatile
    private var activeGen = 0
    private var ctrlTopic: String = ""
    private var audioTopic: String = ""
    private var clientId: String = ""
    private var willPayload: String = ""
    private var brokerIndex = 0
    @Volatile
    private var closedByUser = false

    fun connect(roomPrefix: String, peerId: String, lwtPayload: String) {
        closedByUser = false
        reconnectTask?.cancel(false)
        stopPing()
        try {
            webSocket?.close(1000, "reconnect")
        } catch (_: Throwable) {
        }
        webSocket = null

        val myGen = ++activeGen
        ctrlTopic = "$roomPrefix/ctrl"
        audioTopic = "$roomPrefix/aud"
        clientId = "mg_${peerId}_${System.currentTimeMillis() % 10000}"
        willPayload = lwtPayload
        brokerIndex = 0
        connectNextBroker(myGen)
    }

    private fun connectNextBroker(gen: Int) {
        if (closedByUser || gen != activeGen) return
        if (brokerIndex >= brokers.size) {
            listener.onDisconnected("إعادة المحاولة...")
            brokerIndex = 0
            reconnectTask = scheduler.schedule({
                if (!closedByUser && gen == activeGen) connectNextBroker(gen)
            }, 1500, TimeUnit.MILLISECONDS)
            return
        }
        val url = brokers[brokerIndex++]
        val req = Request.Builder()
            .url(url)
            .header("Sec-WebSocket-Protocol", "mqtt")
            .build()

        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closedByUser || gen != activeGen) {
                    webSocket.close(1000, "stale")
                    return
                }
                webSocket.send(buildConnectPacket(clientId, ctrlTopic, willPayload).toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!closedByUser && gen == activeGen) {
                    parseMqttPackets(bytes.toByteArray())
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (gen != activeGen) return
                stopPing()
                if (!closedByUser) {
                    connectNextBroker(gen)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (gen != activeGen) return
                stopPing()
                if (!closedByUser) {
                    listener.onDisconnected("انقطع الاتصال - إعادة الربط...")
                    brokerIndex = 0
                    reconnectTask = scheduler.schedule({
                        if (!closedByUser && gen == activeGen) connectNextBroker(gen)
                    }, 1000, TimeUnit.MILLISECONDS)
                }
            }
        })
    }

    fun publishControl(payload: String) {
        if (ctrlTopic.isEmpty()) return
        webSocket?.send(buildPublishPacket(ctrlTopic, payload.toByteArray(Charsets.UTF_8)).toByteString())
    }

    fun publishAudio(payload: ByteArray) {
        if (audioTopic.isEmpty()) return
        val ws = webSocket ?: return
        // Drop stale fallback frames if WebSocket send queue is backed up (>16KB) to keep latency low
        if (ws.queueSize() > 16_000L) return
        ws.send(buildPublishPacket(audioTopic, payload).toByteString())
    }

    fun disconnect() {
        closedByUser = true
        activeGen++
        reconnectTask?.cancel(false)
        stopPing()
        try {
            webSocket?.send(byteArrayOf(0xE0.toByte(), 0x00).toByteString())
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
                webSocket?.send(byteArrayOf(0xC0.toByte(), 0x00).toByteString())
            } catch (_: Throwable) {
            }
        }, 12, 12, TimeUnit.SECONDS)
    }

    private fun stopPing() {
        pingTask?.cancel(false)
        pingTask = null
    }

    private fun parseMqttPackets(data: ByteArray) {
        var idx = 0
        while (idx < data.size) {
            val header = data[idx++].toInt() and 0xFF
            var multiplier = 1
            var remainingLen = 0
            var encodedByte: Int
            do {
                if (idx >= data.size) return
                encodedByte = data[idx++].toInt() and 0xFF
                remainingLen += (encodedByte and 127) * multiplier
                multiplier *= 128
            } while ((encodedByte and 128) != 0)

            if (idx + remainingLen > data.size) return
            val packetType = header and 0xF0

            when (packetType) {
                0x20 -> { // CONNACK
                    if (remainingLen >= 2 && data[idx + 1].toInt() == 0) {
                        webSocket?.send(buildSubscribePacket(1, listOf(ctrlTopic, audioTopic)).toByteString())
                        startPing()
                    }
                }
                0x90 -> { // SUBACK
                    listener.onConnected()
                }
                0x30 -> { // PUBLISH
                    val qos = (header ushr 1) and 0x03
                    if (remainingLen >= 2) {
                        val topicLen = ((data[idx].toInt() and 0xFF) shl 8) or (data[idx + 1].toInt() and 0xFF)
                        val topicStart = idx + 2
                        var pos = topicStart + topicLen
                        if (qos > 0) pos += 2
                        val payloadLen = (idx + remainingLen) - pos
                        if (payloadLen > 0 && pos >= idx && pos + payloadLen <= data.size) {
                            val msgTopic = String(data, topicStart, topicLen, Charsets.UTF_8)
                            if (msgTopic == audioTopic) {
                                listener.onAudioMessage(data.copyOfRange(pos, pos + payloadLen))
                            } else {
                                listener.onControlMessage(String(data, pos, payloadLen, Charsets.UTF_8))
                            }
                        }
                    }
                }
            }
            idx += remainingLen
        }
    }

    private fun buildConnectPacket(clientId: String, willTopic: String, willMsg: String): ByteArray {
        val body = ByteArrayOutputStream()
        writeUtf8(body, "MQTT")
        body.write(4)
        body.write(0x06)
        body.write(0x00)
        body.write(0x28)
        writeUtf8(body, clientId)
        writeUtf8(body, willTopic)
        writeUtf8(body, willMsg)
        return wrapPacket(0x10, body.toByteArray())
    }

    private fun buildSubscribePacket(packetId: Int, topics: List<String>): ByteArray {
        val body = ByteArrayOutputStream()
        body.write((packetId ushr 8) and 0xFF)
        body.write(packetId and 0xFF)
        for (t in topics) {
            writeUtf8(body, t)
            body.write(0x00)
        }
        return wrapPacket(0x82, body.toByteArray())
    }

    private fun buildPublishPacket(topicName: String, payload: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        writeUtf8(body, topicName)
        body.write(payload)
        return wrapPacket(0x30, body.toByteArray())
    }

    private fun writeUtf8(out: ByteArrayOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        out.write((bytes.size ushr 8) and 0xFF)
        out.write(bytes.size and 0xFF)
        out.write(bytes)
    }

    private fun wrapPacket(headerByte: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(headerByte)
        var len = body.size
        do {
            var digit = len % 128
            len /= 128
            if (len > 0) digit = digit or 128
            out.write(digit)
        } while (len > 0)
        out.write(body)
        return out.toByteArray()
    }
}
