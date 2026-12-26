package com.ella.music.player

import android.content.Context
import androidx.annotation.MainThread
import com.ella.music.data.AppLogStore
import com.ella.music.data.SettingsManager
import com.ella.music.data.isHttpAudioSource
import com.ella.music.data.lyrics.display.PlaybackDisplayPreferences
import com.ella.music.data.lyrics.display.PreparedPlaybackLyrics
import com.ella.music.data.lyrics.document.LoadedLyrics
import com.ella.music.data.lyrics.display.preparePlaybackLyrics
import com.ella.music.data.model.Song
import com.ella.music.data.repository.MusicRepository
import com.ella.music.data.repository.isFileLibraryRemoteSong
import com.ella.music.viewmodel.LyricBlacklistRule
import com.ella.music.viewmodel.lyricIdentityKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class LyricPlaybackTarget(
    val instance: Long?,
    val song: Song?,
    val durationMs: Long? = null
)

private data class SongEditFingerprint(
    val revision: LyricSourceRevision,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val year: String,
    val composer: String,
    val lyricist: String,
    val producer: String,
    val arranger: String,
    val duration: Long
)

private fun Song.editFingerprint(): SongEditFingerprint = SongEditFingerprint(
    revision = lyricSourceRevision(),
    title = title,
    artist = artist,
    album = album,
    genre = genre,
    year = year,
    composer = composer,
    lyricist = lyricist,
    producer = producer,
    arranger = arranger,
    duration = duration
)

private data class PendingEdit(
    val songIdentity: String,
    val editedSong: Song,
    val editedFingerprint: SongEditFingerprint,
    val editedInstance: Long?,
    val supersededFingerprints: Set<SongEditFingerprint>
)

/** Owners supply snapshots. Only the last detach ends the shared loading session. */
@MainThread
internal object PlaybackLyricCoordinator {
    const val CONTROLLER_INSTANCE = Long.MAX_VALUE
    private val owners = linkedMapOf<Any, LyricPlaybackTarget>()
    private var targets: MutableStateFlow<LyricPlaybackTarget>? = null
    private var job: Job? = null
    private var pendingEdit: PendingEdit? = null

    fun update(context: Context, owner: Any, target: LyricPlaybackTarget) {
        val app = context.applicationContext
        update(owner, target) { inputs ->
            CoroutineScope(Dispatchers.Main.immediate).launch {
                collectPlaybackLyrics(app, SettingsManager.getInstance(app), MusicRepository.getInstance(app), inputs)
            }
        }
    }

    internal fun update(owner: Any, target: LyricPlaybackTarget, start: (StateFlow<LyricPlaybackTarget>) -> Job) {
        owners[owner] = target
        val current = effectiveTarget()
        val flow = targets
        if (flow == null) {
            val inputs = MutableStateFlow(current)
            targets = inputs
            job = start(inputs)
        } else {
            flow.value = current
        }
    }

    // A metadata-only MediaItem replacement can be deferred until pause or skipped entirely.
    // Keep the explicit edit only while the edited playback instance still reports a pre-edit
    // snapshot; confirm and drop it once the owner catches up, changes instance, or delivers a
    // genuinely new file snapshot.
    fun onSongUpdated(song: Song) {
        val identity = song.lyricSourceIdentity()
        val matchingOwners = owners.values.filter { it.song?.lyricSourceIdentity() == identity }
        if (matchingOwners.isEmpty()) return
        val active = activeOwnerTarget()
        val editedFingerprint = song.editFingerprint()
        val existing = pendingEdit?.takeIf { it.songIdentity == identity }
        val superseded = buildSet {
            if (existing != null) {
                addAll(existing.supersededFingerprints)
                if (existing.editedFingerprint != editedFingerprint) {
                    add(existing.editedFingerprint)
                }
            }
            matchingOwners.mapNotNull { it.song?.editFingerprint() }
                .filter { it != editedFingerprint }
                .forEach(::add)
        }
        pendingEdit = PendingEdit(
            songIdentity = identity,
            editedSong = song,
            editedFingerprint = editedFingerprint,
            editedInstance = active.instance,
            supersededFingerprints = superseded
        )
        targets?.value = effectiveTarget()
    }

