package com.ella.music.viewmodel

import com.ella.music.data.lyrics.timeline.DEFAULT_LINE_END_HOLD_MS
import com.ella.music.data.lyrics.display.toExternalVocalTrack
import com.ella.music.data.model.LyricLine

internal fun List<LyricLine>.bluetoothPayloadAt(
    index: Int,
    includeTranslation: Boolean,
    includePronunciation: Boolean,
    vocalRole: CompactVocalRole = CompactVocalRole.PRIMARY
): Pair<String, String?>? {
    return lyricPayloadAt(
        index = index,
        includeTranslation = includeTranslation,
        includePronunciation = includePronunciation,
        vocalRole = vocalRole
    )
}

internal fun List<LyricLine>.lyricPayloadAt(
    index: Int,
    includeTranslation: Boolean,
    includePronunciation: Boolean = false,
    vocalRole: CompactVocalRole = CompactVocalRole.PRIMARY
): Pair<String, String?>? {
    val line = getOrNull(index) ?: return null
    val track = line.toExternalVocalTrack() ?: return null
    val text = track.text.cleanBluetoothLyricText() ?: return null
    val secondary = when {
        includePronunciation -> track.pronunciation?.cleanBluetoothLyricText()
        includeTranslation -> track.translation?.cleanBluetoothLyricText()
        else -> null
    }

    return text to secondary
}

/**
 * Resolves the single-vocal [LyricLine] for compact outputs (including OriginOS Media Island)
 * at [positionMs], sharing [compactLyricIndexAt] across normal playback ticks and manual seeks.
 */
internal fun compactLyricLineAt(
    positionMs: Long,
    lyrics: List<LyricLine>,
    suppressLeadingZero: Boolean = false,
    lineEndHoldMs: Int = DEFAULT_LINE_END_HOLD_MS
): LyricLine? {
    val target = compactLyricIndexAt(
        positionMs = positionMs,
        lyrics = lyrics,
        suppressLeadingZero = suppressLeadingZero,
        lineEndHoldMs = lineEndHoldMs
    )
    return lyrics.getOrNull(target.index)
}

private fun String.cleanBluetoothLyricText(): String? =
    trim().takeIf { it.isNotBlank() && !it.isMusicSymbolOnly() }

private fun String.isMusicSymbolOnly(): Boolean {
    val content = trim()
    if (content.isBlank()) return true
    return content.all { char ->
        char.isWhitespace() ||
            char in setOf('♪', '♫', '♬', '♩', '♭', '♯', '♮') ||
            Character.UnicodeBlock.of(char) == Character.UnicodeBlock.MUSICAL_SYMBOLS
    }
}
