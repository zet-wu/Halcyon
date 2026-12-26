package com.ella.music.ui.player

import com.ella.music.data.model.TimedTextPart
import org.junit.Assert.*
import org.junit.Test

class PronunciationAlignmentTest {
    private fun word(start: Long, end: Long) =
        PreparedBodySegment(0, 0, 1, "字", SegmentTiming.Timed(start, end), start, emptyList(), emptyList())

    private fun reading(start: Long, end: Long, text: String = "a") =
        TimedTextPart(0, text.length, text, startMs = start, endMs = end)

    private fun align(words: List<PreparedBodySegment>, vararg readings: TimedTextPart) =
        alignPronunciationToBodySegments(words, readings.toList())

    @Test fun adjacentWordsDoNotStealShortReadings() {
        for (length in listOf(18L, 22L, 25L, 26L)) {
            val end = 100 + length
            val words = listOf(word(0, 100), word(100, end), word(end, 300))
            for (start in listOf(100L, 101L)) {
                val run = align(words, reading(start, end))!![1]!!.single()
                assertEquals(SegmentTiming.Timed(start, end), run.timing)
            }
        }
    }

    @Test fun exactThenContainedThenOverlapAndEndpointError() {
        fun owner(a: PreparedBodySegment, b: PreparedBodySegment) =
            align(listOf(a, b), reading(100, 120))!!.keys.single()
        assertEquals(1, owner(word(95, 125), word(100, 120)))
        assertEquals(0, owner(word(90, 130), word(101, 120)))
        assertEquals(1, owner(word(95, 110), word(101, 125)))
        assertEquals(0, owner(word(90, 120), word(100, 140)))
        assertNull(align(listOf(word(90, 120), word(100, 130)), reading(100, 120)))
        assertNull(align(listOf(word(100, 120), word(100, 120)), reading(100, 120)))
    }

    @Test fun orderingCanResolveTiesButNeverReverseWords() {
        val words = listOf(word(90, 120), word(100, 130))
        val matched = align(words, reading(100, 130), reading(100, 120))!!
        assertEquals(2, matched[1]!!.size)
        assertNull(align(words, reading(100, 130), reading(90, 120)))
    }

    @Test fun pauseNeedsRealOverlapAndStopsAtNextWordPlusTolerance() {
        val words = listOf(word(0, 100), word(200, 300))
        assertEquals(0, align(words, reading(0, 200))!!.keys.single())
        assertEquals(0, align(words, reading(0, 225))!!.keys.single())
        assertNull(align(words, reading(0, 226)))
        assertNull(align(words, reading(0, 100), reading(100, 110)))
        assertNull(align(words, reading(200, 326)))
    }

    @Test fun bracketsFollowAdjacentSoundsWithoutMaskingTimingErrors() {
        val words = listOf(word(0, 100), word(100, 122))
        val result = align(words, reading(0, 100), reading(100, 100, "("),
            reading(100, 122, "to"), reading(122, 122, ")"))!!
        assertEquals(listOf("(", "to", ")"), result[1]!!.map { it.text })
        assertNull(align(words, reading(0, 0, "("), reading(30, 100)))
        assertNull(align(words, reading(0, 60), reading(100, 100, ")")))
    }

    @Test fun pointsNeedUniqueContainmentAndAtLeastOnePositiveReading() {
        val words = listOf(word(0, 100), word(100, 200))
        assertNull(align(words, reading(50, 50)))
        assertNull(align(words, reading(0, 100), reading(201, 201)))
        assertNull(align(words, reading(0, 100), reading(150, 140)))
        assertNull(align(words, reading(0, 100), TimedTextPart(0, 1, "b", startMs = 100)))
        val match = align(words, reading(0, 100), reading(100, 100), reading(100, 200))!!
        assertEquals(2, match[1]!!.size)
    }

    @Test fun severalSyllablesKeepTheirOwnIntervalsAndInternalPause() {
        val parts = align(listOf(word(100, 400)), reading(100, 200), reading(230, 400))!!
        assertEquals(listOf(SegmentTiming.Timed(100, 200), SegmentTiming.Timed(230, 400)),
            parts[0]!!.map { it.timing })
    }
}
