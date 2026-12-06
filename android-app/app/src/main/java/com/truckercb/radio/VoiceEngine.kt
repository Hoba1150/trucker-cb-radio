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
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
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
 * - 16 kHz IMA-ADPCM 4-bit (40ms frames) with dedicated jitter-buffer thread
 * - 3-layer Game Audio Rejection: Transient Game Ducking + Hardware AEC + Adaptive Noise Gate
 * - Pronounced 24dB/oct Cascaded Walkie-Talkie DSP (700-2000Hz + nasal horn + overdrive)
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
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sampleRate = 16000
    private val frameSamples = 640 // 40ms per packet (~323 bytes ADPCM)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val peers = ConcurrentHashMap<String, String>()
    private val activeTalkers = ConcurrentHashMap<String, String>()
    private val lastAudioAt = ConcurrentHashMap<String, Long>()
    private val rxQueue = ConcurrentLinkedQueue<ShortArray>()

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

    // TX rumble cut & adaptive noise floor
    private val txHp = BiquadFilter.highPass(sampleRate.toDouble(), 200.0, 0.707)
    private var gateEnvelope = 0f
    private var ambientFloor = 0.015f

    // 24 dB/oct Steep Cascaded Walkie-Talkie DSP for unmistakable radio voice
    private val rxHp1 = BiquadFilter.highPass(sampleRate.toDouble(), 700.0, 0.75)
    private val rxHp2 = BiquadFilter.highPass(sampleRate.toDouble(), 700.0, 0.75)
    private val rxLp1 = BiquadFilter.lowPass(sampleRate.toDouble(), 2050.0, 0.75)
    private val rxLp2 = BiquadFilter.lowPass(sampleRate.toDouble(), 2050.0, 0.75)
    private val rxPeak = BiquadFilter.peaking(sampleRate.toDouble(), 1250.0, 1.8, 11.0)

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

    fun setTransmitting(talking: Boolean) {
        if (isTransmitting == talking) return
        isTransmitting = talking
        val gen = txGeneration.incrementAndGet()
        if (talking) {
            if (duckGameAudio) requestGameDuck()
            ambientFloor = 0.015f
            sendControl(JSONObject().apply {
                put("type", "ptt")
                put("from", myPeerId)
                put("name", myNickname)
                put("talking", true)
            })
            startTxLoop(gen)
        } else {
            txThread = null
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
        activeTalkers.clear()
        lastAudioAt.clear()
        isConnected = false
        listener.onRemoteTalking("", false)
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

        val from = msg.optString("from")
        if (from.isEmpty() || from == myPeerId) return

        when (msg.optString("type")) {
            "hello" -> {
                peers[from] = msg.optString("name", "لاعب")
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
                    peers[from] = msg.optString("name", "لاعب")
                    notifyState()
                }
            }

            "bye" -> {
                peers.remove(from)
                lastAudioAt.remove(from)
                if (activeTalkers.remove(from) != null) {
                    val speaker = activeTalkers.values.firstOrNull() ?: ""
                    listener.onRemoteTalking(speaker, activeTalkers.isNotEmpty())
                }
                notifyState()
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
            }
        }
    }

    private fun handleAudioPacket(packet: ByteArray) {
        if (packet.size <= 13 || speakerMuted) return
        val senderId = String(packet, 0, 10, Charsets.US_ASCII)
        if (senderId == myPeerId) return

        val now = System.currentTimeMillis()
        lastAudioAt[senderId] = now
        if (!activeTalkers.containsKey(senderId)) {
            activeTalkers[senderId] = peers[senderId] ?: "لاعب"
            val currentSpeaker = activeTalkers.values.firstOrNull() ?: ""
            listener.onRemoteTalking(currentSpeaker, true)
        }

        val pcm = ImaAdpcmCodec.decode(packet, 10, packet.size - 10)
        if (pcm.isNotEmpty()) {
            while (rxQueue.size >= 5) {
                rxQueue.poll()
            }
            rxQueue.offer(pcm)
        }
    }

    private fun startWatchdog() {
        stopWatchdog()
        watchdogTask = watchdogExecutor.scheduleAtFixedRate({
            val now = System.currentTimeMillis()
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
                .setBufferSizeInBytes(maxOf(minBuf, frameSamples * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            try {
                track.play()
                while (isConnected && rxGeneration.get() == myRxGen && !released) {
                    val frame = rxQueue.poll()
                    if (frame != null) {
                        if (!speakerMuted) {
                            if (radioEffectEnabled) {
                                applyWalkieRadioEffect(frame)
                            }
                            track.write(frame, 0, frame.size)
                        }
                    } else {
                        Thread.sleep(10)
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
     * TX processing: 200 Hz truck-rumble cut + adaptive noise gate to block game speaker bleed.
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
            // Track quietest ambient noise floor slowly and gate out speaker bleed below 2.1x floor
            if (rms < ambientFloor) {
                ambientFloor = ambientFloor * 0.8f + rms * 0.2f
            } else {
                ambientFloor = (ambientFloor * 0.992f + rms * 0.008f).coerceAtMost(0.045f)
            }
            val threshold = maxOf(0.022f, ambientFloor * 2.0f)
            val targetGate = if (rms > threshold) 1.0f else 0.07f
            val step = if (targetGate > gateEnvelope) 0.45f else 0.14f
            gateEnvelope += (targetGate - gateEnvelope) * step
        } else {
            gateEnvelope = 1.0f
        }

        val totalGain = gain * gateEnvelope
        for (i in 0 until count) {
            val out = (pcm[i].toFloat() * totalGain).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            pcm[i] = out
        }
    }

    /**
     * Unmistakable Walkie-Talkie / CB Radio Voice DSP:
     * 24dB/oct steep bandpass (700Hz - 2050Hz) + +11dB nasal horn + hard overdrive + radio texture.
     */
    private fun applyWalkieRadioEffect(pcm: ShortArray) {
        var peak = 0.04f
        for (i in pcm.indices) {
            val a = abs(pcm[i].toFloat() / 32768f)
            if (a > peak) peak = a
        }
        val agc = (0.50f / peak).coerceIn(1.0f, 3.8f)

        for (i in pcm.indices) {
            var x = (pcm[i].toFloat() / 32768f) * agc
            x = rxHp1.process(x)
            x = rxHp2.process(x)
            x = rxLp1.process(x)
            x = rxLp2.process(x)
            x = rxPeak.process(x)

            // Strong walkie-talkie speaker distortion + voice-modulated micro-crackle
            val driven = tanh((x * 4.5f + 0.06f).toDouble()).toFloat() - 0.06f
            val grit = driven + (Random.nextFloat() * 2f - 1f) * abs(driven) * 0.08f
            // Subtle 6-bit transducer quantization texture
            val crushed = ((grit * 24f).toInt() / 24f) * 0.35f + grit * 0.65f

            pcm[i] = (crushed * 27000f).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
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
                    val hp1 = BiquadFilter.highPass(sr.toDouble(), 700.0, 0.75)
                    val hp2 = BiquadFilter.highPass(sr.toDouble(), 700.0, 0.75)
                    val lp1 = BiquadFilter.lowPass(sr.toDouble(), 2050.0, 0.75)
                    val lp2 = BiquadFilter.lowPass(sr.toDouble(), 2050.0, 0.75)
                    val peakF = BiquadFilter.peaking(sr.toDouble(), 1250.0, 1.8, 11.0)
                    var peak = 0.04f
                    for (s in buf) {
                        val a = abs(s.toFloat() / 32768f)
                        if (a > peak) peak = a
                    }
                    val agc = (0.50f / peak).coerceIn(1.0f, 3.8f)
                    for (i in buf.indices) {
                        var x = (buf[i].toFloat() / 32768f) * agc
                        x = peakF.process(lp2.process(lp1.process(hp2.process(hp1.process(x)))))
                        val driven = tanh((x * 4.5f + 0.06f).toDouble()).toFloat() - 0.06f
                        val grit = driven + (Random.nextFloat() * 2f - 1f) * abs(driven) * 0.08f
                        buf[i] = (grit * 27000f).toInt().coerceIn(-32768, 32767).toShort()
                    }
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
