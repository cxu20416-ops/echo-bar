package com.echobar.app

import android.app.PendingIntent
import android.content.*
import android.graphics.Color
import android.os.Build
import android.service.quicksettings.TileService
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.toColorInt

class Studio(private val a: MainActivity) {
    private val prefs = AppPrefs.sp(a)
    private val pace
        get() = a.findViewById<TextView>(R.id.pace)

    private val picker =
        a.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null && !FileTranslation.busy) {
                val service =
                    Intent(a, FileTranslation::class.java)
                        .setData(uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ContextCompat.startForegroundService(a, service)
                toast("开始翻译，点「译文件」查看进度")
            }
        }

    private fun toast(text: String) = Toast.makeText(a, text, Toast.LENGTH_LONG).show()

    fun bind() {
        pace.text = AppPrefs.pace(a).label
        pace.setOnClickListener {
            AlertDialog.Builder(a)
                .setTitle("断句与延迟 · 下次启动生效")
                .setItems(arrayOf("极速 · 对话 / 直播", "均衡 · 电影 / 视频", "精准 · 课程 / 讲座")) { _, i ->
                    prefs.edit { putInt("pace", i) }
                    pace.text = AppPrefs.pace(a).label
                    AppPrefs.setTranslateStyle(a, listOf("natural", "cinema", "formal")[i])
                    AppPrefs.setHistoryLayers(a, listOf(1, 2, 4)[i])
                    a.recreate()
                }
                .show()
        }
        a.findViewById<View>(R.id.file).setOnClickListener {
            if (FileTranslation.busy) {
                AlertDialog.Builder(a)
                    .setMessage(FileTranslation.progress)
                    .setPositiveButton("中止翻译") { _, _ ->
                        a.startService(Intent(a, FileTranslation::class.java).setAction("cancel"))
                    }
                    .setNegativeButton("继续翻译", null)
                    .show()
                return@setOnClickListener
            }
            if (CaptureService.isRunning) {
                toast("请先停止实时听译")
                return@setOnClickListener
            }
            val gemini = AppPrefs.engineMode(a) == AppPrefs.ENGINE_GEMINI
            if (gemini && AppPrefs.geminiApiKey(a).isBlank()) {
                toast("请填写 Gemini Key")
                return@setOnClickListener
            }
            if (!gemini && AppPrefs.sourceLang(a) != "es") {
                toast("本地文件只支持西语，其他语言请选择 Gemini")
                return@setOnClickListener
            }
            AlertDialog.Builder(a)
                .setTitle("翻译音频或视频")
                .setMessage(
                    if (gemini) "音轨会分段发送给 Gemini，可能产生费用。完成后可在历史中按会话导出。"
                    else "使用内置西语模型，不上传音频。识别文本会发送给在线翻译引擎。"
                )
                .setPositiveButton("选择文件") { _, _ -> picker.launch(arrayOf("audio/*", "video/*")) }
                .setNegativeButton("取消", null)
                .show()
        }
        a.findViewById<View>(R.id.learn).setOnClickListener { Study(a).list() }
        a.findViewById<View>(R.id.studio).setOnClickListener {
            val options = arrayOf("暂停 / 继续实时听译", "浮窗与省电", "专业术语词典", "延迟与费用", "语音和隐私说明")
            AlertDialog.Builder(a)
                .setItems(options) { _, i ->
                    when (i) {
                        0 ->
                            if (CaptureService.isRunning)
                                a.startService(
                                    Intent(a, CaptureService::class.java)
                                        .setAction(CaptureService.ACTION_PAUSE)
                                )
                            else toast("当前未在听译")
                        1 -> styles()
                        2 -> terms()
                        3 -> stats()
                        4 ->
                            AlertDialog.Builder(a)
                                .setTitle("数据流向")
                                .setMessage(
                                    "西语由设备上的 Vosk 识别，原文交给在线翻译。系统模式使用手机语音服务，自动切换语言取决于系统支持。Gemini 模式会发送音频和近期上下文，AI 笔记会发送所选字幕。\n\n本地模型 vosk-model-small-es-0.42 · Alpha Cephei · Apache 2.0"
                                )
                                .setPositiveButton("知道了", null)
                                .show()
                    }
                }
                .show()
        }
    }

    private fun styles() {
        val box =
            LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(44, 16, 44, 16)
            }
        fun check(name: String, key: String, initial: Boolean): CheckBox =
            CheckBox(a).apply {
                text = name
                isChecked = prefs.getBoolean(key, initial)
                box.addView(this)
            }
        val bluetooth = check("优先蓝牙麦克风（本地 / Gemini，下次启动）", "bluetooth", false)
        val swap = check("译文放在上方", "swap", false)
        val fade = check("静音后隐藏正文", "fade", true)
        val low = check("省电 · 停用草稿和电平刷新", "low", false)
        fun slider(label: String, key: String, default: Int, min: Int, maxValue: Int): SeekBar {
            val title = TextView(a)
            box.addView(title)
            return SeekBar(a).apply {
                max = maxValue - min
                progress = prefs.getInt(key, default) - min
                title.text = a.getString(R.string.slider_label, label, progress + min)
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(v: SeekBar, n: Int, user: Boolean) {
                            title.text = a.getString(R.string.slider_label, label, n + min)
                        }

                        override fun onStartTrackingTouch(v: SeekBar) {}

                        override fun onStopTrackingTouch(v: SeekBar) {}
                    }
                )
                box.addView(this)
            }
        }
        val size = slider("原文字号", "origSize", 14, 11, 26)
        val speed = slider("弹幕速度 dp/s", "speed", 85, 40, 180)
        val colors = AppPrefs.SUBTITLE_COLOR_PRESETS
        val color =
            Spinner(a).apply {
                adapter =
                    ArrayAdapter(
                        a,
                        android.R.layout.simple_spinner_dropdown_item,
                        colors.map { "原文 · " + it.second },
                    )
                setSelection(
                    colors
                        .indexOfFirst {
                            it.first.toColorInt() == prefs.getInt("origColor", Color.WHITE)
                        }
                        .coerceAtLeast(0)
                )
                box.addView(this)
            }
        AlertDialog.Builder(a)
            .setTitle("浮窗与省电")
            .setView(ScrollView(a).apply { addView(box) })
            .setPositiveButton("应用") { _, _ ->
                prefs.edit {
                    putBoolean("bluetooth", bluetooth.isChecked)
                    putBoolean("swap", swap.isChecked)
                    putBoolean("fade", fade.isChecked)
                    putBoolean("low", low.isChecked)
                    putInt("origSize", size.progress + 11)
                    putInt("speed", speed.progress + 40)
                    putInt("origColor", colors[color.selectedItemPosition].first.toColorInt())
                }
                if (CaptureService.isRunning)
                    a.startService(
                        Intent(a, CaptureService::class.java)
                            .setAction(CaptureService.ACTION_REFRESH_STYLE)
                    )
            }
            .show()
    }

    private fun terms() {
        val edit =
            EditText(a).apply {
                setText(AppPrefs.terms(a))
                hint = "voltaje=电压"
                minLines = 4
            }
        AlertDialog.Builder(a)
            .setTitle("术语 · 每行 原文=译文")
            .setMessage("用于 Gemini 提示和文本匹配，最多 3000 字。")
            .setView(edit)
            .setPositiveButton("保存") { _, _ ->
                prefs.edit { putString("terms", edit.text.toString().take(3000)) }
            }
            .show()
    }

    private fun stats() {
        val rates =
            EditText(a).apply {
                hint = "每百万输入、输出单价，用空格分隔"
                setText(prefs.getString("rates", ""))
            }
        val price =
            rates.text.toString().trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }
        val cost =
            if (price.size == 2)
                "%.6f"
                    .format(
                        (price[0] * Metrics.input.get() + price[1] * Metrics.output.get()) / 1e6
                    )
            else "未设置单价"
        AlertDialog.Builder(a)
            .setTitle("本次进程 · ${Metrics.provider}")
            .setMessage(
                "最近一次翻译耗时 ${Metrics.latency} ms（含排队，不含断句）\n调用尝试 ${Metrics.requests} 次 · Gemini 返回的输入 / 输出 Token ${Metrics.input} / ${Metrics.output}\n按自填单价估算 $cost，未含其他费用\n${FileTranslation.progress}"
            )
            .setView(rates)
            .setPositiveButton("保存并计算") { _, _ ->
                prefs.edit { putString("rates", rates.text.toString()) }
                stats()
            }
            .setNegativeButton("关闭", null)
            .show()
    }
}

@androidx.annotation.RequiresApi(24)
class EchoTile : TileService() {
    // The PendingIntent overload does not exist until API 34.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (CaptureService.isRunning) {
            stopService(Intent(this, CaptureService::class.java))
            return
        }
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        TileRequest.pending = true
        if (Build.VERSION.SDK_INT >= 34)
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this,
                    5,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
        else startActivityAndCollapse(intent)
    }
}

object TileRequest {
    var pending = false
}
