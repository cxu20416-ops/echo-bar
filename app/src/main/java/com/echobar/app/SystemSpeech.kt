package com.echobar.app

import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

class SystemSpeech(
    c: android.content.Context,
    val session: TranslationSession,
    val start: Long,
    val pipe: ParcelFileDescriptor?,
    val status: (String) -> Unit,
    val failed: (String) -> Unit,
) : android.content.ContextWrapper(c) {
    private val handler = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    private var closed = false
    private var errors = 0
    private var partial = ""
    private var onset = 0L

    private fun elapsed() = android.os.SystemClock.elapsedRealtime() - start

    fun close() {
        if (partial.isNotBlank()) session.text(partial, onset, elapsed())
        closed = true
        handler.removeCallbacksAndMessages(null)
        sr?.destroy()
        sr = null
    }

    private fun restart(delay: Long) {
        handler.removeCallbacksAndMessages(null)
        if (!closed) handler.postDelayed({ listen() }, delay)
    }

    fun listen() {
        if (closed) return
        sr?.destroy()
        partial = ""
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        sr = recognizer
        recognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    onset = elapsed()
                    status("聆听中")
                }

                override fun onBeginningOfSpeech() {
                    onset = elapsed()
                }

                override fun onRmsChanged(rmsdB: Float) {
                    status("▂" + "▆".repeat(rmsdB.toInt().coerceIn(0, 8)))
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() = Unit

                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onError(error: Int) {
                    if (closed || sr !== recognizer) return
                    if (
                        error == SpeechRecognizer.ERROR_NO_MATCH ||
                            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    )
                        restart(220)
                    else if (++errors >= 4) failed("系统识别不可用 ($error)，请改用本地识别或 Gemini")
                    else {
                        status("识别重试 $errors")
                        restart(700L * errors)
                    }
                }

                private fun value(b: Bundle?) =
                    b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()

                override fun onPartialResults(b: Bundle?) {
                    if (closed || sr !== recognizer) return
                    val next = value(b)
                    if (next.isNotBlank() && partial != next) {
                        partial = next
                        session.draft(next)
                    }
                }

                override fun onResults(b: Bundle?) {
                    if (closed || sr !== recognizer) return
                    val text = value(b).ifBlank { partial }
                    if (text.isNotBlank()) session.text(text, onset, elapsed())
                    partial = ""
                    errors = 0
                    restart(80)
                }
            }
        )
        val srcLang = Languages.sourceById(AppPrefs.sourceLang(this))
        val intent =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                if (srcLang.speechTag != null) {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, srcLang.speechTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, srcLang.speechTag)
                }
                if (srcLang.id == "auto" && Build.VERSION.SDK_INT >= 34) {
                    putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                    putExtra(
                        RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH,
                        RecognizerIntent.LANGUAGE_SWITCH_BALANCED,
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && pipe != null) {
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
                    putExtra(
                        RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,
                        AudioFormat.ENCODING_PCM_16BIT,
                    )
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                }
            }
        runCatching { recognizer.startListening(intent) }.onFailure { failed("语音识别启动失败") }
    }
}
