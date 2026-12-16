package com.truckercb.radio

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Checks version.json on GitHub and opens the full-screen UpdateActivity
 * without any legacy AlertDialog popups.
 */
class AppUpdater(private val activity: Activity) {

    companion object {
        private const val VERSION_JSON_URL =
            "https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/version_v2.json"
        private const val DEFAULT_APK_URL =
            "https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/MicGame.apk"

        fun persistRemoteConfig(context: Context, json: JSONObject) {
            json.optJSONObject("config")?.let { cfg ->
                val prefs = context.getSharedPreferences(AppConfigStore.PREFS_NAME, Context.MODE_PRIVATE)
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
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun checkForUpdates(manualCheck: Boolean = false) {
        if (manualCheck) {
            if (!activity.isFinishing) {
                activity.startActivity(
                    Intent(activity, UpdateActivity::class.java).apply {
                        putExtra(UpdateActivity.EXTRA_CHECK_MODE, true)
                    }
                )
            }
            return
        }

        val request = Request.Builder()
            .url("$VERSION_JSON_URL?t=${System.currentTimeMillis()}")
            .header("Cache-Control", "no-cache")
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {}

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) return
                    val body = it.body?.string() ?: return
                    val json = try {
                        JSONObject(body)
                    } catch (_: Throwable) {
                        return
                    }

                    persistRemoteConfig(activity, json)

                    val remoteCode = json.optLong("versionCode", 0L)
                    val remoteName = json.optString("versionName", "")
                    val rawApk = json.optString("apkUrl", "")
                    val apkUrl = if (rawApk.startsWith("http")) rawApk else DEFAULT_APK_URL
                    val notes = json.optString("notes", "")

                    if (remoteCode > getCurrentVersionCode()) {
                        activity.runOnUiThread {
                            if (!activity.isFinishing) {
                                activity.startActivity(
                                    Intent(activity, UpdateActivity::class.java).apply {
                                        putExtra(UpdateActivity.EXTRA_VERSION_NAME, remoteName)
                                        putExtra(UpdateActivity.EXTRA_NOTES, notes)
                                        putExtra(UpdateActivity.EXTRA_APK_URL, apkUrl)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        })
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
