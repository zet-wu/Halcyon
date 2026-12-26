package com.ella.music.ui.player

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal val LocalLyricTextOutline = compositionLocalOf<Color?> { null }

@Composable
internal fun LyricAuxiliaryText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    softWrap: Boolean = true,
    overflow: TextOverflow = TextOverflow.Clip,
    fillModifier: Modifier = Modifier,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null
) {
    val color = LocalLyricTextOutline.current
    if (color == null) {
        BasicText(
            text = text, style = style, maxLines = maxLines, softWrap = softWrap, overflow = overflow,
            onTextLayout = onTextLayout, modifier = modifier.then(fillModifier)
        )
        return
    }
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    BasicText(
        text = text, style = style, maxLines = maxLines, softWrap = softWrap, overflow = overflow,
        onTextLayout = { layout = it; onTextLayout?.invoke(it) },
        modifier = modifier.drawBehind {
            layout?.let { drawText(it, color = color, drawStyle = Stroke(1.dp.toPx())) }
        }.then(fillModifier)
    )
}

internal data class ReadingSpan(val start: Int, val end: Int, val fromMs: Long, val untilMs: Long)

internal fun readingSpans(
    text: String,
    segments: List<PreparedPronSegment>
): List<ReadingSpan> {
    var cursor = 0
    var previousStart = Long.MIN_VALUE
    val result = mutableListOf<ReadingSpan>()
    for (segment in segments) {
        val token = segment.text.trim()
        while (cursor < text.length && text[cursor].isWhitespace()) cursor++
        if (token.isEmpty()) continue
        val timed = segment.timing as? SegmentTiming.Timed
        if (!text.regionMatches(cursor, token, 0, token.length) ||
            (timed != null && timed.startMs < previousStart)
        ) {
            return emptyList()
        }
        val start = cursor
        cursor += token.length
        if (timed != null) {
            previousStart = timed.startMs
            result += ReadingSpan(start, cursor, timed.startMs, timed.endMs)
        }
    }
    return result
}

internal data class ReadingSpanPiece(
    val lineIndex: Int,
    val bounds: Rect,
    val rtl: Boolean
)

private val readingGraphemeRegex = Regex("\\X")

internal fun computeKaraokeFeather(
    featherPx: Float,
    widthPx: Float,
    minFeather: Float = 0.15f,
    maxFeather: Float = 0.85f
): Float = (featherPx / widthPx.coerceAtLeast(1f)).coerceIn(minFeather, maxFeather)

internal fun apportionReadingSpanSlices(
    pieces: List<ReadingSpanPiece>,
    fromMs: Long,
    untilMs: Long
): List<SweepSegment> {
    if (pieces.isEmpty()) return emptyList()
    val distance = pieces.sumOf { it.bounds.width.coerceAtLeast(0f).toDouble() }.coerceAtLeast(1.0)
    var traversed = 0.0
    val duration = (untilMs - fromMs).coerceAtLeast(0L).toDouble()
    return pieces.map { piece ->
        val begin = fromMs + duration * traversed / distance
        traversed += piece.bounds.width.coerceAtLeast(0f)
        SweepSegment(
            bounds = piece.bounds,
            rtl = piece.rtl,
            fromMs = begin,
            untilMs = fromMs + duration * traversed / distance,
            rowIndex = piece.lineIndex
        )
    }
}

