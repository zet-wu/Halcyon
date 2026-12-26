package com.ella.music.ui.player

import androidx.compose.ui.text.style.TextAlign
import com.ella.music.data.model.LyricLine
import com.ella.music.data.model.TimedTextPart
import org.junit.Assert.*
import org.junit.Test

class LyricLayoutPlanTest {
    @Test fun staticUnitsPreserveShapingGraphemesAndHardBreaks() {
        val text = "生命👨‍👩‍👧‍👦\nsing together مرحبا"
        val units = staticLyricLayoutUnits(text)
        assertEquals(text, units.joinToString(""))
        assertEquals(listOf("生", "命", "👨‍👩‍👧‍👦\n", "sing ", "together ", "مرحبا"), units)
        val rows = balancedLyricRows(IntArray(units.size) { 1 }, lyricUnitBreakAllowedBefore(units), 100, units)
        assertEquals(listOf(0..2, 3..5), rows)
    }
    @Test fun prefersBalancedRowsAndPreservesLatinSyllablesAndPunctuation() {
        assertEquals(listOf(0..3, 4..6), balancedLyricRows(IntArray(7){1}, BooleanArray(7){true}, 6, "春风吹过山谷里".map { it.toString() }))
        val texts = listOf("今", "夜", "sing", "ing", "吧")
        assertEquals(listOf(0..1, 2..4), balancedLyricRows(intArrayOf(1,1,2,2,1), lyricUnitBreakAllowedBefore(texts),5,texts))
        assertFalse(lyricUnitBreakAllowedBefore(listOf("风","，"))[1])
        assertEquals(listOf(0..0,1..2), balancedLyricRows(intArrayOf(1,1,1),booleanArrayOf(true,true,true),10,listOf("a\n","b","c")))
    }

