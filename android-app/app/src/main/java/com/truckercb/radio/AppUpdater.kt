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
 * Checks /version.json on the signaling server and downloads + prompts
 * 1-tap installation of newer TruckerCB.apk releases automatically.
 */
class AppUpdater(private val activity: Activity) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun checkForUpdates(wsServerUrl: String) {
        val httpBase = toHttpBase(wsServerUrl) ?: return
        val request = Request.Builder().url("$httpBase/version.json").build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                // Silent ignore when offline or local server not running yet
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) return
                    val body = it.body?.string() ?: return
                    val json = try {
                        JSONObject(body)
                    } catch (_: Throwable) {
                        return
                    }

                    val remoteCode = json.optLong("versionCode", 0L)
                    val remoteName = json.optString("versionName", "")
                    val apkPath = json.optString("apkUrl", "/download/TruckerCB.apk")
                    val notes = json.optString("notes", "")

                    if (remoteCode > getCurrentVersionCode()) {
                        val fullApkUrl = if (apkPath.startsWith("http")) apkPath else "$httpBase$apkPath"
                        activity.runOnUiThread {
                            if (!activity.isFinishing) {
                                showUpdateDialog(remoteName, notes, fullApkUrl)
                            }
                        }
                    }
                }
            }
        })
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

    private fun toHttpBase(wsUrl: String): String? {
        val trimmed = wsUrl.trim().trimEnd('/')
        return when {
            trimmed.startsWith("wss://", ignoreCase = true) -> "https://" + trimmed.substring(6)
            trimmed.startsWith("ws://", ignoreCase = true) -> "http://" + trimmed.substring(5)
            trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            else -> null
        }
    }
}
