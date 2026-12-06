package com.truckercb.radio

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat

class WalkieOverlayService : Service(), VoiceEngine.Listener {

    companion object {
        const val ACTION_STATE_CHANGED = "com.truckercb.radio.STATE_CHANGED"
        const val ACTION_UPDATE_SETTINGS = "com.truckercb.radio.UPDATE_SETTINGS"
        const val ACTION_TOGGLE_MIC = "com.truckercb.radio.TOGGLE_MIC"
        const val ACTION_STOP_SERVICE = "com.truckercb.radio.STOP_SERVICE"
        const val EXTRA_CONNECTED = "connected"
        const val EXTRA_STATUS_TEXT = "status_text"

        @Volatile
        var isRunning: Boolean = false
        @Volatile
        var lastStatusText: String = "غير متصل"
        @Volatile
        var lastConnected: Boolean = false

        const val EXTRA_ROOM_CODE = "room_code"
        const val EXTRA_NICKNAME = "nickname"
        const val EXTRA_TOGGLE_MODE = "toggle_mode"
        const val EXTRA_EFFECTS = "effects"
        const val EXTRA_STATIC = "static_noise"
        const val EXTRA_STATIC_VOL = "static_vol"
        const val EXTRA_MIC_GAIN = "mic_gain"
        const val EXTRA_RADIO_EFFECT = "radio_effect"
        const val EXTRA_DUCK_GAME = "duck_game"
        const val EXTRA_NOISE_GATE = "noise_gate"
        const val EXTRA_OVERLAY_SIZE_DP = "overlay_size_dp"
        const val EXTRA_OVERLAY_ALPHA = "overlay_alpha"
        const val EXTRA_ACCENT_COLOR = "accent_color"

        private const val CHANNEL_ID = "trucker_cb_channel"
        private const val NOTIF_ID = 1001
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("trucker_cb_prefs", MODE_PRIVATE) }
    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private lateinit var layoutParams: WindowManager.LayoutParams

    private var btnPtt: LinearLayout? = null
    private var tvPttIcon: TextView? = null
    private var tvPttLabel: TextView? = null
    private var tvOverlayStatus: TextView? = null

    private lateinit var soundEngine: RadioSoundEngine
    private lateinit var voiceEngine: VoiceEngine
    private var wakeLock: PowerManager.WakeLock? = null

    private var currentRoomCode = ""
    private var currentNickname = ""
    private var isToggleMode = false
    private var isTransmitting = false
    private var isReceiving = false
    private var currentSpeaker = ""
    private var connectedPeers = 0
    private var isConnected = false
    private var accentColor: Int = Color.parseColor("#FF9800")

    @Volatile
    private var isDestroying = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        soundEngine = RadioSoundEngine()
        voiceEngine = VoiceEngine(this, this)
        acquireWakeLock()
        if (Settings.canDrawOverlays(this)) {
            createOverlayView()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY

        if (intent.action == ACTION_TOGGLE_MIC) {
            setTransmitting(!isTransmitting)
            if (currentRoomCode.isNotEmpty()) {
                updateNotification()
            }
            return START_NOT_STICKY
        }

        if (intent.action == ACTION_STOP_SERVICE) {
            isDestroying = true
            stopSelf()
            return START_NOT_STICKY
        }

        if (overlayView == null && Settings.canDrawOverlays(this)) {
            createOverlayView()
        }

        applySettingsFromIntent(intent)

        if (intent.action == ACTION_UPDATE_SETTINGS) {
            intent.getStringExtra(EXTRA_NICKNAME)?.let {
                currentNickname = it
                voiceEngine.updateNickname(it)
            }
            return START_NOT_STICKY
        }

        val roomCode = intent.getStringExtra(EXTRA_ROOM_CODE) ?: return START_NOT_STICKY
        val nickname = intent.getStringExtra(EXTRA_NICKNAME) ?: "لاعب"

        val wasEmptyRoom = currentRoomCode.isEmpty()
        if (currentRoomCode == roomCode && (isConnected || lastStatusText == "جاري الاتصال...")) {
            if (currentNickname != nickname) {
                currentNickname = nickname
                voiceEngine.updateNickname(nickname)
            }
        } else {
            currentRoomCode = roomCode
            currentNickname = nickname
            voiceEngine.connect(roomCode, nickname)
        }
        if (wasEmptyRoom) {
            startForegroundCompat()
        } else {
            updateNotification()
        }
        return START_NOT_STICKY
    }

