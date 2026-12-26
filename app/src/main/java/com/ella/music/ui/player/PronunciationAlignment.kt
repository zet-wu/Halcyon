package com.ella.music.ui.player

import com.ella.music.data.model.TimedTextPart
import kotlin.math.abs

private fun TimedTextPart.isInstantPunctuation() =
    startMs == endMs && text.trim().all { it.isPrepPunctuation() }

private data class MatchScore(val tier: Int, val overlap: Long, val error: Long)

private val matchOrder = compareBy<MatchScore> { it.tier }
    .thenByDescending { it.overlap }
    .thenBy { it.error }

private fun bestCandidates(
    words: List<SegmentTiming.Timed>,
    start: Long,
    end: Long,
    tolerance: Long
): List<Int> {
    // A point has no overlap to rank. Only containment and reading order can disambiguate it.
    if (start == end) return words.indices.filter { start in words[it].startMs until words[it].endMs }
    val best = mutableListOf<Int>()
    var score: MatchScore? = null
    for ((i, word) in words.withIndex()) {
        val overlap = minOf(word.endMs, end) - maxOf(word.startMs, start)
        if (overlap <= 0) continue
        val limit = if (start >= word.startMs) {
            maxOf(word.endMs, words.getOrNull(i + 1)?.startMs ?: word.endMs)
        } else word.endMs
        val tier = when {
            start == word.startMs && end == word.endMs -> 1
            start >= word.startMs && end <= word.endMs -> 2
            start >= word.startMs && end <= limit -> 3
            start >= word.startMs - tolerance && end <= limit + tolerance -> 4
            else -> continue
        }
        val current = MatchScore(tier, overlap, abs(start - word.startMs) + abs(end - word.endMs))
        val comparison = score?.let { matchOrder.compare(current, it) } ?: -1
        if (comparison < 0) {
            best.clear()
            score = current
        }
        if (comparison <= 0) best += i
    }
    return best
}

// The earliest and latest monotone assignments coincide exactly when there is one solution.
private fun uniqueOrderedOwners(choices: List<List<Int>>): IntArray? {
    val owners = IntArray(choices.size)
    var lower = 0
    for ((i, candidates) in choices.withIndex()) {
        lower = candidates.firstOrNull { it >= lower } ?: return null
        owners[i] = lower
    }
    var upper = Int.MAX_VALUE
    for (i in choices.indices.reversed()) {
        upper = choices[i].lastOrNull { it <= upper } ?: return null
        if (owners[i] != upper) return null
    }
    return owners
}

/**
 * Aligns timed [pronParts] onto timed [segments] using strict timestamp
 * alignment within [toleranceMs], never guessing or splitting body segments.
 *
 * Static body segments are never candidates and remain untouched.
 */
internal fun alignPronunciationToBodySegments(
    segments: List<PreparedBodySegment>,
    pronParts: List<TimedTextPart>,
    toleranceMs: Long = 25L
): Map<Int, List<PreparedAnnotationRun>>? {
    val nonBlankProns = pronParts.filter { it.text.isNotBlank() }
    if (nonBlankProns.isEmpty()) return null
    if (nonBlankProns.any { it.startMs == null || it.endMs == null || it.endMs < it.startMs }) {
        return null
    }
    if (nonBlankProns.none { it.endMs!! > it.startMs!! }) return null

    val candidateIndices = segments.indices.filter { idx ->
        val seg = segments[idx]
        val timed = seg.timing as? SegmentTiming.Timed ?: return@filter false
        timed.endMs > timed.startMs && seg.text.isNotBlank()
    }
    if (candidateIndices.isEmpty()) return null

    val words = candidateIndices.map { segments[it].timing as SegmentTiming.Timed }
    val readings = nonBlankProns.filterNot { it.isInstantPunctuation() }
    val choices = readings.map { part ->
        bestCandidates(words, part.startMs!!, part.endMs!!, toleranceMs)
    }
    val owners = uniqueOrderedOwners(choices) ?: return null
    val grouped = LinkedHashMap<Int, MutableList<PreparedAnnotationRun>>()
    var index = 0
    for (part in nonBlankProns) {
        val owner = if (part.isInstantPunctuation()) {
            val type = Character.getType(part.text.trim().first())
            val opening = type == Character.START_PUNCTUATION.toInt() ||
                type == Character.INITIAL_QUOTE_PUNCTUATION.toInt()
            if (opening || index == 0) owners.getOrNull(index) else owners[index - 1]
        } else {
            owners[index++]
        } ?: return null
        val segment = candidateIndices[owner]
        grouped.getOrPut(segment) { mutableListOf() } += PreparedAnnotationRun(
            text = part.text.trim(),
            timing = SegmentTiming.Timed(part.startMs!!, part.endMs!!)
        )
    }

    for (pos in candidateIndices.indices) {
        val segIdx = candidateIndices[pos]
        val runs = grouped[segIdx] ?: continue
        val group = runs.filter { (it.timing as SegmentTiming.Timed).let { t -> t.endMs > t.startMs } }
        if (group.isEmpty()) continue
        val segTiming = segments[segIdx].timing as SegmentTiming.Timed
        val nextTiming = candidateIndices.getOrNull(pos + 1)
            ?.let { segments[it].timing as SegmentTiming.Timed }
        val firstStart = (group.first().timing as SegmentTiming.Timed).startMs
        if (abs(firstStart - segTiming.startMs) > toleranceMs) return null

        val lastEnd = (group.last().timing as SegmentTiming.Timed).endMs
        val inTrailingPause = lastEnd >= segTiming.endMs &&
            lastEnd <= (nextTiming?.startMs ?: segTiming.endMs) + toleranceMs
        if (abs(lastEnd - segTiming.endMs) > toleranceMs && !inTrailingPause) {
            val bodyText = segments[segIdx].text.trim()
            val stem = bodyText.dropLastWhile { it.isPrepPunctuation() }
            val punctuatedLatinWord = stem.length < bodyText.length &&
                stem.any { it in 'a'..'z' || it in 'A'..'Z' } &&
                stem.all { it.isLetterOrDigit() || it in "'’-" }
            if (!punctuatedLatinWord) return null
        }
    }

    return grouped
}

private fun Char.isPrepPunctuation(): Boolean = when (Character.getType(this)) {
    Character.CONNECTOR_PUNCTUATION.toInt(),
    Character.DASH_PUNCTUATION.toInt(),
    Character.START_PUNCTUATION.toInt(),
    Character.END_PUNCTUATION.toInt(),
    Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
    Character.FINAL_QUOTE_PUNCTUATION.toInt(),
    Character.OTHER_PUNCTUATION.toInt() -> true
    else -> false
}
