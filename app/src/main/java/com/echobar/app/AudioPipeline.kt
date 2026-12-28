package com.echobar.app

import android.content.Context
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.math.sqrt
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

object SpanishModel {
    @Volatile private var model: Model? = null

    @Synchronized
    fun open(c: Context): Model {
        model?.let {
            return it
        }
        val root = File(c.filesDir, "spanish-042")
        val marker = File(root, "complete")
        if (!marker.exists()) {
            root.mkdirs()
            ZipInputStream(c.assets.open("es.zip").buffered()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val dest = File(root, entry.name.substringAfter('/'))
                    require(dest.canonicalPath.startsWith(root.canonicalPath + File.separator))
                    dest.parentFile!!.mkdirs()
                    dest.outputStream().buffered().use { input.copyTo(it) }
                }
            }
            marker.createNewFile()
        }
        return Model(root.absolutePath).also { model = it }
    }
}

/** Both decoded files and AudioRecord feed 16 kHz, mono, signed PCM in 20 ms frames. */
class AudioPipeline(
    private val context: Context,
    local: Boolean,
    private val pace: Pace,
    private var startAt: Long,
    private val sink: TranslationSession,
    private val meter: (Int) -> Unit,
) : java.io.Closeable {
    private val recognizer =
        if (local)
            Recognizer(SpanishModel.open(context), 16000f).apply {
                setWords(true)
                setEndpointerDelays(12f, pace.gap / 1000f, 30f)
            }
        else null
    private var bytes = 0L
    private var lastCut = 0L
    private var lastPreview = 0L
    private var quiet = 0
    private var speechStart = -1L
    private var lastMeter = 0L
    private var partial = ""
    private val position
        get() = startAt + bytes / 32

    private val vad =
        AudioVadChunker(
            baseRmsThreshold = 200.0,
            minSpeechMs = 180,
            silenceSplitMs = pace.gap,
            softMaxMs = pace.soft,
            hardMaxMs = pace.hard,
            peekIntervalMs = pace.draft,
            onLivePeek = { pcm -> sink.audioDraft(pcm) },
            onChunk = { pcm -> sink.audio(pcm, maxOf(startAt, position - pcm.size / 32), position) },
        )

    fun offset(ms: Long) {
        startAt = ms
    }

    fun feed(buf: ByteArray, length: Int) {
        bytes += length
        var power = 0.0
        for (i in 0 until length - 1 step 2) {
            val x = (buf[i].toInt() and 255) or (buf[i + 1].toInt() shl 8)
            power += x * x
        }
        val rms = sqrt(power * 2 / length)
        if (rms > 120) {
            if (speechStart < 0) speechStart = position
            quiet = 0
        } else quiet += length / 32
        if (bytes - lastMeter >= 6400) {
            meter((rms / 240).toInt().coerceIn(0, 8))
            lastMeter = bytes
        }
        val r = recognizer
        if (r == null) {
            vad.feed(buf, length)
            return
        }
        if (r.acceptWaveForm(buf, length)) {
            commit(r.result)
        } else if (bytes - lastPreview >= 6400) {
            lastPreview = bytes
            val draft = JSONObject(r.partialResult).optString("partial")
            if (draft.isNotBlank() && partial != draft) {
                partial = draft
                sink.draft(draft)
            }
        }
        if (speechStart >= 0) {
            val span = position - speechStart
            val pause = if (span >= pace.soft) 200 else pace.gap
            if (partial.isNotBlank() && (quiet >= pause || span >= pace.hard * 2)) {
                commit(r.finalResult)
            } else if (partial.isEmpty() && quiet > 1000) speechStart = -1
        }
    }

    private fun commit(json: String) {
        val result = JSONObject(json)
        val text = result.optString("text").ifBlank { partial }
        val words = result.optJSONArray("result")
        val start = words?.optJSONObject(0)?.optDouble("start")?.times(1000)?.toLong() ?: lastCut
        val end =
            words?.optJSONObject(words.length() - 1)?.optDouble("end")?.times(1000)?.toLong()
                ?: (position - startAt)
        if (text.isNotBlank()) sink.text(text, startAt + start, startAt + end)
        partial = ""
        lastCut = position - startAt
        speechStart = -1
        quiet = 0
    }

    override fun close() {
        val r = recognizer
        if (r == null) vad.flush()
        else
            try {
                commit(r.finalResult)
            } finally {
                r.close()
            }
    }
}
