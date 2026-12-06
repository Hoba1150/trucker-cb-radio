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
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.random.Random

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("trucker_cb_prefs", MODE_PRIVATE) }

    private lateinit var etNickname: EditText
    private lateinit var etRoomCode: EditText
    private lateinit var etServerUrl: EditText
    private lateinit var rbToggle: RadioButton
    private lateinit var cbEffects: CheckBox
    private lateinit var cbStatic: CheckBox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etNickname = findViewById(R.id.etNickname)
        etRoomCode = findViewById(R.id.etRoomCode)
        etServerUrl = findViewById(R.id.etServerUrl)
        rbToggle = findViewById(R.id.rbToggle)
        cbEffects = findViewById(R.id.cbEffects)
        cbStatic = findViewById(R.id.cbStatic)

        etNickname.setText(prefs.getString("nickname", "سائق 1"))
        etRoomCode.setText(prefs.getString("room", "4829"))
        etServerUrl.setText(prefs.getString("server_url", "ws://192.168.1.10:8080"))
        rbToggle.isChecked = prefs.getBoolean("toggle_mode", false)
        cbEffects.isChecked = prefs.getBoolean("effects", true)
        cbStatic.isChecked = prefs.getBoolean("static", true)

        AppUpdater(this).checkForUpdates(etServerUrl.text.toString())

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
        val serverUrl = etServerUrl.text.toString().trim()

        if (roomCode.isEmpty() || serverUrl.isEmpty()) {
            Toast.makeText(this, "أدخل كود القناة ورابط السيرفر", Toast.LENGTH_SHORT).show()
            return
        }

        prefs.edit()
            .putString("nickname", nickname)
            .putString("room", roomCode)
            .putString("server_url", serverUrl)
            .putBoolean("toggle_mode", rbToggle.isChecked)
            .putBoolean("effects", cbEffects.isChecked)
            .putBoolean("static", cbStatic.isChecked)
            .apply()

        val serviceIntent = Intent(this, WalkieOverlayService::class.java).apply {
            putExtra(WalkieOverlayService.EXTRA_SERVER_URL, serverUrl)
            putExtra(WalkieOverlayService.EXTRA_ROOM_CODE, roomCode)
            putExtra(WalkieOverlayService.EXTRA_NICKNAME, nickname)
            putExtra(WalkieOverlayService.EXTRA_TOGGLE_MODE, rbToggle.isChecked)
            putExtra(WalkieOverlayService.EXTRA_EFFECTS, cbEffects.isChecked)
            putExtra(WalkieOverlayService.EXTRA_STATIC, cbStatic.isChecked)
        }

        ContextCompat.startForegroundService(this, serviceIntent)
        // Minimize app so user can jump straight into Truckers of Europe 3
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
