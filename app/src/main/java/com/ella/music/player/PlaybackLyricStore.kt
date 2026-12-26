package com.ella.music.player

import com.ella.music.data.lyrics.display.PreparedPlaybackLyrics
import com.ella.music.data.lyrics.document.LoadedLyrics
import com.ella.music.data.model.GroupBackgroundMode
import com.ella.music.data.model.LyricLine
import com.ella.music.data.model.Song
import com.ella.music.data.repository.MusicRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class LyricLoadOutcome {
    Idle,
    Loading,
    Loaded,
    Empty,
    AwaitingMetadata,
    Failed
}

internal data class LyricSourceRevision(
    val dateModified: Long = 0L,
    val fileSize: Long = 0L,
    val onlineLyrics: String = "",
    val onlineLyricTranslation: String = "",
    val onlineLyricPronunciation: String = ""
)

internal fun Song.lyricSourceRevision(): LyricSourceRevision = LyricSourceRevision(
    dateModified = dateModified,
    fileSize = fileSize,
    onlineLyrics = onlineLyrics,
    onlineLyricTranslation = onlineLyricTranslation,
    onlineLyricPronunciation = onlineLyricPronunciation
)

internal data class FormatProbeKey(
    val songKey: String,
    val revision: LyricSourceRevision,
    val ignoreHeaderTags: Boolean
)

internal data class LyricSelectionState(
    val formatOverrides: Map<String, Boolean> = emptyMap(),
    val pendingSourceMode: Int? = null
)

internal sealed interface LyricPreparationIntent {
    data class SelectFormatOverride(val songKey: String, val preferTtml: Boolean?) : LyricPreparationIntent
    data class ApplySourceMode(val mode: Int, val clearOverrideSongKey: String?) : LyricPreparationIntent
    data class ForceReload(val sourceIdentity: String) : LyricPreparationIntent
    data class ProbeFormats(val songKey: String) : LyricPreparationIntent
}

internal data class PublishedPlaybackLyrics(
    val instance: Long = 0L,
    val version: Long = 0L,
    val songKey: String? = null,
    val sourceRevision: LyricSourceRevision? = null,
    val offsetKey: String? = null,
    val loaded: LoadedLyrics? = null,
    val prepared: PreparedPlaybackLyrics = PreparedPlaybackLyrics.EMPTY,
    val sourceVersion: Long = 0L,
    val loading: Boolean = false,
    val outcome: LyricLoadOutcome = if (loading) LyricLoadOutcome.Loading else LyricLoadOutcome.Idle
) {
    val timeline = prepared.timeline

    fun desktopPair(
        index: Int,
        showTranslation: Boolean,
        showPronunciation: Boolean
    ): Pair<LyricLine, LyricLine?>? {
        val line = prepared.lines.getOrNull(index) ?: return null
        val filteredLine = line.copy(
            translationTrack = line.translationTrack.takeIf { showTranslation },
            pronunciationTrack = line.pronunciationTrack.takeIf { showPronunciation }
        )
        val companion = if (!line.isBackground) {
            val group = prepared.groups.firstOrNull {
                it.primaryIndex == index && it.backgroundMode == GroupBackgroundMode.EXPANDABLE_SINGLE
            }
            group?.backgroundIndices?.singleOrNull()?.let { bgIndex ->
                prepared.lines.getOrNull(bgIndex)?.let { bg ->
                    bg.copy(
                        translationTrack = bg.translationTrack.takeIf { showTranslation },
                        pronunciationTrack = bg.pronunciationTrack.takeIf { showPronunciation }
                    )
                }
            }
        } else {
            null
        }
        return filteredLine to companion
    }
}

internal data class LyricFormatState(
    val songKey: String? = null,
    val sourceVersion: Long = 0L,
    val availability: MusicRepository.LyricFormatAvailability = MusicRepository.LyricFormatAvailability(),
    val preferTtml: Boolean? = null,
    val probed: Boolean = false,
    val probeKey: FormatProbeKey? = null
)

/** Format discovery never republishes lyrics to playback surfaces or external bridges. */
internal object PlaybackLyricStore {
    private val mutableFormat = MutableStateFlow(LyricFormatState())
    val formatState = mutableFormat.asStateFlow()
    private val mutable = MutableStateFlow(PublishedPlaybackLyrics())
    private val mutableSelection = MutableStateFlow(LyricSelectionState())
    val requests = PlaybackLyricRequests()
    val formatProbeRequests = PlaybackLyricRequests()

    val state: StateFlow<PublishedPlaybackLyrics> = mutable.asStateFlow()
    val selection: StateFlow<LyricSelectionState> = mutableSelection.asStateFlow()

    private inline fun updateSelection(transform: (LyricSelectionState) -> LyricSelectionState) {
        synchronized(this) {
            mutableSelection.value = transform(mutableSelection.value)
        }
    }

