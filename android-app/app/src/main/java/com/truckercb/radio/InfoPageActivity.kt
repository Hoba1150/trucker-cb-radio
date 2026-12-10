package com.truckercb.radio

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class InfoPageActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_VERSION_NAME = "version_name"
        const val MODE_ABOUT = "about"
        const val MODE_OVERLAY_HELP = "overlay_help"
        const val RESULT_RUN_NO_OVERLAY = 1002
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_info_page)

        val prefs = getSharedPreferences(AppConfigStore.PREFS_NAME, MODE_PRIVATE)
        val accent = prefs.getInt("accent_color", Color.parseColor("#FF9800"))
        val bg = prefs.getInt("bg_color", Color.parseColor("#0E1117"))
        val surface = prefs.getInt("surface_color", Color.parseColor("#1A1F28"))

        val root = findViewById<ScrollView>(R.id.infoPageRoot)
        val card = findViewById<LinearLayout>(R.id.cardInfoBody)
        val btnBack = findViewById<Button>(R.id.btnInfoBack)
        val tvHeader = findViewById<TextView>(R.id.tvInfoHeaderTitle)
        val tvBadge = findViewById<TextView>(R.id.tvInfoBadge)
        val tvMessage = findViewById<TextView>(R.id.tvInfoMessage)
        val btnPrimary = findViewById<Button>(R.id.btnInfoPrimary)
        val btnSecondary = findViewById<Button>(R.id.btnInfoSecondary)
        val btnFallback = findViewById<Button>(R.id.btnInfoFallback)

        val d = resources.displayMetrics.density
        window.statusBarColor = bg
        root.setBackgroundColor(bg)
        card.background = GradientDrawable().apply {
            cornerRadius = 18f * d
            setColor(surface)
            setStroke((1f * d).toInt(), Color.parseColor("#2A3240"))
        }
        btnBack.backgroundTintList = ColorStateList.valueOf(surface)
        tvHeader.setTextColor(accent)
        btnBack.setOnClickListener { finish() }

        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_ABOUT
        val versionName = intent.getStringExtra(EXTRA_VERSION_NAME).orEmpty().ifBlank { "1.8.0" }

        if (mode == MODE_OVERLAY_HELP) {
            tvHeader.text = "🪟 إذن الزر العائم"
            tvBadge.text = "تفعيل الظهور فوق الألعاب"
            tvMessage.text =
                "بعض هواتف أندرويد الحديثة تقفل إذن «الظهور فوق التطبيقات» مؤقتاً للتطبيقات المثبتة خارج المتجر.\n\n" +
                    "لفتحه في 10 ثوانٍ:\n" +
                    "1) اضغط «معلومات التطبيق» بالأسفل.\n" +
                    "2) اضغط الثلاث نقاط (⋮) بالأعلى ثم اختر «السماح بالإعدادات المقيدة» (Allow restricted settings).\n" +
                    "3) ارجع وفعّل إذن «الظهور فوق التطبيقات».\n\n" +
                    "أو يمكنك التشغيل الآن في وضع الخلفية والتحكم بالمايك من شريط الإشعارات."

            btnPrimary.visibility = View.VISIBLE
            btnPrimary.backgroundTintList = ColorStateList.valueOf(accent)
            btnPrimary.text = "⚙ معلومات التطبيق (⋮)"
            btnPrimary.setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            }

            btnSecondary.visibility = View.VISIBLE
            btnSecondary.text = "🪟 فتح إذن الظهور فوق التطبيقات"
            btnSecondary.setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }

            btnFallback.visibility = View.VISIBLE
            btnFallback.text = "▶ تشغيل بدون زر عائم (وضع الخلفية)"
            btnFallback.setOnClickListener {
                setResult(RESULT_RUN_NO_OVERLAY)
                finish()
            }
        } else {
            tvHeader.text = "ℹ عن Mic Game"
            tvBadge.text = "الإصدار $versionName"
            tvMessage.text =
                "تطبيق Mic Game للتواصل الصوتي الفوري والنقي فوق جميع ألعاب الأندرويد.\n\n" +
                    "• بث صوتي عالي الوضوح مع خفض صوت اللعبة تلقائياً.\n" +
                    "• زر عائم ذكي وقوائم مدمجة لا تحجب شاشة اللعب.\n" +
                    "• تخصيص كامل للأصوات والتنبيهات والألوان.\n\n" +
                    "الموقع الرسمي: https://micgameapp.vercel.app\n" +
                    "جميع الحقوق محفوظة © عبدالوهاب محمد"

            btnPrimary.visibility = View.VISIBLE
            btnPrimary.backgroundTintList = ColorStateList.valueOf(accent)
            btnPrimary.text = "🌐 زيارة الموقع الرسمي"
            btnPrimary.setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://micgameapp.vercel.app/")))
            }
        }
    }
}
