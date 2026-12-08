package com.truckercb.radio

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Manages local custom audio files (open, close, static, alert) and
 * up to 10 customizable quick tactical alerts across all games.
 */
object AppConfigStore {

    const val PREFS_NAME = "trucker_cb_prefs"
    const val MAX_ALERTS = 10

    enum class SoundSlot(val key: String, val title: String) {
        OPEN("open", "صوت فتح المايك"),
        CLOSE("close", "صوت غلق المايك"),
        STATIC("static", "صوت التشويش الخلفي"),
        ALERT("alert", "صوت التحذيرات السريعة")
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

    fun getCustomSoundFile(context: Context, slot: SoundSlot): File? {
        val dir = File(context.filesDir, "custom_sounds")
        val f = File(dir, "${slot.key}.audio")
        return if (f.exists() && f.length() > 0L) f else null
    }

    fun getCustomSoundLabel(context: Context, slot: SoundSlot): String {
        val f = getCustomSoundFile(context, slot) ?: return "افتراضي (مدمج)"
        val savedName = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("custom_sound_name_${slot.key}", null)
        return if (!savedName.isNullOrBlank()) savedName else f.name
    }

    fun importCustomSound(context: Context, slot: SoundSlot, uri: Uri): String? {
        return try {
            val dir = File(context.filesDir, "custom_sounds")
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, "${slot.key}.audio")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return null

            val displayName = resolveDisplayName(context, uri) ?: "${slot.key}.audio"
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString("custom_sound_name_${slot.key}", displayName)
                .apply()
            displayName
        } catch (_: Throwable) {
            null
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
}
