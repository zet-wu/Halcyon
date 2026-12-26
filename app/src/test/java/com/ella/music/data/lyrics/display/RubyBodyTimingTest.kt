package com.ella.music.data.lyrics.display

import com.ella.music.data.lyrics.loadAndProjectTtml
import com.ella.music.data.model.LyricLine
import com.ella.music.data.model.LyricRubyPart
import com.ella.music.data.model.TimedTextPart
import com.ella.music.data.model.shiftedBy
import org.junit.Assert.*
import org.junit.Test

class RubyBodyTimingTest {
    private fun project(mode: String, suffix: String = ""): List<TimedTextPart> {
        val xml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:tts="http://www.w3.org/ns/ttml#styling"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal" $mode>
            <body><div><p begin="23.701" end="28.000"><span tts:ruby="container"><span tts:ruby="base">甲</span><span tts:ruby="text" begin="23.701" end="26.445">あ</span></span><span tts:ruby="container"><span tts:ruby="base">乙</span><span tts:ruby="text" begin="26.445" end="26.853">い</span></span>$suffix</p></div></body></tt>
        """.trimIndent()
        return loadAndProjectTtml(xml)!!.lyrics.single().parts
    }

    @Test fun fullRubyAnchorsPrecedeGapAllocationEvenWithoutTimedSiblings() {
        for (suffix in listOf("", """<span begin="26.853" end="28.000">丙</span>""")) {
            val body = project("", suffix).take(2)
            assertEquals(listOf(23701L, 26445L), body.map { it.startMs })
            assertEquals(listOf(26445L, 26853L), body.map { it.endMs })
            assertTrue(body.all { it.sourceStartMs == null && it.sourceEndMs == null })
        }
    }

    @Test fun explicitLineModeStillKeepsRubyTimesWithoutWordTimes() {
        val body = project("itunes:timing=\"Line\"")
        assertTrue(body.all { it.startMs == null && it.endMs == null })
        assertEquals(26445L, body.last().ruby.single().startMs)
    }

    private fun body(vararg ruby: LyricRubyPart, start: Long? = null, end: Long? = null) =
        TimedTextPart(0, 1, "字", start, end, start, end, ruby.toList())

    private fun allocate(vararg parts: TimedTextPart) =
        LyricLine(100, "字".repeat(parts.size), 1000, id = "v", parts = parts.toList())
            .withAllocatedInternalTimings()

    @Test fun partialEdgesLeaveSpaceAndDoNotReuseEstimatesAfterOffset() {
        val line = allocate(
            body(LyricRubyPart("a"), LyricRubyPart("b", 300, 400)),
            body(LyricRubyPart("c", 600, 700), LyricRubyPart("d"))
        )
        assertEquals(listOf(100L, 600L), line.parts.map { it.startMs })
        assertEquals(listOf(400L, 1000L), line.parts.map { it.endMs })
        val shifted = listOf(line).shiftedBy(100).single().copy(endMs = 1400).withAllocatedInternalTimings()
        assertEquals(1400L, shifted.parts.last().ruby.last().endMs)
        val restored = listOf(shifted).shiftedBy(-100).single().copy(endMs = 1000)
        assertEquals(line, restored.withAllocatedInternalTimings())
    }

    @Test fun innerMissingAndSingleParentEndpointPreserveOuterBounds() {
        val part = allocate(body(
            LyricRubyPart("a", 200, 300), LyricRubyPart("b"), LyricRubyPart("c", 500, 600),
            start = 150
        )).parts.single()
        assertEquals(150L, part.startMs)
        assertEquals(600L, part.endMs)
        assertEquals(300L, part.ruby[1].startMs)
        assertEquals(500L, part.ruby[1].endMs)
        assertNull(part.sourceEndMs)
    }

    @Test fun oneChildEndpointCannotStandForBothEdges() {
        val part = allocate(body(LyricRubyPart("a", endMs = 450))).parts.single()
        assertEquals(100L, part.startMs)
        assertEquals(450L, part.endMs)
        val invalid = allocate(body(LyricRubyPart("a", 500, 400))).parts.single()
        assertNull(invalid.startMs)
        assertNull(invalid.endMs)
    }

    @Test fun knownOverlapsAndZeroLengthAreNotRedistributed() {
        val parts = allocate(
            body(LyricRubyPart("a", 100, 500)), body(LyricRubyPart("b", 400, 600)),
            body(LyricRubyPart("c", 800, 800))
        ).parts
        assertEquals(listOf(100L, 400L, 800L), parts.map { it.startMs })
        assertEquals(listOf(500L, 600L, 800L), parts.map { it.endMs })
    }

    @Test fun constrainedCutsRespectLaterSiblingsOrLeaveConflictsUnresolved() {
        fun interior(start: Long, end: Long) =
            body(LyricRubyPart("a"), LyricRubyPart("b", start, end), LyricRubyPart("c"))
        val anchor = body(start = 900, end = 1000)
        val parts = allocate(body(), body(), interior(350, 600), anchor).parts
        assertEquals(350L, parts[1].endMs)
        assertEquals(350L, parts[2].startMs)
        val conflict = allocate(interior(300, 600), interior(400, 700), anchor).parts
        assertTrue(conflict.take(2).all { it.startMs == null && it.endMs == null })
    }

    @Test fun shrinkingDurationDoesNotReusePreviousRubyOrBodyEstimates() {
        val raw = LyricLine(100, "字字", id = "v", parts = listOf(
            body(LyricRubyPart("a", 100, 400), LyricRubyPart("b")), body()
        ))
        val previous = listOf(raw).withVocalPlaybackIntervals(songDurationMs = 3000)
        val shorter = previous.withVocalPlaybackIntervals(songDurationMs = 1000)
        assertEquals(listOf(raw).withVocalPlaybackIntervals(songDurationMs = 1000), shorter)
        assertEquals(1000L, shorter.single().endMs)
    }

    @Test fun forcedBoundaryRedistributesTheRemainingGap() {
        val parts = allocate(
            body(LyricRubyPart("a", 100, 600), LyricRubyPart("b")), body(), body()
        ).parts
        assertEquals(listOf(600L, 800L, 1000L), parts.map { it.endMs })
    }
}
