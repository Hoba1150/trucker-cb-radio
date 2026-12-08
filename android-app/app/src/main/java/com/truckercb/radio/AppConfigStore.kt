package com.truckercb.radio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Manages built-in sound presets, strictly validated local custom audio files,
 * and up to 10 customizable quick tactical alerts across all games.
 */
object AppConfigStore {

    const val PREFS_NAME = "trucker_cb_prefs"
    const val MAX_ALERTS = 10
    private const val MAX_AUDIO_BYTES = 2 * 1024 * 1024L // 2 MB max
    private val ALLOWED_EXTENSIONS = setOf("mp3", "wav", "ogg", "m4a", "aac")

    enum class SoundSlot(
        val key: String,
        val title: String,
        val maxDurationMs: Long,
        val minDurationMs: Long,
        val presets: List<String>
    ) {
        OPEN(
            key = "open",
            title = "صوت فتح المايك",
            maxDurationMs = 5000L,
            minDurationMs = 80L,
            presets = listOf(
                "لاسلكي كلاسيك (Squelch)",
                "نغمة تكتيكية سريعة",
                "نقرة حديثة ناعمة",
                "صفارة إرسال قصيرة"
            )
        ),
        CLOSE(
            key = "close",
            title = "صوت غلق المايك",
            maxDurationMs = 5000L,
            minDurationMs = 80L,
            presets = listOf(
                "Roger Beep كلاسيك",
                "تأكيد عسكري (K-Tone)",
                "إغلاق هادئ ناعم",
                "نغمة رقمية سريعة"
            )
        ),
        STATIC(
            key = "static",
            title = "صوت التشويش الخلفي",
            maxDurationMs = 15000L,
            minDurationMs = 500L,
            presets = listOf(
                "تشويش راديو دافئ",
                "تشويش هوائي ناعم (FM)",
                "نبضات تداخل خفيفة",
                "همهمة خلفية هادئة"
            )
        ),
        ALERT(
            key = "alert",
            title = "صوت التحذيرات السريعة",
            maxDurationMs = 5000L,
            minDurationMs = 80L,
            presets = listOf(
                "تنبيه ذكي مزدوج",
                "جرس إنذار حذر",
                "صافرة رادار حادة",
                "نغمة لطيفة هادئة"
            )
        )
    }

    sealed class ImportResult {
        data class Success(val displayName: String) : ImportResult()
        data class Error(val message: String) : ImportResult()
    }

    data class AlertItem(
        val code: String,
        val label: String,
        val emoji: String,
        val colorHex: String
    )

    val ALERT_COLORS = listOf(
        "#FF9800", "#FF5252", "#00E5FF", "#00E676", "#FFD600", "#E040FB"
    )

    private val DEFAULT_ALERTS = listOf(
        AlertItem("radar", "انتبه / خطر!", "⚠️", "#FF9800"),
        AlertItem("enemy", "عدو قريب!", "⚔️", "#FF5252"),
        AlertItem("brake", "توقف / تراجع!", "🛑", "#FF5252"),
        AlertItem("help", "أحتاج مساعدة!", "🆘", "#E040FB"),
        AlertItem("attack", "هجوم الآن!", "🎯", "#FFD600"),
        AlertItem("safe", "تم / الطريق آمن", "✅", "#00E676")
    )

