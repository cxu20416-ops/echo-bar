package com.echobar.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import androidx.core.graphics.toColorInt

class CaptionOverlay(
    private val service: CaptureService,
    private val stopSelf: () -> Unit,
    private val pause: () -> Unit,
) : android.content.ContextWrapper(service) {
    private val handler = Handler(Looper.getMainLooper())
    private val lanes = LongArray(3)
    private var speed = 0f
    private var dismissCallback: Runnable? = null
    private val fade = Runnable {
        if (AppPrefs.sp(this).getBoolean("fade", true)) {
            listOf(subOriginal, subTranslated, subHistoryContainer, subDraft).forEach {
                it.visibility = View.GONE
            }
        }
    }

    fun status(text: String) {
        subStatus.text = text
        subtitleView.findViewById<TextView>(R.id.pauseLive).text =
            getString(if (service.paused) R.string.resume_live else R.string.pause_live)
    }

    fun draft(text: String) {
        handler.removeCallbacks(fade)
        subDraft.text = text
        subDraft.visibility = View.VISIBLE
        handler.postDelayed(fade, 6500)
    }

    fun present(line: Caption) {
        pushSubtitleLine(line.original, line.translated.ifBlank { line.original })
        if (AppPrefs.displayMode(this) == AppPrefs.MODE_DANMAKU) spawnDanmaku(currentTranslated)
    }

    fun resize() {
        dismissCallback?.let { handler.removeCallbacks(it) }
        removeOverlays()
        initOverlays()
        applyOverlayModeAndStyle()
    }

    fun hide(hidden: Boolean) {
        if (hidden) dismissCallback?.let { handler.removeCallbacks(it) }
        listOf(subtitleView, lockPillView, danmakuView, danmakuCtrlView).forEach {
            it.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        removeOverlays()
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

    private var currentOriginal: String = ""
    private var currentTranslated: String = ""
    private val subtitleHistory = ArrayDeque<Pair<String, String>>()

    init {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        initOverlays()
    }

    private fun langPairShort(): String {
        val s = Languages.sourceById(AppPrefs.sourceLang(this)).label.take(1)
        val d = Languages.targetById(AppPrefs.targetLang(this)).label.take(1)
        return "$s→$d"
    }

    private fun pushSubtitleLine(original: String, translated: String) {
        if (currentTranslated.isNotBlank()) {
            subtitleHistory.addLast(currentOriginal to currentTranslated)
            while (subtitleHistory.size > 6) subtitleHistory.removeFirst()
        }
        currentOriginal = original
        currentTranslated = translated
        handler.removeCallbacks(fade)
        handler.postDelayed(fade, 6500)
        renderSubtitleLayers()
        subDraft.visibility = View.GONE
        subDraft.text = ""
    }

    private fun renderSubtitleLayers() {
        val maxLayers = AppPrefs.historyLayers(this)
        val showOrig = AppPrefs.showOriginal(this)
        val baseSp = AppPrefs.fontSizeSp(this).toFloat()
        val colorInt =
            runCatching { AppPrefs.textColorHex(this).toColorInt() }.getOrDefault(Color.WHITE)
        val tfStyle =
            when (AppPrefs.fontStyle(this)) {
                AppPrefs.FONT_ITALIC -> Typeface.ITALIC
                AppPrefs.FONT_BOLD -> Typeface.BOLD
                else -> Typeface.NORMAL
            }

        // Previous lines (maxLayers - 1)
        val prevCount =
            (maxLayers - 1).coerceIn(0, if (resources.configuration.orientation == 2) 1 else 4)
        val prevSlice =
            if (prevCount > 0) subtitleHistory.toList().takeLast(prevCount) else emptyList()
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
                val tv =
                    TextView(this).apply {
                        text = lineText
                        textSize = (baseSp - 3f).coerceAtLeast(11f)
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

        subOriginal.visibility =
            if (showOrig && currentOriginal.isNotBlank()) View.VISIBLE else View.GONE
        subOriginal.text = currentOriginal
        val prefs = AppPrefs.sp(this)
        subOriginal.textSize = prefs.getInt("origSize", 14).coerceAtLeast(11).toFloat()
        subOriginal.setTextColor(prefs.getInt("origColor", Color.LTGRAY))
        val parent = subOriginal.parent as LinearLayout
        val first = minOf(parent.indexOfChild(subOriginal), parent.indexOfChild(subTranslated))
        val top = if (prefs.getBoolean("swap", false)) subTranslated else subOriginal
        if (parent.getChildAt(first) !== top) {
            parent.removeView(top)
            parent.addView(top, first)
        }
        subTranslated.visibility = View.VISIBLE

        subTranslated.text = currentTranslated.ifBlank { getString(R.string.sub_translated) }
        subTranslated.textSize = baseSp
        subTranslated.setTextColor(colorInt)
        subTranslated.setTypeface(null, tfStyle)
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
        // WindowManager receives its own LayoutParams. Resolve XML sizes without attaching.
        val host = FrameLayout(this)
        val dm = resources.displayMetrics
        lanes.fill(0)

        subtitleView = inflater.inflate(R.layout.overlay_subtitle, host, false)
        subToolbar = subtitleView.findViewById(R.id.subToolbar)
        subHistoryContainer = subtitleView.findViewById(R.id.subHistoryContainer)
        btnSubLang = subtitleView.findViewById(R.id.btnSubLang)
        btnSubLock = subtitleView.findViewById(R.id.btnSubLock)
        subStatus = subtitleView.findViewById(R.id.subStatus)
        subOriginal = subtitleView.findViewById(R.id.subOriginal)
        subTranslated = subtitleView.findViewById(R.id.subTranslated)
        subDraft = subtitleView.findViewById(R.id.subDraft)

        val barWidth = (dm.widthPixels * 0.92f).toInt()
        subtitleParams =
            WindowManager.LayoutParams(
                    barWidth,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                )
                .apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (dm.widthPixels - barWidth) / 2
                    y = (dm.heightPixels * 0.70f).toInt()
                }

        // Tiny touchable unlock pill shown at the top-left corner when locked.
        lockPillView = inflater.inflate(R.layout.overlay_lock_pill, host, false)
        lockPillParams =
            WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                )
                .apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = subtitleParams.x
                    y = (subtitleParams.y - (32 * dm.density).toInt()).coerceAtLeast(0)
                }
        lockPillView.setOnClickListener {
            AppPrefs.setOverlayLocked(this, false)
            applyOverlayModeAndStyle()
            Toast.makeText(this, "字幕条已解锁", Toast.LENGTH_SHORT).show()
        }

        subtitleView.findViewById<TextView>(R.id.pauseLive).setOnClickListener { pause() }
        val scale =
            android.view.ScaleGestureDetector(
                this,
                object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                        val width =
                            (subtitleParams.width * d.scaleFactor)
                                .toInt()
                                .coerceIn(
                                    minOf(dm.widthPixels, (300 * dm.density).toInt()),
                                    dm.widthPixels,
                                )
                        subtitleParams.width = width
                        subtitleParams.x = (dm.widthPixels - width) / 2
                        AppPrefs.setFontSizeSp(
                            this@CaptionOverlay,
                            (AppPrefs.fontSizeSp(this@CaptionOverlay) * d.scaleFactor).toInt(),
                        )
                        renderSubtitleLayers()
                        if (subtitleAdded)
                            windowManager.updateViewLayout(subtitleView, subtitleParams)
                        return true
                    }
                },
            )
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        var multiTouch = false
        var moved = false
        var longPressed = false
        subtitleView.setOnClickListener {
            if (!AppPrefs.overlayLocked(this)) {
                renderSubtitleLayers()
                handler.removeCallbacks(fade)
                handler.postDelayed(fade, 6000)
            }
        }
        subtitleView.setOnLongClickListener {
            if (currentOriginal.isBlank() || AppPrefs.overlayLocked(this)) false
            else {
                startActivity(
                    Intent(service, HistoryActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("study", true)
                )
                true
            }
        }
        subtitleView.setOnTouchListener { view, e ->
            if (AppPrefs.overlayLocked(this)) return@setOnTouchListener false
            scale.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                multiTouch = false
                moved = false
                longPressed = false
            }
            if (e.pointerCount > 1 || scale.isInProgress) multiTouch = true
            if (multiTouch || e.actionMasked == MotionEvent.ACTION_CANCEL || longPressed) {
                dismissCallback?.let { handler.removeCallbacks(it) }
                return@setOnTouchListener true
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dismissCallback = Runnable { longPressed = view.performLongClick() }
                    handler.postDelayed(
                        dismissCallback!!,
                        android.view.ViewConfiguration.getLongPressTimeout().toLong(),
                    )
                    startX = subtitleParams.x
                    startY = subtitleParams.y
                    downRawX = e.rawX
                    downRawY = e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && kotlin.math.hypot(e.rawX - downRawX, e.rawY - downRawY) <= slop)
                        return@setOnTouchListener true
                    moved = true
                    dismissCallback?.let { handler.removeCallbacks(it) }
                    subtitleParams.x =
                        (startX + (e.rawX - downRawX).toInt()).coerceIn(
                            0,
                            (dm.widthPixels - subtitleParams.width).coerceAtLeast(0),
                        )
                    subtitleParams.y =
                        (startY + (e.rawY - downRawY).toInt()).coerceIn(
                            0,
                            (dm.heightPixels - (80 * dm.density).toInt()).coerceAtLeast(0),
                        )
                    if (subtitleAdded) windowManager.updateViewLayout(subtitleView, subtitleParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    dismissCallback?.let { handler.removeCallbacks(it) }
                    if (!moved && kotlin.math.hypot(e.rawX - downRawX, e.rawY - downRawY) <= slop) {
                        view.performClick()
                    } else if (
                        downRawY - e.rawY > 115 * dm.density &&
                            kotlin.math.abs(e.rawX - downRawX) < 55 * dm.density
                    ) {
                        subtitleParams.y = startY
                        windowManager.updateViewLayout(subtitleView, subtitleParams)
                        startActivity(
                            Intent(this, HistoryActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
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
        danmakuView = inflater.inflate(R.layout.overlay_danmaku, host, false) as FrameLayout
        danmakuParams =
            WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    (150 * dm.density).toInt(),
                    overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                )
                .apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = 0
                    y = (dm.heightPixels * 0.12f).toInt()
                }

        danmakuCtrlView = inflater.inflate(R.layout.overlay_danmaku_ctrl, host, false)
        danmakuCtrlParams =
            WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                )
                .apply {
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

    fun applyOverlayModeAndStyle() {
        val isDanmaku = AppPrefs.displayMode(this) == AppPrefs.MODE_DANMAKU
        val locked = AppPrefs.overlayLocked(this)
        val opacityPct = AppPrefs.bgOpacityPct(this)
        val density = resources.displayMetrics.density

        // Dynamic frosted glass background opacity
        val bgAlpha = (opacityPct * 255 / 100).coerceIn(0, 245)
        val strokeAlpha = (opacityPct * 80 / 100).coerceIn(0, 90)
        subtitleView.background =
            GradientDrawable().apply {
                cornerRadius = 20f * density
                setColor(Color.argb(bgAlpha, 16, 20, 30))
                if (strokeAlpha > 0) {
                    setStroke((1f * density).toInt(), Color.argb(strokeAlpha, 255, 255, 255))
                }
            }

        btnSubLang.text = getString(R.string.dropdown, langPairShort())
        btnSubLock.text = if (locked) "🔒" else "🔓"
        subtitleView.isClickable = !locked
        subtitleView.isLongClickable = !locked
        subToolbar.visibility = if (locked) View.GONE else View.VISIBLE
        if (!AppPrefs.liveDraftEnabled(this)) {
            subDraft.visibility = View.GONE
            subDraft.text = ""
        }

        subtitleParams.flags =
            if (locked) {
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
        if (!(if (isDanmaku) danmakuAdded else subtitleAdded)) {
            Toast.makeText(this, "浮窗不可用，请检查权限", Toast.LENGTH_LONG).show()
            stopSelf()
        }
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

    private fun spawnDanmaku(text: String) {
        if (!danmakuAdded) return
        val dm = resources.displayMetrics
        val sizeSp = AppPrefs.fontSizeSp(this).toFloat()
        val colorInt =
            runCatching { AppPrefs.textColorHex(this).toColorInt() }.getOrDefault(Color.WHITE)
        val now = android.os.SystemClock.elapsedRealtime()
        val lane = lanes.indices.minBy { lanes[it] }
        val delay = (lanes[lane] - now).coerceAtLeast(0)
        if (delay > 3500) return
        if (lanes.all { it <= now })
            speed = dm.density * AppPrefs.sp(this).getInt("speed", 85) / 1000f
        val tv =
            TextView(this).apply {
                this.text = text
                setTextColor(colorInt)
                textSize = sizeSp
                setShadowLayer(5f, 0f, 1.5f, Color.argb(220, 0, 0, 0))
                setSingleLine(true)
                layoutParams =
                    FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                        )
                        .apply { topMargin = ((lane * 44 + 8) * dm.density).toInt() }
            }
        danmakuView.addView(tv)
        tv.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val screenW = dm.widthPixels.toFloat()
        val endX = -tv.measuredWidth.toFloat() - 60f
        tv.layoutParams.width = tv.measuredWidth
        lanes[lane] = now + delay + ((tv.measuredWidth + 32 * dm.density) / speed).toLong()
        tv.translationX = screenW
        ObjectAnimator.ofFloat(tv, "translationX", screenW, endX).apply {
            startDelay = delay
            duration = ((screenW - endX) / speed).toLong()
            interpolator = LinearInterpolator()
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        danmakuView.removeView(tv)
                    }
                }
            )
            start()
        }
    }
}
