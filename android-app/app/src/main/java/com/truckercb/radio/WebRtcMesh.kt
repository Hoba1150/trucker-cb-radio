package com.truckercb.radio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.MediaRecorder
import org.json.JSONArray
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
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.AudioRecordDataCallback
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.tanh

/**
 * WebRTC UDP + Opus + Google NetEQ Audio Mesh:
 * - Zero TCP head-of-line blocking (UDP P2P via multi-provider free STUNs)
 * - Wideband Opus (~22kbps adaptive, In-Band FEC, DTX silence suppression)
 * - In-place AudioRecordDataCallback for unified MicGain, Human-Speech VAD, VOX, Wave & Relay
 * - Glare-free SDP negotiation + automatic ICE Restart on Wi-Fi <-> 4G handoffs
 */
class WebRtcMesh(
    context: Context,
    private val myPeerId: String,
    private val listener: Listener
) {

    interface Listener {
        fun onPrepareMicForWebRtc()
        fun onSendSignal(toPeerId: String, payload: JSONObject)
        /**
         * Called on each 10ms captured frame (downsampled to 16kHz mono).
         * Return linear multiplier to apply in-place before Opus encoding (<= 0f mutes/DTX).
         */
        fun onProcessWebRtcMicFrame(pcm16k: ShortArray, count: Int): Float
        fun onWebRtcCaptureChanged(active: Boolean)
        fun onPeerWebRtcState(peerId: String, connected: Boolean, failedToConnect: Boolean)
    }

    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadScheduledExecutor()

    private val defaultIceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
        PeerConnection.IceServer.builder("stun:global.stun.twilio.com:3478").createIceServer()
    )

    @Volatile
    private var iceServers: List<PeerConnection.IceServer> = defaultIceServers
    @Volatile
    private var hasTurnServer: Boolean = false

    fun setDynamicIceServers(jsonArray: JSONArray?) {
        if (jsonArray == null || jsonArray.length() == 0) {
            iceServers = defaultIceServers
            hasTurnServer = false
            return
        }
        val parsed = mutableListOf<PeerConnection.IceServer>()
        var turnDetected = false
        for (i in 0 until jsonArray.length()) {
            val item = jsonArray.optJSONObject(i) ?: continue
            val urlsList = mutableListOf<String>()
            val single = item.optString("urls", "").trim()
            if (single.isNotEmpty()) {
                urlsList.add(single)
            } else {
                val arr = item.optJSONArray("urls")
                if (arr != null) {
                    for (j in 0 until arr.length()) {
                        val u = arr.optString(j, "").trim()
                        if (u.isNotEmpty()) urlsList.add(u)
                    }
                }
            }
            if (urlsList.isEmpty()) continue
            if (urlsList.any { it.startsWith("turn:") || it.startsWith("turns:") }) {
                turnDetected = true
            }
            val builder = PeerConnection.IceServer.builder(urlsList)
            val user = item.optString("username", "").trim()
            val pass = item.optString("credential", "").trim()
            if (user.isNotEmpty()) builder.setUsername(user)
            if (pass.isNotEmpty()) builder.setPassword(pass)
            parsed.add(builder.createIceServer())
        }
        if (parsed.isEmpty()) {
            iceServers = defaultIceServers
            hasTurnServer = false
        } else {
            iceServers = parsed + defaultIceServers
            hasTurnServer = turnDetected
        }
    }

    fun hasTurnConfigured(): Boolean = hasTurnServer

    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null

    private data class PeerSession(
        val peerId: String,
        val pc: PeerConnection,
        var remoteTrack: AudioTrack? = null,
        var isConnected: Boolean = false,
        var fallbackTriggered: Boolean = false,
        var timeoutTask: ScheduledFuture<*>? = null,
        var iceRestartTask: ScheduledFuture<*>? = null,
        val pendingIce: MutableList<IceCandidate> = mutableListOf(),
        var remoteDescSet: Boolean = false,
        var makingOffer: Boolean = false
    )

    private val sessions = ConcurrentHashMap<String, PeerSession>()
    private val peerMuted = ConcurrentHashMap<String, Boolean>()
    private val peerVolumes = ConcurrentHashMap<String, Float>()

    @Volatile
    private var initialized = false
    @Volatile
    private var captureActive = false
    @Volatile
    private var localEnabled = false
    @Volatile
    private var speakerMuted = false
    @Volatile
    private var callPaused = false

    fun isMicCapturedByWebRtc(): Boolean = captureActive

    fun initIfNeeded() {
        if (initialized) return
        executor.execute {
            initSync()
        }
    }

    private fun initSync() {
        if (initialized) return
        try {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(appContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )

            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val module = JavaAudioDeviceModule.builder(appContext)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setUseHardwareAcousticEchoCanceler(true)
                .setUseHardwareNoiseSuppressor(true)
                .setUseStereoInput(false)
                .setUseStereoOutput(false)
                .setAudioAttributes(audioAttrs)
                .setAudioRecordStateCallback(object : JavaAudioDeviceModule.AudioRecordStateCallback {
                    override fun onWebRtcAudioRecordStart() {
                        captureActive = true
                        listener.onWebRtcCaptureChanged(true)
                    }

                    override fun onWebRtcAudioRecordStop() {
                        captureActive = false
                        listener.onWebRtcCaptureChanged(false)
                    }
                })
                .setAudioRecordDataCallback(AudioRecordDataCallback { audioFormat, channelCount, sampleRate, audioBuffer ->
                    if (audioFormat != AudioFormat.ENCODING_PCM_16BIT) return@AudioRecordDataCallback
                    processCapturedByteBuffer(audioBuffer, channelCount.coerceAtLeast(1), sampleRate.coerceAtLeast(8000))
                })
                .createAudioDeviceModule()

            val pcf = PeerConnectionFactory.builder()
                .setAudioDeviceModule(module)
                .setOptions(PeerConnectionFactory.Options())
                .createPeerConnectionFactory()

            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googTypingNoiseDetection", "true"))
            }
            val src = pcf.createAudioSource(constraints)
            val track = pcf.createAudioTrack("mg_audio_$myPeerId", src).apply {
                setEnabled(localEnabled && !callPaused)
            }

            adm = module
            factory = pcf
            audioSource = src
            localTrack = track
            initialized = true
        } catch (_: Throwable) {
        }
    }

    private fun processCapturedByteBuffer(buffer: ByteBuffer, channels: Int, sampleRate: Int) {
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val totalBytes = buffer.capacity()
        val totalFrames = totalBytes / (2 * channels)
        if (totalFrames <= 0) return

        // Anti-aliased box-average downsample to 16kHz mono for VoiceEngine VAD, VOX, Wave, & Relay
        val outCount = ((totalFrames * 16000) / sampleRate).coerceAtLeast(1)
        val pcm16k = ShortArray(outCount)
        val step = sampleRate.toFloat() / 16000f
        for (i in 0 until outCount) {
            val startF = (i * step).toInt().coerceIn(0, totalFrames - 1)
            val endF = ((i + 1) * step).toInt().coerceIn(startF + 1, totalFrames)
            var sum = 0
            for (f in startF until endF) {
                sum += dup.getShort(f * channels * 2).toInt()
            }
            pcm16k[i] = (sum / (endF - startF).coerceAtLeast(1)).toShort()
        }

        val gainScale = listener.onProcessWebRtcMicFrame(pcm16k, pcm16k.size)
        if (gainScale <= 0f) {
            for (i in 0 until totalFrames * channels) {
                dup.putShort(i * 2, 0)
            }
        } else if (abs(gainScale - 1.0f) > 0.04f) {
            for (i in 0 until totalFrames * channels) {
                val idx = i * 2
                val raw = dup.getShort(idx) / 32768f
                val scaled = raw * gainScale
                val limited = if (abs(scaled) > 0.85f) tanh(scaled.toDouble()).toFloat() else scaled
                val out = (limited * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                dup.putShort(idx, out)
            }
        }
    }

    fun setLocalTransmitting(transmitting: Boolean) {
        localEnabled = transmitting
        executor.execute {
            try {
                localTrack?.setEnabled(transmitting && !callPaused)
            } catch (_: Throwable) {
            }
        }
    }

    fun setSpeakerMuted(muted: Boolean) {
        speakerMuted = muted
        executor.execute {
            for (s in sessions.values) {
                applyRemoteTrackState(s)
            }
        }
    }

    fun setCallPaused(paused: Boolean) {
        callPaused = paused
        executor.execute {
            try {
                localTrack?.setEnabled(localEnabled && !paused)
            } catch (_: Throwable) {
            }
            for (s in sessions.values) {
                applyRemoteTrackState(s)
            }
        }
    }

    fun setPeerMuted(peerId: String, muted: Boolean) {
        if (muted) peerMuted[peerId] = true else peerMuted.remove(peerId)
        executor.execute {
            sessions[peerId]?.let { applyRemoteTrackState(it) }
        }
    }

    fun setPeerVolume(peerId: String, volume: Float) {
        peerVolumes[peerId] = volume.coerceIn(0f, 2f)
        executor.execute {
            sessions[peerId]?.let { applyRemoteTrackState(it) }
        }
    }

    fun isPeerConnected(peerId: String): Boolean = sessions[peerId]?.isConnected == true

    fun hasAnyConnectedPeer(): Boolean = sessions.values.any { it.isConnected }

    fun queryRemoteAudioLevel(onLevel: (Float) -> Unit) {
        executor.execute {
            val activeSessions = sessions.values.filter { it.isConnected && !speakerMuted && !callPaused && peerMuted[it.peerId] != true }
            if (activeSessions.isEmpty()) {
                onLevel(0f)
                return@execute
            }
            var pending = activeSessions.size
            var maxLvl = 0f
            for (s in activeSessions) {
                try {
                    s.pc.getStats { report ->
                        for (stat in report.statsMap.values) {
                            if (stat.type == "inbound-rtp") {
                                val lvlObj = stat.members["audioLevel"] as? Number
                                if (lvlObj != null) {
                                    val v = lvlObj.toFloat().coerceIn(0f, 1f)
                                    if (v > maxLvl) maxLvl = v
                                }
                            }
                        }
                        pending--
                        if (pending <= 0) {
                            val clean = if (maxLvl < 0.028f) 0f else ((maxLvl - 0.028f) * 3.2f).coerceIn(0f, 1f)
                            onLevel(clean)
                        }
                    }
                } catch (_: Throwable) {
                    pending--
                    if (pending <= 0) onLevel((maxLvl * 3.0f).coerceIn(0f, 1f))
                }
            }
        }
    }

    fun onPeerDiscovered(peerId: String) {
        executor.execute {
            if (!initialized) initSync()
            if (sessions.containsKey(peerId)) return@execute
            // Tie-breaker: smaller peerId is Impolite initiator to prevent SDP glare
            if (myPeerId < peerId) {
                val session = getOrCreateSession(peerId) ?: return@execute
                createAndSendOffer(session, iceRestart = false)
            }
        }
    }

    fun onPeerLeft(peerId: String) {
        peerMuted.remove(peerId)
        peerVolumes.remove(peerId)
        executor.execute {
            closeSession(peerId)
        }
    }

    fun handleSignal(fromPeerId: String, signal: JSONObject) {
        executor.execute {
            if (!initialized) initSync()
            when (signal.optString("kind")) {
                "offer" -> {
                    val sdp = signal.optString("sdp", "")
                    if (sdp.isEmpty()) return@execute
                    val session = getOrCreateSession(fromPeerId) ?: return@execute
                    val polite = myPeerId > fromPeerId
                    val offerCollision = session.makingOffer || session.pc.signalingState() != PeerConnection.SignalingState.STABLE
                    if (offerCollision && !polite) {
                        return@execute
                    }
                    val applyRemote = {
                        session.pc.setRemoteDescription(SimpleSdpObserver(onSetSuccess = {
                            executor.execute {
                                session.remoteDescSet = true
                                flushPendingIce(session)
                                createAndSendAnswer(session)
                            }
                        }), SessionDescription(SessionDescription.Type.OFFER, sdp))
                    }
                    if (offerCollision && session.pc.signalingState() != PeerConnection.SignalingState.STABLE) {
                        session.pc.setLocalDescription(SimpleSdpObserver(onSetSuccess = {
                            executor.execute { applyRemote() }
                        }), SessionDescription(SessionDescription.Type.ROLLBACK, ""))
                    } else {
                        applyRemote()
                    }
                }

                "answer" -> {
                    val sdp = signal.optString("sdp", "")
                    if (sdp.isEmpty()) return@execute
                    val session = sessions[fromPeerId] ?: return@execute
                    if (session.pc.signalingState() == PeerConnection.SignalingState.STABLE) return@execute
                    session.pc.setRemoteDescription(SimpleSdpObserver(onSetSuccess = {
                        executor.execute {
                            session.remoteDescSet = true
                            flushPendingIce(session)
                        }
                    }), SessionDescription(SessionDescription.Type.ANSWER, sdp))
                }

                "ice" -> {
                    val sdpMid = signal.optString("sdpMid", "")
                    val sdpMLineIndex = signal.optInt("sdpMLineIndex", 0)
                    val candStr = signal.optString("candidate", "")
                    if (candStr.isEmpty()) return@execute
                    val session = getOrCreateSession(fromPeerId) ?: return@execute
                    val ice = IceCandidate(sdpMid, sdpMLineIndex, candStr)
                    if (session.remoteDescSet) {
                        session.pc.addIceCandidate(ice)
                    } else {
                        session.pendingIce.add(ice)
                    }
                }
            }
        }
    }

    fun closeAll() {
        executor.execute {
            for (id in sessions.keys.toList()) {
                closeSession(id)
            }
            peerMuted.clear()
            peerVolumes.clear()
            captureActive = false
            try {
                localTrack?.setEnabled(false)
            } catch (_: Throwable) {
            }
        }
    }

    fun release() {
        closeAll()
        executor.execute {
            try {
                localTrack?.dispose()
                audioSource?.dispose()
                factory?.dispose()
                adm?.release()
            } catch (_: Throwable) {
            }
            localTrack = null
            audioSource = null
            factory = null
            adm = null
            initialized = false
            captureActive = false
        }
        executor.shutdown()
    }

    private fun getOrCreateSession(peerId: String): PeerSession? {
        sessions[peerId]?.let { return it }
        val pcf = factory ?: return null

        // Ensure standalone fallback AudioRecord yields cleanly BEFORE WebRtcAudioRecord opens the mic
        if (sessions.isEmpty()) {
            listener.onPrepareMicForWebRtc()
        }

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceCandidatePoolSize = 2
        }

        val pc = pcf.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(cand: IceCandidate?) {
                if (cand == null) return
                listener.onSendSignal(peerId, JSONObject().apply {
                    put("kind", "ice")
                    put("sdpMid", cand.sdpMid)
                    put("sdpMLineIndex", cand.sdpMLineIndex)
                    put("candidate", cand.sdp)
                })
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                executor.execute {
                    val s = sessions[peerId] ?: return@execute
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            s.timeoutTask?.cancel(false)
                            s.iceRestartTask?.cancel(false)
                            s.isConnected = true
                            s.fallbackTriggered = false
                            applyRemoteTrackState(s)
                            listener.onPeerWebRtcState(peerId, connected = true, failedToConnect = false)
                        }
                        PeerConnection.IceConnectionState.FAILED,
                        PeerConnection.IceConnectionState.DISCONNECTED,
                        PeerConnection.IceConnectionState.CLOSED -> {
                            s.isConnected = false
                            if (!s.fallbackTriggered) {
                                s.fallbackTriggered = true
                                listener.onPeerWebRtcState(peerId, connected = false, failedToConnect = true)
                            }
                            if (state != PeerConnection.IceConnectionState.CLOSED && myPeerId < peerId) {
                                scheduleIceRestart(s)
                            }
                        }
                        else -> {}
                    }
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track() as? AudioTrack ?: return
                executor.execute {
                    val s = sessions[peerId] ?: return@execute
                    s.remoteTrack = track
                    applyRemoteTrackState(s)
                }
            }

            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onDataChannel(p0: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {}
        }) ?: return null

        localTrack?.let { pc.addTrack(it, listOf("mg_stream_$myPeerId")) }

        val session = PeerSession(peerId = peerId, pc = pc)
        // Give TURN relay extra time on 4G/5G Symmetric NAT before falling back to ADPCM relay
        val timeoutMs = if (hasTurnServer) 6500L else 4500L
        session.timeoutTask = executor.schedule({
            val s = sessions[peerId] ?: return@schedule
            if (!s.isConnected && !s.fallbackTriggered) {
                s.fallbackTriggered = true
                listener.onPeerWebRtcState(peerId, connected = false, failedToConnect = true)
            }
        }, timeoutMs, TimeUnit.MILLISECONDS)

        sessions[peerId] = session
        return session
    }

    private fun scheduleIceRestart(session: PeerSession) {
        session.iceRestartTask?.cancel(false)
        session.iceRestartTask = executor.schedule({
            val current = sessions[session.peerId] ?: return@schedule
            if (!current.isConnected && myPeerId < current.peerId) {
                try {
                    current.pc.restartIce()
                    createAndSendOffer(current, iceRestart = true)
                } catch (_: Throwable) {
                }
            }
        }, 4000, TimeUnit.MILLISECONDS)
    }

    private fun createAndSendOffer(session: PeerSession, iceRestart: Boolean) {
        val constraints = MediaConstraints().apply {
            if (iceRestart) {
                mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            }
        }
        session.makingOffer = true
        session.pc.createOffer(SimpleSdpObserver(onCreateSuccess = { desc ->
            if (desc == null) {
                session.makingOffer = false
                return@SimpleSdpObserver
            }
            val tuned = SessionDescription(desc.type, tuneOpusSdp(desc.description))
            session.pc.setLocalDescription(SimpleSdpObserver(onSetSuccess = {
                session.makingOffer = false
                listener.onSendSignal(session.peerId, JSONObject().apply {
                    put("kind", "offer")
                    put("sdp", tuned.description)
                })
            }, onError = {
                session.makingOffer = false
            }), tuned)
        }, onError = {
            session.makingOffer = false
        }), constraints)
    }

    private fun createAndSendAnswer(session: PeerSession) {
        val constraints = MediaConstraints()
        session.pc.createAnswer(SimpleSdpObserver(onCreateSuccess = { desc ->
            if (desc == null) return@SimpleSdpObserver
            val tuned = SessionDescription(desc.type, tuneOpusSdp(desc.description))
            session.pc.setLocalDescription(SimpleSdpObserver(onSetSuccess = {
                listener.onSendSignal(session.peerId, JSONObject().apply {
                    put("kind", "answer")
                    put("sdp", tuned.description)
                })
            }), tuned)
        }), constraints)
    }

    /**
     * Tunes Opus SDP for wideband human speech (~22kbps adaptive, 16kHz bandwidth,
     * In-Band FEC loss recovery + DTX silence suppression) so weak mobile internet never stutters.
     */
    private fun tuneOpusSdp(sdp: String): String {
        val opusRtpmapRegex = Regex("a=rtpmap:(\\d+) opus/48000/2")
        val opusPt = opusRtpmapRegex.find(sdp)?.groupValues?.getOrNull(1) ?: return sdp
        val fmtpPrefix = "a=fmtp:$opusPt "
        val params = "minptime=10;useinbandfec=1;usedtx=1;maxaveragebitrate=22000;maxplaybackrate=16000;sprop-maxcapturerate=16000;stereo=0;sprop-stereo=0;cbr=0"
        val fmtpLineRegex = Regex("a=fmtp:$opusPt [^\\r\\n]*")
        return if (fmtpLineRegex.containsMatchIn(sdp)) {
            sdp.replace(fmtpLineRegex, "$fmtpPrefix$params")
        } else {
            sdp.replace("a=rtpmap:$opusPt opus/48000/2", "a=rtpmap:$opusPt opus/48000/2\r\n$fmtpPrefix$params")
        }
    }

    private fun flushPendingIce(session: PeerSession) {
        if (session.pendingIce.isEmpty()) return
        for (c in session.pendingIce) {
            session.pc.addIceCandidate(c)
        }
        session.pendingIce.clear()
    }

    private fun applyRemoteTrackState(session: PeerSession) {
        val track = session.remoteTrack ?: return
        val muted = speakerMuted || callPaused || (peerMuted[session.peerId] == true)
        val vol = (peerVolumes[session.peerId] ?: 1.0f).toDouble()
        try {
            track.setEnabled(!muted)
            track.setVolume(if (muted) 0.0 else vol)
        } catch (_: Throwable) {
        }
    }

    private fun closeSession(peerId: String) {
        val s = sessions.remove(peerId) ?: return
        s.timeoutTask?.cancel(false)
        s.iceRestartTask?.cancel(false)
        try {
            s.pc.close()
            s.pc.dispose()
        } catch (_: Throwable) {
        }
    }

    private class SimpleSdpObserver(
        private val onCreateSuccess: ((SessionDescription?) -> Unit)? = null,
        private val onSetSuccess: (() -> Unit)? = null,
        private val onError: (() -> Unit)? = null
    ) : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {
            onCreateSuccess?.invoke(desc)
        }
        override fun onSetSuccess() {
            onSetSuccess?.invoke()
        }
        override fun onCreateFailure(err: String?) {
            onError?.invoke()
        }
        override fun onSetFailure(err: String?) {
            onError?.invoke()
        }
    }
}