    @Test fun prefersPunctuationAndWhitespaceBoundariesOverEqualSplit() {
        // CJK punctuation: break after '，' instead of cutting mid-clause for equal char counts.
        val commaUnits = staticLyricLayoutUnits("春风吹过山谷，月光洒满")
        val commaRows = balancedLyricRows(
            widths = IntArray(commaUnits.size) { 10 },
            breakBefore = lyricUnitBreakAllowedBefore(commaUnits),
            availableWidth = 80,
            texts = commaUnits
        ).map { r -> commaUnits.subList(r.first, r.last + 1).joinToString("") }
        assertEquals(listOf("春风吹过山谷，", "月光洒满"), commaRows)

        // Short phrase after punctuation (2+ chars) still prefers breaking after '，'.
        val shortTailUnits = staticLyricLayoutUnits("哪怕前方的路再漫长，别怕")
        val shortTailRows = balancedLyricRows(
            widths = IntArray(shortTailUnits.size) { 10 },
            breakBefore = lyricUnitBreakAllowedBefore(shortTailUnits),
            availableWidth = 110,
            texts = shortTailUnits
        ).map { r -> shortTailUnits.subList(r.first, r.last + 1).joinToString("") }
        assertEquals(listOf("哪怕前方的路再漫长，", "别怕"), shortTailRows)

        // CJK phrase space (trailing whitespace on preceding unit): break at space rather than mid-word.
        val spaceUnits = staticLyricLayoutUnits("如果云知道 想你的夜慢慢熬")
        val spaceWidths = IntArray(spaceUnits.size) { i -> if (spaceUnits[i].endsWith(' ')) 13 else 10 }
        val spaceRows = balancedLyricRows(
            widths = spaceWidths,
            breakBefore = lyricUnitBreakAllowedBefore(spaceUnits),
            availableWidth = 100,
            texts = spaceUnits
        ).map { r -> spaceUnits.subList(r.first, r.last + 1).joinToString("").trim() }
        assertEquals(listOf("如果云知道", "想你的夜慢慢熬"), spaceRows)

        // Standalone blank unit after punctuation (timed lyrics): break after the blank separator.
        val timedCommaUnits = listOf("春", "风", "吹", "来", "，", " ", "月", "光", "洒", "满", "山", "谷")
        val timedCommaBreak = lyricUnitBreakAllowedBefore(timedCommaUnits).also { it[5] = false }
        val timedCommaRows = balancedLyricRows(
            widths = intArrayOf(10, 10, 10, 10, 10, 4, 10, 10, 10, 10, 10, 10),
            breakBefore = timedCommaBreak,
            availableWidth = 80,
            texts = timedCommaUnits
        ).map { r -> timedCommaUnits.subList(r.first, r.last + 1).joinToString("").trim() }
        assertEquals(listOf("春风吹来，", "月光洒满山谷"), timedCommaRows)

        // Opening CJK bracket prefers staying with its enclosed phrase on the next row.
        val openParenUnits = staticLyricLayoutUnits("春风吹过（轻轻地）")
        val openParenRows = balancedLyricRows(
            widths = IntArray(openParenUnits.size) { 10 },
            breakBefore = lyricUnitBreakAllowedBefore(openParenUnits),
            availableWidth = 80,
            texts = openParenUnits
        ).map { r -> openParenUnits.subList(r.first, r.last + 1).joinToString("") }
        assertEquals(listOf("春风吹过", "（轻轻地）"), openParenRows)

        // CJK punctuation does not glue onto a following Latin word in staticLyricLayoutUnits.
        val mixedUnits = staticLyricLayoutUnits("春风，stay with me")
        assertEquals(listOf("春", "风", "，", "stay ", "with ", "me"), mixedUnits)

        // English comma beats a plain word space, while a tiny leading stub ('Hey,') is not stranded.
        val enCommaUnits = listOf("When ", "you ", "feel ", "tired, ", "I ", "will ", "always ", "stay ", "here")
        val enCommaRows = balancedLyricRows(
            widths = intArrayOf(50, 40, 50, 70, 20, 50, 70, 50, 40),
            breakBefore = lyricUnitBreakAllowedBefore(enCommaUnits),
            availableWidth = 300,
            texts = enCommaUnits
        ).map { r -> enCommaUnits.subList(r.first, r.last + 1).joinToString("").trim() }
        assertEquals(listOf("When you feel tired,", "I will always stay here"), enCommaRows)

        val enStubUnits = listOf("Hey, ", "I ", "know ", "you're ", "tired ", "right ", "now")
        val enStubRows = balancedLyricRows(
            widths = intArrayOf(50, 20, 50, 70, 60, 60, 30),
            breakBefore = lyricUnitBreakAllowedBefore(enStubUnits),
            availableWidth = 300,
            texts = enStubUnits
        ).map { r -> enStubUnits.subList(r.first, r.last + 1).joinToString("").trim() }
        assertNotEquals("Hey,", enStubRows.first())
    }

