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

    private val prefs by lazy { getSharedPreferences("trucker_cb_prefs", MODE_PRIVATE) }

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var mainScroll: ScrollView
    private lateinit var drawerPanel: ScrollView
    private lateinit var tvAppTitle: TextView
    private lateinit var tvDrawerTitle: TextView
    private lateinit var btnOpenMenu: Button

    private lateinit var etNickname: EditText
    private lateinit var etRoomCode: EditText
    private lateinit var btnGenerateRoom: Button
    private lateinit var btnConnectToggle: Button
    private lateinit var btnStartRadio: Button
    private lateinit var tvConnectionStatus: TextView
    private lateinit var rbPtt: RadioButton
    private lateinit var rbToggle: RadioButton
    private lateinit var rgMode: RadioGroup
    private lateinit var cbRadioEffect: CheckBox
    private lateinit var cbEffects: CheckBox
    private lateinit var cbStatic: CheckBox

    private lateinit var sbMicVolume: SeekBar
    private lateinit var sbStaticVolume: SeekBar
    private lateinit var sbOverlaySize: SeekBar
    private lateinit var sbOverlayAlpha: SeekBar

    private lateinit var tvMicVolume: TextView
    private lateinit var tvStaticVolume: TextView
    private lateinit var tvOverlaySize: TextView
    private lateinit var tvOverlayAlpha: TextView

    private var currentAccentColor: Int = Color.parseColor("#FF9800")
    private var currentBgColor: Int = Color.parseColor("#121417")
    private var currentSurfaceColor: Int = Color.parseColor("#1E2229")

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val connected = intent?.getBooleanExtra(WalkieOverlayService.EXTRA_CONNECTED, false) ?: false
            val statusText = intent?.getStringExtra(WalkieOverlayService.EXTRA_STATUS_TEXT) ?: "غير متصل"
            updateConnectionUi(WalkieOverlayService.isRunning && connected, statusText)
        }
    }

    @SuppressLint("RtlHardcoded")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        drawerLayout = findViewById(R.id.drawerLayout)
        mainScroll = findViewById(R.id.mainScroll)
        drawerPanel = findViewById(R.id.drawerPanel)
        tvAppTitle = findViewById(R.id.tvAppTitle)
        tvDrawerTitle = findViewById(R.id.tvDrawerTitle)
        btnOpenMenu = findViewById(R.id.btnOpenMenu)

        etNickname = findViewById(R.id.etNickname)
        etRoomCode = findViewById(R.id.etRoomCode)
        btnGenerateRoom = findViewById(R.id.btnGenerateRoom)
        btnConnectToggle = findViewById(R.id.btnConnectToggle)
        btnStartRadio = findViewById(R.id.btnStartRadio)
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        rgMode = findViewById(R.id.rgMode)
        rbPtt = findViewById(R.id.rbPtt)
        rbToggle = findViewById(R.id.rbToggle)
        cbRadioEffect = findViewById(R.id.cbRadioEffect)
        cbEffects = findViewById(R.id.cbEffects)
        cbStatic = findViewById(R.id.cbStatic)

        sbMicVolume = findViewById(R.id.sbMicVolume)
        sbStaticVolume = findViewById(R.id.sbStaticVolume)
        sbOverlaySize = findViewById(R.id.sbOverlaySize)
        sbOverlayAlpha = findViewById(R.id.sbOverlayAlpha)

        tvMicVolume = findViewById(R.id.tvMicVolume)
        tvStaticVolume = findViewById(R.id.tvStaticVolume)
        tvOverlaySize = findViewById(R.id.tvOverlaySize)
        tvOverlayAlpha = findViewById(R.id.tvOverlayAlpha)

        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (_: Throwable) {
            "1.0.0"
        }
        findViewById<TextView>(R.id.tvVersionBadge).text = versionName
        findViewById<TextView>(R.id.tvDrawerVersion).text = "الإصدار: $versionName"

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

        rbToggle.isChecked = prefs.getBoolean("toggle_mode", false)
        cbRadioEffect.isChecked = prefs.getBoolean("radio_effect", true)
        cbEffects.isChecked = prefs.getBoolean("effects", true)
        cbStatic.isChecked = prefs.getBoolean("static", true)

        sbMicVolume.progress = prefs.getInt("mic_vol_prog", 80)
        sbStaticVolume.progress = prefs.getInt("static_vol_prog", 35)
        sbOverlaySize.progress = prefs.getInt("size_prog", 22)
        sbOverlayAlpha.progress = prefs.getInt("alpha_prog", 65)

        currentAccentColor = prefs.getInt("accent_color", Color.parseColor("#FF9800"))
        currentBgColor = prefs.getInt("bg_color", Color.parseColor("#121417"))
        currentSurfaceColor = prefs.getInt("surface_color", Color.parseColor("#1E2229"))

        applyThemeColors()
        setupDrawerMenu()
        setupLiveControls()
        AppUpdater(this).checkForUpdates(manualCheck = false)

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
            if (WalkieOverlayService.isRunning) {
                stopService(Intent(this, WalkieOverlayService::class.java))
                updateConnectionUi(false, "غير متصل")
            } else {
                startRadioIfPermitted(minimizeApp = false)
            }
        }

        btnStartRadio.setOnClickListener {
            if (WalkieOverlayService.isRunning) {
                pushLiveSettings()
                moveTaskToBack(true)
            } else {
                startRadioIfPermitted(minimizeApp = true)
            }
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun setupDrawerMenu() {
        findViewById<Button>(R.id.btnCheckUpdates).setOnClickListener {
            drawerLayout.closeDrawer(Gravity.RIGHT)
            AppUpdater(this).checkForUpdates(manualCheck = true)
        }

        findViewById<Button>(R.id.btnOverlayHelp).setOnClickListener {
            drawerLayout.closeDrawer(Gravity.RIGHT)
            showOverlayRestrictedDialog(minimizeApp = false)
        }

        val swatches = listOf(
            R.id.colorAmber to "#FF9800",
            R.id.colorGreen to "#00E676",
            R.id.colorCyan to "#00E5FF",
            R.id.colorRed to "#FF5252",
            R.id.colorPurple to "#E040FB",
            R.id.colorGold to "#FFD600"
        )
        for ((viewId, hex) in swatches) {
            val view = findViewById<View>(viewId)
            val color = Color.parseColor(hex)
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(4, Color.WHITE)
            }
            view.setOnClickListener {
                currentAccentColor = color
                prefs.edit().putInt("accent_color", color).apply()
                applyThemeColors()
                pushLiveSettings()
            }
        }

        findViewById<Button>(R.id.bgCarbon).setOnClickListener {
            setBackgroundTheme("#121417", "#1E2229")
        }
        findViewById<Button>(R.id.bgMidnight).setOnClickListener {
            setBackgroundTheme("#0B1020", "#172033")
        }
        findViewById<Button>(R.id.bgAmoled).setOnClickListener {
            setBackgroundTheme("#000000", "#141414")
        }
    }

    private fun setBackgroundTheme(bgHex: String, surfaceHex: String) {
        currentBgColor = Color.parseColor(bgHex)
        currentSurfaceColor = Color.parseColor(surfaceHex)
        prefs.edit()
            .putInt("bg_color", currentBgColor)
            .putInt("surface_color", currentSurfaceColor)
            .apply()
        applyThemeColors()
    }

    private fun applyThemeColors() {
        window.statusBarColor = currentBgColor
        drawerLayout.setBackgroundColor(currentBgColor)
        mainScroll.setBackgroundColor(currentBgColor)
        drawerPanel.setBackgroundColor(currentSurfaceColor)

        etNickname.setBackgroundColor(currentSurfaceColor)
        etRoomCode.setBackgroundColor(currentSurfaceColor)
        btnOpenMenu.backgroundTintList = ColorStateList.valueOf(currentSurfaceColor)

        tvAppTitle.setTextColor(currentAccentColor)
        tvDrawerTitle.setTextColor(currentAccentColor)
        btnOpenMenu.setTextColor(currentAccentColor)
        btnGenerateRoom.setTextColor(currentAccentColor)
        btnStartRadio.backgroundTintList = ColorStateList.valueOf(currentAccentColor)

        val tint = ColorStateList.valueOf(currentAccentColor)
        sbMicVolume.progressTintList = tint
        sbMicVolume.thumbTintList = tint
        sbStaticVolume.progressTintList = tint
        sbStaticVolume.thumbTintList = tint
        sbOverlaySize.progressTintList = tint
        sbOverlaySize.thumbTintList = tint
        sbOverlayAlpha.progressTintList = tint
        sbOverlayAlpha.thumbTintList = tint
        rbPtt.buttonTintList = tint
        rbToggle.buttonTintList = tint
        cbRadioEffect.buttonTintList = tint
        cbEffects.buttonTintList = tint
        cbStatic.buttonTintList = tint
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
        tvConnectionStatus.text = statusText
        if (WalkieOverlayService.isRunning) {
            btnConnectToggle.text = "فصل الاتصال ✖"
            btnConnectToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FF5252"))
            tvConnectionStatus.setTextColor(
                Color.parseColor(if (connected) "#00E676" else "#FFCC80")
            )
            etRoomCode.isEnabled = false
        } else {
            btnConnectToggle.text = "اتصل بالقناة 🔗"
            btnConnectToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00C853"))
            tvConnectionStatus.setTextColor(Color.parseColor("#9E9E9E"))
            etRoomCode.isEnabled = true
        }
    }

    private fun setupLiveControls() {
        fun refreshLabels() {
            tvMicVolume.text = "مستوى صوت المايك: ${sbMicVolume.progress + 20}%"
            tvStaticVolume.text = "مستوى صوت التشويش: ${sbStaticVolume.progress}%"
            tvOverlaySize.text = "حجم الزر العائم: ${sbOverlaySize.progress + 52}"
            tvOverlayAlpha.text = "شفافية الزر العائم: ${sbOverlayAlpha.progress + 25}%"
        }
        refreshLabels()

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                refreshLabels()
                if (fromUser) pushLiveSettings()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                saveSettingsPrefs()
            }
        }

        sbMicVolume.setOnSeekBarChangeListener(seekListener)
        sbStaticVolume.setOnSeekBarChangeListener(seekListener)
        sbOverlaySize.setOnSeekBarChangeListener(seekListener)
        sbOverlayAlpha.setOnSeekBarChangeListener(seekListener)

        rgMode.setOnCheckedChangeListener { _, _ ->
            saveSettingsPrefs()
            pushLiveSettings()
        }
        cbRadioEffect.setOnCheckedChangeListener { _, _ ->
            saveSettingsPrefs()
            pushLiveSettings()
        }
        cbEffects.setOnCheckedChangeListener { _, _ ->
            saveSettingsPrefs()
            pushLiveSettings()
        }
        cbStatic.setOnCheckedChangeListener { _, _ ->
            saveSettingsPrefs()
            pushLiveSettings()
        }
    }

    private fun saveSettingsPrefs() {
        prefs.edit()
            .putString("nickname", etNickname.text.toString().trim().ifEmpty { "لاعب" })
            .putString("room", etRoomCode.text.toString().trim())
            .putBoolean("toggle_mode", rbToggle.isChecked)
            .putBoolean("radio_effect", cbRadioEffect.isChecked)
            .putBoolean("effects", cbEffects.isChecked)
            .putBoolean("static", cbStatic.isChecked)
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
            putExtra(WalkieOverlayService.EXTRA_TOGGLE_MODE, rbToggle.isChecked)
            putExtra(WalkieOverlayService.EXTRA_RADIO_EFFECT, cbRadioEffect.isChecked)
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

        saveSettingsPrefs()

        val serviceIntent = Intent(this, WalkieOverlayService::class.java).apply {
            putExtra(WalkieOverlayService.EXTRA_ROOM_CODE, roomCode)
            putExtra(WalkieOverlayService.EXTRA_NICKNAME, nickname)
            putExtra(WalkieOverlayService.EXTRA_TOGGLE_MODE, rbToggle.isChecked)
            putExtra(WalkieOverlayService.EXTRA_RADIO_EFFECT, cbRadioEffect.isChecked)
            putExtra(WalkieOverlayService.EXTRA_EFFECTS, cbEffects.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC, cbStatic.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC_VOL, sbStaticVolume.progress / 100f)
            putExtra(WalkieOverlayService.EXTRA_MIC_GAIN, (sbMicVolume.progress + 20) / 100f)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_SIZE_DP, sbOverlaySize.progress + 52)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_ALPHA, (sbOverlayAlpha.progress + 25) / 100f)
            putExtra(WalkieOverlayService.EXTRA_ACCENT_COLOR, currentAccentColor)
        }

        ContextCompat.startForegroundService(this, serviceIntent)
        updateConnectionUi(false, "جاري الاتصال...")
        if (minimizeApp) {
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
