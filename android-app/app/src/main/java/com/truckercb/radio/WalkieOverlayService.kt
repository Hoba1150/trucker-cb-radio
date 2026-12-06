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
        const val EXTRA_CONNECTED = "connected"
        const val EXTRA_STATUS_TEXT = "status_text"

        @Volatile
        var isRunning: Boolean = false
        @Volatile
        var lastStatusText: String = "غير متصل"
        @Volatile
        var lastConnected: Boolean = false

        const val EXTRA_SERVER_URL = "server_url"
        const val EXTRA_ROOM_CODE = "room_code"
        const val EXTRA_NICKNAME = "nickname"
        const val EXTRA_TOGGLE_MODE = "toggle_mode"
        const val EXTRA_EFFECTS = "effects"
        const val EXTRA_STATIC = "static_noise"
        const val EXTRA_STATIC_VOL = "static_vol"
        const val EXTRA_MIC_GAIN = "mic_gain"
        const val EXTRA_RADIO_EFFECT = "radio_effect"
        const val EXTRA_OVERLAY_SIZE_DP = "overlay_size_dp"
        const val EXTRA_OVERLAY_ALPHA = "overlay_alpha"

        private const val CHANNEL_ID = "trucker_cb_channel"
        private const val NOTIF_ID = 1001
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: View
    private lateinit var layoutParams: WindowManager.LayoutParams

    private lateinit var btnPtt: LinearLayout
    private lateinit var tvPttIcon: TextView
    private lateinit var tvPttLabel: TextView
    private lateinit var tvOverlayStatus: TextView
    private lateinit var btnSwitchMode: TextView

    private lateinit var soundEngine: RadioSoundEngine
    private lateinit var voiceEngine: VoiceEngine

    private var isToggleMode = false
    private var isTransmitting = false
    private var isReceiving = false
    private var currentSpeaker = ""
    private var connectedPeers = 0
    private var isConnected = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        soundEngine = RadioSoundEngine()
        voiceEngine = VoiceEngine(this, this)
        createOverlayView()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val roomCode = intent?.getStringExtra(EXTRA_ROOM_CODE) ?: return START_NOT_STICKY
        val nickname = intent.getStringExtra(EXTRA_NICKNAME) ?: "سائق"

        isToggleMode = intent.getBooleanExtra(EXTRA_TOGGLE_MODE, false)
        soundEngine.effectsEnabled = intent.getBooleanExtra(EXTRA_EFFECTS, true)
        soundEngine.staticEnabled = intent.getBooleanExtra(EXTRA_STATIC, true)
        soundEngine.staticVolume = intent.getFloatExtra(EXTRA_STATIC_VOL, 0.35f)
        voiceEngine.micGain = intent.getFloatExtra(EXTRA_MIC_GAIN, 1.0f)
        voiceEngine.radioEffectEnabled = intent.getBooleanExtra(EXTRA_RADIO_EFFECT, true)

        val sizeDp = intent.getIntExtra(EXTRA_OVERLAY_SIZE_DP, 74).coerceIn(48, 120)
        val alpha = intent.getFloatExtra(EXTRA_OVERLAY_ALPHA, 0.90f).coerceIn(0.25f, 1.0f)
        applyOverlayAppearance(sizeDp, alpha)

        startForegroundCompat(roomCode)
        updateModeBadge()
        updateButtonVisuals()

        voiceEngine.connect(roomCode, nickname)
        return START_STICKY
    }

    private fun applyOverlayAppearance(sizeDp: Int, alpha: Float) {
        val density = resources.displayMetrics.density
        val px = (sizeDp * density).toInt()
        btnPtt.layoutParams = btnPtt.layoutParams.apply {
            width = px
            height = px
        }
        val scale = sizeDp / 74f
        tvPttIcon.textSize = (24f * scale).coerceIn(16f, 36f)
        tvPttLabel.textSize = (10f * scale).coerceIn(8f, 15f)
        overlayView.alpha = alpha
        windowManager.updateViewLayout(overlayView, layoutParams)
    }

    private fun startForegroundCompat(roomCode: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Mic Game",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Mic Game • قناة $roomCode")
            .setContentText("المايك العائم يعمل في الخلفية")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()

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

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun createOverlayView() {
        overlayView = LayoutInflater.from(this).inflate(R.layout.overlay_walkie, null)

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
            x = 40
            y = 180
        }

        btnPtt = overlayView.findViewById(R.id.btnPtt)
        tvPttIcon = overlayView.findViewById(R.id.tvPttIcon)
        tvPttLabel = overlayView.findViewById(R.id.tvPttLabel)
        tvOverlayStatus = overlayView.findViewById(R.id.tvOverlayStatus)
        btnSwitchMode = overlayView.findViewById(R.id.btnSwitchMode)

        val dragBar = overlayView.findViewById<View>(R.id.dragBar)
        val btnClose = overlayView.findViewById<View>(R.id.btnOverlayClose)

        // Dragging via top pill only so thumb never slips during PTT hold
        var initX = 0
        var initY = 0
        var initTouchX = 0f
        var initTouchY = 0f

        dragBar.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = layoutParams.x
                    initY = layoutParams.y
                    initTouchX = event.rawX
                    initTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    layoutParams.x = initX + (event.rawX - initTouchX).toInt()
                    layoutParams.y = initY + (event.rawY - initTouchY).toInt()
                    windowManager.updateViewLayout(overlayView, layoutParams)
                    true
                }
                else -> false
            }
        }

        btnSwitchMode.setOnClickListener {
            if (isTransmitting) setTransmitting(false)
            isToggleMode = !isToggleMode
            updateModeBadge()
            updateButtonVisuals()
        }

        btnClose.setOnClickListener {
            stopSelf()
        }

        // PTT / Toggle button touch handler
        btnPtt.setOnTouchListener { _, event ->
            if (isToggleMode) {
                if (event.action == MotionEvent.ACTION_UP) {
                    setTransmitting(!isTransmitting)
                }
            } else {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> setTransmitting(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> setTransmitting(false)
                }
            }
            true
        }

        windowManager.addView(overlayView, layoutParams)
    }

    private fun setTransmitting(active: Boolean) {
        if (isTransmitting == active) return
        isTransmitting = active
        voiceEngine.setTransmitting(active)

        if (active) {
            soundEngine.playMicOpen()
            soundEngine.setStaticActive(true)
        } else {
            soundEngine.setStaticActive(isReceiving)
            soundEngine.playMicClose()
        }
        updateButtonVisuals()
    }

    private fun updateModeBadge() {
        btnSwitchMode.text = if (isToggleMode) "LOCK" else "PTT"
    }

    private fun updateButtonVisuals() {
        mainHandler.post {
            tvOverlayStatus.text = if (isConnected) "CB • ${connectedPeers + 1}" else "..."
            when {
                isTransmitting -> {
                    btnPtt.setBackgroundResource(R.drawable.bg_ptt_tx)
                    tvPttIcon.text = "📡"
                    tvPttLabel.text = if (isToggleMode) "مفتوح" else "تتكلم"
                }
                isReceiving -> {
                    btnPtt.background = createSpeakerDrawable(currentSpeaker)
                    tvPttIcon.text = "🔊"
                    tvPttLabel.text = currentSpeaker.ifEmpty { "استقبال" }
                }
                else -> {
                    btnPtt.setBackgroundResource(R.drawable.bg_ptt_idle)
                    tvPttIcon.text = "🎙"
                    tvPttLabel.text = if (isToggleMode) "فتح" else "تحدث"
                }
            }
        }
    }

    private fun createSpeakerDrawable(name: String): GradientDrawable {
        val palette = intArrayOf(
            Color.parseColor("#00E5FF"), // Cyan
            Color.parseColor("#FFD600"), // Gold
            Color.parseColor("#FF4081"), // Pink
            Color.parseColor("#E040FB"), // Purple
            Color.parseColor("#76FF03"), // Lime
            Color.parseColor("#FF6D00")  // Deep Orange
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
    }

    override fun onRemoteTalking(peerName: String, talking: Boolean) {
        val wasReceiving = isReceiving
        isReceiving = talking
        currentSpeaker = peerName

        if (!wasReceiving && talking) {
            soundEngine.playMicOpen()
            soundEngine.setStaticActive(true)
        } else if (wasReceiving && !talking) {
            soundEngine.setStaticActive(isTransmitting)
            soundEngine.playMicClose()
        }
        updateButtonVisuals()
    }

    override fun onError(message: String) {
        mainHandler.post {
            Toast.makeText(this, "خطأ: $message", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        lastConnected = false
        lastStatusText = "غير متصل"
        sendBroadcast(Intent(ACTION_STATE_CHANGED).apply {
            setPackage(packageName)
            putExtra(EXTRA_CONNECTED, false)
            putExtra(EXTRA_STATUS_TEXT, "غير متصل")
        })
        if (::overlayView.isInitialized && overlayView.isAttachedToWindow) {
            windowManager.removeView(overlayView)
        }
        voiceEngine.release()
        soundEngine.release()
    }
}
