package com.truckercb.radio

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.drawerlayout.widget.DrawerLayout
import kotlin.random.Random

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences(AppConfigStore.PREFS_NAME, MODE_PRIVATE) }

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var mainScroll: ScrollView
    private lateinit var drawerPanel: ScrollView
    private lateinit var drawerHeaderBox: LinearLayout
    private lateinit var cardConnect: LinearLayout
    private lateinit var cardQuickMode: LinearLayout
    private lateinit var cardAudioOverlay: LinearLayout
    private lateinit var layoutAudioOverlayBody: LinearLayout
    private lateinit var tvAudioPanelChevron: TextView
    private lateinit var tvAppTitle: TextView
    private lateinit var tvDrawerTitle: TextView
    private lateinit var tvSalawatBanner: TextView
    private lateinit var btnOpenMenu: Button
    private lateinit var btnMainTestAudio: Button
    private lateinit var btnCustomizeSounds: Button
    private lateinit var btnCustomizeAlerts: Button
    private lateinit var previewOverlayBtn: LinearLayout

    private lateinit var etNickname: EditText
    private lateinit var etRoomCode: EditText
    private lateinit var btnGenerateRoom: Button
    private lateinit var btnConnectToggle: Button
    private lateinit var btnStartRadio: Button
    private lateinit var tvConnectionStatus: TextView
    private lateinit var rbPtt: RadioButton
    private lateinit var rbToggle: RadioButton
    private lateinit var rbVox: RadioButton
    private lateinit var rgMode: RadioGroup
    private lateinit var cbLowData: CheckBox
    private lateinit var cbRadioEffect: CheckBox
    private lateinit var cbDuckGame: CheckBox
    private lateinit var cbEffects: CheckBox
    private lateinit var cbStatic: CheckBox
    private lateinit var cbNoiseGate: CheckBox

    private lateinit var sbMicVolume: SeekBar
    private lateinit var sbStaticVolume: SeekBar
    private lateinit var sbOverlaySize: SeekBar
    private lateinit var sbOverlayAlpha: SeekBar

    private lateinit var tvMicVolume: TextView
    private lateinit var tvStaticVolume: TextView
    private lateinit var tvOverlaySize: TextView
    private lateinit var tvOverlayAlpha: TextView

    private var currentAccentColor: Int = Color.parseColor("#FF9800")
    private var currentBgColor: Int = Color.parseColor("#0E1117")
    private var currentSurfaceColor: Int = Color.parseColor("#1A1F28")
    private var lastAutoUpdateCheckMs: Long = 0L
    private var pendingMinimizeAfterConnect: Boolean = false
    private var suppressControlCallbacks: Boolean = false

    private var pendingSoundSlot: AppConfigStore.SoundSlot? = null
    private var soundsDialogRef: AlertDialog? = null

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val slot = pendingSoundSlot ?: return@registerForActivityResult
        pendingSoundSlot = null
        if (uri == null) return@registerForActivityResult
        val imported = AppConfigStore.importCustomSound(this, slot, uri)
        if (imported != null) {
            Toast.makeText(this, "تم تعيين ${slot.title}: $imported", Toast.LENGTH_SHORT).show()
            notifyOverlayReloadConfig()
            soundsDialogRef?.dismiss()
            showCustomSoundsDialog()
        } else {
            Toast.makeText(this, "تعذر قراءة الملف الصوتي المختار", Toast.LENGTH_SHORT).show()
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val connected = intent?.getBooleanExtra(WalkieOverlayService.EXTRA_CONNECTED, false) ?: false
            val statusText = intent?.getStringExtra(WalkieOverlayService.EXTRA_STATUS_TEXT) ?: "غير متصل"
            updateConnectionUi(WalkieOverlayService.isRunning && connected, statusText)
            if (connected && pendingMinimizeAfterConnect) {
                pendingMinimizeAfterConnect = false
                moveTaskToBack(true)
            }
        }
    }

    @SuppressLint("RtlHardcoded")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        drawerLayout = findViewById(R.id.drawerLayout)
        mainScroll = findViewById(R.id.mainScroll)
        drawerPanel = findViewById(R.id.drawerPanel)
        drawerHeaderBox = findViewById(R.id.drawerHeaderBox)
        cardConnect = findViewById(R.id.cardConnect)
        cardQuickMode = findViewById(R.id.cardQuickMode)
        cardAudioOverlay = findViewById(R.id.cardAudioOverlay)
        layoutAudioOverlayBody = findViewById(R.id.layoutAudioOverlayBody)
        tvAudioPanelChevron = findViewById(R.id.tvAudioPanelChevron)
        tvAppTitle = findViewById(R.id.tvAppTitle)
        tvDrawerTitle = findViewById(R.id.tvDrawerTitle)
        tvSalawatBanner = findViewById(R.id.tvSalawatBanner)
        btnOpenMenu = findViewById(R.id.btnOpenMenu)
        btnMainTestAudio = findViewById(R.id.btnMainTestAudio)
        btnCustomizeSounds = findViewById(R.id.btnCustomizeSounds)
        btnCustomizeAlerts = findViewById(R.id.btnCustomizeAlerts)
        previewOverlayBtn = findViewById(R.id.previewOverlayBtn)

        etNickname = findViewById(R.id.etNickname)
        etRoomCode = findViewById(R.id.etRoomCode)
        btnGenerateRoom = findViewById(R.id.btnGenerateRoom)
        btnConnectToggle = findViewById(R.id.btnConnectToggle)
        btnStartRadio = findViewById(R.id.btnStartRadio)
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        rgMode = findViewById(R.id.rgMode)
        rbPtt = findViewById(R.id.rbPtt)
        rbToggle = findViewById(R.id.rbToggle)
        rbVox = findViewById(R.id.rbVox)
        cbLowData = findViewById(R.id.cbLowData)
        cbRadioEffect = findViewById(R.id.cbRadioEffect)
        cbDuckGame = findViewById(R.id.cbDuckGame)
        cbEffects = findViewById(R.id.cbEffects)
        cbStatic = findViewById(R.id.cbStatic)
        cbNoiseGate = findViewById(R.id.cbNoiseGate)

        sbMicVolume = findViewById(R.id.sbMicVolume)
        sbStaticVolume = findViewById(R.id.sbStaticVolume)
        sbOverlaySize = findViewById(R.id.sbOverlaySize)
        sbOverlayAlpha = findViewById(R.id.sbOverlayAlpha)

        tvMicVolume = findViewById(R.id.tvMicVolume)
        tvStaticVolume = findViewById(R.id.tvStaticVolume)
        tvOverlaySize = findViewById(R.id.tvOverlaySize)
        tvOverlayAlpha = findViewById(R.id.tvOverlayAlpha)

        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.3.0"
        } catch (_: Throwable) {
            "1.3.0"
        }
        findViewById<TextView>(R.id.tvVersionBadge).text = versionName
        findViewById<TextView>(R.id.tvDrawerVersion).text = "الإصدار $versionName"

        etNickname.setText(prefs.getString("nickname", "لاعب 1"))
        val savedRoom = prefs.getString("room", "4829") ?: "4829"
        etRoomCode.setText(savedRoom.filter { it.isDigit() }.take(4).padStart(4, '0'))

        val remoteSubtitle = prefs.getString("remote_subtitle", "").orEmpty()
        if (remoteSubtitle.isNotBlank()) {
            findViewById<TextView>(R.id.tvSubtitle).text = remoteSubtitle
        }
        val announcement = prefs.getString("remote_announcement", "").orEmpty()
        if (announcement.isNotBlank()) {
            findViewById<TextView>(R.id.tvAnnouncement).apply {
                text = announcement
                visibility = View.VISIBLE
            }
        }

        val expanded = prefs.getBoolean("audio_panel_expanded", true)
        layoutAudioOverlayBody.visibility = if (expanded) View.VISIBLE else View.GONE
        tvAudioPanelChevron.text = if (expanded) "▲ إخفاء" else "▼ إظهار"

        findViewById<View>(R.id.btnToggleAudioPanel).setOnClickListener {
            val isNowExpanded = layoutAudioOverlayBody.visibility != View.VISIBLE
            layoutAudioOverlayBody.visibility = if (isNowExpanded) View.VISIBLE else View.GONE
            tvAudioPanelChevron.text = if (isNowExpanded) "▲ إخفاء" else "▼ إظهار"
            prefs.edit().putBoolean("audio_panel_expanded", isNowExpanded).apply()
        }

        setupPresets()

        btnCustomizeSounds.setOnClickListener { showCustomSoundsDialog() }
        btnCustomizeAlerts.setOnClickListener { showCustomAlertsDialog() }

        btnMainTestAudio.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
                return@setOnClickListener
            }
            btnMainTestAudio.isEnabled = false
            btnMainTestAudio.text = "🎙 تكلّم الآن لمدة ثانيتين..."
            val gain = (sbMicVolume.progress + 20) / 100f
            VoiceEngine.runSelfTest(gain, cbRadioEffect.isChecked) {
                runOnUiThread {
                    btnMainTestAudio.isEnabled = true
                    btnMainTestAudio.text = "🎧 تجربة المايك وتأثير الصوت (2 ثانية)"
                }
            }
        }

        setupDrawerMenu(versionName)
        setupLiveControls()
        refreshRecentRooms()

        btnOpenMenu.setOnClickListener {
            drawerLayout.openDrawer(Gravity.RIGHT)
        }

        btnGenerateRoom.setOnClickListener {
            val code = Random.nextInt(1000, 10000).toString()
            etRoomCode.setText(code)
        }

        findViewById<Button>(R.id.btnShareRoom).setOnClickListener {
            val code = etRoomCode.text.toString().trim()
            if (code.length != 4 || !code.all { it.isDigit() }) {
                Toast.makeText(this, "أدخل كود من 4 أرقام أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(
                    Intent.EXTRA_TEXT,
                    "انضم معي في قناة الصوت رقم ($code) عبر تطبيق Mic Game!"
                )
            }
            startActivity(Intent.createChooser(shareIntent, "مشاركة كود القناة"))
        }

        btnConnectToggle.setOnClickListener {
            pendingMinimizeAfterConnect = false
            if (WalkieOverlayService.isRunning) {
                stopService(Intent(this, WalkieOverlayService::class.java))
                updateConnectionUi(false, "غير متصل")
            } else {
                startRadioIfPermitted(minimizeApp = false)
            }
        }

        btnStartRadio.setOnClickListener {
            if (WalkieOverlayService.isRunning && WalkieOverlayService.lastConnected) {
                pushLiveSettings()
                moveTaskToBack(true)
            } else {
                startRadioIfPermitted(minimizeApp = true)
            }
        }
    }

    private fun setupPresets() {
        findViewById<Button>(R.id.btnPresetShooter).setOnClickListener {
            applyPreset(micMode = 2, lowData = false, radio = false, staticNoise = false, msg = "تم تفعيل نمط ألعاب القتال (صوت HD نقي + VOX)")
        }
        findViewById<Button>(R.id.btnPresetSim).setOnClickListener {
            applyPreset(micMode = 0, lowData = true, radio = true, staticNoise = true, msg = "تم تفعيل نمط المحاكيات (لاسلكي CB + PTT)")
        }
        findViewById<Button>(R.id.btnPresetWeakNet).setOnClickListener {
            applyPreset(micMode = 0, lowData = true, radio = false, staticNoise = false, msg = "تم تفعيل نمط الإنترنت الضعيف (توفير فائق 8kHz)")
        }
    }

    private fun applyPreset(micMode: Int, lowData: Boolean, radio: Boolean, staticNoise: Boolean, msg: String) {
        suppressControlCallbacks = true
        rbPtt.isChecked = micMode == 0
        rbToggle.isChecked = micMode == 1
        rbVox.isChecked = micMode == 2
        cbLowData.isChecked = lowData
        cbRadioEffect.isChecked = radio
        cbStatic.isChecked = staticNoise
        cbNoiseGate.isChecked = true
        suppressControlCallbacks = false
        saveAllPrefs()
        pushLiveSettings()
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        suppressControlCallbacks = true
        val savedMode = prefs.getInt("mic_mode", if (prefs.getBoolean("toggle_mode", false)) 1 else 0)
        rbPtt.isChecked = savedMode == 0
        rbToggle.isChecked = savedMode == 1
        rbVox.isChecked = savedMode == 2
        cbLowData.isChecked = prefs.getBoolean("low_data", true)
        cbRadioEffect.isChecked = prefs.getBoolean("radio_effect", false)
        cbDuckGame.isChecked = prefs.getBoolean("duck_game", true)
        cbEffects.isChecked = prefs.getBoolean("effects", true)
        cbStatic.isChecked = prefs.getBoolean("static", false)
        cbNoiseGate.isChecked = prefs.getBoolean("noise_gate", true)

        sbMicVolume.progress = prefs.getInt("mic_vol_prog", 80)
        sbStaticVolume.progress = prefs.getInt("static_vol_prog", 35)
        sbOverlaySize.progress = prefs.getInt("size_prog", 22)
        sbOverlayAlpha.progress = prefs.getInt("alpha_prog", 65)
        refreshSliderLabels()
        suppressControlCallbacks = false

        currentAccentColor = prefs.getInt("accent_color", Color.parseColor("#FF9800"))
        currentBgColor = prefs.getInt("bg_color", Color.parseColor("#0E1117"))
        currentSurfaceColor = prefs.getInt("surface_color", Color.parseColor("#1A1F28"))
        applyThemeColors()
        updateOverlayPreview()

        val now = System.currentTimeMillis()
        if (now - lastAutoUpdateCheckMs > 120_000L) {
            lastAutoUpdateCheckMs = now
            AppUpdater(this).checkForUpdates(manualCheck = false)
        }
    }

    private fun showCustomSoundsDialog() {
        val d = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (12 * d).toInt(), (18 * d).toInt(), (8 * d).toInt())
        }
        val previewEngine = RadioSoundEngine(this)

        for (slot in AppConfigStore.SoundSlot.values()) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 12f * d
                    setColor(Color.parseColor("#1E2430"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * d).toInt() }
            }

            val titleTv = TextView(this).apply {
                text = slot.title
                setTextColor(Color.WHITE)
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val currentLabel = TextView(this).apply {
                text = "الحالي: ${AppConfigStore.getCustomSoundLabel(this@MainActivity, slot)}"
                setTextColor(Color.parseColor("#90A4AE"))
                textSize = 12f
                setPadding(0, (2 * d).toInt(), 0, (6 * d).toInt())
            }

            val btns = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val pickBtn = Button(this).apply {
                text = "📂 اختيار صوت"
                textSize = 11f
                setOnClickListener {
                    pendingSoundSlot = slot
                    pickAudioLauncher.launch(arrayOf("audio/*"))
                }
            }
            val testBtn = Button(this).apply {
                text = "▶ تجربة"
                textSize = 11f
                setOnClickListener {
                    when (slot) {
                        AppConfigStore.SoundSlot.OPEN -> previewEngine.playMicOpen()
                        AppConfigStore.SoundSlot.CLOSE -> previewEngine.playMicClose()
                        AppConfigStore.SoundSlot.ALERT -> previewEngine.playConvoyPing("radar")
                        AppConfigStore.SoundSlot.STATIC -> {
                            previewEngine.setStaticActive(true)
                            mainScroll.postDelayed({ previewEngine.setStaticActive(false) }, 1600L)
                        }
                    }
                }
            }
            val resetBtn = Button(this).apply {
                text = "↺ افتراضي"
                textSize = 11f
                setOnClickListener {
                    AppConfigStore.clearCustomSound(this@MainActivity, slot)
                    notifyOverlayReloadConfig()
                    soundsDialogRef?.dismiss()
                    showCustomSoundsDialog()
                }
            }
            btns.addView(pickBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f))
            btns.addView(testBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f))
            btns.addView(resetBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            card.addView(titleTv)
            card.addView(currentLabel)
            card.addView(btns)
            container.addView(card)
        }

        val scroll = ScrollView(this).apply { addView(container) }
        soundsDialogRef = AlertDialog.Builder(this)
            .setTitle("🎵 تخصيص أصوات التطبيق محلياً")
            .setView(scroll)
            .setPositiveButton("إغلاق") { _, _ -> previewEngine.release() }
            .setOnDismissListener { previewEngine.release() }
            .show()
    }

    private fun showCustomAlertsDialog() {
        val alerts = AppConfigStore.loadAlerts(this)
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
        }

        val countTv = TextView(this).apply {
            text = "عدد التحذيرات الحالية: ${alerts.size} / ${AppConfigStore.MAX_ALERTS}"
            setTextColor(currentAccentColor)
            textSize = 13f
            setPadding(0, 0, 0, (8 * d).toInt())
        }
        root.addView(countTv)

        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            addView(listBox)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (310 * d).toInt()
            )
        }
        root.addView(scroll)

        lateinit var dialog: AlertDialog

        fun rebuildList() {
            listBox.removeAllViews()
            countTv.text = "عدد التحذيرات الحالية: ${alerts.size} / ${AppConfigStore.MAX_ALERTS}"
            for ((idx, item) in alerts.withIndex()) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 12f * d
                        setColor(Color.parseColor("#1E2430"))
                        setStroke((1 * d).toInt(), Color.parseColor(item.colorHex))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (6 * d).toInt() }
                }
                val labelTv = TextView(this).apply {
                    text = "${item.emoji}  ${item.label}"
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val editBtn = Button(this).apply {
                    text = "✏"
                    textSize = 12f
                    setOnClickListener {
                        showEditAlertItemDialog(item) { updated ->
                            alerts[idx] = updated
                            AppConfigStore.saveAlerts(this@MainActivity, alerts)
                            notifyOverlayReloadConfig()
                            rebuildList()
                        }
                    }
                }
                val delBtn = Button(this).apply {
                    text = "🗑"
                    textSize = 12f
                    isEnabled = alerts.size > 1
                    setOnClickListener {
                        if (alerts.size > 1) {
                            alerts.removeAt(idx)
                            AppConfigStore.saveAlerts(this@MainActivity, alerts)
                            notifyOverlayReloadConfig()
                            rebuildList()
                        }
                    }
                }
                row.addView(labelTv)
                row.addView(editBtn, LinearLayout.LayoutParams((44 * d).toInt(), (38 * d).toInt()))
                row.addView(delBtn, LinearLayout.LayoutParams((44 * d).toInt(), (38 * d).toInt()))
                listBox.addView(row)
            }
        }

        rebuildList()

        dialog = AlertDialog.Builder(this)
            .setTitle("⚡ تخصيص التحذيرات السريعة")
            .setView(root)
            .setPositiveButton("➕ إضافة تحذير") { _, _ ->
                if (alerts.size >= AppConfigStore.MAX_ALERTS) {
                    Toast.makeText(this, "الحد الأقصى 10 تحذيرات فقط", Toast.LENGTH_SHORT).show()
                } else {
                    val blank = AppConfigStore.AlertItem(
                        code = "custom_${System.currentTimeMillis() % 10000}",
                        label = "تحذير جديد",
                        emoji = "🔔",
                        colorHex = AppConfigStore.ALERT_COLORS[alerts.size % AppConfigStore.ALERT_COLORS.size]
                    )
                    showEditAlertItemDialog(blank) { created ->
                        alerts.add(created)
                        AppConfigStore.saveAlerts(this, alerts)
                        notifyOverlayReloadConfig()
                        showCustomAlertsDialog()
                    }
                }
            }
            .setNeutralButton("↺ الافتراضي") { _, _ ->
                AppConfigStore.resetAlerts(this)
                notifyOverlayReloadConfig()
                Toast.makeText(this, "تمت استعادة التحذيرات الافتراضية", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("تم", null)
            .show()
    }

    private fun showEditAlertItemDialog(
        initial: AppConfigStore.AlertItem,
        onSave: (AppConfigStore.AlertItem) -> Unit
    ) {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (12 * d).toInt(), (18 * d).toInt(), (8 * d).toInt())
        }
        val etEmoji = EditText(this).apply {
            hint = "الإيموجي (مثال: ⚔️)"
            setText(initial.emoji)
            textSize = 18f
        }
        val etLabel = EditText(this).apply {
            hint = "نص التحذير (مثال: عدو قريب!)"
            setText(initial.label)
            textSize = 14f
        }
        var chosenColor = initial.colorHex
        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (10 * d).toInt(), 0, (4 * d).toInt())
        }
        val swatchViews = mutableListOf<View>()
        for (hex in AppConfigStore.ALERT_COLORS) {
            val v = View(this).apply {
                val sz = (30 * d).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginStart = (5 * d).toInt()
                    marginEnd = (5 * d).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(hex))
                    setStroke((2 * d).toInt(), if (hex == chosenColor) Color.WHITE else Color.TRANSPARENT)
                }
                setOnClickListener {
                    chosenColor = hex
                    for ((i, sv) in swatchViews.withIndex()) {
                        val h = AppConfigStore.ALERT_COLORS[i]
                        (sv.background as? GradientDrawable)?.setStroke(
                            (2 * d).toInt(),
                            if (h == chosenColor) Color.WHITE else Color.TRANSPARENT
                        )
                    }
                }
            }
            swatchViews.add(v)
            colorRow.addView(v)
        }

        box.addView(etEmoji)
        box.addView(etLabel)
        box.addView(colorRow)

        AlertDialog.Builder(this)
            .setTitle("تعديل التحذير")
            .setView(box)
            .setPositiveButton("حفظ") { _, _ ->
                val em = etEmoji.text.toString().trim().ifEmpty { "⚠️" }
                val lb = etLabel.text.toString().trim().ifEmpty { "تنبيه!" }
                onSave(initial.copy(emoji = em, label = lb, colorHex = chosenColor))
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun notifyOverlayReloadConfig() {
        if (!WalkieOverlayService.isRunning) return
        startService(Intent(this, WalkieOverlayService::class.java).apply {
            action = WalkieOverlayService.ACTION_RELOAD_CUSTOM_SOUNDS
        })
    }

    @SuppressLint("RtlHardcoded")
    private fun setupDrawerMenu(versionName: String) {
        findViewById<View>(R.id.menuSettings).setOnClickListener {
            drawerLayout.closeDrawer(Gravity.RIGHT)
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        findViewById<View>(R.id.menuCheckUpdates).setOnClickListener {
            drawerLayout.closeDrawer(Gravity.RIGHT)
            AppUpdater(this).checkForUpdates(manualCheck = true)
        }

        findViewById<View>(R.id.menuOverlayHelp).setOnClickListener {
            drawerLayout.closeDrawer(Gravity.RIGHT)
            showOverlayRestrictedDialog(minimizeApp = false)
        }

        findViewById<View>(R.id.menuAbout).setOnClickListener {
            drawerLayout.closeDrawer(Gravity.RIGHT)
            AlertDialog.Builder(this)
                .setTitle("Mic Game • $versionName")
                .setMessage(
                    "تطبيق تواصل صوتي فوري فوق جميع الألعاب والتطبيقات، مع دعم الإيموجي والتحذيرات الذكية وتخصيص الأصوات.\n\n" +
                        "جميع الحقوق محفوظة © عبدالوهاب محمد"
                )
                .setPositiveButton("حسناً", null)
                .show()
        }
    }

    private fun styleRoundedCard(view: View, fillColor: Int, radiusDp: Float = 18f, strokeColor: Int = Color.parseColor("#2A3240")) {
        val d = resources.displayMetrics.density
        view.background = GradientDrawable().apply {
            cornerRadius = radiusDp * d
            setColor(fillColor)
            setStroke((1f * d).toInt(), strokeColor)
        }
    }

    private fun applyThemeColors() {
        window.statusBarColor = currentBgColor
        drawerLayout.setBackgroundColor(currentBgColor)
        mainScroll.setBackgroundColor(currentBgColor)
        drawerPanel.setBackgroundColor(currentBgColor)

        styleRoundedCard(cardConnect, currentSurfaceColor)
        styleRoundedCard(cardQuickMode, currentSurfaceColor)
        styleRoundedCard(cardAudioOverlay, currentSurfaceColor)
        styleRoundedCard(tvSalawatBanner, currentSurfaceColor, 16f, Color.parseColor("#1B5E20"))
        styleRoundedCard(drawerHeaderBox, currentSurfaceColor)
        styleRoundedCard(findViewById(R.id.menuSettings), currentSurfaceColor, 14f)
        styleRoundedCard(findViewById(R.id.menuCheckUpdates), currentSurfaceColor, 14f)
        styleRoundedCard(findViewById(R.id.menuOverlayHelp), currentSurfaceColor, 14f)
        styleRoundedCard(findViewById(R.id.menuAbout), currentSurfaceColor, 14f)
        styleRoundedCard(etNickname, currentBgColor, 14f)
        styleRoundedCard(etRoomCode, currentBgColor, 14f)

        btnOpenMenu.backgroundTintList = ColorStateList.valueOf(currentSurfaceColor)
        tvAppTitle.setTextColor(currentAccentColor)
        tvDrawerTitle.setTextColor(currentAccentColor)
        tvAudioPanelChevron.setTextColor(currentAccentColor)
        btnOpenMenu.setTextColor(currentAccentColor)
        btnGenerateRoom.setTextColor(currentAccentColor)
        btnStartRadio.backgroundTintList = ColorStateList.valueOf(currentAccentColor)

        val tint = ColorStateList.valueOf(currentAccentColor)
        rbPtt.buttonTintList = tint
        rbToggle.buttonTintList = tint
        rbVox.buttonTintList = tint
        cbLowData.buttonTintList = tint
        cbRadioEffect.buttonTintList = tint
        cbDuckGame.buttonTintList = tint
        cbEffects.buttonTintList = tint
        cbStatic.buttonTintList = tint
        cbNoiseGate.buttonTintList = tint
        sbMicVolume.progressTintList = tint
        sbMicVolume.thumbTintList = tint
        sbStaticVolume.progressTintList = tint
        sbStaticVolume.thumbTintList = tint
        sbOverlaySize.progressTintList = tint
        sbOverlaySize.thumbTintList = tint
        sbOverlayAlpha.progressTintList = tint
        sbOverlayAlpha.thumbTintList = tint

        updateOverlayPreview()
    }

    private fun updateOverlayPreview() {
        if (!::previewOverlayBtn.isInitialized) return
        val d = resources.displayMetrics.density
        val sizeDp = (sbOverlaySize.progress + 52).coerceIn(48, 86)
        val px = (sizeDp * d).toInt()
        previewOverlayBtn.layoutParams = previewOverlayBtn.layoutParams.apply {
            width = px
            height = px
        }
        previewOverlayBtn.alpha = (sbOverlayAlpha.progress + 25) / 100f
        previewOverlayBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#CC1E2229"))
            setStroke((3f * d).toInt(), currentAccentColor)
        }
    }

    private fun refreshRecentRooms() {
        val raw = prefs.getString("recent_rooms", "") ?: ""
        val list = raw.split(",").filter { it.length == 4 && it.all(Char::isDigit) }.take(3)
        val row = findViewById<LinearLayout>(R.id.recentRoomsRow)
        if (list.isEmpty()) {
            row.visibility = View.GONE
            return
        }
        row.visibility = View.VISIBLE
        val btns = listOf<Button>(
            findViewById(R.id.btnRecent1),
            findViewById(R.id.btnRecent2),
            findViewById(R.id.btnRecent3)
        )
        for (i in btns.indices) {
            if (i < list.size) {
                val code = list[i]
                btns[i].visibility = View.VISIBLE
                btns[i].text = code
                btns[i].setOnClickListener {
                    if (!WalkieOverlayService.isRunning) {
                        etRoomCode.setText(code)
                    } else {
                        Toast.makeText(this, "افصل الاتصال الحالي لتغيير الكود", Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                btns[i].visibility = View.GONE
            }
        }
    }

    private fun saveRecentRoom(code: String) {
        val raw = prefs.getString("recent_rooms", "") ?: ""
        val updated = (listOf(code) + raw.split(",").filter { it != code && it.length == 4 })
            .take(3)
            .joinToString(",")
        prefs.edit().putString("recent_rooms", updated).apply()
        refreshRecentRooms()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(WalkieOverlayService.ACTION_STATE_CHANGED)
        ContextCompat.registerReceiver(this, stateReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        updateConnectionUi(
            WalkieOverlayService.isRunning && WalkieOverlayService.lastConnected,
            if (WalkieOverlayService.isRunning) WalkieOverlayService.lastStatusText else "غير متصل"
        )
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(stateReceiver)
    }

    private fun updateConnectionUi(connected: Boolean, statusText: String) {
        tvConnectionStatus.text = "● $statusText"
        if (WalkieOverlayService.isRunning) {
            btnConnectToggle.text = "✖ فصل الاتصال"
            btnConnectToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FF5252"))
            btnStartRadio.text = if (connected) "🎙 الانتقال للعبة (إظهار المايك)" else "جاري الاتصال بالقناة..."
            tvConnectionStatus.setTextColor(
                Color.parseColor(if (connected) "#00E676" else "#FFCC80")
            )
            etRoomCode.isEnabled = false
        } else {
            btnConnectToggle.text = "🔗 اتصال بالقناة"
            btnConnectToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00C853"))
            btnStartRadio.text = "🚀 اتصال وإظهار المايك العائم"
            tvConnectionStatus.setTextColor(Color.parseColor("#9E9E9E"))
            etRoomCode.isEnabled = true
        }
    }

    private fun refreshSliderLabels() {
        tvMicVolume.text = "صوت المايك: ${sbMicVolume.progress + 20}%"
        tvStaticVolume.text = "صوت التشويش: ${sbStaticVolume.progress}%"
        tvOverlaySize.text = "حجم الزر: ${sbOverlaySize.progress + 52}"
        tvOverlayAlpha.text = "الشفافية: ${sbOverlayAlpha.progress + 25}%"
    }

    private fun setupLiveControls() {
        refreshSliderLabels()

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                refreshSliderLabels()
                updateOverlayPreview()
                if (fromUser && !suppressControlCallbacks) {
                    pushLiveSettings()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!suppressControlCallbacks) saveAllPrefs()
            }
        }

        sbMicVolume.setOnSeekBarChangeListener(seekListener)
        sbStaticVolume.setOnSeekBarChangeListener(seekListener)
        sbOverlaySize.setOnSeekBarChangeListener(seekListener)
        sbOverlayAlpha.setOnSeekBarChangeListener(seekListener)

        rgMode.setOnCheckedChangeListener { _, _ ->
            if (suppressControlCallbacks) return@setOnCheckedChangeListener
            saveAllPrefs()
            pushLiveSettings()
        }
        for (cb in listOf(cbLowData, cbRadioEffect, cbDuckGame, cbEffects, cbStatic, cbNoiseGate)) {
            cb.setOnCheckedChangeListener { _, _ ->
                if (suppressControlCallbacks) return@setOnCheckedChangeListener
                saveAllPrefs()
                pushLiveSettings()
            }
        }
    }

    private fun selectedMicMode(): Int = when {
        rbVox.isChecked -> 2
        rbToggle.isChecked -> 1
        else -> 0
    }

    private fun saveAllPrefs() {
        prefs.edit()
            .putString("nickname", etNickname.text.toString().trim().ifEmpty { "لاعب" })
            .putString("room", etRoomCode.text.toString().trim())
            .putInt("mic_mode", selectedMicMode())
            .putBoolean("toggle_mode", rbToggle.isChecked)
            .putBoolean("low_data", cbLowData.isChecked)
            .putBoolean("radio_effect", cbRadioEffect.isChecked)
            .putBoolean("duck_game", cbDuckGame.isChecked)
            .putBoolean("effects", cbEffects.isChecked)
            .putBoolean("static", cbStatic.isChecked)
            .putBoolean("noise_gate", cbNoiseGate.isChecked)
            .putInt("mic_vol_prog", sbMicVolume.progress)
            .putInt("static_vol_prog", sbStaticVolume.progress)
            .putInt("size_prog", sbOverlaySize.progress)
            .putInt("alpha_prog", sbOverlayAlpha.progress)
            .apply()
    }

    private fun pushLiveSettings() {
        if (!WalkieOverlayService.isRunning) return
        val updateIntent = Intent(this, WalkieOverlayService::class.java).apply {
            action = WalkieOverlayService.ACTION_UPDATE_SETTINGS
            putExtra(WalkieOverlayService.EXTRA_NICKNAME, etNickname.text.toString().trim().ifEmpty { "لاعب" })
            putExtra(WalkieOverlayService.EXTRA_MIC_MODE, selectedMicMode())
            putExtra(WalkieOverlayService.EXTRA_LOW_DATA, cbLowData.isChecked)
            putExtra(WalkieOverlayService.EXTRA_RADIO_EFFECT, cbRadioEffect.isChecked)
            putExtra(WalkieOverlayService.EXTRA_DUCK_GAME, cbDuckGame.isChecked)
            putExtra(WalkieOverlayService.EXTRA_NOISE_GATE, cbNoiseGate.isChecked)
            putExtra(WalkieOverlayService.EXTRA_EFFECTS, cbEffects.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC, cbStatic.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC_VOL, sbStaticVolume.progress / 100f)
            putExtra(WalkieOverlayService.EXTRA_MIC_GAIN, (sbMicVolume.progress + 20) / 100f)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_SIZE_DP, sbOverlaySize.progress + 52)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_ALPHA, (sbOverlayAlpha.progress + 25) / 100f)
            putExtra(WalkieOverlayService.EXTRA_ACCENT_COLOR, currentAccentColor)
        }
        startService(updateIntent)
    }

    private fun startRadioIfPermitted(minimizeApp: Boolean, allowNoOverlayFallback: Boolean = false) {
        val neededPerms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            neededPerms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = neededPerms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
            return
        }

        if (!Settings.canDrawOverlays(this) && !allowNoOverlayFallback) {
            showOverlayRestrictedDialog(minimizeApp)
            return
        }

        val nickname = etNickname.text.toString().trim().ifEmpty { "لاعب" }
        val roomCode = etRoomCode.text.toString().trim()

        if (roomCode.length != 4 || !roomCode.all { it.isDigit() }) {
            Toast.makeText(this, "كود القناة يجب أن يكون 4 أرقام بالضبط", Toast.LENGTH_SHORT).show()
            return
        }

        saveAllPrefs()
        saveRecentRoom(roomCode)

        val serviceIntent = Intent(this, WalkieOverlayService::class.java).apply {
            putExtra(WalkieOverlayService.EXTRA_ROOM_CODE, roomCode)
            putExtra(WalkieOverlayService.EXTRA_NICKNAME, nickname)
            putExtra(WalkieOverlayService.EXTRA_MIC_MODE, selectedMicMode())
            putExtra(WalkieOverlayService.EXTRA_LOW_DATA, cbLowData.isChecked)
            putExtra(WalkieOverlayService.EXTRA_RADIO_EFFECT, cbRadioEffect.isChecked)
            putExtra(WalkieOverlayService.EXTRA_DUCK_GAME, cbDuckGame.isChecked)
            putExtra(WalkieOverlayService.EXTRA_NOISE_GATE, cbNoiseGate.isChecked)
            putExtra(WalkieOverlayService.EXTRA_EFFECTS, cbEffects.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC, cbStatic.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC_VOL, sbStaticVolume.progress / 100f)
            putExtra(WalkieOverlayService.EXTRA_MIC_GAIN, (sbMicVolume.progress + 20) / 100f)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_SIZE_DP, sbOverlaySize.progress + 52)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_ALPHA, (sbOverlayAlpha.progress + 25) / 100f)
            putExtra(WalkieOverlayService.EXTRA_ACCENT_COLOR, currentAccentColor)
        }

        val alreadyConnected = WalkieOverlayService.isRunning && WalkieOverlayService.lastConnected
        pendingMinimizeAfterConnect = minimizeApp && !alreadyConnected
        ContextCompat.startForegroundService(this, serviceIntent)
        if (!WalkieOverlayService.isRunning) {
            updateConnectionUi(false, "جاري الاتصال...")
        }
        if (minimizeApp && alreadyConnected) {
            moveTaskToBack(true)
        }
    }

    private fun showOverlayRestrictedDialog(minimizeApp: Boolean) {
        AlertDialog.Builder(this)
            .setTitle("تفعيل الزر العائم فوق الألعاب")
            .setMessage(
                "بعض هواتف أندرويد الحديثة تقفل إذن «الظهور فوق التطبيقات» مؤقتاً للتطبيقات المثبتة خارج المتجر.\n\n" +
                    "لفتحه في 10 ثوانٍ:\n" +
                    "1) اضغط «معلومات التطبيق» بالأسفل.\n" +
                    "2) اضغط الثلاث نقاط (⋮) بالأعلى ثم اختر «السماح بالإعدادات المقيدة» (Allow restricted settings).\n" +
                    "3) ارجع وفعّل إذن «الظهور فوق التطبيقات».\n\n" +
                    "أو يمكنك التشغيل الآن في وضع الخلفية والتحكم بالمايك من شريط الإشعارات."
            )
            .setPositiveButton("معلومات التطبيق (⋮)") { _, _ ->
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            .setNeutralButton("إذن الظهور فوق التطبيقات") { _, _ ->
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            .setNegativeButton("تشغيل بدون زر عائم") { _, _ ->
                startRadioIfPermitted(minimizeApp = minimizeApp, allowNoOverlayFallback = true)
            }
            .show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            startRadioIfPermitted(minimizeApp = false)
        }
    }
}
