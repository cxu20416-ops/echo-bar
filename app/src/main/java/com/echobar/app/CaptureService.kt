package com.echobar.app

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class CaptureService : Service() {

    companion object {
        const val ACTION_START = "com.echobar.app.action.START"
        const val ACTION_STOP = "com.echobar.app.action.STOP"
        const val ACTION_REFRESH_STYLE = "com.echobar.app.action.REFRESH_STYLE"
        const val ACTION_UNLOCK = "com.echobar.app.action.UNLOCK"

        const val EXTRA_PROJECTION_CODE = "projection_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"

        private const val CHANNEL_ID = "echobar_capture"
        private const val NOTIF_ID = 2001
        private const val SAMPLE_RATE = 16000
        private const val READ_FRAME_BYTES = 3200 // 100ms at 16 kHz mono PCM16
        private const val MAX_STALE_MS = 6500L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var statusListener: ((Boolean, String) -> Unit)? = null
    }

    private lateinit var windowManager: WindowManager
    private lateinit var subtitleView: View
    private lateinit var subToolbar: View
    private lateinit var subHistoryContainer: LinearLayout
    private lateinit var btnSubLang: TextView
    private lateinit var btnSubLock: TextView
    private lateinit var subtitleParams: WindowManager.LayoutParams
    private lateinit var subStatus: TextView
    private lateinit var subOriginal: TextView
    private lateinit var subTranslated: TextView
    private lateinit var subDraft: TextView

    private lateinit var lockPillView: View
    private lateinit var lockPillParams: WindowManager.LayoutParams

    private lateinit var danmakuView: FrameLayout
    private lateinit var danmakuParams: WindowManager.LayoutParams
    private lateinit var danmakuCtrlView: View
    private lateinit var danmakuCtrlParams: WindowManager.LayoutParams

    private var subtitleAdded = false
    private var lockPillAdded = false
    private var danmakuAdded = false
    private var danmakuLane = 0

    private var speechRecognizer: SpeechRecognizer? = null
    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var pipeReadPfd: ParcelFileDescriptor? = null
    private var pipeWritePfd: ParcelFileDescriptor? = null
    private var audioPumpThread: Thread? = null
    private val pumping = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)

    private var activeEngine: String = AppPrefs.ENGINE_FREE_SYSTEM
    private var activeAudioSource: String = AppPrefs.SOURCE_MIC
    private var lastPartialText: String = ""
    private var lastFinalSaved: String = ""
    private var lastTranslateReqAt: Long = 0L
    private var lastDisplayedSeq: Int = 0
    private var geminiErrorCount: Int = 0
    private var currentOriginal: String = ""
    private var currentTranslated: String = ""
    private val seqGen = AtomicInteger(0)

    private val subtitleHistory = ArrayDeque<Pair<String, String>>()
    private val contextLock = Any()
    private val recentContext = ArrayDeque<Pair<String, String>>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val translateExecutor = Executors.newFixedThreadPool(2)
    private val historyExecutor = Executors.newSingleThreadExecutor()

    private val restartRunnable = Runnable {
        if (!stopping.get() && activeEngine == AppPrefs.ENGINE_FREE_SYSTEM) {
            startListeningSession()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        initOverlays()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_UNLOCK -> {
                AppPrefs.setOverlayLocked(this, false)
                applyOverlayModeAndStyle()
                return START_STICKY
            }

            ACTION_REFRESH_STYLE -> {
                applyOverlayModeAndStyle()
                return START_STICKY
            }
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
            stopSelf()
            return START_NOT_STICKY
        }

        activeEngine = AppPrefs.engineMode(this)
        activeAudioSource = AppPrefs.audioSource(this)
        geminiErrorCount = 0
        lastDisplayedSeq = 0
        subtitleHistory.clear()
        currentOriginal = ""
        currentTranslated = ""
        synchronized(contextLock) { recentContext.clear() }

        if (activeEngine == AppPrefs.ENGINE_GEMINI && AppPrefs.geminiApiKey(this).isBlank()) {
            Toast.makeText(this, "请先在主界面填写 Gemini API Key", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        val projCode = intent?.getIntExtra(EXTRA_PROJECTION_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val projData = intent?.let {
            IntentCompat.getParcelableExtra(it, EXTRA_PROJECTION_DATA, Intent::class.java)
        }

        val wantInternal = activeAudioSource == AppPrefs.SOURCE_INTERNAL &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            projCode == Activity.RESULT_OK &&
            projData != null

        if (activeAudioSource == AppPrefs.SOURCE_INTERNAL && !wantInternal) {
            activeAudioSource = AppPrefs.SOURCE_MIC
            Toast.makeText(this, "未获得内录授权，已切换为麦克风模式", Toast.LENGTH_SHORT).show()
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!wantInternal && !hasMicPerm) {
            Toast.makeText(this, "请先授予录音权限", Toast.LENGTH_SHORT).show()
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat(wantInternal, hasMicPerm)
        applyOverlayModeAndStyle()

        if (activeEngine == AppPrefs.ENGINE_GEMINI) {
            startGeminiPipeline(wantInternal, projCode, projData)
        } else if (wantInternal) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(
                    this,
                    "免 Key 系统内录直灌需 Android 13+，当前已改为麦克风（或切换 Gemini 模式支持 Android 10+ 内录）",
                    Toast.LENGTH_LONG
                ).show()
                activeAudioSource = AppPrefs.SOURCE_MIC
                startListeningSession()
            } else {
                setupFreeInternalCapture(projCode, projData!!)
            }
        } else {
            startListeningSession()
        }

        updateStatus(runningText())
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping.set(true)
        isRunning = false
        mainHandler.removeCallbacks(restartRunnable)
        stopAudioAndSpeech()
        translateExecutor.shutdownNow()
        historyExecutor.shutdown()
        removeOverlays()
        mainHandler.post { statusListener?.invoke(false, "已停止") }
        super.onDestroy()
    }

    private fun langPairShort(): String {
        val s = Languages.sourceById(AppPrefs.sourceLang(this)).label.take(1)
        val d = Languages.targetById(AppPrefs.targetLang(this)).label.take(1)
        return "$s→$d"
    }

    private fun runningText(): String {
        val mode = if (activeAudioSource == AppPrefs.SOURCE_INTERNAL) "内录" else "麦克风"
        val eng = if (activeEngine == AppPrefs.ENGINE_GEMINI) {
            AppPrefs.geminiModel(this)
        } else {
            if (AppPrefs.provider(this) == AppPrefs.PROVIDER_GOOGLE) "Google" else "Bing"
        }
        return "$mode · $eng"
    }

    private fun updateStatus(msg: String) {
        if (::subStatus.isInitialized) subStatus.text = msg
        statusListener?.invoke(true, msg)
    }

    private fun saveHistory(
        sourceLang: String,
        targetLang: String,
        audioSource: String,
        provider: String,
        original: String,
        translated: String
    ) {
        historyExecutor.execute {
            runCatching {
                HistoryDb.get(this).insert(
                    sourceLang = sourceLang,
                    targetLang = targetLang,
                    audioSource = audioSource,
                    provider = provider,
                    originalText = original,
                    translatedText = translated
                )
            }
        }
    }

    private fun pushSubtitleLine(original: String, translated: String) {
        if (currentTranslated.isNotBlank()) {
            subtitleHistory.addLast(currentOriginal to currentTranslated)
            while (subtitleHistory.size > 6) subtitleHistory.removeFirst()
        }
        currentOriginal = original
        currentTranslated = translated
        renderSubtitleLayers()
        subDraft.visibility = View.GONE
        subDraft.text = ""
    }

    private fun renderSubtitleLayers() {
        val maxLayers = AppPrefs.historyLayers(this)
        val showOrig = AppPrefs.showOriginal(this)
        val baseSp = AppPrefs.fontSizeSp(this).toFloat()
        val colorInt = runCatching { Color.parseColor(AppPrefs.textColorHex(this)) }.getOrDefault(Color.WHITE)
        val tfStyle = when (AppPrefs.fontStyle(this)) {
            AppPrefs.FONT_ITALIC -> Typeface.ITALIC
            AppPrefs.FONT_BOLD -> Typeface.BOLD
            else -> Typeface.NORMAL
        }

        // Previous lines (maxLayers - 1)
        val prevCount = (maxLayers - 1).coerceAtLeast(0)
        val prevSlice = if (prevCount > 0) subtitleHistory.toList().takeLast(prevCount) else emptyList()
        subHistoryContainer.removeAllViews()
        if (prevSlice.isEmpty()) {
            subHistoryContainer.visibility = View.GONE
        } else {
            subHistoryContainer.visibility = View.VISIBLE
            val density = resources.displayMetrics.density
            for ((idx, pair) in prevSlice.withIndex()) {
                val (orig, trans) = pair
                val fade = 0.45f + 0.3f * ((idx + 1).toFloat() / prevSlice.size)
                val lineText = if (showOrig && orig.isNotBlank()) "$orig\n$trans" else trans
                val tv = TextView(this).apply {
                    text = lineText
                    textSize = (baseSp - 3f).coerceAtLeast(10f)
                    setTextColor(colorInt)
                    alpha = fade
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setShadowLayer(2.5f, 0f, 1f, Color.argb(190, 0, 0, 0))
                    setPadding(0, 0, 0, (4 * density).toInt())
                }
                subHistoryContainer.addView(tv)
            }
        }

        subOriginal.visibility = if (showOrig && currentOriginal.isNotBlank()) View.VISIBLE else View.GONE
        subOriginal.text = currentOriginal
        subOriginal.textSize = (baseSp - 4f).coerceAtLeast(10f)

        subTranslated.text = currentTranslated.ifBlank { "等待语音输入..." }
        subTranslated.textSize = baseSp
        subTranslated.setTextColor(colorInt)
        subTranslated.setTypeface(null, tfStyle)
    }

    private fun startForegroundCompat(withMediaProjection: Boolean, hasMicPerm: Boolean) {
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val openApp = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), pendingFlags
        )
        val unlockPending = PendingIntent.getService(
            this,
            3,
            Intent(this, CaptureService::class.java).apply { action = ACTION_UNLOCK },
            pendingFlags
        )
        val stopPending = PendingIntent.getService(
            this,
            2,
            Intent(this, CaptureService::class.java).apply { action = ACTION_STOP },
            pendingFlags
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(runningText())
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(0, "解锁", unlockPending)
            .addAction(0, getString(R.string.notif_action_stop), stopPending)
            .build()

        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                var type = 0
                if (hasMicPerm) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (withMediaProjection) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                if (type != 0) startForeground(NOTIF_ID, notif, type) else startForeground(NOTIF_ID, notif)
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && withMediaProjection -> {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            }

            else -> startForeground(NOTIF_ID, notif)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    @Suppress("DEPRECATION")
    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun initOverlays() {
        val inflater = LayoutInflater.from(this)
        val dm = resources.displayMetrics

        subtitleView = inflater.inflate(R.layout.overlay_subtitle, null)
        subToolbar = subtitleView.findViewById(R.id.subToolbar)
        subHistoryContainer = subtitleView.findViewById(R.id.subHistoryContainer)
        btnSubLang = subtitleView.findViewById(R.id.btnSubLang)
        btnSubLock = subtitleView.findViewById(R.id.btnSubLock)
        subStatus = subtitleView.findViewById(R.id.subStatus)
        subOriginal = subtitleView.findViewById(R.id.subOriginal)
        subTranslated = subtitleView.findViewById(R.id.subTranslated)
        subDraft = subtitleView.findViewById(R.id.subDraft)

        val barWidth = (dm.widthPixels * 0.92f).toInt()
        subtitleParams = WindowManager.LayoutParams(
            barWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - barWidth) / 2
            y = (dm.heightPixels * 0.70f).toInt()
        }

        // Tiny touchable unlock pill shown at the top-left corner when locked.
        lockPillView = inflater.inflate(R.layout.overlay_lock_pill, null)
        lockPillParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = subtitleParams.x
            y = (subtitleParams.y - (32 * dm.density).toInt()).coerceAtLeast(0)
        }
        lockPillView.setOnClickListener {
            AppPrefs.setOverlayLocked(this, false)
            applyOverlayModeAndStyle()
            Toast.makeText(this, "字幕条已解锁", Toast.LENGTH_SHORT).show()
        }

        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        subtitleView.setOnTouchListener { _, e ->
            if (AppPrefs.overlayLocked(this)) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = subtitleParams.x
                    startY = subtitleParams.y
                    downRawX = e.rawX
                    downRawY = e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    subtitleParams.x = (startX + (e.rawX - downRawX).toInt())
                        .coerceIn(0, (dm.widthPixels - barWidth).coerceAtLeast(0))
                    subtitleParams.y = (startY + (e.rawY - downRawY).toInt())
                        .coerceIn(0, (dm.heightPixels - (80 * dm.density).toInt()).coerceAtLeast(0))
                    if (subtitleAdded) windowManager.updateViewLayout(subtitleView, subtitleParams)
                    true
                }
                else -> false
            }
        }

        btnSubLock.setOnClickListener {
            AppPrefs.setOverlayLocked(this, true)
            applyOverlayModeAndStyle()
            Toast.makeText(this, "已锁定防误触，点左上角「解锁」恢复", Toast.LENGTH_SHORT).show()
        }
        btnSubLang.setOnClickListener { QuickSettingsActivity.launch(this) }
        subtitleView.findViewById<View>(R.id.btnSubSettings).setOnClickListener {
            QuickSettingsActivity.launch(this)
        }
        subtitleView.findViewById<View>(R.id.btnSubSwitchMode).setOnClickListener {
            AppPrefs.setDisplayMode(this, AppPrefs.MODE_DANMAKU)
            applyOverlayModeAndStyle()
        }
        subtitleView.findViewById<View>(R.id.btnSubStop).setOnClickListener { stopSelf() }

        // Danmaku overlay
        danmakuView = inflater.inflate(R.layout.overlay_danmaku, null) as FrameLayout
        danmakuParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            (150 * dm.density).toInt(),
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = (dm.heightPixels * 0.12f).toInt()
        }

        danmakuCtrlView = inflater.inflate(R.layout.overlay_danmaku_ctrl, null)
        danmakuCtrlParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (12 * dm.density).toInt()
            y = (dm.heightPixels * 0.08f).toInt()
        }
        danmakuCtrlView.findViewById<View>(R.id.pillSwitchSub).setOnClickListener {
            AppPrefs.setDisplayMode(this, AppPrefs.MODE_SUBTITLE)
            applyOverlayModeAndStyle()
        }
        danmakuCtrlView.findViewById<View>(R.id.pillStop).setOnClickListener { stopSelf() }
    }

    private fun applyOverlayModeAndStyle() {
        val isDanmaku = AppPrefs.displayMode(this) == AppPrefs.MODE_DANMAKU
        val locked = AppPrefs.overlayLocked(this)
        val opacityPct = AppPrefs.bgOpacityPct(this)
        val density = resources.displayMetrics.density

        // Dynamic frosted glass background opacity
        val bgAlpha = (opacityPct * 255 / 100).coerceIn(0, 245)
        val strokeAlpha = (opacityPct * 80 / 100).coerceIn(0, 90)
        subtitleView.background = GradientDrawable().apply {
            cornerRadius = 20f * density
            setColor(Color.argb(bgAlpha, 16, 20, 30))
            if (strokeAlpha > 0) {
                setStroke((1f * density).toInt(), Color.argb(strokeAlpha, 255, 255, 255))
            }
        }

        btnSubLang.text = "${langPairShort()} ▾"
        btnSubLock.text = if (locked) "🔒" else "🔓"
        subToolbar.visibility = if (locked) View.GONE else View.VISIBLE
        if (!AppPrefs.liveDraftEnabled(this)) {
            subDraft.visibility = View.GONE
            subDraft.text = ""
        }

        subtitleParams.flags = if (locked) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }

        renderSubtitleLayers()

        if (isDanmaku) {
            if (subtitleAdded) {
                runCatching { windowManager.removeView(subtitleView) }
                subtitleAdded = false
            }
            if (lockPillAdded) {
                runCatching { windowManager.removeView(lockPillView) }
                lockPillAdded = false
            }
            if (!danmakuAdded) {
                runCatching {
                    windowManager.addView(danmakuView, danmakuParams)
                    windowManager.addView(danmakuCtrlView, danmakuCtrlParams)
                    danmakuAdded = true
                }
            }
        } else {
            if (danmakuAdded) {
                runCatching { windowManager.removeView(danmakuView) }
                runCatching { windowManager.removeView(danmakuCtrlView) }
                danmakuAdded = false
            }
            if (!subtitleAdded) {
                runCatching {
                    windowManager.addView(subtitleView, subtitleParams)
                    subtitleAdded = true
                }
            } else {
                runCatching { windowManager.updateViewLayout(subtitleView, subtitleParams) }
            }

            if (locked) {
                lockPillParams.x = subtitleParams.x
                lockPillParams.y = (subtitleParams.y - (32 * density).toInt()).coerceAtLeast(0)
                if (!lockPillAdded) {
                    runCatching {
                        windowManager.addView(lockPillView, lockPillParams)
                        lockPillAdded = true
                    }
                } else {
                    runCatching { windowManager.updateViewLayout(lockPillView, lockPillParams) }
                }
            } else if (lockPillAdded) {
                runCatching { windowManager.removeView(lockPillView) }
                lockPillAdded = false
            }
        }
        updateStatus(runningText())
    }

    private fun removeOverlays() {
        if (subtitleAdded) {
            runCatching { windowManager.removeView(subtitleView) }
            subtitleAdded = false
        }
        if (lockPillAdded) {
            runCatching { windowManager.removeView(lockPillView) }
            lockPillAdded = false
        }
        if (danmakuAdded) {
            runCatching { windowManager.removeView(danmakuView) }
            runCatching { windowManager.removeView(danmakuCtrlView) }
            danmakuAdded = false
        }
    }

    // -------------------------------------------------------------------------
    // Gemini Flash direct audio pipeline (internal API 29+ / mic API 23+)
    // -------------------------------------------------------------------------
    @SuppressLint("MissingPermission")
    private fun startGeminiPipeline(useInternal: Boolean, projCode: Int, projData: Intent?) {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(READ_FRAME_BYTES * 2)

        val record = try {
            if (useInternal && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && projData != null) {
                val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val projection = mpm.getMediaProjection(projCode, projData)
                    ?: error("无法获取系统内录句柄")
                mediaProjection = projection
                projection.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        if (!stopping.get()) stopSelf()
                    }
                }, mainHandler)

                val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
                AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(minBuf * 2)
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build()
            } else {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }
        } catch (e: Exception) {
            Toast.makeText(this, "录音/内录初始化失败：${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            Toast.makeText(this, "音频采集器初始化失败", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        audioRecord = record
        val chunker = AudioVadChunker(
            sampleRate = SAMPLE_RATE,
            baseRmsThreshold = if (useInternal) 220.0 else 320.0,
            minSpeechMs = 750,
            silenceSplitMs = 680,
            softMaxMs = 3600,
            hardMaxMs = 5200,
            peekIntervalMs = 2200,
            onLivePeek = { pcm ->
                if (AppPrefs.liveDraftEnabled(this)) {
                    submitGeminiDraft(pcm)
                }
            },
            onChunk = { pcm -> submitGeminiChunk(pcm, useInternal) }
        )

        pumping.set(true)
        record.startRecording()
        audioPumpThread = Thread({
            val buf = ByteArray(READ_FRAME_BYTES)
            try {
                while (pumping.get() && !stopping.get()) {
                    val n = record.read(buf, 0, buf.size)
                    if (n > 0) chunker.feed(buf, n)
                }
                chunker.flush()
            } catch (_: Exception) {
                // Stopped cleanly.
            }
        }, "EchoBar-GeminiPcm").apply {
            isDaemon = true
            start()
        }
    }

    private fun submitGeminiDraft(pcm: ByteArray) {
        if (stopping.get()) return
        val apiKey = AppPrefs.geminiApiKey(this)
        val model = AppPrefs.geminiModel(this)
        val src = Languages.sourceById(AppPrefs.sourceLang(this))
        val dst = Languages.targetById(AppPrefs.targetLang(this))
        val capturedAt = System.currentTimeMillis()
        val draftSeq = seqGen.get()

        translateExecutor.execute {
            if (stopping.get() || System.currentTimeMillis() - capturedAt > 3_500L) return@execute
            val wav = GeminiAudioTranslator.pcm16ToWav(pcm, SAMPLE_RATE, 1)
            val result = GeminiAudioTranslator.transcribeAndTranslate(
                wavBytes = wav,
                apiKey = apiKey,
                model = model,
                sourceLang = src,
                targetLang = dst,
                style = AppPrefs.STYLE_NATURAL
            )
            if (result.error != null || (result.original.isBlank() && result.translated.isBlank())) {
                return@execute
            }
            mainHandler.post {
                // Only display draft if no newer final subtitle already replaced it.
                if (stopping.get() || !AppPrefs.liveDraftEnabled(this) || lastDisplayedSeq > draftSeq) {
                    return@post
                }
                val draftText = buildString {
                    append("实时: ")
                    if (result.original.isNotBlank()) append(result.original).append(" ≈ ")
                    append(result.translated)
                }
                subDraft.text = draftText
                subDraft.visibility = View.VISIBLE
            }
        }
    }

    private fun submitGeminiChunk(pcm: ByteArray, isInternal: Boolean) {
        if (stopping.get()) return
        val apiKey = AppPrefs.geminiApiKey(this)
        val model = AppPrefs.geminiModel(this)
        val src = Languages.sourceById(AppPrefs.sourceLang(this))
        val dst = Languages.targetById(AppPrefs.targetLang(this))
        val audioTag = if (isInternal) AppPrefs.SOURCE_INTERNAL else AppPrefs.SOURCE_MIC
        val seq = seqGen.incrementAndGet()
        val capturedAt = System.currentTimeMillis()
        val ctxSnapshot = synchronized(contextLock) { recentContext.toList() }

        translateExecutor.execute {
            if (stopping.get() || System.currentTimeMillis() - capturedAt > MAX_STALE_MS) {
                return@execute
            }
            mainHandler.post {
                if (!stopping.get()) updateStatus("听译中...")
            }

            val wav = GeminiAudioTranslator.pcm16ToWav(pcm, SAMPLE_RATE, 1)
            val result = GeminiAudioTranslator.transcribeAndTranslate(
                wavBytes = wav,
                apiKey = apiKey,
                model = model,
                sourceLang = src,
                targetLang = dst,
                style = AppPrefs.translateStyle(this),
                recentContext = ctxSnapshot
            )

            mainHandler.post {
                if (stopping.get()) return@post
                if (result.error != null) {
                    geminiErrorCount += 1
                    updateStatus("出错：${result.error.take(24)}")
                    if (geminiErrorCount == 1) {
                        Toast.makeText(this, "Gemini 调用失败：${result.error}", Toast.LENGTH_LONG).show()
                    }
                    if (geminiErrorCount >= 4) {
                        Toast.makeText(this, "连续出错已自动停止，请检查 Key 或网络", Toast.LENGTH_LONG).show()
                        stopSelf()
                    }
                    return@post
                }

                geminiErrorCount = 0
                updateStatus(runningText())
                if (result.translated.isBlank()) return@post

                synchronized(contextLock) {
                    recentContext.addLast(result.original.ifBlank { "(audio)" } to result.translated)
                    while (recentContext.size > 3) recentContext.removeFirst()
                }

                if (seq >= lastDisplayedSeq) {
                    lastDisplayedSeq = seq
                    pushSubtitleLine(result.original, result.translated)
                }

                if (AppPrefs.displayMode(this) == AppPrefs.MODE_DANMAKU) {
                    spawnDanmaku(result.translated)
                }
                saveHistory(
                    sourceLang = src.id,
                    targetLang = dst.id,
                    audioSource = audioTag,
                    provider = model,
                    original = result.original.ifBlank { "(音频直译)" },
                    translated = result.translated
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Free system SpeechRecognizer pipeline (mic API 23+ / internal API 33+)
    // -------------------------------------------------------------------------
    @SuppressLint("MissingPermission")
    private fun setupFreeInternalCapture(resultCode: Int, data: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        try {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, data) ?: run {
                Toast.makeText(this, "获取系统内录句柄失败，已切换麦克风", Toast.LENGTH_SHORT).show()
                activeAudioSource = AppPrefs.SOURCE_MIC
                startListeningSession()
                return
            }
            mediaProjection = projection
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!stopping.get()) stopSelf()
                }
            }, mainHandler)

            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(READ_FRAME_BYTES * 2)

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()

            audioRecord = record
            val pair = ParcelFileDescriptor.createPipe()
            pipeReadPfd = pair[0]
            pipeWritePfd = pair[1]

            pumping.set(true)
            record.startRecording()
            audioPumpThread = Thread({
                val buf = ByteArray(READ_FRAME_BYTES)
                try {
                    FileOutputStream(pair[1].fileDescriptor).use { out ->
                        while (pumping.get() && !stopping.get()) {
                            val n = record.read(buf, 0, buf.size)
                            if (n > 0) out.write(buf, 0, n)
                        }
                    }
                } catch (_: Exception) {
                    // Pipe closed.
                }
            }, "EchoBar-AudioPump").apply {
                isDaemon = true
                start()
            }

            startListeningSession()
        } catch (e: Exception) {
            Toast.makeText(this, "内录初始化失败，已切换麦克风：${e.message}", Toast.LENGTH_LONG).show()
            activeAudioSource = AppPrefs.SOURCE_MIC
            startListeningSession()
        }
    }

    private fun startListeningSession() {
        if (stopping.get()) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "当前设备没有可用的系统语音识别服务", Toast.LENGTH_LONG).show()
            updateStatus("无可用语音服务")
            return
        }

        mainHandler.post {
            if (stopping.get()) return@post
            runCatching { speechRecognizer?.destroy() }
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = updateStatus(runningText())
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit

                override fun onError(error: Int) {
                    if (stopping.get()) return
                    val delay = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 250L
                        else -> 900L
                    }
                    mainHandler.removeCallbacks(restartRunnable)
                    mainHandler.postDelayed(restartRunnable, delay)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (text.isNotEmpty() && text != lastPartialText) {
                        lastPartialText = text
                        handleRecognizedText(text, isFinal = false)
                    }
                }

                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (text.isNotEmpty()) {
                        handleRecognizedText(text, isFinal = true)
                    } else if (lastPartialText.isNotEmpty()) {
                        handleRecognizedText(lastPartialText, isFinal = true)
                    }
                    lastPartialText = ""
                    if (!stopping.get()) {
                        mainHandler.removeCallbacks(restartRunnable)
                        mainHandler.postDelayed(restartRunnable, 120L)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val srcLang = Languages.sourceById(AppPrefs.sourceLang(this))
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                if (srcLang.speechTag != null) {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, srcLang.speechTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, srcLang.speechTag)
                }
                if (activeAudioSource == AppPrefs.SOURCE_INTERNAL &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    pipeReadPfd != null
                ) {
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipeReadPfd)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                }
            }
            runCatching { sr.startListening(intent) }
                .onFailure {
                    updateStatus("语音识别启动失败")
                    mainHandler.postDelayed(restartRunnable, 1200L)
                }
        }
    }

    private fun handleRecognizedText(text: String, isFinal: Boolean) {
        if (!isFinal && AppPrefs.liveDraftEnabled(this)) {
            subDraft.text = "实时: $text"
            subDraft.visibility = View.VISIBLE
        }
        val now = System.currentTimeMillis()
        if (!isFinal && now - lastTranslateReqAt < 500L) return
        lastTranslateReqAt = now

        val seq = seqGen.incrementAndGet()
        val src = Languages.sourceById(AppPrefs.sourceLang(this))
        val dst = Languages.targetById(AppPrefs.targetLang(this))
        val prefProvider = AppPrefs.provider(this)
        val audioTag = activeAudioSource

        translateExecutor.execute {
            val res = Translator.translate(text, src, dst, prefProvider) ?: return@execute
            mainHandler.post {
                if (stopping.get()) return@post
                if (!isFinal) {
                    if (AppPrefs.liveDraftEnabled(this) && seq >= lastDisplayedSeq) {
                        subDraft.text = "实时: $text ≈ ${res.text}"
                        subDraft.visibility = View.VISIBLE
                    }
                    return@post
                }
                if (text != lastFinalSaved) {
                    lastFinalSaved = text
                    lastDisplayedSeq = seq
                    pushSubtitleLine(text, res.text)
                    updateStatus("${if (audioTag == AppPrefs.SOURCE_INTERNAL) "内录" else "麦克风"} · ${res.providerUsed}")
                    if (AppPrefs.displayMode(this) == AppPrefs.MODE_DANMAKU) {
                        spawnDanmaku(res.text)
                    }
                    saveHistory(
                        sourceLang = src.id,
                        targetLang = dst.id,
                        audioSource = audioTag,
                        provider = res.providerUsed,
                        original = text,
                        translated = res.text
                    )
                }
            }
        }
    }

    private fun spawnDanmaku(text: String) {
        if (!danmakuAdded) return
        val dm = resources.displayMetrics
        val sizeSp = AppPrefs.fontSizeSp(this).toFloat()
        val colorInt = runCatching { Color.parseColor(AppPrefs.textColorHex(this)) }.getOrDefault(Color.WHITE)
        val lane = (danmakuLane++ % 3)
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(colorInt)
            textSize = sizeSp
            setShadowLayer(5f, 0f, 1.5f, Color.argb(220, 0, 0, 0))
            setSingleLine(true)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ((lane * 44 + 8) * dm.density).toInt()
            }
        }
        danmakuView.addView(tv)
        tv.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val screenW = dm.widthPixels.toFloat()
        val endX = -tv.measuredWidth.toFloat() - 60f
        tv.translationX = screenW
        ObjectAnimator.ofFloat(tv, "translationX", screenW, endX).apply {
            duration = (5_500L + (text.length * 90L).coerceAtMost(3_500L))
            interpolator = LinearInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    danmakuView.removeView(tv)
                }
            })
            start()
        }
    }

    private fun stopAudioAndSpeech() {
        pumping.set(false)
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        runCatching { pipeWritePfd?.close() }
        pipeWritePfd = null
        runCatching { pipeReadPfd?.close() }
        pipeReadPfd = null
        runCatching { audioPumpThread?.interrupt() }
        audioPumpThread = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
    }
}
