package com.ella.music.player

import androidx.annotation.MainThread
import com.ella.music.data.model.Song

/** A notification never borrows a transition frame from a previous track. */
@MainThread
internal class LyricNotificationArtwork<T> {
    data class Frame<T>(val revision: Long, val image: T?)

    private var request = 0L
    private var key: String? = null
    private var frame: Frame<T>? = null

    fun begin(song: Song?): Long {
        key = song?.notificationArtworkKey()
        frame = null
        return ++request
    }

    fun complete(token: Long, song: Song, image: T?): Boolean {
        if (token != request || key != song.notificationArtworkKey()) return false
        frame = Frame(token, image)
        return true
    }

    fun forSong(song: Song): Frame<T>? = frame?.takeIf { key == song.notificationArtworkKey() }
}