    @Test fun nonPunctuationWrapPrefersSlightlyLongerEarlierRows() {
        val tenChars = "我喜欢你在阳光下微笑".map { it.toString() }
        val twoRows = balancedLyricRows(IntArray(tenChars.size) { 10 }, BooleanArray(tenChars.size) { true }, 80, tenChars)
        assertEquals(2, twoRows.size)
        assertTrue(
            "Expected earlier row to be longer than later row, got ${twoRows.map { it.count() }}",
            twoRows[0].count() > twoRows[1].count()
        )
        assertTrue("Expected balanced non-orphan tail, got ${twoRows.map { it.count() }}", twoRows[1].count() >= 3)

        val twentyOneChars = "我喜欢你在阳光下微笑着看着你慢慢走过山谷里".map { it.toString() }
        val threeRows = balancedLyricRows(
            IntArray(twentyOneChars.size) { 10 },
            BooleanArray(twentyOneChars.size) { true },
            100,
            twentyOneChars
        )
        assertEquals(3, threeRows.size)
        assertTrue(
            "Expected top-heavy multi-row wrap, got ${threeRows.map { it.count() }}",
            threeRows[0].count() >= threeRows[1].count() && threeRows[1].count() > threeRows[2].count()
        )
    }
    @Test fun phraseFragmentsUseMeasuredDistanceAndKeepSourceSeekTimeAndGraphemes() {
        val customMeasurer = object : LyricTextMeasurer {
            override fun measureRun(text: String, style: MeasuredTextStyle): MeasuredRun {
                val width = when {
                    text.trim() == "iii" -> 10f
                    text.trim() == "WWW" -> 30f
                    else -> text.length * 10f
                }
                return MeasuredRun(width, style.lineHeightSp, style.fontSizeSp, isRtl = false)
            }
        }
        val phraseLine = com.ella.music.data.model.LyricLine(
            timeMs = 1_000L,
            endMs = 5_000L,
            text = "iii WWW",
            parts = listOf(
                com.ella.music.data.model.TimedTextPart(0, 7, "iii WWW", 1_000L, 5_000L, 1_000L, 5_000L)
            )
        )
        val phrasePrepared = prepareVocalForRender(phraseLine, VocalRenderConfig())
        val phrasePlan = LyricLayoutEngine.layoutVocal(
            prepared = phrasePrepared,
            maxWidthPx = 35f,
            style = LyricRenderStyle(primarySizeSp = 10f, fontScale = 1f),
            measurer = customMeasurer
        )
        assertEquals(2, phrasePlan.blocks.size)
        assertTrue(phrasePlan.blocks.all { it.seekStartMs == 1_000L })

        val family = "生命👨‍👩‍👧‍👦"
        val familyLine = com.ella.music.data.model.LyricLine(
            timeMs = 0L,
            endMs = 4_000L,
            text = family,
            parts = listOf(
                com.ella.music.data.model.TimedTextPart(0, family.length, family, 0L, 4_000L, 0L, 4_000L)
            )
        )
        val familyPlan = LyricLayoutEngine.layoutVocal(
            prepared = prepareVocalForRender(familyLine, VocalRenderConfig()),
            maxWidthPx = 10f,
            style = LyricRenderStyle(primarySizeSp = 10f, fontScale = 1f),
            measurer = customMeasurer
        )
        assertEquals(3, familyPlan.blocks.size)
        assertEquals(family, familyPlan.blocks.joinToString("") { it.text })
    }
    @Test fun candidateBudgetHandlesLongLines() {
        assertTrue(balancedLyricRows(IntArray(120) { 10 }, BooleanArray(120) { true }, 320).isNotEmpty())
        val rows = balancedLyricRows(IntArray(1000) { 10 }, BooleanArray(1000) { true }, 320)
        assertEquals(1000, rows.sumOf { it.count() })
        assertTrue(rows.all { it.count() <= 32 })
    }
    @Test fun sweepUsesVisualDistanceAndRespectsDirectionAndGaps() {
        val rtl = SweepSegment(androidx.compose.ui.geometry.Rect(0f,0f,20f,10f),true,100.0,300.0)
        assertEquals(0f,rtl.fraction(50),0f)
        assertEquals(.5f,rtl.fraction(200),0f)
        assertEquals(1f,rtl.fraction(400),0f)
        val spans = readingSpans(
            "na na un",
            listOf(
                PreparedPronSegment(0, 2, "na", SegmentTiming.Timed(100, 200)),
                PreparedPronSegment(3, 5, "na", SegmentTiming.Timed(300, 400)),
                PreparedPronSegment(6, 8, "un", SegmentTiming.Static)
            )
        )
        assertEquals(listOf(ReadingSpan(0,2,100,200),ReadingSpan(3,5,300,400)),spans)
    }

    private fun wordTimedLine(words: List<String>): LyricLine {
        var cursor = 0
        val parts = words.mapIndexed { idx, w ->
            val start = cursor
            cursor += w.length
            val tStart = (idx + 1) * 1_000L
            val tEnd = tStart + 800L
            TimedTextPart(
                from = start,
                until = cursor,
                text = w,
                sourceStartMs = tStart,
                sourceEndMs = tEnd,
                startMs = tStart,
                endMs = tEnd
            )
        }
        return LyricLine(
            timeMs = 1_000L,
            endMs = (words.size + 1) * 1_000L,
            text = words.joinToString(""),
            parts = parts
        )
    }

