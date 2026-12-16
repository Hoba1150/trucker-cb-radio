package com.truckercb.radio

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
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

class UpdateActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CHECK_MODE = "check_mode"
        const val EXTRA_VERSION_NAME = "version_name"
        const val EXTRA_NOTES = "notes"
        const val EXTRA_APK_URL = "apk_url"
        private const val VERSION_JSON_URL =
            "https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/version_v2.json"
        private const val DEFAULT_APK_URL =
            "https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/MicGame.apk"
    }

    private lateinit var tvPill: TextView
    private lateinit var tvTitle: TextView
    private lateinit var tvVersionBadge: TextView
    private lateinit var scrollNotes: ScrollView
    private lateinit var tvNotes: TextView
    private lateinit var layoutProgress: LinearLayout
    private lateinit var pbDownload: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var btnUpdateNow: Button
    private lateinit var btnLater: Button

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var isDownloading = false
    private var activeApkUrl = DEFAULT_APK_URL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_update)

        tvPill = findViewById(R.id.tvUpdatePill)
        tvTitle = findViewById(R.id.tvUpdateTitle)
        tvVersionBadge = findViewById(R.id.tvUpdateVersionBadge)
        scrollNotes = findViewById(R.id.scrollUpdateNotes)
        tvNotes = findViewById(R.id.tvUpdateNotes)
        layoutProgress = findViewById(R.id.layoutUpdateProgress)
        pbDownload = findViewById(R.id.pbUpdateDownload)
        tvStatus = findViewById(R.id.tvUpdateProgressStatus)
        btnUpdateNow = findViewById(R.id.btnUpdateNow)
        btnLater = findViewById(R.id.btnUpdateLater)

        val checkMode = intent.getBooleanExtra(EXTRA_CHECK_MODE, false)
        if (checkMode) {
            runCheckFlow()
        } else {
            val versionName = intent.getStringExtra(EXTRA_VERSION_NAME).orEmpty().ifBlank { "جديد" }
            val notes = intent.getStringExtra(EXTRA_NOTES).orEmpty()
                .ifBlank { "تحسينات في نقاء الصوت واستقرار الاتصال." }
            activeApkUrl = intent.getStringExtra(EXTRA_APK_URL).orEmpty().ifBlank { DEFAULT_APK_URL }
            showAvailableState(versionName, notes, activeApkUrl)
        }

        btnLater.setOnClickListener {
            if (!isDownloading) finish()
        }
    }

    private fun runCheckFlow() {
        tvPill.text = "🔍 فحص التحديثات"
        tvTitle.text = "جاري البحث عن تحديثات..."
        tvVersionBadge.text = "الإصدار الحالي: ${currentVersionName()}"
        scrollNotes.visibility = View.GONE
        layoutProgress.visibility = View.VISIBLE
        pbDownload.isIndeterminate = true
        tvStatus.text = "جاري الاتصال بالخادم..."
        btnUpdateNow.visibility = View.GONE
        btnLater.text = "إلغاء"

        val req = Request.Builder()
            .url("$VERSION_JSON_URL?t=${System.currentTimeMillis()}")
            .header("Cache-Control", "no-cache")
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    showErrorState()
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful) {
                        runOnUiThread { if (!isFinishing) showErrorState() }
                        return
                    }
                    val raw = res.body?.string().orEmpty()
                    val json = try {
                        JSONObject(raw)
                    } catch (_: Throwable) {
                        runOnUiThread { if (!isFinishing) showErrorState() }
                        return
                    }

                    AppUpdater.persistRemoteConfig(this@UpdateActivity, json)
                    val remoteCode = json.optLong("versionCode", 0L)
                    val remoteName = json.optString("versionName", "")
                    val rawApk = json.optString("apkUrl", "")
                    val apkUrl = if (rawApk.startsWith("http")) rawApk else DEFAULT_APK_URL
                    val notes = json.optString("notes", "")
                    val localCode = currentVersionCode()

                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        if (remoteCode > localCode) {
                            showAvailableState(remoteName, notes, apkUrl)
                        } else {
                            showUpToDateState()
                        }
                    }
                }
            }
        })
    }

    private fun showUpToDateState() {
        tvPill.text = "✅ التطبيق محدّث"
        tvTitle.text = "أنت تستخدم أحدث إصدار"
        tvVersionBadge.text = "الإصدار الحالي: ${currentVersionName()}"
        layoutProgress.visibility = View.GONE
        scrollNotes.visibility = View.VISIBLE
        tvNotes.text = "تطبيق Mic Game على جهازك محدّث بالكامل ولا توجد تحديثات جديدة حالياً."
        btnUpdateNow.visibility = View.VISIBLE
        btnUpdateNow.text = "العودة للتطبيق"
        btnUpdateNow.setOnClickListener { finish() }
        btnLater.visibility = View.GONE
    }

    private fun showErrorState() {
        tvPill.text = "⚠️ تعذر الاتصال"
        tvTitle.text = "لم نتمكن من التحقق الآن"
        tvVersionBadge.text = "تأكد من اتصال الإنترنت"
        layoutProgress.visibility = View.GONE
        scrollNotes.visibility = View.GONE
        btnUpdateNow.visibility = View.VISIBLE
        btnUpdateNow.text = "🔄 إعادة المحاولة"
        btnUpdateNow.setOnClickListener { runCheckFlow() }
        btnLater.visibility = View.VISIBLE
        btnLater.text = "إغلاق"
    }

    private fun showAvailableState(versionName: String, notes: String, apkUrl: String) {
        activeApkUrl = apkUrl
        tvPill.text = "🛠️ تحديث وتحسين النظام"
        tvTitle.text = "إصدار جديد جاهز من Mic Game"
        tvVersionBadge.text = "الإصدار الجديد: $versionName"
        layoutProgress.visibility = View.GONE
        scrollNotes.visibility = View.VISIBLE
        tvNotes.text = notes.ifBlank { "تحسينات في نقاء الصوت واستقرار الاتصال." }
        btnUpdateNow.visibility = View.VISIBLE
        btnUpdateNow.isEnabled = true
        btnUpdateNow.text = "🚀 تحديث الآن"
        btnUpdateNow.setOnClickListener {
            if (!isDownloading) startInlineDownload(activeApkUrl)
        }
        btnLater.visibility = View.VISIBLE
        btnLater.text = "لاحقاً"
    }

    private fun startInlineDownload(apkUrl: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) {
            Toast.makeText(
                this,
                "اسمح بتثبيت التحديثات من هذا المصدر ثم ارجع واضغط تحديث الآن",
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }

        isDownloading = true
        btnUpdateNow.isEnabled = false
        btnUpdateNow.text = "⏳ جاري تحميل التحديث..."
        btnLater.visibility = View.GONE
        layoutProgress.visibility = View.VISIBLE
        pbDownload.isIndeterminate = false
        pbDownload.progress = 0
        tvStatus.text = "جاري الاتصال بخادم التحميل..."

        val request = Request.Builder().url("$apkUrl?t=${System.currentTimeMillis()}").build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                runOnUiThread {
                    resetDownloadUi("تعذر الاتصال — اضغط لإعادة المحاولة")
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful) {
                        runOnUiThread {
                            resetDownloadUi("فشل التحميل (${res.code}) — أعد المحاولة")
                        }
                        return
                    }
                    val body = res.body ?: return
                    val totalBytes = body.contentLength()
                    val outFile = File(cacheDir, "MicGame_update.apk")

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
                                    if (now - lastUiUpdate >= 80L) {
                                        lastUiUpdate = now
                                        val pct = if (totalBytes > 0) ((downloaded * 100) / totalBytes).toInt() else -1
                                        val mb = downloaded / (1024f * 1024f)
                                        val totalMb = totalBytes / (1024f * 1024f)
                                        runOnUiThread {
                                            if (pct >= 0) {
                                                pbDownload.isIndeterminate = false
                                                pbDownload.progress = pct
                                                tvStatus.text = String.format("تم تحميل %.2f / %.2f MB (%d%%)", mb, totalMb, pct)
                                            } else {
                                                pbDownload.isIndeterminate = true
                                                tvStatus.text = String.format("تم تحميل %.2f MB", mb)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        runOnUiThread {
                            isDownloading = false
                            pbDownload.progress = 100
                            tvStatus.text = "✅ اكتمل التحميل — جاري فتح التثبيت..."
                            btnUpdateNow.isEnabled = true
                            btnUpdateNow.text = "📦 تثبيت التحديث الآن"
                            installApk(outFile)
                        }
                    } catch (_: Throwable) {
                        runOnUiThread {
                            resetDownloadUi("حدث خطأ أثناء حفظ الملف — أعد المحاولة")
                        }
                    }
                }
            }
        })
    }

    private fun resetDownloadUi(message: String) {
        isDownloading = false
        btnUpdateNow.isEnabled = true
        btnUpdateNow.text = "🚀 إعادة محاولة التحديث"
        btnLater.visibility = View.VISIBLE
        tvStatus.text = message
    }

    private fun installApk(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            this,
            "$packageName.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        startActivity(intent)
    }

    private fun currentVersionName(): String {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            info.versionName ?: "1.8.0"
        } catch (_: Throwable) {
            "1.8.0"
        }
    }

    private fun currentVersionCode(): Long {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
            else @Suppress("DEPRECATION") info.versionCode.toLong()
        } catch (_: Throwable) {
            0L
        }
    }
}
