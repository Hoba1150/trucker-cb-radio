package com.truckercb.radio

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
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
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Ultra-lightweight WebRTC P2P Mesh voice engine tuned for minimal data usage:
 * - Opus 14 kbps average bitrate (~1.8 - 7.2 MB/hour)
 * - DTX enabled (0 bytes sent when PTT is released)
 * - 16 kHz wideband voice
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
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val peerConnectionFactory: PeerConnectionFactory
    private val localAudioSource: AudioSource
    private val localAudioTrack: AudioTrack
    private val peers = ConcurrentHashMap<String, PeerConnection>()
    private val activeTalkers = ConcurrentHashMap<String, String>()

    private var webSocket: WebSocket? = null
    private var myPeerId: String = ""
    private var isConnected = false

    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
    )

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext)
                .createInitializationOptions()
        )

        val audioDeviceModule = JavaAudioDeviceModule.builder(appContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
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
        localAudioTrack.setEnabled(false) // Mic starts muted until PTT is pressed
    }

    fun connect(serverUrl: String, roomCode: String, nickname: String) {
        disconnect()
        listener.onConnectionState(false, 0, "جاري الاتصال...")

        val request = Request.Builder().url(serverUrl).build()
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val joinMsg = JSONObject().apply {
                    put("type", "join")
                    put("room", roomCode)
                    put("name", nickname)
                }
                webSocket.send(joinMsg.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleSignalingMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isConnected = false
                listener.onConnectionState(false, 0, "تعذر الاتصال بالسيرفر")
                listener.onError(t.message ?: "Network error")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnected = false
                listener.onConnectionState(false, 0, "غير متصل")
            }
        })
    }

    fun setTransmitting(talking: Boolean) {
        localAudioTrack.setEnabled(talking)
        val msg = JSONObject().apply {
            put("type", "ptt")
            put("talking", talking)
        }
        webSocket?.send(msg.toString())
    }

    fun disconnect() {
        localAudioTrack.setEnabled(false)
        for (pc in peers.values) {
            pc.close()
            pc.dispose()
        }
        peers.clear()
        activeTalkers.clear()
        webSocket?.close(1000, "User left")
        webSocket = null
        isConnected = false
        listener.onConnectionState(false, 0, "غير متصل")
    }

    fun release() {
        disconnect()
        localAudioTrack.dispose()
        localAudioSource.dispose()
        peerConnectionFactory.dispose()
        httpClient.dispatcher.executorService.shutdown()
    }

    private fun handleSignalingMessage(raw: String) {
        val msg = try {
            JSONObject(raw)
        } catch (_: Throwable) {
            return
        }

        when (msg.optString("type")) {
            "joined" -> {
                myPeerId = msg.optString("peerId")
                isConnected = true
                val existing = msg.optJSONArray("peers")
                val count = existing?.length() ?: 0
                for (i in 0 until count) {
                    val p = existing.getJSONObject(i)
                    val remoteId = p.getString("peerId")
                    createPeerConnection(remoteId, initiateOffer = true)
                }
                notifyState()
            }

            "peer_joined" -> {
                val remoteId = msg.optString("peerId")
                if (remoteId.isNotEmpty() && !peers.containsKey(remoteId)) {
                    // Polite/impolite deterministic offer initiation
                    val shouldOffer = myPeerId < remoteId
                    createPeerConnection(remoteId, initiateOffer = shouldOffer)
                }
                notifyState()
            }

            "peer_left" -> {
                val remoteId = msg.optString("peerId")
                peers.remove(remoteId)?.let {
                    it.close()
                    it.dispose()
                }
                if (activeTalkers.remove(remoteId) != null) {
                    listener.onRemoteTalking("", activeTalkers.isNotEmpty())
                }
                notifyState()
            }

            "ptt" -> {
                val remoteId = msg.optString("peerId")
                val name = msg.optString("name", "Trucker")
                val talking = msg.optBoolean("talking", false)
                if (talking) {
                    activeTalkers[remoteId] = name
                } else {
                    activeTalkers.remove(remoteId)
                }
                val currentSpeaker = activeTalkers.values.firstOrNull() ?: ""
                listener.onRemoteTalking(currentSpeaker, activeTalkers.isNotEmpty())
            }

            "signal" -> {
                val from = msg.optString("from")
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

            "error" -> {
                listener.onError(msg.optString("message", "Server error"))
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
        val msg = JSONObject().apply {
            put("type", "signal")
            put("to", to)
            put("data", data)
        }
        webSocket?.send(msg.toString())
    }

    private fun notifyState() {
        val count = peers.size
        val text = if (isConnected) "متصل (${count + 1} سائق)" else "غير متصل"
        listener.onConnectionState(isConnected, count, text)
    }

    /**
     * Enforces ultra-low-data Opus settings in SDP:
     * 14 kbps average bitrate + DTX (0 kbps when silent) + 16 kHz wideband voice.
     */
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
