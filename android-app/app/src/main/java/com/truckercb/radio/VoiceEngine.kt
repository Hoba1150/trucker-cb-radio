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
 * Unified High-Clarity, Anti-Stutter WSS-Relay Voice Engine for all games:
 * - 16 kHz IMA-ADPCM (60ms frames = 16.6 pkt/s) + True DTX (0 bytes on silence)
 * - Self-adapting per-sender 20ms jitter buffers + multi-speaker mixing + PLC
 * - Human-Speech VAD (300-2600Hz band ratio + ZCR + 2-frame onset) for accurate VOX & Noise Gate
 * - Active Game Audio Ducking (AudioFocus + temporary STREAM_MUSIC reduction during TX)
 * - TX Auto-Leveling AGC + RX ADPCM De-hiss post-filter + 10-second Instant Replay buffer
 */
class VoiceEngine(
    context: Context,
    private val listener: Listener
) {

    data class PeerInfo(
        val peerId: String,
        val name: String,
        val isTalking: Boolean,
        val isMuted: Boolean
    )

    interface Listener {
        fun onConnectionState(connected: Boolean, peerCount: Int, statusText: String)
        fun onRemoteTalking(peerName: String, talking: Boolean)
        fun onReactionReceived(peerName: String, emoji: String) {}
        fun onConvoyPingReceived(peerName: String, code: String, label: String, emoji: String) {}
        fun onAudioLevel(txLevel: Float, rxLevel: Float) {}
        fun onPeersChanged() {}
        fun onVoxStateChanged(transmitting: Boolean) {}
        fun onError(message: String)
    }

    private class SenderBuffer {
        val queue = LinkedBlockingQueue<ShortArray>(26)
        var preBuffering = true
        var targetPreBuffer = 3 // Adapts between 3 (60ms) and 5 (100ms) based on network jitter
        var cleanRunCount = 0
        var lastChunk: ShortArray? = null
        var plcCount = 0
        var waitTicks = 0
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sampleRate = 16000
    private val frameSamples = 960 // 60ms = 16.6 pkt/s for minimal overhead + full 16kHz clarity
    private val chunkSamples = 320 // Uniform 20ms mixing chunk at 16 kHz

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val peers = ConcurrentHashMap<String, String>()
    private val mutedPeers = ConcurrentHashMap<String, Boolean>()
    private val activeTalkers = ConcurrentHashMap<String, String>()
    private val lastAudioAt = ConcurrentHashMap<String, Long>()
    private val senderBuffers = ConcurrentHashMap<String, SenderBuffer>()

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

    private var duckFocusRequest: AudioFocusRequest? = null
    private val duckLock = Any()
    private var savedMusicVolume: Int = -1

    // TX rumble cut, speech-band VAD (300-2600Hz), AGC, & noise gate with hangover
    private val txHp = BiquadFilter.highPass(sampleRate.toDouble(), 140.0, 0.707)
    private val vadHp = BiquadFilter.highPass(sampleRate.toDouble(), 300.0, 0.707)
    private val vadLp = BiquadFilter.lowPass(sampleRate.toDouble(), 2600.0, 0.707)
    private var txAgcGain = 1.4f
    private var gateEnvelope = 0f
    private var gateHangoverFrames = 0
    private var vadConfirmCount = 0
    private var ambientFloor = 0.014f
    private var dtxTrailingSilenceSent = false

    @Volatile
    private var currentTxLevel = 0f
    @Volatile
    private var currentRxLevel = 0f
    @Volatile
    private var lastLevelNotifyMs = 0L

    // Clean HD Voice Post-Filter (removes 4-bit ADPCM stair-step hiss)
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

    private val signaling = MqttWsSignaling(
        httpClient = httpClient,
        listener = object : MqttWsSignaling.Listener {
            override fun onConnected() {
                isConnected = true
                startRxThread(rxGeneration.incrementAndGet())
                startWatchdog()
                sendControl(JSONObject().apply {
                    put("type", "hello")
                    put("from", myPeerId)
                    put("name", myNickname)
                })
                notifyState()

                if (voxEnabled) {
                    startVoxMonitorIfNeeded()
                }

                if (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                    listener.onError("صوت الهاتف مكتوم — ارفع صوت الوسائط لسماع أصدقائك")
                }
            }

            override fun onControlMessage(payload: String) {
                handleControlMessage(payload)
            }

            override fun onAudioMessage(payload: ByteArray) {
                handleAudioPacket(payload)
            }

            override fun onDisconnected(reason: String) {
                isConnected = false
                rxGeneration.incrementAndGet()
                txGeneration.incrementAndGet()
                isVoxActive = false
                abandonGameDuck()
                activeTalkers.clear()
                lastAudioAt.clear()
                senderBuffers.clear()
                listener.onRemoteTalking("", false)
                listener.onConnectionState(false, peers.size, reason)
            }
        }
    )

    fun connect(roomCode: String, nickname: String) {
        disconnect()
        myNickname = nickname
        listener.onConnectionState(false, 0, "جاري الاتصال...")

        val cleanRoom = roomCode.trim().uppercase().replace(Regex("[^0-9A-Z_-]"), "")
        val prefix = "micgame/v2/$cleanRoom"
        val lwt = JSONObject().apply {
            put("type", "bye")
            put("from", myPeerId)
        }.toString()

        signaling.connect(prefix, myPeerId, lwt)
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
                abandonGameDuck()
                listener.onVoxStateChanged(false)
            }
        }
    }

    private fun startVoxMonitorIfNeeded() {
        if (!isConnected || !voxEnabled) return
        val gen = txGeneration.incrementAndGet()
        isVoxActive = false
        vadConfirmCount = 0
        startTxLoop(gen, voxMonitor = true)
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
        listener.onPeersChanged()
    }

    fun isPeerMuted(peerId: String): Boolean = mutedPeers[peerId] == true

    fun getPeersSnapshot(): List<PeerInfo> {
        return peers.entries.map { (id, name) ->
            PeerInfo(
                peerId = id,
                name = name,
                isTalking = activeTalkers.containsKey(id),
                isMuted = mutedPeers[id] == true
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
            ambientFloor = 0.014f
            gateHangoverFrames = 0
            vadConfirmCount = 0
            dtxTrailingSilenceSent = false
            sendControl(JSONObject().apply {
                put("type", "ptt")
                put("from", myPeerId)
                put("name", myNickname)
                put("talking", true)
            })
            startTxLoop(gen, voxMonitor = false)
        } else {
            txThread = null
            currentTxLevel = 0f
            listener.onAudioLevel(0f, currentRxLevel)
            abandonGameDuck()
            sendControl(JSONObject().apply {
                put("type", "ptt")
                put("from", myPeerId)
                put("name", myNickname)
                put("talking", false)
            })
            if (voxEnabled && isConnected) {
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
        signaling.disconnect()
        senderBuffers.clear()
        peers.clear()
        mutedPeers.clear()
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
        signaling.release()
        watchdogExecutor.shutdownNow()
        httpClient.dispatcher.executorService.shutdown()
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
                        val target = (current * 0.35f).toInt().coerceAtLeast(1)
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
        signaling.publishControl(obj.toString())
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
                notifyState()
                listener.onPeersChanged()
            }

            "welcome" -> {
                val to = msg.optString("to", "")
                if (to == myPeerId) {
                    peers[from] = msg.optString("name", "لاعب")
                    notifyState()
                    listener.onPeersChanged()
                }
            }

            "bye" -> {
                peers.remove(from)
                mutedPeers.remove(from)
                senderBuffers.remove(from)
                lastAudioAt.remove(from)
                if (activeTalkers.remove(from) != null) {
                    val speaker = activeTalkers.values.firstOrNull() ?: ""
                    listener.onRemoteTalking(speaker, activeTalkers.isNotEmpty())
                }
                notifyState()
                listener.onPeersChanged()
            }

            "ptt" -> {
                val name = msg.optString("name", "لاعب")
                val talking = msg.optBoolean("talking", false)
                peers[from] = name
                if (talking) {
                    activeTalkers[from] = name
                    lastAudioAt[from] = System.currentTimeMillis()
                } else {
                    activeTalkers.remove(from)
                    lastAudioAt.remove(from)
                }
                val currentSpeaker = activeTalkers.values.firstOrNull() ?: ""
                listener.onRemoteTalking(currentSpeaker, activeTalkers.isNotEmpty())
                listener.onPeersChanged()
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

        // Support legacy 8 kHz packets cleanly if any peer sends 480 samples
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
        watchdogTask = watchdogExecutor.scheduleAtFixedRate({
            val now = System.currentTimeMillis()
            var changed = false
            for (id in activeTalkers.keys.toList()) {
                val last = lastAudioAt[id] ?: 0L
                if (now - last > 700L) {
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
                        if (mutedPeers[senderId] == true) {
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
                        if (chunk != null) {
                            buf.plcCount = 0
                            buf.lastChunk = chunk
                            buf.cleanRunCount++
                            if (buf.cleanRunCount > 60 && buf.targetPreBuffer > 3) {
                                buf.targetPreBuffer--
                                buf.cleanRunCount = 0
                            }
                            for (i in 0 until chunkSamples) {
                                mixAccum[i] += chunk[i].toInt()
                            }
                            activeSources++
                        } else if (activeTalkers.containsKey(senderId) && buf.lastChunk != null && buf.plcCount < 3) {
                            // Self-adapting jitter buffer: widen pre-buffer on underrun to prevent repeat stutter
                            buf.cleanRunCount = 0
                            if (buf.plcCount == 0 && buf.targetPreBuffer < 5) {
                                buf.targetPreBuffer++
                            }
                            buf.plcCount++
                            val fade = when (buf.plcCount) {
                                1 -> 0.65f
                                2 -> 0.35f
                                else -> 0.12f
                            }
                            val prev = buf.lastChunk!!
                            for (i in 0 until chunkSamples) {
                                mixAccum[i] += (prev[i] * fade).toInt()
                            }
                            activeSources++
                        } else {
                            buf.preBuffering = true
                            buf.lastChunk = null
                            buf.plcCount = 0
                            buf.waitTicks = 0
                        }
                    }

                    if (activeSources > 0 && !speakerMuted) {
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
                        if (currentRxLevel > 0f) {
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
                    (if (voxMonitor) (voxEnabled && isConnected && !isTransmitting) else isTransmitting)
                ) {
                    var readTotal = 0
                    while (readTotal < frameSamples && txGeneration.get() == myGen && !released) {
                        val r = recorder.read(pcm, readTotal, frameSamples - readTotal)
                        if (r > 0) readTotal += r else break
                    }
                    if (readTotal <= 0 || txGeneration.get() != myGen) continue

                    val speechActive = processMicPcm(pcm, readTotal, voxMode = voxMonitor)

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
                        signaling.publishAudio(packet)
                    } else if (!dtxTrailingSilenceSent) {
                        dtxTrailingSilenceSent = true
                        val silence = ShortArray(readTotal)
                        val encoded = ImaAdpcmCodec.encode(silence, silence.size, adpcmState)
                        val packet = ByteArray(10 + encoded.size)
                        System.arraycopy(myPeerIdBytes, 0, packet, 0, 10)
                        System.arraycopy(encoded, 0, packet, 10, encoded.size)
                        signaling.publishAudio(packet)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                if (isVoxActive) {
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
     * TX processing with Human-Speech VAD:
     * Combines 140Hz rumble cut + 300-2600Hz speech-band energy ratio + Zero-Crossing Rate (ZCR)
     * + 2-frame onset confirmation (for VOX) so game engines/gunfire/clicks do not trigger transmission.
     */
    private fun processMicPcm(pcm: ShortArray, count: Int, voxMode: Boolean): Boolean {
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
            pcm[i] = (hp * 32767f).toInt().coerceIn(-32768, 32767).toShort()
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
            // Strict human speech signature: strong 300-2600Hz formant energy + vocal ZCR range
            speechRatio > 0.50f && zcr in 0.035f..0.38f
        } else {
            // Slightly relaxed for Noise Gate so whispers still pass
            speechRatio > 0.40f && zcr in 0.025f..0.45f
        }

        val gateOn = if (strongNoiseGate || voxMode) {
            if (!isHumanSpeechFrame || speechRms < ambientFloor) {
                ambientFloor = ambientFloor * 0.86f + speechRms * 0.14f
            } else {
                ambientFloor = (ambientFloor * 0.994f + speechRms * 0.006f).coerceAtMost(0.038f)
            }

            val multiplier = if (voxMode) 2.5f else 1.85f
            val minThresh = if (voxMode) 0.026f else 0.016f
            val threshold = maxOf(minThresh, ambientFloor * multiplier)
            val frameTriggered = isHumanSpeechFrame && speechRms > threshold

            if (frameTriggered) {
                vadConfirmCount++
                val requiredConfirm = if (voxMode) 2 else 1
                if (vadConfirmCount >= requiredConfirm) {
                    gateHangoverFrames = if (voxMode) 9 else 5 // ~540ms VOX hold / 300ms gate hold
                }
            } else {
                vadConfirmCount = 0
                if (gateHangoverFrames > 0) gateHangoverFrames--
            }

            val active = gateHangoverFrames > 0
            val targetGate = if (active) 1.0f else 0.0f
            val step = if (targetGate > gateEnvelope) 0.65f else 0.25f
            gateEnvelope += (targetGate - gateEnvelope) * step
            active || gateEnvelope > 0.12f
        } else {
            gateEnvelope = 1.0f
            true
        }

        if (gateOn && peak > 0.025f) {
            val desired = (0.55f / peak).coerceIn(0.8f, 3.2f)
            txAgcGain += (desired - txAgcGain) * 0.14f
        }

        val totalGain = gain * gateEnvelope * txAgcGain
        for (i in 0 until count) {
            val scaled = (pcm[i].toFloat() / 32768f) * totalGain
            val limited = if (abs(scaled) > 0.82f) tanh(scaled.toDouble()).toFloat() else scaled
            pcm[i] = (limited * 32767f).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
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
        currentTxLevel = tx
        currentRxLevel = rx
        val now = System.currentTimeMillis()
        if (now - lastLevelNotifyMs >= 33L || (tx == 0f && rx == 0f)) {
            lastLevelNotifyMs = now
            listener.onAudioLevel(tx, rx)
        }
    }

    private fun applyWalkieRadioEffect(pcm: ShortArray) {
        applyRadioDsp(pcm, rxHp1, rxHp2, rxLp1, rxLp2, rxPeak)
    }

    private fun notifyState() {
        val count = peers.size
        val text = if (isConnected) "متصل: ${count + 1}" else "غير متصل"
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
