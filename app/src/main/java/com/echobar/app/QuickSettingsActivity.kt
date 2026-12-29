package com.echobar.app

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.toColorInt

/**
 * Translucent Liquid Glass modal to tweak subtitle layers, font size/style/color, background
 * opacity, live draft preview, and languages right over a running video.
 */
class QuickSettingsActivity : AppCompatActivity() {

    companion object {
        fun launch(context: Context) {
            val intent =
                Intent(context, QuickSettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_quick_settings)

        findViewById<View>(R.id.btnQsClose).setOnClickListener { finish() }
        findViewById<View>(R.id.btnQsDone).setOnClickListener { finish() }

        // Languages
        val btnSrc = findViewById<TextView>(R.id.btnQsSourceLang)
        val btnDst = findViewById<TextView>(R.id.btnQsTargetLang)
        fun refreshLangLabels() {
            btnSrc.text =
                getString(
                    R.string.dropdown,
                    Languages.sourceById(AppPrefs.sourceLang(this)).label.substringBefore(' '),
                )
            btnDst.text =
                getString(
                    R.string.dropdown,
                    Languages.targetById(AppPrefs.targetLang(this)).label.substringBefore(' '),
                )
        }
        refreshLangLabels()

        btnSrc.isEnabled = !CaptureService.isRunning
        btnDst.isEnabled = !CaptureService.isRunning
        btnSrc.setOnClickListener {
            val labels = Languages.SOURCE_OPTIONS.map { it.label }.toTypedArray()
            val cur =
                Languages.SOURCE_OPTIONS.indexOfFirst { it.id == AppPrefs.sourceLang(this) }
                    .coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("选择源语言")
                .setSingleChoiceItems(labels, cur) { dialog, which ->
                    AppPrefs.setSourceLang(this, Languages.SOURCE_OPTIONS[which].id)
                    refreshLangLabels()
                    notifyServiceStyle()
                    dialog.dismiss()
                }
                .show()
        }
        btnDst.setOnClickListener {
            val labels = Languages.TARGET_OPTIONS.map { it.label }.toTypedArray()
            val cur =
                Languages.TARGET_OPTIONS.indexOfFirst { it.id == AppPrefs.targetLang(this) }
                    .coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("选择目标语言")
                .setSingleChoiceItems(labels, cur) { dialog, which ->
                    AppPrefs.setTargetLang(this, Languages.TARGET_OPTIONS[which].id)
                    refreshLangLabels()
                    notifyServiceStyle()
                    dialog.dismiss()
                }
                .show()
        }

        // History layers (1..5)
        val tvLayers = findViewById<TextView>(R.id.tvQsLayersLabel)
        val seekLayers = findViewById<SeekBar>(R.id.seekQsLayers)
        val curLayers = AppPrefs.historyLayers(this)
        tvLayers.text = getString(R.string.layers_label, curLayers)
        seekLayers.progress = (curLayers - 1).coerceIn(0, 4)
        seekLayers.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val layers = progress + 1
                    tvLayers.text = getString(R.string.layers_label, layers)
                    AppPrefs.setHistoryLayers(this@QuickSettingsActivity, layers)
                    notifyServiceStyle()
                }

                override fun onStartTrackingTouch(sb: SeekBar?) = Unit

                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            }
        )

        // Font size (12..28 sp)
        val tvSize = findViewById<TextView>(R.id.tvQsSizeLabel)
        val seekSize = findViewById<SeekBar>(R.id.seekQsSize)
        val curSp = AppPrefs.fontSizeSp(this)
        tvSize.text = getString(R.string.size_label, curSp)
        seekSize.progress = (curSp - 12).coerceIn(0, 16)
        seekSize.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val sp = progress + 12
                    tvSize.text = getString(R.string.size_label, sp)
                    AppPrefs.setFontSizeSp(this@QuickSettingsActivity, sp)
                    notifyServiceStyle()
                }

                override fun onStartTrackingTouch(sb: SeekBar?) = Unit

                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            }
        )

        // Font style
        val rgStyle = findViewById<RadioGroup>(R.id.rgQsFontStyle)
        rgStyle.check(
            when (AppPrefs.fontStyle(this)) {
                AppPrefs.FONT_NORMAL -> R.id.rbQsNormal
                AppPrefs.FONT_ITALIC -> R.id.rbQsItalic
                else -> R.id.rbQsBold
            }
        )
        rgStyle.setOnCheckedChangeListener { _, id ->
            val st =
                when (id) {
                    R.id.rbQsNormal -> AppPrefs.FONT_NORMAL
                    R.id.rbQsItalic -> AppPrefs.FONT_ITALIC
                    else -> AppPrefs.FONT_BOLD
                }
            AppPrefs.setFontStyle(this, st)
            notifyServiceStyle()
        }

        // Color swatches
        buildColorSwatches()

        // Opacity (0..95%)
        val tvOpacity = findViewById<TextView>(R.id.tvQsOpacityLabel)
        val seekOpacity = findViewById<SeekBar>(R.id.seekQsOpacity)
        val curOp = AppPrefs.bgOpacityPct(this)
        tvOpacity.text = getString(R.string.opacity_label, curOp)
        seekOpacity.progress = curOp
        seekOpacity.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    tvOpacity.text = getString(R.string.opacity_label, progress)
                    AppPrefs.setBgOpacityPct(this@QuickSettingsActivity, progress)
                    notifyServiceStyle()
                }

                override fun onStartTrackingTouch(sb: SeekBar?) = Unit

                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            }
        )

        // Toggles
        val checkOrig = findViewById<CheckBox>(R.id.checkQsShowOrig)
        checkOrig.isChecked = AppPrefs.showOriginal(this)
        checkOrig.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setShowOriginal(this, checked)
            notifyServiceStyle()
        }

        val checkDraft = findViewById<CheckBox>(R.id.checkQsLiveDraft)
        checkDraft.isChecked = AppPrefs.liveDraftEnabled(this)
        checkDraft.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setLiveDraftEnabled(this, checked)
            notifyServiceStyle()
        }
    }

    private fun buildColorSwatches() {
        val row = findViewById<LinearLayout>(R.id.qsColorRow)
        val density = resources.displayMetrics.density
        val sizePx = (30 * density).toInt()
        val selectedHex = AppPrefs.textColorHex(this)

        fun render() {
            row.removeAllViews()
            val cur = AppPrefs.textColorHex(this)
            for ((hex, name) in AppPrefs.SUBTITLE_COLOR_PRESETS) {
                val isSel = hex.equals(cur, ignoreCase = true)
                val wrap =
                    LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        layoutParams =
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                val dot =
                    View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
                        background =
                            GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(hex.toColorInt())
                                setStroke(
                                    ((if (isSel) 2.5f else 1f) * density).toInt(),
                                    if (isSel) "#007AFF".toColorInt() else "#66888888".toColorInt(),
                                )
                            }
                    }
                val label =
                    TextView(this).apply {
                        text = name
                        textSize = 10f
                        setTextColor(if (isSel) "#007AFF".toColorInt() else "#888888".toColorInt())
                        setPadding(0, (3 * density).toInt(), 0, 0)
                    }
                wrap.addView(dot)
                wrap.addView(label)
                wrap.setOnClickListener {
                    AppPrefs.setTextColorHex(this, hex)
                    notifyServiceStyle()
                    render()
                }
                row.addView(wrap)
            }
        }
        if (selectedHex.isNotEmpty()) render()
    }

    private fun notifyServiceStyle() {
        if (!CaptureService.isRunning) return
        startService(
            Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_REFRESH_STYLE
            }
        )
    }
}
