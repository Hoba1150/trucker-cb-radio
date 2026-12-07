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
import android.widget.FrameLayout
import android.widget.LinearLayout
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
    private var audioWaveView: AudioWaveView? = null
    private var tvPttIcon: TextView? = null
    private var tvPttLabel: TextView? = null
    private var tvOverlayStatus: TextView? = null
    private var btnEmojiToggle: TextView? = null
    private var btnPingRadial: TextView? = null
    private var layoutEmojiBar: LinearLayout? = null
    private var layoutPeerPanel: LinearLayout? = null
    private var tvPeerPanelHeader: TextView? = null
    private var layoutPeerRows: LinearLayout? = null

    private var radialMenuView: View? = null
    private var activeBannerView: View? = null
    private var bannerDismissRunnable: Runnable? = null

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
    private var currentPingMs = -1
    private var isConnected = false
    private var accentColor: Int = Color.parseColor("#FF9800")

    private data class ConvoyPingItem(
        val code: String,
        val label: String,
        val emoji: String,
        val colorHex: String
    )

    private val convoyPings = listOf(
        ConvoyPingItem("radar", "رادار/شرطة", "⚠️", "#FF9800"),
        ConvoyPingItem("brake", "فرملة طارئة", "🛑", "#FF5252"),
        ConvoyPingItem("fuel", "وقود", "⛽", "#00E5FF"),
        ConvoyPingItem("breakdown", "عطل", "🔧", "#FFD600"),
        ConvoyPingItem("turn_left", "انعطاف", "⬅️", "#76FF03")
    )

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
        audioWaveView = ov.findViewById(R.id.audioWaveView)
        tvPttIcon = ov.findViewById(R.id.tvPttIcon)
        tvPttLabel = ov.findViewById(R.id.tvPttLabel)
        tvOverlayStatus = ov.findViewById(R.id.tvOverlayStatus)
        btnEmojiToggle = ov.findViewById(R.id.btnEmojiToggle)
        btnPingRadial = ov.findViewById(R.id.btnPingRadial)
        layoutEmojiBar = ov.findViewById(R.id.layoutEmojiBar)
        layoutPeerPanel = ov.findViewById(R.id.layoutPeerPanel)
        tvPeerPanelHeader = ov.findViewById(R.id.tvPeerPanelHeader)
        layoutPeerRows = ov.findViewById(R.id.layoutPeerRows)

        setupEmojiBar()

        tvOverlayStatus?.setOnClickListener {
            layoutEmojiBar?.visibility = View.GONE
            val panel = layoutPeerPanel ?: return@setOnClickListener
            val show = panel.visibility != View.VISIBLE
            panel.visibility = if (show) View.VISIBLE else View.GONE
            if (show) refreshPeerPanel()
        }

        btnEmojiToggle?.setOnClickListener {
            layoutPeerPanel?.visibility = View.GONE
            val bar = layoutEmojiBar ?: return@setOnClickListener
            bar.visibility = if (bar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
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
            tvOverlayStatus?.text = when {
                !isConnected -> "..."
                currentPingMs > 0 -> "👥${connectedPeers + 1} • ${currentPingMs}ms"
                else -> "👥${connectedPeers + 1}"
            }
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

    private fun setupEmojiBar() {
        val bar = layoutEmojiBar ?: return
        bar.removeAllViews()
        val emojis = listOf("👍", "😂", "🔥", "👏", "🫡", "❤️")
        val pad = (6 * resources.displayMetrics.density).toInt()
        for (emoji in emojis) {
            val tv = TextView(this).apply {
                text = emoji
                textSize = 18f
                setPadding(pad, pad / 2, pad, pad / 2)
                setOnClickListener {
                    voiceEngine.sendReaction(emoji)
                    soundEngine.playReactionPop()
                    showReactionBubble(currentNickname, emoji)
                    bar.visibility = View.GONE
                }
            }
            bar.addView(tv)
        }
    }

    private fun refreshPeerPanel() {
        val header = tvPeerPanelHeader ?: return
        val rows = layoutPeerRows ?: return
        val pingText = if (currentPingMs > 0) "${currentPingMs}ms" else "--"
        val peersList = voiceEngine.getPeersSnapshot()
        header.text = "القناة $currentRoomCode (${peersList.size + 1}) • Ping $pingText"
        rows.removeAllViews()

        val density = resources.displayMetrics.density
        // Self row
        val selfTv = TextView(this).apply {
            text = "• $currentNickname (أنت)"
            setTextColor(Color.parseColor("#BDBDBD"))
            textSize = 11f
            setPadding(0, (2 * density).toInt(), 0, (4 * density).toInt())
        }
        rows.addView(selfTv)

        if (peersList.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "لا يوجد متصلون آخرون بعد"
                setTextColor(Color.parseColor("#888888"))
                textSize = 10f
            }
            rows.addView(emptyTv)
            return
        }

        for (peer in peersList) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (3 * density).toInt(), 0, (3 * density).toInt())
            }
            val nameTv = TextView(this).apply {
                val dot = if (peer.isTalking) "🟢 " else "⚪ "
                text = "$dot${peer.name}"
                setTextColor(if (peer.isMuted) Color.parseColor("#757575") else Color.WHITE)
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val muteBtn = TextView(this).apply {
                text = if (peer.isMuted) "🔇" else "🔊"
                textSize = 14f
                setPadding((8 * density).toInt(), 0, (2 * density).toInt(), 0)
                setOnClickListener {
                    voiceEngine.setPeerMuted(peer.peerId, !peer.isMuted)
                    refreshPeerPanel()
                }
            }
            row.addView(nameTv)
            row.addView(muteBtn)
            rows.addView(row)
        }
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

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    if (swiping) {
                        if (selectedIdx in convoyPings.indices) {
                            triggerConvoyPing(convoyPings[selectedIdx])
                        }
                        dismissRadialMenu()
                    }
                    // If not swiping (quick tap), keep radial menu open so user can tap an item
                    true
                }

                else -> false
            }
        }
    }

    private fun findNearestRadialIndex(rawX: Float, rawY: Float, items: List<TextView>): Int {
        val loc = IntArray(2)
        var bestIdx = -1
        var bestDist = 56f * resources.displayMetrics.density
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
            val item = convoyPings[i]
            val selected = i == selectedIdx
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (selected) item.colorHex else "#E61E2229"))
                setStroke((2 * density).toInt(), Color.parseColor(item.colorHex))
            }
            items[i].background = bg
            items[i].scaleX = if (selected) 1.18f else 1.0f
            items[i].scaleY = if (selected) 1.18f else 1.0f
        }
    }

    private fun showRadialMenu(anchorRawX: Float, anchorRawY: Float): List<TextView> {
        dismissRadialMenu()
        if (isDestroying || !Settings.canDrawOverlays(this)) return emptyList()

        val density = resources.displayMetrics.density
        val radiusPx = 78f * density
        val itemSizePx = (48 * density).toInt()
        val containerSizePx = (radiusPx * 2 + itemSizePx + 24 * density).toInt()

        val container = FrameLayout(this)
        val centerBtn = TextView(this).apply {
            text = "✕"
            textSize = 13f
            setTextColor(Color.parseColor("#FF5252"))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6121417"))
                setStroke((2 * density).toInt(), Color.parseColor("#55FFFFFF"))
            }
            setOnClickListener { dismissRadialMenu() }
        }
        val centerSize = (36 * density).toInt()
        container.addView(centerBtn, FrameLayout.LayoutParams(centerSize, centerSize).apply {
            gravity = Gravity.CENTER
        })

        val itemViews = mutableListOf<TextView>()
        val count = convoyPings.size
        // Fan items in a full 360-degree ring starting from top (-90 deg)
        for (i in 0 until count) {
            val ping = convoyPings[i]
            val angle = -PI / 2.0 + (2.0 * PI * i / count)
            val tx = (cos(angle) * radiusPx).toFloat()
            val ty = (sin(angle) * radiusPx).toFloat()

            val tv = TextView(this).apply {
                text = "${ping.emoji}\n${ping.label.substringBefore("/")}"
                textSize = 9f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#E61E2229"))
                    setStroke((2 * density).toInt(), Color.parseColor(ping.colorHex))
                }
                translationX = tx
                translationY = ty
                setOnClickListener {
                    triggerConvoyPing(ping)
                    dismissRadialMenu()
                }
            }
            container.addView(tv, FrameLayout.LayoutParams(itemSizePx, itemSizePx).apply {
                gravity = Gravity.CENTER
            })
            itemViews.add(tv)
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            containerSizePx,
            containerSizePx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (anchorRawX - containerSizePx / 2f).toInt().coerceAtLeast(0)
            y = (anchorRawY - containerSizePx / 2f).toInt().coerceAtLeast(0)
        }

        radialMenuView = container
        try {
            windowManager.addView(container, params)
        } catch (_: Throwable) {
            radialMenuView = null
        }
        return itemViews
    }

    private fun dismissRadialMenu() {
        radialMenuView?.let {
            if (it.isAttachedToWindow) {
                try {
                    windowManager.removeView(it)
                } catch (_: Throwable) {
                }
            }
        }
        radialMenuView = null
    }

    private fun triggerConvoyPing(ping: ConvoyPingItem) {
        voiceEngine.sendConvoyPing(ping.code, ping.label, ping.emoji)
        soundEngine.playConvoyPing(ping.code)
        showConvoyPingBanner(currentNickname, ping.code, ping.label, ping.emoji)
    }

    private fun showReactionBubble(peerName: String, emoji: String) {
        if (isDestroying || !Settings.canDrawOverlays(this)) return
        mainHandler.post {
            if (isDestroying) return@post
            val density = resources.displayMetrics.density
            val bubble = TextView(this).apply {
                text = "$emoji $peerName"
                textSize = 13f
                setTextColor(Color.WHITE)
                setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 18f * density
                    setColor(Color.parseColor("#DD1E2229"))
                    setStroke((1.5f * density).toInt(), accentColor)
                }
            }
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (layoutParams.x).coerceAtLeast(12)
                y = (layoutParams.y - (36 * density).toInt()).coerceAtLeast(24)
            }
            try {
                windowManager.addView(bubble, params)
                bubble.animate()
                    .translationYBy(-48f * density)
                    .alpha(0f)
                    .setDuration(2200L)
                    .withEndAction {
                        try {
                            if (bubble.isAttachedToWindow) windowManager.removeView(bubble)
                        } catch (_: Throwable) {
                        }
                    }
                    .start()
            } catch (_: Throwable) {
            }
        }
    }

    private fun showConvoyPingBanner(peerName: String, code: String, label: String, emoji: String) {
        if (isDestroying || !Settings.canDrawOverlays(this)) return
        mainHandler.post {
            if (isDestroying) return@post
            dismissActiveBanner()
            val density = resources.displayMetrics.density
            val borderHex = convoyPings.firstOrNull { it.code == code }?.colorHex ?: "#FF9800"
            val banner = TextView(this).apply {
                text = "$emoji  $label  •  $peerName"
                textSize = 14f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding((16 * density).toInt(), (9 * density).toInt(), (16 * density).toInt(), (9 * density).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 22f * density
                    setColor(Color.parseColor("#CC121417"))
                    setStroke((2 * density).toInt(), Color.parseColor(borderHex))
                }
            }
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (42 * density).toInt()
            }
            activeBannerView = banner
            try {
                windowManager.addView(banner, params)
                val r = Runnable { dismissActiveBanner() }
                bannerDismissRunnable = r
                mainHandler.postDelayed(r, 3000L)
            } catch (_: Throwable) {
                activeBannerView = null
            }
        }
    }

    private fun dismissActiveBanner() {
        bannerDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        bannerDismissRunnable = null
        activeBannerView?.let {
            if (it.isAttachedToWindow) {
                try {
                    windowManager.removeView(it)
                } catch (_: Throwable) {
                }
            }
        }
        activeBannerView = null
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

    override fun onReactionReceived(peerName: String, emoji: String) {
        if (isDestroying) return
        soundEngine.playReactionPop()
        showReactionBubble(peerName, emoji)
    }

    override fun onConvoyPingReceived(peerName: String, code: String, label: String, emoji: String) {
        if (isDestroying) return
        soundEngine.playConvoyPing(code)
        showConvoyPingBanner(peerName, code, label, emoji)
    }

    override fun onPingUpdated(pingMs: Int) {
        if (isDestroying) return
        currentPingMs = pingMs
        updateButtonVisuals()
        mainHandler.post {
            if (layoutPeerPanel?.visibility == View.VISIBLE) {
                refreshPeerPanel()
            }
        }
    }

    override fun onAudioLevel(txLevel: Float, rxLevel: Float) {
        if (isDestroying) return
        mainHandler.post {
            val level = maxOf(txLevel, rxLevel)
            val color = when {
                isTransmitting -> Color.parseColor("#FF5252")
                isReceiving -> Color.parseColor("#00E5FF")
                else -> accentColor
            }
            audioWaveView?.setWaveState(level, color)
        }
    }

    override fun onPeersChanged() {
        if (isDestroying) return
        mainHandler.post {
            if (layoutPeerPanel?.visibility == View.VISIBLE) {
                refreshPeerPanel()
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

        dismissRadialMenu()
        dismissActiveBanner()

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
