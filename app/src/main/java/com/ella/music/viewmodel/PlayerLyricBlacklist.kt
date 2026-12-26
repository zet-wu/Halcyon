package com.ella.music.viewmodel

import com.ella.music.data.model.LyricLine
import com.ella.music.data.parser.LyricTextFilters

internal class LyricBlacklistRule(rawRule: String) {
    private val raw = rawRule.trim()
    private val regex = runCatching { Regex(raw, RegexOption.IGNORE_CASE) }.getOrNull()

    fun matches(text: String?): Boolean {
        if (raw.isEmpty() || text.isNullOrBlank()) return false
        return regex?.containsMatchIn(text) ?: text.contains(raw, ignoreCase = true)
    }
}

internal fun List<LyricLine>.filterBlacklistedLyricLines(
    rules: List<LyricBlacklistRule>,
    hideExtraInfo: Boolean = true
): List<LyricLine> {
    if (isEmpty()) return this
    return mapNotNull { line -> line.withoutBlacklistedParts(rules, hideExtraInfo) }
}

internal fun LyricLine.withoutBlacklistedParts(
    rules: List<LyricBlacklistRule>,
    hideExtraInfo: Boolean = true
): LyricLine? {
    if (hideExtraInfo && LyricTextFilters.isLyricExtraInfoLine(text)) return null
    fun blocked(value: String?): Boolean =
        value?.let {
            LyricTextFilters.isIgnorableRawLyricLine(it) || LyricTextFilters.isPlaceholderOnlyLine(it)
        } == true ||
            (hideExtraInfo && value?.let(LyricTextFilters::isLyricExtraInfoLine) == true) ||
            rules.any { it.matches(value) }

    val textBlocked = blocked(text)
    val translationBlocked = blocked(translation)
    val pronunciationBlocked = blocked(pronunciation)

    val remainingText = text.takeUnless { textBlocked }.orEmpty()
    val remainingTranslation = translationTrack.takeUnless { translationBlocked }
    val remainingPronunciation = pronunciationTrack.takeUnless { pronunciationBlocked }

    val promotedText = remainingText.ifBlank {
        remainingTranslation?.text?.takeIf { it.isNotBlank() }
            ?: remainingPronunciation?.text?.takeIf { it.isNotBlank() }
            ?: ""
    }
    val promotedFromTranslation = remainingText.isBlank() && promotedText.isNotBlank() && promotedText == remainingTranslation?.text
    val promotedFromPronunciation = remainingText.isBlank() && promotedText.isNotBlank() && promotedText == remainingPronunciation?.text

    val textMutated = textBlocked || promotedText != text
    val filtered = copy(
        text = promotedText,
        parts = if (textMutated) emptyList() else parts,
        translationTrack = remainingTranslation.takeUnless { promotedFromTranslation },
        pronunciationTrack = remainingPronunciation.takeUnless { promotedFromPronunciation }
    )
    return filtered.takeIf {
        it.text.isNotBlank() ||
            !it.translation.isNullOrBlank() ||
            !it.pronunciation.isNullOrBlank()
    }
}
