package com.truckercb.radio

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class WalkieOverlayService : Service(), VoiceEngine.Listener {

    companion object {
        const val ACTION_STATE_CHANGED = "com.truckercb.radio.STATE_CHANGED"
        const val ACTION_UPDATE_SETTINGS = "com.truckercb.radio.UPDATE_SETTINGS"
        const val ACTION_RELOAD_CUSTOM_SOUNDS = "com.truckercb.radio.RELOAD_SOUNDS"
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
        const val EXTRA_ROOM_PIN = "room_pin"
        const val EXTRA_NICKNAME = "nickname"
        const val EXTRA_MIC_MODE = "mic_mode" // 0=PTT, 1=Toggle, 2=VOX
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

        private const val NOTIF_ID = 1001
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(AppConfigStore.PREFS_NAME, MODE_PRIVATE) }
    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private lateinit var layoutParams: WindowManager.LayoutParams

    private var btnPtt: LinearLayout? = null
    private var audioWaveView: AudioWaveView? = null
    private var tvPttIcon: TextView? = null
    private var tvPttLabel: TextView? = null
    private var tvOverlayStatus: TextView? = null
    private var btnPeersToggle: TextView? = null
    private var btnEmojiToggle: TextView? = null
    private var btnPingRadial: TextView? = null

    private var emojiPopupView: View? = null
    private var emojiAutoDismissRunnable: Runnable? = null
    private var emojiExpiresAtMs: Long = 0L

    private var peersPopupView: View? = null
    private var peersAutoDismissRunnable: Runnable? = null
    private var peersExpiresAtMs: Long = 0L

    private var radialMenuView: View? = null
    private var radialCenterTooltip: TextView? = null
    private var radialAutoDismissRunnable: Runnable? = null
    private var radialExpiresAtMs: Long = 0L

    private val activeBanners = mutableListOf<View>()
    private var bannerDismissRunnable: Runnable? = null
    private var bannerExpiresAtMs: Long = 0L

    private val expirySweepRunnable = object : Runnable {
        override fun run() {
            sweepExpiredOverlays()
            if (emojiPopupView != null || peersPopupView != null || radialMenuView != null || activeBanners.isNotEmpty()) {
                mainHandler.postDelayed(this, 750L)
            }
        }
    }

    private lateinit var soundEngine: RadioSoundEngine
    private lateinit var voiceEngine: VoiceEngine
    private var wakeLock: PowerManager.WakeLock? = null

    private var currentRoomCode = ""
    private var currentRoomPin = ""
    private var currentNickname = ""
    private var micMode = 0 // 0=PTT, 1=Toggle, 2=VOX
    private var isTransmitting = false
    private var isVoxTransmitting = false
    private var isReceiving = false
    private var isCallPaused = false
    private var currentSpeaker = ""
    private var connectedPeers = 0
    private var isConnected = false
    private var accentColor: Int = Color.parseColor("#FF9800")

    private var activeAlerts: List<AppConfigStore.AlertItem> = emptyList()

    private val emojiList = listOf(
        "👍", "😂", "🔥", "👏", "🫡", "❤️", "😎", "🤣",
        "💪", "👌", "🥳", "😮", "😭", "😡", "🙏", "🎮"
    )

    @Volatile
    private var isDestroying = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        soundEngine = RadioSoundEngine(this)
        voiceEngine = VoiceEngine(this, this)
        activeAlerts = AppConfigStore.loadAlerts(this)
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

        if (intent.action == ACTION_RELOAD_CUSTOM_SOUNDS) {
            soundEngine.reloadCustomSounds()
            activeAlerts = AppConfigStore.loadAlerts(this)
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
        val roomPin = intent.getStringExtra(EXTRA_ROOM_PIN) ?: ""
        val nickname = intent.getStringExtra(EXTRA_NICKNAME) ?: "لاعب"

        val wasEmptyRoom = currentRoomCode.isEmpty()
        if (currentRoomCode == roomCode && currentRoomPin == roomPin && (isConnected || lastStatusText == "جاري الاتصال...")) {
            if (currentNickname != nickname) {
                currentNickname = nickname
                voiceEngine.updateNickname(nickname)
            }
        } else {
            currentRoomCode = roomCode
            currentRoomPin = roomPin
            currentNickname = nickname
            voiceEngine.connect(roomCode, nickname, roomPin)
        }
        if (wasEmptyRoom) {
            startForegroundCompat()
        } else {
            updateNotification()
        }
        return START_NOT_STICKY
    }

    private fun applySettingsFromIntent(intent: Intent) {
        if (intent.hasExtra(EXTRA_MIC_MODE)) {
            val newMode = intent.getIntExtra(EXTRA_MIC_MODE, 0).coerceIn(0, 2)
            if (newMode != micMode && isTransmitting) {
                setTransmitting(false)
            }
            micMode = newMode
            voiceEngine.updateVoxEnabled(micMode == 2)
        } else if (intent.hasExtra(EXTRA_TOGGLE_MODE)) {
            val newToggle = intent.getBooleanExtra(EXTRA_TOGGLE_MODE, false)
            val newMode = if (newToggle) 1 else 0
            if (newMode != micMode && isTransmitting) {
                setTransmitting(false)
            }
            micMode = newMode
            voiceEngine.updateVoxEnabled(false)
        }

        if (intent.hasExtra(EXTRA_EFFECTS)) {
            soundEngine.effectsEnabled = intent.getBooleanExtra(EXTRA_EFFECTS, true)
        }
        if (intent.hasExtra(EXTRA_STATIC)) {
            soundEngine.staticEnabled = intent.getBooleanExtra(EXTRA_STATIC, true)
            soundEngine.setStaticActive(isReceiving && !isTransmitting && !isVoxTransmitting)
        }
        if (intent.hasExtra(EXTRA_STATIC_VOL)) {
            soundEngine.staticVolume = intent.getFloatExtra(EXTRA_STATIC_VOL, 0.35f)
        }
        if (intent.hasExtra(EXTRA_MIC_GAIN)) {
            voiceEngine.micGain = intent.getFloatExtra(EXTRA_MIC_GAIN, 1.0f)
        }
        if (intent.hasExtra(EXTRA_RADIO_EFFECT)) {
            voiceEngine.radioEffectEnabled = intent.getBooleanExtra(EXTRA_RADIO_EFFECT, false)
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

        if (intent.hasExtra(EXTRA_OVERLAY_SIZE_DP) || intent.hasExtra(EXTRA_OVERLAY_ALPHA)) {
            val sizeDp = intent.getIntExtra(EXTRA_OVERLAY_SIZE_DP, 74).coerceIn(48, 120)
            val alpha = intent.getFloatExtra(EXTRA_OVERLAY_ALPHA, 0.90f).coerceIn(0.25f, 1.0f)
            applyOverlayAppearance(sizeDp, alpha)
        }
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
        val wavePx = ((sizeDp + 24) * density).toInt()
        audioWaveView?.layoutParams = audioWaveView?.layoutParams?.apply {
            width = wavePx
            height = wavePx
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

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    /**
     * Reliably removes transient overlay views across ALL Android OEM WindowManagers
     * (MIUI, HyperOS, ColorOS, FuntouchOS, OneUI, Android 7-15) with animation clear & fallback retry.
     */
    private fun removeOverlayViewSafely(view: View?) {
        if (view == null) return
        val doRemove = {
            try {
                view.clearAnimation()
                view.animate().cancel()
            } catch (_: Throwable) {
            }
            view.visibility = View.GONE
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: Throwable) {
                try {
                    windowManager.removeView(view)
                } catch (_: Throwable) {
                }
            }
            if (view.isAttachedToWindow) {
                mainHandler.postDelayed({
                    try {
                        if (view.isAttachedToWindow) {
                            windowManager.removeViewImmediate(view)
                        }
                    } catch (_: Throwable) {
                        try {
                            windowManager.removeView(view)
                        } catch (_: Throwable) {
                        }
                    }
                }, 60L)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            doRemove()
        } else {
            mainHandler.post { doRemove() }
        }
    }

    private fun scheduleExpirySweeper() {
        mainHandler.removeCallbacks(expirySweepRunnable)
        mainHandler.postDelayed(expirySweepRunnable, 750L)
    }

    private fun sweepExpiredOverlays() {
        val now = SystemClock.elapsedRealtime()
        if (emojiPopupView != null && emojiExpiresAtMs in 1..now) {
            dismissEmojiPopup()
        }
        if (peersPopupView != null && peersExpiresAtMs in 1..now) {
            dismissPeersPopup()
        }
        if (radialMenuView != null && radialExpiresAtMs in 1..now) {
            dismissRadialMenu()
        }
        if (activeBanners.isNotEmpty() && bannerExpiresAtMs in 1..now) {
            dismissAllBanners()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        dismissEmojiPopup()
        dismissPeersPopup()
        dismissRadialMenu()
        dismissAllBanners()
        mainHandler.removeCallbacks(expirySweepRunnable)
        val ov = overlayView ?: return
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        layoutParams.x = layoutParams.x.coerceIn(0, (screenW - ov.width).coerceAtLeast(0))
        layoutParams.y = layoutParams.y.coerceIn(0, (screenH - ov.height).coerceAtLeast(0))
        if (ov.isAttachedToWindow) {
            try {
                windowManager.updateViewLayout(ov, layoutParams)
            } catch (_: Throwable) {
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun createOverlayView() {
        val ov = LayoutInflater.from(this).inflate(R.layout.overlay_walkie, null)
        overlayView = ov

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("overlay_x", 40)
            y = prefs.getInt("overlay_y", 180)
        }

        val ptt = ov.findViewById<LinearLayout>(R.id.btnPtt)
        btnPtt = ptt
        audioWaveView = ov.findViewById(R.id.audioWaveView)
        tvPttIcon = ov.findViewById(R.id.tvPttIcon)
        tvPttLabel = ov.findViewById(R.id.tvPttLabel)
        tvOverlayStatus = ov.findViewById(R.id.tvOverlayStatus)
        btnPeersToggle = ov.findViewById(R.id.btnPeersToggle)
        btnEmojiToggle = ov.findViewById(R.id.btnEmojiToggle)
        btnPingRadial = ov.findViewById(R.id.btnPingRadial)

        val togglePeersAction = View.OnClickListener {
            dismissEmojiPopup()
            dismissRadialMenu()
            if (peersPopupView != null) {
                dismissPeersPopup()
            } else {
                showPeersPopup()
            }
        }
        btnPeersToggle?.setOnClickListener(togglePeersAction)
        tvOverlayStatus?.setOnClickListener(togglePeersAction)

        btnEmojiToggle?.setOnClickListener {
            dismissPeersPopup()
            dismissRadialMenu()
            if (emojiPopupView != null) {
                dismissEmojiPopup()
            } else {
                showEmojiPopup()
            }
        }

        setupRadialPingTrigger()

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
                    if (micMode == 0) {
                        setTransmitting(true)
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - pttTouchX
                    val dy = event.rawY - pttTouchY
                    if (!pttDragging && (dx * dx + dy * dy) > (dragSlopPx * dragSlopPx)) {
                        pttDragging = true
                        dismissEmojiPopup()
                        dismissPeersPopup()
                        dismissRadialMenu()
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
                    when (micMode) {
                        1 -> if (!pttDragging && event.actionMasked == MotionEvent.ACTION_UP) {
                            setTransmitting(!isTransmitting)
                        }
                        2 -> if (!pttDragging && event.actionMasked == MotionEvent.ACTION_UP) {
                            voiceEngine.speakerMuted = !voiceEngine.speakerMuted
                            val msg = if (voiceEngine.speakerMuted) "🔇 تم كتم صوت القناة" else "🔊 تم تشغيل صوت القناة"
                            Toast.makeText(this@WalkieOverlayService, msg, Toast.LENGTH_SHORT).show()
                        }
                        else -> setTransmitting(false)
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
        if (active && isCallPaused) {
            Toast.makeText(this, "📞 الهاتف في مكالمة — تم تعليق المايك مؤقتاً", Toast.LENGTH_SHORT).show()
            return
        }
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
            val talkingNow = isTransmitting || isVoxTransmitting
            when {
                isCallPaused -> {
                    val strokePx = (3f * resources.displayMetrics.density).toInt()
                    btnPtt?.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#CC263238"))
                        setStroke(strokePx, Color.parseColor("#FFCC80"))
                    }
                    tvPttIcon?.text = "📞"
                    tvPttLabel?.text = "مكالمة"
                }
                talkingNow -> {
                    btnPtt?.setBackgroundResource(R.drawable.bg_ptt_tx)
                    tvPttIcon?.text = "📡"
                    tvPttLabel?.text = when (micMode) {
                        1 -> "مفتوح"
                        2 -> "تلقائي"
                        else -> "تتكلم"
                    }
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
                    tvPttIcon?.text = if (micMode == 2) "🤖" else "🎙"
                    tvPttLabel?.text = when (micMode) {
                        1 -> "فتح"
                        2 -> "تلقائي"
                        else -> "تحدث"
                    }
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showEmojiPopup() {
        dismissEmojiPopup()
        if (isDestroying || !Settings.canDrawOverlays(this)) return

        val d = resources.displayMetrics.density
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 24f * d
                setColor(Color.parseColor("#EB151A23"))
                setStroke((1.5f * d).toInt(), accentColor)
            }
            setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    dismissEmojiPopup()
                    true
                } else {
                    false
                }
            }
        }

        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            setOnTouchListener { _, _ ->
                refreshEmojiTimeout()
                false
            }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        for (emoji in emojiList) {
            val tv = TextView(this).apply {
                text = emoji
                textSize = 21f
                isClickable = true
                setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
                setOnClickListener {
                    dismissEmojiPopup()
                    voiceEngine.sendReaction(emoji)
                    soundEngine.playReactionPop()
                    showTopNotificationBanner("$emoji  $currentNickname", accentColor, 2400L)
                }
            }
            row.addView(tv)
        }
        scroll.addView(row)

        val maxTrayW = (240 * d).toInt()
        wrapper.addView(scroll, LinearLayout.LayoutParams(maxTrayW, LinearLayout.LayoutParams.WRAP_CONTENT))

        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 15f
            isClickable = true
            setTextColor(Color.parseColor("#FF5252"))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            setOnClickListener { dismissEmojiPopup() }
        }
        wrapper.addView(closeBtn)

        val ovH = overlayView?.height ?: (110 * d).toInt()
        val popupHApprox = (56 * d).toInt()
        val showAbove = layoutParams.y + ovH + popupHApprox + (16 * d) > screenH
        val targetY = if (showAbove) {
            (layoutParams.y - popupHApprox - (6 * d).toInt()).coerceAtLeast(16)
        } else {
            layoutParams.y + ovH + (6 * d).toInt()
        }
        val targetX = layoutParams.x.coerceIn(12, (screenW - maxTrayW - (56 * d).toInt()).coerceAtLeast(12))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = targetX
            y = targetY
        }

        emojiPopupView = wrapper
        try {
            windowManager.addView(wrapper, params)
            refreshEmojiTimeout()
            scheduleExpirySweeper()
        } catch (_: Throwable) {
            emojiPopupView = null
            emojiExpiresAtMs = 0L
        }
    }

    private fun refreshEmojiTimeout() {
        emojiAutoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable { dismissEmojiPopup() }
        emojiAutoDismissRunnable = r
        emojiExpiresAtMs = SystemClock.elapsedRealtime() + 8_500L
        mainHandler.postDelayed(r, 8_500L)
    }

    private fun dismissEmojiPopup() {
        emojiAutoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        emojiAutoDismissRunnable = null
        emojiExpiresAtMs = 0L
        val view = emojiPopupView
        emojiPopupView = null
        removeOverlayViewSafely(view)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showPeersPopup() {
        dismissPeersPopup()
        if (isDestroying || !Settings.canDrawOverlays(this)) return

        val d = resources.displayMetrics.density
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val popupW = (245 * d).toInt()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 18f * d
                setColor(Color.parseColor("#EB151A23"))
                setStroke((1.5f * d).toInt(), accentColor)
            }
            setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    dismissPeersPopup()
                    true
                } else {
                    false
                }
            }
        }

        populatePeersCard(card)

        val ovH = overlayView?.height ?: (110 * d).toInt()
        val estH = (220 * d).toInt()
        val showAbove = layoutParams.y + ovH + estH > screenH
        val targetY = if (showAbove) {
            (layoutParams.y - estH).coerceAtLeast(16)
        } else {
            layoutParams.y + ovH + (6 * d).toInt()
        }
        val targetX = layoutParams.x.coerceIn(12, (screenW - popupW - 12).coerceAtLeast(12))

        val params = WindowManager.LayoutParams(
            popupW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = targetX
            y = targetY
        }

        peersPopupView = card
        try {
            windowManager.addView(card, params)
            refreshPeersTimeout()
            scheduleExpirySweeper()
        } catch (_: Throwable) {
            peersPopupView = null
            peersExpiresAtMs = 0L
        }
    }

    private fun refreshPeersTimeout() {
        peersAutoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable { dismissPeersPopup() }
        peersAutoDismissRunnable = r
        peersExpiresAtMs = SystemClock.elapsedRealtime() + 14_000L
        mainHandler.postDelayed(r, 14_000L)
    }

    private fun populatePeersCard(card: LinearLayout) {
        card.removeAllViews()
        val d = resources.displayMetrics.density
        val peersList = voiceEngine.getPeersSnapshot()

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (6 * d).toInt())
        }
        val titleTv = TextView(this).apply {
            text = "👥 المتصلون بالقناة (${peersList.size + 1})"
            setTextColor(accentColor)
            textSize = 12f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeTv = TextView(this).apply {
            text = "✕"
            textSize = 12f
            setTextColor(Color.parseColor("#FF5252"))
            setPadding((6 * d).toInt(), 0, 0, 0)
            setOnClickListener { dismissPeersPopup() }
        }
        headerRow.addView(titleTv)
        headerRow.addView(closeTv)
        card.addView(headerRow)

        val selfTv = TextView(this).apply {
            text = "🟢 $currentNickname (أنت)"
            setTextColor(Color.parseColor("#CFD8DC"))
            textSize = 11.5f
            setPadding(0, (2 * d).toInt(), 0, (6 * d).toInt())
        }
        card.addView(selfTv)

        if (peersList.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "لا يوجد متصلون آخرون حالياً"
                setTextColor(Color.parseColor("#78909C"))
                textSize = 10.5f
                setPadding(0, (2 * d).toInt(), 0, (6 * d).toInt())
            }
            card.addView(emptyTv)
        } else {
            val tint = ColorStateList.valueOf(accentColor)
            for (peer in peersList) {
                val peerBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(Color.parseColor("#1D232E"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (5 * d).toInt() }
                }

                val topRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val nameTv = TextView(this).apply {
                    val dot = if (peer.isTalking) "🟢 " else "⚪ "
                    text = "$dot${peer.name}"
                    setTextColor(if (peer.isMuted) Color.parseColor("#757575") else Color.WHITE)
                    textSize = 11.5f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val volPctTv = TextView(this).apply {
                    text = "${(peer.volume * 100).toInt()}%"
                    setTextColor(Color.parseColor("#90A4AE"))
                    textSize = 10f
                    setPadding((4 * d).toInt(), 0, (6 * d).toInt(), 0)
                }
                val muteBtn = TextView(this).apply {
                    text = if (peer.isMuted) "🔇" else "🔊"
                    textSize = 14f
                    setPadding((4 * d).toInt(), 0, (2 * d).toInt(), 0)
                    setOnClickListener {
                        refreshPeersTimeout()
                        voiceEngine.setPeerMuted(peer.peerId, !peer.isMuted)
                        populatePeersCard(card)
                    }
                }
                topRow.addView(nameTv)
                topRow.addView(volPctTv)
                topRow.addView(muteBtn)

                val volSeek = SeekBar(this).apply {
                    max = 200
                    progress = (peer.volume * 100).toInt().coerceIn(0, 200)
                    progressTintList = tint
                    thumbTintList = tint
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                            volPctTv.text = "$p%"
                            if (fromUser) {
                                refreshPeersTimeout()
                                voiceEngine.setPeerVolume(peer.peerId, p / 100f)
                            }
                        }
                        override fun onStartTrackingTouch(sb: SeekBar?) {
                            refreshPeersTimeout()
                        }
                        override fun onStopTrackingTouch(sb: SeekBar?) {}
                    })
                }

                peerBox.addView(topRow)
                peerBox.addView(volSeek)
                card.addView(peerBox)
            }
        }

        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (4 * d).toInt(), 0, 0)
        }

        val replayBtn = TextView(this).apply {
            text = "🔁 إعادة آخر 10ث"
            textSize = 10.5f
            setTextColor(Color.parseColor("#00E5FF"))
            gravity = Gravity.CENTER
            setPadding((8 * d).toInt(), (5 * d).toInt(), (8 * d).toInt(), (5 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12f * d
                setColor(Color.parseColor("#1E2D36"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (4 * d).toInt()
            }
            setOnClickListener {
                dismissPeersPopup()
                if (!voiceEngine.hasReplayAudio()) {
                    Toast.makeText(this@WalkieOverlayService, "لا يوجد صوت مستلم مؤخراً للإعادة", Toast.LENGTH_SHORT).show()
                } else {
                    voiceEngine.replayLastAudio()
                }
            }
        }

        val muteAllBtn = TextView(this).apply {
            text = if (voiceEngine.speakerMuted) "🔊 تشغيل الكل" else "🔇 كتم الكل"
            textSize = 10.5f
            setTextColor(if (voiceEngine.speakerMuted) Color.parseColor("#00E676") else Color.parseColor("#FFCC80"))
            gravity = Gravity.CENTER
            setPadding((8 * d).toInt(), (5 * d).toInt(), (8 * d).toInt(), (5 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12f * d
                setColor(Color.parseColor("#252C38"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                voiceEngine.speakerMuted = !voiceEngine.speakerMuted
                populatePeersCard(card)
            }
        }

        actionsRow.addView(replayBtn)
        actionsRow.addView(muteAllBtn)
        card.addView(actionsRow)
    }

    private fun dismissPeersPopup() {
        peersAutoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        peersAutoDismissRunnable = null
        peersExpiresAtMs = 0L
        val view = peersPopupView
        peersPopupView = null
        removeOverlayViewSafely(view)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupRadialPingTrigger() {
        val trigger = btnPingRadial ?: return
        val density = resources.displayMetrics.density
        val dragSlopPx = 12f * density
        var downX = 0f
        var downY = 0f
        var swiping = false
        var selectedIdx = -1
        var itemViews: List<TextView> = emptyList()

        trigger.setOnTouchListener { v, event ->
            v.parent?.requestDisallowInterceptTouchEvent(true)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dismissEmojiPopup()
                    dismissPeersPopup()
                    activeAlerts = AppConfigStore.loadAlerts(this)
                    downX = event.rawX
                    downY = event.rawY
                    swiping = false
                    selectedIdx = -1
                    if (radialMenuView != null) {
                        dismissRadialMenu()
                        return@setOnTouchListener true
                    }
                    itemViews = showRadialMenu(downX, downY)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!swiping && hypot(dx.toDouble(), dy.toDouble()) > dragSlopPx) {
                        swiping = true
                    }
                    if (swiping && itemViews.isNotEmpty()) {
                        selectedIdx = findNearestRadialIndex(event.rawX, event.rawY, itemViews)
                        highlightRadialItems(itemViews, selectedIdx)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (swiping) {
                        if (selectedIdx in activeAlerts.indices) {
                            triggerConvoyPing(activeAlerts[selectedIdx])
                        }
                        dismissRadialMenu()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    dismissRadialMenu()
                    true
                }

                else -> false
            }
        }
    }

    private fun findNearestRadialIndex(rawX: Float, rawY: Float, items: List<TextView>): Int {
        val loc = IntArray(2)
        var bestIdx = -1
        var bestDist = 44f * resources.displayMetrics.density
        for (i in items.indices) {
            items[i].getLocationOnScreen(loc)
            val cx = loc[0] + items[i].width / 2f
            val cy = loc[1] + items[i].height / 2f
            val dist = hypot((rawX - cx).toDouble(), (rawY - cy).toDouble()).toFloat()
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun highlightRadialItems(items: List<TextView>, selectedIdx: Int) {
        val density = resources.displayMetrics.density
        for (i in items.indices) {
            if (i >= activeAlerts.size) break
            val item = activeAlerts[i]
            val selected = i == selectedIdx
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (selected) item.colorHex else "#E61E2229"))
                setStroke((1.5f * density).toInt(), Color.parseColor(item.colorHex))
            }
            items[i].background = bg
            items[i].scaleX = if (selected) 1.24f else 1.0f
            items[i].scaleY = if (selected) 1.24f else 1.0f
        }
        radialCenterTooltip?.let { tip ->
            if (selectedIdx in activeAlerts.indices) {
                val sel = activeAlerts[selectedIdx]
                tip.text = "${sel.emoji} ${sel.label}"
                tip.setTextColor(Color.WHITE)
            } else {
                tip.text = "✕"
                tip.setTextColor(Color.parseColor("#FF5252"))
            }
        }
    }

    /**
     * Uses FrameLayout margin positioning (instead of translationX/Y) so click hit-testing
     * works reliably across all Android OEMs, plus FLAG_WATCH_OUTSIDE_TOUCH + auto-dismiss.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun showRadialMenu(anchorRawX: Float, anchorRawY: Float): List<TextView> {
        dismissRadialMenu()
        if (isDestroying || !Settings.canDrawOverlays(this)) return emptyList()

        val alerts = activeAlerts.ifEmpty { AppConfigStore.loadAlerts(this) }
        val density = resources.displayMetrics.density
        val count = alerts.size.coerceIn(1, AppConfigStore.MAX_ALERTS)
        val radiusPx = (if (count > 6) 72f else 62f) * density
        val itemSizePx = (36 * density).toInt()
        val containerSizePx = (radiusPx * 2 + itemSizePx + 24 * density).toInt()
        val centerOffset = (containerSizePx - itemSizePx) / 2f

        val container = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    dismissRadialMenu()
                    true
                } else {
                    false
                }
            }
        }

        val centerBtn = TextView(this).apply {
            text = "✕"
            textSize = 13f
            isClickable = true
            setTextColor(Color.parseColor("#FF5252"))
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding((9 * density).toInt(), (5 * density).toInt(), (9 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 18f * density
                setColor(Color.parseColor("#EE121417"))
                setStroke((1.5f * density).toInt(), Color.parseColor("#55FFFFFF"))
            }
            setOnClickListener { dismissRadialMenu() }
        }
        radialCenterTooltip = centerBtn
        container.addView(
            centerBtn,
            FrameLayout.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER
            }
        )

        val itemViews = mutableListOf<TextView>()
        for (i in 0 until count) {
            val ping = alerts[i]
            val angle = -PI / 2.0 + (2.0 * PI * i / count)
            val marginLeft = (centerOffset + cos(angle) * radiusPx).toInt()
            val marginTop = (centerOffset + sin(angle) * radiusPx).toInt()

            val tv = TextView(this).apply {
                text = ping.emoji
                textSize = 15f
                isClickable = true
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#EB181D26"))
                    setStroke((1.5f * density).toInt(), Color.parseColor(ping.colorHex))
                }
                setOnClickListener {
                    dismissRadialMenu()
                    triggerConvoyPing(ping)
                }
            }
            val lp = FrameLayout.LayoutParams(itemSizePx, itemSizePx).apply {
                gravity = Gravity.TOP or Gravity.START
                leftMargin = marginLeft
                topMargin = marginTop
            }
            container.addView(tv, lp)
            itemViews.add(tv)
        }

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val params = WindowManager.LayoutParams(
            containerSizePx,
            containerSizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (anchorRawX - containerSizePx / 2f).toInt().coerceIn(4, (screenW - containerSizePx - 4).coerceAtLeast(4))
            y = (anchorRawY - containerSizePx / 2f).toInt().coerceIn(4, (screenH - containerSizePx - 4).coerceAtLeast(4))
        }

        radialMenuView = container
        try {
            windowManager.addView(container, params)

            val autoDismiss = Runnable { dismissRadialMenu() }
            radialAutoDismissRunnable = autoDismiss
            radialExpiresAtMs = SystemClock.elapsedRealtime() + 8_500L
            mainHandler.postDelayed(autoDismiss, 8_500L)
            scheduleExpirySweeper()
        } catch (_: Throwable) {
            radialMenuView = null
            radialCenterTooltip = null
            radialExpiresAtMs = 0L
        }
        return itemViews
    }

    private fun dismissRadialMenu() {
        radialAutoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        radialAutoDismissRunnable = null
        radialExpiresAtMs = 0L
        val view = radialMenuView
        radialMenuView = null
        radialCenterTooltip = null
        removeOverlayViewSafely(view)
    }

    private fun triggerConvoyPing(ping: AppConfigStore.AlertItem) {
        voiceEngine.sendConvoyPing(ping.code, ping.label, ping.emoji)
        soundEngine.playConvoyPing(ping.code)
        val borderColor = try {
            Color.parseColor(ping.colorHex)
        } catch (_: Throwable) {
            accentColor
        }
        showTopNotificationBanner("${ping.emoji}  ${ping.label}  •  $currentNickname", borderColor, 3000L)
    }

    /**
     * Unified top-center transparent floating banner with animation-scale-independent cleanup
     * and dual timer + watchdog sweep so banners never stay stuck on any Android phone.
     */
    private fun showTopNotificationBanner(textValue: String, borderColor: Int, durationMs: Long) {
        if (isDestroying || !Settings.canDrawOverlays(this)) return
        mainHandler.post {
            if (isDestroying) return@post
            dismissAllBanners()
            val density = resources.displayMetrics.density
            val banner = TextView(this).apply {
                text = textValue
                textSize = 14f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding((16 * density).toInt(), (9 * density).toInt(), (16 * density).toInt(), (9 * density).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 22f * density
                    setColor(Color.parseColor("#CC121417"))
                    setStroke((2 * density).toInt(), borderColor)
                }
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (42 * density).toInt()
            }
            activeBanners.add(banner)
            try {
                windowManager.addView(banner, params)

                val r = Runnable {
                    activeBanners.remove(banner)
                    bannerExpiresAtMs = 0L
                    removeOverlayViewSafely(banner)
                }
                bannerDismissRunnable = r
                bannerExpiresAtMs = SystemClock.elapsedRealtime() + durationMs
                mainHandler.postDelayed(r, durationMs)
                scheduleExpirySweeper()
            } catch (_: Throwable) {
                activeBanners.remove(banner)
                bannerExpiresAtMs = 0L
            }
        }
    }

    private fun dismissAllBanners() {
        bannerDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        bannerDismissRunnable = null
        bannerExpiresAtMs = 0L
        val snapshot = activeBanners.toList()
        activeBanners.clear()
        for (b in snapshot) {
            removeOverlayViewSafely(b)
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
            if (!isTransmitting && !isVoxTransmitting) soundEngine.setStaticActive(true)
        } else if (wasReceiving && !talking) {
            soundEngine.setStaticActive(false)
            soundEngine.playMicClose()
        }
        updateButtonVisuals()
    }

    override fun onVoxStateChanged(transmitting: Boolean) {
        if (isDestroying) return
        isVoxTransmitting = transmitting
        if (transmitting) {
            soundEngine.setStaticActive(false)
            soundEngine.playMicOpen()
        } else {
            soundEngine.setStaticActive(isReceiving)
            soundEngine.playMicClose()
        }
        updateButtonVisuals()
    }

    override fun onCallPausedChanged(inCall: Boolean) {
        if (isDestroying) return
        isCallPaused = inCall
        if (inCall) {
            isTransmitting = false
            isVoxTransmitting = false
            soundEngine.setStaticActive(false)
        }
        updateButtonVisuals()
    }

    override fun onReactionReceived(peerName: String, emoji: String) {
        if (isDestroying) return
        soundEngine.playReactionPop()
        showTopNotificationBanner("$emoji  $peerName", accentColor, 2400L)
    }

    override fun onConvoyPingReceived(peerName: String, code: String, label: String, emoji: String) {
        if (isDestroying) return
        soundEngine.playConvoyPing(code)
        val borderHex = activeAlerts.firstOrNull { it.code == code }?.colorHex ?: "#FF9800"
        val color = try {
            Color.parseColor(borderHex)
        } catch (_: Throwable) {
            accentColor
        }
        showTopNotificationBanner("$emoji  $label  •  $peerName", color, 3000L)
    }

    override fun onAudioLevel(txLevel: Float, rxLevel: Float) {
        if (isDestroying) return
        mainHandler.post {
            val level = maxOf(txLevel, rxLevel)
            val color = when {
                isTransmitting || isVoxTransmitting -> Color.parseColor("#FF5252")
                isReceiving -> Color.parseColor("#00E5FF")
                else -> accentColor
            }
            audioWaveView?.setWaveState(level, color)
        }
    }

    override fun onPeersChanged() {
        if (isDestroying) return
        mainHandler.post {
            val card = peersPopupView as? LinearLayout ?: return@post
            if (card.isAttachedToWindow) {
                populatePeersCard(card)
            }
        }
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

        dismissEmojiPopup()
        dismissPeersPopup()
        dismissRadialMenu()
        dismissAllBanners()
        mainHandler.removeCallbacks(expirySweepRunnable)
        mainHandler.removeCallbacksAndMessages(null)

        removeOverlayViewSafely(overlayView)
        overlayView = null

        voiceEngine.release()
        soundEngine.release()

        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        }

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