    fun loadAlerts(context: Context): MutableList<AlertItem> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString("custom_alerts_json", null)
        if (raw.isNullOrBlank()) return DEFAULT_ALERTS.toMutableList()

        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<AlertItem>()
            for (i in 0 until minOf(arr.length(), MAX_ALERTS)) {
                val o = arr.getJSONObject(i)
                val label = o.optString("label", "").trim()
                val emoji = o.optString("emoji", "⚠️").trim().ifEmpty { "⚠️" }
                val code = o.optString("code", "alert_$i").trim().ifEmpty { "alert_$i" }
                val color = o.optString("color", "#FF9800").trim().ifEmpty { "#FF9800" }
                if (label.isNotEmpty()) {
                    list.add(AlertItem(code, label, emoji, color))
                }
            }
            if (list.isEmpty()) DEFAULT_ALERTS.toMutableList() else list
        } catch (_: Throwable) {
            DEFAULT_ALERTS.toMutableList()
        }
    }

    fun saveAlerts(context: Context, list: List<AlertItem>) {
        val capped = list.take(MAX_ALERTS)
        val arr = JSONArray()
        for ((idx, item) in capped.withIndex()) {
            arr.put(JSONObject().apply {
                put("code", item.code.ifBlank { "custom_$idx" })
                put("label", item.label.trim().take(28))
                put("emoji", item.emoji.trim().take(6).ifEmpty { "⚠️" })
                put("color", item.colorHex)
            })
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("custom_alerts_json", arr.toString())
            .apply()
    }

    fun resetAlerts(context: Context): MutableList<AlertItem> {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove("custom_alerts_json")
            .apply()
        return DEFAULT_ALERTS.toMutableList()
    }

    fun getSoundPresetIndex(context: Context, slot: SoundSlot): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt("sound_preset_${slot.key}", 0)
            .coerceIn(0, slot.presets.lastIndex)
    }

    fun setSoundPresetIndex(context: Context, slot: SoundSlot, index: Int) {
        clearCustomSound(context, slot)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt("sound_preset_${slot.key}", index.coerceIn(0, slot.presets.lastIndex))
            .apply()
    }

    fun getCustomSoundFile(context: Context, slot: SoundSlot): File? {
        val dir = File(context.filesDir, "custom_sounds")
        val f = File(dir, "${slot.key}.audio")
        return if (f.exists() && f.length() > 0L) f else null
    }

    fun getCustomSoundLabel(context: Context, slot: SoundSlot): String {
        val f = getCustomSoundFile(context, slot)
        if (f != null) {
            val savedName = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString("custom_sound_name_${slot.key}", null)
            return "ملف مخصص: ${savedName ?: f.name}"
        }
        val presetIdx = getSoundPresetIndex(context, slot)
        return "مدمج: ${slot.presets[presetIdx]}"
    }

    /**
     * Validates format (mp3/wav/ogg/m4a/aac), size (<= 2MB), audio track presence,
     * and duration (80ms-5s for SFX, 500ms-15s for static), then stores locally.
     */
    fun importCustomSound(context: Context, slot: SoundSlot, uri: Uri): ImportResult {
        val displayName = resolveDisplayName(context, uri) ?: "${slot.key}.audio"
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val mime = context.contentResolver.getType(uri)?.lowercase().orEmpty()

        val validMime = mime.startsWith("audio/")
        val validExt = ext in ALLOWED_EXTENSIONS
        if (!validMime && !validExt) {
            return ImportResult.Error("الصيغة غير مدعومة! الصيغ المسموحة فقط: MP3, WAV, OGG, M4A, AAC")
        }
        if (ext.isNotEmpty() && !validExt) {
            return ImportResult.Error("امتداد الملف .$ext غير مدعوم. استخدم MP3 أو WAV أو OGG أو M4A")
        }

        val fileSize = resolveFileSize(context, uri)
        if (fileSize > MAX_AUDIO_BYTES) {
            return ImportResult.Error("حجم الملف أكبر من المسموح! الحد الأقصى هو 2 ميجابايت")
        }

        val dir = File(context.filesDir, "custom_sounds")
        if (!dir.exists()) dir.mkdirs()
        val tempFile = File(dir, "${slot.key}.tmp")
        val finalFile = File(dir, "${slot.key}.audio")

        try {
            var copiedBytes = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val r = input.read(buf)
                        if (r == -1) break
                        copiedBytes += r
                        if (copiedBytes > MAX_AUDIO_BYTES) {
                            tempFile.delete()
                            return ImportResult.Error("حجم الملف يتجاوز الحد الأقصى (2 ميجابايت)")
                        }
                        output.write(buf, 0, r)
                    }
                }
            } ?: return ImportResult.Error("تعذر فتح الملف المختار")

            if (copiedBytes == 0L) {
                tempFile.delete()
                return ImportResult.Error("الملف الصوتي فارغ")
            }

            // Validate audio track & duration via MediaMetadataRetriever
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(tempFile.absolutePath)
                val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                if (hasAudio != null && hasAudio != "yes") {
                    tempFile.delete()
                    return ImportResult.Error("الملف المختار لا يحتوي على مسار صوتي صالح")
                }
                val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                val durMs = durStr?.toLongOrNull() ?: -1L
                if (durMs < slot.minDurationMs) {
                    tempFile.delete()
                    return ImportResult.Error("مدة الصوت قصيرة جداً (الحد الأدنى ${slot.minDurationMs} مللي ثانية)")
                }
                if (durMs > slot.maxDurationMs) {
                    tempFile.delete()
                    val maxSec = slot.maxDurationMs / 1000
                    return ImportResult.Error("مدة الصوت طويلة جداً! الحد الأقصى لـ ${slot.title} هو $maxSec ثوانٍ")
                }
            } catch (_: Throwable) {
                tempFile.delete()
                return ImportResult.Error("تعذر قراءة بيانات الصوت — تأكد أنه ملف صوتي سليم")
            } finally {
                try {
                    retriever.release()
                } catch (_: Throwable) {
                }
            }

            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }

            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString("custom_sound_name_${slot.key}", displayName)
                .apply()

            return ImportResult.Success(displayName)
        } catch (_: Throwable) {
            tempFile.delete()
            return ImportResult.Error("حدث خطأ أثناء استيراد الملف الصوتي")
        }
    }

    fun clearCustomSound(context: Context, slot: SoundSlot) {
        val f = File(File(context.filesDir, "custom_sounds"), "${slot.key}.audio")
        if (f.exists()) f.delete()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove("custom_sound_name_${slot.key}")
            .apply()
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveFileSize(context: Context, uri: Uri): Long {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
                } ?: -1L
        } catch (_: Throwable) {
            -1L
        }
    }
}
