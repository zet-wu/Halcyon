package com.ella.music.ui.poster

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ella.music.data.SettingsManager
import com.ella.music.data.model.LyricLine
import com.ella.music.data.model.SelectedCompanionTrack
import com.ella.music.data.model.TimedTextPart
import com.ella.music.data.model.VocalRole
import com.ella.music.ui.player.duetTextAlign
import com.ella.music.ui.player.lyricScalePivotFractionX
import com.ella.music.ui.player.resolveParagraphIsRtl
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.text.style.TextAlign
import com.ella.music.ui.poster.lyric.core.PosterLyricConfig
import com.ella.music.ui.poster.lyric.core.buildLineReadingTimeline
import com.ella.music.ui.poster.lyric.core.rememberPosterLyricState
import com.ella.music.ui.poster.lyric.scenes.FlowLyricScene
import com.ella.music.ui.poster.lyric.scenes.computePosterFlowRowTops
import com.ella.music.ui.poster.lyric.scenes.computePosterFlowScrollBounds
import com.ella.music.ui.poster.lyric.scenes.resolvePosterFlowTextSizes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w840dp-h480dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PosterFlowLyricsTest {

    @get:Rule
    val compose = createComposeRule()

    private fun assertStrictlySeparated(
        rowTops: Map<Int, Float>,
        heights: Map<Int, Int>,
        indices: List<Int>,
        scrollY: Float,
        minGapPx: Float,
        context: String
    ) {
        assertTrue("Expected at least 2 rows for $context", indices.size >= 2)
        for (i in 0 until indices.lastIndex) {
            val upperIdx = indices[i]
            val lowerIdx = indices[i + 1]
            val upperBottom = rowTops.getValue(upperIdx) - scrollY + heights.getValue(upperIdx)
            val lowerTop = rowTops.getValue(lowerIdx) - scrollY
            assertTrue(
                "$context: row $upperIdx bottom ($upperBottom) must be < row $lowerIdx top ($lowerTop)",
                upperBottom < lowerTop
            )
            val actualGap = lowerTop - upperBottom
            assertTrue(
                "$context: gap between row $upperIdx and $lowerIdx ($actualGap) must be >= $minGapPx",
                actualGap >= minGapPx - 0.01f
            )
        }
    }

    @Test
    fun longBeforeShortAndShortBeforeLongNeverOverlapAndPreserveGap() {
        val gapPx = 90f
        val estimatedPx = 174f
        val indices = (0..5).toList()
        val heights = mapOf(
            0 to 540,
            1 to 96,
            2 to 96,
            3 to 620,
            4 to 110,
            5 to 480
        )
        val rowTops = computePosterFlowRowTops(
            heights = heights,
            indices = indices,
            gapPx = gapPx,
            estimatedPx = estimatedPx
        )

        for (viewportHeightPx in listOf(2400f, 1080f)) {
            for (focusIndex in indices) {
                val focusTop = rowTops.getValue(focusIndex)
                val focusHeight = heights.getValue(focusIndex).toFloat()
                val scrollY = computePosterFlowScrollBounds(
                    focusTop = focusTop,
                    focusHeight = focusHeight,
                    viewportHeightPx = viewportHeightPx
                ).targetAt(0.25f)
                assertStrictlySeparated(
                    rowTops = rowTops,
                    heights = heights,
                    indices = indices,
                    scrollY = scrollY,
                    minGapPx = gapPx,
                    context = "vh=$viewportHeightPx focus=$focusIndex"
                )
            }
        }
    }

    @Test
    fun dualOverlappingPrimariesStaySeparatedAcrossPortraitLandscapeAndFontScales() {
        val viewports = listOf(
            Triple("portrait", 1080f, 2400f),
            Triple("landscape", 2400f, 1080f)
        )
        val fontScales = listOf(0.8f, 1.0f, 1.5f)
        val density = 3f
        val gapPx = 30f * density
        val estimatedPx = 58f * density

        for ((label, widthPx, heightPx) in viewports) {
            val widthDp = widthPx / density
            val heightDp = heightPx / density
            for (fontScale in fontScales) {
                val sizes = resolvePosterFlowTextSizes(
                    viewportHeightDp = heightDp,
                    fontScale = fontScale,
                    viewportWidthDp = widthDp
                )
                assertTrue(sizes.baseNeighbourSp <= sizes.basePrimarySp * 0.50f + 0.001f)
                assertEquals(sizes.baseNeighbourSp * fontScale, sizes.backgroundTextSizeSp, 0.001f)

                val indices = listOf(0, 1, 2, 3, 4)
                val heights = mapOf(
                    0 to (140 * fontScale).toInt(),
                    1 to (420 * fontScale).toInt(),
                    2 to (260 * fontScale).toInt(),
                    3 to (120 * fontScale).toInt(),
                    4 to (340 * fontScale).toInt()
                )
                val rowTops = computePosterFlowRowTops(heights, indices, gapPx, estimatedPx)

                for (focusIndex in listOf(1, 2)) {
                    val scrollY = computePosterFlowScrollBounds(
                        focusTop = rowTops.getValue(focusIndex),
                        focusHeight = heights.getValue(focusIndex).toFloat(),
                        viewportHeightPx = heightPx
                    ).targetAt(0.5f)
                    assertStrictlySeparated(
                        rowTops = rowTops,
                        heights = heights,
                        indices = indices,
                        scrollY = scrollY,
                        minGapPx = gapPx,
                        context = "$label fontScale=$fontScale focus=$focusIndex"
                    )
                }
            }
        }
    }

    @Test
    fun tallSingleLineStartsNearUpperMarginAndScrollsBottomIntoView() {
        for (viewportHeightPx in listOf(1080f, 2400f)) {
            val focusTop = 320f
            val focusHeight = viewportHeightPx * 1.45f
            val bounds = computePosterFlowScrollBounds(
                focusTop = focusTop,
                focusHeight = focusHeight,
                viewportHeightPx = viewportHeightPx
            )
            assertTrue("Line taller than viewport must enable tall-line scroll bounds", bounds.isTallLine)

            val startScrollY = bounds.targetAt(0f)
            val startScreenTop = focusTop - startScrollY
            assertTrue(
                "Tall line at progress=0 must start near upper margin ($startScreenTop)",
                startScreenTop in (viewportHeightPx * 0.10f)..(viewportHeightPx * 0.20f)
            )

            val midScrollY = bounds.targetAt(0.5f)
            assertTrue("Tall line scroll must increase monotonically with progress", midScrollY > startScrollY)

            val endScrollY = bounds.targetAt(1f)
            assertTrue("Tall line scroll at progress=1 must exceed progress=0.5", endScrollY > midScrollY)
            val endScreenBottom = (focusTop + focusHeight) - endScrollY
            assertTrue(
                "Tall line bottom at progress=1 must be cleanly visible inside viewport ($endScreenBottom)",
                endScreenBottom in (viewportHeightPx * 0.75f)..(viewportHeightPx * 0.85f)
            )
        }
    }

    @Test
    fun lineProgressFollowsWordTimingWithStaticGapsAndLineFallback() {
        val wordTimed = LyricLine(
            timeMs = 1000L,
            text = "甲中乙",
            endMs = 9000L,
            parts = listOf(
                TimedTextPart(0, 1, "甲", startMs = 1000L, endMs = 4000L),
                TimedTextPart(1, 2, "中", startMs = null, endMs = null),
                TimedTextPart(2, 3, "乙", startMs = 5000L, endMs = 9000L)
            )
        )
        val wordTimeline = buildLineReadingTimeline(wordTimed, nextLine = null)
        assertEquals(0f, wordTimeline.readingFractionAt(900L), 0.001f)
        assertEquals(1f / 6f, wordTimeline.readingFractionAt(2500L), 0.001f)
        assertEquals(0.5f, wordTimeline.readingFractionAt(4500L), 0.001f)
        assertEquals(5f / 6f, wordTimeline.readingFractionAt(7000L), 0.001f)
        assertEquals(1f, wordTimeline.readingFractionAt(9000L), 0.001f)

        val lineTimed = LyricLine(timeMs = 2000L, text = "Plain timed", endMs = 6000L)
        val lineTimeline = buildLineReadingTimeline(lineTimed, nextLine = null)
        assertEquals(0f, lineTimeline.readingFractionAt(1900L), 0.001f)
        assertEquals(0.5f, lineTimeline.readingFractionAt(4000L), 0.001f)
        assertEquals(1f, lineTimeline.readingFractionAt(6500L), 0.001f)
    }

    private fun rowScreenSpanPx(tag: String): Pair<Float, Float> {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        val top = node.positionInRoot.y
        val bottom = top + node.size.height.toFloat()
        return top to bottom
    }

    @Test
    fun dualOverlappingPrimariesRenderWithoutOverlappingBoundsAndWindowSlidePreservesKeys() {
        val lines = listOf(
            LyricLine(
                timeMs = 500L,
                text = "Opening context line before duet",
                endMs = 2500L,
                id = "p0",
                groupId = "g0",
                role = VocalRole.PRIMARY
            ),
            LyricLine(
                timeMs = 3000L,
                text = "Primary one with a much longer lyric phrase that wraps across several visual lines in portrait and landscape",
                endMs = 8000L,
                id = "p1",
                groupId = "g1",
                role = VocalRole.PRIMARY,
                translationTrack = SelectedCompanionTrack(text = "First overlapping translation with extra detail")
            ),
            LyricLine(
                timeMs = 3400L,
                text = "Primary two overlapping",
                endMs = 7500L,
                id = "p2",
                groupId = "g2",
                role = VocalRole.PRIMARY,
                translationTrack = SelectedCompanionTrack(text = "Second overlapping translation")
            ),
            LyricLine(
                timeMs = 8500L,
                text = "Short line after dual primaries",
                endMs = 11000L,
                id = "p3",
                groupId = "g3",
                role = VocalRole.PRIMARY
            )
        ) + (4..15).map { idx ->
            LyricLine(
                timeMs = 12000L + (idx - 4) * 2000L,
                text = "Sliding window line number $idx",
                endMs = 13800L + (idx - 4) * 2000L,
                id = "p$idx",
                groupId = "g$idx",
                role = VocalRole.PRIMARY
            )
        }

        val pos = mutableLongStateOf(4500L)
        val time = mutableStateOf(4.5f)
        val widthDp = mutableStateOf(360.dp)
        val heightDp = mutableStateOf(800.dp)

        compose.setContent {
            val state = rememberPosterLyricState(
                lyrics = lines,
                fallbackIndex = 1,
                position = pos,
                ambientSeconds = time,
                lineEndHoldMs = 0
            )
            val config = PosterLyricConfig(
                showTranslation = true,
                showPronunciation = true,
                fontFamily = null,
                translationFontFamily = null,
                fontWeight = FontWeight.Bold,
                fontScale = 1.2f,
                wordLiftEnabled = true,
                lineEndHoldMs = 0
            )
            Box(Modifier.size(widthDp.value, heightDp.value)) {
                FlowLyricScene(
                    state = state,
                    config = config,
                    fallbackTitle = "Test"
                )
            }
        }

        for ((vpWidth, vpHeight) in listOf(360.dp to 800.dp, 800.dp to 360.dp)) {
            widthDp.value = vpWidth
            heightDp.value = vpHeight
            pos.longValue = 4500L
            compose.waitForIdle()

            val (top0, bottom0) = rowScreenSpanPx("poster-flow-row-0")
            val (top1, bottom1) = rowScreenSpanPx("poster-flow-row-1")
            val (top2, bottom2) = rowScreenSpanPx("poster-flow-row-2")
            val (top3, _) = rowScreenSpanPx("poster-flow-row-3")

            assertTrue("${vpWidth}x${vpHeight}: row 0 bottom ($bottom0) < row 1 top ($top1)", bottom0 < top1)
            assertTrue("${vpWidth}x${vpHeight}: row 1 bottom ($bottom1) < row 2 top ($top2)", bottom1 < top2)
            assertTrue("${vpWidth}x${vpHeight}: row 2 bottom ($bottom2) < row 3 top ($top3)", bottom2 < top3)

            // Also verify clipped Compose semantics bounds for the two simultaneously illuminated primaries.
            val b1 = compose.onNodeWithTag("poster-flow-row-1").getBoundsInRoot()
            val b2 = compose.onNodeWithTag("poster-flow-row-2").getBoundsInRoot()
            assertTrue("${vpWidth}x${vpHeight}: semantics bounds row 1 bottom (${b1.bottom}) < row 2 top (${b2.top})", b1.bottom < b2.top)
        }

        // Slide the visible window forward past line 12 and back to verify key(index) stability.
        for (targetPos in listOf(13000L, 21000L, 33000L, 4500L)) {
            pos.longValue = targetPos
            time.value = targetPos / 1000f
            compose.waitForIdle()
        }
        val (_, bottom1After) = rowScreenSpanPx("poster-flow-row-1")
        val (top2After, _) = rowScreenSpanPx("poster-flow-row-2")
        assertTrue("After window slide back, row 1 bottom ($bottom1After) < row 2 top ($top2After)", bottom1After < top2After)
    }

    @Test
    fun tallSingleLineInComposeMeasuresUnboundedHeightAndScrollsBottomIntoView() {
        val longText = List(18) { "Wrapped tall lyric segment $it" }.joinToString(" ")
        val longTranslation = List(12) { "Long accompanying translation sentence $it" }.joinToString(" ")
        val lines = listOf(
            LyricLine(
                timeMs = 1000L,
                text = longText,
                endMs = 11000L,
                id = "tall",
                groupId = "g0",
                role = VocalRole.PRIMARY,
                translationTrack = SelectedCompanionTrack(text = longTranslation),
                pronunciationTrack = SelectedCompanionTrack(text = longText)
            ),
            LyricLine(
                timeMs = 12000L,
                text = "Next short line",
                endMs = 15000L,
                id = "next",
                groupId = "g1",
                role = VocalRole.PRIMARY
            )
        )

        val viewportHeight = 280.dp
        val pos = mutableLongStateOf(1000L)
        val time = mutableStateOf(1.0f)

        compose.setContent {
            val state = rememberPosterLyricState(
                lyrics = lines,
                fallbackIndex = 0,
                position = pos,
                ambientSeconds = time,
                lineEndHoldMs = SettingsManager.DEFAULT_LYRIC_LINE_END_HOLD_MS
            )
            val config = PosterLyricConfig(
                showTranslation = true,
                showPronunciation = true,
                fontFamily = null,
                translationFontFamily = null,
                fontWeight = FontWeight.Bold,
                fontScale = 1.3f,
                wordLiftEnabled = false
            )
            Box(Modifier.size(320.dp, viewportHeight)) {
                FlowLyricScene(
                    state = state,
                    config = config,
                    fallbackTitle = "Tall"
                )
            }
        }

        compose.waitForIdle()
        val viewportHeightPx = with(compose.density) { viewportHeight.toPx() }
        val (startTopPx, startBottomPx) = rowScreenSpanPx("poster-flow-row-0")
        val measuredHeightPx = startBottomPx - startTopPx
        assertTrue(
            "Tall row height (${measuredHeightPx}px) must exceed viewport height (${viewportHeightPx}px) without clipping",
            measuredHeightPx > viewportHeightPx
        )
        assertTrue(
            "At start (progress=0), tall row top (${startTopPx}px) should be near topMargin (<= ${viewportHeightPx * 0.25f}px, >= 0)",
            startTopPx >= 0f && startTopPx <= viewportHeightPx * 0.25f
        )

        pos.longValue = 11000L
        time.value = 11.0f
        compose.waitForIdle()
        val (_, endBottomPx) = rowScreenSpanPx("poster-flow-row-0")
        val (nextTopPx, _) = rowScreenSpanPx("poster-flow-row-1")
        assertTrue(
            "At end (progress=1), tall row bottom (${endBottomPx}px) must scroll into view (<= ${viewportHeightPx * 0.90f}px)",
            endBottomPx <= viewportHeightPx * 0.90f
        )
        assertTrue(
            "Tall row bottom (${endBottomPx}px) must never overlap next row top (${nextTopPx}px)",
            endBottomPx < nextTopPx
        )
    }

    @Test
    fun flowTextSizesScaleLinearlyWithoutFontScaleSquaredAndCapPortraitWidth() {
        val land1 = resolvePosterFlowTextSizes(viewportHeightDp = 400f, fontScale = 1.0f, viewportWidthDp = 880f)
        val land15 = resolvePosterFlowTextSizes(viewportHeightDp = 400f, fontScale = 1.5f, viewportWidthDp = 880f)
        val land2 = resolvePosterFlowTextSizes(viewportHeightDp = 400f, fontScale = 2.0f, viewportWidthDp = 880f)

        // Base sizes do not pre-multiply fontScale because AppleMusicLyricLine applies fontScale once.
        assertEquals(land1.basePrimarySp, land15.basePrimarySp, 0.001f)
        assertEquals(land1.basePrimarySp, land2.basePrimarySp, 0.001f)
        assertEquals(land1.baseNeighbourSp, land2.baseNeighbourSp, 0.001f)
        assertEquals(land1.baseSecondarySp, land2.baseSecondarySp, 0.001f)

        // backgroundTextSizeSp is passed directly as a resolved size, so it scales linearly with fontScale.
        assertEquals(land1.backgroundTextSizeSp * 1.5f, land15.backgroundTextSizeSp, 0.01f)
        assertEquals(land1.backgroundTextSizeSp * 2.0f, land2.backgroundTextSizeSp, 0.01f)
        assertTrue(land1.basePrimarySp > land1.baseNeighbourSp)
        assertTrue(land1.baseNeighbourSp >= land1.baseSecondarySp)

        // Portrait narrow viewport caps primary size by width and keeps neighbour/background proportional.
        val wideHeightOnly = resolvePosterFlowTextSizes(viewportHeightDp = 880f, fontScale = 1.0f, viewportWidthDp = 1200f)
        val port1 = resolvePosterFlowTextSizes(viewportHeightDp = 880f, fontScale = 1.0f, viewportWidthDp = 412f)
        val port15 = resolvePosterFlowTextSizes(viewportHeightDp = 880f, fontScale = 1.5f, viewportWidthDp = 412f)
        assertTrue(port1.basePrimarySp < wideHeightOnly.basePrimarySp)
        assertTrue(port1.baseNeighbourSp <= port1.basePrimarySp * 0.5f + 0.01f)
        assertEquals(port1.basePrimarySp, port15.basePrimarySp, 0.001f)
        assertEquals(port1.backgroundTextSizeSp * 1.5f, port15.backgroundTextSizeSp, 0.01f)
    }

    @Test
    fun duetAlignmentAndScalePivotFollowSingerAndParagraphDirection() {
        val v1Ltr = LyricLine(timeMs = 0L, text = "Hello", agent = "v1")
        val v2Ltr = LyricLine(timeMs = 0L, text = "World", agent = "v2")
        val plainLtr = LyricLine(timeMs = 0L, text = "Plain", agent = null)
        val chorusLtr = LyricLine(timeMs = 0L, text = "Chorus", agent = "v1000")
        val v2Rtl = LyricLine(timeMs = 0L, text = "مرحبا بالعالم", agent = "v2")
        val v1Rtl = LyricLine(timeMs = 0L, text = "مرحبا بالعالم", agent = "v1")

        assertEquals(TextAlign.Start, v1Ltr.duetTextAlign(TextAlign.Start))
        assertEquals(TextAlign.End, v2Ltr.duetTextAlign(TextAlign.Start))
        assertEquals(TextAlign.Start, plainLtr.duetTextAlign(TextAlign.Start))
        assertEquals(TextAlign.Start, chorusLtr.duetTextAlign(TextAlign.Start))

        assertEquals(0f, lyricScalePivotFractionX(v1Ltr.duetTextAlign(TextAlign.Start), resolveParagraphIsRtl(v1Ltr.text)), 0.001f)
        assertEquals(1f, lyricScalePivotFractionX(v2Ltr.duetTextAlign(TextAlign.Start), resolveParagraphIsRtl(v2Ltr.text)), 0.001f)
        assertEquals(0f, lyricScalePivotFractionX(plainLtr.duetTextAlign(TextAlign.Start), resolveParagraphIsRtl(plainLtr.text)), 0.001f)
        assertEquals(0f, lyricScalePivotFractionX(chorusLtr.duetTextAlign(TextAlign.Start), resolveParagraphIsRtl(chorusLtr.text)), 0.001f)
        assertEquals(0.5f, lyricScalePivotFractionX(TextAlign.Center, isRtl = false), 0.001f)
        assertEquals(0.5f, lyricScalePivotFractionX(TextAlign.Center, isRtl = true), 0.001f)

        assertTrue(resolveParagraphIsRtl(v2Rtl.text))
        assertEquals(0f, lyricScalePivotFractionX(v2Rtl.duetTextAlign(TextAlign.Start), resolveParagraphIsRtl(v2Rtl.text)), 0.001f)
        assertEquals(1f, lyricScalePivotFractionX(v1Rtl.duetTextAlign(TextAlign.Start), resolveParagraphIsRtl(v1Rtl.text)), 0.001f)
    }

    @Test
    fun flowV2LineStaysRightAlignedAcrossUpcomingActiveAndPassedStates() {
        val lines = listOf(
            LyricLine(timeMs = 1000L, text = "Left", endMs = 3000L, agent = "v1"),
            LyricLine(timeMs = 3500L, text = "Right", endMs = 5500L, agent = "v2"),
            LyricLine(timeMs = 6000L, text = "LeftAgain", endMs = 8000L, agent = "v1")
        )
        val pos = mutableLongStateOf(1500L)
        val time = mutableStateOf(1.5f)

        compose.setContent {
            val state = rememberPosterLyricState(
                lyrics = lines,
                fallbackIndex = 0,
                position = pos,
                ambientSeconds = time,
                lineEndHoldMs = SettingsManager.DEFAULT_LYRIC_LINE_END_HOLD_MS
            )
            val config = PosterLyricConfig(
                showTranslation = false,
                showPronunciation = false,
                fontFamily = null,
                translationFontFamily = null,
                fontWeight = FontWeight.Bold,
                fontScale = 1.0f,
                wordLiftEnabled = false
            )
            Box(Modifier.size(640.dp, 360.dp)) {
                FlowLyricScene(state = state, config = config, fallbackTitle = "Duet")
            }
        }

        fun brightCenterXRatio(tag: String): Float {
            val bmp = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
            var weightedX = 0.0
            var totalWeight = 0.0
            for (y in 0 until bmp.height) {
                for (x in 0 until bmp.width) {
                    val p = bmp.getPixel(x, y)
                    val luma = android.graphics.Color.red(p) + android.graphics.Color.green(p) + android.graphics.Color.blue(p)
                    if (luma > 90) {
                        weightedX += x.toDouble() * luma
                        totalWeight += luma
                    }
                }
            }
            assertTrue("Expected visible glyph pixels for $tag", totalWeight > 0.0)
            return (weightedX / totalWeight / bmp.width.toDouble()).toFloat()
        }

        // Upcoming: row 0 (v1) active on left, row 1 (v2) neighbour on right.
        compose.waitForIdle()
        val v1ActiveCenter = brightCenterXRatio("poster-flow-row-0")
        val v2UpcomingCenter = brightCenterXRatio("poster-flow-row-1")
        assertTrue("v1 active row should sit on the left half ($v1ActiveCenter)", v1ActiveCenter < 0.45f)
        assertTrue("v2 upcoming neighbour row must stay on the right half ($v2UpcomingCenter)", v2UpcomingCenter > 0.55f)

        // Active: row 1 (v2) active on right, row 0 (v1) passed neighbour on left.
        pos.longValue = 4500L
        time.value = 4.5f
        compose.waitForIdle()
        val v1PassedCenter = brightCenterXRatio("poster-flow-row-0")
        val v2ActiveCenter = brightCenterXRatio("poster-flow-row-1")
        assertTrue("v1 passed neighbour row should stay on the left half ($v1PassedCenter)", v1PassedCenter < 0.45f)
        assertTrue("v2 active row must stay on the right half ($v2ActiveCenter)", v2ActiveCenter > 0.55f)

        // Passed: row 2 (v1) active on left, row 1 (v2) passed neighbour on right.
        pos.longValue = 7000L
        time.value = 7.0f
        compose.waitForIdle()
        val v2PassedCenter = brightCenterXRatio("poster-flow-row-1")
        assertTrue("v2 passed neighbour row must stay on the right half ($v2PassedCenter)", v2PassedCenter > 0.55f)
    }
}
