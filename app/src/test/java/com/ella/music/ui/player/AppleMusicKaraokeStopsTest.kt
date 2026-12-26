package com.ella.music.ui.player

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Karaoke sweep / sheen gradients must never hand a linear brush a descending stop list,
 * or the feathered edge inverts mid-word. Also guards QZ trail soft-edge + 七彩 spectrum.
 */
class AppleMusicKaraokeStopsTest {

    private fun Array<Pair<Float, Color>>.assertAscending(label: String) {
        assertTrue("$label: stops outside 0..1 -> ${map { it.first }}", all { it.first in 0f..1f })
        toList().zipWithNext().forEach { (a, b) ->
            assertTrue(
                "$label: ${a.first} > ${b.first} in ${map { it.first }}",
                a.first <= b.first
            )
        }
    }

    @Test
    fun fillStopsStayOrderedDefaultAndQz() {
        var progress = 0f
        while (progress <= 1f) {
            listOf(0.15f, 0.38f, 0.55f).forEach { feather ->
                karaokeFillStops(progress, Color.White, isRtl = false, feather = feather)
                    .assertAscending("ltr@$progress/$feather")
                karaokeFillStops(progress, Color.White, isRtl = true, feather = feather)
                    .assertAscending("rtl@$progress/$feather")
                karaokeFillStops(progress, Color.White, isRtl = false, feather = feather, qzCentered = true)
                    .assertAscending("qz-ltr@$progress/$feather")
                karaokeFillStops(progress, Color.White, isRtl = true, feather = feather, qzCentered = true)
                    .assertAscending("qz-rtl@$progress/$feather")
            }
            progress += 0.01f
        }
    }

    @Test
    fun spectrumRainbowHasSevenStopsAndContinuousHue() {
        assertTrue(
            "expected 7 ROYGBIV stops, got ${LyricSpectrumRainbowColors.size}",
            LyricSpectrumRainbowColors.size == 7
        )
        // No legacy Google four-stop palette
        val packed = LyricSpectrumRainbowColors.map {
            ((it.red * 255).toInt() shl 16) or ((it.green * 255).toInt() shl 8) or (it.blue * 255).toInt()
        }
        assertTrue("must not use Google #EA4335", 0xEA4335 !in packed)
        assertTrue("must not use Google #4285F4", 0x4285F4 !in packed)

        val redish = karaokeRainbowColor(0f, 1f)
        val mid = karaokeRainbowColor(0.5f, 1f)
        val violetish = karaokeRainbowColor(1f, 1f)
        assertTrue("pos0 should be red-dominant", redish.red > redish.blue && redish.red >= redish.green)
        assertTrue(
            "pos1 should be blue/violet-dominant",
            violetish.blue >= violetish.green * 0.5f || (violetish.red > 0.25f && violetish.blue > 0.25f)
        )
        assertTrue("mid should differ from ends", mid != redish && mid != violetish)
        assertTrue("HDR ratio within the 1.5x-2.5x setting range", LyricHdrBrightnessRatio in 1.5f..2.5f)
    }

    @Test
    fun haloMaskStopsHandleBoundaryAndMidProgressForLtrAndRtl() {
        val ltrZero = karaokeHaloMaskStops(0f, isRtl = false, feather = 0.25f)
        assertTrue(ltrZero.all { it.second == Color.Transparent })

        val ltrFull = karaokeHaloMaskStops(1f, isRtl = false, feather = 0.25f)
        assertTrue(ltrFull.all { it.second == Color.White })

        val ltrMid = karaokeHaloMaskStops(0.5f, isRtl = false, feather = 0.3f)
        ltrMid.assertAscending("halo-ltr-mid")
        assertTrue(ltrMid.first().second.alpha >= ltrMid.last().second.alpha)

        val rtlMid = karaokeHaloMaskStops(0.5f, isRtl = true, feather = 0.3f)
        rtlMid.assertAscending("halo-rtl-mid")
        assertTrue(rtlMid.last().second.alpha >= rtlMid.first().second.alpha)
    }

    @Test
    fun computeKaraokeFeatherClampsToConfiguredBounds() {
        assertEquals(0.15f, computeKaraokeFeather(featherPx = 10f, widthPx = 1000f), 0.001f)
        assertEquals(0.85f, computeKaraokeFeather(featherPx = 500f, widthPx = 20f), 0.001f)
        assertEquals(0.85f, computeKaraokeFeather(featherPx = 20f, widthPx = 0f), 0.001f)
        assertEquals(0.05f, computeKaraokeFeather(featherPx = 10f, widthPx = 1000f, minFeather = 0.05f), 0.001f)
        assertEquals(0.36f, computeKaraokeFeather(featherPx = 36f, widthPx = 100f), 0.001f)
    }