    private val charWidthMeasurer = object : LyricTextMeasurer {
        override fun measureRun(text: String, style: MeasuredTextStyle): MeasuredRun =
            MeasuredRun(
                widthPx = text.length * style.fontSizeSp,
                heightPx = style.lineHeightSp,
                baselinePx = style.fontSizeSp,
                isRtl = false
            )
    }

    @Test fun wrappedEnglishWordTimedRowsAlignLeftWithoutLeadingSpaceIndentation() {
        val line = wordTimedLine(listOf("It's", " been", " a", " long", " day", " without", " you,", " my", " friend"))
        val prepared = prepareVocalForRender(line, VocalRenderConfig())
        val style = LyricRenderStyle(primarySizeSp = 10f, fontScale = 1f)
        val plan = LyricLayoutEngine.layoutVocal(
            prepared = prepared,
            maxWidthPx = 180f,
            style = style,
            measurer = charWidthMeasurer,
            textAlign = TextAlign.Start
        )
        assertTrue("Expected >= 3 wrapped rows, got ${plan.rows.size}", plan.rows.size >= 3)
        plan.rows.forEach { row ->
            val firstVisible = plan.blocks.first { it.rowIndex == row.rowIndex && it.text.isNotEmpty() }
            assertEquals("Row ${row.rowIndex} must start flush at left=0", 0f, firstVisible.bounds.left, 0.01f)
            assertFalse(
                "Row ${row.rowIndex} first block '${firstVisible.text}' must not start with whitespace",
                firstVisible.text.first().isWhitespace()
            )
        }
    }

    @Test fun wrappedEnglishWordTimedRowsTrimTrailingSpaceInCenterAndEndAlignment() {
        val line = wordTimedLine(listOf("It's", " been", " a", " long", " day", " without", " you,", " my", " friend"))
        val prepared = prepareVocalForRender(line, VocalRenderConfig())
        val style = LyricRenderStyle(primarySizeSp = 10f, fontScale = 1f)
        val maxWidth = 180f

        val endPlan = LyricLayoutEngine.layoutVocal(
            prepared = prepared,
            maxWidthPx = maxWidth,
            style = style,
            measurer = charWidthMeasurer,
            textAlign = TextAlign.End
        )
        assertTrue(endPlan.rows.size >= 3)
        endPlan.rows.forEach { row ->
            val rowVisible = endPlan.blocks.filter { it.rowIndex == row.rowIndex && it.text.isNotEmpty() }
            val lastVisible = rowVisible.last()
            assertFalse(
                "Non-final row ${row.rowIndex} must not retain trailing space in '${lastVisible.text}'",
                row.rowIndex < endPlan.rows.lastIndex && lastVisible.text.last().isWhitespace()
            )
            assertEquals(
                "Row ${row.rowIndex} right edge must touch maxWidthPx",
                maxWidth,
                lastVisible.bounds.right,
                0.01f
            )
        }

        val centerPlan = LyricLayoutEngine.layoutVocal(
            prepared = prepared,
            maxWidthPx = maxWidth,
            style = style,
            measurer = charWidthMeasurer,
            textAlign = TextAlign.Center
        )
        centerPlan.rows.forEach { row ->
            val rowVisible = centerPlan.blocks.filter { it.rowIndex == row.rowIndex && it.text.isNotEmpty() }
            val leftEdge = rowVisible.first().bounds.left
            val rightMargin = maxWidth - rowVisible.last().bounds.right
            assertEquals(
                "Row ${row.rowIndex} must be visually centered without trailing space bias",
                leftEdge,
                rightMargin,
                0.5f
            )
        }

        val staticRows = LyricLayoutEngine.layoutStaticRows(
            text = line.text,
            maxWidthPx = maxWidth,
            style = MeasuredTextStyle(fontSizeSp = 10f, lineHeightSp = 12f),
            measurer = charWidthMeasurer
        )
        assertTrue(staticRows.size >= 3)
        staticRows.forEachIndexed { idx, rowText ->
            assertFalse("Static row $idx should not have leading space: '$rowText'", rowText.startsWith(' '))
            assertFalse("Static row $idx should not have trailing space: '$rowText'", rowText.endsWith(' '))
        }
    }

