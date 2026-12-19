package com.echobar.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HistoryRecord(
    val id: Long,
    val timestamp: Long,
    val sourceLang: String,
    val targetLang: String,
    val audioSource: String,
    val provider: String,
    val originalText: String,
    val translatedText: String
)

class HistoryDb(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "echo_bar.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp INTEGER NOT NULL,
                source_lang TEXT NOT NULL,
                target_lang TEXT NOT NULL,
                audio_source TEXT NOT NULL,
                provider TEXT NOT NULL,
                original_text TEXT NOT NULL,
                translated_text TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun insert(
        sourceLang: String,
        targetLang: String,
        audioSource: String,
        provider: String,
        originalText: String,
        translatedText: String
    ): Long {
        val values = ContentValues().apply {
            put("timestamp", System.currentTimeMillis())
            put("source_lang", sourceLang)
            put("target_lang", targetLang)
            put("audio_source", audioSource)
            put("provider", provider)
            put("original_text", originalText)
            put("translated_text", translatedText)
        }
        return writableDatabase.insert("history", null, values)
    }

    fun query(keyword: String = "", limit: Int = 500): List<HistoryRecord> {
        val q = keyword.trim()
        val sql = if (q.isEmpty()) {
            "SELECT id, timestamp, source_lang, target_lang, audio_source, provider, original_text, translated_text FROM history ORDER BY id DESC LIMIT $limit"
        } else {
            "SELECT id, timestamp, source_lang, target_lang, audio_source, provider, original_text, translated_text FROM history WHERE original_text LIKE ? OR translated_text LIKE ? ORDER BY id DESC LIMIT $limit"
        }
        val args = if (q.isEmpty()) null else arrayOf("%$q%", "%$q%")
        val out = mutableListOf<HistoryRecord>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(
                    HistoryRecord(
                        id = c.getLong(0),
                        timestamp = c.getLong(1),
                        sourceLang = c.getString(2),
                        targetLang = c.getString(3),
                        audioSource = c.getString(4),
                        provider = c.getString(5),
                        originalText = c.getString(6),
                        translatedText = c.getString(7)
                    )
                )
            }
        }
        return out
    }

    fun delete(id: Long) {
        writableDatabase.delete("history", "id = ?", arrayOf(id.toString()))
    }

    fun clear() {
        writableDatabase.delete("history", null, null)
    }

    companion object {
        @Volatile
        private var instance: HistoryDb? = null

        fun get(context: Context): HistoryDb =
            instance ?: synchronized(this) {
                instance ?: HistoryDb(context.applicationContext).also { instance = it }
            }

        fun formatTxt(records: List<HistoryRecord>): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            return records.asReversed().joinToString("\n\n") { r ->
                val ts = fmt.format(Date(r.timestamp))
                "[$ts] (${r.sourceLang} → ${r.targetLang} · ${r.provider})\n${r.originalText}\n${r.translatedText}"
            }
        }

        fun formatSrt(records: List<HistoryRecord>): String {
            val ordered = records.asReversed()
            if (ordered.isEmpty()) return ""
            val baseMs = ordered.first().timestamp
            return ordered.mapIndexed { idx, r ->
                val startMs = (r.timestamp - baseMs).coerceAtLeast(0L)
                val nextMs = ordered.getOrNull(idx + 1)?.let { (it.timestamp - baseMs).coerceAtLeast(startMs + 800L) }
                val endMs = (nextMs ?: (startMs + 3000L)).coerceAtMost(startMs + 6000L)
                "${idx + 1}\n${srtTime(startMs)} --> ${srtTime(endMs)}\n${r.translatedText}\n${r.originalText}"
            }.joinToString("\n\n")
        }

        private fun srtTime(ms: Long): String {
            val h = ms / 3_600_000L
            val m = (ms % 3_600_000L) / 60_000L
            val s = (ms % 60_000L) / 1_000L
            val rem = ms % 1_000L
            return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, rem)
        }
    }
}
