package com.echobar.app

import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.Locale
import org.json.JSONObject

class Study(private val a: AppCompatActivity) {
    private val cards = a.getSharedPreferences("cards", 0)

    fun choose(record: HistoryRecord) {
        val words =
            Regex("[\\p{L}]+").findAll(record.originalText).map { it.value }.distinct().toList()
        AlertDialog.Builder(a)
            .setTitle(if (AppPrefs.geminiApiKey(a).isBlank()) "收藏整句或在线查词" else "选词将发送此句到 Gemini")
            .setItems((listOf("复制双语", "整句 · " + record.originalText) + words).toTypedArray()) { _, i
                ->
                if (i == 0) {
                    a.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(
                            android.content.ClipData.newPlainText(
                                "EchoBar",
                                record.originalText + "\n" + record.translatedText,
                            )
                        )
                } else if (i == 1)
                    detail(record.originalText, record.translatedText, record.sourceLang)
                else {
                    val word = words[i - 2]
                    Toast.makeText(a, "查询中…", Toast.LENGTH_SHORT).show()
                    val key = AppPrefs.geminiApiKey(a)
                    Thread {
                            val ai =
                                if (key.isNotBlank())
                                    GeminiAudioTranslator.summarizeHistory(
                                            listOf(record),
                                            key,
                                            AppPrefs.geminiModel(a),
                                            word,
                                        )
                                        .first
                                else ""
                            val meaning =
                                ai.ifBlank {
                                    Translator.translate(
                                            word,
                                            Languages.sourceById(record.sourceLang),
                                            Languages.targetById("zh-CN"),
                                            AppPrefs.provider(a),
                                        )
                                        ?.text ?: "暂时无法查询"
                                }
                            a.runOnUiThread {
                                if (!a.isFinishing && !a.isDestroyed)
                                    detail(
                                        word,
                                        "$meaning\n\n${record.originalText}\n${record.translatedText}",
                                        record.sourceLang,
                                    )
                            }
                        }
                        .start()
                }
            }
            .show()
    }

    private fun detail(text: String, meaning: String, lang: String) {
        val key = "$lang|$text"
        AlertDialog.Builder(a)
            .setTitle(text)
            .setMessage(meaning)
            .setPositiveButton(if (cards.contains(key)) "移除收藏" else "收藏") { _, _ ->
                if (cards.contains(key)) cards.edit().remove(key).apply()
                else
                    cards
                        .edit()
                        .putString(
                            key,
                            JSONObject().put("answer", meaning).put("due", 0).toString(),
                        )
                        .apply()
            }
            .setNegativeButton("关闭", null)
            .setNeutralButton("朗读") { _, _ -> speak(text, lang) }
            .show()
    }

    private fun speak(text: String, lang: String) {
        var tts: TextToSpeech? = null
        tts =
            TextToSpeech(a.applicationContext) { status ->
                val locale = Locale.forLanguageTag(Languages.sourceById(lang).speechTag ?: lang)
                if (status == TextToSpeech.SUCCESS && (tts?.setLanguage(locale) ?: -1) >= 0)
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "card")
                else Toast.makeText(a, "请先安装对应语言的系统朗读语音", Toast.LENGTH_LONG).show()
            }
        a.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    tts?.shutdown()
                }
            }
        )
    }

    fun list() {
        val all = cards.all.keys.sorted()
        AlertDialog.Builder(a)
            .setTitle("生词与收藏 · ${all.size}")
            .setItems(all.map { it.substringAfter('|') }.toTypedArray()) { _, i ->
                val key = all[i]
                detail(
                    key.substringAfter('|'),
                    entry(key).getString("answer"),
                    key.substringBefore('|'),
                )
            }
            .setPositiveButton("复习到期卡片") { _, _ -> review() }
            .setNegativeButton("关闭", null)
            .apply { if (all.isEmpty()) setMessage("在翻译历史里长按一句，收藏整句或选择单词。") }
            .show()
    }

    private fun entry(key: String) = JSONObject(cards.getString(key, "{}")!!)

    private fun review() {
        val key = cards.all.keys.minByOrNull { entry(it).optLong("due") }
        if (key == null || entry(key).optLong("due") > System.currentTimeMillis()) {
            Toast.makeText(a, "已完成本轮复习", Toast.LENGTH_SHORT).show()
            return
        }
        val card = entry(key)
        fun grade(known: Boolean) {
            val level = if (known) (card.optInt("level") + 1).coerceAtMost(5) else 0
            val delay = longArrayOf(10, 1440, 4320, 10080, 20160, 43200)[level] * 60000
            cards
                .edit()
                .putString(
                    key,
                    card
                        .put("level", level)
                        .put("due", System.currentTimeMillis() + delay)
                        .toString(),
                )
                .apply()
            review()
        }
        AlertDialog.Builder(a)
            .setTitle(key.substringAfter('|'))
            .setPositiveButton("查看答案") { _, _ ->
                AlertDialog.Builder(a)
                    .setMessage(card.getString("answer"))
                    .setPositiveButton("记得") { _, _ -> grade(true) }
                    .setNegativeButton("再练") { _, _ -> grade(false) }
                    .show()
            }
            .setNegativeButton("结束", null)
            .show()
    }
}
