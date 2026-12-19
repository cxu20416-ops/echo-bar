package com.echobar.app

import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/**
 * Spoken-language aware VAD chunker for 16 kHz mono PCM16 streams:
 * - 220ms pre-roll prevents clipping opening consonants (/p/, /t/, /s/).
 * - Brief pauses (< 350ms) and breaths are bridged so clauses stay intact.
 * - Natural sentence pauses (>= 680ms after >= 750ms speech) split cleanly.
 * - Continuous fast speech uses a [softMaxMs..hardMaxMs] window: it looks for
 *   the quietest energy dip to split cleanly between words instead of chopping
 *   mid-syllable, and carries a 160ms overlap into the next chunk so boundary
 *   words are never lost.
 */
class AudioVadChunker(
    private val sampleRate: Int = 16000,
    private val baseRmsThreshold: Double = 260.0,
    private val minSpeechMs: Int = 750,
    private val silenceSplitMs: Int = 680,
    private val softMaxMs: Int = 3600,
    private val hardMaxMs: Int = 5200,
    private val peekIntervalMs: Int = 2200,
    private val onLivePeek: ((ByteArray) -> Unit)? = null,
    private val onChunk: (ByteArray) -> Unit
) {
    private val bytesPerMs = sampleRate * 2 / 1000
    private val preRollMaxBytes = 220 * bytesPerMs
    private val overlapBytes = 160 * bytesPerMs
    private val preRoll = ArrayDeque<ByteArray>()
    private var preRollSize = 0

    private val buffer = ByteArrayOutputStream()
    private var inSpeech = false
    private var silenceBytes = 0
    private var speechBytes = 0
    private var lastPeekAtMs = 0L
    private var noiseFloor = baseRmsThreshold * 0.55

    // Track lowest-energy frame index inside [softMaxMs..hardMaxMs] window for soft cut.
    private var bestDipOffset = -1
    private var bestDipRms = Double.MAX_VALUE

    fun feed(pcm: ByteArray, length: Int) {
        if (length <= 1) return
        val rms = computeRms(pcm, length)
        val adaptiveThreshold = maxOf(baseRmsThreshold, noiseFloor * 2.4).coerceAtMost(1400.0)
        val isLoud = rms >= adaptiveThreshold

        if (!inSpeech) {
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
                bestDipOffset = -1
                bestDipRms = Double.MAX_VALUE
                buffer.reset()
                for (frame in preRoll) buffer.write(frame)
                preRoll.clear()
                preRollSize = 0
            } else {
                noiseFloor = noiseFloor * 0.96 + rms * 0.04
            }
            return
        }

        val frameEndOffset = buffer.size() + length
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

        // Emit non-destructive live preview snapshot mid-utterance when enabled.
        val nowMs = System.currentTimeMillis()
        if (onLivePeek != null && speechMs >= 1400 && totalMs < softMaxMs &&
            nowMs - lastPeekAtMs >= peekIntervalMs && voicedRatio >= 0.30
        ) {
            lastPeekAtMs = nowMs
            onLivePeek.invoke(buffer.toByteArray())
        }

        // Natural pause cut: ignore short breaths (< 680ms) so clauses stay complete.
        if (silenceMs >= silenceSplitMs && speechMs >= minSpeechMs) {
            if (voicedRatio >= 0.22) {
                val out = buffer.toByteArray()
                reset()
                onChunk(out)
            } else {
                reset()
            }
            return
        }

        // Discard brief noise blips.
        if (silenceMs >= silenceSplitMs * 2 && speechMs < minSpeechMs) {
            reset()
            return
        }

        // Inside [softMaxMs..hardMaxMs], remember the quietest breath/dip for soft cut.
        if (totalMs >= softMaxMs) {
            if (rms < bestDipRms) {
                bestDipRms = rms
                bestDipOffset = frameEndOffset
            }
            // If we just hit a clear dip right in the soft window, cut immediately without waiting for hardMax.
            val clearDip = !isLoud && silenceMs >= 160 && speechMs >= minSpeechMs
            if (clearDip || totalMs >= hardMaxMs) {
                val all = buffer.toByteArray()
                val cutAt = when {
                    clearDip -> all.size
                    bestDipOffset in (minSpeechMs * bytesPerMs) until all.size -> bestDipOffset
                    else -> all.size
                }
                val chunk = all.copyOfRange(0, cutAt)
                val carryStart = (cutAt - overlapBytes).coerceAtLeast(0)
                val carry = if (carryStart < all.size) all.copyOfRange(carryStart, all.size) else ByteArray(0)

                if (voicedRatio >= 0.22) {
                    onChunk(chunk)
                }

                // Carry tail + tiny overlap forward so continuous speech never drops a syllable.
                reset()
                if (totalMs >= hardMaxMs && carry.isNotEmpty()) {
                    inSpeech = true
                    buffer.write(carry)
                    speechBytes = carry.size
                }
            }
        }
    }

    fun flush() {
        val speechMs = speechBytes / bytesPerMs
        if (inSpeech && speechMs >= 450 && buffer.size() > 0) {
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
        lastPeekAtMs = 0L
        bestDipOffset = -1
        bestDipRms = Double.MAX_VALUE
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
