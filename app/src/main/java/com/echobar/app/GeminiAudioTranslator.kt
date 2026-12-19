package com.echobar.app

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class GeminiClipResult(
    val original: String,
    val translated: String,
    val error: String? = null
)

/**
 * Direct audio -> transcript + translation via Gemini Flash REST API.
 * Single round-trip, zero intermediate ASR error, full Spanish & multilingual support.
 */
object GeminiAudioTranslator {

    fun pcm16ToWav(pcm: ByteArray, sampleRate: Int = 16000, channels: Int = 1): ByteArray {
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcm.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()

        return ByteArrayOutputStream(44 + pcm.size).apply {
            write(header)
            write(pcm)
        }.toByteArray()
    }

    fun transcribeAndTranslate(
        wavBytes: ByteArray,
        apiKey: String,
        model: String,
        sourceLang: LangOption,
        targetLang: LangOption
    ): GeminiClipResult {
        val key = apiKey.trim()
        if (key.isEmpty()) {
            return GeminiClipResult("", "", "请先填写 Gemini API Key")
        }

        val srcHint = if (sourceLang.id == "auto") {
            "auto-detect the spoken language"
        } else {
            "the spoken language is likely ${sourceLang.label}"
        }
        val prompt = buildString {
            append("You are a real-time movie subtitle interpreter. ")
            append("Listen to this short audio clip ($srcHint). ")
            append("Transcribe what is spoken accurately and translate it naturally into ${targetLang.label}. ")
            append("If there is no intelligible speech (only silence, music, or noise), return {\"original\":\"\",\"translated\":\"\"}. ")
            append("Return ONLY a JSON object with keys \"original\" and \"translated\".")
        }

        val audioB64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val genCfg = JSONObject().apply {
            put("temperature", 0.1)
            put("responseMimeType", "application/json")
            if (model.startsWith("gemini-2.5")) {
                put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            }
        }
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray()
                            .put(JSONObject().put("text", prompt))
                            .put(
                                JSONObject().put(
                                    "inline_data",
                                    JSONObject()
                                        .put("mime_type", "audio/wav")
                                        .put("data", audioB64)
                                )
                            )
                    )
                )
            )
            put("generationConfig", genCfg)
        }

        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8_000
            readTimeout = 15_000
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("x-goog-api-key", key)
        }

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(payload.toString())
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val errMsg = runCatching {
                    JSONObject(body).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP $code"
                return GeminiClipResult("", "", errMsg)
            }

            val root = JSONObject(body)
            val candidates = root.optJSONArray("candidates") ?: return GeminiClipResult("", "")
            val parts = candidates.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?: return GeminiClipResult("", "")
            val rawText = buildString {
                for (i in 0 until parts.length()) {
                    append(parts.optJSONObject(i)?.optString("text").orEmpty())
                }
            }.trim()

            parseJsonPair(rawText)
        } catch (e: Exception) {
            GeminiClipResult("", "", e.message ?: "网络请求失败")
        } finally {
            conn.disconnect()
        }
    }

    private fun parseJsonPair(raw: String): GeminiClipResult {
        if (raw.isEmpty()) return GeminiClipResult("", "")
        val cleaned = raw
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        return try {
            val obj = JSONObject(cleaned)
            GeminiClipResult(
                original = obj.optString("original", "").trim(),
                translated = obj.optString("translated", "").trim()
            )
        } catch (_: Exception) {
            GeminiClipResult("", cleaned)
        }
    }
}
