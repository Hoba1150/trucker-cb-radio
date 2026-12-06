package com.truckercb.radio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class SettingsActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("trucker_cb_prefs", MODE_PRIVATE) }

    private lateinit var settingsScroll: ScrollView
    private lateinit var cardTheme: LinearLayout
    private lateinit var cardAudio: LinearLayout
    private lateinit var cardOverlay: LinearLayout
    private lateinit var tvSettingsTitle: TextView
    private lateinit var btnBack: Button

    private lateinit var sCbDuckGame: CheckBox
    private lateinit var sCbNoiseGate: CheckBox
    private lateinit var sCbRadioEffect: CheckBox
    private lateinit var sCbEffects: CheckBox
    private lateinit var sCbStatic: CheckBox

    private lateinit var sSbMicVolume: SeekBar
    private lateinit var sSbStaticVolume: SeekBar
    private lateinit var sSbOverlaySize: SeekBar
    private lateinit var sSbOverlayAlpha: SeekBar

    private lateinit var sTvMicVolume: TextView
    private lateinit var sTvStaticVolume: TextView
    private lateinit var sTvOverlaySize: TextView
    private lateinit var sTvOverlayAlpha: TextView
    private lateinit var sBtnTestAudio: Button

    private var accentColor = Color.parseColor("#FF9800")
    private var bgColor = Color.parseColor("#121417")
    private var surfaceColor = Color.parseColor("#1E2229")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        settingsScroll = findViewById(R.id.settingsScroll)
        cardTheme = findViewById(R.id.cardTheme)
        cardAudio = findViewById(R.id.cardAudio)
        cardOverlay = findViewById(R.id.cardOverlay)
        tvSettingsTitle = findViewById(R.id.tvSettingsTitle)
        btnBack = findViewById(R.id.btnBackSettings)

        sCbDuckGame = findViewById(R.id.sCbDuckGame)
        sCbNoiseGate = findViewById(R.id.sCbNoiseGate)
        sCbRadioEffect = findViewById(R.id.sCbRadioEffect)
        sCbEffects = findViewById(R.id.sCbEffects)
        sCbStatic = findViewById(R.id.sCbStatic)

        sSbMicVolume = findViewById(R.id.sSbMicVolume)
        sSbStaticVolume = findViewById(R.id.sSbStaticVolume)
        sSbOverlaySize = findViewById(R.id.sSbOverlaySize)
        sSbOverlayAlpha = findViewById(R.id.sSbOverlayAlpha)

        sTvMicVolume = findViewById(R.id.sTvMicVolume)
        sTvStaticVolume = findViewById(R.id.sTvStaticVolume)
        sTvOverlaySize = findViewById(R.id.sTvOverlaySize)
        sTvOverlayAlpha = findViewById(R.id.sTvOverlayAlpha)
        sBtnTestAudio = findViewById(R.id.sBtnTestAudio)

        btnBack.setOnClickListener { finish() }

        loadValues()
        applyColors()
        setupThemePickers()
        setupControls()

        sBtnTestAudio.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "اسمح بإذن المايكروفون أولاً من الشاشة الرئيسية", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            sBtnTestAudio.isEnabled = false
            sBtnTestAudio.text = "🎙 تكلّم الآن لمدة ثانيتين..."
            val gain = (sSbMicVolume.progress + 20) / 100f
            VoiceEngine.runSelfTest(gain, sCbRadioEffect.isChecked) {
                runOnUiThread {
                    sBtnTestAudio.isEnabled = true
                    sBtnTestAudio.text = "🎧 تجربة المايك وتأثير اللاسلكي (2 ثانية)"
                }
            }
        }
    }

    private fun loadValues() {
        accentColor = prefs.getInt("accent_color", Color.parseColor("#FF9800"))
        bgColor = prefs.getInt("bg_color", Color.parseColor("#121417"))
        surfaceColor = prefs.getInt("surface_color", Color.parseColor("#1E2229"))

        sCbDuckGame.isChecked = prefs.getBoolean("duck_game", true)
        sCbNoiseGate.isChecked = prefs.getBoolean("noise_gate", true)
        sCbRadioEffect.isChecked = prefs.getBoolean("radio_effect", true)
        sCbEffects.isChecked = prefs.getBoolean("effects", true)
        sCbStatic.isChecked = prefs.getBoolean("static", true)

        sSbMicVolume.progress = prefs.getInt("mic_vol_prog", 80)
        sSbStaticVolume.progress = prefs.getInt("static_vol_prog", 35)
        sSbOverlaySize.progress = prefs.getInt("size_prog", 22)
        sSbOverlayAlpha.progress = prefs.getInt("alpha_prog", 65)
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
                setStroke(4, Color.WHITE)
            }
            v.setOnClickListener {
                accentColor = c
                prefs.edit().putInt("accent_color", c).apply()
                applyColors()
                pushLiveSettings()
            }
        }

        findViewById<Button>(R.id.sBgCarbon).setOnClickListener { setBg("#121417", "#1E2229") }
        findViewById<Button>(R.id.sBgMidnight).setOnClickListener { setBg("#0B1020", "#172033") }
        findViewById<Button>(R.id.sBgAmoled).setOnClickListener { setBg("#000000", "#141414") }
    }

    private fun setBg(bgHex: String, surfHex: String) {
        bgColor = Color.parseColor(bgHex)
        surfaceColor = Color.parseColor(surfHex)
        prefs.edit().putInt("bg_color", bgColor).putInt("surface_color", surfaceColor).apply()
        applyColors()
    }

    private fun applyColors() {
        window.statusBarColor = bgColor
        settingsScroll.setBackgroundColor(bgColor)
        cardTheme.setBackgroundColor(surfaceColor)
        cardAudio.setBackgroundColor(surfaceColor)
        cardOverlay.setBackgroundColor(surfaceColor)
        btnBack.backgroundTintList = ColorStateList.valueOf(surfaceColor)

        tvSettingsTitle.setTextColor(accentColor)
        val tint = ColorStateList.valueOf(accentColor)
        for (cb in listOf(sCbDuckGame, sCbNoiseGate, sCbRadioEffect, sCbEffects, sCbStatic)) {
            cb.buttonTintList = tint
        }
        for (sb in listOf(sSbMicVolume, sSbStaticVolume, sSbOverlaySize, sSbOverlayAlpha)) {
            sb.progressTintList = tint
            sb.thumbTintList = tint
        }
    }

    private fun setupControls() {
        fun refreshLabels() {
            sTvMicVolume.text = "مستوى صوت المايك: ${sSbMicVolume.progress + 20}%"
            sTvStaticVolume.text = "مستوى صوت التشويش: ${sSbStaticVolume.progress}%"
            sTvOverlaySize.text = "حجم الزر العائم: ${sSbOverlaySize.progress + 52}"
            sTvOverlayAlpha.text = "شفافية الزر العائم: ${sSbOverlayAlpha.progress + 25}%"
        }
        refreshLabels()

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                refreshLabels()
                if (fromUser) {
                    savePrefs()
                    pushLiveSettings()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                savePrefs()
            }
        }

        sSbMicVolume.setOnSeekBarChangeListener(seekListener)
        sSbStaticVolume.setOnSeekBarChangeListener(seekListener)
        sSbOverlaySize.setOnSeekBarChangeListener(seekListener)
        sSbOverlayAlpha.setOnSeekBarChangeListener(seekListener)

        for (cb in listOf(sCbDuckGame, sCbNoiseGate, sCbRadioEffect, sCbEffects, sCbStatic)) {
            cb.setOnCheckedChangeListener { _, _ ->
                savePrefs()
                pushLiveSettings()
            }
        }
    }

    private fun savePrefs() {
        prefs.edit()
            .putBoolean("duck_game", sCbDuckGame.isChecked)
            .putBoolean("noise_gate", sCbNoiseGate.isChecked)
            .putBoolean("radio_effect", sCbRadioEffect.isChecked)
            .putBoolean("effects", sCbEffects.isChecked)
            .putBoolean("static", sCbStatic.isChecked)
            .putInt("mic_vol_prog", sSbMicVolume.progress)
            .putInt("static_vol_prog", sSbStaticVolume.progress)
            .putInt("size_prog", sSbOverlaySize.progress)
            .putInt("alpha_prog", sSbOverlayAlpha.progress)
            .apply()
    }

    private fun pushLiveSettings() {
        if (!WalkieOverlayService.isRunning) return
        val updateIntent = Intent(this, WalkieOverlayService::class.java).apply {
            action = WalkieOverlayService.ACTION_UPDATE_SETTINGS
            putExtra(WalkieOverlayService.EXTRA_DUCK_GAME, sCbDuckGame.isChecked)
            putExtra(WalkieOverlayService.EXTRA_NOISE_GATE, sCbNoiseGate.isChecked)
            putExtra(WalkieOverlayService.EXTRA_RADIO_EFFECT, sCbRadioEffect.isChecked)
            putExtra(WalkieOverlayService.EXTRA_EFFECTS, sCbEffects.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC, sCbStatic.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC_VOL, sSbStaticVolume.progress / 100f)
            putExtra(WalkieOverlayService.EXTRA_MIC_GAIN, (sSbMicVolume.progress + 20) / 100f)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_SIZE_DP, sSbOverlaySize.progress + 52)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_ALPHA, (sSbOverlayAlpha.progress + 25) / 100f)
            putExtra(WalkieOverlayService.EXTRA_ACCENT_COLOR, accentColor)
        }
        startService(updateIntent)
    }
}
