package com.echobar.app

import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/**
 * Smart Voice Activity Detection chunker for 16 kHz mono PCM16 streams:
 * - Keeps a ~220ms pre-roll buffer so initial consonants (/p/, /t/, /s/) are never clipped.
 * - Adapts gently to ambient noise floor while idle.
 * - Filters out pure music/noise bursts using a minimum voiced-ratio gate.
 * - Cuts cleanly at natural ~500ms pauses and caps segments at ~4.2s for snappy subtitles.
 */
class AudioVadChunker(
    private val sampleRate: Int = 16000,
    private val baseRmsThreshold: Double = 260.0,
    private val minSpeechMs: Int = 550,
    private val silenceSplitMs: Int = 500,
    private val maxChunkMs: Int = 4200,
    private val onChunk: (ByteArray) -> Unit
) {
    private val bytesPerMs = sampleRate * 2 / 1000
    private val preRollMaxBytes = 220 * bytesPerMs
    private val preRoll = ArrayDeque<ByteArray>()
    private var preRollSize = 0

    private val buffer = ByteArrayOutputStream()
    private var inSpeech = false
    private var silenceBytes = 0
    private var speechBytes = 0
    private var noiseFloor = baseRmsThreshold * 0.55

    fun feed(pcm: ByteArray, length: Int) {
        if (length <= 1) return
        val rms = computeRms(pcm, length)
        val adaptiveThreshold = maxOf(baseRmsThreshold, noiseFloor * 2.4).coerceAtMost(1400.0)
        val isLoud = rms >= adaptiveThreshold

        if (!inSpeech) {
            // Keep rolling pre-roll audio.
            val copy = pcm.copyOf(length)
            preRoll.addLast(copy)
            preRollSize += length
            while (preRollSize > preRollMaxBytes && preRoll.isNotEmpty()) {
                preRollSize -= preRoll.removeFirst().size
            }

            if (isLoud) {
                inSpeech = true
                silenceBytes = 0
                speechBytes = length
                buffer.reset()
                for (frame in preRoll) buffer.write(frame)
                preRoll.clear()
                preRollSize = 0
            } else {
                // Adapt ambient noise floor slowly downward/upward during silence.
                noiseFloor = noiseFloor * 0.96 + rms * 0.04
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

        val totalBytes = buffer.size()
        val totalMs = totalBytes / bytesPerMs
        val silenceMs = silenceBytes / bytesPerMs
        val speechMs = speechBytes / bytesPerMs
        val voicedRatio = if (totalBytes > 0) speechBytes.toDouble() / totalBytes else 0.0

        val pauseCut = silenceMs >= silenceSplitMs && speechMs >= minSpeechMs
        val maxCut = totalMs >= maxChunkMs

        if (pauseCut || maxCut) {
            if (speechMs >= minSpeechMs / 2 && voicedRatio >= 0.22) {
                val out = buffer.toByteArray()
                reset()
                onChunk(out)
            } else {
                reset()
            }
        } else if (silenceMs >= silenceSplitMs * 2 && speechMs < minSpeechMs) {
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
        preRoll.clear()
        preRollSize = 0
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