internal fun buildReadingSweepTrack(layout: TextLayoutResult, spans: List<ReadingSpan>): SweepTrack {
    com.ella.music.player.LyricRenderMetrics.trajectoryBuilt()
    if (spans.isEmpty()) return SweepTrack(emptyList(), emptyList())
    val text = layout.layoutInput.text.text
    val ranges = readingGraphemeRegex.findAll(text).map { it.range }.toList()
    val claimed = BooleanArray(text.length)
    val segments = mutableListOf<SweepSegment>()
    for (span in spans) {
        if (span.start < 0 || span.end > text.length || span.end <= span.start) continue
        val pieces = mutableListOf<ReadingSpanPiece>()
        var currentLine = -1
        var currentRtl = false
        var minLeft = Float.POSITIVE_INFINITY
        var minTop = Float.POSITIVE_INFINITY
        var maxRight = Float.NEGATIVE_INFINITY
        var maxBottom = Float.NEGATIVE_INFINITY

        fun flushPiece() {
            if (currentLine >= 0 && minLeft.isFinite()) {
                pieces += ReadingSpanPiece(
                    lineIndex = currentLine,
                    bounds = Rect(minLeft, minTop, maxRight, maxBottom),
                    rtl = currentRtl
                )
            }
            currentLine = -1
            minLeft = Float.POSITIVE_INFINITY
            minTop = Float.POSITIVE_INFINITY
            maxRight = Float.NEGATIVE_INFINITY
            maxBottom = Float.NEGATIVE_INFINITY
        }

        for (range in ranges) {
            if (range.first < span.start || range.last >= span.end) continue
            for (offset in range) claimed[offset] = true
            val lineIdx = layout.getLineForOffset(range.first)
            val rtl = layout.getBidiRunDirection(range.first) == ResolvedTextDirection.Rtl
            if (currentLine >= 0 && (lineIdx != currentLine || rtl != currentRtl)) {
                flushPiece()
            }
            currentLine = lineIdx
            currentRtl = rtl
            for (offset in range) {
                val box = layout.getBoundingBox(offset)
                minLeft = minOf(minLeft, box.left)
                minTop = minOf(minTop, box.top)
                maxRight = maxOf(maxRight, box.right)
                maxBottom = maxOf(maxBottom, box.bottom)
            }
        }
        flushPiece()
        segments += apportionReadingSpanSlices(pieces, span.fromMs, span.untilMs)
    }
    val static = ranges.filter { !claimed[it.first] }.map { range -> layout.getBoundingBox(range.first) }
    return SweepTrack(segments, static)
}

private fun ContentDrawScope.drawHighlightedReadingContent(
    result: TextLayoutResult,
    useRainbow: Boolean,
    rainbowAlpha: Float
) {
    if (useRainbow) {
        drawRainbowTextLayout(result, rainbowAlpha)
    } else {
        drawContent()
    }
}

private fun DrawScope.drawRainbowTextLayout(
    result: TextLayoutResult,
    alpha: Float
) {
    if (result.lineCount <= 0) return
    val resolvedAlpha = alpha.coerceIn(0f, 1f)
    for (lineIdx in 0 until result.lineCount) {
        val lineLeft = result.getLineLeft(lineIdx)
        val lineRight = result.getLineRight(lineIdx)
        val lineTop = result.getLineTop(lineIdx)
        val lineBottom = result.getLineBottom(lineIdx)
        val lineWidth = (lineRight - lineLeft).coerceAtLeast(1f)
        val isLineRtl = result.getParagraphDirection(result.getLineStart(lineIdx)) == ResolvedTextDirection.Rtl
        val brush = karaokeRainbowLineBrush(
            alpha = resolvedAlpha,
            lineWidth = lineWidth,
            lineOffsetX = -lineLeft,
            isRtl = isLineRtl
        )
        if (result.lineCount == 1) {
            drawText(textLayoutResult = result, brush = brush, alpha = 1f)
        } else {
            clipRect(
                left = 0f,
                top = lineTop,
                right = size.width,
                bottom = lineBottom
            ) {
                drawText(textLayoutResult = result, brush = brush, alpha = 1f)
            }
        }
    }
}

