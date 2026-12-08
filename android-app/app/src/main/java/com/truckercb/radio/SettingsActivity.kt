package com.truckercb.radio

import android.annotation.SuppressLint
import android.app.AlertDialog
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences(AppConfigStore.PREFS_NAME, MODE_PRIVATE) }

    private lateinit var settingsScroll: ScrollView
    private lateinit var cardTheme: LinearLayout
    private lateinit var cardCustomSounds: LinearLayout
    private lateinit var cardCustomAlerts: LinearLayout
    private lateinit var cardBatteryGuard: LinearLayout
    private lateinit var cardNetworkConfig: LinearLayout
    private lateinit var btnBatteryGuard: Button
    private lateinit var tvBatteryStatus: TextView
    private lateinit var btnNetworkConfig: Button
    private lateinit var tvNetworkStatus: TextView
    private lateinit var tvSettingsTitle: TextView
    private lateinit var btnBack: Button

    private var accentColor = Color.parseColor("#FF9800")
    private var bgColor = Color.parseColor("#0E1117")
    private var surfaceColor = Color.parseColor("#1A1F28")

    private var pendingSoundSlot: AppConfigStore.SoundSlot? = null
    private var soundsDialogRef: AlertDialog? = null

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
                soundsDialogRef?.dismiss()
                showCustomSoundsDialog()
            }
            is AppConfigStore.ImportResult.Error -> {
                AlertDialog.Builder(this)
                    .setTitle("⚠️ ملف غير مطابق للشروط")
                    .setMessage(res.message)
                    .setPositiveButton("حسناً", null)
                    .show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        settingsScroll = findViewById(R.id.settingsScroll)
        cardTheme = findViewById(R.id.cardTheme)
        cardCustomSounds = findViewById(R.id.cardCustomSounds)
        cardCustomAlerts = findViewById(R.id.cardCustomAlerts)
        cardBatteryGuard = findViewById(R.id.cardBatteryGuard)
        cardNetworkConfig = findViewById(R.id.cardNetworkConfig)
        btnBatteryGuard = findViewById(R.id.btnBatteryGuard)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        btnNetworkConfig = findViewById(R.id.btnNetworkConfig)
        tvNetworkStatus = findViewById(R.id.tvNetworkStatus)
        tvSettingsTitle = findViewById(R.id.tvSettingsTitle)
        btnBack = findViewById(R.id.btnBackSettings)

        btnBack.setOnClickListener { finish() }

        accentColor = prefs.getInt("accent_color", Color.parseColor("#FF9800"))
        bgColor = prefs.getInt("bg_color", Color.parseColor("#0E1117"))
        surfaceColor = prefs.getInt("surface_color", Color.parseColor("#1A1F28"))

        applyColors()
        setupThemePickers()

        findViewById<Button>(R.id.btnOpenCustomSounds).setOnClickListener {
            showCustomSoundsDialog()
        }
        findViewById<Button>(R.id.btnOpenCustomAlerts).setOnClickListener {
            showCustomAlertsDialog()
        }
        btnBatteryGuard.setOnClickListener {
            openBatteryOptimizationPrompt()
        }
        btnNetworkConfig.setOnClickListener {
            showNetworkConfigDialog()
        }
        refreshNetworkStatusText()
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
        for (card in listOf(cardTheme, cardCustomSounds, cardCustomAlerts, cardBatteryGuard, cardNetworkConfig)) {
            card.background = GradientDrawable().apply {
                cornerRadius = 18f * d
                setColor(surfaceColor)
                setStroke((1f * d).toInt(), Color.parseColor("#2A3240"))
            }
        }
        btnBack.backgroundTintList = ColorStateList.valueOf(surfaceColor)
        tvSettingsTitle.setTextColor(accentColor)
    }

    private fun refreshNetworkStatusText() {
        val customWs = prefs.getString("custom_signaling_url", "").orEmpty().trim()
        val remoteWs = prefs.getString("remote_signaling_url", "").orEmpty().trim()
        val customTurn = prefs.getString("custom_turn_json", "").orEmpty().trim()
        val remoteTurn = prefs.getString("remote_ice_servers_json", "").orEmpty().trim()

        val wsDesc = when {
            customWs.isNotEmpty() -> "خادم مخصص: $customWs"
            remoteWs.isNotEmpty() -> "خادم تلقائي: $remoteWs"
            else -> "HiveMQ التلقائي (أو الخادم الخاص عند تفعيله)"
        }
        val turnDesc = when {
            customTurn.isNotEmpty() -> "TURN مخصص مفعّل"
            remoteTurn.isNotEmpty() -> "TURN سحابي مفعّل"
            else -> "STUN متعدد + تتابع احتياطي"
        }
        tvNetworkStatus.text = "الإشارة: $wsDesc\nالشبكة: $turnDesc"
    }

    private fun showNetworkConfigDialog() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (6 * d).toInt())
        }

        val wsInput = EditText(this).apply {
            hint = "رابط السيرفر الخاص (مثال: wss://mic.example.com)"
            setText(prefs.getString("custom_signaling_url", ""))
            setSingleLine(true)
        }
        val turnUrlInput = EditText(this).apply {
            hint = "رابط TURN اختياري (مثال: turn:host:3478?transport=udp)"
            setSingleLine(true)
        }
        val turnUserInput = EditText(this).apply {
            hint = "اسم مستخدم TURN (اختياري)"
            setSingleLine(true)
        }
        val turnPassInput = EditText(this).apply {
            hint = "كلمة مرور TURN (اختياري)"
            setSingleLine(true)
        }

        val existingTurn = prefs.getString("custom_turn_json", "").orEmpty()
        if (existingTurn.isNotBlank()) {
            try {
                val arr = org.json.JSONArray(existingTurn)
                val first = arr.optJSONObject(0)
                if (first != null) {
                    turnUrlInput.setText(first.optString("urls", ""))
                    turnUserInput.setText(first.optString("username", ""))
                    turnPassInput.setText(first.optString("credential", ""))
                }
            } catch (_: Throwable) {
            }
        }

        box.addView(wsInput)
        box.addView(turnUrlInput)
        box.addView(turnUserInput)
        box.addView(turnPassInput)

        AlertDialog.Builder(this)
            .setTitle("🌐 إعدادات الخادم الخاص و TURN")
            .setView(box)
            .setPositiveButton("حفظ") { _, _ ->
                val wsUrl = wsInput.text.toString().trim()
                val tUrl = turnUrlInput.text.toString().trim()
                val tUser = turnUserInput.text.toString().trim()
                val tPass = turnPassInput.text.toString().trim()

                val editor = prefs.edit().putString("custom_signaling_url", wsUrl)
                if (tUrl.isNotEmpty()) {
                    val obj = org.json.JSONObject().apply {
                        put("urls", tUrl)
                        if (tUser.isNotEmpty()) put("username", tUser)
                        if (tPass.isNotEmpty()) put("credential", tPass)
                    }
                    editor.putString("custom_turn_json", org.json.JSONArray().put(obj).toString())
                } else {
                    editor.remove("custom_turn_json")
                }
                editor.apply()
                refreshNetworkStatusText()
                Toast.makeText(this, "✅ تم حفظ إعدادات الشبكة (تُطبق عند الاتصال التالي)", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("مسح المخصص") { _, _ ->
                prefs.edit()
                    .remove("custom_signaling_url")
                    .remove("custom_turn_json")
                    .apply()
                refreshNetworkStatusText()
                Toast.makeText(this, "تمت العودة للوضع التلقائي", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء", null)
            .show()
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

    private fun showCustomSoundsDialog() {
        val d = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
        }
        val rulesTv = TextView(this).apply {
            text = "📋 شروط التحميل من الهاتف:\n• الصيغ: MP3, WAV, OGG, M4A, AAC\n• الحجم: 2MB كحد أقصى\n• المدة: حتى 5 ثوانٍ للنغمات (و15 ثانية للتشويش)"
            setTextColor(Color.parseColor("#80CBC4"))
            textSize = 11.5f
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12f * d
                setColor(Color.parseColor("#18252E"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * d).toInt() }
        }
        container.addView(rulesTv)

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
                text = AppConfigStore.getCustomSoundLabel(this@SettingsActivity, slot)
                setTextColor(Color.parseColor("#FFCC80"))
                textSize = 11.5f
                setPadding(0, (2 * d).toInt(), 0, (6 * d).toInt())
            }

            val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val builtInBtn = Button(this).apply {
                text = "🎼 أصواتنا"
                textSize = 11f
                setOnClickListener {
                    showBuiltInPresetsDialog(slot, previewEngine) {
                        currentLabel.text = AppConfigStore.getCustomSoundLabel(this@SettingsActivity, slot)
                    }
                }
            }
            val pickBtn = Button(this).apply {
                text = "📂 الهاتف"
                textSize = 11f
                setOnClickListener {
                    pendingSoundSlot = slot
                    pickAudioLauncher.launch(arrayOf("audio/*"))
                }
            }
            val testBtn = Button(this).apply {
                text = "▶"
                textSize = 12f
                setOnClickListener { previewSlot(previewEngine, slot) }
            }

            btns.addView(builtInBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f))
            btns.addView(pickBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f))
            btns.addView(testBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f))

            card.addView(titleTv)
            card.addView(currentLabel)
            card.addView(btns)
            container.addView(card)
        }

        val scroll = ScrollView(this).apply { addView(container) }
        soundsDialogRef = AlertDialog.Builder(this)
            .setTitle("🎵 تخصيص أصوات التطبيق")
            .setView(scroll)
            .setPositiveButton("تم") { _, _ -> previewEngine.release() }
            .setOnDismissListener { previewEngine.release() }
            .show()
    }

    private fun previewSlot(engine: RadioSoundEngine, slot: AppConfigStore.SoundSlot) {
        when (slot) {
            AppConfigStore.SoundSlot.OPEN -> engine.playMicOpen()
            AppConfigStore.SoundSlot.CLOSE -> engine.playMicClose()
            AppConfigStore.SoundSlot.ALERT -> engine.playConvoyPing("radar")
            AppConfigStore.SoundSlot.STATIC -> {
                engine.setStaticActive(true)
                settingsScroll.postDelayed({ engine.setStaticActive(false) }, 1600L)
            }
        }
    }

    private fun showBuiltInPresetsDialog(
        slot: AppConfigStore.SoundSlot,
        previewEngine: RadioSoundEngine,
        onUpdated: () -> Unit
    ) {
        val selected = AppConfigStore.getSoundPresetIndex(this, slot)
        AlertDialog.Builder(this)
            .setTitle("اختر صوتاً مدمجاً: ${slot.title}")
            .setSingleChoiceItems(slot.presets.toTypedArray(), selected) { _, which ->
                AppConfigStore.setSoundPresetIndex(this, slot, which)
                notifyOverlayReloadConfig()
                previewSlot(previewEngine, slot)
                onUpdated()
            }
            .setPositiveButton("اعتماد", null)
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
            setTextColor(accentColor)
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
                            AppConfigStore.saveAlerts(this@SettingsActivity, alerts)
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
                            AppConfigStore.saveAlerts(this@SettingsActivity, alerts)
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

        AlertDialog.Builder(this)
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
}
