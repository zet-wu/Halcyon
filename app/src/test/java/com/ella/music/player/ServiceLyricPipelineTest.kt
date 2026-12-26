package com.ella.music.player

import com.ella.music.data.SettingsManager
import com.ella.music.data.lyrics.document.LyricSource
import com.ella.music.data.model.Song
import com.ella.music.data.repository.MusicRepository
import com.ella.music.data.repository.loadPlayableExternalLyricsByFormat
import com.ella.music.viewmodel.applyLyricSourceModeChange
import com.ella.music.viewmodel.lyricIdentityKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServiceLyricPipelineTest {

    private val songA = Song(
        id = 1L,
        title = "Song A",
        artist = "Artist",
        album = "Album",
        duration = 120_000L,
        path = "/music/a.mp3",
        fileName = "a.mp3",
        albumId = 1L
    )
    private val songB = Song(
        id = 2L,
        title = "Song B",
        artist = "Artist",
        album = "Album",
        duration = 180_000L,
        path = "/music/b.mp3",
        fileName = "b.mp3",
        albumId = 2L
    )

    @Before
    fun setUp() {
        PlaybackLyricCoordinator.resetForTest()
        PlaybackLyricStore.resetForTest()
    }

    @Test
    fun displayOnlySettingsReprojectWithoutReloadingSources() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val instanceAndSong = MutableStateFlow(LyricPlaybackTarget(1L, songA))
        val sourceMode = MutableStateFlow(SettingsManager.LYRIC_SOURCE_AUTO)
        val sourcePriority = MutableStateFlow(SettingsManager.DEFAULT_LYRIC_SOURCE_PRIORITY)
        val ignoreHeader = MutableStateFlow(false)
        val selection = MutableStateFlow(LyricSelectionState())
        val display = MutableStateFlow(ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false))

        var loadCalls = 0
        val job = launch {
            collectServicePlaybackLyrics(
                targets = instanceAndSong,
                sourceMode = sourceMode,
                sourcePriority = sourcePriority,
                ignoreHeaderTags = ignoreHeader,
                selection = selection,
                displayOptions = display,
                getAvailability = { MusicRepository.LyricFormatAvailability(hasTtml = false, hasPlain = true) },
                loadByFormat = { _, _ -> loadCalls++; null },
                reloadLyrics = { _, _ -> loadCalls++; null },
                getLyrics = { _, _ ->
                    loadCalls++
                    loadPlayableExternalLyricsByFormat("[00:01.00]Hello\n[00:05.00]DropMe", LyricSource.InMemory, false, false)
                },
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            )
        }
        advanceUntilIdle()
        assertEquals(1, loadCalls)
        assertEquals(listOf("Hello", "DropMe"), PlaybackLyricStore.state.value.prepared.lines.map { it.text })
        val v1 = PlaybackLyricStore.state.value.version

        // Offset change: reprojects only, no reload
        display.value = display.value.copy(offsets = mapOf(songA.lyricIdentityKey() to 500L))
        advanceUntilIdle()
        assertEquals(1, loadCalls)
        assertTrue(PlaybackLyricStore.state.value.version > v1)
        assertFalse(PlaybackLyricStore.state.value.loading)

        // Blacklist change: reprojects only, no reload
        display.value = display.value.copy(blacklist = listOf("DropMe"))
        advanceUntilIdle()
        assertEquals(1, loadCalls)
        assertEquals(listOf("Hello"), PlaybackLyricStore.state.value.prepared.lines.map { it.text })

        // Opening template change: reprojects only, no reload
        display.value = display.value.copy(openingTemplate = "Intro", openingAsFallback = false)
        advanceUntilIdle()
        assertEquals(1, loadCalls)

        job.cancel()
    }

    @Test
    fun enablingIgnoreHeaderTagsReselectsNextPlayableCandidate() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val candidates = listOf("[00:01.00][kana:foo] bar", "[00:01.00]Second")
        val instanceAndSong = MutableStateFlow(LyricPlaybackTarget(1L, songA))
        val sourceMode = MutableStateFlow(SettingsManager.LYRIC_SOURCE_AUTO)
        val sourcePriority = MutableStateFlow(SettingsManager.DEFAULT_LYRIC_SOURCE_PRIORITY)
        val ignoreHeader = MutableStateFlow(false)
        val selection = MutableStateFlow(LyricSelectionState())
        val display = MutableStateFlow(ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false))

        var loadCalls = 0
        val job = launch {
            collectServicePlaybackLyrics(
                targets = instanceAndSong,
                sourceMode = sourceMode,
                sourcePriority = sourcePriority,
                ignoreHeaderTags = ignoreHeader,
                selection = selection,
                displayOptions = display,
                getAvailability = { MusicRepository.LyricFormatAvailability(hasTtml = false, hasPlain = true) },
                loadByFormat = { _, _ -> null },
                reloadLyrics = { _, _ -> null },
                getLyrics = { _, _ ->
                    loadCalls++
                    val ignore = ignoreHeader.value
                    candidates.firstNotNullOfOrNull { raw ->
                        loadPlayableExternalLyricsByFormat(raw, LyricSource.InMemory, false, ignore)
                    }
                },
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            )
        }
        advanceUntilIdle()
        assertEquals(1, loadCalls)
        assertEquals(listOf("[kana:foo] bar"), PlaybackLyricStore.state.value.prepared.lines.map { it.text })

        ignoreHeader.value = true
        advanceUntilIdle()
        assertEquals(2, loadCalls)
        assertEquals(listOf("Second"), PlaybackLyricStore.state.value.prepared.lines.map { it.text })

        job.cancel()
    }

    @Test
    fun sourceModePriorityAndFormatOverrideEachTriggerSingleLoad() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val instanceAndSong = MutableStateFlow(LyricPlaybackTarget(1L, songA))
        val sourceMode = MutableStateFlow(SettingsManager.LYRIC_SOURCE_AUTO)
        val sourcePriority = MutableStateFlow(SettingsManager.DEFAULT_LYRIC_SOURCE_PRIORITY)
        val ignoreHeader = MutableStateFlow(false)
        val reloadTrigger = PlaybackLyricStore.requests.revisions
        val display = MutableStateFlow(ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false))

        var getCalls = 0
        var formatCalls = 0
        var reloadCalls = 0
        val job = launch {
            collectServicePlaybackLyrics(
                targets = instanceAndSong,
                sourceMode = sourceMode,
                sourcePriority = sourcePriority,
                ignoreHeaderTags = ignoreHeader,
                selection = PlaybackLyricStore.selection,
                displayOptions = display,
                getAvailability = { MusicRepository.LyricFormatAvailability(hasTtml = true, hasPlain = true) },
                loadByFormat = { _, preferTtml ->
                    formatCalls++
                    val text = if (preferTtml) "[00:01.00]TTML" else "[00:01.00]Plain"
                    loadPlayableExternalLyricsByFormat(text, LyricSource.InMemory, false, false)
                },
                reloadLyrics = { _, _ -> reloadCalls++; null },
                getLyrics = { _, _ ->
                    getCalls++
                    loadPlayableExternalLyricsByFormat("[00:01.00]Auto", LyricSource.InMemory, false, false)
                },
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            )
        }
        advanceUntilIdle()
        assertEquals(1, getCalls)
        assertEquals(0, formatCalls)
        assertEquals(0, reloadCalls)

        // Refresh local sidecars in the mode change itself, with no extra refresh request.
        val beforeReloadSeq = reloadTrigger.value
        applyLyricSourceModeChange(
            mode = SettingsManager.LYRIC_SOURCE_EMBEDDED,
            currentSong = songA,
            writeSourceMode = { sourceMode.value = it },
        )
        advanceUntilIdle()
        assertEquals(1, getCalls)
        assertEquals(0, formatCalls)
        assertEquals(1, reloadCalls)
        assertEquals(beforeReloadSeq, reloadTrigger.value)
        assertNull(PlaybackLyricStore.selection.value.pendingSourceMode)

        // Changing priority triggers exactly 1 load.
        sourcePriority.value = "embedded_plain,external_plain,embedded_ttml,external_ttml"
        advanceUntilIdle()
        assertEquals(2, getCalls)

        // Format override for songB must NOT reload songA.
        PlaybackLyricStore.submit(LyricPreparationIntent.SelectFormatOverride(songB.lyricSourceIdentity(), true))
        advanceUntilIdle()
        assertEquals(2, getCalls)
        assertEquals(0, formatCalls)

        // Format override for songA triggers exactly 1 format load.
        PlaybackLyricStore.submit(LyricPreparationIntent.SelectFormatOverride(songA.lyricSourceIdentity(), false))
        advanceUntilIdle()
        assertEquals(2, getCalls)
        assertEquals(1, formatCalls)
        assertEquals(listOf("Plain"), PlaybackLyricStore.state.value.prepared.lines.map { it.text })

        // Controller fallback observes the same selection without an extra reload.
        val before = getCalls
        applyLyricSourceModeChange(
            mode = SettingsManager.LYRIC_SOURCE_EXTERNAL,
            currentSong = songA,
            writeSourceMode = { sourceMode.value = it },
        )
        advanceUntilIdle()
        assertEquals(before, getCalls)
        assertEquals(2, reloadCalls)

        job.cancel()
    }

    @Test
    fun trackSwitchHandlesBothServiceFirstAndViewModelFirstOrders() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val instanceAndSong = MutableStateFlow(LyricPlaybackTarget(1L, songA))
        val display = MutableStateFlow(ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false))
        val job = launch {
            collectServicePlaybackLyrics(
                targets = instanceAndSong,
                sourceMode = MutableStateFlow(SettingsManager.LYRIC_SOURCE_AUTO),
                sourcePriority = MutableStateFlow(SettingsManager.DEFAULT_LYRIC_SOURCE_PRIORITY),
                ignoreHeaderTags = MutableStateFlow(false),
                selection = MutableStateFlow(LyricSelectionState()),
                displayOptions = display,
                getAvailability = { MusicRepository.LyricFormatAvailability(hasTtml = false, hasPlain = true) },
                loadByFormat = { _, _ -> null },
                reloadLyrics = { _, _ -> null },
                getLyrics = { song, _ ->
                    loadPlayableExternalLyricsByFormat("[00:01.00]${song.title}", LyricSource.InMemory, false, false)
                },
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            )
        }
        advanceUntilIdle()
        assertEquals("Song A", selectPublishedLyricsForSong(songA.lyricSourceIdentity(), PlaybackLyricStore.state.value)?.prepared?.lines?.single()?.text)

        // Order 1: Service switches to songB before ViewModel sees songB.
        instanceAndSong.value = LyricPlaybackTarget(2L, songB)
        advanceUntilIdle()
        assertNull(selectPublishedLyricsForSong(songA.lyricSourceIdentity(), PlaybackLyricStore.state.value))
        assertEquals("Song B", selectPublishedLyricsForSong(songB.lyricSourceIdentity(), PlaybackLyricStore.state.value)?.prepared?.lines?.single()?.text)

        // Order 2: ViewModel switches to songA before Service publishes songA.
        val vmActiveSongKey = songA.lyricSourceIdentity()
        assertNull(selectPublishedLyricsForSong(vmActiveSongKey, PlaybackLyricStore.state.value))
        instanceAndSong.value = LyricPlaybackTarget(3L, songA)
        advanceUntilIdle()
        assertEquals("Song A", selectPublishedLyricsForSong(vmActiveSongKey, PlaybackLyricStore.state.value)?.prepared?.lines?.single()?.text)

        job.cancel()
    }

    @Test
    fun switchingSourceModeWithActiveFormatOverrideLoadsNewModeOnceWhenWriteSuspendsOrCompletesImmediately() = runTest {
        suspend fun verify(suspendWrite: Boolean) {
            PlaybackLyricStore.resetForTest()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val instanceAndSong = MutableStateFlow(LyricPlaybackTarget(1L, songA))
            val sourceMode = MutableStateFlow(SettingsManager.LYRIC_SOURCE_AUTO)
            val display = MutableStateFlow(ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false))
            var initialReads = 0
            val reloadModes = mutableListOf<Int>()
            var formatCalls = 0
            val job = launch {
                collectServicePlaybackLyrics(
                    targets = instanceAndSong,
                    sourceMode = sourceMode,
                    sourcePriority = MutableStateFlow(SettingsManager.DEFAULT_LYRIC_SOURCE_PRIORITY),
                    ignoreHeaderTags = MutableStateFlow(false),
                    selection = PlaybackLyricStore.selection,
                    displayOptions = display,
                    getAvailability = { MusicRepository.LyricFormatAvailability(hasTtml = true, hasPlain = true) },
                    loadByFormat = { _, preferTtml ->
                        formatCalls++
                        val text = if (preferTtml) "[00:01.00]TTML" else "[00:01.00]Plain"
                        loadPlayableExternalLyricsByFormat(text, LyricSource.InMemory, false, false)
                    },
                    reloadLyrics = { _, mode ->
                        reloadModes += mode
                        null
                    },
                    getLyrics = { _, _ ->
                        initialReads++
                        loadPlayableExternalLyricsByFormat("[00:01.00]Auto", LyricSource.InMemory, false, false)
                    },
                    ioDispatcher = dispatcher,
                    defaultDispatcher = dispatcher
                )
            }
            advanceUntilIdle()
            PlaybackLyricStore.submit(LyricPreparationIntent.SelectFormatOverride(songA.lyricSourceIdentity(), false))
            advanceUntilIdle()
            assertEquals(1, formatCalls)
            assertTrue(reloadModes.isEmpty())

            applyLyricSourceModeChange(
                mode = SettingsManager.LYRIC_SOURCE_EMBEDDED,
                currentSong = songA,
                writeSourceMode = {
                    if (suspendWrite) kotlinx.coroutines.delay(10L)
                    sourceMode.value = it
                },
            )
            advanceUntilIdle()

            assertEquals(1, initialReads)
            assertEquals(listOf(SettingsManager.LYRIC_SOURCE_EMBEDDED), reloadModes)
            assertEquals(1, formatCalls)
            assertFalse(songA.lyricSourceIdentity() in PlaybackLyricStore.selection.value.formatOverrides)
            assertNull(PlaybackLyricStore.selection.value.pendingSourceMode)
            job.cancel()
        }

        verify(suspendWrite = true)
        verify(suspendWrite = false)
    }

    @Test
    fun clearingFormatOverrideWithoutChangingSourceModeReloadsOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val instanceAndSong = MutableStateFlow(LyricPlaybackTarget(1L, songA))
        val sourceMode = MutableStateFlow(SettingsManager.LYRIC_SOURCE_AUTO)
        val display = MutableStateFlow(ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false))
        var initialReads = 0
        val reloadModes = mutableListOf<Int>()
        var formatCalls = 0
        val job = launch {
            collectServicePlaybackLyrics(
                targets = instanceAndSong,
                sourceMode = sourceMode,
                sourcePriority = MutableStateFlow(SettingsManager.DEFAULT_LYRIC_SOURCE_PRIORITY),
                ignoreHeaderTags = MutableStateFlow(false),
                selection = PlaybackLyricStore.selection,
                displayOptions = display,
                getAvailability = { MusicRepository.LyricFormatAvailability(hasTtml = true, hasPlain = true) },
                loadByFormat = { _, _ ->
                    formatCalls++
                    loadPlayableExternalLyricsByFormat("[00:01.00]Plain", LyricSource.InMemory, false, false)
                },
                reloadLyrics = { _, mode ->
                    reloadModes += mode
                    null
                },
                getLyrics = { _, _ ->
                    initialReads++
                    loadPlayableExternalLyricsByFormat("[00:01.00]Auto", LyricSource.InMemory, false, false)
                },
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            )
        }
        advanceUntilIdle()
        PlaybackLyricStore.submit(LyricPreparationIntent.SelectFormatOverride(songA.lyricSourceIdentity(), false))
        advanceUntilIdle()
        assertTrue(reloadModes.isEmpty())

        // Same source mode (AUTO), only clears format override -> must reselect once.
        applyLyricSourceModeChange(
            mode = SettingsManager.LYRIC_SOURCE_AUTO,
            currentSong = songA,
            writeSourceMode = { sourceMode.value = it },
        )
        advanceUntilIdle()

        assertEquals(1, initialReads)
        assertEquals(listOf(SettingsManager.LYRIC_SOURCE_AUTO), reloadModes)
        assertEquals(1, formatCalls)
        assertFalse(songA.lyricSourceIdentity() in PlaybackLyricStore.selection.value.formatOverrides)
        assertNull(PlaybackLyricStore.selection.value.pendingSourceMode)
        job.cancel()
    }

    @Test
    fun failedSourceModeWriteClearsPendingMode() = runTest {
        var threw = false
        try {
            applyLyricSourceModeChange(
                mode = SettingsManager.LYRIC_SOURCE_EMBEDDED,
                currentSong = songA,
                writeSourceMode = { error("disk full") },
            )
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertNull(PlaybackLyricStore.selection.value.pendingSourceMode)
    }

    private val both = MusicRepository.LyricFormatAvailability(true, true)

    private fun TestScope.assertNoContentPublication(action: () -> Unit) {
        val initial = PlaybackLyricStore.state.value.version
        val versions = mutableListOf<Long>()
        val observer = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            PlaybackLyricStore.state.collect { versions += it.version }
        }
        action()
        testScheduler.runCurrent()
        observer.cancel()
        assertEquals(listOf(initial), versions)
    }

    private inner class Fixture {
        val active = MutableStateFlow(LyricPlaybackTarget(1L, songA))
        var reads = 0
        var probes = 0
        var formats = 0
        var readDuration = 400L
        var elapsed = 0L
        val logs = mutableListOf<String>()
        val failures = mutableListOf<String>()

        val display = MutableStateFlow(ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false))
        var readGate: CompletableDeferred<Unit>? = null
        var empty = false
        var awaiting = false
        var fail = false
        var reloads = 0
        var reloadGate: CompletableDeferred<Unit>? = null

        fun start(scope: TestScope, inputs: StateFlow<LyricPlaybackTarget> = active, probe: suspend (Song) -> MusicRepository.LyricFormatAvailability = { both }): kotlinx.coroutines.Job {
            val dispatcher = StandardTestDispatcher(scope.testScheduler)
            return scope.backgroundScope.launch {
                collectServicePlaybackLyrics(
                    targets = inputs,
                    sourceMode = MutableStateFlow(SettingsManager.LYRIC_SOURCE_AUTO),
                    sourcePriority = MutableStateFlow(SettingsManager.DEFAULT_LYRIC_SOURCE_PRIORITY),
                    ignoreHeaderTags = MutableStateFlow(false),
                    selection = PlaybackLyricStore.selection,
                    displayOptions = display,
                    awaitingMetadata = { awaiting },
                    getAvailability = { probes++; probe(it) },
                    loadByFormat = { _, _ -> formats++; null },
                    reloadLyrics = { _, _ -> reloads++; reads++; reloadGate?.await(); null },
                    getLyrics = { song, _ ->
                        reads++
                        readGate?.await()
                        if (fail) error("read failed")
                        if (empty) return@collectServicePlaybackLyrics null
                        elapsed += readDuration
                        loadPlayableExternalLyricsByFormat("[00:01.00]${song.title}", LyricSource.InMemory, false, false)
                    },
                    ioDispatcher = dispatcher,
                    defaultDispatcher = dispatcher,
                    clockMs = { elapsed },
                    onSlowLoad = { logs.add(it) },
                    onFailure = { phase, _ -> failures.add(phase) }
                )
            }
        }
    }

    @Test fun probeRunsAfterPublicationAndSurvivesProjectionWithoutRepublishingContent() = runTest {
        val fixture = Fixture()
        val gate = CompletableDeferred<Unit>()
        fixture.start(this) {
            check(!PlaybackLyricStore.state.value.loading)
            gate.await()
            both
        }
        testScheduler.runCurrent()
        assertEquals("Song A", PlaybackLyricStore.state.value.prepared.lines.single().text)
        fixture.active.value = fixture.active.value.copy(durationMs = 32000L)
        testScheduler.runCurrent()
        assertNoContentPublication {
            gate.complete(Unit)
        }
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        fixture.active.value = fixture.active.value.copy(durationMs = 34000L)
        testScheduler.runCurrent()
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        assertEquals(1, fixture.probes)
        assertEquals(1, fixture.reads)
    }

    @Test fun staleProbeCannotOverwriteRevisitedSongAndProbeFailureIsIsolated() = runTest {
        val fixture = Fixture()
        var cancelled = false
        fixture.start(this) {
            when (fixture.probes) {
                1 -> try { awaitCancellation() } finally { cancelled = true }
                2 -> error("provider unavailable")
                else -> both
            }
        }
        testScheduler.runCurrent()
        val old = PlaybackLyricStore.state.value.sourceVersion
        fixture.active.value = LyricPlaybackTarget(2L, songB)
        testScheduler.runCurrent()
        assertTrue(cancelled)
        assertEquals(listOf("format probe"), fixture.failures)
        assertEquals("Song B", PlaybackLyricStore.state.value.prepared.lines.single().text)
        fixture.active.value = LyricPlaybackTarget(1L, songA)
        testScheduler.runCurrent()
        assertFalse(PlaybackLyricStore.publishFormat(old, MusicRepository.LyricFormatAvailability()))
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        assertEquals(3, fixture.reads)
    }

    @Test fun remoteInitialLoadSkipsDiscoveryUntilRefresh() = runTest {
        val fixture = Fixture()
        val remote = songA.copy(path = "https://example.invalid/a")
        fixture.active.value = LyricPlaybackTarget(1L, remote)
        fixture.start(this)
        testScheduler.runCurrent()
        assertEquals(0, fixture.probes)
        PlaybackLyricStore.submit(LyricPreparationIntent.ForceReload(remote.lyricSourceIdentity()))
        testScheduler.runCurrent()
        assertEquals(1, fixture.probes)
    }

    @Test fun slowLoadLoggingStartsAtFourHundredMilliseconds() = runTest {
        val fixture = Fixture()
        fixture.readDuration = 399L
        fixture.start(this)
        testScheduler.runCurrent()
        assertTrue(fixture.logs.isEmpty())
        fixture.readDuration = 400L
        fixture.active.value = LyricPlaybackTarget(2L, songB)
        testScheduler.runCurrent()
        assertTrue("Expected slow load duration in ${fixture.logs}", fixture.logs.any { "totalMs=400" in it.split(' ') })
    }

    @Test fun sourceKindDistinguishesRemoteProvidersFromLocalContent() {
        for (scheme in listOf("smb", "ftp", "sftp", "ftps", "http", "https")) {
            assertFalse(songA.copy(path = "$scheme://server/a").lyricLoadSourceKind() == "local")
        }
        for (source in listOf("netease", "navidrome", "opensubsonic", "plugin")) {
            assertFalse(songA.copy(onlineSource = source).lyricLoadSourceKind() == "local")
        }
        assertEquals("local", songA.copy(path = "content://media/1").lyricLoadSourceKind())
    }

    @Test fun invalidOverrideIsClearedWithoutRereadingOrReprobing() = runTest {
        val key = songA.lyricSourceIdentity()
        PlaybackLyricStore.submit(LyricPreparationIntent.SelectFormatOverride(key, true))
        val fixture = Fixture()
        fixture.start(this) { MusicRepository.LyricFormatAvailability(hasPlain = true) }
        testScheduler.runCurrent()
        assertFalse(key in PlaybackLyricStore.selection.value.formatOverrides)
        assertNull(PlaybackLyricStore.formatState.value.preferTtml)
        assertEquals(1, fixture.probes)
        assertEquals(1, fixture.reads)
        assertEquals(0, fixture.formats)
    }

    @Test fun failedOverrideCheckPreservesSelectionButLoadsDefault() = runTest {
        val key = songA.lyricSourceIdentity()
        PlaybackLyricStore.submit(LyricPreparationIntent.SelectFormatOverride(key, true))
        val fixture = Fixture()
        fixture.start(this) { error("offline") }
        testScheduler.runCurrent()
        assertEquals(true, PlaybackLyricStore.selection.value.formatOverrides[key])
        assertEquals(1, fixture.probes)
        assertEquals(1, fixture.reads)
        assertEquals(0, fixture.formats)
    }

    @Test fun staleForceReloadForOtherSongDoesNotCancelOrReloadActiveSong() = runTest {
        val fixture = Fixture()
        fixture.start(this)
        testScheduler.runCurrent()
        assertEquals(1, fixture.reads)

        fixture.active.value = LyricPlaybackTarget(2L, songB)
        testScheduler.runCurrent()
        assertEquals(2, fixture.reads)
        val stateBefore = PlaybackLyricStore.state.value
        assertEquals("Song B", stateBefore.prepared.lines.single().text)

        // Stale ForceReload targeting Song A while Song B is active must be ignored completely.
        PlaybackLyricStore.submit(LyricPreparationIntent.ForceReload(songA.lyricSourceIdentity()))
        testScheduler.runCurrent()

        assertEquals(2, fixture.reads)
        assertEquals(stateBefore, PlaybackLyricStore.state.value)
        assertFalse(PlaybackLyricStore.state.value.loading)
    }

    @Test fun projectionReuseRequiresSameDocumentSongDurationAndOptions() {
        val cache = RecentLyricProjections()
        val loaded = requireNotNull(loadPlayableExternalLyricsByFormat(
            "[00:01.00]Hello", LyricSource.InMemory, false, false
        ))
        val options = ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false)
        val first = cache.prepare(loaded, songA, options, false, 10000L)
        cache.prepare(loaded, songB, options, false, 10000L)
        assertTrue(first === cache.prepare(loaded, songA, options, false, 10000L))
        assertFalse(first === cache.prepare(loaded.copy(), songA, options, false, 10000L))
        assertFalse(first === cache.prepare(loaded, songA, options, false, 9000L))
        val shifted = options.copy(offsets = mapOf(songA.lyricIdentityKey() to 200L))
        assertEquals(1200L, cache.prepare(loaded, songA, shifted, false, 10000L).lines.single().timeMs)
    }

    @Test fun sameSongReloadRejectsPreviousBatchAndClearingQueueClearsFormats() = runTest {
        val fixture = Fixture()
        fixture.start(this)
        testScheduler.runCurrent()
        val before = PlaybackLyricStore.state.value
        PlaybackLyricStore.submit(LyricPreparationIntent.ForceReload(songA.lyricSourceIdentity()))
        testScheduler.runCurrent()
        assertFalse(PlaybackLyricStore.publishFormat(before.sourceVersion, MusicRepository.LyricFormatAvailability()))
        assertNull(PlaybackLyricStore.publish(1L, songA.lyricSourceIdentity(), before.prepared, before.version))
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        fixture.active.value = LyricPlaybackTarget(null, null)
        testScheduler.runCurrent()
        assertNull(PlaybackLyricStore.formatState.value.songKey)
        assertFalse(PlaybackLyricStore.formatState.value.availability.hasBoth)
        assertFalse(PlaybackLyricStore.state.value.loading)
        assertTrue(PlaybackLyricStore.state.value.prepared.lines.isEmpty())
    }

    @Test fun validFormatSelectionProbesOnceAndDoesNotFollowOtherSongs() = runTest {
        val key = songA.lyricSourceIdentity()
        PlaybackLyricStore.submit(LyricPreparationIntent.SelectFormatOverride(key, false))
        val fixture = Fixture()
        fixture.start(this)
        testScheduler.runCurrent()
        assertEquals(1, fixture.probes)
        assertEquals(1, fixture.formats)
        assertEquals(false, PlaybackLyricStore.formatState.value.preferTtml)
        fixture.active.value = LyricPlaybackTarget(2L, songB)
        testScheduler.runCurrent()
        assertNull(PlaybackLyricStore.formatState.value.preferTtml)
        fixture.active.value = LyricPlaybackTarget(3L, songA)
        testScheduler.runCurrent()
        assertEquals(false, PlaybackLyricStore.formatState.value.preferTtml)
        assertEquals(3, fixture.probes)
        assertEquals(2, fixture.formats)
        assertEquals(1, fixture.reads)
    }

    @Test fun oneSessionSurvivesBothHandoffsEvenDuringRead() = runTest {
        val fixture = Fixture()
        val controller = Any()
        val service = Any()
        val gate = CompletableDeferred<Unit>()
        fixture.readGate = gate
        val controllerTarget = LyricPlaybackTarget(PlaybackLyricCoordinator.CONTROLLER_INSTANCE, songA)
        PlaybackLyricCoordinator.update(controller, controllerTarget) { fixture.start(this, it) }
        testScheduler.runCurrent()
        val batch = PlaybackLyricStore.state.value.sourceVersion
        PlaybackLyricCoordinator.update(service, LyricPlaybackTarget(42L, songA, 125000L)) { error("second session") }
        testScheduler.runCurrent()
        assertEquals(1, fixture.reads)
        assertEquals(42L, PlaybackLyricStore.state.value.instance)
        gate.complete(Unit)
        testScheduler.runCurrent()
        assertEquals("Song A", PlaybackLyricStore.state.value.prepared.lines.single().text)
        assertNoContentPublication {
            PlaybackLyricCoordinator.update(controller, controllerTarget.copy(song = songB)) { error("second session") }
        }
        PlaybackLyricCoordinator.update(controller, controllerTarget) { error("second session") }
        PlaybackLyricCoordinator.detach(service)
        testScheduler.runCurrent()
        fixture.display.value = fixture.display.value.copy(offsets = mapOf(songA.lyricIdentityKey() to 500L))
        testScheduler.runCurrent()
        assertEquals(1500L, PlaybackLyricStore.state.value.prepared.lines.single().timeMs)
        assertEquals(batch, PlaybackLyricStore.state.value.sourceVersion)
        assertEquals(1, fixture.reads)
        assertEquals(1, fixture.probes)
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        PlaybackLyricCoordinator.detach(controller)
        assertEquals(0L, PlaybackLyricStore.state.value.instance)
        assertNull(PlaybackLyricStore.state.value.songKey)
    }

    @Test fun handoffReusesEmptyAndCompletedRefreshAndIgnoresOtherSong() = runTest {
        val fixture = Fixture()
        fixture.empty = true
        fixture.start(this)
        testScheduler.runCurrent()
        fixture.active.value = LyricPlaybackTarget(2, songA)
        testScheduler.runCurrent()
        assertEquals(1, fixture.reads)
        val key = songA.lyricSourceIdentity()
        PlaybackLyricStore.requests.request(key)
        PlaybackLyricStore.requests.request(songB.lyricSourceIdentity())
        testScheduler.runCurrent()
        assertEquals(1, fixture.reloads)
        assertFalse(key in PlaybackLyricStore.requests.revisions.value)
        assertNoContentPublication {
            PlaybackLyricStore.requests.request(songB.lyricSourceIdentity())
        }
        fixture.active.value = LyricPlaybackTarget(3, songA)
        testScheduler.runCurrent()
        assertEquals(2, fixture.reads)
        assertFalse(PlaybackLyricStore.state.value.loading)
        fixture.active.value = LyricPlaybackTarget(4, songB)
        testScheduler.runCurrent()
        assertEquals(2, fixture.reloads)
        assertTrue(PlaybackLyricStore.requests.revisions.value.isEmpty())
    }

    @Test fun transientEmptyAndFailedReadCanRetryOnHandoff() = runTest {
        val fixture = Fixture()
        fixture.empty = true
        fixture.awaiting = true
        fixture.start(this)
        testScheduler.runCurrent()
        fixture.fail = true
        fixture.active.value = LyricPlaybackTarget(2, songA)
        testScheduler.runCurrent()
        assertEquals(listOf("lyric read"), fixture.failures)
        fixture.fail = false
        fixture.empty = false
        fixture.active.value = LyricPlaybackTarget(3, songA)
        testScheduler.runCurrent()
        assertEquals(3, fixture.reads)
        assertEquals("Song A", PlaybackLyricStore.state.value.prepared.lines.single().text)
    }

    @Test fun editedFileWinsOverDeferredMediaItemAndMetadataOnlyReprojects() = runTest {
        val fixture = Fixture()
        val service = Any()
        fixture.display.value = fixture.display.value.copy(openingTemplate = "<Title>")
        PlaybackLyricCoordinator.update(service, fixture.active.value) { fixture.start(this, it) }
        testScheduler.runCurrent()
        val renamed = songA.copy(title = "Updated")
        PlaybackLyricCoordinator.onSongUpdated(renamed)
        testScheduler.runCurrent()
        assertEquals("Updated", PlaybackLyricStore.state.value.prepared.lines.first().text)
        assertEquals(1, fixture.reads)
        assertNoContentPublication {
            PlaybackLyricCoordinator.onSongUpdated(renamed.copy(coverUrl = "changed"))
        }
        val edited = renamed.copy(dateModified = 1234L)
        PlaybackLyricCoordinator.onSongUpdated(edited)
        testScheduler.runCurrent()
        PlaybackLyricCoordinator.update(service, LyricPlaybackTarget(1, songA, 100000L)) { error("second session") }
        testScheduler.runCurrent()
        val key = edited.lyricSourceIdentity()
        val content = selectPublishedLyricsForSong(key, PlaybackLyricStore.state.value)
        assertEquals(LyricPagePhase.Ready, lyricPagePhase(key, content))
        assertEquals(1234L, content?.sourceRevision?.dateModified)
        assertEquals(2, fixture.reads)
        PlaybackLyricCoordinator.update(service, LyricPlaybackTarget(2, songB)) { error("second session") }
        testScheduler.runCurrent()
        assertEquals(songB.lyricSourceIdentity(), PlaybackLyricStore.state.value.songKey)
        PlaybackLyricCoordinator.detach(service)
    }

    @Test fun interruptedRefreshStillRunsOnceWhenSongReturns() = runTest {
        val fixture = Fixture()
        fixture.start(this)
        testScheduler.runCurrent()
        val key = songA.lyricSourceIdentity()
        val gate = CompletableDeferred<Unit>()
        fixture.reloadGate = gate
        PlaybackLyricStore.requests.request(key)
        testScheduler.runCurrent()
        assertEquals(1, fixture.reloads)
        fixture.active.value = LyricPlaybackTarget(2, songB)
        testScheduler.runCurrent()
        assertTrue(key in PlaybackLyricStore.requests.revisions.value)
        gate.complete(Unit)
        fixture.active.value = LyricPlaybackTarget(3, songA.copy(dateModified = 999L))
        testScheduler.runCurrent()
        assertEquals(2, fixture.reloads)
        assertTrue(PlaybackLyricStore.requests.revisions.value.isEmpty())
        assertFalse(PlaybackLyricStore.state.value.loading)
    }

    @Test fun foregroundResumeWithUnpatchedItemKeepsEditedLyricsAndFormatMenuReady() = runTest {
        val fixture = Fixture()
        val vm = Any()
        val service = Any()
        val edited = songA.copy(dateModified = 42L)
        fun emit(owner: Any, instance: Long, song: Song) {
            PlaybackLyricCoordinator.update(owner, LyricPlaybackTarget(instance, song)) { fixture.start(this, it) }
            testScheduler.runCurrent()
        }
        val controller = PlaybackLyricCoordinator.CONTROLLER_INSTANCE
        emit(vm, controller, songA)
        emit(service, 1L, songA)
        PlaybackLyricCoordinator.onSongUpdated(edited)
        testScheduler.runCurrent()
        emit(vm, controller, edited)

        // Resuming foreground while MediaItem replacement is still deferred restores old itemSong.
        val restored = resolveControllerPlaylistSong(0, 1, songA, edited)!!
        emit(vm, controller, restored)
        val key = restored.lyricSourceIdentity()
        val content = requireNotNull(selectPublishedLyricsForSong(key, PlaybackLyricStore.state.value))
        assertEquals(LyricPagePhase.Ready, lyricPagePhase(key, content))
        assertEquals(42L, content.sourceRevision?.dateModified)
        assertEquals(content.sourceVersion, PlaybackLyricStore.formatState.value.sourceVersion)
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        assertEquals(2, fixture.reads)

        val offsetKey = requireNotNull(content.offsetKey)
        assertEquals(edited.lyricIdentityKey(), offsetKey)
        assertFalse(restored.lyricIdentityKey() == offsetKey)
        val before = content.prepared.lines.first().timeMs
        fixture.display.value = fixture.display.value.copy(offsets = mapOf(offsetKey to 500L))
        testScheduler.runCurrent()
        val after = PlaybackLyricStore.state.value.prepared.lines.first().timeMs
        assertEquals(before + 500L, after)

        // Pausing flushes the deferred MediaItem: confirms pending edit without re-reading.
        emit(service, 1L, edited)
        assertEquals(after, PlaybackLyricStore.state.value.prepared.lines.first().timeMs)
        fixture.display.value = fixture.display.value.copy(offsets = emptyMap())
        testScheduler.runCurrent()
        assertEquals(before, PlaybackLyricStore.state.value.prepared.lines.first().timeMs)
        assertEquals(2, fixture.reads)
        assertEquals(42L, PlaybackLyricStore.state.value.sourceRevision?.dateModified)
    }

    @Test fun laterSnapshotOrNewInstanceSamePathSupersedesPendingEditWithoutComparingTimestamps() = runTest {
        val fixture = Fixture()
        val service = Any()
        PlaybackLyricCoordinator.update(service, fixture.active.value) { fixture.start(this, it) }
        testScheduler.runCurrent()
        PlaybackLyricCoordinator.onSongUpdated(songA.copy(dateModified = 42L))
        testScheduler.runCurrent()
        assertEquals(42L, PlaybackLyricStore.state.value.sourceRevision?.dateModified)

        // Newer snapshot on a new playback instance (rebuilt queue) supersedes edited 42.
        val fresh = songA.copy(dateModified = 55L)
        PlaybackLyricCoordinator.update(service, LyricPlaybackTarget(2L, fresh)) { error("second session") }
        testScheduler.runCurrent()
        assertEquals(fresh.lyricSourceIdentity(), PlaybackLyricStore.state.value.songKey)
        assertEquals(55L, PlaybackLyricStore.state.value.sourceRevision?.dateModified)

        // Even an older restored mtime on a new playback instance is honored (no timestamp comparison).
        PlaybackLyricCoordinator.onSongUpdated(songA.copy(dateModified = 80L))
        testScheduler.runCurrent()
        assertEquals(80L, PlaybackLyricStore.state.value.sourceRevision?.dateModified)
        val restoredOlder = songA.copy(dateModified = 10L)
        PlaybackLyricCoordinator.update(service, LyricPlaybackTarget(3L, restoredOlder)) { error("second session") }
        testScheduler.runCurrent()
        assertEquals(10L, PlaybackLyricStore.state.value.sourceRevision?.dateModified)

        // Same-file duplicate queue slot (new instance carrying pre-edit mtime 0) also drops stale pending edit.
        PlaybackLyricCoordinator.onSongUpdated(songA.copy(dateModified = 90L))
        testScheduler.runCurrent()
        assertEquals(90L, PlaybackLyricStore.state.value.sourceRevision?.dateModified)
        PlaybackLyricCoordinator.update(service, LyricPlaybackTarget(4L, songA)) { error("second session") }
        testScheduler.runCurrent()
        assertEquals(0L, PlaybackLyricStore.state.value.sourceRevision?.dateModified)
    }

    @Test fun handoffWhileFailureOrAwaitingMetadataPendingRetriesOnceAndStopsOnConsecutiveFailure() = runTest {
        // Case 1a: Handoff occurs while failing read is suspended -> retries once on new instance and succeeds.
        run {
            PlaybackLyricStore.resetForTest()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val targets = MutableStateFlow(LyricPlaybackTarget(1L, songA))
            val gate = CompletableDeferred<Unit>()
            var reads = 0
            val job = backgroundScope.launch {
                collectServicePlaybackLyrics(
                    targets = targets,
                    sourceMode = MutableStateFlow(SettingsManager.LYRIC_SOURCE_AUTO),
                    sourcePriority = MutableStateFlow(SettingsManager.DEFAULT_LYRIC_SOURCE_PRIORITY),
                    ignoreHeaderTags = MutableStateFlow(false),
                    selection = PlaybackLyricStore.selection,
                    displayOptions = MutableStateFlow(ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false)),
                    getAvailability = { both },
                    loadByFormat = { _, _ -> null },
                    reloadLyrics = { _, _ -> null },
                    getLyrics = { song, _ ->
                        reads++
                        if (reads == 1) {
                            gate.await()
                            error("transient failure")
                        }
                        loadPlayableExternalLyricsByFormat("[00:01.00]${song.title}", LyricSource.InMemory, false, false)
                    },
                    ioDispatcher = dispatcher,
                    defaultDispatcher = dispatcher
                )
            }
            testScheduler.runCurrent()
            targets.value = LyricPlaybackTarget(2L, songA)
            testScheduler.runCurrent()
            gate.complete(Unit)
            testScheduler.runCurrent()
            assertEquals(2, reads)
            assertFalse(PlaybackLyricStore.state.value.loading)
            assertEquals(LyricLoadOutcome.Loaded, PlaybackLyricStore.state.value.outcome)
            assertEquals("Song A", PlaybackLyricStore.state.value.prepared.lines.single().text)
            job.cancel()
        }

        // Case 1b: Consecutive failure after handoff stops at 1 retry and ends loading cleanly.
        run {
            PlaybackLyricStore.resetForTest()
            val fixture = Fixture()
            val gate = CompletableDeferred<Unit>()
            fixture.fail = true
            fixture.readGate = gate
            val job = fixture.start(this)
            testScheduler.runCurrent()
            fixture.active.value = LyricPlaybackTarget(2L, songA)
            testScheduler.runCurrent()
            gate.complete(Unit)
            testScheduler.runCurrent()
            assertEquals(2, fixture.reads)
            assertFalse(PlaybackLyricStore.state.value.loading)
            assertEquals(LyricLoadOutcome.Failed, PlaybackLyricStore.state.value.outcome)
            job.cancel()
        }

        // Case 2: Pending AwaitingMetadata during handoff retries once and succeeds when ready.
        run {
            PlaybackLyricStore.resetForTest()
            val fixture = Fixture()
            val gate = CompletableDeferred<Unit>()
            fixture.empty = true
            fixture.awaiting = true
            fixture.readGate = gate
            val job = fixture.start(this)
            testScheduler.runCurrent()
            fixture.active.value = LyricPlaybackTarget(2L, songA)
            testScheduler.runCurrent()
            fixture.readGate = null
            gate.complete(Unit)
            testScheduler.runCurrent()
            // Both reads ran while empty+awaiting; stopped after 1 retry on instance 2.
            assertEquals(2, fixture.reads)
            assertEquals(LyricLoadOutcome.AwaitingMetadata, PlaybackLyricStore.state.value.outcome)
            job.cancel()
        }

        // Case 3: Definitive Empty pending during handoff is reused without retrying.
        run {
            PlaybackLyricStore.resetForTest()
            val fixture = Fixture()
            val gate = CompletableDeferred<Unit>()
            fixture.empty = true
            fixture.awaiting = false
            fixture.readGate = gate
            val job = fixture.start(this)
            testScheduler.runCurrent()
            fixture.active.value = LyricPlaybackTarget(2L, songA)
            testScheduler.runCurrent()
            gate.complete(Unit)
            testScheduler.runCurrent()
            assertEquals(1, fixture.reads)
            assertEquals(LyricLoadOutcome.Empty, PlaybackLyricStore.state.value.outcome)
            job.cancel()
        }
    }

    @Test fun localModeChangeRechecksFormatsOnceAndHandoffReusesResult() = runTest {
        val fixture = Fixture()
        fixture.start(this) {
            if (fixture.probes == 1) both else MusicRepository.LyricFormatAvailability(hasPlain = true)
        }
        testScheduler.runCurrent()
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        applyLyricSourceModeChange(SettingsManager.LYRIC_SOURCE_EXTERNAL, songA) {}
        testScheduler.runCurrent()
        assertFalse(PlaybackLyricStore.formatState.value.availability.hasBoth)
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasPlain)
        fixture.active.value = LyricPlaybackTarget(2L, songA)
        testScheduler.runCurrent()
        assertEquals(2, fixture.probes)
        assertEquals(2, fixture.reads)
        assertEquals(1, fixture.reloads)
    }

    @Test fun remoteModeChangePreservesKnownFormatsAndSupportsOnDemandProbe() = runTest {
        val fixture = Fixture()
        val remote = songA.copy(path = "https://example.invalid/a")
        fixture.active.value = LyricPlaybackTarget(1L, remote)
        var probeShouldFail = false
        val job = fixture.start(this) {
            if (probeShouldFail) error("network down")
            both
        }
        testScheduler.runCurrent()
        assertEquals(0, fixture.probes)
        assertFalse(PlaybackLyricStore.formatState.value.probed)

        // Failed on-demand probe leaves probed=false so reopening menu can retry.
        probeShouldFail = true
        PlaybackLyricStore.submit(LyricPreparationIntent.ProbeFormats(remote.lyricSourceIdentity()))
        testScheduler.runCurrent()
        assertEquals(1, fixture.probes)
        assertFalse(PlaybackLyricStore.formatState.value.probed)

        // Successful on-demand probe publishes availability without republishing lyrics content.
        probeShouldFail = false
        assertNoContentPublication {
            PlaybackLyricStore.submit(LyricPreparationIntent.ProbeFormats(remote.lyricSourceIdentity()))
        }
        assertEquals(2, fixture.probes)
        assertTrue(PlaybackLyricStore.formatState.value.probed)
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)

        // Duplicate ProbeFormats once probed is a no-op.
        PlaybackLyricStore.submit(LyricPreparationIntent.ProbeFormats(remote.lyricSourceIdentity()))
        testScheduler.runCurrent()
        assertEquals(2, fixture.probes)

        // Switching lyric source mode preserves the already-known format availability without re-probing.
        applyLyricSourceModeChange(SettingsManager.LYRIC_SOURCE_EMBEDDED, remote) {}
        testScheduler.runCurrent()
        assertTrue(PlaybackLyricStore.formatState.value.probed)
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        assertEquals(PlaybackLyricStore.state.value.sourceVersion, PlaybackLyricStore.formatState.value.sourceVersion)
        assertEquals(2, fixture.probes)

        // Explicit ForceReload re-probes fresh and still preserves across subsequent source mode switch.
        PlaybackLyricStore.submit(LyricPreparationIntent.ForceReload(remote.lyricSourceIdentity()))
        testScheduler.runCurrent()
        assertEquals(3, fixture.probes)
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        applyLyricSourceModeChange(SettingsManager.LYRIC_SOURCE_AUTO, remote) {}
        testScheduler.runCurrent()
        assertTrue(PlaybackLyricStore.formatState.value.availability.hasBoth)
        assertEquals(3, fixture.probes)
        job.cancel()
    }
}
