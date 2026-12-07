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
 * Low-latency WSS-Relay Walkie-Talkie Voice Engine:
 * - Unified HiveMQ cluster so all room members hear each other reliably
 * - 16 kHz IMA-ADPCM 4-bit (40ms frames) with adaptive jitter buffer + PLC
 * - 3-layer Game Audio Rejection: Transient Game Ducking + Hardware AEC + Hangover Noise Gate
 * - Crisp Communication-Grade Walkie-Talkie DSP (380-3400Hz + presence boost + warm saturation)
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
        fun onPingUpdated(pingMs: Int) {}
        fun onAudioLevel(txLevel: Float, rxLevel: Float) {}
        fun onPeersChanged() {}
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sampleRate = 16000
    private val frameSamples = 640 // 40ms per packet (~323 bytes ADPCM)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val peers = ConcurrentHashMap<String, String>()
    private val mutedPeers = ConcurrentHashMap<String, Boolean>()
    private val activeTalkers = ConcurrentHashMap<String, String>()
    private val lastAudioAt = ConcurrentHashMap<String, Long>()
    private val rxQueue = LinkedBlockingQueue<ShortArray>(14)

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
    private var released = false

    @Volatile
    var micGain: Float = 1.0f
    @Volatile
    var radioEffectEnabled: Boolean = true
    @Volatile
    var duckGameAudio: Boolean = true
    @Volatile
    var strongNoiseGate: Boolean = true
    @Volatile
    var speakerMuted: Boolean = false

    private var duckFocusRequest: AudioFocusRequest? = null

    // TX rumble cut & adaptive noise floor with 240ms hangover
    private val txHp = BiquadFilter.highPass(sampleRate.toDouble(), 160.0, 0.707)
    private var gateEnvelope = 0f
    private var gateHangoverFrames = 0
    private var ambientFloor = 0.014f

    @Volatile
    private var currentTxLevel = 0f
    @Volatile
    private var currentRxLevel = 0f
    @Volatile
    private var lastLevelNotifyMs = 0L
    @Volatile
    private var lastRttProbeMs = 0L

    // Crisp communication-grade Walkie-Talkie DSP (380Hz - 3400Hz + presence boost)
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
                activeTalkers.clear()
                lastAudioAt.clear()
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

    fun setTransmitting(talking: Boolean) {
        if (isTransmitting == talking) return
        isTransmitting = talking
        val gen = txGeneration.incrementAndGet()
        if (talking) {
            if (duckGameAudio) requestGameDuck()
            ambientFloor = 0.014f
            gateHangoverFrames = 0
            sendControl(JSONObject().apply {
                put("type", "ptt")
                put("from", myPeerId)
                put("name", myNickname)
                put("talking", true)
            })
            startTxLoop(gen)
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
        }
    }

    fun disconnect() {
        setTransmitting(false)
        stopWatchdog()
        rxGeneration.incrementAndGet()
        if (isConnected) {
            sendControl(JSONObject().apply {
                put("type", "bye")
                put("from", myPeerId)
            })
        }
        signaling.disconnect()
        rxQueue.clear()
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

    @Suppress("DEPRECATION")
    private fun requestGameDuck() {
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
        } catch (_: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    private fun abandonGameDuck() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                duckFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                duckFocusRequest = null
            } else {
                audioManager.abandonAudioFocus(null)
            }
        } catch (_: Throwable) {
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
        if (from.isEmpty()) return

        // Handle own RTT echo from MQTT broker to measure real latency
        if (type == "rtt" && from == myPeerId) {
            val ts = msg.optLong("ts", 0L)
            if (ts > 0L) {
                val rtt = (System.currentTimeMillis() - ts).coerceIn(1L, 9999L).toInt()
                listener.onPingUpdated(rtt)
            }
            return
        }

        if (from == myPeerId) return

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

        val pcm = ImaAdpcmCodec.decode(packet, 10, packet.size - 10)
        if (pcm.isNotEmpty()) {
            while (!rxQueue.offer(pcm)) {
                rxQueue.poll()
            }
        }
    }

    private fun startWatchdog() {
        stopWatchdog()
        lastRttProbeMs = 0L
        watchdogTask = watchdogExecutor.scheduleAtFixedRate({
            val now = System.currentTimeMillis()
            if (isConnected && now - lastRttProbeMs >= 3000L) {
                lastRttProbeMs = now
                sendControl(JSONObject().apply {
                    put("type", "rtt")
                    put("from", myPeerId)
                    put("ts", now)
                })
            }
            var changed = false
            for (id in activeTalkers.keys.toList()) {
                val last = lastAudioAt[id] ?: 0L
                if (now - last > 550L) {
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
                .setBufferSizeInBytes(maxOf(minBuf, frameSamples * 8))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            var preBuffering = true
            var lastGoodFrame: ShortArray? = null
            var plcCount = 0

            try {
                track.play()
                while (isConnected && rxGeneration.get() == myRxGen && !released) {
                    if (preBuffering) {
                        // Wait for 2 frames (80ms) before starting a talk burst to absorb network jitter
                        if (rxQueue.size >= 2) {
                            preBuffering = false
                            plcCount = 0
                        } else {
                            val peek = rxQueue.peek()
                            if (peek == null) {
                                Thread.sleep(15)
                                continue
                            } else {
                                // If only 1 packet arrived and no more came in 45ms, play it anyway
                                Thread.sleep(45)
                                preBuffering = false
                                plcCount = 0
                            }
                        }
                    }

                    val frame = rxQueue.poll(22, TimeUnit.MILLISECONDS)
                    if (frame != null) {
                        plcCount = 0
                        lastGoodFrame = frame
                        if (!speakerMuted) {
                            val rxRms = computeRms(frame, frame.size)
                            notifyLevels(currentTxLevel, (rxRms * 3.5f).coerceIn(0f, 1f))
                            if (radioEffectEnabled) {
                                applyWalkieRadioEffect(frame)
                            }
                            track.write(frame, 0, frame.size)
                        }
                    } else if (activeTalkers.isNotEmpty() && lastGoodFrame != null && plcCount < 2 && !speakerMuted) {
                        // Packet Loss Concealment: gently fade previous frame on brief jitter instead of hard gap
                        plcCount++
                        val fade = if (plcCount == 1) 0.55f else 0.25f
                        val prev = lastGoodFrame ?: continue
                        val plc = ShortArray(prev.size) { i ->
                            (prev[i] * fade).toInt().toShort()
                        }
                        track.write(plc, 0, plc.size)
                    } else {
                        preBuffering = true
                        lastGoodFrame = null
                        if (currentRxLevel > 0f) {
                            notifyLevels(currentTxLevel, 0f)
                        }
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
    private fun startTxLoop(myGen: Int) {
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

            val pcm = ShortArray(frameSamples)
            val adpcmState = intArrayOf(0, 0)

            try {
                recorder.startRecording()
                while (isTransmitting && txGeneration.get() == myGen && !released) {
                    var readTotal = 0
                    while (readTotal < frameSamples && isTransmitting && txGeneration.get() == myGen && !released) {
                        val r = recorder.read(pcm, readTotal, frameSamples - readTotal)
                        if (r > 0) readTotal += r else break
                    }
                    if (readTotal > 0 && isTransmitting && txGeneration.get() == myGen) {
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

    /**
     * TX processing: 160 Hz rumble cut + adaptive noise gate with 240ms hangover + soft limiter.
     */
    private fun processMicPcm(pcm: ShortArray, count: Int) {
        val gain = micGain
        var sumSq = 0.0
        for (i in 0 until count) {
            val hp = txHp.process(pcm[i].toFloat() / 32768f)
            pcm[i] = (hp * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            sumSq += hp * hp
        }

        val rms = sqrt(sumSq / count.coerceAtLeast(1)).toFloat()
        if (strongNoiseGate) {
            if (rms < ambientFloor) {
                ambientFloor = ambientFloor * 0.85f + rms * 0.15f
            } else {
                ambientFloor = (ambientFloor * 0.993f + rms * 0.007f).coerceAtMost(0.038f)
            }
            val threshold = maxOf(0.018f, ambientFloor * 1.9f)
            if (rms > threshold) {
                gateHangoverFrames = 6 // 240ms holdover so word endings never clip
            } else if (gateHangoverFrames > 0) {
                gateHangoverFrames--
            }
            val targetGate = if (gateHangoverFrames > 0) 1.0f else 0.06f
            val step = if (targetGate > gateEnvelope) 0.55f else 0.18f
            gateEnvelope += (targetGate - gateEnvelope) * step
        } else {
            gateEnvelope = 1.0f
        }

        val totalGain = gain * gateEnvelope
        for (i in 0 until count) {
            // Soft saturation prevents harsh ADPCM clipping when speaking loudly
            val scaled = (pcm[i].toFloat() / 32768f) * totalGain
            val limited = if (abs(scaled) > 0.85f) tanh(scaled.toDouble()).toFloat() else scaled
            pcm[i] = (limited * 32767f).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        notifyLevels((rms * gateEnvelope * 4.0f).coerceIn(0f, 1f), currentRxLevel)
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

    /**
     * Crisp Communication-Grade Walkie-Talkie DSP:
     * 380Hz - 3400Hz bandpass + +4.5dB clarity presence + warm analog saturation.
     */
    private fun applyWalkieRadioEffect(pcm: ShortArray) {
        applyRadioDsp(pcm, rxHp1, rxHp2, rxLp1, rxLp2, rxPeak)
    }

    private fun notifyState() {
        val count = peers.size
        val text = if (isConnected) "متصل: ${count + 1}" else "غير متصل"
        listener.onConnectionState(isConnected, count, text)
    }

    companion object {
        /**
         * Records ~2.2 seconds of mic audio and plays it straight back through the
         * current radio DSP so a user can test their mic, speaker, and radio voice effect locally.
         */
        @SuppressLint("MissingPermission")
        fun runSelfTest(
            micGain: Float,
            radioEffect: Boolean,
            onDone: () -> Unit
        ) {
            thread(start = true, name = "MicGame-SelfTest") {
                val sr = 16000
                val totalSamples = sr * 2 // 2 seconds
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

                // Apply gain + radio effect if enabled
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

                // Warm analog radio saturation + subtle RF texture (preserves speech clarity)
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