    private fun activeOwnerTarget(): LyricPlaybackTarget =
        owners.values.lastOrNull { it.instance != CONTROLLER_INSTANCE } ?: owners.values.last()

    private fun effectiveTarget(): LyricPlaybackTarget {
        val active = activeOwnerTarget()
        var edit = pendingEdit ?: return active
        val activeSong = active.song
        if (activeSong == null || activeSong.lyricSourceIdentity() != edit.songIdentity) {
            if (active.instance != CONTROLLER_INSTANCE ||
                owners.values.none { it.song?.lyricSourceIdentity() == edit.songIdentity }
            ) {
                pendingEdit = null
            }
            return active
        }
        if (edit.editedInstance == CONTROLLER_INSTANCE &&
            active.instance != null &&
            active.instance != CONTROLLER_INSTANCE
        ) {
            edit = edit.copy(editedInstance = active.instance)
            pendingEdit = edit
        }
        val activeFingerprint = activeSong.editFingerprint()
        val sameInstance = active.instance == edit.editedInstance
        return when {
            activeFingerprint == edit.editedFingerprint -> {
                pendingEdit = null
                active
            }
            sameInstance && activeFingerprint in edit.supersededFingerprints -> {
                active.copy(song = edit.editedSong)
            }
            else -> {
                pendingEdit = null
                active
            }
        }
    }

    fun detach(owner: Any) {
        if (owners.remove(owner) == null) return
        if (owners.isNotEmpty()) {
            targets?.value = effectiveTarget()
            return
        }
        job?.cancel()
        job = null
        targets = null
        pendingEdit = null
        PlaybackLyricStore.requests.clear()
        PlaybackLyricStore.formatProbeRequests.clear()
        PlaybackLyricStore.begin(0L, null, loading = false)
    }

    internal fun resetForTest() {
        owners.keys.toList().forEach(::detach)
    }
}

/** Stable runtime lyric identity across local file edits. Persisted offsets keep [lyricIdentityKey]. */
internal fun Song.lyricSourceIdentity(): String =
    if ((onlineSource.isBlank() || onlineSource == SettingsManager.LIBRARY_SOURCE_LOCAL) &&
        onlineId.isBlank() && path.isNotBlank()
    ) "file:$path" else lyricIdentityKey()

// Only the fields used by opening metadata affect presentation. Artwork and queue context do not.
private fun Song.sameOpeningMetadata(other: Song): Boolean =
    title == other.title && artist == other.artist && album == other.album && genre == other.genre &&
        year == other.year && composer == other.composer && lyricist == other.lyricist &&
        producer == other.producer && arranger == other.arranger && duration == other.duration

internal fun Song.lyricLoadSourceKind(): String = when {
    isFileLibraryRemoteSong() -> "remote_file"
    onlineSource.isNotBlank() && onlineSource != SettingsManager.LIBRARY_SOURCE_LOCAL -> "online:$onlineSource"
    path.isHttpAudioSource() -> "http"
    else -> "local"
}

