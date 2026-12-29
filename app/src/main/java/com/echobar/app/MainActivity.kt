package com.echobar.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnToggleCapture: Button
    private lateinit var permissionRow: View
    private lateinit var tvOverlayTip: TextView
    private lateinit var rgAudioSource: RadioGroup
    private lateinit var rbInternal: RadioButton
    private lateinit var geminiConfigBox: View
    private lateinit var freeProviderBox: View
    private lateinit var etGeminiKey: EditText
    private val testExecutor = Executors.newSingleThreadExecutor()

    private val overlayLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            updateUi()
            if (!Settings.canDrawOverlays(this)) {
                showOverlayHelpDialog()
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val micOk =
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
            if (micOk) {
                continueStartCapture()
            } else {
                Toast.makeText(this, "需要录音权限才能进行语音识别", Toast.LENGTH_SHORT).show()
            }
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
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
        rbInternal = findViewById(R.id.rbInternal)
        geminiConfigBox = findViewById(R.id.geminiConfigBox)
        freeProviderBox = findViewById(R.id.freeProviderBox)
        etGeminiKey = findViewById(R.id.etGeminiKey)

        findViewById<Button>(R.id.btnOpenHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener { openOverlaySettings() }
        findViewById<Button>(R.id.btnOpenAppMgmt).setOnClickListener { openAppManagementSettings() }

        btnToggleCapture.setOnClickListener {
            if (CaptureService.isRunning) {
                startService(
                    Intent(this, CaptureService::class.java).apply {
                        action = CaptureService.ACTION_STOP
                    }
                )
                btnToggleCapture.postDelayed({ updateUi() }, 250L)
            } else {
                requestStartCapture()
            }
        }

        Studio(this).bind()
        setupAudioSource()
        setupEngineAndGemini()
        setupLanguages()
        setupProviderAndStyle()

        CaptureService.statusListener = { _, msg ->
            runOnUiThread {
                if (!CaptureService.isRunning) updateUi()
                tvStatus.text = if (CaptureService.isRunning) "状态：运行中（$msg）" else "状态：未运行"
                btnToggleCapture.text = if (CaptureService.isRunning) "停止实时翻译" else "开启实时翻译"
            }
        }
        updateUi()
    }

    override fun onResume() {
        super.onResume()
        findViewById<RadioGroup>(R.id.rgDisplayMode)
            .check(
                if (AppPrefs.displayMode(this) == AppPrefs.MODE_DANMAKU) R.id.rbDanmaku
                else R.id.rbSubtitle
            )
        if (TileRequest.pending) {
            TileRequest.pending = false
            btnToggleCapture.post { btnToggleCapture.performClick() }
        }
        updateUi()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onDestroy() {
        CaptureService.statusListener = null
        testExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun setupAudioSource() {
        val current = AppPrefs.audioSource(this)
        rgAudioSource.check(
            if (current == AppPrefs.SOURCE_INTERNAL) R.id.rbInternal else R.id.rbMic
        )
        rgAudioSource.setOnCheckedChangeListener { _, checkedId ->
            val v =
                if (checkedId == R.id.rbInternal) AppPrefs.SOURCE_INTERNAL else AppPrefs.SOURCE_MIC
            val isGemini = AppPrefs.engineMode(this) == AppPrefs.ENGINE_GEMINI
            val minInternal =
                if (isGemini || AppPrefs.engineMode(this) == AppPrefs.LOCAL) Build.VERSION_CODES.Q
                else Build.VERSION_CODES.TIRAMISU
            if (v == AppPrefs.SOURCE_INTERNAL && Build.VERSION.SDK_INT < minInternal) {
                val ver =
                    if (isGemini || AppPrefs.engineMode(this) == AppPrefs.LOCAL) "Android 10+"
                    else "Android 13+"
                Toast.makeText(this, "当前模式系统内录需 $ver", Toast.LENGTH_LONG).show()
            }
            AppPrefs.setAudioSource(this, v)
        }
    }

    private fun setupEngineAndGemini() {
        val rgEngine = findViewById<RadioGroup>(R.id.rgEngineMode)
        val isGemini = AppPrefs.engineMode(this) == AppPrefs.ENGINE_GEMINI
        rgEngine.check(
            when (AppPrefs.engineMode(this)) {
                AppPrefs.LOCAL -> R.id.rbLocal
                AppPrefs.ENGINE_GEMINI -> R.id.rbEngineGemini
                else -> R.id.rbEngineFree
            }
        )
        syncEngineVisibility(isGemini)

        rgEngine.setOnCheckedChangeListener { _, id ->
            val mode =
                when (id) {
                    R.id.rbLocal -> AppPrefs.LOCAL
                    R.id.rbEngineGemini -> AppPrefs.ENGINE_GEMINI
                    else -> AppPrefs.ENGINE_FREE_SYSTEM
                }
            AppPrefs.setEngineMode(this, mode)
            syncEngineVisibility(mode == AppPrefs.ENGINE_GEMINI)
        }

        etGeminiKey.setText(AppPrefs.geminiApiKey(this))
        etGeminiKey.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(
                    s: CharSequence?,
                    start: Int,
                    count: Int,
                    after: Int,
                ) = Unit

                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
                    Unit

                override fun afterTextChanged(s: Editable?) {
                    AppPrefs.setGeminiApiKey(this@MainActivity, s?.toString().orEmpty())
                }
            }
        )

        var keyVisible = false
        val btnVis = findViewById<TextView>(R.id.btnToggleKeyVis)
        btnVis.setOnClickListener {
            keyVisible = !keyVisible
            etGeminiKey.inputType =
                if (keyVisible) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
            etGeminiKey.setSelection(etGeminiKey.text?.length ?: 0)
            btnVis.text = if (keyVisible) "隐藏" else "显示"
        }

        val btnPickModel = findViewById<TextView>(R.id.btnPickGeminiModel)
        val btnTest = findViewById<Button>(R.id.btnTestGemini)
        val tvTestStatus = findViewById<TextView>(R.id.tvGeminiStatus)
        var modelList = AppPrefs.cachedGeminiModels(this)

        fun renderSelectedModel(model: String) {
            btnPickModel.text = getString(R.string.dropdown, model)
        }
        renderSelectedModel(AppPrefs.geminiModel(this))

        btnPickModel.setOnClickListener {
            val items = modelList.toTypedArray()
            var checkedIdx = modelList.indexOf(AppPrefs.geminiModel(this)).coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("选择 Gemini 模型（共 ${items.size} 个）")
                .setSingleChoiceItems(items, checkedIdx) { _, which -> checkedIdx = which }
                .setPositiveButton("确认切换") { _, _ ->
                    val chosen = items.getOrNull(checkedIdx) ?: return@setPositiveButton

                    refreshRunningStyle()
                    val key = etGeminiKey.text?.toString()?.trim().orEmpty()
                    if (key.isEmpty()) {
                        AppPrefs.setGeminiModel(this, chosen)
                        renderSelectedModel(chosen)
                        tvTestStatus.text = getString(R.string.model_changed, chosen)
                        return@setPositiveButton
                    }
                    tvTestStatus.text = getString(R.string.model_testing, chosen)
                    testExecutor.execute {
                        val pingErr = GeminiAudioTranslator.testConnection(key, chosen)
                        runOnUiThread {
                            if (isDestroyed || isFinishing) return@runOnUiThread
                            if (pingErr == null) {
                                AppPrefs.setGeminiModel(this, chosen)
                                renderSelectedModel(chosen)
                            }
                            tvTestStatus.text =
                                if (pingErr == null) {
                                    "已确认切换并可用：$chosen"
                                } else {
                                    "保留原模型，$chosen 测试失败：$pingErr"
                                }
                            Toast.makeText(
                                    this,
                                    if (pingErr == null) "已切换：$chosen" else "该模型测试失败",
                                    Toast.LENGTH_SHORT,
                                )
                                .show()
                        }
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        btnTest.setOnClickListener {
            val key = etGeminiKey.text?.toString()?.trim().orEmpty()
            if (key.isEmpty()) {
                tvTestStatus.text = getString(R.string.missing_key)
                return@setOnClickListener
            }
            AppPrefs.setGeminiApiKey(this, key)
            btnTest.isEnabled = false
            btnTest.text = "测试中..."
            tvTestStatus.text = getString(R.string.fetch_models)

            testExecutor.execute {
                val (models, listErr) = GeminiAudioTranslator.fetchAvailableFlashModels(key)
                if (listErr != null || models.isEmpty()) {
                    val curModel = AppPrefs.geminiModel(this)
                    val pingErr = GeminiAudioTranslator.testConnection(key, curModel)
                    runOnUiThread {
                        btnTest.isEnabled = true
                        btnTest.text = "拉取并测试"
                        tvTestStatus.text =
                            if (pingErr == null) {
                                "连接正常（当前模型：$curModel）"
                            } else {
                                "失败：$pingErr（列表错误：${listErr ?: "无"}）"
                            }
                    }
                    return@execute
                }
                val chosen =
                    AppPrefs.geminiModel(this).takeIf { it in models }
                        ?: models.firstOrNull { it.contains("flash-lite") }
                        ?: models.first()
                val pingErr = GeminiAudioTranslator.testConnection(key, chosen)
                runOnUiThread {
                    btnTest.isEnabled = true
                    btnTest.text = "拉取并测试"
                    modelList = models
                    AppPrefs.setCachedGeminiModels(this, models)
                    if (pingErr == null && !isDestroyed) {
                        AppPrefs.setGeminiModel(this, chosen)
                        renderSelectedModel(chosen)
                    }

                    refreshRunningStyle()
                    tvTestStatus.text =
                        if (pingErr == null) {
                            "连接成功！共 ${models.size} 个模型（点上方胶囊查看全部并切换），当前：$chosen"
                        } else {
                            "已拉取 ${models.size} 个模型，但测试 $chosen 失败：$pingErr"
                        }
                }
            }
        }

        val rgStyle = findViewById<RadioGroup>(R.id.rgTranslateStyle)
        rgStyle.check(
            when (AppPrefs.translateStyle(this)) {
                AppPrefs.STYLE_CINEMA -> R.id.rbStyleCinema
                AppPrefs.STYLE_FORMAL -> R.id.rbStyleFormal
                else -> R.id.rbStyleNatural
            }
        )
        rgStyle.setOnCheckedChangeListener { _, id ->
            val style =
                when (id) {
                    R.id.rbStyleCinema -> AppPrefs.STYLE_CINEMA
                    R.id.rbStyleFormal -> AppPrefs.STYLE_FORMAL
                    else -> AppPrefs.STYLE_NATURAL
                }
            AppPrefs.setTranslateStyle(this, style)
        }
    }

    private fun syncEngineVisibility(isGemini: Boolean) {
        geminiConfigBox.visibility = if (isGemini) View.VISIBLE else View.GONE
        freeProviderBox.visibility = if (isGemini) View.GONE else View.VISIBLE
        rbInternal.text =
            if (isGemini || AppPrefs.engineMode(this) == AppPrefs.LOCAL) {
                "系统内录（抓取应用/视频声音，Android 10+，受来源限制）"
            } else {
                "系统内录（抓取应用/视频声音，免 Key 需 Android 13+）"
            }
    }

    private fun setupLanguages() {
        val srcSpinner = findViewById<Spinner>(R.id.spinnerSourceLang)
        val dstSpinner = findViewById<Spinner>(R.id.spinnerTargetLang)

        srcSpinner.adapter =
            ArrayAdapter(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                Languages.SOURCE_OPTIONS.map { it.label },
            )
        dstSpinner.adapter =
            ArrayAdapter(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                Languages.TARGET_OPTIONS.map { it.label },
            )

        val srcIdx =
            Languages.SOURCE_OPTIONS.indexOfFirst { it.id == AppPrefs.sourceLang(this) }
                .coerceAtLeast(0)
        val dstIdx =
            Languages.TARGET_OPTIONS.indexOfFirst { it.id == AppPrefs.targetLang(this) }
                .coerceAtLeast(0)
        srcSpinner.setSelection(srcIdx)
        dstSpinner.setSelection(dstIdx)

        srcSpinner.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long,
                ) {
                    AppPrefs.setSourceLang(this@MainActivity, Languages.SOURCE_OPTIONS[position].id)
                    refreshRunningStyle()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        dstSpinner.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long,
                ) {
                    AppPrefs.setTargetLang(this@MainActivity, Languages.TARGET_OPTIONS[position].id)
                    refreshRunningStyle()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
    }

    private fun setupProviderAndStyle() {
        val rgProvider = findViewById<RadioGroup>(R.id.rgProvider)
        rgProvider.check(
            if (AppPrefs.provider(this) == AppPrefs.PROVIDER_GOOGLE) R.id.rbGoogle else R.id.rbBing
        )
        rgProvider.setOnCheckedChangeListener { _, id ->
            AppPrefs.setProvider(
                this,
                if (id == R.id.rbGoogle) AppPrefs.PROVIDER_GOOGLE else AppPrefs.PROVIDER_BING,
            )
            refreshRunningStyle()
        }

        val rgMode = findViewById<RadioGroup>(R.id.rgDisplayMode)
        rgMode.check(
            if (AppPrefs.displayMode(this) == AppPrefs.MODE_DANMAKU) R.id.rbDanmaku
            else R.id.rbSubtitle
        )
        rgMode.setOnCheckedChangeListener { _, id ->
            AppPrefs.setDisplayMode(
                this,
                if (id == R.id.rbDanmaku) AppPrefs.MODE_DANMAKU else AppPrefs.MODE_SUBTITLE,
            )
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
            val s =
                when (id) {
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

        findViewById<Button>(R.id.btnCustomizeOverlay).setOnClickListener {
            QuickSettingsActivity.launch(this)
        }
    }

    private fun refreshRunningStyle() {
        if (!CaptureService.isRunning) return
        startService(
            Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_REFRESH_STYLE
            }
        )
    }

    private fun requestStartCapture() {
        if (FileTranslation.busy) {
            Toast.makeText(this, "请先结束文件翻译", Toast.LENGTH_SHORT).show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
            openOverlaySettings()
            return
        }
        if (
            AppPrefs.engineMode(this) == AppPrefs.ENGINE_GEMINI &&
                AppPrefs.geminiApiKey(this).isBlank()
        ) {
            Toast.makeText(this, "请先填写 Gemini API Key", Toast.LENGTH_LONG).show()
            return
        }
        if (
            AppPrefs.engineMode(this) == AppPrefs.ENGINE_FREE_SYSTEM &&
                !android.speech.SpeechRecognizer.isRecognitionAvailable(this)
        ) {
            Toast.makeText(this, "缺少系统语音服务，西语请切换本地识别，其他语言可用 Gemini", Toast.LENGTH_LONG).show()
            return
        }
        if (AppPrefs.engineMode(this) == AppPrefs.LOCAL && AppPrefs.sourceLang(this) != "es") {
            Toast.makeText(this, "本地模型仅支持西语，请切换源语言或引擎", Toast.LENGTH_LONG).show()
            return
        }
        val missing = mutableListOf<String>()
        if (
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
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
        val isGemini = AppPrefs.engineMode(this) == AppPrefs.ENGINE_GEMINI
        val minInternal =
            if (isGemini || AppPrefs.engineMode(this) == AppPrefs.LOCAL) Build.VERSION_CODES.Q
            else Build.VERSION_CODES.TIRAMISU
        if (
            AppPrefs.audioSource(this) == AppPrefs.SOURCE_INTERNAL &&
                Build.VERSION.SDK_INT < minInternal
        ) {
            Toast.makeText(this, "当前系统不支持此内录模式，请改选麦克风", Toast.LENGTH_LONG).show()
            return
        }
        val wantInternal =
            AppPrefs.audioSource(this) == AppPrefs.SOURCE_INTERNAL &&
                Build.VERSION.SDK_INT >= minInternal
        if (wantInternal) {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            launchCaptureService(RESULT_CANCELED, null)
        }
    }

    private fun launchCaptureService(projCode: Int, projData: Intent?) {
        val intent =
            Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_PROJECTION_CODE, projCode)
                if (projData != null) putExtra(CaptureService.EXTRA_PROJECTION_DATA, projData)
            }
        ContextCompat.startForegroundService(this, intent)
        btnToggleCapture.postDelayed({ updateUi() }, 350L)
    }

    private fun openOverlaySettings() {
        val intent =
            Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.fromParts("package", packageName, null),
                )
                .apply { addCategory(Intent.CATEGORY_DEFAULT) }
        runCatching { overlayLauncher.launch(intent) }.onFailure { openAppManagementSettings() }
    }

    private fun openAppManagementSettings() {
        val intent =
            Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        runCatching {
                startActivity(intent)
                Toast.makeText(this, "请在列表中找到「声幕」点进去设置", Toast.LENGTH_LONG).show()
            }
            .onFailure {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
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
        listOf(
                R.id.rbMic,
                R.id.rbInternal,
                R.id.rbEngineFree,
                R.id.rbEngineGemini,
                R.id.rbLocal,
                R.id.spinnerSourceLang,
                R.id.spinnerTargetLang,
                R.id.btnPickGeminiModel,
                R.id.btnTestGemini,
                R.id.etGeminiKey,
            )
            .forEach { findViewById<View>(it).isEnabled = !CaptureService.isRunning }
        val activeModel =
            if (AppPrefs.engineMode(this) == AppPrefs.ENGINE_GEMINI) {
                " · ${AppPrefs.geminiModel(this)}"
            } else {
                " · ${if (AppPrefs.provider(this) == AppPrefs.PROVIDER_GOOGLE) "Google" else "Bing"}"
            }
        tvStatus.text =
            if (CaptureService.isRunning) "状态：${CaptureService.state}" else "状态：未运行$activeModel"
        btnToggleCapture.text = if (CaptureService.isRunning) "停止实时翻译" else "开启实时翻译"
    }
}
