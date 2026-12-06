package com.truckercb.radio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.random.Random

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("trucker_cb_prefs", MODE_PRIVATE) }

    private lateinit var etNickname: EditText
    private lateinit var etRoomCode: EditText
    private lateinit var rbToggle: RadioButton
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etNickname = findViewById(R.id.etNickname)
        etRoomCode = findViewById(R.id.etRoomCode)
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

        etNickname.setText(prefs.getString("nickname", "سائق 1"))
        etRoomCode.setText(prefs.getString("room", "4829"))

        val remoteSubtitle = prefs.getString("remote_subtitle", "").orEmpty()
        if (remoteSubtitle.isNotBlank()) {
            findViewById<TextView>(R.id.tvSubtitle).text = remoteSubtitle
        }
        rbToggle.isChecked = prefs.getBoolean("toggle_mode", false)
        cbRadioEffect.isChecked = prefs.getBoolean("radio_effect", true)
        cbEffects.isChecked = prefs.getBoolean("effects", true)
        cbStatic.isChecked = prefs.getBoolean("static", true)

        sbMicVolume.progress = prefs.getInt("mic_vol_prog", 80) // 20..200%
        sbStaticVolume.progress = prefs.getInt("static_vol_prog", 35) // 0..100%
        sbOverlaySize.progress = prefs.getInt("size_prog", 22) // 52..110dp
        sbOverlayAlpha.progress = prefs.getInt("alpha_prog", 65) // 25..100%

        setupSeekBars()
        AppUpdater(this).checkForUpdates()

        findViewById<Button>(R.id.btnGenerateRoom).setOnClickListener {
            val code = Random.nextInt(1000, 9999).toString()
            etRoomCode.setText(code)
        }

        findViewById<Button>(R.id.btnStartRadio).setOnClickListener {
            startRadioIfPermitted()
        }

        findViewById<Button>(R.id.btnStopRadio).setOnClickListener {
            stopService(Intent(this, WalkieOverlayService::class.java))
            Toast.makeText(this, "تم إيقاف اللاسلكي", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupSeekBars() {
        fun refreshLabels() {
            tvMicVolume.text = "مستوى صوت المايك: ${sbMicVolume.progress + 20}%"
            tvStaticVolume.text = "مستوى صوت التشويش: ${sbStaticVolume.progress}%"
            tvOverlaySize.text = "حجم الزر العائم: ${sbOverlaySize.progress + 52}"
            tvOverlayAlpha.text = "شفافية الزر العائم: ${sbOverlayAlpha.progress + 25}%"
        }
        refreshLabels()

        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                refreshLabels()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

        sbMicVolume.setOnSeekBarChangeListener(listener)
        sbStaticVolume.setOnSeekBarChangeListener(listener)
        sbOverlaySize.setOnSeekBarChangeListener(listener)
        sbOverlayAlpha.setOnSeekBarChangeListener(listener)
    }

    private fun startRadioIfPermitted() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "من فضلك فعّل إذن الظهور فوق التطبيقات الأخرى",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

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

        val nickname = etNickname.text.toString().trim().ifEmpty { "سائق" }
        val roomCode = etRoomCode.text.toString().trim().uppercase()

        if (roomCode.isEmpty()) {
            Toast.makeText(this, "أدخل كود القناة", Toast.LENGTH_SHORT).show()
            return
        }

        val micGain = (sbMicVolume.progress + 20) / 100f
        val staticVol = sbStaticVolume.progress / 100f
        val sizeDp = sbOverlaySize.progress + 52
        val alpha = (sbOverlayAlpha.progress + 25) / 100f

        prefs.edit()
            .putString("nickname", nickname)
            .putString("room", roomCode)
            .putBoolean("toggle_mode", rbToggle.isChecked)
            .putBoolean("radio_effect", cbRadioEffect.isChecked)
            .putBoolean("effects", cbEffects.isChecked)
            .putBoolean("static", cbStatic.isChecked)
            .putInt("mic_vol_prog", sbMicVolume.progress)
            .putInt("static_vol_prog", sbStaticVolume.progress)
            .putInt("size_prog", sbOverlaySize.progress)
            .putInt("alpha_prog", sbOverlayAlpha.progress)
            .apply()

        val serviceIntent = Intent(this, WalkieOverlayService::class.java).apply {
            putExtra(WalkieOverlayService.EXTRA_ROOM_CODE, roomCode)
            putExtra(WalkieOverlayService.EXTRA_NICKNAME, nickname)
            putExtra(WalkieOverlayService.EXTRA_TOGGLE_MODE, rbToggle.isChecked)
            putExtra(WalkieOverlayService.EXTRA_RADIO_EFFECT, cbRadioEffect.isChecked)
            putExtra(WalkieOverlayService.EXTRA_EFFECTS, cbEffects.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC, cbStatic.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC_VOL, staticVol)
            putExtra(WalkieOverlayService.EXTRA_MIC_GAIN, micGain)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_SIZE_DP, sizeDp)
            putExtra(WalkieOverlayService.EXTRA_OVERLAY_ALPHA, alpha)
        }

        ContextCompat.startForegroundService(this, serviceIntent)
        moveTaskToBack(true)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            startRadioIfPermitted()
        }
    }
}