    @Test fun standaloneBlankSeparatorsDoNotIndentContinuationRows() {
        val text = "Alpha Bravo Charlie Delta"
        val line = LyricLine(
            timeMs = 1_000L,
            endMs = 5_000L,
            text = text,
            parts = listOf(
                TimedTextPart(0, 5, "Alpha", 1_000L, 1_800L, 1_000L, 1_800L),
                TimedTextPart(5, 6, " "), // static space separator
                TimedTextPart(6, 11, "Bravo", 1_800L, 2_600L, 1_800L, 2_600L),
                TimedTextPart(11, 12, " ", 2_600L, 2_700L, 2_600L, 2_700L), // timed space separator
                TimedTextPart(12, 19, "Charlie", 2_700L, 3_800L, 2_700L, 3_800L),
                TimedTextPart(19, 20, " "), // static space separator
                TimedTextPart(20, 25, "Delta", 3_800L, 5_000L, 3_800L, 5_000L)
            )
        )
        val prepared = prepareVocalForRender(line, VocalRenderConfig())
        assertEquals(line.parts.map { it.text }, prepared.segments.map { it.text })
        assertEquals(line.parts.map { it.startMs }, prepared.segments.map { it.seekStartMs })
        assertEquals((0 until prepared.segments.size).toList(), prepared.segments.map { it.sourcePartIndex })

        val plan = LyricLayoutEngine.layoutVocal(
            prepared = prepared,
            maxWidthPx = 135f,
            style = LyricRenderStyle(primarySizeSp = 10f, fontScale = 1f),
            measurer = charWidthMeasurer,
            textAlign = TextAlign.Start
        )
        assertEquals(2, plan.rows.size)
        plan.rows.forEach { row ->
            val firstVisible = plan.blocks.first { it.rowIndex == row.rowIndex && it.text.isNotEmpty() }
            assertEquals("Row ${row.rowIndex} must align flush left", 0f, firstVisible.bounds.left, 0.01f)
            assertFalse(firstVisible.text.first().isWhitespace())
        }
    }

    @Test fun preparationPreservesAuthoredWhitespaceTimingAndIndices() {
        val words = listOf("Hello", "\n ", "world", " ", " again")
        val line = wordTimedLine(words)
        val segments = prepareVocalForRender(line, VocalRenderConfig()).segments
        assertEquals(words, segments.map { it.text })
        segments.forEachIndexed { index, seg ->
            assertEquals(index, seg.sourcePartIndex)
            assertEquals(line.text.substring(seg.from, seg.until), seg.text)
            assertEquals(line.parts[index].startMs, seg.seekStartMs)
        }
    }

    @Test fun staticWrappingExcludesOnlySpacesOutsideTheRow() {
        val style = MeasuredTextStyle(fontSizeSp = 10f, lineHeightSp = 12f, isBold = true)
        fun rows(text: String, width: Float) =
            LyricLayoutEngine.layoutStaticRows(text, width, style, charWidthMeasurer)
        assertEquals(listOf("aaa bb", "cccc"), rows("aaa bb cccc", 60f))
        assertEquals(listOf("aaa", "bb", "cccc"), rows("aaa bb cccc", 59f))
        assertEquals(listOf("one", "  two"), rows("one\n  two", 200f))
    }

