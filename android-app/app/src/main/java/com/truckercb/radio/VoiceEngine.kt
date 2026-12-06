package com.truckercb.radio

import android.content.Context
import android.media.AudioFormat
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.AudioRecordDataCallback
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.tanh

/**
 * Ultra-lightweight WebRTC P2P Mesh voice engine tuned for minimal data usage:
 * - Opus 14 kbps average bitrate (~1.8 - 7.2 MB/hour)
 * - DTX enabled (0 bytes sent when PTT is released)
 * - Serverless signaling over free public MQTT-WSS brokers
 */
class VoiceEngine(
    context: Context,
    private val listener: Listener
) {

    interface Listener {
        fun onConnectionState(connected: Boolean, peerCount: Int, statusText: String)
        fun onRemoteTalking(peerName: String, talking: Boolean)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val peerConnectionFactory: PeerConnectionFactory
    private val localAudioSource: AudioSource
    private val localAudioTrack: AudioTrack
    private val peers = ConcurrentHashMap<String, PeerConnection>()
    private val activeTalkers = ConcurrentHashMap<String, String>()

    private val myPeerId: String = UUID.randomUUID().toString().replace("-", "").take(10)
    private var myNickname: String = "سائق"
    private var isConnected = false

    @Volatile
    var micGain: Float = 1.0f

    @Volatile
    var radioEffectEnabled: Boolean = true

    // IIR filter state for CB radio bandpass (350 Hz - 3000 Hz)
    private var hpPrevIn = 0f
    private var hpPrevOut = 0f
    private var lpPrevOut = 0f

    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
    )

    private val signaling = MqttWsSignaling(
        httpClient = httpClient,
        listener = object : MqttWsSignaling.Listener {
            override fun onConnected() {
                isConnected = true
                sendBroadcast(JSONObject().apply {
                    put("type", "hello")
                    put("from", myPeerId)
                    put("name", myNickname)
                })
                notifyState()
            }

            override fun onMessage(payload: String) {
                handleSignalingMessage(payload)
            }

            override fun onDisconnected(reason: String) {
                isConnected = false
                listener.onConnectionState(false, peers.size, reason)
            }
        }
    )

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext)
                .createInitializationOptions()
        )

        val audioDeviceModule = JavaAudioDeviceModule.builder(appContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .setAudioRecordDataCallback(object : AudioRecordDataCallback {
                override fun onAudioDataRecorded(
                    audioFormat: Int,
                    channelCount: Int,
                    sampleRate: Int,
                    audioBuffer: ByteBuffer
                ) {
                    if (audioFormat != AudioFormat.ENCODING_PCM_16BIT) return
                    processMicPcm(audioBuffer, sampleRate)
                }
            })
            .createAudioDeviceModule()

        peerConnectionFactory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioDeviceModule)
            .createPeerConnectionFactory()

        audioDeviceModule.release()

        val audioConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
        }

        localAudioSource = peerConnectionFactory.createAudioSource(audioConstraints)
        localAudioTrack = peerConnectionFactory.createAudioTrack("cb_mic", localAudioSource)
        localAudioTrack.setEnabled(false)
    }

    fun connect(roomCode: String, nickname: String) {
        disconnect()
        myNickname = nickname
        listener.onConnectionState(false, 0, "جاري الاتصال...")

        val cleanRoom = roomCode.trim().uppercase().replace(Regex("[^A-Z0-9_-]"), "")
        val topic = "trucker-cb/hoba1150/$cleanRoom"
        val lwt = JSONObject().apply {
            put("type", "bye")
            put("from", myPeerId)
        }.toString()

        signaling.connect(topic, myPeerId, lwt)
    }

    fun setTransmitting(talking: Boolean) {
        localAudioTrack.setEnabled(talking)
        sendBroadcast(JSONObject().apply {
            put("type", "ptt")
            put("from", myPeerId)
            put("name", myNickname)
            put("talking", talking)
        })
    }

    fun disconnect() {
        localAudioTrack.setEnabled(false)
        if (isConnected) {
            sendBroadcast(JSONObject().apply {
                put("type", "bye")
                put("from", myPeerId)
            })
        }
        signaling.disconnect()
        for (pc in peers.values) {
            pc.close()
            pc.dispose()
        }
        peers.clear()
        activeTalkers.clear()
        isConnected = false
        listener.onConnectionState(false, 0, "غير متصل")
    }

    fun release() {
        disconnect()
        signaling.release()
        localAudioTrack.dispose()
        localAudioSource.dispose()
        peerConnectionFactory.dispose()
        httpClient.dispatcher.executorService.shutdown()
    }

    private fun sendBroadcast(obj: JSONObject) {
        signaling.publish(obj.toString())
    }

    private fun handleSignalingMessage(raw: String) {
        val msg = try {
            JSONObject(raw)
        } catch (_: Throwable) {
            return
        }

        val from = msg.optString("from")
        if (from.isEmpty() || from == myPeerId) return

        val to = msg.optString("to", "")
        if (to.isNotEmpty() && to != myPeerId) return

        when (msg.optString("type")) {
            "hello" -> {
                sendBroadcast(JSONObject().apply {
                    put("type", "welcome")
                    put("to", from)
                    put("from", myPeerId)
                    put("name", myNickname)
                })
                if (!peers.containsKey(from)) {
                    createPeerConnection(from, initiateOffer = myPeerId < from)
                }
                notifyState()
            }

            "welcome" -> {
                if (!peers.containsKey(from)) {
                    createPeerConnection(from, initiateOffer = myPeerId < from)
                }
                notifyState()
            }

            "bye" -> {
                peers.remove(from)?.let {
                    it.close()
                    it.dispose()
                }
                if (activeTalkers.remove(from) != null) {
                    val speaker = activeTalkers.values.firstOrNull() ?: ""
                    listener.onRemoteTalking(speaker, activeTalkers.isNotEmpty())
                }
                notifyState()
            }

            "ptt" -> {
                val name = msg.optString("name", "سائق")
                val talking = msg.optBoolean("talking", false)
                if (talking) {
                    activeTalkers[from] = name
                } else {
                    activeTalkers.remove(from)
                }
                val currentSpeaker = activeTalkers.values.firstOrNull() ?: ""
                listener.onRemoteTalking(currentSpeaker, activeTalkers.isNotEmpty())
            }

            "signal" -> {
                val data = msg.optJSONObject("data") ?: return
                val pc = peers[from] ?: createPeerConnection(from, initiateOffer = false) ?: return

                when {
                    data.has("sdp") -> {
                        val sdpType = SessionDescription.Type.fromCanonicalForm(data.getString("sdpType"))
                        val sdp = SessionDescription(sdpType, tuneOpusLowBitrate(data.getString("sdp")))
                        pc.setRemoteDescription(SimpleSdpObserver(), sdp)
                        if (sdpType == SessionDescription.Type.OFFER) {
                            pc.createAnswer(object : SimpleSdpObserver() {
                                override fun onCreateSuccess(answer: SessionDescription) {
                                    val tuned = SessionDescription(answer.type, tuneOpusLowBitrate(answer.description))
                                    pc.setLocalDescription(SimpleSdpObserver(), tuned)
                                    sendSignal(from, JSONObject().apply {
                                        put("sdpType", tuned.type.canonicalForm())
                                        put("sdp", tuned.description)
                                    })
                                }
                            }, MediaConstraints())
                        }
                    }

                    data.has("candidate") -> {
                        val candidate = IceCandidate(
                            data.getString("sdpMid"),
                            data.getInt("sdpMLineIndex"),
                            data.getString("candidate")
                        )
                        pc.addIceCandidate(candidate)
                    }
                }
            }
        }
    }

    private fun createPeerConnection(remoteId: String, initiateOffer: Boolean): PeerConnection? {
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }

        val pc = peerConnectionFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                sendSignal(remoteId, JSONObject().apply {
                    put("candidate", candidate.sdp)
                    put("sdpMid", candidate.sdpMid)
                    put("sdpMLineIndex", candidate.sdpMLineIndex)
                })
            }

            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(p0: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onDataChannel(p0: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
        }) ?: return null

        pc.addTrack(localAudioTrack, listOf("cb_stream"))
        peers[remoteId] = pc

        if (initiateOffer) {
            pc.createOffer(object : SimpleSdpObserver() {
                override fun onCreateSuccess(offer: SessionDescription) {
                    val tuned = SessionDescription(offer.type, tuneOpusLowBitrate(offer.description))
                    pc.setLocalDescription(SimpleSdpObserver(), tuned)
                    sendSignal(remoteId, JSONObject().apply {
                        put("sdpType", tuned.type.canonicalForm())
                        put("sdp", tuned.description)
                    })
                }
            }, MediaConstraints())
        }

        return pc
    }

    private fun sendSignal(to: String, data: JSONObject) {
        sendBroadcast(JSONObject().apply {
            put("type", "signal")
            put("from", myPeerId)
            put("to", to)
            put("data", data)
        })
    }

    private fun notifyState() {
        val count = peers.size
        val text = if (isConnected) "متصل (${count + 1} سائق)" else "غير متصل"
        listener.onConnectionState(isConnected, count, text)
    }

    private fun processMicPcm(buffer: ByteBuffer, sampleRate: Int) {
        val gain = micGain
        val applyRadio = radioEffectEnabled
        if (!applyRadio && gain == 1.0f) return

        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val totalShorts = buffer.remaining() / 2
        val sr = sampleRate.coerceAtLeast(8000).toFloat()

        // High-pass ~350 Hz, Low-pass ~3000 Hz coefficients
        val dt = 1f / sr
        val rcHp = 1f / (2f * PI.toFloat() * 350f)
        val alphaHp = rcHp / (rcHp + dt)
        val rcLp = 1f / (2f * PI.toFloat() * 3000f)
        val alphaLp = dt / (rcLp + dt)

        val basePos = buffer.position()
        for (i in 0 until totalShorts) {
            val byteIdx = basePos + i * 2
            val raw = buffer.getShort(byteIdx).toFloat() / 32768f
            var s = raw * gain

            if (applyRadio) {
                val hp = alphaHp * (hpPrevOut + s - hpPrevIn)
                hpPrevIn = s
                hpPrevOut = hp

                val lp = lpPrevOut + alphaLp * (hp - lpPrevOut)
                lpPrevOut = lp

                // Subtle CB radio speaker saturation + presence boost
                s = tanh((lp * 2.1f).toDouble()).toFloat() * 0.85f
            }

            val outShort = (s * 32767f).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            buffer.putShort(byteIdx, outShort)
        }
    }

    private fun tuneOpusLowBitrate(sdp: String): String {
        val lines = sdp.split("\r\n").toMutableList()
        var opusPayload: String? = null
        val opusRegex = Regex("^a=rtpmap:(\\d+) opus/48000/2", RegexOption.IGNORE_CASE)
        for (line in lines) {
            val match = opusRegex.find(line)
            if (match != null) {
                opusPayload = match.groupValues[1]
                break
            }
        }
        if (opusPayload == null) return sdp

        val fmtpPrefix = "a=fmtp:$opusPayload "
        val params = "minptime=20;useinbandfec=1;usedtx=1;maxaveragebitrate=14000;maxplaybackrate=16000;stereo=0"
        var replaced = false
        for (i in lines.indices) {
            if (lines[i].startsWith(fmtpPrefix)) {
                lines[i] = "$fmtpPrefix$params"
                replaced = true
                break
            }
        }
        if (!replaced) {
            val rtpmapIndex = lines.indexOfFirst { it.startsWith("a=rtpmap:$opusPayload ") }
            if (rtpmapIndex >= 0) {
                lines.add(rtpmapIndex + 1, "$fmtpPrefix$params")
            }
        }
        return lines.joinToString("\r\n")
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(p0: String?) {}
        override fun onSetFailure(p0: String?) {}
    }
}
