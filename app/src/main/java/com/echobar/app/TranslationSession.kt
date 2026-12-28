package com.echobar.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

object Metrics {
    val requests = AtomicInteger()
    val input = AtomicLong()
    val output = AtomicLong()
    val latency = AtomicLong()
    @Volatile var provider = "—"

    fun usage(json: JSONObject) {
        val usage = json.optJSONObject("usageMetadata") ?: return
        input.addAndGet(usage.optLong("promptTokenCount"))
        output.addAndGet(
            usage.optLong("candidatesTokenCount") + usage.optLong("thoughtsTokenCount")
        )
    }
}

data class Caption(
    val original: String,
    val translated: String,
    val provider: String,
    val src: String,
    val dst: String,
    val start: Long,
    val end: Long,
    val error: String? = null,
)

class TranslationSession(
    private val app: Context,
    private val source: String,
    private val file: Boolean,
    private val status: (String) -> Unit,
    private val preview: (String) -> Unit,
    private val display: (Caption) -> Unit,
) {
    val id = System.currentTimeMillis()
    private val main = Handler(Looper.getMainLooper())
    private val jobs = Executors.newFixedThreadPool(2)
    private val writer = Executors.newSingleThreadExecutor()
    private val drafts =
        ThreadPoolExecutor(
            1,
            1,
            1,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(1),
            ThreadPoolExecutor.DiscardOldestPolicy(),
        )
    private val capacity = Semaphore(if (file) 6 else 8)
    private val previewVersion = AtomicInteger()
    private val generation = AtomicInteger()
    private val sequence = AtomicInteger()
    private val context = ArrayDeque<Pair<String, String>>()
    private val preferred = AppPrefs.provider(app)
    private val selectedSource = Languages.sourceById(AppPrefs.sourceLang(app))
    private val selectedTarget = Languages.targetById(AppPrefs.targetLang(app))
    private val selectedModel = AppPrefs.geminiModel(app)
    private val pace = AppPrefs.pace(app)
    private var lastDraft = 0L
    @Volatile private var closed = false
    @Volatile var failures = 0
    @Volatile var saved = 0
    private val order =
        Ordered<Caption> { line ->
            try {
                if (line.error != null) {
                    failures++
                    main.post { status(line.error) }
                }
                if (line.original.isNotBlank() || line.translated.isNotBlank()) {
                    if (line.error == null)
                        synchronized(context) {
                            context.addLast(line.original to line.translated)
                            while (context.size > if (pace == Pace.EXACT) 6 else 3) context
                                .removeFirst()
                        }
                    HistoryDb.get(app)
                        .insert(
                            line.src,
                            line.dst,
                            source,
                            line.provider,
                            line.original,
                            line.translated,
                            id,
                            line.start,
                            line.end,
                        )
                    saved++
                    main.post { display(line) }
                }
            } catch (_: Exception) {
                failures++
                main.post { status("保存失败，请检查存储空间") }
            } finally {
                capacity.release()
            }
        }

    private fun submit(original: String, start: Long, end: Long, pcm: ByteArray? = null) {
        if (closed) return
        generation.incrementAndGet()
        drafts.queue.clear()
        if (file) capacity.acquire()
        else if (!capacity.tryAcquire()) {
            main.post { status("网络积压，跳过一段音频") }
            return
        }
        val index = sequence.getAndIncrement()
        val src = selectedSource
        val dst = selectedTarget
        val sent = SystemClock.elapsedRealtime()
        val model = selectedModel
        jobs.execute {
            val result =
                runCatching {
                        val caption =
                            if (pcm != null) {
                                val res = gemini(pcm, src, dst, model)
                                Caption(
                                    res.original,
                                    res.translated,
                                    model,
                                    src.id,
                                    dst.id,
                                    start,
                                    end,
                                    res.error,
                                )
                            } else {
                                val terms =
                                    AppPrefs.terms(app).lines().mapNotNull { line ->
                                        val parts = line.split('=', limit = 2)
                                        if (parts.size == 2 && parts.all { it.isNotBlank() })
                                            parts[0].trim() to parts[1].trim()
                                        else null
                                    }
                                val exact =
                                    terms.firstOrNull { it.first.equals(original, true) }?.second
                                val res =
                                    if (exact != null) TranslateResult(exact, "术语")
                                    else if (terms.any { original.contains(it.first, true) }) {
                                        val replacements = mutableMapOf<String, String>()
                                        var marked = original
                                        for ((key, value) in
                                            terms.sortedByDescending { it.first.length }) {
                                            if (!marked.contains(key, true)) continue
                                            val tag = "ZXQ${replacements.size}QXZ"
                                            marked = marked.replace(key, tag, ignoreCase = true)
                                            replacements[tag] = value
                                        }
                                        val response = translate(marked, src, dst)
                                        if (
                                            response != null &&
                                                replacements.keys.all {
                                                    response.text.contains(it, true)
                                                }
                                        ) {
                                            var corrected = response.text
                                            for ((tag, value) in replacements) corrected =
                                                corrected.replace(tag, value, true)
                                            response.copy(text = corrected)
                                        } else translate(original, src, dst)
                                    } else translate(original, src, dst)
                                Caption(
                                    original,
                                    res?.text.orEmpty(),
                                    res?.providerUsed ?: "原文",
                                    src.id,
                                    dst.id,
                                    start,
                                    end,
                                    if (res == null) "翻译不可用，已保留原文" else null,
                                )
                            }
                        Metrics.latency.set(SystemClock.elapsedRealtime() - sent)
                        Metrics.provider = caption.provider
                        caption
                    }
                    .getOrElse {
                        Caption(original, "", "失败", src.id, dst.id, start, end, "请求失败，请检查网络和模型")
                    }
            writer.execute { order.finish(index, result) }
        }
    }

    private fun translate(text: String, src: LangOption, dst: LangOption): TranslateResult? {
        if (src.id == dst.id) return TranslateResult(text, "原文")
        val result = Translator.translate(text, src, dst, preferred)
        if (result != null || !file) return result
        Thread.sleep(800)
        return Translator.translate(text, src, dst, preferred)
    }

    private fun gemini(pcm: ByteArray, src: LangOption, dst: LangOption, model: String) =
        GeminiAudioTranslator.transcribeAndTranslate(
            GeminiAudioTranslator.pcm16ToWav(pcm, 16000, 1),
            AppPrefs.geminiApiKey(app),
            model,
            src,
            dst,
            AppPrefs.translateStyle(app),
            synchronized(context) { context.toList() },
            AppPrefs.terms(app),
        )

    fun text(text: String, start: Long, end: Long) = submit(text, start, end)

    fun audio(pcm: ByteArray, start: Long, end: Long) = submit("", start, end, pcm)

    fun draft(text: String) = partial(text, null)

    fun audioDraft(pcm: ByteArray) = partial("", pcm)

    private fun partial(text: String, pcm: ByteArray?) {
        if (file || closed || !AppPrefs.liveDraftEnabled(app) || AppPrefs.low(app)) return
        val now = SystemClock.elapsedRealtime()
        val version = generation.get()
        val draftNumber = previewVersion.incrementAndGet()
        if (text.isNotBlank()) main.post { if (version == generation.get()) preview(text) }
        if (
            now - lastDraft < (if (pcm == null) 480 else pace.draft) ||
                capacity.availablePermits() < 6
        )
            return
        lastDraft = now
        drafts.execute {
            if (version != generation.get()) return@execute
            val src = selectedSource
            val dst = selectedTarget
            val result =
                runCatching {
                        if (pcm != null) gemini(pcm, src, dst, AppPrefs.geminiModel(app)).translated
                        else translate(text, src, dst)?.text
                    }
                    .getOrNull()
            if (!result.isNullOrBlank())
                main.post {
                    if (
                        version == generation.get() &&
                            !closed &&
                            (pcm != null || draftNumber == previewVersion.get())
                    )
                        preview(if (text.isBlank()) result else "$text ≈ $result")
                }
        }
    }

    /** Called off the main thread after the producer closes its last frame. */
    fun drain() {
        closed = true
        drafts.shutdownNow()
        jobs.shutdown()
        while (!jobs.awaitTermination(1, TimeUnit.SECONDS)) Unit
        writer.shutdown()
        while (!writer.awaitTermination(1, TimeUnit.SECONDS)) Unit
    }
}