    fun submit(intent: LyricPreparationIntent) {
        when (intent) {
            is LyricPreparationIntent.SelectFormatOverride -> {
                updateSelection { current ->
                    val nextOverrides = if (intent.preferTtml == null) {
                        current.formatOverrides - intent.songKey
                    } else {
                        current.formatOverrides + (intent.songKey to intent.preferTtml)
                    }
                    current.copy(formatOverrides = nextOverrides)
                }
            }
            is LyricPreparationIntent.ApplySourceMode -> {
                updateSelection { current ->
                    val nextOverrides = if (intent.clearOverrideSongKey != null) {
                        current.formatOverrides - intent.clearOverrideSongKey
                    } else {
                        current.formatOverrides
                    }
                    current.copy(
                        formatOverrides = nextOverrides,
                        pendingSourceMode = intent.mode
                    )
                }
            }
            is LyricPreparationIntent.ForceReload -> {
                requests.request(intent.sourceIdentity)
            }
            is LyricPreparationIntent.ProbeFormats -> {
                formatProbeRequests.request(intent.songKey)
            }
        }
    }

    fun clearPendingSourceMode(expectedMode: Int) {
        updateSelection { current ->
            if (current.pendingSourceMode == expectedMode) current.copy(pendingSourceMode = null)
            else current
        }
    }

    fun clearInvalidOverride(songKey: String, expected: Boolean) {
        updateSelection { selection ->
            if (selection.formatOverrides[songKey] == expected) {
                selection.copy(formatOverrides = selection.formatOverrides - songKey)
            } else selection
        }
    }

    @Synchronized
    fun begin(
        instance: Long,
        songKey: String?,
        loading: Boolean = songKey != null,
        sourceRevision: LyricSourceRevision? = null,
        offsetKey: String? = null,
        formatProbeKey: FormatProbeKey? = null,
        preserveKnownFormat: Boolean = false
    ): Long {
        val version = mutable.value.version + 1
        val previousFormat = mutableFormat.value
        val carried = if (
            preserveKnownFormat &&
            songKey != null &&
            formatProbeKey != null &&
            previousFormat.probed &&
            previousFormat.songKey == songKey &&
            previousFormat.probeKey == formatProbeKey
        ) {
            previousFormat.copy(
                sourceVersion = version,
                preferTtml = null
            )
        } else {
            LyricFormatState(
                songKey = songKey,
                sourceVersion = version,
                probeKey = formatProbeKey
            )
        }
        mutableFormat.value = carried
        mutable.value = PublishedPlaybackLyrics(
            instance = instance,
            version = version,
            songKey = songKey,
            sourceRevision = sourceRevision,
            offsetKey = offsetKey,
            loading = loading,
            sourceVersion = version,
            outcome = if (loading) LyricLoadOutcome.Loading else LyricLoadOutcome.Idle
        )
        return version
    }

    /** Rebind the same source task, including its in-flight publication token. */
    @Synchronized
    fun retarget(instance: Long, songKey: String) {
        val current = mutable.value
        if (instance > 0L && current.songKey == songKey && current.instance > 0L) {
            mutable.value = current.copy(instance = instance)
        }
    }

    /** Return the version required for the next projection, or null if this publication is stale. */
    @Synchronized
    fun publish(
        instance: Long,
        songKey: String,
        prepared: PreparedPlaybackLyrics,
        expectedVersion: Long,
        loaded: LoadedLyrics? = null,
        outcome: LyricLoadOutcome = if (loaded != null) LyricLoadOutcome.Loaded else LyricLoadOutcome.Empty,
        offsetKey: String? = null
    ): Long? {
        val old = mutable.value
        if (old.instance != instance || old.songKey != songKey || old.version != expectedVersion) return null
        val published = old.copy(
            version = old.version + 1,
            offsetKey = offsetKey ?: old.offsetKey,
            loaded = loaded,
            prepared = prepared,
            loading = false,
            outcome = outcome
        )
        mutable.value = published
        return published.version
    }

    @Synchronized
    fun publishFormat(
        sourceVersion: Long,
        availability: MusicRepository.LyricFormatAvailability,
        preferTtml: Boolean? = null,
        probeKey: FormatProbeKey? = null
    ): Boolean {
        val current = mutable.value
        if (current.loading || current.songKey == null || current.sourceVersion != sourceVersion) return false
        mutableFormat.value = LyricFormatState(
            songKey = current.songKey,
            sourceVersion = sourceVersion,
            availability = availability,
            preferTtml = preferTtml,
            probed = true,
            probeKey = probeKey ?: mutableFormat.value.probeKey
        )
        return true
    }

    internal fun resetForTest() {
        mutableFormat.value = LyricFormatState()
        mutable.value = PublishedPlaybackLyrics()
        synchronized(this) {
            mutableSelection.value = LyricSelectionState()
        }
        requests.clear()
        formatProbeRequests.clear()
    }
}

/**
 * Selects whether a [PublishedPlaybackLyrics] snapshot matches the currently active song in the UI.
 * Returns null if the service is offline or the published snapshot belongs to a different song.
 */
internal fun selectPublishedLyricsForSong(
    activeSongKey: String?,
    published: PublishedPlaybackLyrics
): PublishedPlaybackLyrics? {
    if (published.instance <= 0L || activeSongKey == null) return null
    return published.takeIf { it.songKey == activeSongKey }
}

/** A controller can advance before or after the service. Only a matching load owns a spinner. */
internal enum class LyricPagePhase { AwaitingSong, Loading, Ready }

internal fun lyricPagePhase(activeKey: String?, content: PublishedPlaybackLyrics?): LyricPagePhase = when {
    activeKey == null -> LyricPagePhase.Ready
    content == null || content.songKey != activeKey -> LyricPagePhase.AwaitingSong
    content.loading -> LyricPagePhase.Loading
    else -> LyricPagePhase.Ready
}
