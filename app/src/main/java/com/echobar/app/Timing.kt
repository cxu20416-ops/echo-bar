package com.echobar.app

import java.util.Locale

enum class Pace(val label: String, val gap: Int, val soft: Int, val hard: Int, val draft: Int) {
    FAST("极速", 280, 1800, 3000, 800),
    NORMAL("均衡", 440, 3000, 4800, 1300),
    EXACT("精准", 620, 4800, 7800, 2200),
}

data class Cue(val start: Long, val end: Long, val text: String)

object Timing {
    fun captions(input: List<Cue>, vtt: Boolean): String {
        val lines = input.sortedBy { it.start }
        var previous = -1L
        val starts =
            lines.map {
                previous = maxOf(previous + 1, it.start)
                previous
            }
        fun time(ms: Long): String {
            val value =
                String.format(
                    Locale.US,
                    "%02d:%02d:%02d,%03d",
                    ms / 3600000,
                    ms / 60000 % 60,
                    ms / 1000 % 60,
                    ms % 1000,
                )
            return if (vtt) value.replace(',', '.') else value
        }
        return (if (vtt) "WEBVTT\n\n" else "") +
            lines
                .mapIndexed { i, c ->
                    val start = starts[i]
                    val end =
                        maxOf(
                            start + 1,
                            minOf(
                                maxOf(start + 850, c.end),
                                starts.getOrNull(i + 1) ?: Long.MAX_VALUE,
                            ),
                        )
                    "${i+1}\n${time(start)} --> ${time(end)}\n${c.text.trim().replace(Regex("\\n+"), "\n")}"
                }
                .joinToString("\n\n")
    }
}

/** Deliver completed calls in capture order, including failed or cancelled slots. */
class Ordered<T>(private val emit: (T) -> Unit) {
    private val waiting = mutableMapOf<Int, T>()
    private var next = 0

    fun finish(number: Int, result: T) {
        if (number < next) return
        waiting[number] = result
        while (waiting.containsKey(next)) emit(waiting.remove(next++)!!)
    }
}

class Health {
    private val delay = mutableMapOf<String, Long>()
    private val retry = mutableMapOf<String, Long>()

    @Synchronized
    fun record(p: String, ms: Long, ok: Boolean, now: Long) {
        if (ok) {
            delay[p] = ((delay[p] ?: ms) * 2 + ms) / 3
            retry.remove(p)
        } else retry[p] = now + 45000
    }

    @Synchronized
    fun order(first: String, second: String, now: Long): List<String> {
        val both = listOf(first, second)
        val ready = both.filter { (retry[it] ?: 0) <= now }.ifEmpty { both }
        return ready.sortedBy { (delay[it] ?: 700L) + if (it == first) 0 else 250 }
    }
}
