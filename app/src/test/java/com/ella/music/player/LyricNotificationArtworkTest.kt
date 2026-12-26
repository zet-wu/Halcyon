package com.ella.music.player

import com.ella.music.data.model.Song
import org.junit.Assert.*
import org.junit.Test

class LyricNotificationArtworkTest {
    private val a = Song(1, "A", "artist", "album", 1, 10000, "/a", "a")
    private val b = a.copy(id = 2, path = "/b")

    @Test fun neverBorrowsArtworkEvenBeforeTheNextLookupStarts() {
        val state = LyricNotificationArtwork<String>()
        assertTrue(state.complete(state.begin(a), a, "one"))
        assertNull(state.forSong(b))
        assertNull(state.forSong(a.copy(coverUrl = "updated")))
        val request = state.begin(b)
        assertNull(state.forSong(a))
        assertTrue(state.complete(request, b, null))
        assertNull(state.forSong(b)?.image)
    }

    @Test fun staleCompletionAfterReturningToSameSongCannotOverwriteNewImage() {
        val state = LyricNotificationArtwork<String>()
        val first = state.begin(a)
        val second = state.begin(b)
        val latest = state.begin(a)
        assertTrue(state.complete(latest, a, "new"))
        assertFalse(state.complete(first, a, "old"))
        assertFalse(state.complete(second, b, "other"))
        assertEquals("new", state.forSong(a)?.image)
        assertTrue(state.forSong(a)!!.revision > first)
        state.begin(null)
        assertNull(state.forSong(a))
    }
}