    @Test fun hardBreakInsideTimedSegmentRetainsSeekTarget() {
        val model = prepareVocalForRender(wordTimedLine(listOf("one\ntwo")), VocalRenderConfig())
        val plan = LyricLayoutEngine.layoutVocal(
            model, 200f, LyricRenderStyle(primarySizeSp = 10f, fontScale = 1f), charWidthMeasurer
        )
        assertEquals(2, plan.rows.size)
        assertEquals(listOf("one", "two"), plan.blocks.map { it.text })
        assertEquals(listOf(1000L, 1000L), plan.blocks.map { it.seekStartMs })
    }

    @Test fun timedRowsFitAtTheVisibleBoundaryIncludingGreedyTail() {
        fun rows(words: List<String>, width: Float): List<String> {
            val plan = LyricLayoutEngine.layoutVocal(
                prepareVocalForRender(wordTimedLine(words), VocalRenderConfig()),
                width, LyricRenderStyle(primarySizeSp = 10f, fontScale = 1f), charWidthMeasurer
            )
            return plan.rows.map { row ->
                plan.blocks.filter { it.rowIndex == row.rowIndex }.joinToString("") { it.text }
            }
        }
        val words = listOf("aaa", " bb", " cccc")
        assertEquals(listOf("aaa", "bb", "cccc"), rows(words, 59f))
        assertEquals(listOf("aaa bb", "cccc"), rows(words, 60f))
        assertEquals(listOf("aaa bb", "cccc"), rows(words, 61f))
        assertEquals(listOf("one", "two"), rows(listOf("one\n", "two"), 200f))
        val longLine = List(126) { if (it == 0) "aa" else " aa" }
        assertEquals(List(63) { "aa aa" }, rows(longLine, 50f))
    }

    @Test fun consecutiveHardBreaksAgreeAcrossSegmentBoundariesStaticAndRuby() {
        val style = LyricRenderStyle(primarySizeSp = 10f, fontScale = 1f)
        fun vocalRows(words: List<String>): List<String> {
            val plan = LyricLayoutEngine.layoutVocal(
                prepareVocalForRender(wordTimedLine(words), VocalRenderConfig()),
                200f, style, charWidthMeasurer
            )
            return plan.rows.map { row ->
                plan.blocks.filter { it.rowIndex == row.rowIndex }.joinToString("") { it.text }
            }
        }
        val expected = listOf("one", "", "two")
        assertEquals(expected, vocalRows(listOf("one\n\ntwo")))
        assertEquals(expected, vocalRows(listOf("one\n\n", "two")))
        assertEquals(expected, vocalRows(listOf("one", "\n\n", "two")))
        assertEquals(expected, vocalRows(listOf("one\n", "\n", "two")))
        assertEquals(expected, vocalRows(listOf("one", "\n", "\n", "two")))
        assertEquals(
            expected,
            LyricLayoutEngine.layoutStaticRows(
                "one\n\ntwo",
                200f,
                MeasuredTextStyle(fontSizeSp = 10f, lineHeightSp = 12f),
                charWidthMeasurer
            )
        )

        val rubyLine = LyricLine(
            timeMs = 1_000L,
            endMs = 3_000L,
            text = "命\n\n詩",
            parts = listOf(
                TimedTextPart(
                    from = 0, until = 3, text = "命\n\n",
                    sourceStartMs = 1_000L, sourceEndMs = 2_000L,
                    startMs = 1_000L, endMs = 2_000L,
                    ruby = listOf(com.ella.music.data.model.LyricRubyPart("いのち", 1_000L, 2_000L))
                ),
                TimedTextPart(
                    from = 3, until = 4, text = "詩",
                    sourceStartMs = 2_000L, sourceEndMs = 3_000L,
                    startMs = 2_000L, endMs = 3_000L
                )
            )
        )
        val rubyPlan = LyricLayoutEngine.layoutVocal(
            prepareVocalForRender(rubyLine, VocalRenderConfig()),
            200f, style, charWidthMeasurer
        )
        assertEquals(3, rubyPlan.rows.size)
        assertEquals(listOf("いのち"), rubyPlan.blocks.first { it.text == "命" }.rubyRuns.map { it.text })
    }
}
