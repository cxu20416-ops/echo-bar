package com.echobar.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class HistoryActivity : AppCompatActivity() {

    private lateinit var tvTitle: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var etSearch: EditText
    private lateinit var adapter: HistoryAdapter

    private var session = 0L
    private var revision = 0
    private val study by lazy { Study(this) }
    private val io = Executors.newSingleThreadExecutor()
    private var currentRecords: List<HistoryRecord> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)

        tvTitle = findViewById(R.id.tvHistoryTitle)
        tvEmpty = findViewById(R.id.tvHistoryEmpty)
        etSearch = findViewById(R.id.etSearch)

        findViewById<View>(R.id.cards).setOnClickListener { study.list() }
        findViewById<View>(R.id.formats).setOnClickListener {
            val formats = arrayOf("vtt", "md", "srt", "txt")
            AlertDialog.Builder(this)
                .setTitle("导出当前结果")
                .setItems(formats) { _, i ->
                    if (i == 0 || i == 2)
                        AlertDialog.Builder(this)
                            .setItems(arrayOf("双语", "仅译文", "仅原文")) { _, mode ->
                                exportFile(formats[i], mode)
                            }
                            .show()
                    else exportFile(formats[i])
                }
                .show()
        }
        findViewById<View>(R.id.sessions).setOnClickListener {
            io.execute {
                val sessions = listOf(0L) + HistoryDb.get(this).sessions()
                val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    AlertDialog.Builder(this)
                        .setTitle("按会话回看")
                        .setItems(
                            sessions
                                .map { if (it == 0L) "全部会话" else fmt.format(Date(it)) }
                                .toTypedArray()
                        ) { _, i ->
                            session = sessions[i]
                            findViewById<TextView>(R.id.sessions).text =
                                if (i == 0) "全部会话" else fmt.format(Date(session))
                            reload(etSearch.text.toString())
                        }
                        .show()
                }
            }
        }
        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnAiSummary).setOnClickListener { runAiSummary() }
        findViewById<Button>(R.id.btnExportTxt).setOnClickListener { exportFile("txt") }
        findViewById<Button>(R.id.btnExportSrt).setOnClickListener { exportFile("srt") }
        findViewById<Button>(R.id.btnClearHistory).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("清空历史记录")
                .setMessage("确定清除所选会话的全部记录（含未匹配搜索的条目）？")
                .setPositiveButton("清空") { _, _ ->
                    io.execute {
                        HistoryDb.get(this).clear(session)
                        runOnUiThread { reload(etSearch.text.toString()) }
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        val recycler = findViewById<RecyclerView>(R.id.recyclerHistory)
        recycler.layoutManager = LinearLayoutManager(this)
        adapter =
            HistoryAdapter(
                onCopy = { rec, both ->
                    if (both) {
                        study.choose(rec)
                        return@HistoryAdapter
                    }
                    val text = rec.translatedText.ifBlank { rec.originalText }
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("EchoBar", text))
                    Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
                },
                onDelete = { rec ->
                    io.execute {
                        HistoryDb.get(this).delete(rec.id)
                        runOnUiThread { reload(etSearch.text.toString()) }
                    }
                },
            )
        recycler.adapter = adapter

        etSearch.addTextChangedListener(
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
                    reload(s?.toString().orEmpty())
                }
            }
        )
    }

    private fun reload(keyword: String) {
        val index = ++revision
        val selected = session
        io.execute {
            val list = HistoryDb.get(this).query(keyword, selected)
            runOnUiThread {
                if (index != revision || isDestroyed) return@runOnUiThread
                currentRecords = list
                if (intent.getBooleanExtra("study", false) && list.isNotEmpty()) {
                    intent.removeExtra("study")
                    study.choose(list.first())
                }
                tvTitle.text = getString(R.string.history_count, list.size)
                tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                adapter.submitList(list)
            }
        }
    }

    private fun runAiSummary() {
        val snapshot = currentRecords
        if (snapshot.isEmpty()) {
            Toast.makeText(this, "当前没有可总结的记录", Toast.LENGTH_SHORT).show()
            return
        }
        val apiKey = AppPrefs.geminiApiKey(this)
        if (apiKey.isBlank()) {
            Toast.makeText(this, "请先在主界面填写 Gemini API Key 后再使用 AI 总结", Toast.LENGTH_LONG).show()
            return
        }
        val model = AppPrefs.geminiModel(this)
        val btn = findViewById<Button>(R.id.btnAiSummary)
        btn.isEnabled = false
        btn.text = "总结中..."

        io.execute {
            val notes = mutableListOf<String>()
            var err: String? = null
            for (part in snapshot.asReversed().chunked(80)) {
                if (isDestroyed) break
                val result = GeminiAudioTranslator.summarizeHistory(part.reversed(), apiKey, model)
                if (result.second != null) {
                    err = result.second
                    break
                }
                notes += result.first
            }
            val summary = notes.joinToString("\n\n")
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                btn.isEnabled = true
                btn.text = getString(R.string.btn_ai_summary)
                if (err != null) {
                    Toast.makeText(this, "总结失败：$err", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                showSummaryDialog(summary, model, snapshot.size)
            }
        }
    }

    private fun showSummaryDialog(summary: String, model: String, count: Int) {
        val pad = (18 * resources.displayMetrics.density).toInt()
        val tv =
            TextView(this).apply {
                text = summary
                textSize = 13.5f
                setLineSpacing(4f, 1.15f)
                setTextIsSelectable(true)
                setPadding(pad, pad / 2, pad, pad / 2)
            }
        val scroll = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle("AI 总结（基于最近 $count 句 · $model）")
            .setView(scroll)
            .setPositiveButton("复制总结") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("EchoBar Summary", summary))
                Toast.makeText(this, "已复制 AI 总结", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("分享") { _, _ ->
                val intent =
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, summary)
                    }
                startActivity(Intent.createChooser(intent, "分享 AI 总结"))
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun exportFile(ext: String, mode: Int = 0) {
        if (currentRecords.isEmpty()) {
            Toast.makeText(this, "当前没有可导出的记录", Toast.LENGTH_SHORT).show()
            return
        }
        val rows = currentRecords
        if (ext in listOf("srt", "vtt") && rows.any { it.session != rows.first().session }) {
            Toast.makeText(this, "字幕需先选择一个会话，避免时间轴混合", Toast.LENGTH_LONG).show()
            return
        }
        io.execute {
            val share =
                runCatching {
                        val content =
                            when (ext) {
                                "srt",
                                "vtt" -> HistoryDb.captions(rows, ext == "vtt", mode)
                                "md" ->
                                    "# 声幕 · 双语笔记\n\n" +
                                        rows.asReversed().joinToString("\n\n") {
                                            "> ${it.originalText}\n\n${it.translatedText}"
                                        }
                                else -> HistoryDb.formatTxt(rows)
                            }
                        val dir = File(cacheDir, "exports").apply { mkdirs() }
                        dir.listFiles()
                            ?.filter { it.lastModified() < System.currentTimeMillis() - 86400000 }
                            ?.forEach { it.delete() }
                        val file = File(dir, "echobar_${System.currentTimeMillis()}.$ext")
                        file.writeText(content)
                        val uri =
                            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                        Intent(Intent.ACTION_SEND).apply {
                            type =
                                when (ext) {
                                    "srt" -> "application/x-subrip"
                                    "vtt" -> "text/vtt"
                                    else -> "text/plain"
                                }
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    .getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (share == null) Toast.makeText(this, "导出失败，请检查存储空间", Toast.LENGTH_SHORT).show()
                else startActivity(Intent.createChooser(share, "导出翻译历史"))
            }
        }
    }

    override fun onPause() {
        CaptureService.historyVisible = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        CaptureService.historyVisible = true
        reload(etSearch.text.toString())
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    private class HistoryAdapter(
        private val onCopy: (HistoryRecord, Boolean) -> Unit,
        private val onDelete: (HistoryRecord) -> Unit,
    ) :
        ListAdapter<HistoryRecord, HistoryAdapter.VH>(
            object : DiffUtil.ItemCallback<HistoryRecord>() {
                override fun areItemsTheSame(oldItem: HistoryRecord, newItem: HistoryRecord) =
                    oldItem.id == newItem.id

                override fun areContentsTheSame(oldItem: HistoryRecord, newItem: HistoryRecord) =
                    oldItem == newItem
            }
        ) {
        private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v =
                LayoutInflater.from(parent.context).inflate(R.layout.item_history, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val r = getItem(position)
            val srcTag =
                when (r.audioSource) {
                    "file" -> "文件"
                    "internal" -> "内录"
                    else -> "麦克风"
                }
            holder.meta.text =
                holder.itemView.context.getString(
                    R.string.history_line,
                    fmt.format(Date(r.timestamp)),
                    srcTag,
                    r.sourceLang,
                    r.targetLang,
                    r.provider,
                )
            holder.orig.text = r.originalText
            holder.trans.text = r.translatedText
            holder.itemView.setOnClickListener { onCopy(r, false) }
            holder.itemView.setOnLongClickListener {
                onCopy(r, true)
                true
            }
            holder.delete.setOnClickListener { onDelete(r) }
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val meta: TextView = v.findViewById(R.id.histMeta)
            val orig: TextView = v.findViewById(R.id.histOriginal)
            val trans: TextView = v.findViewById(R.id.histTranslated)
            val delete: TextView = v.findViewById(R.id.histDelete)
        }
    }
}
