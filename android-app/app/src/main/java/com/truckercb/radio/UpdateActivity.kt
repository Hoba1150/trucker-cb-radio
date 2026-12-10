package com.truckercb.radio

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class UpdateActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_VERSION_NAME = "version_name"
        const val EXTRA_NOTES = "notes"
        const val EXTRA_APK_URL = "apk_url"
    }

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_update)

        val versionName = intent.getStringExtra(EXTRA_VERSION_NAME).orEmpty().ifBlank { "جديد" }
        val notes = intent.getStringExtra(EXTRA_NOTES).orEmpty()
            .ifBlank { "تحسينات في الأداء وجودة الصوت واستقرار الاتصال." }
        val apkUrl = intent.getStringExtra(EXTRA_APK_URL).orEmpty()
            .ifBlank { "https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/MicGame.apk" }

        findViewById<TextView>(R.id.tvUpdateVersionBadge).text = "الإصدار الجديد: $versionName"
        findViewById<TextView>(R.id.tvUpdateNotes).text = notes

        layoutProgress = findViewById(R.id.layoutUpdateProgress)
        pbDownload = findViewById(R.id.pbUpdateDownload)
        tvStatus = findViewById(R.id.tvUpdateProgressStatus)
        btnUpdateNow = findViewById(R.id.btnUpdateNow)
        btnLater = findViewById(R.id.btnUpdateLater)

        btnUpdateNow.setOnClickListener {
            if (!isDownloading) {
                startInlineDownload(apkUrl)
            }
        }

        btnLater.setOnClickListener {
            if (!isDownloading) {
                finish()
            }
        }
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
}
