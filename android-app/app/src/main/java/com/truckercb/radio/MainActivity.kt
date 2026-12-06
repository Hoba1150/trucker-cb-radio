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
    private lateinit var cardConnect: LinearLayout
    private lateinit var cardQuickMode: LinearLayout
    private lateinit var tvAppTitle: TextView
    private lateinit var tvDrawerTitle: TextView
    private lateinit var tvSalawatBanner: TextView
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
    private lateinit var cbDuckGame: CheckBox

    private var currentAccentColor: Int = Color.parseColor("#FF9800")
    private var currentBgColor: Int = Color.parseColor("#121417")
    private var currentSurfaceColor: Int = Color.parseColor("#1E2229")
    private var lastAutoUpdateCheckMs: Long = 0L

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
        cardConnect = findViewById(R.id.cardConnect)
        cardQuickMode = findViewById(R.id.cardQuickMode)
        tvAppTitle = findViewById(R.id.tvAppTitle)
        tvDrawerTitle = findViewById(R.id.tvDrawerTitle)
        tvSalawatBanner = findViewById(R.id.tvSalawatBanner)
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
        cbDuckGame = findViewById(R.id.cbDuckGame)

        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (_: Throwable) {
            "1.0.0"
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
            if (WalkieOverlayService.isRunning) {
                stopService(Intent(this, WalkieOverlayService::class.java))
                updateConnectionUi(false, "غير متصل")
            } else {
                startRadioIfPermitted(minimizeApp = false)
            }
        }

        // Pressing Minimize/Show Floating Mic also connects directly with the current 4-digit room code!
        btnStartRadio.setOnClickListener {
            startRadioIfPermitted(minimizeApp = true)
        }
    }

    override fun onResume() {
        super.onResume()
        // Sync values & theme changed inside SettingsActivity
        rbToggle.isChecked = prefs.getBoolean("toggle_mode", false)
        cbRadioEffect.isChecked = prefs.getBoolean("radio_effect", true)
        cbDuckGame.isChecked = prefs.getBoolean("duck_game", true)
        currentAccentColor = prefs.getInt("accent_color", Color.parseColor("#FF9800"))
        currentBgColor = prefs.getInt("bg_color", Color.parseColor("#121417"))
        currentSurfaceColor = prefs.getInt("surface_color", Color.parseColor("#1E2229"))
        applyThemeColors()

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

        findViewById<View>(R.id.menuAudioTest).setOnClickListener {
            drawerLayout.closeDrawer(Gravity.RIGHT)
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
                return@setOnClickListener
            }
            Toast.makeText(this, "🎙 تكلّم الآن لمدة ثانيتين لاختبار الصوت...", Toast.LENGTH_SHORT).show()
            val gain = (prefs.getInt("mic_vol_prog", 80) + 20) / 100f
            VoiceEngine.runSelfTest(gain, cbRadioEffect.isChecked) {
                runOnUiThread {
                    Toast.makeText(this, "انتهى اختبار الصوت", Toast.LENGTH_SHORT).show()
                }
            }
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
                    "تطبيق تواصل صوتي فوري فوق الألعاب والتطبيقات.\n\n" +
                        "اللهم صلِّ وسلم على نبينا محمد ﷺ\n\n" +
                        "جميع الحقوق محفوظة © عبدالوهاب محمد"
                )
                .setPositiveButton("حسناً", null)
                .show()
        }
    }

    private fun applyThemeColors() {
        window.statusBarColor = currentBgColor
        drawerLayout.setBackgroundColor(currentBgColor)
        mainScroll.setBackgroundColor(currentBgColor)
        drawerPanel.setBackgroundColor(currentBgColor)

        cardConnect.setBackgroundColor(currentSurfaceColor)
        cardQuickMode.setBackgroundColor(currentSurfaceColor)
        tvSalawatBanner.setBackgroundColor(currentSurfaceColor)
        etNickname.setBackgroundColor(currentBgColor)
        etRoomCode.setBackgroundColor(currentBgColor)
        btnOpenMenu.backgroundTintList = ColorStateList.valueOf(currentSurfaceColor)

        tvAppTitle.setTextColor(currentAccentColor)
        tvDrawerTitle.setTextColor(currentAccentColor)
        btnOpenMenu.setTextColor(currentAccentColor)
        btnGenerateRoom.setTextColor(currentAccentColor)
        btnStartRadio.backgroundTintList = ColorStateList.valueOf(currentAccentColor)

        val tint = ColorStateList.valueOf(currentAccentColor)
        rbPtt.buttonTintList = tint
        rbToggle.buttonTintList = tint
        cbRadioEffect.buttonTintList = tint
        cbDuckGame.buttonTintList = tint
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
        tvConnectionStatus.text = statusText
        if (WalkieOverlayService.isRunning) {
            btnConnectToggle.text = "فصل الاتصال ✖"
            btnConnectToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FF5252"))
            btnStartRadio.text = "الانتقال للعبة (إظهار المايك) 🎙"
            tvConnectionStatus.setTextColor(
                Color.parseColor(if (connected) "#00E676" else "#FFCC80")
            )
            etRoomCode.isEnabled = false
        } else {
            btnConnectToggle.text = "اتصل بالقناة 🔗"
            btnConnectToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00C853"))
            btnStartRadio.text = "اتصال وإظهار المايك العائم 🎙"
            tvConnectionStatus.setTextColor(Color.parseColor("#9E9E9E"))
            etRoomCode.isEnabled = true
        }
    }

    private fun setupLiveControls() {
        rgMode.setOnCheckedChangeListener { _, _ ->
            saveQuickPrefs()
            pushLiveSettings()
        }
        cbRadioEffect.setOnCheckedChangeListener { _, _ ->
            saveQuickPrefs()
            pushLiveSettings()
        }
        cbDuckGame.setOnCheckedChangeListener { _, _ ->
            saveQuickPrefs()
            pushLiveSettings()
        }
    }

    private fun saveQuickPrefs() {
        prefs.edit()
            .putString("nickname", etNickname.text.toString().trim().ifEmpty { "لاعب" })
            .putString("room", etRoomCode.text.toString().trim())
            .putBoolean("toggle_mode", rbToggle.isChecked)
            .putBoolean("radio_effect", cbRadioEffect.isChecked)
            .putBoolean("duck_game", cbDuckGame.isChecked)
            .apply()
    }

    private fun pushLiveSettings() {
        if (!WalkieOverlayService.isRunning) return
        val updateIntent = Intent(this, WalkieOverlayService::class.java).apply {
            action = WalkieOverlayService.ACTION_UPDATE_SETTINGS
            putExtra(WalkieOverlayService.EXTRA_NICKNAME, etNickname.text.toString().trim().ifEmpty { "لاعب" })
            putExtra(WalkieOverlayService.EXTRA_TOGGLE_MODE, rbToggle.isChecked)
            putExtra(WalkieOverlayService.EXTRA_RADIO_EFFECT, cbRadioEffect.isChecked)
            putExtra(WalkieOverlayService.EXTRA_DUCK_GAME, cbDuckGame.isChecked)
            putExtra(WalkieOverlayService.EXTRA_NOISE_GATE, prefs.getBoolean("noise_gate", true))
            putExtra(WalkieOverlayService.EXTRA_EFFECTS, prefs.getBoolean("effects", true))
            putExtra(WalkieOverlayService.EXTRA_STATIC, prefs.getBoolean("static", true))
            putExtra(WalkieOverlayService.EXTRA_STATIC_VOL, prefs.getInt("static_vol_prog", 35) / 100f)
            putExtra(WalkieOverlayService.EXTRA_MIC_GAIN, (prefs.getInt("mic_vol_prog", 80) + 20) / 100f)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_SIZE_DP, prefs.getInt("size_prog", 22) + 52)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_ALPHA, (prefs.getInt("alpha_prog", 65) + 25) / 100f)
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

        saveQuickPrefs()
        saveRecentRoom(roomCode)

        val serviceIntent = Intent(this, WalkieOverlayService::class.java).apply {
            putExtra(WalkieOverlayService.EXTRA_ROOM_CODE, roomCode)
            putExtra(WalkieOverlayService.EXTRA_NICKNAME, nickname)
            putExtra(WalkieOverlayService.EXTRA_TOGGLE_MODE, rbToggle.isChecked)
            putExtra(WalkieOverlayService.EXTRA_RADIO_EFFECT, cbRadioEffect.isChecked)
            putExtra(WalkieOverlayService.EXTRA_DUCK_GAME, cbDuckGame.isChecked)
            putExtra(WalkieOverlayService.EXTRA_NOISE_GATE, prefs.getBoolean("noise_gate", true))
            putExtra(WalkieOverlayService.EXTRA_EFFECTS, prefs.getBoolean("effects", true))
            putExtra(WalkieOverlayService.EXTRA_STATIC, prefs.getBoolean("static", true))
            putExtra(WalkieOverlayService.EXTRA_STATIC_VOL, prefs.getInt("static_vol_prog", 35) / 100f)
            putExtra(WalkieOverlayService.EXTRA_MIC_GAIN, (prefs.getInt("mic_vol_prog", 80) + 20) / 100f)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_SIZE_DP, prefs.getInt("size_prog", 22) + 52)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_ALPHA, (prefs.getInt("alpha_prog", 65) + 25) / 100f)
            putExtra(WalkieOverlayService.EXTRA_ACCENT_COLOR, currentAccentColor)
        }

        val alreadyRunning = WalkieOverlayService.isRunning
        ContextCompat.startForegroundService(this, serviceIntent)
        if (!alreadyRunning) {
            updateConnectionUi(false, "جاري الاتصال...")
        }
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
