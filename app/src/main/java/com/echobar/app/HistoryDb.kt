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
    val translatedText: String,
    val session: Long,
    val start: Long,
    val end: Long,
)

class HistoryDb(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "echo_bar.db", null, 2) {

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
                translated_text TEXT NOT NULL, session INTEGER NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL
            )
            """
                .trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            for (name in listOf("session", "start_ms", "end_ms")) db.execSQL(
                "ALTER TABLE history ADD COLUMN $name INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL("UPDATE history SET session=(SELECT MIN(timestamp) FROM history)")
            db.execSQL(
                "UPDATE history SET start_ms=timestamp-session, end_ms=timestamp-session+3000"
            )
        }
    }

    fun insert(
        sourceLang: String,
        targetLang: String,
        audioSource: String,
        provider: String,
        originalText: String,
        translatedText: String,
        session: Long,
        start: Long,
        end: Long,
    ): Long {
        val values =
            ContentValues().apply {
                put("timestamp", session + start)
                put("session", session)
                put("start_ms", start)
                put("end_ms", end)
                put("source_lang", sourceLang)
                put("target_lang", targetLang)
                put("audio_source", audioSource)
                put("provider", provider)
                put("original_text", originalText)
                put("translated_text", translatedText)
            }
        return writableDatabase.insertOrThrow("history", null, values)
    }

    fun query(keyword: String = "", session: Long = 0): List<HistoryRecord> {
        val q = keyword.trim()
        val sql =
            """SELECT id,timestamp,source_lang,target_lang,audio_source,provider,original_text,
            translated_text,session,start_ms,end_ms FROM history WHERE (instr(lower(original_text),lower(?))>0
            OR instr(lower(translated_text),lower(?))>0) AND (?='0' OR session=?)
            ORDER BY session DESC,start_ms DESC,id DESC"""
        val args = arrayOf(q, q, session.toString(), session.toString())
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
                        translatedText = c.getString(7),
                        session = c.getLong(8),
                        start = c.getLong(9),
                        end = c.getLong(10),
                    )
                )
            }
        }
        return out
    }

    fun delete(id: Long) {
        writableDatabase.delete("history", "id = ?", arrayOf(id.toString()))
    }

    fun sessions(): List<Long> =
        readableDatabase
            .rawQuery("SELECT DISTINCT session FROM history ORDER BY session DESC", null)
            .use { buildList { while (it.moveToNext()) add(it.getLong(0)) } }

    fun clear(session: Long) {
        if (session == 0L) writableDatabase.delete("history", null, null)
        else writableDatabase.delete("history", "session=?", arrayOf(session.toString()))
    }

    companion object {
        @Volatile private var instance: HistoryDb? = null

        fun get(context: Context): HistoryDb =
            instance
                ?: synchronized(this) {
                    instance ?: HistoryDb(context.applicationContext).also { instance = it }
                }

        fun formatTxt(records: List<HistoryRecord>): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            return records.asReversed().joinToString("\n\n") { r ->
                val ts = fmt.format(Date(r.timestamp))
                "[$ts] (${r.sourceLang} → ${r.targetLang} · ${r.provider})\n${r.originalText}\n${r.translatedText}"
            }
        }

        fun captions(rows: List<HistoryRecord>, vtt: Boolean, mode: Int): String {
            val cues =
                rows.asReversed().map {
                    val text =
                        when (mode) {
                            1 -> it.translatedText
                            2 -> it.originalText
                            else -> it.translatedText + "\n" + it.originalText
                        }
                    Cue(it.start, it.end, text)
                }
            return Timing.captions(cues, vtt)
        }
    }
}
