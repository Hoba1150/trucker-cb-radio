package com.truckercb.radio

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Checks version.json directly on GitHub (free forever) and downloads + prompts
 * 1-tap installation of newer TruckerCB.apk releases automatically.
 */
class AppUpdater(private val activity: Activity) {

    companion object {
        private const val VERSION_JSON_URL =
            "https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/version.json"
        private const val DEFAULT_APK_URL =
            "https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/TruckerCB.apk"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun checkForUpdates(manualCheck: Boolean = false) {
        if (manualCheck) {
            activity.runOnUiThread {
                Toast.makeText(activity, "جاري البحث عن تحديث...", Toast.LENGTH_SHORT).show()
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
                        Toast.makeText(activity, "تعذر الاتصال للتحقق من التحديثات", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) {
                        if (manualCheck) {
                            activity.runOnUiThread {
                                Toast.makeText(activity, "تعذر جلب بيانات التحديث", Toast.LENGTH_SHORT).show()
                            }
                        }
                        return
                    }
                    val body = it.body?.string() ?: return
                    val json = try {
                        JSONObject(body)
                    } catch (_: Throwable) {
                        return
                    }

                    val remoteCode = json.optLong("versionCode", 0L)
                    val remoteName = json.optString("versionName", "")
                    val rawApk = json.optString("apkUrl", "")
                    val apkUrl = if (rawApk.startsWith("http")) rawApk else DEFAULT_APK_URL
                    val notes = json.optString("notes", "")

                    // Apply live Remote Config immediately without rebuilding APK
                    json.optJSONObject("config")?.let { cfg ->
                        val prefs = activity.getSharedPreferences("trucker_cb_prefs", Activity.MODE_PRIVATE)
                        prefs.edit()
                            .putString("remote_subtitle", cfg.optString("subtitle", ""))
                            .putString("remote_announcement", cfg.optString("announcement", ""))
                            .apply()
                    }

                    if (remoteCode > getCurrentVersionCode()) {
                        activity.runOnUiThread {
                            if (!activity.isFinishing) {
                                showUpdateDialog(remoteName, notes, apkUrl)
                            }
                        }
                    } else if (manualCheck) {
                        activity.runOnUiThread {
                            Toast.makeText(
                                activity,
                                "أنت تستخدم أحدث إصدار (${getCurrentVersionName()})",
                                Toast.LENGTH_SHORT
                            ).show()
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
            .setTitle("تحديث تلقائي")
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

        Toast.makeText(activity, "جاري تحميل التحديث...", Toast.LENGTH_SHORT).show()
        val request = Request.Builder().url(apkUrl).build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                activity.runOnUiThread {
                    Toast.makeText(activity, "فشل تحميل التحديث", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) return
                    val bytes = it.body?.bytes() ?: return
                    val outFile = File(activity.cacheDir, "update.apk")
                    outFile.writeBytes(bytes)

                    activity.runOnUiThread {
                        installApk(outFile)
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