    private fun applySettingsFromIntent(intent: Intent) {
        if (intent.hasExtra(EXTRA_TOGGLE_MODE)) {
            val newToggle = intent.getBooleanExtra(EXTRA_TOGGLE_MODE, false)
            if (newToggle != isToggleMode && isTransmitting) {
                setTransmitting(false)
            }
            isToggleMode = newToggle
        }
        if (intent.hasExtra(EXTRA_EFFECTS)) {
            soundEngine.effectsEnabled = intent.getBooleanExtra(EXTRA_EFFECTS, true)
        }
        if (intent.hasExtra(EXTRA_STATIC)) {
            soundEngine.staticEnabled = intent.getBooleanExtra(EXTRA_STATIC, true)
            soundEngine.setStaticActive(isReceiving && !isTransmitting)
        }
        if (intent.hasExtra(EXTRA_STATIC_VOL)) {
            soundEngine.staticVolume = intent.getFloatExtra(EXTRA_STATIC_VOL, 0.35f)
        }
        if (intent.hasExtra(EXTRA_MIC_GAIN)) {
            voiceEngine.micGain = intent.getFloatExtra(EXTRA_MIC_GAIN, 1.0f)
        }
        if (intent.hasExtra(EXTRA_RADIO_EFFECT)) {
            voiceEngine.radioEffectEnabled = intent.getBooleanExtra(EXTRA_RADIO_EFFECT, true)
        }
        if (intent.hasExtra(EXTRA_DUCK_GAME)) {
            voiceEngine.duckGameAudio = intent.getBooleanExtra(EXTRA_DUCK_GAME, true)
        }
        if (intent.hasExtra(EXTRA_NOISE_GATE)) {
            voiceEngine.strongNoiseGate = intent.getBooleanExtra(EXTRA_NOISE_GATE, true)
        }
        if (intent.hasExtra(EXTRA_ACCENT_COLOR)) {
            accentColor = intent.getIntExtra(EXTRA_ACCENT_COLOR, Color.parseColor("#FF9800"))
        }

        val sizeDp = intent.getIntExtra(EXTRA_OVERLAY_SIZE_DP, 74).coerceIn(48, 120)
        val alpha = intent.getFloatExtra(EXTRA_OVERLAY_ALPHA, 0.90f).coerceIn(0.25f, 1.0f)
        applyOverlayAppearance(sizeDp, alpha)
        updateButtonVisuals()
    }

