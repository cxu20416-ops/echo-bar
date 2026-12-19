package com.echobar.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnToggleCapture: Button
    private lateinit var permissionRow: View
    private lateinit var tvOverlayTip: TextView
    private lateinit var rgAudioSource: RadioGroup

    private val overlayLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updateUi()
        if (!Settings.canDrawOverlays(this)) {
            showOverlayHelpDialog()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            continueStartCapture()
        } else {
            Toast.makeText(this, "需要录音权限才能进行语音识别", Toast.LENGTH_SHORT).show()
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            launchCaptureService(result.resultCode, result.data)
        } else {
            Toast.makeText(this, "已取消系统内录授权", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        btnToggleCapture = findViewById(R.id.btnToggleCapture)
        permissionRow = findViewById(R.id.permissionRow)
        tvOverlayTip = findViewById(R.id.tvOverlayTip)
        rgAudioSource = findViewById(R.id.rgAudioSource)

        findViewById<Button>(R.id.btnOpenHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener { openOverlaySettings() }
        findViewById<Button>(R.id.btnOpenAppMgmt).setOnClickListener { openAppManagementSettings() }

        btnToggleCapture.setOnClickListener {
            if (CaptureService.isRunning) {
                startService(Intent(this, CaptureService::class.java).apply {
                    action = CaptureService.ACTION_STOP
                })
                btnToggleCapture.postDelayed({ updateUi() }, 250L)
            } else {
                requestStartCapture()
            }
        }

        setupAudioSource()
        setupLanguages()
        setupProviderAndStyle()

        CaptureService.statusListener = { _, msg ->
            runOnUiThread {
                tvStatus.text = if (CaptureService.isRunning) "状态：运行中（$msg）" else "状态：未运行"
                btnToggleCapture.text = if (CaptureService.isRunning) "停止实时翻译" else "开启实时翻译"
            }
        }
        updateUi()
    }

    override fun onResume() {
        super.onResume()
        updateUi()
    }

    override fun onDestroy() {
        CaptureService.statusListener = null
        super.onDestroy()
    }

    private fun setupAudioSource() {
        val current = AppPrefs.audioSource(this)
        rgAudioSource.check(if (current == AppPrefs.SOURCE_INTERNAL) R.id.rbInternal else R.id.rbMic)
        rgAudioSource.setOnCheckedChangeListener { _, checkedId ->
            val v = if (checkedId == R.id.rbInternal) AppPrefs.SOURCE_INTERNAL else AppPrefs.SOURCE_MIC
            if (v == AppPrefs.SOURCE_INTERNAL && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(
                    this,
                    "免 Key 系统内录直灌语音识别需 Android 13+，当前系统建议使用麦克风模式",
                    Toast.LENGTH_LONG
                ).show()
            }
            AppPrefs.setAudioSource(this, v)
        }
    }

    private fun setupLanguages() {
        val srcSpinner = findViewById<Spinner>(R.id.spinnerSourceLang)
        val dstSpinner = findViewById<Spinner>(R.id.spinnerTargetLang)

        srcSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            Languages.SOURCE_OPTIONS.map { it.label }
        )
        dstSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            Languages.TARGET_OPTIONS.map { it.label }
        )

        val srcIdx = Languages.SOURCE_OPTIONS.indexOfFirst { it.id == AppPrefs.sourceLang(this) }.coerceAtLeast(0)
        val dstIdx = Languages.TARGET_OPTIONS.indexOfFirst { it.id == AppPrefs.targetLang(this) }.coerceAtLeast(0)
        srcSpinner.setSelection(srcIdx)
        dstSpinner.setSelection(dstIdx)

        srcSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                AppPrefs.setSourceLang(this@MainActivity, Languages.SOURCE_OPTIONS[position].id)
                refreshRunningStyle()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        dstSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                AppPrefs.setTargetLang(this@MainActivity, Languages.TARGET_OPTIONS[position].id)
                refreshRunningStyle()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun setupProviderAndStyle() {
        val rgProvider = findViewById<RadioGroup>(R.id.rgProvider)
        rgProvider.check(if (AppPrefs.provider(this) == AppPrefs.PROVIDER_GOOGLE) R.id.rbGoogle else R.id.rbBing)
        rgProvider.setOnCheckedChangeListener { _, id ->
            AppPrefs.setProvider(this, if (id == R.id.rbGoogle) AppPrefs.PROVIDER_GOOGLE else AppPrefs.PROVIDER_BING)
            refreshRunningStyle()
        }

        val rgMode = findViewById<RadioGroup>(R.id.rgDisplayMode)
        rgMode.check(if (AppPrefs.displayMode(this) == AppPrefs.MODE_DANMAKU) R.id.rbDanmaku else R.id.rbSubtitle)
        rgMode.setOnCheckedChangeListener { _, id ->
            AppPrefs.setDisplayMode(this, if (id == R.id.rbDanmaku) AppPrefs.MODE_DANMAKU else AppPrefs.MODE_SUBTITLE)
            refreshRunningStyle()
        }

        val rgSize = findViewById<RadioGroup>(R.id.rgFontSize)
        rgSize.check(
            when (AppPrefs.fontSize(this)) {
                AppPrefs.SIZE_SMALL -> R.id.rbSizeSmall
                AppPrefs.SIZE_LARGE -> R.id.rbSizeLarge
                else -> R.id.rbSizeMedium
            }
        )
        rgSize.setOnCheckedChangeListener { _, id ->
            val s = when (id) {
                R.id.rbSizeSmall -> AppPrefs.SIZE_SMALL
                R.id.rbSizeLarge -> AppPrefs.SIZE_LARGE
                else -> AppPrefs.SIZE_MEDIUM
            }
            AppPrefs.setFontSize(this, s)
            refreshRunningStyle()
        }

        val checkOrig = findViewById<CheckBox>(R.id.checkShowOriginal)
        checkOrig.isChecked = AppPrefs.showOriginal(this)
        checkOrig.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setShowOriginal(this, checked)
            refreshRunningStyle()
        }
    }

    private fun refreshRunningStyle() {
        if (!CaptureService.isRunning) return
        startService(Intent(this, CaptureService::class.java).apply {
            action = CaptureService.ACTION_REFRESH_STYLE
        })
    }

    private fun requestStartCapture() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
            openOverlaySettings()
            return
        }
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        continueStartCapture()
    }

    private fun continueStartCapture() {
        val wantInternal = AppPrefs.audioSource(this) == AppPrefs.SOURCE_INTERNAL &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        if (wantInternal) {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            launchCaptureService(RESULT_CANCELED, null)
        }
    }

    private fun launchCaptureService(projCode: Int, projData: Intent?) {
        val intent = Intent(this, CaptureService::class.java).apply {
            action = CaptureService.ACTION_START
            putExtra(CaptureService.EXTRA_PROJECTION_CODE, projCode)
            if (projData != null) putExtra(CaptureService.EXTRA_PROJECTION_DATA, projData)
        }
        ContextCompat.startForegroundService(this, intent)
        btnToggleCapture.postDelayed({ updateUi() }, 350L)
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.fromParts("package", packageName, null)
        ).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        runCatching { overlayLauncher.launch(intent) }
            .onFailure { openAppManagementSettings() }
    }

    private fun openAppManagementSettings() {
        val intent = Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            startActivity(intent)
            Toast.makeText(this, "请在列表中找到「声幕」点进去设置", Toast.LENGTH_LONG).show()
        }.onFailure {
            runCatching {
                startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    private fun showOverlayHelpDialog() {
        AlertDialog.Builder(this)
            .setTitle("悬浮窗权限受限？")
            .setMessage(
                "若开关呈灰色或提示受限：\n" +
                    "1. 点「打开应用管理」找到「声幕」\n" +
                    "2. 点右上角「⋮」→「允许受限制的设置」\n" +
                    "3. 返回后再点「授权悬浮窗」开启即可"
            )
            .setPositiveButton("打开应用管理") { _, _ -> openAppManagementSettings() }
            .setNegativeButton("重试授权") { _, _ -> openOverlaySettings() }
            .show()
    }

    private fun updateUi() {
        val granted = Settings.canDrawOverlays(this)
        permissionRow.visibility = if (granted) View.GONE else View.VISIBLE
        tvOverlayTip.visibility = if (granted) View.GONE else View.VISIBLE
        tvStatus.text = if (CaptureService.isRunning) "状态：运行中" else "状态：未运行"
        btnToggleCapture.text = if (CaptureService.isRunning) "停止实时翻译" else "开启实时翻译"
    }
}
