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
    private lateinit var statsClient: FirebaseStatsClient
    private var adminTapCount = 0
    private var adminLastTapMs = 0L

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
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.4.0"
        } catch (_: Throwable) {
            "1.4.0"
        }
        val versionBadge = findViewById<TextView>(R.id.tvVersionBadge)
        versionBadge.text = versionName
        findViewById<TextView>(R.id.tvDrawerVersion).text = "الإصدار $versionName"

        statsClient = FirebaseStatsClient(this)
        etNickname.setText(prefs.getString("nickname", "لاعب 1"))
        val savedRoom = prefs.getString("room", "4829") ?: "4829"
        etRoomCode.setText(savedRoom.filter { it.isDigit() }.take(4).padStart(4, '0'))
        statsClient.registerDeviceInstall(etNickname.text.toString())

        versionBadge.setOnLongClickListener {
            openSecretAdminDashboard()
            true
        }
        versionBadge.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - adminLastTapMs > 2000L) adminTapCount = 0
            adminLastTapMs = now
            adminTapCount++
            if (adminTapCount >= 5) {
                adminTapCount = 0
                openSecretAdminDashboard()
            }
        }
        handleIncomingDeepLink(intent)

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

        val expanded = prefs.getBoolean("audio_panel_expanded", false)
        layoutAudioOverlayBody.visibility = if (expanded) View.VISIBLE else View.GONE
        tvAudioPanelChevron.text = if (expanded) "▲ إخفاء" else "▼ إظهار"

        findViewById<View>(R.id.btnToggleAudioPanel).setOnClickListener {
            val isNowExpanded = layoutAudioOverlayBody.visibility != View.VISIBLE
            layoutAudioOverlayBody.visibility = if (isNowExpanded) View.VISIBLE else View.GONE
            tvAudioPanelChevron.text = if (isNowExpanded) "▲ إخفاء" else "▼ إظهار"
            prefs.edit().putBoolean("audio_panel_expanded", isNowExpanded).apply()
        }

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
            val customJoinBase = prefs.getString("remote_join_base_url", "")?.trim().orEmpty()
            val baseUrl = if (customJoinBase.startsWith("http")) {
                customJoinBase.trimEnd('/')
            } else {
                "https://hoba1150.github.io/trucker-cb-radio"
            }
            val link = "$baseUrl/?room=$code"
            val msg = "انضم معي في قناة Mic Game رقم ($code)\nاضغط على الرابط للدخول المباشر:\n$link"
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, msg)
            }
            startActivity(Intent.createChooser(shareIntent, "مشاركة رابط القناة"))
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

    override fun onResume() {
        super.onResume()
        suppressControlCallbacks = true
        val savedMode = prefs.getInt("mic_mode", if (prefs.getBoolean("toggle_mode", false)) 1 else 0)
        rbPtt.isChecked = savedMode == 0
        rbToggle.isChecked = savedMode == 1
        rbVox.isChecked = savedMode == 2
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingDeepLink(intent)
    }

    private fun handleIncomingDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        val isCustomScheme = data.scheme == "micgame" && data.host == "join"
        val isWebJoin = (data.scheme == "https" || data.scheme == "http") &&
            (data.host == "hoba1150.github.io" || data.path?.contains("/join") == true)
        if (!isCustomScheme && !isWebJoin) return
        val room = data.getQueryParameter("room")?.filter { it.isDigit() }?.take(4) ?: return
        if (room.length != 4) return

        if (WalkieOverlayService.isRunning) {
            stopService(Intent(this, WalkieOverlayService::class.java))
            updateConnectionUi(false, "غير متصل")
        }
        etRoomCode.setText(room)
        Toast.makeText(this, "🔗 تم فتح رابط القناة $room", Toast.LENGTH_SHORT).show()
        startRadioIfPermitted(minimizeApp = false)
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
        for (cb in listOf(cbRadioEffect, cbDuckGame, cbEffects, cbStatic, cbNoiseGate)) {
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
            .remove("room_pin")
            .putInt("mic_mode", selectedMicMode())
            .putBoolean("toggle_mode", rbToggle.isChecked)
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

    override fun onDestroy() {
        super.onDestroy()
        if (::statsClient.isInitialized) {
            statsClient.release()
        }
    }

    private fun openSecretAdminDashboard() {
        if (!statsClient.hasSavedAdminSession()) {
            showAdminLoginDialog()
        } else {
            loadAndShowAdminDashboard()
        }
    }

    private fun showAdminLoginDialog() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
        }
        val emailEt = EditText(this).apply {
            hint = "بريد المدير"
            setText(statsClient.getSavedAdminEmail())
            setSingleLine(true)
        }
        val passEt = EditText(this).apply {
            hint = "كلمة المرور"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val hintTv = TextView(this).apply {
            text = "ملاحظة: راجع بريدك Gmail لضبط كلمة المرور إذا كانت أول مرة."
            textSize = 11.5f
            setTextColor(Color.parseColor("#90A4AE"))
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        box.addView(emailEt)
        box.addView(passEt)
        box.addView(hintTv)

        AlertDialog.Builder(this)
            .setTitle("🔐 لوحة المدير السرية")
            .setView(box)
            .setPositiveButton("دخول") { _, _ ->
                val email = emailEt.text.toString().trim()
                val pass = passEt.text.toString()
                if (email.isEmpty() || pass.isEmpty()) {
                    Toast.makeText(this, "أدخل البريد وكلمة المرور", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, "جاري التحقق...", Toast.LENGTH_SHORT).show()
                statsClient.signInAdmin(email, pass) { ok, err ->
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        if (ok) {
                            loadAndShowAdminDashboard()
                        } else {
                            Toast.makeText(this, err ?: "فشل تسجيل الدخول", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun loadAndShowAdminDashboard() {
        Toast.makeText(this, "📊 جاري جلب إحصائيات التطبيق...", Toast.LENGTH_SHORT).show()
        statsClient.fetchAdminSnapshot { snap, err ->
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (err == "AUTH_REQUIRED") {
                    statsClient.clearAdminSession()
                    showAdminLoginDialog()
                    return@runOnUiThread
                }
                if (snap == null) {
                    AlertDialog.Builder(this)
                        .setTitle("⚠️ تعذر التحميل")
                        .setMessage(err ?: "حدث خطأ غير معروف")
                        .setPositiveButton("إعادة المحاولة") { _, _ -> loadAndShowAdminDashboard() }
                        .setNeutralButton("تغيير الحساب") { _, _ ->
                            statsClient.clearAdminSession()
                            showAdminLoginDialog()
                        }
                        .setNegativeButton("إغلاق", null)
                        .show()
                    return@runOnUiThread
                }

                val body = buildString {
                    append("📱 إجمالي الهواتف المثبّت عليها التطبيق: ${snap.totalInstalls}\n")
                    append("📅 نشطون خلال آخر 24 ساعة: ${snap.activeToday}\n")
                    append("🟢 اللاعبون المتصلون الآن: ${snap.activeUsersNow}\n")
                    append("📻 الغرف النشطة حالياً: ${snap.activeRooms.size}\n\n")
                    if (snap.activeRooms.isEmpty()) {
                        append("لا توجد غرف نشطة في هذه اللحظة.")
                    } else {
                        append("━━ تفاصيل الغرف النشطة ━━\n")
                        for (room in snap.activeRooms) {
                            append("\n🔹 غرفة #${room.room} (${room.members.size} متصل):\n")
                            for (m in room.members) {
                                append("  • ${m.name}  |  ${m.deviceModel} (v${m.appVersion})\n")
                            }
                        }
                    }
                }

                AlertDialog.Builder(this)
                    .setTitle("📊 لوحة إدارة Mic Game")
                    .setMessage(body)
                    .setPositiveButton("🔄 تحديث") { _, _ -> loadAndShowAdminDashboard() }
                    .setNeutralButton("تسجيل خروج") { _, _ ->
                        statsClient.clearAdminSession()
                        Toast.makeText(this, "تم تسجيل خروج المدير", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("إغلاق", null)
                    .show()
            }
        }
    }
}