    private fun applyOverlayAppearance(sizeDp: Int, alpha: Float) {
        val ov = overlayView ?: return
        val ptt = btnPtt ?: return
        val density = resources.displayMetrics.density
        val px = (sizeDp * density).toInt()
        ptt.layoutParams = ptt.layoutParams.apply {
            width = px
            height = px
        }
        val scale = sizeDp / 74f
        tvPttIcon?.textSize = (22f * scale).coerceIn(15f, 34f)
        tvPttLabel?.textSize = (10f * scale).coerceIn(8f, 14f)
        tvOverlayStatus?.textSize = (9f * scale).coerceIn(7f, 12f)
        ov.alpha = alpha
        if (ov.isAttachedToWindow) {
            windowManager.updateViewLayout(ov, layoutParams)
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MicGame::RadioLock").apply {
                acquire()
            }
        } catch (_: Throwable) {
        }
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "mic_game_silent",
                "Mic Game",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, WalkieOverlayService::class.java).apply { action = ACTION_STOP_SERVICE },
            PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, "mic_game_silent")
            .setContentTitle("Mic Game • $currentRoomCode")
            .setContentText("متصل: ${connectedPeers + 1}")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openAppIntent)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSilent(true)
            .setShowWhen(false)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "فصل", stopIntent)

        if (overlayView == null) {
            val toggleMicIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, WalkieOverlayService::class.java).apply { action = ACTION_TOGGLE_MIC },
                PendingIntent.FLAG_IMMUTABLE
            )
            val micLabel = if (isTransmitting) "إيقاف المايك" else "فتح المايك"
            builder.addAction(android.R.drawable.ic_btn_speak_now, micLabel, toggleMicIntent)
        }

        return builder.build()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification() {
        if (isDestroying) return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun createOverlayView() {
        val ov = LayoutInflater.from(this).inflate(R.layout.overlay_walkie, null)
        overlayView = ov

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("overlay_x", 40)
            y = prefs.getInt("overlay_y", 180)
        }

        val ptt = ov.findViewById<LinearLayout>(R.id.btnPtt)
        btnPtt = ptt
        tvPttIcon = ov.findViewById(R.id.tvPttIcon)
        tvPttLabel = ov.findViewById(R.id.tvPttLabel)
        tvOverlayStatus = ov.findViewById(R.id.tvOverlayStatus)

        val btnClose = ov.findViewById<View>(R.id.btnOverlayClose)
        btnClose.setOnClickListener {
            isDestroying = true
            stopSelf()
        }

        val dragSlopPx = 10f * resources.displayMetrics.density
        var pttInitX = 0
        var pttInitY = 0
        var pttTouchX = 0f
        var pttTouchY = 0f
        var pttDragging = false

        ptt.setOnTouchListener { v, event ->
            v.parent?.requestDisallowInterceptTouchEvent(true)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pttInitX = layoutParams.x
                    pttInitY = layoutParams.y
                    pttTouchX = event.rawX
                    pttTouchY = event.rawY
                    pttDragging = false
                    if (!isToggleMode) {
                        setTransmitting(true)
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - pttTouchX
                    val dy = event.rawY - pttTouchY
                    if (!pttDragging && (dx * dx + dy * dy) > (dragSlopPx * dragSlopPx)) {
                        pttDragging = true
                    }
                    if (pttDragging) {
                        layoutParams.x = pttInitX + dx.toInt()
                        layoutParams.y = pttInitY + dy.toInt()
                        windowManager.updateViewLayout(ov, layoutParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                MotionEvent.ACTION_OUTSIDE -> {
                    if (pttDragging) {
                        prefs.edit().putInt("overlay_x", layoutParams.x).putInt("overlay_y", layoutParams.y).apply()
                    }
                    if (isToggleMode) {
                        if (!pttDragging && event.actionMasked == MotionEvent.ACTION_UP) {
                            setTransmitting(!isTransmitting)
                        }
                    } else {
                        setTransmitting(false)
                    }
                    pttDragging = false
                    true
                }

                else -> false
            }
        }

        windowManager.addView(ov, layoutParams)
    }

    private fun setTransmitting(active: Boolean) {
        if (isTransmitting == active) return
        isTransmitting = active
        voiceEngine.setTransmitting(active)

        if (active) {
            soundEngine.setStaticActive(false)
            soundEngine.playMicOpen()
        } else {
            soundEngine.setStaticActive(isReceiving)
            soundEngine.playMicClose()
        }
        updateButtonVisuals()
    }

    private fun updateButtonVisuals() {
        mainHandler.post {
            tvOverlayStatus?.text = if (isConnected) "${connectedPeers + 1}" else "..."
            when {
                isTransmitting -> {
                    btnPtt?.setBackgroundResource(R.drawable.bg_ptt_tx)
                    tvPttIcon?.text = "📡"
                    tvPttLabel?.text = if (isToggleMode) "مفتوح" else "تتكلم"
                }
                isReceiving -> {
                    btnPtt?.background = createSpeakerDrawable(currentSpeaker)
                    tvPttIcon?.text = "🔊"
                    tvPttLabel?.text = currentSpeaker.ifEmpty { "..." }
                }
                else -> {
                    val strokePx = (3f * resources.displayMetrics.density).toInt()
                    btnPtt?.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#CC1E2229"))
                        setStroke(strokePx, accentColor)
                    }
                    tvPttIcon?.text = "🎙"
                    tvPttLabel?.text = if (isToggleMode) "فتح" else "تحدث"
                }
            }
        }
    }

    private fun createSpeakerDrawable(name: String): GradientDrawable {
        val palette = intArrayOf(
            Color.parseColor("#00E5FF"),
            Color.parseColor("#FFD600"),
            Color.parseColor("#FF4081"),
            Color.parseColor("#E040FB"),
            Color.parseColor("#76FF03"),
            Color.parseColor("#FF6D00")
        )
        val strokeColor = palette[kotlin.math.abs(name.hashCode()) % palette.size]
        val fillColor = Color.argb(
            230,
            (Color.red(strokeColor) * 0.25f).toInt(),
            (Color.green(strokeColor) * 0.25f).toInt(),
            (Color.blue(strokeColor) * 0.25f).toInt()
        )
        val strokePx = (3f * resources.displayMetrics.density).toInt()
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            setStroke(strokePx, strokeColor)
        }
    }

    override fun onConnectionState(connected: Boolean, peerCount: Int, statusText: String) {
        if (isDestroying) return
        isConnected = connected
        connectedPeers = peerCount
        lastConnected = connected
        lastStatusText = statusText
        sendBroadcast(Intent(ACTION_STATE_CHANGED).apply {
            setPackage(packageName)
            putExtra(EXTRA_CONNECTED, connected)
            putExtra(EXTRA_STATUS_TEXT, statusText)
        })
        updateButtonVisuals()
        if (currentRoomCode.isNotEmpty() && !isDestroying) {
            updateNotification()
        }
    }

    override fun onRemoteTalking(peerName: String, talking: Boolean) {
        if (isDestroying) return
        val wasReceiving = isReceiving
        isReceiving = talking
        currentSpeaker = peerName

        if (!wasReceiving && talking) {
            soundEngine.playMicOpen()
            if (!isTransmitting) soundEngine.setStaticActive(true)
        } else if (wasReceiving && !talking) {
            soundEngine.setStaticActive(false)
            soundEngine.playMicClose()
        }
        updateButtonVisuals()
    }

    override fun onError(message: String) {
        if (isDestroying) return
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        isDestroying = true
        super.onTaskRemoved(rootIntent)
        stopSelf()
    }

    override fun onDestroy() {
        isDestroying = true
        isRunning = false
        lastConnected = false
        lastStatusText = "غير متصل"
        super.onDestroy()

        sendBroadcast(Intent(ACTION_STATE_CHANGED).apply {
            setPackage(packageName)
            putExtra(EXTRA_CONNECTED, false)
            putExtra(EXTRA_STATUS_TEXT, "غير متصل")
        })

        overlayView?.let {
            if (it.isAttachedToWindow) {
                windowManager.removeView(it)
            }
        }
        overlayView = null

        voiceEngine.release()
        soundEngine.release()

        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        }

        // Remove foreground state and cancel any notifications AFTER voiceEngine.release()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.cancel(NOTIF_ID)
            nm.cancelAll()
        } catch (_: Throwable) {
        }
    }
}
