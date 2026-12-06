package com.truckercb.radio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.tanh

/**
 * Pure WSS-Relay Walkie-Talkie Voice Engine (No local P2P / No NAT issues):
 * - Always relays over TLS WebSocket (works across any network, USB tethering, & PC emulators)
 * - 8 kHz IMA-ADPCM 4-bit compression (32 kbps = ~3.6 MB/hour at 25% talk time, 0 bytes when silent)
 * - Built-in CB Radio voice filter (350-3000 Hz) + Mic Gain
 */
class VoiceEngine(
    @Suppress("UNUSED_PARAMETER") context: Context,
    private val listener: Listener
) {

    interface Listener {
        fun onConnectionState(connected: Boolean, peerCount: Int, statusText: String)
        fun onRemoteTalking(peerName: String, talking: Boolean)
        fun onError(message: String)
    }

    private val sampleRate = 8000
    private val frameSamples = 640 // 80ms per packet (~323 bytes ADPCM)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val peers = ConcurrentHashMap<String, String>()
    private val activeTalkers = ConcurrentHashMap<String, String>()

    private val myPeerIdBytes: ByteArray = UUID.randomUUID().toString()
        .replace("-", "").take(10).toByteArray(Charsets.US_ASCII)
    private val myPeerId: String = String(myPeerIdBytes, Charsets.US_ASCII)
    private var myNickname: String = "سائق"

    @Volatile
    private var isConnected = false
    @Volatile
    private var isTransmitting = false
    @Volatile
    private var released = false

    @Volatile
    var micGain: Float = 1.0f
    @Volatile
    var radioEffectEnabled: Boolean = true

    private var hpPrevIn = 0f
    private var hpPrevOut = 0f
    private var lpPrevOut = 0f

    private var txThread: Thread? = null
    private var rxTrack: AudioTrack? = null

    private val signaling = MqttWsSignaling(
        httpClient = httpClient,
        listener = object : MqttWsSignaling.Listener {
            override fun onConnected() {
                isConnected = true
                ensureAudioTrack()
                sendControl(JSONObject().apply {
                    put("type", "hello")
                    put("from", myPeerId)
                    put("name", myNickname)
                })
                notifyState()
            }

            override fun onControlMessage(payload: String) {
                handleControlMessage(payload)
            }

            override fun onAudioMessage(payload: ByteArray) {
                handleAudioPacket(payload)
            }

            override fun onDisconnected(reason: String) {
                isConnected = false
                listener.onConnectionState(false, peers.size, reason)
            }
        }
    )

    fun connect(roomCode: String, nickname: String) {
        disconnect()
        myNickname = nickname
        listener.onConnectionState(false, 0, "جاري الاتصال...")

        val cleanRoom = roomCode.trim().uppercase().replace(Regex("[^0-9A-Z_-]"), "")
        val prefix = "micgame/v1/$cleanRoom"
        val lwt = JSONObject().apply {
            put("type", "bye")
            put("from", myPeerId)
        }.toString()

        signaling.connect(prefix, myPeerId, lwt)
    }

    fun setTransmitting(talking: Boolean) {
        if (isTransmitting == talking) return
        isTransmitting = talking
        sendControl(JSONObject().apply {
            put("type", "ptt")
            put("from", myPeerId)
            put("name", myNickname)
            put("talking", talking)
        })
        if (talking) {
            startTxLoop()
        } else {
            stopTxLoop()
        }
    }

    fun disconnect() {
        setTransmitting(false)
        if (isConnected) {
            sendControl(JSONObject().apply {
                put("type", "bye")
                put("from", myPeerId)
            })
        }
        signaling.disconnect()
        peers.clear()
        activeTalkers.clear()
        isConnected = false
        listener.onConnectionState(false, 0, "غير متصل")
    }

    fun release() {
        released = true
        disconnect()
        signaling.release()
        try {
            rxTrack?.stop()
            rxTrack?.release()
        } catch (_: Throwable) {
        }
        rxTrack = null
        httpClient.dispatcher.executorService.shutdown()
    }

    private fun sendControl(obj: JSONObject) {
        signaling.publishControl(obj.toString())
    }

    private fun handleControlMessage(raw: String) {
        val msg = try {
            JSONObject(raw)
        } catch (_: Throwable) {
            return
        }

        val from = msg.optString("from")
        if (from.isEmpty() || from == myPeerId) return

        when (msg.optString("type")) {
            "hello" -> {
                peers[from] = msg.optString("name", "سائق")
                sendControl(JSONObject().apply {
                    put("type", "welcome")
                    put("to", from)
                    put("from", myPeerId)
                    put("name", myNickname)
                })
                notifyState()
            }

            "welcome" -> {
                val to = msg.optString("to", "")
                if (to == myPeerId) {
                    peers[from] = msg.optString("name", "سائق")
                    notifyState()
                }
            }

            "bye" -> {
                peers.remove(from)
                if (activeTalkers.remove(from) != null) {
                    val speaker = activeTalkers.values.firstOrNull() ?: ""
                    listener.onRemoteTalking(speaker, activeTalkers.isNotEmpty())
                }
                notifyState()
            }

            "ptt" -> {
                val name = msg.optString("name", "سائق")
                val talking = msg.optBoolean("talking", false)
                peers[from] = name
                if (talking) {
                    activeTalkers[from] = name
                } else {
                    activeTalkers.remove(from)
                }
                val currentSpeaker = activeTalkers.values.firstOrNull() ?: ""
                listener.onRemoteTalking(currentSpeaker, activeTalkers.isNotEmpty())
            }
        }
    }

    private fun ensureAudioTrack() {
        if (rxTrack != null) return
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, frameSamples * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
        rxTrack = track
    }

    private fun handleAudioPacket(packet: ByteArray) {
        if (packet.size <= 13) return
        val senderId = String(packet, 0, 10, Charsets.US_ASCII)
        if (senderId == myPeerId) return

        val pcm = ImaAdpcmCodec.decode(packet, 10, packet.size - 10)
        if (pcm.isNotEmpty()) {
            ensureAudioTrack()
            rxTrack?.write(pcm, 0, pcm.size)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startTxLoop() {
        if (txThread?.isAlive == true) return
        txThread = thread(start = true, name = "MicGame-TX") {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, frameSamples * 4)
            )
            val aec = if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            } else null
            val ns = if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            } else null

            val pcm = ShortArray(frameSamples)
            val adpcmState = intArrayOf(0, 0)

            try {
                recorder.startRecording()
                while (isTransmitting && !released) {
                    var readTotal = 0
                    while (readTotal < frameSamples && isTransmitting && !released) {
                        val r = recorder.read(pcm, readTotal, frameSamples - readTotal)
                        if (r > 0) readTotal += r else break
                    }
                    if (readTotal > 0 && isTransmitting) {
                        processMicPcm(pcm, readTotal)
                        val encoded = ImaAdpcmCodec.encode(pcm, readTotal, adpcmState)
                        val packet = ByteArray(10 + encoded.size)
                        System.arraycopy(myPeerIdBytes, 0, packet, 0, 10)
                        System.arraycopy(encoded, 0, packet, 10, encoded.size)
                        signaling.publishAudio(packet)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    aec?.release()
                    ns?.release()
                    recorder.stop()
                    recorder.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun stopTxLoop() {
        txThread = null
    }

    private fun processMicPcm(pcm: ShortArray, count: Int) {
        val gain = micGain
        val applyRadio = radioEffectEnabled
        if (!applyRadio && gain == 1.0f) return

        val dt = 1f / sampleRate
        val rcHp = 1f / (2f * PI.toFloat() * 350f)
        val alphaHp = rcHp / (rcHp + dt)
        val rcLp = 1f / (2f * PI.toFloat() * 3000f)
        val alphaLp = dt / (rcLp + dt)

        for (i in 0 until count) {
            var s = (pcm[i].toFloat() / 32768f) * gain
            if (applyRadio) {
                val hp = alphaHp * (hpPrevOut + s - hpPrevIn)
                hpPrevIn = s
                hpPrevOut = hp

                val lp = lpPrevOut + alphaLp * (hp - lpPrevOut)
                lpPrevOut = lp

                s = tanh((lp * 2.1f).toDouble()).toFloat() * 0.85f
            }
            pcm[i] = (s * 32767f).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    private fun notifyState() {
        val count = peers.size
        val text = if (isConnected) "متصل (${count + 1} سائق)" else "غير متصل"
        listener.onConnectionState(isConnected, count, text)
    }
}
