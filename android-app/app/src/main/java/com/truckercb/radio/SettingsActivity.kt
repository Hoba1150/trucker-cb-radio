package com.truckercb.radio

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences(AppConfigStore.PREFS_NAME, MODE_PRIVATE) }

    private lateinit var settingsRoot: FrameLayout
    private lateinit var settingsScroll: ScrollView
    private lateinit var settingsSubScroll: ScrollView
    private lateinit var settingsSubContainer: LinearLayout
    private lateinit var cardTheme: LinearLayout
    private lateinit var cardCustomSounds: LinearLayout
    private lateinit var cardCustomAlerts: LinearLayout
    private lateinit var cardBatteryGuard: LinearLayout
    private lateinit var btnBatteryGuard: Button
    private lateinit var tvBatteryStatus: TextView
    private lateinit var tvSettingsTitle: TextView
    private lateinit var btnBack: Button

    private var accentColor = Color.parseColor("#FF9800")
    private var bgColor = Color.parseColor("#0E1117")
    private var surfaceColor = Color.parseColor("#1A1F28")

    private var pendingSoundSlot: AppConfigStore.SoundSlot? = null
    private var previewEngine: RadioSoundEngine? = null
    private var subPageBackAction: (() -> Unit)? = null

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val slot = pendingSoundSlot ?: return@registerForActivityResult
        pendingSoundSlot = null
        if (uri == null) return@registerForActivityResult
        when (val res = AppConfigStore.importCustomSound(this, slot, uri)) {
            is AppConfigStore.ImportResult.Success -> {
                Toast.makeText(this, "✅ تم حفظ ${slot.title}: ${res.displayName}", Toast.LENGTH_SHORT).show()
                notifyOverlayReloadConfig()
                showCustomSoundsPage()
            }
            is AppConfigStore.ImportResult.Error -> {
                showInlineNoticePage(
                    title = "⚠️ ملف غير مطابق للشروط",
                    message = res.message,
                    onClose = { showCustomSoundsPage() }
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        settingsRoot = findViewById(R.id.settingsRoot)
        settingsScroll = findViewById(R.id.settingsScroll)
        settingsSubScroll = findViewById(R.id.settingsSubScroll)
        settingsSubContainer = findViewById(R.id.settingsSubContainer)
        cardTheme = findViewById(R.id.cardTheme)
        cardCustomSounds = findViewById(R.id.cardCustomSounds)
        cardCustomAlerts = findViewById(R.id.cardCustomAlerts)
        cardBatteryGuard = findViewById(R.id.cardBatteryGuard)
        btnBatteryGuard = findViewById(R.id.btnBatteryGuard)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        tvSettingsTitle = findViewById(R.id.tvSettingsTitle)
        btnBack = findViewById(R.id.btnBackSettings)

        btnBack.setOnClickListener { finish() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val action = subPageBackAction
                if (action != null && settingsSubScroll.visibility == View.VISIBLE) {
                    action()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        accentColor = prefs.getInt("accent_color", Color.parseColor("#FF9800"))
        bgColor = prefs.getInt("bg_color", Color.parseColor("#0E1117"))
        surfaceColor = prefs.getInt("surface_color", Color.parseColor("#1A1F28"))

        applyColors()
        setupThemePickers()

        findViewById<Button>(R.id.btnOpenCustomSounds).setOnClickListener {
            showCustomSoundsPage()
        }
        findViewById<Button>(R.id.btnOpenCustomAlerts).setOnClickListener {
            showCustomAlertsPage()
        }
        btnBatteryGuard.setOnClickListener {
            openBatteryOptimizationPrompt()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshBatteryGuardState()
    }

    private fun refreshBatteryGuardState() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
            if (ignoring) {
                btnBatteryGuard.text = "✅ التطبيق محمي بالفعل من توفير البطارية"
                btnBatteryGuard.setTextColor(Color.parseColor("#00E676"))
                tvBatteryStatus.text = "النظام لن يغلق المايك العائم أثناء اللعب، ويتم تعليق الصوت تلقائياً عند ورود المكالمات."
            } else {
                btnBatteryGuard.text = "🔋 تفعيل استثناء توفير البطارية"
                btnBatteryGuard.setTextColor(Color.parseColor("#FFCC80"))
                tvBatteryStatus.text = "موصى به لهواتف شاومي وأوبو وسامسونج لمنع إيقاف الصوت في الخلفية، مع تعليق تلقائي للمكالمات."
            }
        } else {
            btnBatteryGuard.visibility = View.GONE
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationPrompt() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "الحماية مفعّلة بالفعل ✅", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Throwable) {
                Toast.makeText(this, "افتح إعدادات البطارية من إعدادات الهاتف واستثنِ Mic Game", Toast.LENGTH_LONG).show()
            }
        }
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
        for (card in listOf(cardTheme, cardCustomSounds, cardCustomAlerts, cardBatteryGuard)) {
            card.background = GradientDrawable().apply {
                cornerRadius = 18f * d
                setColor(surfaceColor)
                setStroke((1f * d).toInt(), Color.parseColor("#2A3240"))
            }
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

    private fun notifyOverlayReloadConfig() {
        if (!WalkieOverlayService.isRunning) return
        startService(Intent(this, WalkieOverlayService::class.java).apply {
            action = WalkieOverlayService.ACTION_RELOAD_CUSTOM_SOUNDS
        })
    }

    override fun onDestroy() {
        previewEngine?.release()
        previewEngine = null
        super.onDestroy()
    }

    private fun closeSubPage() {
        previewEngine?.release()
        previewEngine = null
        subPageBackAction = null
        settingsSubScroll.visibility = View.GONE
        settingsScroll.visibility = View.VISIBLE
    }

    private fun openSubPage(
        title: String,
        onBack: () -> Unit = { closeSubPage() },
        build: (LinearLayout) -> Unit
    ) {
        val d = resources.displayMetrics.density
        subPageBackAction = onBack
        settingsRoot.setBackgroundColor(bgColor)
        settingsSubScroll.setBackgroundColor(bgColor)
        settingsSubContainer.removeAllViews()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (14 * d).toInt() }
        }
        val backBtn = Button(this).apply {
            text = "←"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 0)
            background = GradientDrawable().apply {
                cornerRadius = 14f * d
                setColor(surfaceColor)
                setStroke((1 * d).toInt(), Color.parseColor("#2A3241"))
            }
            layoutParams = LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt())
            setOnClickListener { onBack() }
        }
        val titleTv = TextView(this).apply {
            text = title
            setTextColor(accentColor)
            textSize = 19f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding((12 * d).toInt(), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(backBtn)
        header.addView(titleTv)
        settingsSubContainer.addView(header)

        build(settingsSubContainer)

        settingsScroll.visibility = View.GONE
        settingsSubScroll.visibility = View.VISIBLE
        settingsSubScroll.scrollTo(0, 0)
    }

    private fun makePillButton(
        label: String,
        fillHex: String,
        textColorHex: String = "#FFFFFF",
        strokeColor: Int? = null,
        onClick: () -> Unit
    ): Button {
        val d = resources.displayMetrics.density
        return Button(this).apply {
            text = label
            textSize = 12.5f
            isAllCaps = false
            setTextColor(Color.parseColor(textColorHex))
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = 14f * d
                setColor(Color.parseColor(fillHex))
                if (strokeColor != null) setStroke((1 * d).toInt(), strokeColor)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showInlineNoticePage(
        title: String,
        message: String,
        onClose: () -> Unit
    ) {
        val d = resources.displayMetrics.density
        openSubPage(title, onBack = onClose) { container ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 16f * d
                    setColor(surfaceColor)
                    setStroke((1 * d).toInt(), Color.parseColor("#FF7043"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (14 * d).toInt() }
            }
            val msgTv = TextView(this).apply {
                text = message
                setTextColor(Color.parseColor("#ECEFF1"))
                textSize = 14f
                setLineSpacing(4f * d, 1.15f)
            }
            card.addView(msgTv)
            container.addView(card)

            val okBtn = makePillButton("حسناً — رجوع", "#263238", "#00E5FF", Color.parseColor("#00E5FF")) {
                onClose()
            }
            container.addView(
                okBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48 * d).toInt())
            )
        }
    }

    private fun showCustomSoundsPage() {
        val d = resources.displayMetrics.density
        if (previewEngine == null) {
            previewEngine = RadioSoundEngine(this)
        }
        val engine = previewEngine!!

        openSubPage("🎵 تخصيص أصوات التطبيق", onBack = { closeSubPage() }) { container ->
            val rulesTv = TextView(this).apply {
                text = "📋 شروط التحميل من الهاتف:\n• الصيغ: MP3, WAV, OGG, M4A, AAC\n• الحجم: 2MB كحد أقصى\n• المدة: حتى 5 ثوانٍ للنغمات (و15 ثانية للتشويش)"
                setTextColor(Color.parseColor("#80CBC4"))
                textSize = 12f
                setLineSpacing(3f * d, 1.1f)
                setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 14f * d
                    setColor(Color.parseColor("#14222B"))
                    setStroke((1 * d).toInt(), Color.parseColor("#1E3A47"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (12 * d).toInt() }
            }
            container.addView(rulesTv)

            for (slot in AppConfigStore.SoundSlot.values()) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 16f * d
                        setColor(surfaceColor)
                        setStroke((1 * d).toInt(), Color.parseColor("#262D3B"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (10 * d).toInt() }
                }

                val titleTv = TextView(this).apply {
                    text = slot.title
                    setTextColor(Color.WHITE)
                    textSize = 14.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }
                val currentLabel = TextView(this).apply {
                    text = AppConfigStore.getCustomSoundLabel(this@SettingsActivity, slot)
                    setTextColor(Color.parseColor("#FFCC80"))
                    textSize = 12f
                    setPadding(0, (4 * d).toInt(), 0, (10 * d).toInt())
                }

                val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val builtInBtn = makePillButton("🎼 أصواتنا", "#222936", "#FFFFFF") {
                    showBuiltInPresetsPage(slot, engine)
                }
                val pickBtn = makePillButton("📂 الهاتف", "#222936", "#00E5FF") {
                    pendingSoundSlot = slot
                    pickAudioLauncher.launch(arrayOf("audio/*"))
                }
                val testBtn = makePillButton("▶", "#1B2E25", "#00E676") {
                    previewSlot(engine, slot)
                }

                btns.addView(builtInBtn, LinearLayout.LayoutParams(0, (42 * d).toInt(), 1.2f).apply { marginEnd = (6 * d).toInt() })
                btns.addView(pickBtn, LinearLayout.LayoutParams(0, (42 * d).toInt(), 1.1f).apply { marginEnd = (6 * d).toInt() })
                btns.addView(testBtn, LinearLayout.LayoutParams(0, (42 * d).toInt(), 0.7f))

                card.addView(titleTv)
                card.addView(currentLabel)
                card.addView(btns)
                container.addView(card)
            }

            val doneBtn = makePillButton("✔ تم — حفظ والرجوع", "#182821", "#00E676", Color.parseColor("#00E676")) {
                closeSubPage()
            }
            container.addView(
                doneBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48 * d).toInt()).apply {
                    topMargin = (6 * d).toInt()
                }
            )
        }
    }

    private fun previewSlot(engine: RadioSoundEngine, slot: AppConfigStore.SoundSlot) {
        when (slot) {
            AppConfigStore.SoundSlot.OPEN -> engine.playMicOpen()
            AppConfigStore.SoundSlot.CLOSE -> engine.playMicClose()
            AppConfigStore.SoundSlot.ALERT -> engine.playConvoyPing("radar")
            AppConfigStore.SoundSlot.STATIC -> {
                engine.setStaticActive(true)
                settingsSubScroll.postDelayed({ engine.setStaticActive(false) }, 1600L)
            }
        }
    }

    private fun showBuiltInPresetsPage(
        slot: AppConfigStore.SoundSlot,
        engine: RadioSoundEngine
    ) {
        val d = resources.displayMetrics.density
        var selected = AppConfigStore.getSoundPresetIndex(this, slot)
        openSubPage("🎼 ${slot.title}", onBack = { showCustomSoundsPage() }) { container ->
            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            container.addView(listBox)

            fun rebuildPresets() {
                listBox.removeAllViews()
                for ((idx, presetName) in slot.presets.withIndex()) {
                    val isSelected = idx == selected
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding((14 * d).toInt(), (13 * d).toInt(), (14 * d).toInt(), (13 * d).toInt())
                        background = GradientDrawable().apply {
                            cornerRadius = 14f * d
                            setColor(if (isSelected) Color.parseColor("#1C2B27") else surfaceColor)
                            setStroke(
                                (1.5f * d).toInt(),
                                if (isSelected) accentColor else Color.parseColor("#262D3B")
                            )
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = (8 * d).toInt() }
                        setOnClickListener {
                            selected = idx
                            AppConfigStore.setSoundPresetIndex(this@SettingsActivity, slot, idx)
                            notifyOverlayReloadConfig()
                            previewSlot(engine, slot)
                            rebuildPresets()
                        }
                    }
                    val tv = TextView(this).apply {
                        text = if (isSelected) "✅  $presetName" else "🎵  $presetName"
                        setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#CFD8DC"))
                        textSize = 14f
                        if (isSelected) setTypeface(null, android.graphics.Typeface.BOLD)
                    }
                    row.addView(tv)
                    listBox.addView(row)
                }
            }

            rebuildPresets()

            val confirmBtn = makePillButton("✔ اعتماد والرجوع", "#182821", "#00E676", Color.parseColor("#00E676")) {
                showCustomSoundsPage()
            }
            container.addView(
                confirmBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48 * d).toInt()).apply {
                    topMargin = (8 * d).toInt()
                }
            )
        }
    }

    private fun showCustomAlertsPage() {
        val alerts = AppConfigStore.loadAlerts(this)
        val d = resources.displayMetrics.density

        openSubPage("⚡ تخصيص التحذيرات السريعة", onBack = { closeSubPage() }) { container ->
            val countTv = TextView(this).apply {
                text = "عدد التحذيرات الحالية: ${alerts.size} / ${AppConfigStore.MAX_ALERTS}"
                setTextColor(accentColor)
                textSize = 13.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, 0, 0, (10 * d).toInt())
            }
            container.addView(countTv)

            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            container.addView(listBox)

            fun rebuildList() {
                listBox.removeAllViews()
                countTv.text = "عدد التحذيرات الحالية: ${alerts.size} / ${AppConfigStore.MAX_ALERTS}"
                for ((idx, item) in alerts.withIndex()) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
                        background = GradientDrawable().apply {
                            cornerRadius = 14f * d
                            setColor(surfaceColor)
                            setStroke((1.5f * d).toInt(), Color.parseColor(item.colorHex))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = (8 * d).toInt() }
                    }
                    val labelTv = TextView(this).apply {
                        text = "${item.emoji}  ${item.label}"
                        setTextColor(Color.WHITE)
                        textSize = 14f
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val editBtn = makePillButton("✏", "#232B38", "#00E5FF") {
                        showEditAlertItemPage(item) { updated ->
                            alerts[idx] = updated
                            AppConfigStore.saveAlerts(this@SettingsActivity, alerts)
                            notifyOverlayReloadConfig()
                            showCustomAlertsPage()
                        }
                    }
                    val delBtn = makePillButton("🗑", "#2D1E24", "#FF6E6E") {
                        if (alerts.size > 1) {
                            alerts.removeAt(idx)
                            AppConfigStore.saveAlerts(this@SettingsActivity, alerts)
                            notifyOverlayReloadConfig()
                            rebuildList()
                        }
                    }.apply { isEnabled = alerts.size > 1 }

                    row.addView(labelTv)
                    row.addView(editBtn, LinearLayout.LayoutParams((44 * d).toInt(), (38 * d).toInt()).apply { marginEnd = (6 * d).toInt() })
                    row.addView(delBtn, LinearLayout.LayoutParams((44 * d).toInt(), (38 * d).toInt()))
                    listBox.addView(row)
                }
            }

            rebuildList()

            val addBtn = makePillButton("➕ إضافة تحذير جديد", "#1B2E25", "#00E676", Color.parseColor("#00E676")) {
                if (alerts.size >= AppConfigStore.MAX_ALERTS) {
                    Toast.makeText(this, "الحد الأقصى 10 تحذيرات فقط", Toast.LENGTH_SHORT).show()
                } else {
                    val blank = AppConfigStore.AlertItem(
                        code = "custom_${System.currentTimeMillis() % 10000}",
                        label = "تحذير جديد",
                        emoji = "🔔",
                        colorHex = AppConfigStore.ALERT_COLORS[alerts.size % AppConfigStore.ALERT_COLORS.size]
                    )
                    showEditAlertItemPage(blank) { created ->
                        alerts.add(created)
                        AppConfigStore.saveAlerts(this, alerts)
                        notifyOverlayReloadConfig()
                        showCustomAlertsPage()
                    }
                }
            }
            container.addView(
                addBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46 * d).toInt()).apply {
                    topMargin = (8 * d).toInt()
                    bottomMargin = (8 * d).toInt()
                }
            )

            val actionsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val resetBtn = makePillButton("↺ استعادة الافتراضي", "#232A36", "#FFAB40") {
                AppConfigStore.resetAlerts(this)
                notifyOverlayReloadConfig()
                Toast.makeText(this, "تمت استعادة التحذيرات الافتراضية", Toast.LENGTH_SHORT).show()
                showCustomAlertsPage()
            }
            val doneBtn = makePillButton("✔ تم", "#232A36", "#FFFFFF") {
                closeSubPage()
            }
            actionsRow.addView(resetBtn, LinearLayout.LayoutParams(0, (44 * d).toInt(), 1.3f).apply { marginEnd = (8 * d).toInt() })
            actionsRow.addView(doneBtn, LinearLayout.LayoutParams(0, (44 * d).toInt(), 0.7f))
            container.addView(actionsRow)
        }
    }

    private fun showEditAlertItemPage(
        initial: AppConfigStore.AlertItem,
        onSave: (AppConfigStore.AlertItem) -> Unit
    ) {
        val d = resources.displayMetrics.density
        openSubPage("✏ تعديل التحذير", onBack = { showCustomAlertsPage() }) { container ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 16f * d
                    setColor(surfaceColor)
                    setStroke((1 * d).toInt(), Color.parseColor("#2A3241"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (14 * d).toInt() }
            }

            fun makeInput(hintText: String, initialValue: String, textSp: Float): EditText {
                return EditText(this).apply {
                    hint = hintText
                    setText(initialValue)
                    textSize = textSp
                    setTextColor(Color.WHITE)
                    setHintTextColor(Color.parseColor("#78909C"))
                    setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 12f * d
                        setColor(Color.parseColor("#11161E"))
                        setStroke((1 * d).toInt(), Color.parseColor("#263238"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (10 * d).toInt() }
                }
            }

            val etEmoji = makeInput("الإيموجي (مثال: ⚔️)", initial.emoji, 20f)
            val etLabel = makeInput("نص التحذير (مثال: عدو قريب!)", initial.label, 15f)

            val colorTitle = TextView(this).apply {
                text = "اختر لون الإطار:"
                setTextColor(Color.parseColor("#B0BEC5"))
                textSize = 12.5f
                setPadding(0, (4 * d).toInt(), 0, (8 * d).toInt())
            }

            var chosenColor = initial.colorHex
            val colorRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
            }
            val swatchViews = mutableListOf<View>()
            for (hex in AppConfigStore.ALERT_COLORS) {
                val v = View(this).apply {
                    val sz = (34 * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                        marginStart = (5 * d).toInt()
                        marginEnd = (5 * d).toInt()
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(hex))
                        setStroke((2.5f * d).toInt(), if (hex == chosenColor) Color.WHITE else Color.TRANSPARENT)
                    }
                    setOnClickListener {
                        chosenColor = hex
                        for ((i, sv) in swatchViews.withIndex()) {
                            val h = AppConfigStore.ALERT_COLORS[i]
                            (sv.background as? GradientDrawable)?.setStroke(
                                (2.5f * d).toInt(),
                                if (h == chosenColor) Color.WHITE else Color.TRANSPARENT
                            )
                        }
                    }
                }
                swatchViews.add(v)
                colorRow.addView(v)
            }

            card.addView(etEmoji)
            card.addView(etLabel)
            card.addView(colorTitle)
            card.addView(colorRow)
            container.addView(card)

            val btnsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val saveBtn = makePillButton("💾 حفظ التحذير", "#182821", "#00E676", Color.parseColor("#00E676")) {
                val em = etEmoji.text.toString().trim().ifEmpty { "⚠️" }
                val lb = etLabel.text.toString().trim().ifEmpty { "تنبيه!" }
                onSave(initial.copy(emoji = em, label = lb, colorHex = chosenColor))
            }
            val cancelBtn = makePillButton("إلغاء", "#232A36", "#CFD8DC") {
                showCustomAlertsPage()
            }
            btnsRow.addView(saveBtn, LinearLayout.LayoutParams(0, (46 * d).toInt(), 1.3f).apply { marginEnd = (8 * d).toInt() })
            btnsRow.addView(cancelBtn, LinearLayout.LayoutParams(0, (46 * d).toInt(), 0.7f))
            container.addView(btnsRow)
        }
    }
}
