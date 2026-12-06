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
 * Minimal, zero-dependency MQTT 3.1.1 over WebSocket (WSS) signaling transport.
 * Uses free public MQTT brokers so no personal server or credit card is ever needed.
 */
class MqttWsSignaling(
    private val httpClient: OkHttpClient,
    private val brokers: List<String> = listOf(
        "wss://broker.emqx.io:8084/mqtt",
        "wss://broker.hivemq.com:8884/mqtt"
    ),
    private val listener: Listener
) {
    interface Listener {
        fun onConnected()
        fun onMessage(payload: String)
        fun onDisconnected(reason: String)
    }

    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var pingTask: ScheduledFuture<*>? = null
    private var webSocket: WebSocket? = null
    private var topic: String = ""
    private var clientId: String = ""
    private var willPayload: String = ""
    private var brokerIndex = 0
    @Volatile
    private var closedByUser = false

    fun connect(roomTopic: String, peerId: String, lwtPayload: String) {
        closedByUser = false
        topic = roomTopic
        clientId = "tcb_$peerId"
        willPayload = lwtPayload
        brokerIndex = 0
        connectNextBroker()
    }

    private fun connectNextBroker() {
        if (closedByUser) return
        if (brokerIndex >= brokers.size) {
            listener.onDisconnected("تعذر الاتصال بشبكة الربط المجانية")
            return
        }
        val url = brokers[brokerIndex++]
        val req = Request.Builder()
            .url(url)
            .header("Sec-WebSocket-Protocol", "mqtt")
            .build()

        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(buildConnectPacket(clientId, topic, willPayload).toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                parseMqttPackets(bytes.toByteArray())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                stopPing()
                if (!closedByUser) {
                    connectNextBroker()
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                stopPing()
                if (!closedByUser) {
                    listener.onDisconnected("انقطع الاتصال")
                }
            }
        })
    }

    fun publish(payload: String) {
        if (topic.isEmpty()) return
        webSocket?.send(buildPublishPacket(topic, payload).toByteString())
    }

    fun disconnect() {
        closedByUser = true
        stopPing()
        try {
            webSocket?.send(byteArrayOf(0xE0.toByte(), 0x00).toByteString()) // DISCONNECT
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
        }, 20, 20, TimeUnit.SECONDS)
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
                        webSocket?.send(buildSubscribePacket(1, topic).toByteString())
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
                        var pos = idx + 2 + topicLen
                        if (qos > 0) pos += 2
                        val payloadLen = (idx + remainingLen) - pos
                        if (payloadLen > 0 && pos >= idx && pos + payloadLen <= data.size) {
                            val text = String(data, pos, payloadLen, Charsets.UTF_8)
                            listener.onMessage(text)
                        }
                    }
                }
            }
            idx += remainingLen
        }
    }

    private fun buildConnectPacket(clientId: String, willTopic: String, willMsg: String): ByteArray {
        val body = ByteArrayOutputStream()
        // Protocol Name: MQTT
        writeUtf8(body, "MQTT")
        body.write(4) // Level 3.1.1
        body.write(0x06) // CleanSession (0x02) + WillFlag (0x04)
        body.write(0x00)
        body.write(0x28) // KeepAlive 40s
        writeUtf8(body, clientId)
        writeUtf8(body, willTopic)
        writeUtf8(body, willMsg)
        return wrapPacket(0x10, body.toByteArray())
    }

    private fun buildSubscribePacket(packetId: Int, topicFilter: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write((packetId ushr 8) and 0xFF)
        body.write(packetId and 0xFF)
        writeUtf8(body, topicFilter)
        body.write(0x00) // QoS 0
        return wrapPacket(0x82, body.toByteArray())
    }

    private fun buildPublishPacket(topicName: String, payload: String): ByteArray {
        val body = ByteArrayOutputStream()
        writeUtf8(body, topicName)
        body.write(payload.toByteArray(Charsets.UTF_8))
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
