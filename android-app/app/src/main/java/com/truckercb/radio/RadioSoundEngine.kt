package com.truckercb.radio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Hybrid CB Sound Engine:
 * Plays user-selected local audio files when customized, or falls back to
 * zero-latency procedural squelch, Roger Beep, reaction pop, alert tones, and static.
 */
class RadioSoundEngine(context: Context) {

    private val appContext = context.applicationContext
    private val sampleRate = 22050
    private val openPcm: ShortArray = buildOpenSquelchPcm()
    private val closePcm: ShortArray = buildCloseRogerBeepPcm()
    private val reactionPopPcm: ShortArray = buildReactionPopPcm()
    private val pingRadarPcm: ShortArray = buildToneSequencePcm(listOf(1900.0 to 55, 0.0 to 35, 2200.0 to 70))
    private val pingBrakePcm: ShortArray = buildToneSequencePcm(listOf(1400.0 to 70, 0.0 to 25, 950.0 to 110))
    private val pingFuelPcm: ShortArray = buildToneSequencePcm(listOf(1100.0 to 45, 0.0 to 30, 1100.0 to 45, 0.0 to 30, 1500.0 to 65))
    private val pingTurnPcm: ShortArray = buildToneSequencePcm(listOf(1200.0 to 45, 1600.0 to 65))

    @Volatile
    var effectsEnabled: Boolean = true

    @Volatile
    var staticEnabled: Boolean = true

    @Volatile
    var staticVolume: Float = 0.35f
        set(value) {
            field = value
            updateCustomStaticVolume()
        }

    @Volatile
    var ducked: Boolean = false

    @Volatile
    private var staticActive: Boolean = false
    private var staticThread: Thread? = null
    private var customStaticPlayer: MediaPlayer? = null

    fun playMicOpen() {
        if (!effectsEnabled) return
        val custom = AppConfigStore.getCustomSoundFile(appContext, AppConfigStore.SoundSlot.OPEN)
        if (custom != null && playCustomFile(custom, volume = 0.70f)) return
        playOnce(openPcm, volume = 0.55f)
    }

    fun playMicClose() {
        if (!effectsEnabled) return
        val custom = AppConfigStore.getCustomSoundFile(appContext, AppConfigStore.SoundSlot.CLOSE)
        if (custom != null && playCustomFile(custom, volume = 0.70f)) return
        playOnce(closePcm, volume = 0.50f)
    }

    fun playReactionPop() {
        if (!effectsEnabled) return
        playOnce(reactionPopPcm, volume = 0.40f)
    }

    fun playConvoyPing(code: String) {
        if (!effectsEnabled) return
        val custom = AppConfigStore.getCustomSoundFile(appContext, AppConfigStore.SoundSlot.ALERT)
        if (custom != null && playCustomFile(custom, volume = 0.80f)) return
        val pcm = when (code) {
            "radar", "enemy" -> pingRadarPcm
            "brake", "help" -> pingBrakePcm
            "fuel", "breakdown", "attack" -> pingFuelPcm
            else -> pingTurnPcm
        }
        playOnce(pcm, volume = 0.65f)
    }

    fun setStaticActive(active: Boolean) {
        if (!staticEnabled || !effectsEnabled) {
            stopStaticLoop()
            return
        }
        if (active == staticActive) return
        if (active) {
            startStaticLoop()
        } else {
            stopStaticLoop()
        }
    }

    fun reloadCustomSounds() {
        val wasActive = staticActive
        stopStaticLoop()
        if (wasActive && staticEnabled && effectsEnabled) {
            startStaticLoop()
        }
    }

    fun release() {
        stopStaticLoop()
    }

