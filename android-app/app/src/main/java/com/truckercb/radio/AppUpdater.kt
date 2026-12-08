package com.truckercb.radio

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Checks version.json directly on GitHub and downloads + prompts
 * 1-tap installation of newer MicGame.apk releases with live progress feedback.
 */
class AppUpdater(private val activity: Activity) {

    companion object {
        private const val VERSION_JSON_URL =
            "https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/version.json"
        private const val DEFAULT_APK_URL =
            "https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/MicGame.apk"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun checkForUpdates(manualCheck: Boolean = false) {
        var checkingDialog: AlertDialog? = null
        if (manualCheck && !activity.isFinishing) {
            activity.runOnUiThread {
                val box = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(48, 40, 48, 40)
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                val spinner = ProgressBar(activity)
                val label = TextView(activity).apply {
                    text = "  جاري التحقق من وجود تحديثات..."
                    textSize = 14f
                }
                box.addView(spinner)
                box.addView(label)
                checkingDialog = AlertDialog.Builder(activity)
                    .setTitle("التحقق من التحديثات")
                    .setView(box)
                    .setCancelable(false)
                    .show()
            }
        }

        val urlWithBust = "$VERSION_JSON_URL?t=${System.currentTimeMillis()}"
        val request = Request.Builder()
            .url(urlWithBust)
            .header("Cache-Control", "no-cache")
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (manualCheck) {
                    activity.runOnUiThread {
                        checkingDialog?.dismiss()
                        if (!activity.isFinishing) {
                            AlertDialog.Builder(activity)
                                .setTitle("تعذر الاتصال")
                                .setMessage("لم نتمكن من الوصول لخادم التحديثات. تأكد من اتصال الإنترنت ثم أعد المحاولة.")
                                .setPositiveButton("إعادة المحاولة") { _, _ -> checkForUpdates(manualCheck = true) }
                                .setNegativeButton("إغلاق", null)
                                .show()
                        }
                    }
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) {
                        if (manualCheck) {
                            activity.runOnUiThread {
                                checkingDialog?.dismiss()
                                if (!activity.isFinishing) {
                                    AlertDialog.Builder(activity)
                                        .setTitle("خطأ في الخادم (${it.code})")
                                        .setMessage("تعذر جلب بيانات التحديث حالياً.")
                                        .setPositiveButton("إعادة المحاولة") { _, _ -> checkForUpdates(manualCheck = true) }
                                        .setNegativeButton("إغلاق", null)
                                        .show()
                                }
                            }
                        }
                        return
                    }
                    val body = it.body?.string() ?: run {
                        if (manualCheck) activity.runOnUiThread { checkingDialog?.dismiss() }
                        return
                    }
                    val json = try {
                        JSONObject(body)
                    } catch (_: Throwable) {
                        if (manualCheck) {
                            activity.runOnUiThread {
                                checkingDialog?.dismiss()
                                Toast.makeText(activity, "بيانات التحديث غير صالحة", Toast.LENGTH_SHORT).show()
                            }
                        }
                        return
                    }

                    val remoteCode = json.optLong("versionCode", 0L)
                    val remoteName = json.optString("versionName", "")
                    val rawApk = json.optString("apkUrl", "")
                    val apkUrl = if (rawApk.startsWith("http")) rawApk else DEFAULT_APK_URL
                    val notes = json.optString("notes", "")

                    json.optJSONObject("config")?.let { cfg ->
                        val prefs = activity.getSharedPreferences("trucker_cb_prefs", Activity.MODE_PRIVATE)
                        val editor = prefs.edit()
                            .putString("remote_subtitle", cfg.optString("subtitle", ""))
                            .putString("remote_announcement", cfg.optString("announcement", ""))
                        if (cfg.has("signalingUrl")) {
                            editor.putString("remote_signaling_url", cfg.optString("signalingUrl", "").trim())
                        }
                        if (cfg.has("joinBaseUrl")) {
                            editor.putString("remote_join_base_url", cfg.optString("joinBaseUrl", "").trim())
                        }
                        cfg.optJSONArray("iceServers")?.let { iceArr ->
                            editor.putString("remote_ice_servers_json", iceArr.toString())
                        }
                        editor.apply()
                    }

                    val localCode = getCurrentVersionCode()
                    val localName = getCurrentVersionName()

                    activity.runOnUiThread {
                        checkingDialog?.dismiss()
                        if (activity.isFinishing) return@runOnUiThread

                        if (remoteCode > localCode) {
                            showUpdateDialog(remoteName, notes, apkUrl)
                        } else if (manualCheck) {
                            val msg = buildString {
                                append("أنت تستخدم أحدث إصدار من Mic Game ($localName • build $localCode).")
                                if (notes.isNotBlank()) {
                                    append("\n\nملاحظات الإصدار الحالي:\n")
                                    append(notes)
                                }
                            }
                            AlertDialog.Builder(activity)
                                .setTitle("✅ التطبيق محدّث")
                                .setMessage(msg)
                                .setPositiveButton("حسناً", null)
                                .show()
                        }
                    }
                }
            }
        })
    }

    private fun getCurrentVersionName(): String {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.packageManager.getPackageInfo(
                activity.packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            activity.packageManager.getPackageInfo(activity.packageName, 0)
        }
        return info.versionName ?: "1.0.0"
    }

    private fun showUpdateDialog(versionName: String, notes: String, apkUrl: String) {
        val msg = buildString {
            append("يتوفر تحديث جديد للتطبيق ($versionName).")
            if (notes.isNotBlank()) {
                append("\n\n")
                append(notes)
            }
        }

        AlertDialog.Builder(activity)
            .setTitle("تحديث جديد متاح 🚀")
            .setMessage(msg)
            .setPositiveButton("تحديث الآن") { _, _ ->
                downloadAndInstall(apkUrl)
            }
            .setNegativeButton("لاحقاً", null)
            .show()
    }

    private fun downloadAndInstall(apkUrl: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            Toast.makeText(
                activity,
                "اسمح بتثبيت التحديثات من هذا المصدر ثم أعد المحاولة",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(intent)
            return
        }

        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
        }
        val statusTv = TextView(activity).apply {
            text = "جاري بدء التحميل..."
            textSize = 13f
            setPadding(0, 16, 0, 0)
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 36, 48, 36)
            addView(progressBar)
            addView(statusTv)
        }

        val progressDialog = AlertDialog.Builder(activity)
            .setTitle("تحميل MicGame.apk")
            .setView(box)
            .setCancelable(false)
            .show()

        val request = Request.Builder().url("$apkUrl?t=${System.currentTimeMillis()}").build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                activity.runOnUiThread {
                    progressDialog.dismiss()
                    Toast.makeText(activity, "فشل تحميل التحديث", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful) {
                        activity.runOnUiThread {
                            progressDialog.dismiss()
                            Toast.makeText(activity, "فشل التحميل (${res.code})", Toast.LENGTH_SHORT).show()
                        }
                        return
                    }
                    val body = res.body ?: return
                    val totalBytes = body.contentLength()
                    val outFile = File(activity.cacheDir, "MicGame_update.apk")

                    try {
                        body.byteStream().use { input ->
                            FileOutputStream(outFile).use { output ->
                                val buf = ByteArray(8192)
                                var downloaded = 0L
                                var lastUiUpdate = 0L
                                while (true) {
                                    val read = input.read(buf)
                                    if (read == -1) break
                                    output.write(buf, 0, read)
                                    downloaded += read
                                    val now = System.currentTimeMillis()
                                    if (now - lastUiUpdate >= 100L) {
                                        lastUiUpdate = now
                                        val pct = if (totalBytes > 0) ((downloaded * 100) / totalBytes).toInt() else -1
                                        val mb = downloaded / (1024f * 1024f)
                                        activity.runOnUiThread {
                                            if (pct >= 0) {
                                                progressBar.isIndeterminate = false
                                                progressBar.progress = pct
                                                statusTv.text = String.format("تم تحميل %.2f MB (%d%%)", mb, pct)
                                            } else {
                                                progressBar.isIndeterminate = true
                                                statusTv.text = String.format("تم تحميل %.2f MB", mb)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        activity.runOnUiThread {
                            progressDialog.dismiss()
                            installApk(outFile)
                        }
                    } catch (_: Throwable) {
                        activity.runOnUiThread {
                            progressDialog.dismiss()
                            Toast.makeText(activity, "حدث خطأ أثناء حفظ التحديث", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        })
    }

    private fun installApk(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        activity.startActivity(intent)
    }

    private fun getCurrentVersionCode(): Long {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.packageManager.getPackageInfo(
                activity.packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            activity.packageManager.getPackageInfo(activity.packageName, 0)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    }
}