    @Test
    fun apportionReadingSpanSlicesHandlesLtrRtlAndMultiLineWrapping() {
        // Single-line LTR slice
        val singleLtr = apportionReadingSpanSlices(
            pieces = listOf(ReadingSpanPiece(lineIndex = 0, bounds = Rect(0f, 0f, 100f, 20f), rtl = false)),
            fromMs = 1_000L,
            untilMs = 2_000L
        )
        assertEquals(1, singleLtr.size)
        assertEquals(false, singleLtr.single().rtl)
        assertEquals(0f, singleLtr.single().fraction(1_000L), 0.001f)
        assertEquals(0.5f, singleLtr.single().fraction(1_500L), 0.001f)
        assertEquals(1f, singleLtr.single().fraction(2_000L), 0.001f)

        // Single-line RTL slice
        val singleRtl = apportionReadingSpanSlices(
            pieces = listOf(ReadingSpanPiece(lineIndex = 0, bounds = Rect(20f, 0f, 120f, 20f), rtl = true)),
            fromMs = 1_000L,
            untilMs = 2_000L
        )
        assertEquals(1, singleRtl.size)
        assertEquals(true, singleRtl.single().rtl)
        assertEquals(0.5f, singleRtl.single().fraction(1_500L), 0.001f)

        // Multi-line wrapped span with unequal widths (75% on line 0, 25% on line 1)
        val wrapped = apportionReadingSpanSlices(
            pieces = listOf(
                ReadingSpanPiece(lineIndex = 0, bounds = Rect(50f, 0f, 125f, 20f), rtl = false),
                ReadingSpanPiece(lineIndex = 1, bounds = Rect(0f, 20f, 25f, 40f), rtl = false)
            ),
            fromMs = 1_000L,
            untilMs = 5_000L
        )
        assertEquals(2, wrapped.size)
        assertEquals(0, wrapped[0].rowIndex)
        assertEquals(1, wrapped[1].rowIndex)
        assertEquals(1_000.0, wrapped[0].fromMs, 0.1)
        assertEquals(4_000.0, wrapped[0].untilMs, 0.1)
        assertEquals(4_000.0, wrapped[1].fromMs, 0.1)
        assertEquals(5_000.0, wrapped[1].untilMs, 0.1)
        assertEquals(0.5f, wrapped[0].fraction(2_500L), 0.001f)
        assertEquals(0f, wrapped[1].fraction(2_500L), 0.001f)
        assertEquals(1f, wrapped[0].fraction(4_500L), 0.001f)
        assertEquals(0.5f, wrapped[1].fraction(4_500L), 0.001f)

        // Zero-duration span
        val instant = apportionReadingSpanSlices(
            pieces = listOf(ReadingSpanPiece(lineIndex = 0, bounds = Rect(0f, 0f, 40f, 20f), rtl = false)),
            fromMs = 3_000L,
            untilMs = 3_000L
        )
        assertEquals(0f, instant.single().fraction(2_999L), 0.001f)
        assertEquals(1f, instant.single().fraction(3_000L), 0.001f)
    }

    @Test
    fun readingSpansExtractsTimedTokensAndRejectsOutOfOrder() {
        val spans = readingSpans(
            "umaretate no nukumori",
            listOf(
                PreparedPronSegment(0, 9, "umaretate", SegmentTiming.Timed(100L, 300L)),
                PreparedPronSegment(10, 12, "no", SegmentTiming.Static),
                PreparedPronSegment(13, 21, "nukumori", SegmentTiming.Timed(400L, 900L))
            )
        )
        assertEquals(
            listOf(
                ReadingSpan(0, 9, 100L, 300L),
                ReadingSpan(13, 21, 400L, 900L)
            ),
            spans
        )
        assertTrue(
            readingSpans(
                "ab cd",
                listOf(
                    PreparedPronSegment(0, 2, "ab", SegmentTiming.Timed(400L, 500L)),
                    PreparedPronSegment(3, 5, "cd", SegmentTiming.Timed(100L, 200L))
                )
            ).isEmpty()
        )
    }
}
