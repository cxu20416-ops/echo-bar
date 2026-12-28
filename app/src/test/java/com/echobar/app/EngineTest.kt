package com.echobar.app

import org.junit.Assert.*
import org.junit.Test

class EngineTest {
    private fun segments(ms: Int, silence: Int = 1200): List<Int> {
        val chunks = mutableListOf<Int>()
        val vad = AudioVadChunker(onChunk = { chunks += it.size / 32 })
        val signal = ByteArray(640) { if (it % 2 == 0) 0 else 8 }
        repeat(15) { vad.feed(ByteArray(640), 640) }
        repeat(ms / 20) { vad.feed(signal, 640) }
        repeat(silence / 20) { vad.feed(ByteArray(640), 640) }
        vad.flush()
        return chunks
    }

    @Test
    fun shortReplies() {
        for (n in listOf(300, 500, 700, 800, 1000)) assertEquals(1, segments(n).size)
    }

    @Test fun rejectsClick() = assertTrue(segments(60, 2000).isEmpty())

    @Test fun keepsLastWord() = assertEquals(1, segments(260, 0).size)

    @Test fun sustainedVoice() = assertTrue(segments(11000).size >= 2)

    @Test fun boundedLength() = assertTrue(segments(15000).all { it <= 5200 })

    @Test
    fun avoidsOverlap() {
        val t = Timing.captions(listOf(Cue(0, 800, "A"), Cue(200, 1000, "B")), false)
        assertTrue(t.contains("00:00:00,000 --> 00:00:00,200"))
    }

    @Test
    fun exportAll() {
        val t = Timing.captions(List(505) { Cue(it * 200L, it * 200L + 100, "line") }, false)
        assertEquals(505, t.lines().count { " --> " in it })
    }

    @Test
    fun vtt() =
        assertTrue(
            Timing.captions(listOf(Cue(1234, 2567, "Hola")), true)
                .startsWith("WEBVTT\n\n1\n00:00:01.234")
        )

    @Test
    fun stableOrder() {
        val out = mutableListOf<String>()
        val queue = Ordered<String> { out.add(it) }
        queue.finish(2, "B")
        queue.finish(1, "A")
        queue.finish(0, "A")
        assertEquals(listOf("A", "A", "B"), out)
    }

    @Test
    fun failedProviderCoolsDown() {
        val h = Health()
        h.record("a", 900, false, 100)
        assertEquals(listOf("b"), h.order("a", "b", 101))
        assertEquals("a", h.order("a", "b", 50000).first())
    }

    @Test
    fun prefersFastEngine() {
        val h = Health()
        h.record("a", 950, true, 0)
        h.record("b", 250, true, 0)
        assertEquals("b", h.order("a", "b", 1).first())
    }
}
