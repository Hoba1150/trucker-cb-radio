package com.truckercb.radio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Hybrid WebRTC (UDP + Opus + Google NetEQ) + MQTT WSS Relay Voice Engine:
 * - Primary per-peer P2P UDP + Opus 22kbps (In-Band FEC + DTX + NetEQ jitter shield)
 * - Automatic seamless ADPCM Relay fallback ONLY for peers behind strict Symmetric NAT
 * - Single-mic ADM interception for Human-Speech VAD, VOX, Noise Gate, MicGain & Wave UI
 * - Active Game Audio Ducking during TX + Call Auto-Mute + 10s Instant Replay
 */
class VoiceEngine(
    context: Context,
    private val listener: Listener
) {

    data class PeerInfo(
        val peerId: String,
        val name: String,
        val isTalking: Boolean,
        val isMuted: Boolean,
        val volume: Float
    )

    interface Listener {
        fun onConnectionState(connected: Boolean, peerCount: Int, statusText: String)
        fun onRemoteTalking(peerName: String, talking: Boolean)
        fun onReactionReceived(peerName: String, emoji: String) {}
        fun onConvoyPingReceived(peerName: String, code: String, label: String, emoji: String) {}
        fun onAudioLevel(txLevel: Float, rxLevel: Float) {}
        fun onPeersChanged() {}
        fun onVoxStateChanged(transmitting: Boolean) {}
        fun onCallPausedChanged(inCall: Boolean) {}
        fun onError(message: String)
    }

    private class SenderBuffer {
        val queue = LinkedBlockingQueue<ShortArray>(28)
        var preBuffering = true
        var targetPreBuffer = 4 // Adapts between 4 (80ms) and 6 (120ms) on fallback relay
        var cleanRunCount = 0
        var lastChunk: ShortArray? = null
        var plcCount = 0
        var waitTicks = 0
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sampleRate = 16000
    private val frameSamples = 960 // 60ms = 16.6 pkt/s for fallback relay
    private val chunkSamples = 320 // Uniform 20ms mixing chunk at 16 kHz

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val peers = ConcurrentHashMap<String, String>()
    private val mutedPeers = ConcurrentHashMap<String, Boolean>()
    private val peerVolumes = ConcurrentHashMap<String, Float>()
    private val activeTalkers = ConcurrentHashMap<String, String>()
    private val lastAudioAt = ConcurrentHashMap<String, Long>()
    private val senderBuffers = ConcurrentHashMap<String, SenderBuffer>()
    private val webRtcConnectedPeers = ConcurrentHashMap<String, Boolean>()

    // 10-second Instant Replay ring buffer (500 x 20ms chunks at 16kHz)
    private val replayLock = Any()
    private val replayCapacity = 500
    private val replayBuffer = ArrayDeque<ShortArray>(replayCapacity)

    private val myPeerIdBytes: ByteArray = UUID.randomUUID().toString()
        .replace("-", "").take(10).toByteArray(Charsets.US_ASCII)
    private val myPeerId: String = String(myPeerIdBytes, Charsets.US_ASCII)
    private var myNickname: String = "لاعب"

    private val txGeneration = AtomicInteger(0)
    private val rxGeneration = AtomicInteger(0)

    @Volatile
    private var isConnected = false
    @Volatile
    private var isTransmitting = false
    @Volatile
    private var isVoxActive = false
    @Volatile
    private var released = false

    @Volatile
    var micGain: Float = 1.0f
    @Volatile
    var radioEffectEnabled: Boolean = false
    @Volatile
    var duckGameAudio: Boolean = true
    @Volatile
    var strongNoiseGate: Boolean = true
    @Volatile
    var voxEnabled: Boolean = false
    @Volatile
    var speakerMuted: Boolean = false
        set(value) {
            field = value
            webRtcMesh.setSpeakerMuted(value)
        }
    @Volatile
    var isPhoneCallActive: Boolean = false
        private set

    private var duckFocusRequest: AudioFocusRequest? = null
    private val duckLock = Any()
    private var savedMusicVolume: Int = -1

    // TX rumble cut, speech-band VAD (300-2600Hz), AGC, & noise gate with hangover
    private val txHp = BiquadFilter.highPass(sampleRate.toDouble(), 140.0, 0.707)
    private val vadHp = BiquadFilter.highPass(sampleRate.toDouble(), 300.0, 0.707)
    private val vadLp = BiquadFilter.lowPass(sampleRate.toDouble(), 2600.0, 0.707)
    private var txAgcGain = 1.35f
    private var gateEnvelope = 0f
    private var gateHangoverFrames = 0
    private var vadConfirmCount = 0
    private var ambientFloor = 0.014f
    private var dtxTrailingSilenceSent = false

    // Relay frame accumulator when WebRTC ADM owns microphone capture
    private val relayAccumLock = Any()
    private val relayAccum = ShortArray(frameSamples)
    private var relayAccumPos = 0
    private val relayAdpcmState = intArrayOf(0, 0)

    @Volatile
    private var currentTxLevel = 0f
    @Volatile
    private var currentRxLevel = 0f
    @Volatile
    private var lastLevelNotifyMs = 0L

    // Clean HD Voice Post-Filter (removes 4-bit ADPCM stair-step hiss on fallback relay)
    private val cleanHp = BiquadFilter.highPass(sampleRate.toDouble(), 110.0, 0.707)
    private val cleanLp = BiquadFilter.lowPass(sampleRate.toDouble(), 5800.0, 0.75)
    private var cleanAgcGain = 1.2f

    // Crisp Communication-Grade Walkie-Talkie DSP (380Hz - 3400Hz + presence boost)
    private val rxHp1 = BiquadFilter.highPass(sampleRate.toDouble(), 380.0, 0.72)
    private val rxHp2 = BiquadFilter.highPass(sampleRate.toDouble(), 380.0, 0.72)
    private val rxLp1 = BiquadFilter.lowPass(sampleRate.toDouble(), 3400.0, 0.72)
    private val rxLp2 = BiquadFilter.lowPass(sampleRate.toDouble(), 3400.0, 0.72)
    private val rxPeak = BiquadFilter.peaking(sampleRate.toDouble(), 1600.0, 1.2, 4.5)

    private var txThread: Thread? = null
    private var rxThread: Thread? = null
    private val watchdogExecutor = Executors.newSingleThreadScheduledExecutor()
    private var watchdogTask: ScheduledFuture<*>? = null
    private var watchdogTick = 0

    @Volatile
    private var usingPrivateServer = false
    private var activeRoomCode = ""
    private var activeMqttPrefix = ""
    private var activeMqttLwt = ""

    private val webRtcMesh: WebRtcMesh = WebRtcMesh(
        context = appContext,
        myPeerId = myPeerId,
        listener = object : WebRtcMesh.Listener {
            override fun onPrepareMicForWebRtc() {
                pauseFallbackTxForWebRtc()
            }

            override fun onSendSignal(toPeerId: String, payload: JSONObject) {
                if (!isConnected) return
                sendControl(JSONObject().apply {
                    put("type", "signal")
                    put("from", myPeerId)
                    put("to", toPeerId)
                    put("data", payload)
                })
            }

            override fun onProcessWebRtcMicFrame(pcm16k: ShortArray, count: Int): Float {
                return handleWebRtcMicFrame(pcm16k, count)
            }

            override fun onWebRtcCaptureChanged(active: Boolean) {
                if (!active && isConnected && !released && (isTransmitting || voxEnabled)) {
                    ensureFallbackTxRunningIfNeeded()
                }
            }

            override fun onPeerWebRtcState(peerId: String, connected: Boolean, failedToConnect: Boolean) {
                if (connected) {
                    webRtcConnectedPeers[peerId] = true
                    senderBuffers.remove(peerId)
                } else {
                    webRtcConnectedPeers.remove(peerId)
                }
                notifyState()
                listener.onPeersChanged()
            }
        }
    )

    private val privateSignaling = PrivateWsSignaling(
        httpClient = httpClient,
        listener = object : PrivateWsSignaling.Listener {
            override fun onConnected() {
                usingPrivateServer = true
                handleTransportConnected(sendHello = false)
            }

            override fun onPrimaryUnavailable() {
                if (!released && !usingPrivateServer && activeMqttPrefix.isNotEmpty()) {
                    signaling.connect(activeMqttPrefix, myPeerId, activeMqttLwt)
                }
            }

            override fun onJoinedSnapshot(peersArr: JSONArray?, iceServers: JSONArray?) {
                if (iceServers != null && iceServers.length() > 0) {
                    webRtcMesh.setDynamicIceServers(iceServers)
                }
                if (peersArr != null) {
                    for (i in 0 until peersArr.length()) {
                        val p = peersArr.optJSONObject(i) ?: continue
                        val id = p.optString("peerId", "")
                        val name = p.optString("name", "لاعب")
                        if (id.isNotEmpty() && id != myPeerId) {
                            peers[id] = name
                            webRtcMesh.onPeerDiscovered(id)
                        }
                    }
                    notifyState()
                    listener.onPeersChanged()
                }
            }

            override fun onControlMessage(payload: String) {
                handleControlMessage(payload)
            }

            override fun onAudioMessage(payload: ByteArray) {
                handleAudioPacket(payload)
            }

            override fun onDisconnected(reason: String) {
                handleTransportDisconnected(reason)
                if (!released && activeMqttPrefix.isNotEmpty()) {
                    usingPrivateServer = false
                    signaling.connect(activeMqttPrefix, myPeerId, activeMqttLwt)
                }
            }
        }
    )

    private val signaling = MqttWsSignaling(
        httpClient = httpClient,
        listener = object : MqttWsSignaling.Listener {
            override fun onConnected() {
                usingPrivateServer = false
                handleTransportConnected(sendHello = true)
            }

            override fun onControlMessage(payload: String) {
                handleControlMessage(payload)
            }

            override fun onAudioMessage(payload: ByteArray) {
                handleAudioPacket(payload)
            }

            override fun onDisconnected(reason: String) {
                if (!usingPrivateServer) {
                    handleTransportDisconnected(reason)
                }
            }
        }
    )

    private fun handleTransportConnected(sendHello: Boolean) {
        isConnected = true
        webRtcMesh.initIfNeeded()
        startRxThread(rxGeneration.incrementAndGet())
        startWatchdog()
        if (sendHello) {
            sendControl(JSONObject().apply {
                put("type", "hello")
                put("from", myPeerId)
                put("name", myNickname)
            })
        }
        notifyState()

        if (voxEnabled) {
            startVoxMonitorIfNeeded()
        }

        if (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
            listener.onError("صوت الهاتف مكتوم — ارفع صوت الوسائط لسماع أصدقائك")
        }
    }

    private fun handleTransportDisconnected(reason: String) {
        isConnected = false
        rxGeneration.incrementAndGet()
        txGeneration.incrementAndGet()
        isVoxActive = false
        abandonGameDuck()
        webRtcMesh.closeAll()
        webRtcConnectedPeers.clear()
        activeTalkers.clear()
        lastAudioAt.clear()
        senderBuffers.clear()
        listener.onRemoteTalking("", false)
        listener.onConnectionState(false, peers.size, reason)
    }

    private fun loadConfiguredIceServers() {
        val prefs = appContext.getSharedPreferences(AppConfigStore.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString("custom_turn_json", "").orEmpty().ifBlank {
            prefs.getString("remote_ice_servers_json", "").orEmpty()
        }
        if (raw.isBlank()) {
            webRtcMesh.setDynamicIceServers(null)
            return
        }
        try {
            webRtcMesh.setDynamicIceServers(JSONArray(raw))
        } catch (_: Throwable) {
            webRtcMesh.setDynamicIceServers(null)
        }
    }

    fun connect(roomCode: String, nickname: String) {
        disconnect()
        myNickname = nickname
        listener.onConnectionState(false, 0, "جاري الاتصال...")

        val cleanRoom = roomCode.trim().uppercase().replace(Regex("[^0-9A-Z_-]"), "")
        activeRoomCode = cleanRoom
        activeMqttPrefix = "micgame/v2/$cleanRoom"
        activeMqttLwt = JSONObject().apply {
            put("type", "bye")
            put("from", myPeerId)
        }.toString()

        loadConfiguredIceServers()
        webRtcMesh.initIfNeeded()

        val prefs = appContext.getSharedPreferences(AppConfigStore.PREFS_NAME, Context.MODE_PRIVATE)
        val privateUrl = prefs.getString("custom_signaling_url", "").orEmpty().trim().ifEmpty {
            prefs.getString("remote_signaling_url", "").orEmpty().trim()
        }

        usingPrivateServer = false
        if (privateUrl.startsWith("ws://") || privateUrl.startsWith("wss://")) {
            privateSignaling.connect(privateUrl, cleanRoom, myPeerId, nickname)
        } else {
            signaling.connect(activeMqttPrefix, myPeerId, activeMqttLwt)
        }
    }

    fun updateNickname(nickname: String) {
        if (myNickname == nickname) return
        myNickname = nickname
        if (isConnected) {
            sendControl(JSONObject().apply {
                put("type", "hello")
                put("from", myPeerId)
                put("name", myNickname)
            })
        }
    }

    fun updateVoxEnabled(enabled: Boolean) {
        if (voxEnabled == enabled) return
        voxEnabled = enabled
        if (!isConnected) return
        if (enabled) {
            startVoxMonitorIfNeeded()
        } else {
            if (!isTransmitting) {
                txGeneration.incrementAndGet()
                txThread = null
                isVoxActive = false
                webRtcMesh.setLocalTransmitting(false)
                abandonGameDuck()
                listener.onVoxStateChanged(false)
            }
        }
    }

    private fun startVoxMonitorIfNeeded() {
        if (!isConnected || !voxEnabled) return
        isVoxActive = false
        vadConfirmCount = 0
        gateHangoverFrames = 0
        if (!webRtcMesh.isMicCapturedByWebRtc()) {
            val gen = txGeneration.incrementAndGet()
            startTxLoop(gen, voxMonitor = true)
        }
    }

    private fun ensureFallbackTxRunningIfNeeded() {
        if (!isConnected || released || webRtcMesh.isMicCapturedByWebRtc()) return
        if (isTransmitting) {
            val gen = txGeneration.incrementAndGet()
            startTxLoop(gen, voxMonitor = false)
        } else if (voxEnabled) {
            val gen = txGeneration.incrementAndGet()
            startTxLoop(gen, voxMonitor = true)
        }
    }

    private fun pauseFallbackTxForWebRtc() {
        txGeneration.incrementAndGet()
        val oldThread = txThread
        txThread = null
        if (oldThread != null && oldThread !== Thread.currentThread()) {
            try {
                oldThread.join(180)
            } catch (_: Throwable) {
            }
        }
    }

    fun sendReaction(emoji: String) {
        if (!isConnected || emoji.isBlank()) return
        sendControl(JSONObject().apply {
            put("type", "reaction")
            put("from", myPeerId)
            put("name", myNickname)
            put("emoji", emoji)
        })
    }

    fun sendConvoyPing(code: String, label: String, emoji: String) {
        if (!isConnected || code.isBlank()) return
        sendControl(JSONObject().apply {
            put("type", "ping_alert")
            put("from", myPeerId)
            put("name", myNickname)
            put("code", code)
            put("label", label)
            put("emoji", emoji)
        })
    }

    fun setPeerMuted(peerId: String, muted: Boolean) {
        if (muted) {
            mutedPeers[peerId] = true
            senderBuffers.remove(peerId)
        } else {
            mutedPeers.remove(peerId)
        }
        webRtcMesh.setPeerMuted(peerId, muted)
        listener.onPeersChanged()
    }

    fun setPeerVolume(peerId: String, volume: Float) {
        val clamped = volume.coerceIn(0f, 2.0f)
        peerVolumes[peerId] = clamped
        webRtcMesh.setPeerVolume(peerId, clamped)
    }

    fun isPeerMuted(peerId: String): Boolean = mutedPeers[peerId] == true

    fun getPeersSnapshot(): List<PeerInfo> {
        return peers.entries.map { (id, name) ->
            PeerInfo(
                peerId = id,
                name = name,
                isTalking = activeTalkers.containsKey(id),
                isMuted = mutedPeers[id] == true,
                volume = peerVolumes[id] ?: 1.0f
            )
        }.sortedBy { it.name }
    }

    fun hasReplayAudio(): Boolean = synchronized(replayLock) { replayBuffer.isNotEmpty() }

    fun replayLastAudio(onDone: () -> Unit = {}) {
        val snapshot: List<ShortArray> = synchronized(replayLock) {
            replayBuffer.map { it.copyOf() }
        }
        if (snapshot.isEmpty()) {
            onDone()
            return
        }
        thread(start = true, name = "MicGame-Replay") {
            val minOut = AudioTrack.getMinBufferSize(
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
                .setBufferSizeInBytes(maxOf(minOut, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            try {
                track.play()
                for (chunk in snapshot) {
                    if (released) break
                    track.write(chunk, 0, chunk.size)
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    track.stop()
                    track.release()
                } catch (_: Throwable) {
                }
                onDone()
            }
        }
    }

    fun setTransmitting(talking: Boolean) {
        if (isTransmitting == talking) return
        isTransmitting = talking
        val gen = txGeneration.incrementAndGet()
        if (talking) {
            if (duckGameAudio) requestGameDuck()
            ambientFloor = 0.005f
            gateHangoverFrames = 20
            gateEnvelope = 1.0f
            vadConfirmCount = 0
            dtxTrailingSilenceSent = false
            synchronized(relayAccumLock) {
                relayAccumPos = 0
            }
            webRtcMesh.setLocalTransmitting(true)
            sendControl(JSONObject().apply {
                put("type", "ptt")
                put("from", myPeerId)
                put("name", myNickname)
                put("talking", true)
            })
            if (!webRtcMesh.isMicCapturedByWebRtc()) {
                startTxLoop(gen, voxMonitor = false)
            }
        } else {
            txThread = null
            currentTxLevel = 0f
            listener.onAudioLevel(0f, currentRxLevel)
            webRtcMesh.setLocalTransmitting(false)
            abandonGameDuck()
            sendControl(JSONObject().apply {
                put("type", "ptt")
                put("from", myPeerId)
                put("name", myNickname)
                put("talking", false)
            })
            if (voxEnabled && isConnected && !webRtcMesh.isMicCapturedByWebRtc()) {
                startVoxMonitorIfNeeded()
            }
        }
    }

    fun disconnect() {
        voxEnabled = false
        setTransmitting(false)
        stopWatchdog()
        rxGeneration.incrementAndGet()
        txGeneration.incrementAndGet()
        isVoxActive = false
        abandonGameDuck()
        if (isConnected) {
            sendControl(JSONObject().apply {
                put("type", "bye")
                put("from", myPeerId)
            })
        }
        webRtcMesh.closeAll()
        webRtcConnectedPeers.clear()
        privateSignaling.disconnect()
        signaling.disconnect()
        usingPrivateServer = false
        activeMqttPrefix = ""
        senderBuffers.clear()
        peers.clear()
        mutedPeers.clear()
        peerVolumes.clear()
        activeTalkers.clear()
        lastAudioAt.clear()
        currentTxLevel = 0f
        currentRxLevel = 0f
        isConnected = false
        listener.onAudioLevel(0f, 0f)
        listener.onRemoteTalking("", false)
        listener.onPeersChanged()
        listener.onConnectionState(false, 0, "غير متصل")
    }

    fun release() {
        released = true
        disconnect()
        webRtcMesh.release()
        privateSignaling.release()
        signaling.release()
        watchdogExecutor.shutdownNow()
        httpClient.dispatcher.executorService.shutdown()
    }

    private fun hasAnyRelayPeer(): Boolean = peers.keys.any { !webRtcConnectedPeers.containsKey(it) }

    /**
     * Unified callback invoked every 10ms by WebRTC AudioRecordDataCallback before Opus encoding.
     * Drives Human-Speech VAD, VOX gating, Noise Gate, MicGain, AudioWaveView, and ADPCM relay.
     */
    private fun handleWebRtcMicFrame(pcm16k: ShortArray, count: Int): Float {
        if (!isConnected || isPhoneCallActive) {
            if (isVoxActive) {
                isVoxActive = false
                webRtcMesh.setLocalTransmitting(false)
                abandonGameDuck()
                listener.onVoxStateChanged(false)
            }
            if (currentTxLevel > 0f) notifyLevels(0f, currentRxLevel)
            return 0f
        }

        val voxMode = voxEnabled && !isTransmitting
        if (!isTransmitting && !voxMode) {
            if (currentTxLevel > 0f) notifyLevels(0f, currentRxLevel)
            return 0f
        }

        val speechActive = processMicPcm(pcm16k, count, voxMode = voxMode, applyGainToArray = true)

        if (voxMode) {
            if (speechActive && !isVoxActive) {
                isVoxActive = true
                if (duckGameAudio) requestGameDuck()
                webRtcMesh.setLocalTransmitting(true)
                sendControl(JSONObject().apply {
                    put("type", "ptt")
                    put("from", myPeerId)
                    put("name", myNickname)
                    put("talking", true)
                })
                listener.onVoxStateChanged(true)
            } else if (!speechActive && isVoxActive) {
                isVoxActive = false
                webRtcMesh.setLocalTransmitting(false)
                abandonGameDuck()
                sendControl(JSONObject().apply {
                    put("type", "ptt")
                    put("from", myPeerId)
                    put("name", myNickname)
                    put("talking", false)
                })
                listener.onVoxStateChanged(false)
            }
        }

        val shouldTransmit = if (voxMode) isVoxActive else (speechActive || !strongNoiseGate)

        if (hasAnyRelayPeer()) {
            feedFallbackRelaySamples(pcm16k, count, shouldTransmit)
        } else {
            synchronized(relayAccumLock) {
                relayAccumPos = 0
            }
        }

        return if (shouldTransmit) {
            (micGain * gateEnvelope * txAgcGain * 0.72f).coerceIn(0.1f, 3.0f)
        } else {
            0f
        }
    }

    private fun feedFallbackRelaySamples(pcm16k: ShortArray, count: Int, shouldTransmit: Boolean) {
        synchronized(relayAccumLock) {
            if (shouldTransmit) {
                dtxTrailingSilenceSent = false
                var idx = 0
                while (idx < count) {
                    val space = frameSamples - relayAccumPos
                    val take = minOf(space, count - idx)
                    System.arraycopy(pcm16k, idx, relayAccum, relayAccumPos, take)
                    relayAccumPos += take
                    idx += take
                    if (relayAccumPos >= frameSamples) {
                        val encoded = ImaAdpcmCodec.encode(relayAccum, frameSamples, relayAdpcmState)
                        val packet = ByteArray(10 + encoded.size)
                        System.arraycopy(myPeerIdBytes, 0, packet, 0, 10)
                        System.arraycopy(encoded, 0, packet, 10, encoded.size)
                        publishAudioPayload(packet)
                        relayAccumPos = 0
                    }
                }
            } else {
                relayAccumPos = 0
                if (!dtxTrailingSilenceSent) {
                    dtxTrailingSilenceSent = true
                    val silence = ShortArray(frameSamples)
                    val encoded = ImaAdpcmCodec.encode(silence, silence.size, relayAdpcmState)
                    val packet = ByteArray(10 + encoded.size)
                    System.arraycopy(myPeerIdBytes, 0, packet, 0, 10)
                    System.arraycopy(encoded, 0, packet, 10, encoded.size)
                    publishAudioPayload(packet)
                }
            }
        }
    }

    /**
     * Actively lowers game volume via both AudioFocus MAY_DUCK AND temporary STREAM_MUSIC reduction
     * because many Android mobile games ignore AudioFocus duck requests.
     */
    @Suppress("DEPRECATION")
    private fun requestGameDuck() {
        synchronized(duckLock) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .build()
                    duckFocusRequest = req
                    audioManager.requestAudioFocus(req)
                } else {
                    audioManager.requestAudioFocus(
                        null,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                    )
                }

                if (savedMusicVolume == -1) {
                    val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    if (current > 1) {
                        savedMusicVolume = current
                        val target = (current * 0.28f).toInt().coerceAtLeast(1)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun abandonGameDuck() {
        synchronized(duckLock) {
            try {
                if (savedMusicVolume != -1) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, savedMusicVolume, 0)
                    savedMusicVolume = -1
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    duckFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                    duckFocusRequest = null
                } else {
                    audioManager.abandonAudioFocus(null)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun sendControl(obj: JSONObject) {
        val raw = obj.toString()
        if (usingPrivateServer) {
            privateSignaling.publishControl(raw)
        } else {
            signaling.publishControl(raw)
        }
    }

    private fun publishAudioPayload(packet: ByteArray) {
        if (usingPrivateServer) {
            privateSignaling.publishAudio(packet)
        } else {
            signaling.publishAudio(packet)
        }
    }

    private fun handleControlMessage(raw: String) {
        val msg = try {
            JSONObject(raw)
        } catch (_: Throwable) {
            return
        }

        val type = msg.optString("type")
        val from = msg.optString("from")
        if (from.isEmpty() || from == myPeerId) return

        when (type) {
            "hello" -> {
                peers[from] = msg.optString("name", "لاعب")
                sendControl(JSONObject().apply {
                    put("type", "welcome")
                    put("to", from)
                    put("from", myPeerId)
                    put("name", myNickname)
                })
                webRtcMesh.onPeerDiscovered(from)
                notifyState()
                listener.onPeersChanged()
            }

            "welcome" -> {
                val to = msg.optString("to", "")
                if (to == myPeerId) {
                    peers[from] = msg.optString("name", "لاعب")
                    webRtcMesh.onPeerDiscovered(from)
                    notifyState()
                    listener.onPeersChanged()
                }
            }

            "signal" -> {
                val to = msg.optString("to", "")
                if (to == myPeerId) {
                    val data = msg.optJSONObject("data") ?: return
                    webRtcMesh.handleSignal(from, data)
                }
            }

            "bye" -> {
                peers.remove(from)
                mutedPeers.remove(from)
                peerVolumes.remove(from)
                senderBuffers.remove(from)
                webRtcConnectedPeers.remove(from)
                lastAudioAt.remove(from)
                webRtcMesh.onPeerLeft(from)
                if (activeTalkers.remove(from) != null) {
                    val speaker = activeTalkers.values.firstOrNull() ?: ""
                    listener.onRemoteTalking(speaker, activeTalkers.isNotEmpty())
                }
                notifyState()
                listener.onPeersChanged()
            }

            "ptt", "ptt_hb" -> {
                val name = msg.optString("name", peers[from] ?: "لاعب")
                val talking = msg.optBoolean("talking", true)
                peers[from] = name
                if (talking) {
                    val wasTalking = activeTalkers.containsKey(from)
                    activeTalkers[from] = name
                    lastAudioAt[from] = System.currentTimeMillis()
                    if (!wasTalking || type == "ptt") {
                        val currentSpeaker = activeTalkers.values.firstOrNull() ?: ""
                        listener.onRemoteTalking(currentSpeaker, true)
                        listener.onPeersChanged()
                    }
                } else {
                    activeTalkers.remove(from)
                    lastAudioAt.remove(from)
                    val currentSpeaker = activeTalkers.values.firstOrNull() ?: ""
                    listener.onRemoteTalking(currentSpeaker, activeTalkers.isNotEmpty())
                    listener.onPeersChanged()
                }
            }

            "reaction" -> {
                if (mutedPeers[from] == true) return
                val name = msg.optString("name", peers[from] ?: "لاعب")
                val emoji = msg.optString("emoji", "")
                if (emoji.isNotEmpty()) {
                    listener.onReactionReceived(name, emoji)
                }
            }

            "ping_alert" -> {
                if (mutedPeers[from] == true) return
                val name = msg.optString("name", peers[from] ?: "لاعب")
                val code = msg.optString("code", "radar")
                val label = msg.optString("label", "")
                val emoji = msg.optString("emoji", "⚠️")
                if (label.isNotEmpty()) {
                    listener.onConvoyPingReceived(name, code, label, emoji)
                }
            }
        }
    }

    private fun handleAudioPacket(packet: ByteArray) {
        if (packet.size <= 13 || speakerMuted) return
        val senderId = String(packet, 0, 10, Charsets.US_ASCII)
        if (senderId == myPeerId || mutedPeers[senderId] == true) return
        // Skip MQTT ADPCM packets when this peer is already connected via WebRTC Opus
        if (webRtcConnectedPeers.containsKey(senderId)) return

        val now = System.currentTimeMillis()
        lastAudioAt[senderId] = now
        if (!activeTalkers.containsKey(senderId)) {
            activeTalkers[senderId] = peers[senderId] ?: "لاعب"
            val currentSpeaker = activeTalkers.values.firstOrNull() ?: ""
            listener.onRemoteTalking(currentSpeaker, true)
            listener.onPeersChanged()
        }

        val decoded = ImaAdpcmCodec.decode(packet, 10, packet.size - 10)
        if (decoded.isEmpty()) return

        val pcm16k = if (decoded.size in 400..520) upsample2x(decoded) else decoded

        val buf = senderBuffers.getOrPut(senderId) { SenderBuffer() }
        var offset = 0
        while (offset + chunkSamples <= pcm16k.size) {
            val chunk = pcm16k.copyOfRange(offset, offset + chunkSamples)
            while (!buf.queue.offer(chunk)) {
                buf.queue.poll()
            }
            offset += chunkSamples
        }
    }

    private fun upsample2x(in8k: ShortArray): ShortArray {
        val out = ShortArray(in8k.size * 2)
        for (i in in8k.indices) {
            val s0 = in8k[i].toInt()
            val s1 = if (i + 1 < in8k.size) in8k[i + 1].toInt() else s0
            out[i * 2] = s0.toShort()
            out[i * 2 + 1] = ((s0 + s1) / 2).toShort()
        }
        return out
    }

    private fun startWatchdog() {
        stopWatchdog()
        watchdogTick = 0
        watchdogTask = watchdogExecutor.scheduleAtFixedRate({
            watchdogTick++
            // Auto-detect active/ringing phone calls without needing READ_PHONE_STATE permission
            val audioMode = try {
                audioManager.mode
            } catch (_: Throwable) {
                AudioManager.MODE_NORMAL
            }
            val nowInCall = audioMode == AudioManager.MODE_IN_CALL || audioMode == AudioManager.MODE_RINGTONE
            if (nowInCall != isPhoneCallActive) {
                isPhoneCallActive = nowInCall
                webRtcMesh.setCallPaused(nowInCall)
                if (nowInCall) {
                    if (isTransmitting) setTransmitting(false)
                    if (isVoxActive) {
                        isVoxActive = false
                        webRtcMesh.setLocalTransmitting(false)
                        abandonGameDuck()
                        listener.onVoxStateChanged(false)
                    }
                }
                listener.onCallPausedChanged(nowInCall)
            }

            // Send talking heartbeat every ~1.2s while talking over WebRTC so listeners never prematurely drop indicator
            if (isConnected && (isTransmitting || isVoxActive) && watchdogTick % 8 == 0) {
                sendControl(JSONObject().apply {
                    put("type", "ptt_hb")
                    put("from", myPeerId)
                    put("name", myNickname)
                    put("talking", true)
                })
            }

            // Poll WebRTC inbound audio energy when WebRTC speakers are active
            if (isConnected && activeTalkers.isNotEmpty() && webRtcConnectedPeers.isNotEmpty()) {
                webRtcMesh.queryRemoteAudioLevel { lvl ->
                    if (activeTalkers.isNotEmpty()) {
                        notifyLevels(currentTxLevel, lvl)
                    }
                }
            }

            val now = System.currentTimeMillis()
            var changed = false
            for (id in activeTalkers.keys.toList()) {
                val last = lastAudioAt[id] ?: 0L
                val timeoutMs = if (webRtcConnectedPeers.containsKey(id)) 3000L else 950L
                if (now - last > timeoutMs) {
                    activeTalkers.remove(id)
                    lastAudioAt.remove(id)
                    changed = true
                }
            }
            if (changed) {
                val speaker = activeTalkers.values.firstOrNull() ?: ""
                listener.onRemoteTalking(speaker, activeTalkers.isNotEmpty())
                listener.onPeersChanged()
                if (activeTalkers.isEmpty()) {
                    currentRxLevel = 0f
                    listener.onAudioLevel(currentTxLevel, 0f)
                }
            }
        }, 150, 150, TimeUnit.MILLISECONDS)
    }

    private fun stopWatchdog() {
        watchdogTask?.cancel(false)
        watchdogTask = null
    }

    private fun startRxThread(myRxGen: Int) {
        rxThread = thread(start = true, name = "MicGame-RX-$myRxGen") {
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
                .setBufferSizeInBytes(maxOf(minBuf, chunkSamples * 14))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            val mixed = ShortArray(chunkSamples)
            val mixAccum = IntArray(chunkSamples)

            try {
                track.play()
                while (isConnected && rxGeneration.get() == myRxGen && !released) {
                    val tickStart = System.nanoTime()
                    mixAccum.fill(0)
                    var activeSources = 0

                    for ((senderId, buf) in senderBuffers.entries) {
                        if (mutedPeers[senderId] == true || webRtcConnectedPeers.containsKey(senderId)) {
                            buf.queue.clear()
                            continue
                        }
                        if (buf.preBuffering) {
                            if (buf.queue.size >= buf.targetPreBuffer) {
                                buf.preBuffering = false
                                buf.plcCount = 0
                                buf.waitTicks = 0
                            } else if (buf.queue.isNotEmpty()) {
                                buf.waitTicks++
                                if (buf.waitTicks >= 4) {
                                    buf.preBuffering = false
                                    buf.plcCount = 0
                                    buf.waitTicks = 0
                                }
                                continue
                            } else {
                                continue
                            }
                        }

                        val chunk = buf.queue.poll()
                        val peerVol = peerVolumes[senderId] ?: 1.0f
                        if (chunk != null) {
                            buf.plcCount = 0
                            buf.lastChunk = chunk
                            buf.cleanRunCount++
                            if (buf.cleanRunCount > 75 && buf.targetPreBuffer > 4) {
                                buf.targetPreBuffer--
                                buf.cleanRunCount = 0
                            }
                            for (i in 0 until chunkSamples) {
                                mixAccum[i] += (chunk[i] * peerVol).toInt()
                            }
                            activeSources++
                        } else if (activeTalkers.containsKey(senderId) && buf.lastChunk != null && buf.plcCount < 3) {
                            buf.cleanRunCount = 0
                            if (buf.plcCount == 0 && buf.targetPreBuffer < 6) {
                                buf.targetPreBuffer++
                            }
                            buf.plcCount++
                            val fade = when (buf.plcCount) {
                                1 -> 0.82f
                                2 -> 0.58f
                                else -> 0.32f
                            }
                            val prev = buf.lastChunk!!
                            for (i in 0 until chunkSamples) {
                                mixAccum[i] += (prev[i] * fade * peerVol).toInt()
                            }
                            activeSources++
                        } else {
                            buf.preBuffering = true
                            buf.lastChunk = null
                            buf.plcCount = 0
                            buf.waitTicks = 0
                        }
                    }

                    if (activeSources > 0 && !speakerMuted && !isPhoneCallActive) {
                        val norm = if (activeSources > 1) 1f / sqrt(activeSources.toFloat()) else 1f
                        for (i in 0 until chunkSamples) {
                            val s = (mixAccum[i] * norm).toInt().coerceIn(-32768, 32767).toShort()
                            mixed[i] = s
                        }
                        val rxRms = computeRms(mixed, chunkSamples)
                        notifyLevels(currentTxLevel, (rxRms * 3.5f).coerceIn(0f, 1f))

                        if (radioEffectEnabled) {
                            applyWalkieRadioEffect(mixed)
                        } else {
                            applyCleanVoicePostFilter(mixed)
                        }

                        synchronized(replayLock) {
                            if (replayBuffer.size >= replayCapacity) {
                                replayBuffer.removeFirst()
                            }
                            replayBuffer.addLast(mixed.copyOf())
                        }

                        track.write(mixed, 0, chunkSamples)
                    } else {
                        if (currentRxLevel > 0f && webRtcConnectedPeers.isEmpty()) {
                            notifyLevels(currentTxLevel, 0f)
                        }
                        val elapsedMs = (System.nanoTime() - tickStart) / 1_000_000L
                        val sleepMs = (18L - elapsedMs).coerceIn(4L, 18L)
                        Thread.sleep(sleepMs)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    track.stop()
                    track.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startTxLoop(myGen: Int, voxMonitor: Boolean) {
        if (webRtcMesh.isMicCapturedByWebRtc()) return
        txThread = thread(start = true, name = "MicGame-TX-$myGen") {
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
            val hwAgc = if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl.create(recorder.audioSessionId)?.apply { enabled = true }
            } else null

            val pcm = ShortArray(frameSamples)
            val adpcmState = intArrayOf(0, 0)

            try {
                recorder.startRecording()
                while (
                    txGeneration.get() == myGen &&
                    !released &&
                    !webRtcMesh.isMicCapturedByWebRtc() &&
                    (if (voxMonitor) (voxEnabled && isConnected && !isTransmitting) else isTransmitting)
                ) {
                    var readTotal = 0
                    while (readTotal < frameSamples && txGeneration.get() == myGen && !released && !webRtcMesh.isMicCapturedByWebRtc()) {
                        val r = recorder.read(pcm, readTotal, frameSamples - readTotal)
                        if (r > 0) readTotal += r else break
                    }
                    if (readTotal <= 0 || txGeneration.get() != myGen || webRtcMesh.isMicCapturedByWebRtc()) continue

                    if (isPhoneCallActive) {
                        if (isVoxActive) {
                            isVoxActive = false
                            abandonGameDuck()
                            listener.onVoxStateChanged(false)
                        }
                        continue
                    }

                    val speechActive = processMicPcm(pcm, readTotal, voxMode = voxMonitor, applyGainToArray = true)

                    if (voxMonitor) {
                        if (speechActive && !isVoxActive) {
                            isVoxActive = true
                            if (duckGameAudio) requestGameDuck()
                            sendControl(JSONObject().apply {
                                put("type", "ptt")
                                put("from", myPeerId)
                                put("name", myNickname)
                                put("talking", true)
                            })
                            listener.onVoxStateChanged(true)
                        } else if (!speechActive && isVoxActive) {
                            isVoxActive = false
                            abandonGameDuck()
                            sendControl(JSONObject().apply {
                                put("type", "ptt")
                                put("from", myPeerId)
                                put("name", myNickname)
                                put("talking", false)
                            })
                            listener.onVoxStateChanged(false)
                        }
                    }

                    val shouldTransmit = if (voxMonitor) isVoxActive else (speechActive || !strongNoiseGate)

                    if (shouldTransmit) {
                        dtxTrailingSilenceSent = false
                        val encoded = ImaAdpcmCodec.encode(pcm, readTotal, adpcmState)
                        val packet = ByteArray(10 + encoded.size)
                        System.arraycopy(myPeerIdBytes, 0, packet, 0, 10)
                        System.arraycopy(encoded, 0, packet, 10, encoded.size)
                        publishAudioPayload(packet)
                    } else if (!dtxTrailingSilenceSent) {
                        dtxTrailingSilenceSent = true
                        val silence = ShortArray(readTotal)
                        val encoded = ImaAdpcmCodec.encode(silence, silence.size, adpcmState)
                        val packet = ByteArray(10 + encoded.size)
                        System.arraycopy(myPeerIdBytes, 0, packet, 0, 10)
                        System.arraycopy(encoded, 0, packet, 10, encoded.size)
                        publishAudioPayload(packet)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                if (isVoxActive && !webRtcMesh.isMicCapturedByWebRtc()) {
                    isVoxActive = false
                    abandonGameDuck()
                    listener.onVoxStateChanged(false)
                }
                try {
                    aec?.release()
                    ns?.release()
                    hwAgc?.release()
                    recorder.stop()
                    recorder.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * TX processing with Human-Speech VAD (scales cleanly for both 10ms WebRTC & 60ms Relay frames):
     * Combines 140Hz rumble cut + 300-2600Hz speech-band energy ratio + Zero-Crossing Rate (ZCR)
     * + onset confirmation so game engines/gunfire/clicks do not trigger transmission.
     */
    private fun processMicPcm(
        pcm: ShortArray,
        count: Int,
        voxMode: Boolean,
        applyGainToArray: Boolean
    ): Boolean {
        val gain = micGain
        var sumSqTotal = 0.0
        var sumSqSpeech = 0.0
        var zeroCrossings = 0
        var prevSign = false
        var peak = 0.02f

        for (i in 0 until count) {
            val hp = txHp.process(pcm[i].toFloat() / 32768f)
            val a = abs(hp)
            if (a > peak) peak = a
            if (applyGainToArray) {
                pcm[i] = (hp * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
            sumSqTotal += hp * hp

            val speech = vadLp.process(vadHp.process(hp))
            sumSqSpeech += speech * speech
            val sign = speech >= 0f
            if (i > 0 && sign != prevSign) zeroCrossings++
            prevSign = sign
        }

        val totalRms = sqrt(sumSqTotal / count.coerceAtLeast(1)).toFloat()
        val speechRms = sqrt(sumSqSpeech / count.coerceAtLeast(1)).toFloat()
        val speechRatio = speechRms / (totalRms + 1e-5f)
        val zcr = zeroCrossings.toFloat() / count.coerceAtLeast(1)

        val isHumanSpeechFrame = if (voxMode) {
            speechRatio > 0.36f && zcr in 0.02f..0.46f
        } else {
            // When user explicitly holds PTT / opens Toggle, never block their voice by pitch/ZCR
            true
        }

        val frameMs = (count * 1000f / sampleRate).coerceAtLeast(5f)
        val gateOn = if (voxMode || strongNoiseGate) {
            val energyMetric = if (voxMode) speechRms else totalRms
            if (!isHumanSpeechFrame || energyMetric < ambientFloor) {
                ambientFloor = ambientFloor * 0.86f + energyMetric * 0.14f
            } else {
                ambientFloor = (ambientFloor * 0.994f + energyMetric * 0.006f).coerceAtMost(0.025f)
            }

            val multiplier = if (voxMode) 2.3f else 1.45f
            val minThresh = if (voxMode) 0.022f else 0.006f
            val threshold = maxOf(minThresh, ambientFloor * multiplier)
            val frameTriggered = isHumanSpeechFrame && energyMetric > threshold

            if (frameTriggered) {
                vadConfirmCount++
                val requiredConfirm = if (voxMode) (80f / frameMs).toInt().coerceAtLeast(2) else 1
                if (vadConfirmCount >= requiredConfirm) {
                    val holdMs = if (voxMode) 560f else 480f
                    gateHangoverFrames = (holdMs / frameMs).toInt().coerceAtLeast(3)
                }
            } else {
                vadConfirmCount = 0
                if (gateHangoverFrames > 0) gateHangoverFrames--
            }

            val active = gateHangoverFrames > 0
            val targetGate = if (active) 1.0f else 0.0f
            val step = if (targetGate > gateEnvelope) 0.72f else 0.25f
            gateEnvelope += (targetGate - gateEnvelope) * step
            active || gateEnvelope > 0.12f
        } else {
            gateEnvelope = 1.0f
            true
        }

        if (gateOn && peak > 0.025f) {
            val desired = (0.55f / peak).coerceIn(0.8f, 3.0f)
            txAgcGain += (desired - txAgcGain) * 0.14f
        }

        if (applyGainToArray) {
            val totalGain = gain * gateEnvelope * txAgcGain
            for (i in 0 until count) {
                val scaled = (pcm[i].toFloat() / 32768f) * totalGain
                val limited = if (abs(scaled) > 0.82f) tanh(scaled.toDouble()).toFloat() else scaled
                pcm[i] = (limited * 32767f).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }
        notifyLevels(if (gateOn) (speechRms * gateEnvelope * 4.2f).coerceIn(0f, 1f) else 0f, currentRxLevel)
        return gateOn
    }

    private fun applyCleanVoicePostFilter(pcm: ShortArray) {
        var peak = 0.04f
        for (i in pcm.indices) {
            val a = abs(pcm[i].toFloat() / 32768f)
            if (a > peak) peak = a
        }
        val desiredAgc = (0.60f / peak).coerceIn(0.9f, 2.6f)
        cleanAgcGain += (desiredAgc - cleanAgcGain) * 0.18f

        for (i in pcm.indices) {
            var x = (pcm[i].toFloat() / 32768f) * cleanAgcGain
            x = cleanHp.process(x)
            x = cleanLp.process(x)
            val out = if (abs(x) > 0.85f) tanh(x.toDouble()).toFloat() else x
            pcm[i] = (out * 31000f).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    private fun computeRms(pcm: ShortArray, count: Int): Float {
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = pcm[i].toFloat() / 32768f
            sumSq += s * s
        }
        return sqrt(sumSq / count.coerceAtLeast(1)).toFloat()
    }

    private fun notifyLevels(tx: Float, rx: Float) {
        val cleanTx = if (!isTransmitting && !isVoxActive) 0f else if (tx < 0.035f) 0f else tx
        val cleanRx = if (activeTalkers.isEmpty()) 0f else if (rx < 0.035f) 0f else rx
        currentTxLevel = cleanTx
        currentRxLevel = cleanRx
        val now = System.currentTimeMillis()
        if (now - lastLevelNotifyMs >= 33L || (cleanTx == 0f && cleanRx == 0f)) {
            lastLevelNotifyMs = now
            listener.onAudioLevel(cleanTx, cleanRx)
        }
    }

    private fun applyWalkieRadioEffect(pcm: ShortArray) {
        applyRadioDsp(pcm, rxHp1, rxHp2, rxLp1, rxLp2, rxPeak)
    }

    private fun notifyState() {
        val count = peers.size
        val hdCount = webRtcConnectedPeers.size
        val text = when {
            !isConnected -> "غير متصل"
            hdCount > 0 && webRtcMesh.hasTurnConfigured() -> "متصل: ${count + 1} • TURN HD"
            hdCount > 0 -> "متصل: ${count + 1} • مباشر HD"
            usingPrivateServer -> "متصل: ${count + 1} • سيرفر خاص"
            else -> "متصل: ${count + 1}"
        }
        listener.onConnectionState(isConnected, count, text)
    }

    companion object {
        @SuppressLint("MissingPermission")
        fun runSelfTest(
            micGain: Float,
            radioEffect: Boolean,
            onDone: () -> Unit
        ) {
            thread(start = true, name = "MicGame-SelfTest") {
                val sr = 16000
                val totalSamples = sr * 2
                val minIn = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sr,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minIn, 4096)
                )
                val buf = ShortArray(totalSamples)
                try {
                    recorder.startRecording()
                    var read = 0
                    while (read < totalSamples) {
                        val r = recorder.read(buf, read, minOf(640, totalSamples - read))
                        if (r > 0) read += r else break
                    }
                    recorder.stop()
                } catch (_: Throwable) {
                } finally {
                    try {
                        recorder.release()
                    } catch (_: Throwable) {
                    }
                }

                for (i in buf.indices) {
                    buf[i] = (buf[i].toFloat() * micGain).toInt().coerceIn(-32768, 32767).toShort()
                }
                if (radioEffect) {
                    val hp1 = BiquadFilter.highPass(sr.toDouble(), 380.0, 0.72)
                    val hp2 = BiquadFilter.highPass(sr.toDouble(), 380.0, 0.72)
                    val lp1 = BiquadFilter.lowPass(sr.toDouble(), 3400.0, 0.72)
                    val lp2 = BiquadFilter.lowPass(sr.toDouble(), 3400.0, 0.72)
                    val peakF = BiquadFilter.peaking(sr.toDouble(), 1600.0, 1.2, 4.5)
                    applyRadioDsp(buf, hp1, hp2, lp1, lp2, peakF)
                }

                val minOut = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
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
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(minOut, 4096))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                try {
                    track.play()
                    track.write(buf, 0, buf.size)
                    Thread.sleep(2100)
                } catch (_: Throwable) {
                } finally {
                    try {
                        track.stop()
                        track.release()
                    } catch (_: Throwable) {
                    }
                }
                onDone()
            }
        }

        private fun applyRadioDsp(
            pcm: ShortArray,
            hp1: BiquadFilter,
            hp2: BiquadFilter,
            lp1: BiquadFilter,
            lp2: BiquadFilter,
            peakF: BiquadFilter
        ) {
            var peak = 0.04f
            for (i in pcm.indices) {
                val a = abs(pcm[i].toFloat() / 32768f)
                if (a > peak) peak = a
            }
            val agc = (0.55f / peak).coerceIn(1.0f, 3.2f)

            for (i in pcm.indices) {
                var x = (pcm[i].toFloat() / 32768f) * agc
                x = hp1.process(x)
                x = hp2.process(x)
                x = lp1.process(x)
                x = lp2.process(x)
                x = peakF.process(x)

                val driven = tanh((x * 1.85f).toDouble()).toFloat()
                val grit = driven + (Random.nextFloat() * 2f - 1f) * abs(driven) * 0.025f

                pcm[i] = (grit * 28000f).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }
    }

    private class BiquadFilter(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun process(input: Float): Float {
            val x0 = input.toDouble()
            val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
            return y0.toFloat()
        }

        companion object {
            fun highPass(fs: Double, freq: Double, q: Double): BiquadFilter {
                val w0 = 2.0 * PI * freq / fs
                val alpha = sin(w0) / (2.0 * q)
                val cosW0 = cos(w0)
                val a0 = 1.0 + alpha
                return BiquadFilter(
                    b0 = ((1.0 + cosW0) / 2.0) / a0,
                    b1 = (-(1.0 + cosW0)) / a0,
                    b2 = ((1.0 + cosW0) / 2.0) / a0,
                    a1 = (-2.0 * cosW0) / a0,
                    a2 = (1.0 - alpha) / a0
                )
            }

            fun lowPass(fs: Double, freq: Double, q: Double): BiquadFilter {
                val w0 = 2.0 * PI * freq / fs
                val alpha = sin(w0) / (2.0 * q)
                val cosW0 = cos(w0)
                val a0 = 1.0 + alpha
                return BiquadFilter(
                    b0 = ((1.0 - cosW0) / 2.0) / a0,
                    b1 = (1.0 - cosW0) / a0,
                    b2 = ((1.0 - cosW0) / 2.0) / a0,
                    a1 = (-2.0 * cosW0) / a0,
                    a2 = (1.0 - alpha) / a0
                )
            }

            fun peaking(fs: Double, freq: Double, q: Double, gainDb: Double): BiquadFilter {
                val a = 10.0.pow(gainDb / 40.0)
                val w0 = 2.0 * PI * freq / fs
                val alpha = sin(w0) / (2.0 * q)
                val cosW0 = cos(w0)
                val a0 = 1.0 + alpha / a
                return BiquadFilter(
                    b0 = (1.0 + alpha * a) / a0,
                    b1 = (-2.0 * cosW0) / a0,
                    b2 = (1.0 - alpha * a) / a0,
                    a1 = (-2.0 * cosW0) / a0,
                    a2 = (1.0 - alpha / a) / a0
                )
            }
        }
    }
}
