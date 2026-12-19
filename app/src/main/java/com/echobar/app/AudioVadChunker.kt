package com.echobar.app

import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/**
 * Energy-based Voice Activity Detection chunker for 16 kHz mono PCM16 streams.
 * Cuts cleanly on natural pauses (~600ms silence) and caps chunks at ~6s so
 * subtitles stay fast and silence doesn't burn API quota.
 */
class AudioVadChunker(
    private val sampleRate: Int = 16000,
    private val rmsThreshold: Double = 320.0,
    private val minSpeechMs: Int = 700,
    private val silenceSplitMs: Int = 600,
    private val maxChunkMs: Int = 6000,
    private val onChunk: (ByteArray) -> Unit
) {
    private val buffer = ByteArrayOutputStream()
    private val bytesPerMs = sampleRate * 2 / 1000
    private var inSpeech = false
    private var silenceBytes = 0
    private var speechBytes = 0

    fun feed(pcm: ByteArray, length: Int) {
        if (length <= 1) return
        val rms = computeRms(pcm, length)
        val isLoud = rms >= rmsThreshold

        if (!inSpeech) {
            if (isLoud) {
                inSpeech = true
                silenceBytes = 0
                speechBytes = length
                buffer.reset()
                buffer.write(pcm, 0, length)
            }
            return
        }

        buffer.write(pcm, 0, length)
        if (isLoud) {
            silenceBytes = 0
            speechBytes += length
        } else {
            silenceBytes += length
        }

        val totalMs = buffer.size() / bytesPerMs
        val silenceMs = silenceBytes / bytesPerMs
        val speechMs = speechBytes / bytesPerMs

        val pauseCut = silenceMs >= silenceSplitMs && speechMs >= minSpeechMs
        val maxCut = totalMs >= maxChunkMs && speechMs >= 300

        if (pauseCut || maxCut) {
            val out = buffer.toByteArray()
            reset()
            onChunk(out)
        } else if (silenceMs >= silenceSplitMs * 2 && speechMs < minSpeechMs) {
            // Brief transient noise — discard cleanly.
            reset()
        }
    }

    fun flush() {
        val speechMs = speechBytes / bytesPerMs
        if (inSpeech && speechMs >= 400 && buffer.size() > 0) {
            val out = buffer.toByteArray()
            reset()
            onChunk(out)
        } else {
            reset()
        }
    }

    private fun reset() {
        buffer.reset()
        inSpeech = false
        silenceBytes = 0
        speechBytes = 0
    }

    private fun computeRms(data: ByteArray, length: Int): Double {
        var sumSq = 0.0
        val samples = length / 2
        if (samples == 0) return 0.0
        var i = 0
        while (i + 1 < length) {
            val lo = data[i].toInt() and 0xFF
            val hi = data[i + 1].toInt()
            val sample = (hi shl 8) or lo
            sumSq += sample.toDouble() * sample.toDouble()
            i += 2
        }
        return sqrt(sumSq / samples)
    }
}
