package com.ella.music.player

import android.app.Application
import com.ella.music.data.SettingsManager
import com.ella.music.data.metadata.AudioTagReader
import com.ella.music.data.metadata.AudioTagRepository
import com.ella.music.data.model.Song
import com.ella.music.data.repository.MusicLyricsManager
import com.ella.music.viewmodel.applyLyricSourceModeChange
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class LocalLyricSourceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun switchingBackReadsChangedRemovedAndNewSidecars() = runBlocking {
        PlaybackLyricStore.resetForTest()
        val app = RuntimeEnvironment.getApplication()
        val settings = SettingsManager.getInstance(app)
        val audio = folder.newFile("song.mp3")
        val lrc = folder.newFile("song.lrc")
        val song = Song(1L, "Song", "Artist", "Album", 1L, 90000L, audio.path, audio.name)
        val reader = object : AudioTagReader {
            override suspend fun readTags(path: String) = null
            override suspend fun readEmbeddedCover(path: String) = null
            override suspend fun readEmbeddedLyrics(path: String) = null
        }
        val repo = MusicLyricsManager(
            app, settings, AudioTagRepository(reader), OkHttpClient(), folder.root, folder.root
        )
        val external = SettingsManager.LYRIC_SOURCE_EXTERNAL
        val mode = MutableStateFlow(external)
        lrc.writeText("[00:01.00]Before")
        val job = launch {
            collectServicePlaybackLyrics(
                targets = MutableStateFlow(LyricPlaybackTarget(1L, song)),
                sourceMode = mode,
                sourcePriority = settings.lyricSourcePriority,
                ignoreHeaderTags = settings.ignoreLyricHeaderTags,
                selection = PlaybackLyricStore.selection,
                displayOptions = flowOf(ServiceLyricDisplayInputs(emptyMap(), emptyList(), false, "", false)),
                getAvailability = { repo.getLyricFormatAvailability(it) },
                onFailure = { _, error -> throw error },
                loadByFormat = repo::reloadLoadedLyricsByFormat,
                getLyrics = repo::getLoadedLyrics,
                reloadLyrics = repo::reloadLoadedLyrics
            )
        }
        suspend fun awaitLyrics(after: Long, expected: String?) = withTimeout(5000) {
            val content = PlaybackLyricStore.state.first { it.version > after && !it.loading }
            assertEquals(listOfNotNull(expected), content.prepared.lines.map { it.text })
            val format = PlaybackLyricStore.formatState.first { it.sourceVersion == content.sourceVersion && it.probed }
            assertEquals(lrc.exists(), format.availability.hasPlain)
        }
        suspend fun switchTo(next: Int, expected: String?) {
            val version = PlaybackLyricStore.state.value.version
            applyLyricSourceModeChange(next, song) { mode.value = it }
            awaitLyrics(version, expected)
        }
        try {
            awaitLyrics(0, "Before")
            switchTo(SettingsManager.LYRIC_SOURCE_EMBEDDED, null)
            lrc.writeText("[00:01.00]After")
            switchTo(external, "After")
            switchTo(SettingsManager.LYRIC_SOURCE_EMBEDDED, null)
            check(lrc.delete())
            switchTo(external, null)
            switchTo(SettingsManager.LYRIC_SOURCE_EMBEDDED, null)
            lrc.writeText("[00:01.00]Added")
            switchTo(external, "Added")
        } finally {
            job.cancelAndJoin()
            PlaybackLyricStore.resetForTest()
        }
    }
}