private suspend fun collectPlaybackLyrics(
    context: Context,
    settingsManager: SettingsManager,
    repository: MusicRepository,
    targets: StateFlow<LyricPlaybackTarget>
) {
    collectServicePlaybackLyrics(
        targets = targets,
        sourceMode = settingsManager.lyricSourceMode,
        sourcePriority = settingsManager.lyricSourcePriority,
        ignoreHeaderTags = settingsManager.ignoreLyricHeaderTags,
        selection = PlaybackLyricStore.selection,
        displayOptions = combine(
            settingsManager.lyricOffsetOverrides,
            settingsManager.lyricLineBlacklist,
            settingsManager.hideLyricExtraInfo,
            settingsManager.lyricOpeningTemplate,
            settingsManager.lyricOpeningAsFallback,
            settingsManager.lyricLineEndHoldMs
        ) { values ->
            @Suppress("UNCHECKED_CAST")
            ServiceLyricDisplayInputs(
                offsets = values[0] as Map<String, Long>,
                blacklist = values[1] as List<String>,
                hideExtra = values[2] as Boolean,
                openingTemplate = values[3] as String,
                openingAsFallback = values[4] as Boolean,
                lineEndHoldMs = values[5] as Int
            )
        }.distinctUntilChanged(),
        getAvailability = { repository.getLyricFormatAvailability(it) },
        checkOverride = { repository.getLyricFormatAvailability(it, refresh = true) },
        loadByFormat = repository::reloadLoadedLyricsByFormat,
        reloadLyrics = repository::reloadLoadedLyrics,
        getLyrics = { song, mode -> repository.getLoadedLyrics(song, mode) },
        awaitingMetadata = repository::awaitingLyricMetadata,
        trace = { if (com.ella.music.BuildConfig.DEBUG) android.util.Log.d("PlayerLyrics", it) },
        onSlowLoad = { AppLogStore.info(context, "PlayerLyrics", it) },
        onFailure = { stage, error -> AppLogStore.warn(context, "PlayerLyrics", "Failed $stage", error) }
    )
}

private data class LyricSourceKey(
    val songKey: String,
    val revision: LyricSourceRevision,
    val sourceMode: Int,
    val sourcePriority: String,
    val ignoreHeaderTags: Boolean,
    val formatOverride: Boolean?
) {
    val formatProbeKey: FormatProbeKey
        get() = FormatProbeKey(songKey, revision, ignoreHeaderTags)
}

private data class LoadRequest(
    val target: LyricPlaybackTarget,
    val source: LyricSourceKey?,
    val revision: Long?
)

private sealed interface LyricRead {
    data class Loaded(val lyrics: LoadedLyrics) : LyricRead
    data object Empty : LyricRead
    data object AwaitingMetadata : LyricRead
    data object Failed : LyricRead
}

internal data class ServiceLyricDisplayInputs(
    val offsets: Map<String, Long>,
    val blacklist: List<String>,
    val hideExtra: Boolean,
    val openingTemplate: String,
    val openingAsFallback: Boolean,
    val lineEndHoldMs: Int = SettingsManager.DEFAULT_LYRIC_LINE_END_HOLD_MS
)

/** Session-local, bounded reuse for back/forward navigation. Match the actual document
 * object, so any repository invalidation or reload automatically misses the cache.
 * Old cancelled workers may finish late. Never hold a lock during projection.
 */
internal class RecentLyricProjections {
    private class Entry(
        val loaded: LoadedLyrics,
        val song: Song,
        val display: ServiceLyricDisplayInputs,
        val ignoreTags: Boolean,
        val duration: Long?,
        val result: PreparedPlaybackLyrics
    )

    private val recent = ArrayDeque<Entry>()

    fun prepare(
        loaded: LoadedLyrics?,
        song: Song,
        display: ServiceLyricDisplayInputs,
        ignoreTags: Boolean,
        duration: Long?
    ): PreparedPlaybackLyrics {
        synchronized(recent) {
            recent.firstOrNull {
                it.loaded === loaded && it.song == song && it.display == display &&
                    it.ignoreTags == ignoreTags && it.duration == duration
            }?.let { return it.result }
        }
        val prepared = preparePlaybackLyrics(
            loaded = loaded,
            song = song,
            userOffsetMs = display.offsets[song.lyricIdentityKey()] ?: 0L,
            blacklistRules = display.blacklist.map(::LyricBlacklistRule),
            hideExtraInfo = display.hideExtra,
            openingTemplate = display.openingTemplate,
            openingAsFallback = display.openingAsFallback,
            preferences = PlaybackDisplayPreferences(ignoreHeaderTags = ignoreTags),
            songDurationMs = duration,
            lineEndHoldMs = display.lineEndHoldMs
        )
        if (loaded != null) synchronized(recent) {
            recent.addFirst(Entry(loaded, song, display, ignoreTags, duration, prepared))
            if (recent.size > 3) recent.removeLast()
        }
        return prepared
    }
}