    private fun playCustomFile(file: File, volume: Float): Boolean {
        return try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(file.absolutePath)
                setVolume(volume, volume)
                setOnCompletionListener { player ->
                    try {
                        player.release()
                    } catch (_: Throwable) {
                    }
                }
                setOnErrorListener { player, _, _ ->
                    try {
                        player.release()
                    } catch (_: Throwable) {
                    }
                    true
                }
                prepare()
                start()
            }
            mp != null
        } catch (_: Throwable) {
            false
        }
    }

    private fun updateCustomStaticVolume() {
        val df = if (ducked) 0.25f else 1.0f
        val vol = (staticVolume * 0.45f * df).coerceIn(0f, 0.65f)
        try {
            customStaticPlayer?.setVolume(vol, vol)
        } catch (_: Throwable) {
        }
    }

    private fun startStaticLoop() {
        if (staticActive) return
        staticActive = true

        val customStatic = AppConfigStore.getCustomSoundFile(appContext, AppConfigStore.SoundSlot.STATIC)
        if (customStatic != null) {
            try {
                val df = if (ducked) 0.25f else 1.0f
                val vol = (staticVolume * 0.45f * df).coerceIn(0f, 0.65f)
                customStaticPlayer = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    setDataSource(customStatic.absolutePath)
                    isLooping = true
                    setVolume(vol, vol)
                    prepare()
                    start()
                }
                return
            } catch (_: Throwable) {
                try {
                    customStaticPlayer?.release()
                } catch (_: Throwable) {
                }
                customStaticPlayer = null
            }
        }

        staticThread = thread(start = true, name = "CB-Static") {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufSize = maxOf(minBuf, sampleRate / 10 * 2)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            val chunk = ShortArray(1024)
            var lastSample = 0f
            try {
                val duckFactor = if (ducked) 0.25f else 1.0f
                track.setVolume((staticVolume * 0.28f * duckFactor).coerceIn(0f, 0.35f))
                track.play()
                while (staticActive && staticEnabled && effectsEnabled) {
                    val df = if (ducked) 0.25f else 1.0f
                    track.setVolume((staticVolume * 0.28f * df).coerceIn(0f, 0.35f))
                    for (i in chunk.indices) {
                        val white = Random.nextFloat() * 2f - 1f
                        lastSample = lastSample * 0.65f + white * 0.35f
                        val crackle = if (Random.nextInt(900) == 0) 0.7f else 1.0f
                        chunk[i] = (lastSample * crackle * 11000f).toInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            .toShort()
                    }
                    track.write(chunk, 0, chunk.size)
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

    private fun stopStaticLoop() {
        staticActive = false
        try {
            customStaticPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Throwable) {
        }
        customStaticPlayer = null
        staticThread?.interrupt()
        staticThread = null
    }

    private fun playOnce(pcm: ShortArray, volume: Float) {
        thread(start = true, name = "CB-SFX") {
            val byteCount = pcm.size * 2
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(byteCount)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            try {
                track.write(pcm, 0, pcm.size)
                track.setVolume(volume)
                track.play()
                val durationMs = (pcm.size * 1000L) / sampleRate + 30L
                Thread.sleep(durationMs)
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

    private fun buildOpenSquelchPcm(): ShortArray {
        val totalSamples = (sampleRate * 0.065).toInt()
        val squelchEnd = (sampleRate * 0.030).toInt()
        val out = ShortArray(totalSamples)
        var lp = 0f
        for (i in 0 until totalSamples) {
            val env = if (i < squelchEnd) {
                0.7f
            } else {
                val t = (i - squelchEnd).toFloat() / (totalSamples - squelchEnd)
                1f - t
            }
            val s = if (i < squelchEnd) {
                val n = Random.nextFloat() * 2f - 1f
                lp = lp * 0.4f + n * 0.6f
                lp * 0.8f
            } else {
                val phase = 2.0 * PI * 1850.0 * i / sampleRate
                sin(phase).toFloat() * 0.9f
            }
            out[i] = (s * env * 22000f).toInt().toShort()
        }
        return out
    }

    private fun buildCloseRogerBeepPcm(): ShortArray {
        val t1End = (sampleRate * 0.045).toInt()
        val t2End = (sampleRate * 0.100).toInt()
        val totalSamples = (sampleRate * 0.145).toInt()
        val out = ShortArray(totalSamples)
        var lp = 0f
        for (i in 0 until totalSamples) {
            val s = when {
                i < t1End -> sin(2.0 * PI * 1350.0 * i / sampleRate).toFloat() * 0.85f
                i < t2End -> sin(2.0 * PI * 1750.0 * i / sampleRate).toFloat() * 0.85f
                else -> {
                    val tailProgress = (i - t2End).toFloat() / (totalSamples - t2End)
                    val n = Random.nextFloat() * 2f - 1f
                    lp = lp * 0.5f + n * 0.5f
                    lp * (1f - tailProgress) * 0.9f
                }
            }
            out[i] = (s * 20000f).toInt().toShort()
        }
        return out
    }

    private fun buildReactionPopPcm(): ShortArray {
        val totalSamples = (sampleRate * 0.055).toInt()
        val out = ShortArray(totalSamples)
        for (i in 0 until totalSamples) {
            val t = i.toFloat() / totalSamples
            val freq = 700.0 + 750.0 * t
            val env = (1f - t) * (1f - t)
            val s = sin(2.0 * PI * freq * i / sampleRate).toFloat()
            out[i] = (s * env * 16000f).toInt().toShort()
        }
        return out
    }

    private fun buildToneSequencePcm(segments: List<Pair<Double, Int>>): ShortArray {
        val totalSamples = segments.sumOf { (sampleRate * it.second) / 1000 }
        val out = ShortArray(totalSamples)
        var offset = 0
        for ((freq, durationMs) in segments) {
            val segLen = (sampleRate * durationMs) / 1000
            for (i in 0 until segLen) {
                val env = if (i < 40) i / 40f else if (segLen - i < 40) (segLen - i) / 40f else 1f
                val s = if (freq > 0.0) {
                    sin(2.0 * PI * freq * i / sampleRate).toFloat() * env * 21000f
                } else {
                    0f
                }
                if (offset + i < out.size) {
                    out[offset + i] = s.toInt().toShort()
                }
            }
            offset += segLen
        }
        return out
    }
}