/** Preserve the original shaping and wrapping; only the draw mask follows the clock. */
@Composable
internal fun TimedReadingText(
    text: String,
    segments: List<PreparedPronSegment> = emptyList(),
    position: State<Long>,
    active: Boolean,
    style: TextStyle,
    unsungAlpha: Float,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    progressProvider: ((Long) -> Float)? = null,
    rainbowEnabled: Boolean = false
) {
    val spans = remember(text, segments) {
        readingSpans(text, segments)
    }
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    var track by remember(text, spans) { mutableStateOf<SweepTrack?>(null) }
    val clampedUnsung = unsungAlpha.coerceIn(0f, 1f)
    val hasDynamicProgress = spans.isNotEmpty() || progressProvider != null
    val useRainbow = (LocalKaraokeRainbowOverride.current ?: rainbowEnabled) && active
    // When timed reading spans exist and the row is inactive, keep the dimmed color instead of
    // dropping the sweep mask and flashing full-bright style.color during exit transitions.
    val effectiveStyle = if (!active && hasDynamicProgress) {
        style.copy(color = style.color.copy(alpha = style.color.alpha * clampedUnsung))
    } else {
        style
    }
    val rainbowAlpha = if (effectiveStyle.color != Color.Unspecified) effectiveStyle.color.alpha else 1f
    val sweep = if (!active || (!hasDynamicProgress && !useRainbow)) Modifier else Modifier.drawWithCache {
        val path = Path()
        val activePath = Path()
        val layerPaint = Paint()
        val featherPx = 18.dp.toPx()
        val solidBaseColor = effectiveStyle.color.takeIf { it != Color.Unspecified }
        val solidDimColor = solidBaseColor?.copy(alpha = solidBaseColor.alpha * clampedUnsung)

        fun ContentDrawScope.drawFeatheredReveal(
            result: TextLayoutResult,
            clipLeft: Float,
            clipTop: Float,
            clipRight: Float,
            clipBottom: Float,
            maskLeft: Float,
            maskRight: Float,
            progress: Float,
            isRtl: Boolean,
            feather: Float
        ) {
            if (progress <= 0f) {
                clipRect(left = clipLeft, top = clipTop, right = clipRight, bottom = clipBottom) {
                    drawText(result, alpha = clampedUnsung)
                }
                return
            }
            if (progress >= 1f) {
                clipRect(left = clipLeft, top = clipTop, right = clipRight, bottom = clipBottom) {
                    this@drawFeatheredReveal.drawHighlightedReadingContent(result, useRainbow, rainbowAlpha)
                }
                return
            }
            if (clipRight <= clipLeft || clipBottom <= clipTop) return
            val spanEndX = maxOf(maskRight, maskLeft + 1f)
            val stops = karaokeHaloMaskStops(progress, isRtl, feather)
            if (!useRainbow && solidBaseColor != null && solidDimColor != null) {
                val blendStops = Array(stops.size) { idx ->
                    val (pos, maskColor) = stops[idx]
                    val a = solidDimColor.alpha + (solidBaseColor.alpha - solidDimColor.alpha) * maskColor.alpha
                    pos to solidBaseColor.copy(alpha = a.coerceIn(0f, 1f))
                }
                clipRect(left = clipLeft, top = clipTop, right = clipRight, bottom = clipBottom) {
                    drawText(
                        textLayoutResult = result,
                        brush = Brush.horizontalGradient(
                            colorStops = blendStops,
                            startX = maskLeft,
                            endX = spanEndX
                        ),
                        alpha = 1f
                    )
                }
                return
            }
            clipRect(left = clipLeft, top = clipTop, right = clipRight, bottom = clipBottom) {
                drawText(result, alpha = clampedUnsung)
            }
            val canvas = drawContext.canvas
            canvas.saveLayer(Rect(clipLeft, clipTop, clipRight, clipBottom), layerPaint)
            try {
                clipRect(left = clipLeft, top = clipTop, right = clipRight, bottom = clipBottom) {
                    this@drawFeatheredReveal.drawHighlightedReadingContent(result, useRainbow, rainbowAlpha)
                }
                drawRect(
                    brush = Brush.horizontalGradient(
                        colorStops = stops,
                        startX = maskLeft,
                        endX = spanEndX
                    ),
                    topLeft = Offset(clipLeft, clipTop),
                    size = Size(clipRight - clipLeft, clipBottom - clipTop),
                    blendMode = BlendMode.DstIn
                )
            } finally {
                canvas.restore()
            }
        }

        onDrawWithContent {
            val result = layout
            val trajectory = track
            val now = position.value
            if (result == null) {
                drawContent()
                return@onDrawWithContent
            }
            if (!hasDynamicProgress) {
                drawRainbowTextLayout(result, rainbowAlpha)
                return@onDrawWithContent
            }
            if (now == Long.MIN_VALUE) {
                drawText(result, alpha = clampedUnsung)
                return@onDrawWithContent
            }
            if (spans.isNotEmpty() && trajectory != null) {
                if (trajectory.segments.isNotEmpty() && trajectory.segments.all { it.fraction(now) >= 1f }) {
                    drawHighlightedReadingContent(result, useRainbow, rainbowAlpha)
                    return@onDrawWithContent
                }
                path.reset()
                activePath.reset()
                var hasCompletedRects = false
                var hasCoveredRects = false
                trajectory.staticBounds.forEach {
                    path.addRect(it)
                    activePath.addRect(it)
                    hasCompletedRects = true
                    hasCoveredRects = true
                }
                trajectory.segments.forEach { segment ->
                    val fraction = segment.fraction(now)
                    if (fraction >= 1f) {
                        path.addRect(segment.bounds)
                        activePath.addRect(segment.bounds)
                        hasCompletedRects = true
                        hasCoveredRects = true
                    } else if (fraction > 0f) {
                        activePath.addRect(segment.bounds)
                        hasCoveredRects = true
                    }
                }
                if (hasCoveredRects) {
                    clipPath(activePath, androidx.compose.ui.graphics.ClipOp.Difference) {
                        drawText(result, alpha = clampedUnsung)
                    }
                } else {
                    drawText(result, alpha = clampedUnsung)
                }
                if (hasCompletedRects) {
                    clipPath(path) {
                        this@onDrawWithContent.drawHighlightedReadingContent(result, useRainbow, rainbowAlpha)
                    }
                }
                trajectory.segments.forEach { segment ->
                    val fraction = segment.fraction(now)
                    if (fraction > 0f && fraction < 1f) {
                        val b = segment.bounds
                        val feather = computeKaraokeFeather(featherPx = featherPx, widthPx = b.width)
                        drawFeatheredReveal(
                            result = result,
                            clipLeft = b.left,
                            clipTop = b.top,
                            clipRight = b.right,
                            clipBottom = b.bottom,
                            maskLeft = b.left,
                            maskRight = b.right,
                            progress = fraction,
                            isRtl = segment.rtl,
                            feather = feather
                        )
                    }
                }
            } else if (progressProvider != null) {
                val frac = progressProvider(now).coerceIn(0f, 1f)
                if (frac >= 1f) {
                    drawHighlightedReadingContent(result, useRainbow, rainbowAlpha)
                    return@onDrawWithContent
                }
                if (frac <= 0f) {
                    drawText(result, alpha = clampedUnsung)
                    return@onDrawWithContent
                }
                var totalWidth = 0f
                for (lineIdx in 0 until result.lineCount) {
                    totalWidth += (result.getLineRight(lineIdx) - result.getLineLeft(lineIdx)).coerceAtLeast(0f)
                }
                var remaining = totalWidth * frac
                for (lineIdx in 0 until result.lineCount) {
                    val lineLeft = result.getLineLeft(lineIdx)
                    val lineRight = result.getLineRight(lineIdx)
                    val lineTop = result.getLineTop(lineIdx)
                    val lineBottom = result.getLineBottom(lineIdx)
                    val lineW = (lineRight - lineLeft).coerceAtLeast(0f)
                    val clipLeft = lineLeft.coerceAtMost(0f)
                    val clipRight = maxOf(size.width, lineRight)
                    if (remaining <= 0f || lineW <= 0f) {
                        clipRect(left = clipLeft, top = lineTop, right = clipRight, bottom = lineBottom) {
                            drawText(result, alpha = clampedUnsung)
                        }
                        continue
                    }
                    val isLineRtl = result.getParagraphDirection(result.getLineStart(lineIdx)) == ResolvedTextDirection.Rtl
                    if (remaining >= lineW) {
                        clipRect(left = clipLeft, top = lineTop, right = clipRight, bottom = lineBottom) {
                            this@onDrawWithContent.drawHighlightedReadingContent(result, useRainbow, rainbowAlpha)
                        }
                    } else {
                        val lineProgress = (remaining / lineW).coerceIn(0f, 1f)
                        val feather = computeKaraokeFeather(
                            featherPx = featherPx,
                            widthPx = lineW,
                            minFeather = 0.05f
                        )
                        drawFeatheredReveal(
                            result = result,
                            clipLeft = clipLeft,
                            clipTop = lineTop,
                            clipRight = clipRight,
                            clipBottom = lineBottom,
                            maskLeft = lineLeft,
                            maskRight = lineRight,
                            progress = lineProgress,
                            isRtl = isLineRtl,
                            feather = feather
                        )
                    }
                    remaining -= lineW
                }
            } else {
                drawHighlightedReadingContent(result, useRainbow, rainbowAlpha)
            }
        }
    }
    LyricAuxiliaryText(
        text = text,
        style = effectiveStyle,
        maxLines = if (singleLine) 1 else Int.MAX_VALUE,
        softWrap = !singleLine,
        overflow = TextOverflow.Clip,
        onTextLayout = { com.ella.music.player.LyricRenderMetrics.measured(); layout = it; track = buildReadingSweepTrack(it, spans) },
        modifier = modifier,
        fillModifier = sweep
    )
}