/**
 * Two-stage service lyric pipeline:
 * Stage 1 (IO) reloads candidate selection whenever song, sourceMode, sourcePriority,
 * ignoreHeaderTags, active song's format override, or explicit reload trigger changes.
 * Stage 2 (Projection) re-projects without re-reading sources when offsets, blacklist,
 * extra-info hiding, opening template, or duration changes.
 */
internal suspend fun collectServicePlaybackLyrics(
    targets: StateFlow<LyricPlaybackTarget>,
    sourceMode: Flow<Int>,
    sourcePriority: Flow<String>,
    ignoreHeaderTags: Flow<Boolean>,
    selection: Flow<LyricSelectionState>,
    requests: PlaybackLyricRequests = PlaybackLyricStore.requests,
    formatProbeRequests: PlaybackLyricRequests = PlaybackLyricStore.formatProbeRequests,
    displayOptions: Flow<ServiceLyricDisplayInputs>,
    getAvailability: suspend (Song) -> MusicRepository.LyricFormatAvailability,
    loadByFormat: suspend (Song, Boolean) -> LoadedLyrics?,
    reloadLyrics: suspend (Song, Int) -> LoadedLyrics?,
    getLyrics: suspend (Song, Int) -> LoadedLyrics?,
    onPendingSourceModeSettled: (Int) -> Unit = { PlaybackLyricStore.clearPendingSourceMode(it) },
    awaitingMetadata: (Song) -> Boolean = { false },
    trace: (String) -> Unit = {},
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    onSlowLoad: (String) -> Unit = {},
    onFailure: (String, Exception) -> Unit = { _, _ -> },
    checkOverride: suspend (Song) -> MusicRepository.LyricFormatAvailability = getAvailability,
    projections: RecentLyricProjections = RecentLyricProjections()
) = coroutineScope {
    val baseOptions = combine(
        targets,
        sourceMode.distinctUntilChanged(),
        sourcePriority.distinctUntilChanged(),
        ignoreHeaderTags.distinctUntilChanged(),
        selection,
        requests.revisions
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val target = values[0] as LyricPlaybackTarget
        val song = target.song
        val key = song?.lyricSourceIdentity()
        val persistedMode = values[1] as Int
        val currentSelection = values[4] as LyricSelectionState
        val pendingMode = currentSelection.pendingSourceMode
        if (pendingMode != null && persistedMode == pendingMode) {
            onPendingSourceModeSettled(pendingMode)
        }
        val effectiveMode = pendingMode ?: persistedMode
        @Suppress("UNCHECKED_CAST")
        val revisions = values[5] as Map<String, Long>
        val source = if (song == null || key == null || target.instance == null) null else LyricSourceKey(
            songKey = key,
            revision = song.lyricSourceRevision(),
            sourceMode = effectiveMode,
            sourcePriority = values[2] as String,
            ignoreHeaderTags = values[3] as Boolean,
            formatOverride = currentSelection.formatOverrides[key]
        )
        LoadRequest(target, source, revisions[key])
    }

    suspend fun probe(song: Song, refresh: Boolean): MusicRepository.LyricFormatAvailability? =
        try {
            withContext(ioDispatcher) {
                if (refresh) checkOverride(song) else getAvailability(song)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            onFailure("format probe", error)
            null
        }

    var previous: LoadRequest? = null
    var task: Job? = null
    var result: LyricRead? = null
    var projectionTarget: MutableStateFlow<LyricPlaybackTarget>? = null
    baseOptions.collect { request ->
        val old = previous
        val target = request.target
        val instance = target.instance
        val song = target.song
        val load = request.source
        val revision = request.revision
        if (old == request) return@collect
        previous = request
        if (instance == null || song == null || load == null) {
            task?.cancel()
            projectionTarget = null
            PlaybackLyricStore.begin(instance ?: 0L, null, false)
            return@collect
        }
        val key = load.songKey
        val handoff = old?.target?.instance != instance
        val retry = handoff && (result == LyricRead.Failed || result == LyricRead.AwaitingMetadata)
        if (old?.source == load && (revision == null || old.revision == revision) && !retry) {
            if (handoff) {
                PlaybackLyricStore.retarget(instance, key)
                trace("handoff instance=$instance")
            }
            projectionTarget?.value = target
            return@collect
        }

        // Do not wait for a blocked provider. begin invalidates all earlier publications.
        task?.cancel()
        result = null
        val updates = MutableStateFlow(target)
        projectionTarget = updates
        // Sidecars can change independently of the audio file. Refresh in the same
        // batch as the mode change, without forcing a second read on persistence.
        val prior = old?.source
        val reselectLocal = prior?.songKey == key && load.formatOverride == null &&
            (prior.sourceMode != load.sourceMode || prior.formatOverride != null) &&
            song.lyricLoadSourceKind() == "local"
        val force = revision != null || reselectLocal
        val probeKey = load.formatProbeKey
        val source = PlaybackLyricStore.begin(
            instance = instance,
            songKey = key,
            sourceRevision = load.revision,
            offsetKey = song.lyricIdentityKey(),
            formatProbeKey = probeKey,
            preserveKnownFormat = !force
        )
        task = launch {
            val start = clockMs()
            trace("start batch=$source instance=$instance force=$force")
            val override = load.formatOverride
            var readInstance: Long = instance
            var activeSong: Song = song
            var retriedInstance: Long? = null
            var probeMs = 0L
            var availability: MusicRepository.LyricFormatAvailability?
            var prefer: Boolean?
            var invalid: Boolean
            var read: LyricRead
            while (true) {
                val attemptStart = clockMs()
                availability = if (override != null) probe(activeSong, refresh = true) else null
                probeMs = if (override == null) 0L else clockMs() - attemptStart
                prefer = override?.takeIf { availability?.hasBoth == true }
                invalid = availability != null && !availability.hasBoth &&
                    (availability.hasPlain || availability.hasTtml)
                read = try {
                    withContext(ioDispatcher) {
                        val lyrics = when {
                            prefer != null -> loadByFormat(activeSong, prefer)
                            force || invalid -> reloadLyrics(activeSong, load.sourceMode)
                            else -> getLyrics(activeSong, load.sourceMode)
                        }
                        when {
                            lyrics != null -> LyricRead.Loaded(lyrics)
                            awaitingMetadata(activeSong) -> LyricRead.AwaitingMetadata
                            else -> LyricRead.Empty
                        }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    onFailure("lyric read", error)
                    LyricRead.Failed
                }
                val currentTarget = updates.value
                val currentInstance = currentTarget.instance
                val handedOff = currentInstance != null && currentInstance != readInstance
                if (handedOff &&
                    (read == LyricRead.Failed || read == LyricRead.AwaitingMetadata) &&
                    retriedInstance != currentInstance
                ) {
                    retriedInstance = currentInstance
                    readInstance = currentInstance
                    activeSong = currentTarget.song ?: activeSong
                    trace("retry-handoff batch=$source instance=$currentInstance reason=${read.javaClass.simpleName}")
                    continue
                }
                break
            }
            result = read
            trace("read batch=$source result=${read.javaClass.simpleName}")
            val loaded = (read as? LyricRead.Loaded)?.lyrics
            val readOutcome = when (read) {
                is LyricRead.Loaded -> LyricLoadOutcome.Loaded
                LyricRead.Empty -> LyricLoadOutcome.Empty
                LyricRead.AwaitingMetadata -> LyricLoadOutcome.AwaitingMetadata
                LyricRead.Failed -> LyricLoadOutcome.Failed
            }
            val ioMs = clockMs() - start - probeMs
            var expected = source
            combine(displayOptions, updates) { options, current ->
                val metadata = requireNotNull(current.song)
                val offsetKey = metadata.lyricIdentityKey()
                val offset = options.offsets[offsetKey] ?: 0L
                Triple(options.copy(offsets = mapOf(offsetKey to offset)), metadata,
                    current.durationMs ?: metadata.duration.takeIf { it > 0L })
            }
                .distinctUntilChanged { a, b ->
                    a.first == b.first && a.third == b.third &&
                        (a.first.openingTemplate.isBlank() || a.second.sameOpeningMetadata(b.second))
                }
                .collectLatest { (display, metadata, duration) ->
                    val projectStart = clockMs()
                    trace("project batch=$source duration=$duration")
                    var publishOutcome = readOutcome
                    val prepared = try {
                        withContext(defaultDispatcher) {
                            projections.prepare(loaded, metadata, display, load.ignoreHeaderTags, duration)
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        onFailure("lyric projection", error)
                        result = LyricRead.Failed
                        publishOutcome = LyricLoadOutcome.Failed
                        PreparedPlaybackLyrics.EMPTY
                    }
                    val active = requireNotNull(updates.value.instance)
                    if (targets.value.song?.lyricSourceIdentity() != key) return@collectLatest
                    val first = expected == source
                    expected = PlaybackLyricStore.publish(
                        active, key, prepared, expected, loaded, publishOutcome,
                        offsetKey = metadata.lyricIdentityKey()
                    ) ?: return@collectLatest
                    trace("publish batch=$source instance=$active projectMs=${clockMs() - projectStart}")
                    if (!first) return@collectLatest
                    if (revision != null && (result is LyricRead.Loaded || result == LyricRead.Empty)) {
                        requests.acknowledge(key, revision)
                    }
                    val end = clockMs()
                    val kind = activeSong.lyricLoadSourceKind()
                    if (end - start >= 400L) {
                        val stage = when {
                            override != null -> "format"
                            force -> "reload"
                            else -> "initial"
                        }
                        onSlowLoad("stage=$stage totalMs=${end - start} ioMs=$ioMs availabilityMs=$probeMs " +
                            "projectMs=${end - projectStart} hasLyrics=${prepared.lines.isNotEmpty()} " +
                            "mode=${load.sourceMode} sourceKind=$kind")
                    }
                    if (availability != null) {
                        PlaybackLyricStore.publishFormat(source, availability, prefer, probeKey)
                        formatProbeRequests.revisions.value[key]?.let { formatProbeRequests.acknowledge(key, it) }
                        if (invalid && override != null && previous?.source == load) {
                            // This load already used default selection. Consume our own cleanup emission.
                            previous = previous?.copy(source = load.copy(formatOverride = null))
                            PlaybackLyricStore.clearInvalidOverride(key, override)
                        }
                    } else if (override == null) {
                        val alreadyProbed = PlaybackLyricStore.formatState.value.let {
                            it.sourceVersion == source && it.probed && it.probeKey == probeKey
                        }
                        if (!alreadyProbed) {
                            if (force || kind == "local") {
                                // Child of the source task, independent of display-only collectLatest restarts.
                                launch discovery@{
                                    val probed = probe(activeSong, refresh = false) ?: return@discovery
                                    formatProbeRequests.revisions.value[key]?.let {
                                        formatProbeRequests.acknowledge(key, it)
                                    }
                                    PlaybackLyricStore.publishFormat(source, probed, probeKey = probeKey)
                                }
                            } else {
                                // Remote non-forced loads avoid background network probes until the
                                // user explicitly opens the lyric controls menu.
                                launch onDemandDiscovery@{
                                    formatProbeRequests.revisions.collect { pendingProbes ->
                                        val probeRevision = pendingProbes[key] ?: return@collect
                                        if (PlaybackLyricStore.formatState.value.let {
                                                it.sourceVersion == source && it.probed && it.probeKey == probeKey
                                            }
                                        ) {
                                            formatProbeRequests.acknowledge(key, probeRevision)
                                            return@collect
                                        }
                                        val probed = probe(activeSong, refresh = false)
                                        formatProbeRequests.acknowledge(key, probeRevision)
                                        if (probed != null) {
                                            PlaybackLyricStore.publishFormat(source, probed, probeKey = probeKey)
                                        }
                                    }
                                }
                            }
                        } else {
                            formatProbeRequests.revisions.value[key]?.let { formatProbeRequests.acknowledge(key, it) }
                        }
                    }
                }
        }
        task.invokeOnCompletion { cause ->
            if (cause is CancellationException) trace("cancel batch=$source")
        }
    }
}
