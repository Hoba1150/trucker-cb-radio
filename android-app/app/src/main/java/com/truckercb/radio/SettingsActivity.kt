package com.truckercb.radio

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("trucker_cb_prefs", MODE_PRIVATE) }

    private lateinit var settingsScroll: ScrollView
    private lateinit var cardTheme: LinearLayout
    private lateinit var tvSettingsTitle: TextView
    private lateinit var btnBack: Button

    private var accentColor = Color.parseColor("#FF9800")
    private var bgColor = Color.parseColor("#0E1117")
    private var surfaceColor = Color.parseColor("#1A1F28")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        settingsScroll = findViewById(R.id.settingsScroll)
        cardTheme = findViewById(R.id.cardTheme)
        tvSettingsTitle = findViewById(R.id.tvSettingsTitle)
        btnBack = findViewById(R.id.btnBackSettings)

        btnBack.setOnClickListener { finish() }

        accentColor = prefs.getInt("accent_color", Color.parseColor("#FF9800"))
        bgColor = prefs.getInt("bg_color", Color.parseColor("#0E1117"))
        surfaceColor = prefs.getInt("surface_color", Color.parseColor("#1A1F28"))

        applyColors()
        setupThemePickers()
    }

    private fun setupThemePickers() {
        val swatches = listOf(
            R.id.sColorAmber to "#FF9800",
            R.id.sColorGreen to "#00E676",
            R.id.sColorCyan to "#00E5FF",
            R.id.sColorRed to "#FF5252",
            R.id.sColorPurple to "#E040FB",
            R.id.sColorGold to "#FFD600"
        )
        for ((id, hex) in swatches) {
            val v = findViewById<View>(id)
            val c = Color.parseColor(hex)
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c)
                setStroke((2.5f * resources.displayMetrics.density).toInt(), Color.WHITE)
            }
            v.setOnClickListener {
                accentColor = c
                prefs.edit().putInt("accent_color", c).apply()
                applyColors()
                pushLiveTheme()
            }
        }

        findViewById<Button>(R.id.sBgCarbon).setOnClickListener { setBg("#0E1117", "#1A1F28") }
        findViewById<Button>(R.id.sBgMidnight).setOnClickListener { setBg("#090F1E", "#141E33") }
        findViewById<Button>(R.id.sBgAmoled).setOnClickListener { setBg("#000000", "#121316") }
    }

    private fun setBg(bgHex: String, surfHex: String) {
        bgColor = Color.parseColor(bgHex)
        surfaceColor = Color.parseColor(surfHex)
        prefs.edit().putInt("bg_color", bgColor).putInt("surface_color", surfaceColor).apply()
        applyColors()
    }

    private fun applyColors() {
        val d = resources.displayMetrics.density
        window.statusBarColor = bgColor
        settingsScroll.setBackgroundColor(bgColor)
        cardTheme.background = GradientDrawable().apply {
            cornerRadius = 18f * d
            setColor(surfaceColor)
            setStroke((1f * d).toInt(), Color.parseColor("#2A3240"))
        }
        btnBack.backgroundTintList = ColorStateList.valueOf(surfaceColor)
        tvSettingsTitle.setTextColor(accentColor)
    }

    private fun pushLiveTheme() {
        if (!WalkieOverlayService.isRunning) return
        startService(Intent(this, WalkieOverlayService::class.java).apply {
            action = WalkieOverlayService.ACTION_UPDATE_SETTINGS
            putExtra(WalkieOverlayService.EXTRA_ACCENT_COLOR, accentColor)
        })
    }
}
